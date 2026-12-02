package party.room;

import com.partyqueue.queue.Participant;
import com.partyqueue.queue.QueueService.QueueException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;

public final class RoomDAO {
    public record RoomRow(int id, String code, String status, Integer host, LocalDateTime closedAt,
                          int maxWaitMinutes) {
        public boolean closed() { return "CLOSED".equals(status); }
    }

    Integer findByCode(Connection c, String code) throws SQLException {
        try (var p = c.prepareStatement("SELECT room_id FROM rooms WHERE room_code=?")) {
            p.setString(1, code);
            try (var r = p.executeQuery()) { return r.next() ? r.getInt(1) : null; }
        }
    }

    RoomRow requireRoom(Connection c, int id, boolean lock) throws SQLException {
        try (var p = c.prepareStatement("""
                SELECT room_id,room_code,status,host_user_id,closed_at,max_wait_time_minutes FROM rooms WHERE room_id=?
                """ + (lock ? " FOR UPDATE" : ""))) {
            p.setInt(1, id);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new QueueException(404, "ROOM_NOT_FOUND", "This room does not exist.");
                return new RoomRow(r.getInt(1), r.getString(2), r.getString(3),
                        r.getObject(4, Integer.class), r.getObject(5, LocalDateTime.class), r.getInt(6));
            }
        }
    }

    int create(Connection c, String code, int host) throws SQLException {
        try (var p = c.prepareStatement("INSERT INTO rooms (room_code,host_user_id) VALUES (?,?)",
                Statement.RETURN_GENERATED_KEYS)) {
            p.setString(1, code);
            p.setInt(2, host);
            p.executeUpdate();
            try (var r = p.getGeneratedKeys()) {
                if (!r.next()) throw new SQLException("Room insert returned no key");
                return r.getInt(1);
            }
        }
    }

    boolean join(Connection c, int room, Participant actor) throws SQLException {
        String identity = actor.userId() == null ? "guest_id" : "user_id";
        try (var p = c.prepareStatement("SELECT left_at IS NULL FROM room_memberships WHERE room_id=? AND " + identity + "=?")) {
            p.setInt(1, room);
            p.setObject(2, actor.userId() == null ? actor.guestId() : actor.userId());
            try (var r = p.executeQuery()) {
                if (r.next() && r.getBoolean(1)) return false;
            }
        }
        try (var p = c.prepareStatement("""
                INSERT INTO room_memberships (room_id,user_id,guest_id) VALUES (?,?,?)
                ON DUPLICATE KEY UPDATE left_at=NULL
                """)) {
            p.setInt(1, room);
            p.setObject(2, actor.userId());
            p.setString(3, actor.guestId());
            p.executeUpdate();
            return true;
        }
    }

    boolean leave(Connection c, int room, Participant actor, LocalDateTime when) throws SQLException {
        String identity = actor.userId() == null ? "guest_id" : "user_id";
        try (var p = c.prepareStatement("UPDATE room_memberships SET left_at=GREATEST(joined_at,?)"
                + " WHERE room_id=? AND " + identity + "=? AND left_at IS NULL")) {
            p.setObject(1, when);
            p.setInt(2, room);
            p.setObject(3, actor.userId() == null ? actor.guestId() : actor.userId());
            return p.executeUpdate() != 0;
        }
    }

    void membershipChanged(Connection c, int room, Integer leavingUser) throws SQLException {
        try (var p = c.prepareStatement("""
                UPDATE rooms SET state_version=state_version+1,last_active_at=UTC_TIMESTAMP(3),
                    backup_host_user_id=IF(backup_host_user_id=?,NULL,backup_host_user_id) WHERE room_id=?
                """)) {
            p.setObject(1, leavingUser);
            p.setInt(2, room);
            p.executeUpdate();
        }
    }

    boolean close(Connection c, int room, LocalDateTime now) throws SQLException {
        try (var p = c.prepareStatement("""
                UPDATE rooms SET status='CLOSED',is_active=FALSE,closed_at=?,last_active_at=?,
                    state_version=state_version+1 WHERE room_id=? AND is_active=TRUE
                """)) {
            p.setObject(1, now);
            p.setObject(2, now);
            p.setInt(3, room);
            if (p.executeUpdate() == 0) return false;
        }
        try (var p = c.prepareStatement("""
                UPDATE queue_entries SET playback_status='PLAYED',playback_ended_at=?
                WHERE room_id=? AND playback_status='PLAYING'
                """)) {
            p.setObject(1, now);
            p.setInt(2, room);
            return p.executeUpdate() != 0;
        }
    }

    Integer currentMemberUser(Connection c, int room, int member) throws SQLException {
        try (var p = c.prepareStatement("""
                SELECT user_id FROM room_memberships WHERE room_id=? AND membership_id=? AND left_at IS NULL
                """)) {
            p.setInt(1, room);
            p.setInt(2, member);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new QueueException(404, "NOT_MEMBER", "That member is no longer in the room.");
                Integer user = r.getObject(1, Integer.class);
                if (user == null) throw new QueueException(409, "SPOTIFY_REQUIRED", "The member needs a connected Spotify account.");
                return user;
            }
        }
    }
}
