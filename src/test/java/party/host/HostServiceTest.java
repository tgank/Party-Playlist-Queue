package party.host;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import party.db.DBConnection;
import party.model.PlaybackStatus;
import party.model.QueueEntry;
import party.model.Room;
import party.model.RoomStatus;

/**
 * Tests HostService logic with an in-memory fake database, so no MySQL is needed.
 * Test names point to the matching White Box (WB) / Black Box (BB) cases in the testing doc.
 *
 * Setup: room 1, host = user 10. Members: user 10 (#100), user 20 (#200, Spotify OK),
 * user 30 (#300, no Spotify), a guest (#400). Song A (id 1) is PLAYING, B (2) and C (3) are QUEUED.
 */
class HostServiceTest {

    static final int ROOM = 1, HOST = 10, MEMBER = 20, NO_SPOTIFY = 30;

    FakeStore store;
    Locks locks;
    FakeSpotify spotify;
    Events events;
    HostService service;

    @BeforeEach
    void setUp() {
        store = new FakeStore();
        locks = new Locks();
        spotify = new FakeSpotify();
        spotify.eligible.addAll(List.of(HOST, MEMBER));
        events = new Events(locks);
        Clock clock = Clock.fixed(Instant.parse("2026-11-29T20:00:00Z"), ZoneOffset.UTC);
        service = new HostService(store, store, locks, spotify, store::nextQueued, events, clock);
    }

    // ---------------------------------------------------------------- playback

    @Test
    void skipMarksSkippedAndStartsNext_WB30() {
        HostService.PlaybackView view = service.skip(ROOM, HOST, 1);
        assertEquals(PlaybackStatus.SKIPPED, store.status(1));
        assertEquals(PlaybackStatus.PLAYING, store.status(2));
        assertEquals(2, view.currentQueueId());
        assertEquals(List.of("play 10 spotify:track:2"), spotify.calls);
        assertEquals(List.of("playbackUpdated"), events.names());
    }

    @Test
    void songEndedMarksPlayed_WB29() {
        service.songEnded(ROOM, null, 1);
        assertEquals(PlaybackStatus.PLAYED, store.status(1));
        assertEquals(PlaybackStatus.PLAYING, store.status(2));
    }

    @Test
    void lastSongEndsWithEmptyQueue_WB31() {
        store.entries.get(2).setPlaybackStatus(PlaybackStatus.REMOVED);
        store.entries.get(3).setPlaybackStatus(PlaybackStatus.REMOVED);
        HostService.PlaybackView view = service.songEnded(ROOM, null, 1);
        assertNull(view.currentQueueId());
        assertEquals(PlaybackStatus.PLAYED, store.status(1));
        assertFalse(spotify.calls.stream().anyMatch(c -> c.startsWith("play")), "no play call");
    }

    @Test
    void doubleSkipOnlySkipsOneSong_WB24() {
        service.skip(ROOM, HOST, 1);
        HostException second = assertThrows(HostException.class, () -> service.skip(ROOM, HOST, 1));
        assertEquals(409, second.getStatus());
        assertEquals(1, store.countPlaying());
        assertEquals(PlaybackStatus.QUEUED, store.status(3), "song C was not skipped");
    }

    @Test
    void memberCannotSkip_WB33() {
        HostException e = assertThrows(HostException.class, () -> service.skip(ROOM, MEMBER, 1));
        assertEquals(403, e.getStatus());
        assertEquals("NOT_HOST", e.getCode());
        assertEquals(PlaybackStatus.PLAYING, store.status(1));
    }

    @Test
    void spotifyFailureRollsEverythingBack_WB34() {
        spotify.failPlay = true;
        HostException e = assertThrows(HostException.class, () -> service.skip(ROOM, HOST, 1));
        assertEquals(502, e.getStatus());
        assertEquals(PlaybackStatus.PLAYING, store.status(1), "current song unchanged");
        assertEquals(PlaybackStatus.QUEUED, store.status(2), "next song still queued");
        assertTrue(events.list.isEmpty(), "no event sent");
        assertFalse(locks.lockFor(ROOM).isLocked(), "lock was released");
    }

