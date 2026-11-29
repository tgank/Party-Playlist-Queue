package party.spotify;

/**
 * Where Spotify tokens are saved. The real app uses JdbcSpotifyTokenStore
 * (the users table); unit tests use an in-memory version so they don't need MySQL.
 */
public interface SpotifyTokenStore {

    /** Returns the user's saved tokens, or null if they never connected Spotify. */
    SpotifyTokens load(int userId) throws SpotifyStoreException;

    /** Saves (or overwrites) the user's tokens. */
    void save(int userId, SpotifyTokens tokens) throws SpotifyStoreException;

    /** Removes the user's tokens (used when Spotify revokes them). */
    void clear(int userId) throws SpotifyStoreException;

    /** Wraps SQLException so callers don't need java.sql imports. */
    class SpotifyStoreException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public SpotifyStoreException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
