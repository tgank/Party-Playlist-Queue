package party.live;

import com.partyqueue.queue.*;
import jakarta.servlet.*;
import jakarta.servlet.annotation.WebListener;
import java.sql.*;

import java.util.*;
import java.util.concurrent.*;
import party.db.DBConnection;
import party.host.HostService;
import party.host.HostException;
import party.spotify.*;
import party.statistics.StatisticsDAO;
import party.statistics.StatisticsService;
import java.time.LocalDateTime;
import com.google.gson.JsonObject;

@WebListener
public final class RoomRuntime implements ServletContextListener {
    static final String KEY = RoomRuntime.class.getName();
    final ExecutorService deliveries = Executors.newFixedThreadPool(4);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService playbackTimer = Executors.newSingleThreadScheduledExecutor();
    private final Map<Integer, Progress> progress = new ConcurrentHashMap<>();
    private final Map<Integer, Long> playbackRetryAt = new HashMap<>();

    record Progress(int queueId, int hostId, int progressMs, boolean playing, long sampledAt) {
        int estimate() {
            return progressMs + (playing ? (int) Math.max(0, System.currentTimeMillis() - sampledAt) : 0);
        }
    }

    private record Playing(int roomId, int hostId, int queueId, String uri, int durationMs, long startedMs) {}