    @Test
    void pauseThenResume_BB31() {
        service.pause(ROOM, HOST);
        assertTrue(service.isPaused(ROOM));
        service.resume(ROOM, HOST);
        assertFalse(service.isPaused(ROOM));
        assertEquals(List.of("pause 10", "resume 10"), spotify.calls);
    }

    @Test
    void resumeWithNothingPlayingStartsTopSong() {
        store.entries.get(1).setPlaybackStatus(PlaybackStatus.PLAYED);
        HostService.PlaybackView view = service.resume(ROOM, HOST);
        assertEquals(2, view.currentQueueId());
        assertEquals(List.of("play 10 spotify:track:2"), spotify.calls);
    }

    // ---------------------------------------------------------------- moderation

    @Test
    void hostRemovesQueuedSong_BB33() {
        service.removeSong(ROOM, HOST, 2);
        assertEquals(PlaybackStatus.REMOVED, store.status(2));
        assertEquals(List.of("queueUpdated"), events.names());
    }

    @Test
    void memberCannotRemoveSong_WB46() {
        HostException e = assertThrows(HostException.class, () -> service.removeSong(ROOM, MEMBER, 2));
        assertEquals("NOT_HOST", e.getCode());
        assertEquals(PlaybackStatus.QUEUED, store.status(2));
    }

    @Test
    void cannotRemovePlayingSong() {
        HostException e = assertThrows(HostException.class, () -> service.removeSong(ROOM, HOST, 1));
        assertEquals(409, e.getStatus());
    }

    @Test
    void hostRemovesGuestButTheirSongsStay_BB34() {
        service.removeMember(ROOM, HOST, 400);
        assertFalse(store.members.get(400).current());
        assertEquals(PlaybackStatus.QUEUED, store.status(3), "guest's song is still queued");
    }

    @Test
    void hostCannotRemoveThemself_WB47() {
        HostException e = assertThrows(HostException.class, () -> service.removeMember(ROOM, HOST, 100));
        assertEquals(409, e.getStatus());
        assertEquals("cannot remove current host.", e.getMessage());
    }

    @Test
    void removingTheBackupClearsTheBackup() {
        service.designateBackup(ROOM, HOST, MEMBER);
        service.removeMember(ROOM, HOST, 200);
        assertNull(store.room.getBackupHostUserId());
    }

    @Test
    void invalidMaxWaitRejected_WB48() {
        assertEquals(400, assertThrows(HostException.class, () -> service.setMaxWait(ROOM, HOST, 0)).getStatus());
        assertEquals(400, assertThrows(HostException.class, () -> service.setMaxWait(ROOM, HOST, -5)).getStatus());
        assertEquals(20, store.room.getMaxWaitTimeMinutes());
        service.setMaxWait(ROOM, HOST, 10);
        assertEquals(10, store.room.getMaxWaitTimeMinutes());
    }

    @Test
    void backupWithoutSpotifyRejected_WB49() {
        HostException e = assertThrows(HostException.class, () -> service.designateBackup(ROOM, HOST, NO_SPOTIFY));
        assertEquals(409, e.getStatus());
        assertEquals("member lacks an eligible Spotify account", e.getMessage());
        assertNull(store.room.getBackupHostUserId());
    }

    // ---------------------------------------------------------------- takeover

    @Test
    void backupTakesOverWhenHostLeaves_WB25() {
        service.designateBackup(ROOM, HOST, MEMBER);
        events.list.clear();
        HostService.HostChange change = service.handleHostDisconnect(ROOM, HOST);

        assertEquals(RoomStatus.ACTIVE, change.status());
        assertEquals(MEMBER, store.room.getHostUserId());
        assertNull(store.room.getBackupHostUserId(), "backup cleared");
        assertTrue(spotify.calls.contains("play 20 spotify:track:1"), "music moved to new host");
        assertEquals(List.of("hostChanged", "playbackUpdated"), events.names());
        assertEquals(PlaybackStatus.QUEUED, store.status(2), "queue untouched");
    }

