package party.host;

/** Thrown by PlaybackGateway when Spotify fails (no device, expired token, network error). */
public class PlaybackException extends Exception {
    public PlaybackException(String message) { super(message); }
    public PlaybackException(String message, Throwable cause) { super(message, cause); }
}
