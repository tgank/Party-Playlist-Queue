package party.room;

import com.google.gson.JsonObject;
import com.partyqueue.queue.Participant;
import com.partyqueue.queue.QueueService;
import com.partyqueue.queue.QueueService.QueueException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import party.db.DBConnection;
import party.live.RoomRuntime;
import party.live.RoomSocket;
import party.model.Room;
import party.model.RoomStatus;
import party.spotify.SpotifyClient;
import party.spotify.SpotifyException;
import party.statistics.StatisticsDAO;
import party.statistics.StatisticsService;
import party.statistics.StatisticsService.SummaryResponse;

public final class RoomService {
    public record Invite(int roomId, String joinCode, String joinUrl) {}
    private record JoinResult(JsonObject state, boolean changed) {}
    private record LeaveResult(SummaryResponse summary, boolean hostLeft) {}
    private record CloseResult(SummaryResponse summary, boolean wasPlaying) {}

    private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final RoomDAO rooms = new RoomDAO();
    private final StatisticsService stats = new StatisticsService(new StatisticsDAO());
    private final RoomRuntime runtime;

    public RoomService(RoomRuntime runtime) { this.runtime = runtime; }

    public Invite create(int user, String contextPath) throws SQLException {
        if (!SpotifyClient.getInstance().isConnected(user)) {
            throw new QueueException(403, "SPOTIFY_REQUIRED", "Connect your Spotify Premium account first.");
        }
        for (int attempt = 0; attempt < 8; attempt++) {
            var code = new StringBuilder(6);
            for (int i = 0; i < 6; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            String joinCode = code.toString();
            try {
                return DBConnection.inTransaction(c -> {
                    int id = rooms.create(c, joinCode, user);
                    rooms.join(c, id, Participant.user(user));
                    return new Invite(id, joinCode, contextPath + "/room.html?code=" + joinCode);
                });
            } catch (SQLException e) {
                if (e.getErrorCode() != 1062) throw e;
            }
        }
        throw new QueueException(503, "CODE_UNAVAILABLE", "Couldn't allocate a room code. Please retry.");
    }

    public JsonObject join(String code, Participant actor) throws SQLException {
        if (code == null || !code.matches("[A-Za-z0-9]{6}")) {
            throw new QueueException(400, "INVALID_CODE", "Enter a six-character room code.");
        }
        Integer id;
        try (var c = DBConnection.getConnection()) { id = rooms.findByCode(c, code); }
        if (id == null) throw new QueueException(404, "ROOM_NOT_FOUND", "This room does not exist.");
        var result = locked(id, c -> {
            requireOpen(rooms.requireRoom(c, id, true));
            boolean changed = rooms.join(c, id, actor);
            if (changed) rooms.membershipChanged(c, id, null);
            return new JoinResult(runtime.snapshot(c, id, actor), changed);
        });
        if (result.changed()) RoomSocket.publish(id, "membersUpdated");
        return result.state();
    }

    public JsonObject state(int id, Participant actor) throws SQLException {
        return locked(id, c -> {
            rooms.requireRoom(c, id, false);
            return runtime.snapshot(c, id, actor);
        });
    }

    public RoomDAO.RoomRow currentRoom(int id, Participant actor) throws SQLException {
        try (var c = DBConnection.getConnection()) {
            var room = rooms.requireRoom(c, id, false);
            runtime.requireMember(c, id, actor);
            requireOpen(room);
            return room;
        }
    }

    public Integer memberUser(int id, int member) throws SQLException {
        try (var c = DBConnection.getConnection()) { return rooms.currentMemberUser(c, id, member); }
    }

    public SummaryResponse leave(int id, Participant actor) throws SQLException {
        var result = locked(id, c -> {
            var room = rooms.requireRoom(c, id, true);
            var now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
            if (rooms.leave(c, id, actor, now) && !room.closed()) {
                rooms.membershipChanged(c, id, actor.userId());
                if (actor.userId() != null) stats.finalizeUserStatistics(c, id, actor.userId(), now);
            }
            return new LeaveResult(summary(c, room, actor, now),
                    !room.closed() && actor.userId() != null && actor.userId().equals(room.host()));
        });
        if (result.hostLeft()) runtime.host().handleHostDisconnect(id, actor.userId(), () -> true);
        RoomSocket.publish(id, "membersUpdated");
        return result.summary();
    }

    public SummaryResponse close(int id, int user) throws SQLException {
        var result = locked(id, c -> {
            var room = rooms.requireRoom(c, id, true);
            if (!Integer.valueOf(user).equals(room.host())) {
                throw new QueueException(403, "NOT_HOST", "Only the host can end the room.");
            }
            requireOpen(room);
            runtime.requireMember(c, id, Participant.user(user));
            var now = LocalDateTime.now(ZoneOffset.UTC);
            boolean wasPlaying = rooms.close(c, id, now);
            var closed = rooms.requireRoom(c, id, false);
            stats.finalizeRoomStatistics(c, id, closed.closedAt());
            return new CloseResult(summary(c, closed, Participant.user(user), closed.closedAt()), wasPlaying);
        });
        runtime.host().forgetRoom(id);
        RoomSocket.publish(id, "roomClosed");
        if (result.wasPlaying()) {
            try { SpotifyClient.getInstance().pause(user); }
            catch (SpotifyException | IllegalStateException ignored) {
                // The room is already closed even if the host's Spotify device became unavailable.
            }
        }
        return result.summary();
    }

    public SummaryResponse summary(int id, Participant actor) throws SQLException {
        return locked(id, c -> {
            var room = rooms.requireRoom(c, id, false);
            return summary(c, room, actor, LocalDateTime.now(ZoneOffset.UTC));
        });
    }

    private SummaryResponse summary(Connection c, RoomDAO.RoomRow row, Participant actor, LocalDateTime now)
            throws SQLException {
        Room room = new Room();
        room.setRoomId(row.id());
        room.setRoomCode(row.code());
        room.setStatus(RoomStatus.valueOf(row.status()));
        room.setClosedAt(row.closedAt());
        room.setMaxWaitTimeMinutes(row.maxWaitMinutes());
        try {
            return stats.getSummary(c, room, actor.userId(), actor.guestId(), now);
        } catch (SecurityException e) {
            throw new QueueException(403, "NOT_MEMBER", "Join the room to view its summary.");
        }
    }

    private static void requireOpen(RoomDAO.RoomRow room) {
        if (room.closed()) throw new QueueException(409, "ROOM_CLOSED", "This room has ended.");
    }

    private static <T> T locked(int id, DBConnection.TransactionWork<T> work) throws SQLException {
        var lock = QueueService.getLock(id);
        lock.lock();
        try { return DBConnection.inTransaction(work); }
        finally { lock.unlock(); }
    }
}