    int currentProgress(int roomId, int queueId, Integer hostId, long startedMs, int duration, boolean paused) {
        Progress sample = progress.get(roomId);
        if (sample != null && sample.queueId() == queueId && hostId != null && sample.hostId() == hostId) {
            return Math.min(duration, paused ? sample.progressMs() : sample.estimate());
        }
        return paused || startedMs == 0 ? 0 : (int) Math.min(duration, Math.max(0, System.currentTimeMillis() - startedMs));
    }
    // A brief grace period lets refreshes and temporary network drops reconnect.
    void hostDisconnected(int roomId, int userId) {
        if (timer.isShutdown()) return;
        timer.schedule(() -> {
            try {
                host.handleHostDisconnect(roomId, userId, () -> !RoomSocket.connected(roomId, userId));
            } catch (RuntimeException failure) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR,
                        "Host disconnect failed for room " + roomId, failure);
            }
        }, 10, TimeUnit.SECONDS);
    }

    private final Map<Integer, List<QueueService.EntryView>> lastRank = new HashMap<>();
    HostService host;
    QueueDAO dao;
    QueueService queue;

    public static RoomRuntime from(ServletContext context) {
        return (RoomRuntime) context.getAttribute(KEY);
    }

    public JsonObject snapshot(Connection c, int roomId, Participant viewer) throws SQLException {
        return RoomSocket.snapshot(c, this, roomId, viewer, "roomState");
    }

    public void requireMember(Connection c, int roomId, Participant viewer) throws SQLException {
        dao.requireMember(c, roomId, viewer);
    }

    public HostService host() { return host; }
    public QueueService queue() { return queue; }

    @Override public void contextInitialized(ServletContextEvent event) {
        var context = event.getServletContext();
        try {
            dao = new QueueDAO(DBConnection.dataSource());
        } catch (SQLException e) { throw new IllegalStateException("Room database unavailable", e); }
        queue = new QueueService(dao, id -> RoomSocket.publish(id, "queueUpdated"));
        host = new HostService(QueueService::getLock, new SpotifyPlaybackGateway(),
            (c, room, now) -> {
                var ranked = queue.snapshot(c, room.getRoomId(), room.getMaxWaitTimeMinutes(), null).queue();
                return ranked.isEmpty() ? null : ranked.get(0).queueId();
            }, (id, type, payload) -> RoomSocket.publish(id, type));
        context.setAttribute(HostService.ATTRIBUTE, host);
        context.setAttribute(KEY, this);
        timer.scheduleWithFixedDelay(() -> {
            try { sweep(context); }
            catch (Exception e) { context.log("Room maintenance failed", e); }
        }, 30, 30, TimeUnit.SECONDS);
        playbackTimer.scheduleWithFixedDelay(() -> {
            try { pollPlayback(); }
            catch (Exception e) { context.log("Playback monitoring failed", e); }
        }, 3, 3, TimeUnit.SECONDS);
    }

    private void pollPlayback() throws SQLException {
        var playing = new ArrayList<Playing>();
        try (var c = DBConnection.getConnection();
             var p = c.prepareStatement("""
                     SELECT r.room_id,r.host_user_id,q.queue_id,s.spotify_uri,s.duration_ms,q.playback_started_at
                     FROM rooms r JOIN queue_entries q USING(room_id) JOIN songs s USING(song_id)
                     WHERE r.status='ACTIVE' AND q.playback_status='PLAYING' AND q.playback_started_at IS NOT NULL
                     """); var rs = p.executeQuery()) {
            while (rs.next()) playing.add(new Playing(rs.getInt(1), rs.getInt(2), rs.getInt(3),
                    rs.getString(4), rs.getInt(5),
                    rs.getObject(6, LocalDateTime.class).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()));
        }

        var ids = new HashSet<Integer>();
        for (var track : playing) {
            if (Thread.currentThread().isInterrupted()) return;
            int id = track.roomId();
            ids.add(id);
            long now = System.currentTimeMillis();
            if (host.isPaused(id) || now < playbackRetryAt.getOrDefault(id, 0L)) continue;
            try {
                var spotify = SpotifyClient.getInstance().getPlayback(track.hostId());
                var last = progress.get(id);
                boolean match = spotify != null && track.uri().equals(spotify.trackUri);
                if (match && spotify.isPlaying) {
                    progress.put(id, new Progress(track.queueId(), track.hostId(), spotify.progressMs, true, now));
                    continue;
                }
                boolean likelyFinished = last != null && last.queueId() == track.queueId()
                        && last.hostId() == track.hostId() && last.estimate() >= track.durationMs() - 500;
                boolean trackEnded = !match || spotify.progressMs <= 500
                        || spotify.progressMs >= track.durationMs() - 500;
                // The grace period avoids acting on a previous track while Spotify accepts a play request.
                if (trackEnded && now - track.startedMs() > 5_000
                        && (likelyFinished || (last == null && now - track.startedMs() >= track.durationMs()))) {
                    host.advanceAfterPlayback(id, track.hostId(), track.queueId());
                    progress.remove(id);
                } else if (match) {
                    progress.put(id, new Progress(track.queueId(), track.hostId(), spotify.progressMs, false, now));
                }
            } catch (SpotifyException | IllegalStateException e) {
                playbackRetryAt.put(id, now + 30_000);
            } catch (HostException e) {
                if (e.getStatus() >= 500) playbackRetryAt.put(id, now + 30_000);
            }
        }
        progress.keySet().retainAll(ids);
        playbackRetryAt.keySet().retainAll(ids);
    }

    private void sweep(ServletContext context) throws SQLException {
        var ids = new HashSet<Integer>();
        try (var c = DBConnection.getConnection(); var p = c.prepareStatement(
                "SELECT room_id FROM rooms WHERE is_active=TRUE"); var r = p.executeQuery()) {
            while (r.next()) ids.add(r.getInt(1));
        }
        lastRank.keySet().retainAll(ids);
        for (int id : ids) {
            if (Thread.currentThread().isInterrupted()) return;
            try { maintain(id); }
            catch (Exception e) { context.log("Room maintenance failed for " + id, e); }
        }
    }

    private void maintain(int id) throws SQLException {
        var lock = QueueService.getLock(id);
        lock.lock();
        record Tick(String event, List<QueueService.EntryView> rank) {}
        Tick tick;
        try {
            tick = DBConnection.inTransaction(c -> {
                try (var p = c.prepareStatement("""
                    SELECT max_wait_time_minutes, (last_active_at <= UTC_TIMESTAMP(3) - INTERVAL 12 HOUR
                        OR (status='PAUSED_NO_HOST' AND paused_at <= UTC_TIMESTAMP(3) - INTERVAL 10 MINUTE)
                        OR (last_active_at <= UTC_TIMESTAMP(3) - INTERVAL 30 MINUTE
                            AND NOT EXISTS (SELECT 1 FROM queue_entries q WHERE q.room_id=rooms.room_id
                                AND q.playback_status IN ('QUEUED','PLAYING'))))
                    FROM rooms WHERE room_id=? AND is_active=TRUE FOR UPDATE
                    """)) {
                    p.setInt(1, id);
                    try (var r = p.executeQuery()) {
                        if (!r.next()) return new Tick(null, List.of());
                        if (r.getBoolean(2)) {
                            update(c, id, "UPDATE rooms SET is_active=FALSE,status='CLOSED',closed_at=UTC_TIMESTAMP(3),state_version=state_version+1 WHERE room_id=?");
                            finalizeStatistics(c, id);
                            return new Tick("roomClosed", List.of());
                        }
                        var rank = queue.snapshot(c, id, r.getInt(1), null).queue();
                        if (rank.equals(lastRank.get(id))) return new Tick(null, rank);
                        update(c, id, "UPDATE rooms SET state_version=state_version+1 WHERE room_id=?");
                        return new Tick("queueUpdated", rank);
                    }
                }
            });
            lastRank.put(id, tick.rank());
            if ("roomClosed".equals(tick.event())) host.forgetRoom(id);
        } finally { lock.unlock(); }
        if (tick.event() != null) RoomSocket.publish(id, tick.event());
    }

    private static void finalizeStatistics(Connection c, int roomId) throws SQLException {
        var statistics = new StatisticsService(new StatisticsDAO());
        try (var p = c.prepareStatement("SELECT closed_at FROM rooms WHERE room_id=?")) {
            p.setInt(1, roomId);
            try (var r = p.executeQuery()) {
                if (r.next()) statistics.finalizeRoomStatistics(c, roomId, r.getObject(1, LocalDateTime.class));
            }
        }
    }

    private static void update(Connection c, int id, String sql) throws SQLException {
        try (var p = c.prepareStatement(sql)) { p.setInt(1, id); p.executeUpdate(); }
    }

    @Override public void contextDestroyed(ServletContextEvent event) {
        timer.shutdownNow();
        playbackTimer.shutdownNow();
        deliveries.shutdownNow();
    }
}
