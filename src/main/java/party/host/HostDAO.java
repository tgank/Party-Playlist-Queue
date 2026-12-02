package party.host;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import party.model.PlaybackStatus;
import party.model.QueueEntry;
import party.model.Room;
import party.model.RoomStatus;

/** MySQL implementation of HostStore. Uses the schema in database/schema.sql. */
public class HostDAO implements HostStore {

    private static final String ENTRY_COLUMNS =
        "queue_id, room_id, song_id, added_by_user_id, added_by_guest_id, added_at, "
        + "playback_status, playback_started_at, playback_ended_at";

    @Override
    public Room loadRoomForUpdate(Connection c, int roomId) throws SQLException {
        String sql = "SELECT room_id, room_code, host_user_id, backup_host_user_id, max_wait_time_minutes, "
            + "status, is_active, paused_at, created_at, last_active_at, closed_at, state_version "
            + "FROM rooms WHERE room_id = ? FOR UPDATE";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                Room room = new Room();
                room.setRoomId(rs.getInt("room_id"));
                room.setRoomCode(rs.getString("room_code"));
                room.setHostUserId(rs.getObject("host_user_id", Integer.class));
                room.setBackupHostUserId(rs.getObject("backup_host_user_id", Integer.class));
                room.setMaxWaitTimeMinutes(rs.getInt("max_wait_time_minutes"));
                room.setStatus(RoomStatus.valueOf(rs.getString("status")));
                room.setActive(rs.getBoolean("is_active"));
                room.setPausedAt(rs.getObject("paused_at", LocalDateTime.class));
                room.setCreatedAt(rs.getObject("created_at", LocalDateTime.class));
                room.setLastActiveAt(rs.getObject("last_active_at", LocalDateTime.class));
                room.setClosedAt(rs.getObject("closed_at", LocalDateTime.class));
                room.setStateVersion(rs.getLong("state_version"));
                return room;
            }
        }
    }

    @Override
    public Integer findCurrentMembershipId(Connection c, int roomId, int userId) throws SQLException {
        String sql = "SELECT membership_id FROM room_memberships "
            + "WHERE room_id = ? AND user_id = ? AND left_at IS NULL";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            ps.setInt(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : null;
            }
        }
    }

    @Override
    public MemberRef findMember(Connection c, int roomId, int membershipId) throws SQLException {
        String sql = "SELECT membership_id, user_id, guest_id, left_at FROM room_memberships "
            + "WHERE room_id = ? AND membership_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            ps.setInt(2, membershipId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new MemberRef(rs.getInt("membership_id"),
                    rs.getObject("user_id", Integer.class),
                    rs.getString("guest_id"),
                    rs.getObject("left_at", LocalDateTime.class) == null);
            }
        }
    }

    @Override
    public QueueEntry findPlaying(Connection c, int roomId) throws SQLException {
        String sql = "SELECT " + ENTRY_COLUMNS + " FROM queue_entries "
            + "WHERE room_id = ? AND playback_status = 'PLAYING' FOR UPDATE";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapEntry(rs) : null;
            }
        }
    }

    @Override
    public QueueEntry findEntry(Connection c, int roomId, int queueId) throws SQLException {
        String sql = "SELECT " + ENTRY_COLUMNS + " FROM queue_entries "
            + "WHERE room_id = ? AND queue_id = ? FOR UPDATE";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            ps.setInt(2, queueId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapEntry(rs) : null;
            }
        }
    }

    @Override
    public String findSpotifyUri(Connection c, int queueId) throws SQLException {
        String sql = "SELECT s.spotify_uri FROM queue_entries q "
            + "JOIN songs s ON s.song_id = q.song_id WHERE q.queue_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, queueId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    @Override
    public void finishPlaying(Connection c, int queueId, PlaybackStatus endStatus, LocalDateTime at)
            throws SQLException {
        if (endStatus != PlaybackStatus.PLAYED && endStatus != PlaybackStatus.SKIPPED) {
            throw new IllegalArgumentException("A playing song can only end as PLAYED or SKIPPED");
        }
        String sql = "UPDATE queue_entries SET playback_status = ?, playback_ended_at = ? "
            + "WHERE queue_id = ? AND playback_status = 'PLAYING'";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, endStatus.name());
            ps.setObject(2, at);
            ps.setInt(3, queueId);
            expectOneRow(ps.executeUpdate(), "finish playing entry " + queueId);
        }
    }

    @Override
    public void startPlaying(Connection c, int queueId, LocalDateTime at) throws SQLException {
        String sql = "UPDATE queue_entries SET playback_status = 'PLAYING', playback_started_at = ?, "
            + "playback_ended_at = NULL WHERE queue_id = ? AND playback_status = 'QUEUED'";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, at);
            ps.setInt(2, queueId);
            expectOneRow(ps.executeUpdate(), "start entry " + queueId);
        }
    }

    @Override
    public void removeQueued(Connection c, int queueId) throws SQLException {
        String sql = "UPDATE queue_entries SET playback_status = 'REMOVED' "
            + "WHERE queue_id = ? AND playback_status = 'QUEUED'";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setInt(1, queueId);
            expectOneRow(ps.executeUpdate(), "remove entry " + queueId);
        }
    }

    @Override
    public void markLeft(Connection c, int membershipId, LocalDateTime at) throws SQLException {
        // GREATEST keeps the CHECK (left_at >= joined_at) true even if someone is removed
        // in the same second they joined and the driver drops milliseconds.
        String sql = "UPDATE room_memberships SET left_at = GREATEST(?, joined_at) "
            + "WHERE membership_id = ? AND left_at IS NULL";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, at);
            ps.setInt(2, membershipId);
            expectOneRow(ps.executeUpdate(), "mark member left " + membershipId);
        }
        try (var p = c.prepareStatement("""
                SELECT room_id,user_id,left_at FROM room_memberships WHERE membership_id=? AND user_id IS NOT NULL
                """)) {
            p.setInt(1, membershipId);
            try (var rs = p.executeQuery()) {
                if (rs.next()) new party.statistics.StatisticsService(new party.statistics.StatisticsDAO())
                        .finalizeUserStatistics(c, rs.getInt(1), rs.getInt(2), rs.getObject(3, LocalDateTime.class));
            }
        }
    }

    @Override
    public void setHost(Connection c, int roomId, Integer hostUserId, LocalDateTime pausedAt)
            throws SQLException {
        // One UPDATE per case so the rooms CHECK constraint (status/host/paused_at) always holds.
        if (hostUserId != null) {
            String sql = "UPDATE rooms SET host_user_id = ?, status = 'ACTIVE', paused_at = NULL "
                + "WHERE room_id = ? AND is_active = TRUE";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setInt(1, hostUserId);
                ps.setInt(2, roomId);
                expectOneRow(ps.executeUpdate(), "set host for room " + roomId);
            }
        } else {
            String sql = "UPDATE rooms SET host_user_id = NULL, status = 'PAUSED_NO_HOST', paused_at = ? "
                + "WHERE room_id = ? AND is_active = TRUE";
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setObject(1, pausedAt);
                ps.setInt(2, roomId);
                expectOneRow(ps.executeUpdate(), "pause room " + roomId);
            }
        }
    }

    @Override
    public void setBackup(Connection c, int roomId, Integer backupUserId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE rooms SET backup_host_user_id = ? WHERE room_id = ?")) {
            if (backupUserId == null) ps.setNull(1, Types.INTEGER); else ps.setInt(1, backupUserId);
            ps.setInt(2, roomId);
            expectOneRow(ps.executeUpdate(), "set backup for room " + roomId);
        }
    }

    @Override
    public void setMaxWait(Connection c, int roomId, int minutes) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE rooms SET max_wait_time_minutes = ? WHERE room_id = ?")) {
            ps.setInt(1, minutes);
            ps.setInt(2, roomId);
            expectOneRow(ps.executeUpdate(), "set max wait for room " + roomId);
        }
    }

    @Override
    public void bumpVersion(Connection c, int roomId, LocalDateTime activityAt) throws SQLException {
        String sql = activityAt == null
            ? "UPDATE rooms SET state_version = state_version + 1 WHERE room_id = ?"
            : "UPDATE rooms SET state_version = state_version + 1, last_active_at = ? WHERE room_id = ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            int i = 1;
            if (activityAt != null) ps.setObject(i++, activityAt);
            ps.setInt(i, roomId);
            expectOneRow(ps.executeUpdate(), "bump version for room " + roomId);
        }
    }

    private static QueueEntry mapEntry(ResultSet rs) throws SQLException {
        QueueEntry e = new QueueEntry();
        e.setQueueId(rs.getInt("queue_id"));
        e.setRoomId(rs.getInt("room_id"));
        e.setSongId(rs.getInt("song_id"));
        e.setAddedByUserId(rs.getObject("added_by_user_id", Integer.class));
        e.setAddedByGuestId(rs.getString("added_by_guest_id"));
        e.setAddedAt(rs.getObject("added_at", LocalDateTime.class));
        e.setPlaybackStatus(PlaybackStatus.valueOf(rs.getString("playback_status")));
        e.setPlaybackStartedAt(rs.getObject("playback_started_at", LocalDateTime.class));
        e.setPlaybackEndedAt(rs.getObject("playback_ended_at", LocalDateTime.class));
        return e;
    }

    /** A write that should touch exactly one row but didn't means the state changed underneath us. */
    private static void expectOneRow(int updated, String what) throws SQLException {
        if (updated != 1) throw new SQLException("Expected 1 row for: " + what + " (got " + updated + ")");
    }
}
