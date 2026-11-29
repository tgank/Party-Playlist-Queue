package party.spotify;

/**
 * The one exception type every Spotify call throws.
 *
 * Each Reason already knows the HTTP status and error code your servlet
 * should send back, so callers can do:
 *
 *   catch (SpotifyException e) {
 *       sendJson(response, e.getHttpStatus(), e.toErrorBody());
 *   }
 *
 * Messages are written for users and NEVER contain tokens or secrets
 * (test P05 / P20: "Tokens never appear in browser JSON or logs").
 */
public class SpotifyException extends Exception {

    private static final long serialVersionUID = 1L;

    public enum Reason {
        // 400 - caller sent something unusable (e.g. blank search)
        MISSING_QUERY(400, "Enter a song title or artist to search."),
        // 400 - not a valid Spotify track ID / URI
        INVALID_TRACK(400, "That isn't a valid Spotify track."),
        // 409 - the host has no Spotify tokens saved (never connected or disconnected)
        NOT_CONNECTED(409, "The host's Spotify account isn't connected."),
        // 409 - Spotify revoked or expired the refresh token; user must reconnect
        RECONNECT_REQUIRED(409, "Spotify needs to be reconnected."),
        // 409 - no Spotify app is open on any of the host's devices
        NO_ACTIVE_DEVICE(409, "Open Spotify on the host's device and play any song once, then try again."),
        // 403 - account is not on the Developer Dashboard's User Management list
        ACCOUNT_NOT_AUTHORIZED(403, "This Spotify account isn't authorized for this app."),
        // 403 - playback commands need Spotify Premium
        PREMIUM_REQUIRED(403, "Spotify Premium is required to control playback."),
        // 404 - a track ID that Spotify doesn't know
        TRACK_NOT_FOUND(404, "That song couldn't be found on Spotify."),
        // 503 - Spotify said "too many requests"
        RATE_LIMITED(503, "Spotify is busy right now. Try again in a moment."),
        // 502 - Spotify answered with a server error or something unexpected
        SPOTIFY_ERROR(502, "Spotify returned an error. Try again."),
        // 503 - we couldn't reach Spotify at all (network down, timeout)
        SPOTIFY_UNREACHABLE(503, "Couldn't reach Spotify. Check the server's internet connection.");

        public final int httpStatus;
        public final String userMessage;

        Reason(int httpStatus, String userMessage) {
            this.httpStatus = httpStatus;
            this.userMessage = userMessage;
        }
    }

    private final Reason reason;

    public SpotifyException(Reason reason) {
        super(reason.name() + ": " + reason.userMessage);
        this.reason = reason;
    }

    public SpotifyException(Reason reason, Throwable cause) {
        super(reason.name() + ": " + reason.userMessage, cause);
        this.reason = reason;
    }

    public Reason getReason() { return reason; }

    public int getHttpStatus() { return reason.httpStatus; }

    /** JSON body in the team's error format: {"error":"NOT_CONNECTED","message":"..."} */
    public ErrorBody toErrorBody() {
        return new ErrorBody(reason.name(), reason.userMessage);
    }

    /** Matches the error structure in Detailed Design 3.6. Gson turns this into JSON. */
    public static class ErrorBody {
        public final String error;
        public final String message;
        public ErrorBody(String error, String message) {
            this.error = error;
            this.message = message;
        }
    }
}
