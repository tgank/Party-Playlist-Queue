package party.spotify;

import party.host.PlaybackException;
import party.host.PlaybackGateway;

/**
 * Implements Leen's party.host.PlaybackGateway on top of SpotifyClient.
 * This is what the app's startup code passes into HostService:
 *
 *   new HostService(roomLocks, new SpotifyPlaybackGateway(SpotifyClient.getInstance()),
 *                   nextSongPicker, roomEventPublisher);
 *
 * Every SpotifyException becomes a PlaybackException. The message is the
 * user-safe text (never a token), and the original exception is kept as the
 * cause, so HostServlet's log shows the real reason (NO_ACTIVE_DEVICE, PREMIUM_REQUIRED...).
 */
public class SpotifyPlaybackGateway implements PlaybackGateway {

    private final java.util.function.Supplier<SpotifyClient> client;

    public SpotifyPlaybackGateway() {
        this.client = SpotifyClient::getInstance;
    }

    public SpotifyPlaybackGateway(SpotifyClient client) {
        this.client = () -> client;
    }

    /**
     * "Allowed to host" = the user has Spotify tokens saved.
     *
     * Premium can't be checked here: Spotify's development mode no longer
     * returns the subscription type from /me (Feb 2026). A non-Premium host
     * gets PREMIUM_REQUIRED on their first play(), which Leen already turns
     * into a 502 + rollback. Team policy: only approve Premium accounts in the
     * Developer Dashboard (max 5 accounts).
     *
     * This is a database read only and never calls Spotify, because Leen calls
     * it inside the room lock in handleHostDisconnect.
     */
    @Override
    public boolean isEligibleHost(int userId) throws PlaybackException {
        try {
            return client.get().isConnected(userId);
        } catch (RuntimeException e) {   // SpotifyStoreException: database problem
            throw new PlaybackException("Couldn't check the Spotify connection.", e);
        }
    }

    @Override
    public void play(int userId, String spotifyUri) throws PlaybackException {
        try {
            client.get().play(userId, spotifyUri);
        } catch (SpotifyException e) {
            throw wrap(e);
        }
    }

    @Override
    public void pause(int userId) throws PlaybackException {
        try {
            client.get().pause(userId);
        } catch (SpotifyException e) {
            throw wrap(e);
        }
    }

    @Override
    public void resume(int userId) throws PlaybackException {
        try {
            client.get().resume(userId);
        } catch (SpotifyException e) {
            throw wrap(e);
        }
    }

    private static PlaybackException wrap(SpotifyException e) {
        return new PlaybackException(e.getReason().userMessage, e);
    }
}
