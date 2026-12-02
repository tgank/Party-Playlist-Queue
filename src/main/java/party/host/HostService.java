package party.host;

import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.Lock;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import party.db.DBConnection;
import party.model.PlaybackStatus;
import party.model.QueueEntry;
import party.model.Room;
import party.model.RoomStatus;

/**
 * Host controls and host takeover (member 7, Leen).
 *
 * Every action follows the pattern from Detailed Design 3.7:
 *   take the room lock -> one DB transaction -> commit -> unlock -> publish the event.
 * Host checks happen inside the lock, against the room row loaded with FOR UPDATE.
 */
public class HostService {

    /** Servlet context attribute where the app's startup code stores the shared instance. */
    public static final String ATTRIBUTE = HostService.class.getName();

    public static final int MIN_WAIT_MINUTES = 1;
    public static final int MAX_WAIT_MINUTES = 180;

    private static final Logger LOG = Logger.getLogger(HostService.class.getName());

    /** What clients get in a playbackUpdated event. */
    public record PlaybackView(int roomId, Integer currentQueueId, boolean paused) {}

    /** What clients get in hostChanged / roomPaused events. */
    public record HostChange(int roomId, RoomStatus status, Integer hostUserId, Integer previousHostUserId) {}

    /** Pause state isn't in the schema, so it's kept in memory (the design assumes one server). */
    private static final class PlaybackState {
        volatile boolean paused;
        /** True after a host change: Resume must restart the song on the new host's account. */
        boolean needsRestart;
    }

    private enum Advance { SONG_ENDED, SKIP }

    private record TakeoverResult(HostChange change, String currentUri) {}

    private final HostStore store;
    private final TransactionRunner tx;
    private final RoomLockProvider locks;
    private final PlaybackGateway playback;
    private final NextSongPicker picker;
    private final RoomEventPublisher events;
    private final Clock clock;
    private final Map<Integer, PlaybackState> playbackStates = new ConcurrentHashMap<>();

    public HostService(HostStore store, TransactionRunner tx, RoomLockProvider locks,
            PlaybackGateway playback, NextSongPicker picker, RoomEventPublisher events, Clock clock) {
        this.store = store;
        this.tx = tx;
        this.locks = locks;
        this.playback = playback;
        this.picker = picker;
        this.events = events;
        this.clock = clock;
    }

    /** Production constructor: real MySQL, UTC clock. */
    public HostService(RoomLockProvider locks, PlaybackGateway playback, NextSongPicker picker,
            RoomEventPublisher events) {
        this(new HostDAO(), TransactionRunner.DATABASE, locks, playback, picker, events, Clock.systemUTC());
    }

    // ------------------------------------------------------------------ playback

    /** Host presses Skip. expectedQueueId stops a double-click from skipping two songs. */
    public PlaybackView skip(int roomId, int hostUserId, Integer expectedQueueId) {
        return advance(roomId, hostUserId, expectedQueueId, Advance.SKIP, null);
    }

    /** Current song finished. actorUserId is the host's id, or null when the server's timer calls it. */
    public PlaybackView songEnded(int roomId, Integer actorUserId, Integer expectedQueueId) {
        return advance(roomId, actorUserId, expectedQueueId, Advance.SONG_ENDED, null);
    }

    public void advanceAfterPlayback(int roomId, int observedHost, int observedQueueId) {
        advance(roomId, null, observedQueueId, Advance.SONG_ENDED, observedHost);
    }