    @Test
    void backupWhoLeftDoesNotTakeOver_WB26() {
        service.designateBackup(ROOM, HOST, MEMBER);
        store.members.put(200, new HostStore.MemberRef(200, MEMBER, null, false));
        HostService.HostChange change = service.handleHostDisconnect(ROOM, HOST);
        assertEquals(RoomStatus.PAUSED_NO_HOST, change.status());
        assertNull(store.room.getHostUserId());
        assertNotNull(store.room.getPausedAt());
    }

    @Test
    void noBackupPausesRoomAndKeepsQueue_WB27() {
        HostService.HostChange change = service.handleHostDisconnect(ROOM, HOST);
        assertEquals(RoomStatus.PAUSED_NO_HOST, change.status());
        assertEquals(List.of("roomPaused"), events.names());
        assertEquals(PlaybackStatus.PLAYING, store.status(1));
        assertEquals(PlaybackStatus.QUEUED, store.status(2));
        assertEquals(PlaybackStatus.QUEUED, store.status(3));
    }

    @Test
    void disconnectOfNonHostDoesNothing() {
        assertNull(service.handleHostDisconnect(ROOM, MEMBER));
        assertEquals(HOST, store.room.getHostUserId());
    }

    @Test
    void claimWithoutSpotifyRejected_WB29() {
        service.handleHostDisconnect(ROOM, HOST);
        HostException e = assertThrows(HostException.class, () -> service.claimHost(ROOM, NO_SPOTIFY));
        assertEquals(403, e.getStatus());
        assertEquals("Spotify connection required", e.getMessage());
    }

    @Test
    void claimWhenAlreadyHostedRejected_WB30() {
        HostException e = assertThrows(HostException.class, () -> service.claimHost(ROOM, MEMBER));
        assertEquals(409, e.getStatus());
        assertEquals("Another user already became host", e.getMessage());
        assertEquals(HOST, store.room.getHostUserId());
    }

    @Test
    void outsiderCannotClaim_WB44() {
        service.handleHostDisconnect(ROOM, HOST);
        spotify.eligible.add(99);
        HostException e = assertThrows(HostException.class, () -> service.claimHost(ROOM, 99));
        assertEquals("NOT_MEMBER", e.getCode());
        assertNull(store.room.getHostUserId());
    }

    @Test
    void memberClaimsPausedRoom_WB41() {
        service.handleHostDisconnect(ROOM, HOST);
        service.claimHost(ROOM, MEMBER);
        assertEquals(MEMBER, store.room.getHostUserId());
        assertEquals(RoomStatus.ACTIVE, store.room.getStatus());
        assertNull(store.room.getPausedAt());
        assertEquals(PlaybackStatus.QUEUED, store.status(2), "queue untouched");
    }

