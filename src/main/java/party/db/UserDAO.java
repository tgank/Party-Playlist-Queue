package party.db;

import party.model.GuestSession;
import party.model.User;

import java.sql.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class UserDAO {

    public User findByUsername(String username) throws SQLException {
        String sql = "SELECT user_id, username, password_hash, spotify_access_token, " +
                     "spotify_refresh_token, token_expires_at, created_at " +
                     "FROM users WHERE username = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapUser(rs);
                }
            }
        }
        return null;
    }

    public User findById(int userId) throws SQLException {
        String sql = "SELECT user_id, username, password_hash, spotify_access_token, " +
                     "spotify_refresh_token, token_expires_at, created_at " +
                     "FROM users WHERE user_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapUser(rs);
                }
            }
        }
        return null;
    }

    public GuestSession findGuestById(String guestId) throws SQLException {
        String sql = "SELECT guest_id, display_name, created_at FROM guest_sessions WHERE guest_id = ?";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, guestId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    GuestSession gs = new GuestSession();
                    gs.setGuestId(rs.getString("guest_id"));
                    gs.setDisplayName(rs.getString("display_name"));
                    gs.setCreatedAt(rs.getObject("created_at", java.time.LocalDateTime.class));
                    return gs;
                }
            }
        }
        return null;
    }

    public User createUserWithOptionalGuestMigration(String username, String passwordHash, String activeGuestId)
            throws SQLException {
        String insertUserSql = "INSERT INTO users (username, password_hash) VALUES (?, ?)";

        try (Connection conn = DBConnection.getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                int newUserId;
                try (PreparedStatement ps = conn.prepareStatement(insertUserSql, Statement.RETURN_GENERATED_KEYS)) {
                    ps.setString(1, username);
                    ps.setString(2, passwordHash);
                    ps.executeUpdate();
                    try (ResultSet keys = ps.getGeneratedKeys()) {
                        if (!keys.next()) {
                            throw new SQLException("Creating user failed, no ID obtained.");
                        }
                        newUserId = keys.getInt(1);
                    }
                }

                if (activeGuestId != null && !activeGuestId.isBlank()) {
                    migrateGuestData(conn, activeGuestId, newUserId);
                }

                conn.commit();
                return findById(newUserId);
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(originalAutoCommit);
            }
        }
    }

    private void migrateGuestData(Connection conn, String guestId, int userId) throws SQLException {
        String updateMemberships = "UPDATE room_memberships SET user_id = ?, guest_id = NULL WHERE guest_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(updateMemberships)) {
            ps.setInt(1, userId);
            ps.setString(2, guestId);
            ps.executeUpdate();
        }

        String updateQueueEntries = "UPDATE queue_entries SET added_by_user_id = ?, added_by_guest_id = NULL " +
                                    "WHERE added_by_guest_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(updateQueueEntries)) {
            ps.setInt(1, userId);
            ps.setString(2, guestId);
            ps.executeUpdate();
        }

        String updateVotes = "UPDATE votes SET user_id = ?, guest_id = NULL WHERE guest_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(updateVotes)) {
            ps.setInt(1, userId);
            ps.setString(2, guestId);
            ps.executeUpdate();
        }

        String deleteGuest = "DELETE FROM guest_sessions WHERE guest_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(deleteGuest)) {
            ps.setString(1, guestId);
            ps.executeUpdate();
        }
    }

    public GuestSession createGuest(String guestId, String displayName) throws SQLException {
        String sql = "INSERT INTO guest_sessions (guest_id, display_name) VALUES (?, ?)";
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, guestId);
            ps.setString(2, displayName);
            ps.executeUpdate();
        }
        return findGuestById(guestId);
    }

    public List<Map<String, Object>> getUserStats(int userId) throws SQLException {
        String sql = "SELECT us.stat_id, us.room_id, r.room_code, us.total_songs_listened, " +
                     "us.total_minutes_listened, us.songs_queued_count, us.session_ended_at " +
                     "FROM user_stats us " +
                     "JOIN rooms r ON us.room_id = r.room_id " +
                     "WHERE us.user_id = ? " +
                     "ORDER BY us.session_ended_at DESC";
        List<Map<String, Object>> statsList = new ArrayList<>();
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new HashMap<>();
                    row.put("statId", rs.getInt("stat_id"));
                    row.put("roomId", rs.getInt("room_id"));
                    row.put("roomCode", rs.getString("room_code"));
                    row.put("totalSongsListened", rs.getInt("total_songs_listened"));
                    row.put("totalMinutesListened", rs.getInt("total_minutes_listened"));
                    row.put("songsQueuedCount", rs.getInt("songs_queued_count"));
                    row.put("sessionEndedAt", rs.getObject("session_ended_at", java.time.LocalDateTime.class).toString() + "Z");
                    statsList.add(row);
                }
            }
        }
        return statsList;
    }

    private User mapUser(ResultSet rs) throws SQLException {
        User u = new User();
        u.setUserId(rs.getInt("user_id"));
        u.setUsername(rs.getString("username"));
        u.setPasswordHash(rs.getString("password_hash"));
        u.setSpotifyAccessToken(rs.getString("spotify_access_token"));
        u.setSpotifyRefreshToken(rs.getString("spotify_refresh_token"));
        u.setTokenExpiresAt(rs.getObject("token_expires_at", java.time.LocalDateTime.class));
        u.setCreatedAt(rs.getObject("created_at", java.time.LocalDateTime.class));
        return u;
    }
}
