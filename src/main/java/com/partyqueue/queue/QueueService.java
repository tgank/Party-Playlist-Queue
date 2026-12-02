package com.partyqueue.queue;

import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntConsumer;

/** Queue rules; one service may be safely shared by all request threads. */
public final class QueueService {
    private static final ConcurrentHashMap<Integer, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    private static final System.Logger LOG = System.getLogger(QueueService.class.getName());
    private static final Comparator<Integer> HOST_POSITION = Comparator.nullsLast(Comparator.naturalOrder());
    private final QueueDAO dao;
    private final Clock clock;
    private final IntConsumer publishRoomState;

    /** Publisher must enqueue a room invalidation / call the team's RoomService AFTER commit.
     * Never broadcast the personalized Snapshot to every participant. */
    public QueueService(QueueDAO dao, IntConsumer publishRoomState) {
        this(dao, publishRoomState, Clock.systemUTC());
    }
    public QueueService(QueueDAO dao, IntConsumer publishRoomState, Clock clock) {
        this.dao = Objects.requireNonNull(dao);
        this.publishRoomState = Objects.requireNonNull(publishRoomState);
        this.clock = Objects.requireNonNull(clock);
    }
    public static ReentrantLock getLock(int roomId) {
        if (roomId <= 0) throw new IllegalArgumentException("roomId must be positive");
        return LOCKS.computeIfAbsent(roomId, ignored -> new ReentrantLock());
    }

    public record RankedEntry(QueueEntry entry, long score, boolean overdue) { }
    /** Flat JSON-safe DTO, including ISO text instead of reflective serialization of Instant. */
    public record EntryView(int queueId, int songId, String spotifyUri, String title,
            String artist, String albumArtUrl, int durationMs, String addedByName,
            String addedAt, int voteCount, boolean upvoted, boolean ownSong,
            long score, boolean overdue, boolean hostOrdered) { }
    public record Snapshot(int roomId, int maxWaitMinutes, List<EntryView> queue) { }
    public record Result(String outcome, int queueId, Snapshot state) { }

    /** Stepwise aging, exactly as Week 4 pseudocode; queue ID breaks exact timestamp ties. */
    public static List<RankedEntry> rankQueue(List<QueueEntry> entries, Instant now, int maxWaitMinutes) {
        Objects.requireNonNull(now);
        if (maxWaitMinutes <= 0) throw new IllegalArgumentException("maxWaitMinutes must be positive");
        List<RankedEntry> ranked = new ArrayList<>();
        for (QueueEntry e : entries) {
            if (!"QUEUED".equals(e.playbackStatus())) continue;
            long waitSeconds = Math.max(0, Duration.between(e.addedAt(), now).getSeconds());
            ranked.add(new RankedEntry(e, (long) e.voteCount() + waitSeconds / 300,
                    waitSeconds >= (long) maxWaitMinutes * 60));
        }
        ranked.sort((a, b) -> {
            int cmp = Boolean.compare(b.overdue(), a.overdue());
            if (cmp == 0) cmp = HOST_POSITION.compare(a.entry().hostPosition(), b.entry().hostPosition());
            if (cmp == 0 && !a.overdue()) cmp = Long.compare(b.score(), a.score());
            if (cmp == 0) cmp = a.entry().addedAt().compareTo(b.entry().addedAt());
            if (cmp == 0) cmp = Integer.compare(a.entry().queueId(), b.entry().queueId());
            return cmp;
        });
        return List.copyOf(ranked);
    }

    public Snapshot getQueue(int roomId, Participant actor) throws SQLException {
        return transact(roomId, actor, (c, maxWait) -> snapshot(c, roomId, maxWait, actor));
    }

    public Snapshot moveSong(int roomId, Participant actor, int queueId, int targetId, boolean before)
            throws SQLException {
        if (queueId <= 0 || targetId <= 0 || queueId == targetId) {
            throw new QueueException(400, "INVALID_MOVE", "Choose two different upcoming songs.");
        }
        Snapshot result = transact(roomId, actor, (c, maxWait) -> {
            dao.requireHost(c, roomId, actor);
            List<RankedEntry> ranked = rankQueue(dao.listQueued(c, roomId, actor), clock.instant(), maxWait);
            RankedEntry moving = requireRanked(ranked, queueId);
            RankedEntry target = requireRanked(ranked, targetId);
            if (moving.overdue() != target.overdue()) {
                throw new QueueException(409, "MAX_WAIT_PRIORITY", "Songs that reached maximum wait must stay first.");
            }
            List<Integer> order = new ArrayList<>(ranked.stream().map(entry -> entry.entry().queueId()).toList());
            order.remove(Integer.valueOf(queueId));
            order.add(order.indexOf(targetId) + (before ? 0 : 1), queueId);
            dao.setHostOrder(c, roomId, order);
            dao.touchRoom(c, roomId);
            return snapshot(c, roomId, maxWait, actor);
        });
        publish(roomId);
        return result;
    }

    public Snapshot resetOrder(int roomId, Participant actor) throws SQLException {
        Snapshot result = transact(roomId, actor, (c, maxWait) -> {
            dao.requireHost(c, roomId, actor);
            if (dao.clearHostOrder(c, roomId)) dao.touchRoom(c, roomId);
            return snapshot(c, roomId, maxWait, actor);
        });
        publish(roomId);
        return result;
    }

