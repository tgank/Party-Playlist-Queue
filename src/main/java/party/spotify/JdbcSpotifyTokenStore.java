package party.spotify;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import party.db.DBConnection;

/**
 * Reads/writes the Spotify columns of Kenzie's users table:
 *   spotify_access_token TEXT, spotify_refresh_token TEXT, token_expires_at DATETIME(3) (UTC)
 *
 * STATUS: PROPOSED. Kenzie's development guide says to "coordinate save-token
 * DAO methods with Jonathan." If Jonathan adds the three methods below to his
 * UserDAO, this class becomes a two-line adapter over UserDAO (or is deleted)
 * and SpotifyClient doesn't change, because it only sees SpotifyTokenStore.
 *
 * Transactions: each call is ONE single-statement read or write on its own
 * pooled connection (handoff "For a single read"). Token saves are deliberately
 * NOT part of a room transaction: a refreshed token must stay saved even if
 * the host action that triggered the refresh rolls back.
 */
public class JdbcSpotifyTokenStore implements SpotifyTokenStore {

    private static final String LOAD_SQL =
        "SELECT spotify_access_token, spotify_refresh_token, token_expires_at "
      + "FROM users WHERE user_id = ?";

    private static final String SAVE_SQL =
        "UPDATE users SET spotify_access_token = ?, spotify_refresh_token = ?, token_expires_at = ? "
      + "WHERE user_id = ?";

    private static final String CLEAR_SQL =
        "UPDATE users SET spotify_access_token = NULL, spotify_refresh_token = NULL, token_expires_at = NULL "
      + "WHERE user_id = ?";

    @Override
    public SpotifyTokens load(int userId) {
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(LOAD_SQL)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                String access = rs.getString("spotify_access_token");
                String refresh = rs.getString("spotify_refresh_token");
                LocalDateTime expires = rs.getObject("token_expires_at", LocalDateTime.class);
                if (access == null || refresh == null) return null;   // never connected
                return new SpotifyTokens(access, refresh,
                    expires == null ? null : expires.toInstant(ZoneOffset.UTC));
            }
        } catch (SQLException e) {
            throw new SpotifyStoreException("Could not load Spotify tokens for user " + userId, e);
        }
    }

    @Override
    public void save(int userId, SpotifyTokens tokens) {
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(SAVE_SQL)) {
            ps.setString(1, tokens.getAccessToken());
            ps.setString(2, tokens.getRefreshToken());
            ps.setObject(3, LocalDateTime.ofInstant(tokens.getExpiresAt(), ZoneOffset.UTC));
            ps.setInt(4, userId);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("No users row for user " + userId);
            }
        } catch (SQLException e) {
            throw new SpotifyStoreException("Could not save Spotify tokens for user " + userId, e);
        }
    }

    @Override
    public void clear(int userId) {
        try (Connection conn = DBConnection.getConnection();
             PreparedStatement ps = conn.prepareStatement(CLEAR_SQL)) {
            ps.setInt(1, userId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new SpotifyStoreException("Could not clear Spotify tokens for user " + userId, e);
        }
    }
}