    /** playNextSong from Detailed Design 3.8. */
    private PlaybackView advance(int roomId, Integer actor, Integer expectedQueueId, Advance mode, Integer observedHost) {
        LocalDateTime now = now();
        boolean[] stopMusic = {false};
        PlaybackView view = locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            if (actor != null) requireHost(room, actor);
            requireHosted(room);
            if (observedHost != null && (!observedHost.equals(room.getHostUserId()) || isPaused(roomId))) {
                throw new HostException(409, "STALE_PLAYBACK", "Playback changed while checking Spotify.");
            }

            QueueEntry current = store.findPlaying(c, roomId);
            Integer currentId = current == null ? null : current.getQueueId();
            if (expectedQueueId != null && !expectedQueueId.equals(currentId)) {
                throw new HostException(409, "STALE_PLAYBACK", "That song is no longer playing.");
            }
            if (current == null && mode == Advance.SKIP) {
                throw new HostException(409, "NOTHING_PLAYING", "Nothing is playing right now.");
            }
            // The old song must leave PLAYING before the next one enters it (one PLAYING row per room).
            if (current != null) {
                store.finishPlaying(c, currentId,
                    mode == Advance.SKIP ? PlaybackStatus.SKIPPED : PlaybackStatus.PLAYED, now);
            }
            Integer nextId = picker.nextQueueId(c, room, now);
            if (nextId != null) {
                store.startPlaying(c, nextId, now);
                String uri = store.findSpotifyUri(c, nextId);
                // Inside the transaction on purpose: if Spotify fails, the DB rolls back (White Box WB34).
                callSpotify(() -> playback.play(room.getHostUserId(), uri));
            } else if (current != null) {
                stopMusic[0] = true;
            }
            store.bumpVersion(c, roomId, actor == null ? null : now);
            return new PlaybackView(roomId, nextId, false);
        }, v -> {
            PlaybackState s = state(roomId);
            s.paused = false;
            s.needsRestart = false;
        });

        events.publish(roomId, "playbackUpdated", view);
        if (stopMusic[0]) {
            Integer host = currentHost(roomId);
            if (host != null) bestEffort("pause after empty queue", () -> playback.pause(host));
        }
        return view;
    }

    public PlaybackView pause(int roomId, int hostUserId) {
        LocalDateTime now = now();
        PlaybackView view = locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            requireHost(room, hostUserId);
            QueueEntry current = store.findPlaying(c, roomId);
            if (current == null) throw new HostException(409, "NOTHING_PLAYING", "Nothing is playing right now.");
            callSpotify(() -> playback.pause(hostUserId));
            store.bumpVersion(c, roomId, now);
            return new PlaybackView(roomId, current.getQueueId(), true);
        }, v -> state(roomId).paused = true);
        events.publish(roomId, "playbackUpdated", view);
        return view;
    }

    /** Resume, or start the top song if nothing has played yet. */
    public PlaybackView resume(int roomId, int hostUserId) {
        LocalDateTime now = now();
        PlaybackView view = locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            requireHost(room, hostUserId);
            QueueEntry current = store.findPlaying(c, roomId);
            if (current == null) {
                Integer nextId = picker.nextQueueId(c, room, now);
                if (nextId == null) return new PlaybackView(roomId, null, false); // empty queue, no Spotify call
                store.startPlaying(c, nextId, now);
                String uri = store.findSpotifyUri(c, nextId);
                callSpotify(() -> playback.play(hostUserId, uri));
                store.bumpVersion(c, roomId, now);
                return new PlaybackView(roomId, nextId, false);
            }
            if (state(roomId).needsRestart) {
                // Host changed: the new host's Spotify isn't playing this song yet.
                String uri = store.findSpotifyUri(c, current.getQueueId());
                callSpotify(() -> playback.play(hostUserId, uri));
            } else {
                callSpotify(() -> playback.resume(hostUserId));
            }
            store.bumpVersion(c, roomId, now);
            return new PlaybackView(roomId, current.getQueueId(), false);
        }, v -> {
            PlaybackState s = state(roomId);
            s.paused = false;
            s.needsRestart = false;
        });
        events.publish(roomId, "playbackUpdated", view);
        return view;
    }

    // ------------------------------------------------------------------ moderation

    public void removeSong(int roomId, int hostUserId, int queueId) {
        LocalDateTime now = now();
        locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            requireHost(room, hostUserId);
            QueueEntry entry = store.findEntry(c, roomId, queueId);
            if (entry == null) throw new HostException(404, "ENTRY_NOT_FOUND", "That song isn't in this room's queue.");
            if (entry.getPlaybackStatus() == PlaybackStatus.PLAYING) {
                throw new HostException(409, "SONG_PLAYING", "That song is playing. Use Skip instead.");
            }
            if (entry.getPlaybackStatus() != PlaybackStatus.QUEUED) {
                throw new HostException(409, "NOT_QUEUED", "That song is no longer in the queue.");
            }
            store.removeQueued(c, queueId);
            store.bumpVersion(c, roomId, now);
            return null;
        }, null);
        events.publish(roomId, "queueUpdated", Map.of("roomId", roomId, "removedQueueId", queueId));
    }

    /** Kicks someone out. Their queued songs stay (Black Box 34, White Box 51). */
    public void removeMember(int roomId, int hostUserId, int membershipId) {
        LocalDateTime now = now();
        locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            requireHost(room, hostUserId);
            HostStore.MemberRef member = store.findMember(c, roomId, membershipId);
            if (member == null || !member.current()) {
                throw new HostException(404, "MEMBER_NOT_FOUND", "That person isn't in this room.");
            }
            if (member.userId() != null && member.userId().equals(room.getHostUserId())) {
                throw new HostException(409, "CANNOT_REMOVE_HOST", "cannot remove current host.");
            }
            store.markLeft(c, membershipId, now);
            if (member.userId() != null && member.userId().equals(room.getBackupHostUserId())) {
                store.setBackup(c, roomId, null);
            }
            store.bumpVersion(c, roomId, now);
            return null;
        }, null);
        events.publish(roomId, "membersUpdated", Map.of("roomId", roomId, "removedMembershipId", membershipId));
    }

    /** backupUserId null clears the backup. */
    public void designateBackup(int roomId, int hostUserId, Integer backupUserId) {
        if (backupUserId != null && backupUserId == hostUserId) {
            throw new HostException(400, "INVALID_BACKUP", "The host can't be their own backup.");
        }
        // Spotify check happens before the lock, since it may call Spotify's servers.
        boolean eligible = backupUserId == null || isEligible(backupUserId);
        LocalDateTime now = now();
        locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            requireHost(room, hostUserId);
            if (backupUserId != null) {
                if (store.findCurrentMembershipId(c, roomId, backupUserId) == null) {
                    throw new HostException(404, "MEMBER_NOT_FOUND", "That person isn't in this room.");
                }
                if (!eligible) {
                    throw new HostException(409, "INELIGIBLE_BACKUP", "member lacks an eligible Spotify account");
                }
            }
            store.setBackup(c, roomId, backupUserId);
            store.bumpVersion(c, roomId, now);
            return null;
        }, null);
        java.util.HashMap<String, Object> payload = new java.util.HashMap<>();
        payload.put("roomId", roomId);
        payload.put("backupHostUserId", backupUserId);
        events.publish(roomId, "membersUpdated", payload);
    }

    public void setMaxWait(int roomId, int hostUserId, Integer minutes) {
        if (minutes == null || minutes < MIN_WAIT_MINUTES || minutes > MAX_WAIT_MINUTES) {
            throw new HostException(400, "INVALID_WAIT",
                "Max wait must be between " + MIN_WAIT_MINUTES + " and " + MAX_WAIT_MINUTES + " minutes.");
        }
        LocalDateTime now = now();
        locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            requireHost(room, hostUserId);
            store.setMaxWait(c, roomId, minutes);
            store.bumpVersion(c, roomId, now);
            return null;
        }, null);
        events.publish(roomId, "queueUpdated", Map.of("roomId", roomId, "maxWaitMinutes", minutes));
    }

    // ------------------------------------------------------------------ takeover

    /**
     * Connor's RoomSocket calls this when the host's last connection closes.
     * Returns null if nothing changed (that user wasn't the host anymore).
     */
    public HostChange handleHostDisconnect(int roomId, int userId) {
        return handleHostDisconnect(roomId, userId, () -> true);
    }

    /** Recheck presence under the same room lock used when a socket registers. */
    public HostChange handleHostDisconnect(int roomId, int userId,
            java.util.function.BooleanSupplier stillDisconnected) {
        LocalDateTime now = now();
        TakeoverResult result = locked(roomId, c -> {
            if (!stillDisconnected.getAsBoolean()) return null;
            Room room = store.loadRoomForUpdate(c, roomId);
            if (room == null || room.getStatus() != RoomStatus.ACTIVE
                    || !Integer.valueOf(userId).equals(room.getHostUserId())) {
                return null;
            }
            QueueEntry current = store.findPlaying(c, roomId);
            String uri = current == null ? null : store.findSpotifyUri(c, current.getQueueId());
            Integer backup = room.getBackupHostUserId();
            if (backup != null && backup != userId
                    && store.findCurrentMembershipId(c, roomId, backup) != null
                    && isEligible(backup)) {
                store.setHost(c, roomId, backup, null);
                store.setBackup(c, roomId, null);
                store.bumpVersion(c, roomId, null);
                return new TakeoverResult(new HostChange(roomId, RoomStatus.ACTIVE, backup, userId), uri);
            }
            store.setHost(c, roomId, null, now);
            store.bumpVersion(c, roomId, null);
            return new TakeoverResult(new HostChange(roomId, RoomStatus.PAUSED_NO_HOST, null, userId), uri);
        }, r -> {
            if (r != null) {
                PlaybackState s = state(roomId);
                s.paused = true;
                s.needsRestart = true;
            }
        });
        if (result == null) return null;

        bestEffort("pause old host", () -> playback.pause(userId));
        HostChange change = result.change();
        if (change.status() == RoomStatus.PAUSED_NO_HOST) {
            events.publish(roomId, "roomPaused", change);
        } else {
            events.publish(roomId, "hostChanged", change);
            moveMusicTo(roomId, change.hostUserId(), result.currentUri());
        }
        return change;
    }

    public HostChange transferHost(int roomId, int currentHost, int membershipId) {
        LocalDateTime now = now();
        TakeoverResult result = locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            requireHost(room, currentHost);
            var member = store.findMember(c, roomId, membershipId);
            if (member == null || !member.current()) {
                throw new HostException(404, "MEMBER_NOT_FOUND", "That person isn't in this room.");
            }
            Integer target = member.userId();
            if (target == null || target == currentHost || !isEligible(target)) {
                throw new HostException(409, "INELIGIBLE_HOST", "Choose another member with a connected Spotify account.");
            }
            store.setHost(c, roomId, target, null);
            if (target.equals(room.getBackupHostUserId())) store.setBackup(c, roomId, null);
            store.bumpVersion(c, roomId, now);
            QueueEntry current = store.findPlaying(c, roomId);
            String uri = current == null ? null : store.findSpotifyUri(c, current.getQueueId());
            return new TakeoverResult(new HostChange(roomId, RoomStatus.ACTIVE, target, currentHost), uri);
        }, r -> {
            PlaybackState state = state(roomId);
            state.paused = true;
            state.needsRestart = true;
        });
        if (result.currentUri() != null) bestEffort("pause old host", () -> playback.pause(currentHost));
        events.publish(roomId, "hostChanged", result.change());
        moveMusicTo(roomId, result.change().hostUserId(), result.currentUri());
        return result.change();
    }

    /** "Become Host" button. Only the first eligible member to get the room lock wins. */
    public HostChange claimHost(int roomId, int userId) {
        if (!isEligible(userId)) {
            throw new HostException(403, "SPOTIFY_REQUIRED", "Spotify connection required");
        }
        LocalDateTime now = now();
        TakeoverResult result = locked(roomId, c -> {
            Room room = requireOpenRoom(c, roomId);
            if (room.getHostUserId() != null) {
                throw new HostException(409, "ALREADY_HOSTED", "Another user already became host");
            }
            if (store.findCurrentMembershipId(c, roomId, userId) == null) {
                throw new HostException(403, "NOT_MEMBER", "Join the room before becoming host.");
            }
            store.setHost(c, roomId, userId, null);
            if (Integer.valueOf(userId).equals(room.getBackupHostUserId())) store.setBackup(c, roomId, null);
            store.bumpVersion(c, roomId, now);
            QueueEntry current = store.findPlaying(c, roomId);
            String uri = current == null ? null : store.findSpotifyUri(c, current.getQueueId());
            return new TakeoverResult(new HostChange(roomId, RoomStatus.ACTIVE, userId, null), uri);
        }, r -> {
            PlaybackState s = state(roomId);
            s.paused = true;
            s.needsRestart = true;
        });
        events.publish(roomId, "hostChanged", result.change());
        moveMusicTo(roomId, userId, result.currentUri());
        return result.change();
    }

    /** True if this room's music is paused (for the room state sent to clients). */
    public boolean isPaused(int roomId) {
        PlaybackState s = playbackStates.get(roomId);
        return s != null && s.paused;
    }

    /** Call when a room closes so its in-memory state doesn't pile up. */
    public void forgetRoom(int roomId) {
        playbackStates.remove(roomId);
    }

    // ------------------------------------------------------------------ helpers

    /** After a host change, try to keep the current song going on the new host's Spotify. */
    private void moveMusicTo(int roomId, int newHostId, String uri) {
        if (uri == null) return;
        if (!bestEffort("start music for new host", () -> playback.play(newHostId, uri))) {
            // Stays paused; the new host can press Resume, which restarts the song on their account.
            return;
        }
        Lock lock = locks.lockFor(roomId);
        lock.lock();
        try {
            PlaybackState s = state(roomId);
            s.paused = false;
            s.needsRestart = false;
        } finally {
            lock.unlock();
        }
        Integer current = currentPlayingId(roomId);
        events.publish(roomId, "playbackUpdated", new PlaybackView(roomId, current, false));
    }

    /** Lock -> transaction -> afterCommit (still locked) -> unlock. */
    private <T> T locked(int roomId, DBConnection.TransactionWork<T> work, Consumer<T> afterCommit) {
        Lock lock = locks.lockFor(roomId);
        lock.lock();
        try {
            T result = tx.run(work);
            if (afterCommit != null) afterCommit.accept(result);
            return result;
        } catch (SQLException e) {
            throw new HostException(500, "SERVER_ERROR", "Something went wrong. Please try again.", e);
        } finally {
            lock.unlock();
        }
    }

    private Room requireOpenRoom(java.sql.Connection c, int roomId) throws SQLException {
        Room room = store.loadRoomForUpdate(c, roomId);
        if (room == null) throw new HostException(404, "ROOM_NOT_FOUND", "Room not found.");
        if (room.getStatus() == RoomStatus.CLOSED) throw new HostException(409, "ROOM_CLOSED", "This room has ended.");
        return room;
    }

    private static void requireHost(Room room, int userId) {
        if (!Integer.valueOf(userId).equals(room.getHostUserId())) {
            throw new HostException(403, "NOT_HOST", "Only the host can perform this action.");
        }
    }

    private static void requireHosted(Room room) {
        if (room.getStatus() != RoomStatus.ACTIVE) {
            throw new HostException(409, "NO_HOST", "The room is waiting for a new host.");
        }
    }

    private boolean isEligible(int userId) {
        try {
            return playback.isEligibleHost(userId);
        } catch (PlaybackException e) {
            LOG.log(Level.WARNING, "Spotify eligibility check failed for user " + userId, e);
            return false;
        }
    }

    @FunctionalInterface
    private interface SpotifyCall { void run() throws PlaybackException; }

    /** Use inside a transaction: failure rolls the whole action back. */
    private static void callSpotify(SpotifyCall call) {
        try {
            call.run();
        } catch (PlaybackException e) {
            throw new HostException(502, "PLAYBACK_FAILED",
                "Spotify didn't respond. Make sure Spotify is open on the host's device, then try again.", e);
        }
    }

    /** Use after commit: a failure is logged but doesn't undo anything. */
    private static boolean bestEffort(String what, SpotifyCall call) {
        try {
            call.run();
            return true;
        } catch (PlaybackException | RuntimeException e) {
            LOG.log(Level.WARNING, "Spotify call failed: " + what, e);
            return false;
        }
    }

    private Integer currentHost(int roomId) {
        try {
            return tx.run(c -> {
                Room room = store.loadRoomForUpdate(c, roomId);
                return room == null ? null : room.getHostUserId();
            });
        } catch (SQLException e) {
            return null;
        }
    }

    private Integer currentPlayingId(int roomId) {
        try {
            return tx.run(c -> {
                QueueEntry e = store.findPlaying(c, roomId);
                return e == null ? null : e.getQueueId();
            });
        } catch (SQLException e) {
            return null;
        }
    }

    private PlaybackState state(int roomId) {
        return playbackStates.computeIfAbsent(roomId, id -> new PlaybackState());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
    }
}