    private static RankedEntry requireRanked(List<RankedEntry> ranked, int queueId) {
        return ranked.stream().filter(entry -> entry.entry().queueId() == queueId).findFirst()
                .orElseThrow(() -> new QueueException(409, "NOT_QUEUED", "Song is no longer upcoming."));
    }

    /** songId is a LOCAL songs.song_id resolved by the team's Spotify/Song service. */
    public Result addSong(int roomId, int songId, Participant actor) throws SQLException {
        if (songId <= 0) throw new QueueException(400, "INVALID_SONG", "Invalid song ID.");
        Result result = transact(roomId, actor, (c, maxWait) -> {
            dao.requireSong(c, songId);
            QueueEntry existing = dao.listQueued(c, roomId, actor).stream()
                    .filter(e -> e.songId() == songId).findFirst().orElse(null);
            String outcome;
            int queueId;
            if (existing == null) {
                queueId = dao.insertEntry(c, roomId, songId, actor);
                outcome = "ADDED";
            } else {
                rejectSelfVote(existing, actor);
                queueId = existing.queueId();
                outcome = existing.viewerUpvoted() ? "ALREADY_UPVOTED" : "DUPLICATE_UPVOTED";
                if (!existing.viewerUpvoted()) dao.insertVote(c, queueId, actor);
            }
            dao.touchRoom(c, roomId);
            return new Result(outcome, queueId, snapshot(c, roomId, maxWait, actor));
        });
        if (!"ALREADY_UPVOTED".equals(result.outcome())) publish(roomId);
        return result;
    }

    /** For local callers requiring an actual toggle. HTTP PUT must use setVote instead. */
    public Result toggleVote(int roomId, int queueId, Participant actor) throws SQLException {
        return changeVote(roomId, queueId, actor, null);
    }

    /** Idempotent desired state for PUT {"upvoted": true/false}; safe to repeat. */
    public Result setVote(int roomId, int queueId, Participant actor, boolean upvoted) throws SQLException {
        return changeVote(roomId, queueId, actor, upvoted);
    }

    private Result changeVote(int roomId, int queueId, Participant actor, Boolean desired) throws SQLException {
        if (queueId <= 0) throw new QueueException(400, "INVALID_ENTRY", "Invalid queue entry ID.");
        Result result = transact(roomId, actor, (c, maxWait) -> {
            dao.requireQueuedEntry(c, roomId, queueId);
            QueueEntry entry = dao.listQueued(c, roomId, actor).stream()
                    .filter(e -> e.queueId() == queueId).findFirst()
                    .orElseThrow(() -> new QueueException(409, "NOT_QUEUED", "Song is no longer upcoming."));
            rejectSelfVote(entry, actor);
            boolean target = desired == null ? !entry.viewerUpvoted() : desired;
            boolean changed = target != entry.viewerUpvoted();
            if (changed) {
                if (target) dao.insertVote(c, queueId, actor);
                else dao.deleteVote(c, queueId, actor);
                dao.touchRoom(c, roomId);
            }
            return new Result(changed ? (target ? "UPVOTED" : "VOTE_REMOVED") : "UNCHANGED",
                    queueId, snapshot(c, roomId, maxWait, actor));
        });
        if (!"UNCHANGED".equals(result.outcome())) publish(roomId);
        return result;
    }

    private static void rejectSelfVote(QueueEntry entry, Participant actor) {
        if (actor.equals(entry.addedBy()))
            throw new QueueException(403, "SELF_VOTE", "You cannot upvote a song you added.");
    }

    public Snapshot snapshot(Connection c, int roomId, int maxWait, Participant viewer) throws SQLException {
        List<EntryView> views = rankQueue(dao.listQueued(c, roomId, viewer), clock.instant(), maxWait)
                .stream().map(r -> {
                    QueueEntry e = r.entry();
                    return new EntryView(e.queueId(), e.songId(), e.spotifyUri(), e.title(), e.artist(),
                            e.albumArtUrl(), e.durationMs(), e.addedByName(), e.addedAt().toString(),
                            e.voteCount(), e.viewerUpvoted(), viewer != null && viewer.equals(e.addedBy()),
                            r.score(), r.overdue(), e.hostPosition() != null);
                }).toList();
        return new Snapshot(roomId, maxWait, views);
    }

    @FunctionalInterface private interface Work<T> {
        T run(Connection c, int maxWait) throws SQLException;
    }

    private <T> T transact(int roomId, Participant actor, Work<T> work) throws SQLException {
        if (roomId <= 0) throw new QueueException(400, "INVALID_ROOM", "Invalid room ID.");
        if (actor == null) throw new QueueException(401, "LOGIN_REQUIRED", "An active session is required.");
        ReentrantLock lock = getLock(roomId);
        lock.lock();
        try (Connection c = dao.connect()) {
            // READ_COMMITTED ensures fresh state after waiting on a row lock.
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            c.setAutoCommit(false);
            try {
                int maxWait = dao.lockRoom(c, roomId);
                dao.requireMember(c, roomId, actor);
                T result = work.run(c, maxWait);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try { c.rollback(); } catch (SQLException rollbackFailure) { failure.addSuppressed(rollbackFailure); }
                throw failure;
            }
        } finally {
            lock.unlock();
        }
    }

    private void publish(int roomId) {
        try { publishRoomState.accept(roomId); }
        catch (RuntimeException failure) {
            // The database is committed: reporting a failed write would invite a duplicate retry.
            LOG.log(System.Logger.Level.ERROR, "Queue saved; room notification failed for " + roomId, failure);
        }
    }

    public static final class QueueException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final int status;
        public final String code;
        public QueueException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }
}