    @Test
    void twoPeopleClaimAtOnce_onlyOneWins_WB31() throws Exception {
        spotify.eligible.add(NO_SPOTIFY); // make both members eligible for this test
        service.handleHostDisconnect(ROOM, HOST);
        events.list.clear();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int user : new int[]{MEMBER, NO_SPOTIFY}) {
            results.add(pool.submit(() -> {
                start.await();
                try {
                    service.claimHost(ROOM, user);
                    return "won";
                } catch (HostException e) {
                    return e.getCode();
                }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> f : results) outcomes.add(f.get(5, TimeUnit.SECONDS));
        pool.shutdownNow();

        Collections.sort(outcomes);
        assertEquals(List.of("ALREADY_HOSTED", "won"), outcomes);
        assertEquals(RoomStatus.ACTIVE, store.room.getStatus());
        assertEquals(1, events.names().stream().filter("hostChanged"::equals).count());
    }

    @Test
    void eventsAreNeverSentWhileHoldingTheRoomLock_WB56() {
        service.skip(ROOM, HOST, 1);
        service.removeSong(ROOM, HOST, 3);
        service.setMaxWait(ROOM, HOST, 15);
        service.handleHostDisconnect(ROOM, HOST);
        service.claimHost(ROOM, MEMBER);
        assertFalse(events.list.isEmpty());
        assertFalse(events.publishedWhileLocked, "an event was sent while the room lock was held");
    }

    @Test
    void closedRoomRejectsHostActions() {
        store.room.setStatus(RoomStatus.CLOSED);
        assertEquals("ROOM_CLOSED", assertThrows(HostException.class, () -> service.pause(ROOM, HOST)).getCode());
    }

    // ================================================================= fakes

    /** In-memory stand-in for MySQL. Also acts as the transaction runner: rolls back on failure. */
    static final class FakeStore implements HostStore, TransactionRunner {
        Room room = new Room();
        final Map<Integer, QueueEntry> entries = new LinkedHashMap<>();
        final Map<Integer, MemberRef> members = new LinkedHashMap<>();

        FakeStore() {
            room.setRoomId(ROOM);
            room.setRoomCode("AB12cd");
            room.setHostUserId(HOST);
            room.setStatus(RoomStatus.ACTIVE);
            entry(1, PlaybackStatus.PLAYING);
            entry(2, PlaybackStatus.QUEUED);
            entry(3, PlaybackStatus.QUEUED);
            members.put(100, new MemberRef(100, HOST, null, true));
            members.put(200, new MemberRef(200, MEMBER, null, true));
            members.put(300, new MemberRef(300, NO_SPOTIFY, null, true));
            members.put(400, new MemberRef(400, null, "guest-1", true));
        }

        private void entry(int id, PlaybackStatus status) {
            QueueEntry e = new QueueEntry();
            e.setQueueId(id);
            e.setRoomId(ROOM);
            e.setSongId(id);
            e.setPlaybackStatus(status);
            entries.put(id, e);
        }

        PlaybackStatus status(int queueId) { return entries.get(queueId).getPlaybackStatus(); }

        synchronized long countPlaying() {
            return entries.values().stream().filter(e -> e.getPlaybackStatus() == PlaybackStatus.PLAYING).count();
        }

        /** Stand-in for Ruth's ranking: lowest queue id that is still QUEUED. */
        Integer nextQueued(Connection c, Room r, LocalDateTime now) {
            return entries.values().stream()
                .filter(e -> e.getPlaybackStatus() == PlaybackStatus.QUEUED)
                .map(QueueEntry::getQueueId).findFirst().orElse(null);
        }

        @Override
        public synchronized <T> T run(DBConnection.TransactionWork<T> work) throws java.sql.SQLException {
            Room roomBefore = copy(room);
            Map<Integer, PlaybackStatus> statusBefore = new LinkedHashMap<>();
            entries.forEach((id, e) -> statusBefore.put(id, e.getPlaybackStatus()));
            Map<Integer, MemberRef> membersBefore = new LinkedHashMap<>(members);
            try {
                return work.execute(null);
            } catch (java.sql.SQLException | RuntimeException e) {
                room = roomBefore;
                statusBefore.forEach((id, s) -> entries.get(id).setPlaybackStatus(s));
                members.clear();
                members.putAll(membersBefore);
                throw e;
            }
        }

        private static Room copy(Room r) {
            Room c = new Room();
            c.setRoomId(r.getRoomId());
            c.setRoomCode(r.getRoomCode());
            c.setHostUserId(r.getHostUserId());
            c.setBackupHostUserId(r.getBackupHostUserId());
            c.setMaxWaitTimeMinutes(r.getMaxWaitTimeMinutes());
            c.setStatus(r.getStatus());
            c.setActive(r.isActive());
            c.setPausedAt(r.getPausedAt());
            c.setStateVersion(r.getStateVersion());
            return c;
        }

        @Override public Room loadRoomForUpdate(Connection c, int roomId) { return roomId == ROOM ? copy(room) : null; }

        @Override public Integer findCurrentMembershipId(Connection c, int roomId, int userId) {
            return members.values().stream()
                .filter(m -> m.current() && Integer.valueOf(userId).equals(m.userId()))
                .map(MemberRef::membershipId).findFirst().orElse(null);
        }

        @Override public MemberRef findMember(Connection c, int roomId, int membershipId) { return members.get(membershipId); }

        @Override public QueueEntry findPlaying(Connection c, int roomId) {
            return entries.values().stream()
                .filter(e -> e.getPlaybackStatus() == PlaybackStatus.PLAYING).findFirst().orElse(null);
        }

        @Override public QueueEntry findEntry(Connection c, int roomId, int queueId) { return entries.get(queueId); }

        @Override public String findSpotifyUri(Connection c, int queueId) { return "spotify:track:" + queueId; }

        @Override public void finishPlaying(Connection c, int queueId, PlaybackStatus s, LocalDateTime at) {
            assertEquals(PlaybackStatus.PLAYING, status(queueId));
            entries.get(queueId).setPlaybackStatus(s);
        }

        @Override public void startPlaying(Connection c, int queueId, LocalDateTime at) {
            assertEquals(PlaybackStatus.QUEUED, status(queueId));
            assertEquals(0, countPlaying(), "only one PLAYING song per room");
            entries.get(queueId).setPlaybackStatus(PlaybackStatus.PLAYING);
        }

        @Override public void removeQueued(Connection c, int queueId) {
            entries.get(queueId).setPlaybackStatus(PlaybackStatus.REMOVED);
        }

        @Override public void markLeft(Connection c, int membershipId, LocalDateTime at) {
            MemberRef m = members.get(membershipId);
            members.put(membershipId, new MemberRef(m.membershipId(), m.userId(), m.guestId(), false));
        }

        @Override public void setHost(Connection c, int roomId, Integer hostUserId, LocalDateTime pausedAt) {
            room.setHostUserId(hostUserId);
            room.setStatus(hostUserId == null ? RoomStatus.PAUSED_NO_HOST : RoomStatus.ACTIVE);
            room.setPausedAt(hostUserId == null ? pausedAt : null);
        }

        @Override public void setBackup(Connection c, int roomId, Integer backupUserId) { room.setBackupHostUserId(backupUserId); }

        @Override public void setMaxWait(Connection c, int roomId, int minutes) { room.setMaxWaitTimeMinutes(minutes); }

        @Override public void bumpVersion(Connection c, int roomId, LocalDateTime activityAt) {
            room.setStateVersion(room.getStateVersion() + 1);
        }
    }

    static final class Locks implements RoomLockProvider {
        final Map<Integer, ReentrantLock> map = new ConcurrentHashMap<>();
        @Override public ReentrantLock lockFor(int roomId) { return map.computeIfAbsent(roomId, id -> new ReentrantLock()); }
    }

    static final class FakeSpotify implements PlaybackGateway {
        final Set<Integer> eligible = Collections.synchronizedSet(new HashSet<>());
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        volatile boolean failPlay;

        @Override public boolean isEligibleHost(int userId) { return eligible.contains(userId); }
        @Override public void play(int userId, String uri) throws PlaybackException {
            if (failPlay) throw new PlaybackException("no active device");
            calls.add("play " + userId + " " + uri);
        }
        @Override public void pause(int userId) { calls.add("pause " + userId); }
        @Override public void resume(int userId) { calls.add("resume " + userId); }
    }

    static final class Events implements RoomEventPublisher {
        record Sent(int roomId, String name, Object payload) {}
        final List<Sent> list = Collections.synchronizedList(new ArrayList<>());
        final Locks locks;
        volatile boolean publishedWhileLocked;

        Events(Locks locks) { this.locks = locks; }

        @Override public void publish(int roomId, String name, Object payload) {
            if (locks.lockFor(roomId).isHeldByCurrentThread()) publishedWhileLocked = true;
            list.add(new Sent(roomId, name, payload));
        }

        List<String> names() {
            synchronized (list) { return list.stream().map(Sent::name).toList(); }
        }
    }
}
