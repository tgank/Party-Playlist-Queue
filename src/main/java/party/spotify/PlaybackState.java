package party.spotify;

/**
 * What is playing on the host's Spotify right now (from GET /me/player).
 * Leen / Connor can poll this to notice when a song has finished:
 *
 *   state == null                                   -> nothing playing / no device
 *   !state.isPlaying && state.progressMs == 0       -> track ended (Spotify resets to 0)
 *   state.durationMs - state.progressMs < 1500      -> about to end
 *   !uri.equals(state.trackUri)                     -> Spotify moved on by itself (autoplay)
 */
public class PlaybackState {
    public final boolean isPlaying;
    public final String trackUri;     // null if nothing loaded
    public final int progressMs;
    public final int durationMs;
    public final String deviceName;   // e.g. "Tali's MacBook"

    public PlaybackState(boolean isPlaying, String trackUri, int progressMs,
                         int durationMs, String deviceName) {
        this.isPlaying = isPlaying;
        this.trackUri = trackUri;
        this.progressMs = progressMs;
        this.durationMs = durationMs;
        this.deviceName = deviceName;
    }
}
