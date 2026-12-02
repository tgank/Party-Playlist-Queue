package party.live;

import com.partyqueue.queue.*;
import jakarta.servlet.*;
import jakarta.servlet.annotation.WebListener;
import java.sql.*;

import java.util.*;
import java.util.concurrent.*;
import party.db.DBConnection;
import party.host.HostService;
import party.spotify.*;
import party.statistics.StatisticsDAO;
import party.statistics.StatisticsService;
import java.time.LocalDateTime;

@WebListener
public final class RoomRuntime implements ServletContextListener {
    static final String KEY = RoomRuntime.class.getName();
    final ExecutorService deliveries = Executors.newFixedThreadPool(4);
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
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
                        OR (status='PAUSED_NO_HOST' AND paused_at <= UTC_TIMESTAMP(3) - INTERVAL 10 MINUTE))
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
        try (var p = c.prepareStatement("""
                SELECT m.user_id,r.closed_at FROM room_memberships m JOIN rooms r USING(room_id)
                WHERE m.room_id=? AND m.user_id IS NOT NULL AND m.left_at IS NULL
                """)) {
            p.setInt(1, roomId);
            try (var r = p.executeQuery()) {
                while (r.next()) statistics.finalizeUserStatistics(c, roomId, r.getInt(1),
                        r.getObject(2, LocalDateTime.class));
            }
        }
    }

    private static void update(Connection c, int id, String sql) throws SQLException {
        try (var p = c.prepareStatement(sql)) { p.setInt(1, id); p.executeUpdate(); }
    }

    @Override public void contextDestroyed(ServletContextEvent event) {
        timer.shutdownNow();
        deliveries.shutdownNow();
    }
}
