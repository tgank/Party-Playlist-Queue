package party.host;

/**
 * PROPOSED contract with Tali (member 3). SpotifyClient can implement this directly.
 * Every method uses the given user's stored Spotify tokens (refreshing them if needed).
 */
public interface PlaybackGateway {
    /** True if the user has Spotify connected with a Premium account (allowed to host). */
    boolean isEligibleHost(int userId) throws PlaybackException;

    /** Starts the given track on the user's active Spotify device. */
    void play(int userId, String spotifyUri) throws PlaybackException;

    void pause(int userId) throws PlaybackException;

    void resume(int userId) throws PlaybackException;
}
