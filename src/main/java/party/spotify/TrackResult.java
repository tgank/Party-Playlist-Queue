package party.spotify;

/**
 * One song from Spotify search. Field names match Kenzie's Song model
 * (spotifyUri, title, artist, albumArtUrl, durationMs) so Ruth's addSong
 * can copy them straight into a Song / the songs table.
 *
 * Safe to send to the browser as JSON (no tokens in here).
 */
public class TrackResult {
    public final String spotifyTrackId;  // "4uLU6hMCjMI75M1A2tKUQC" - what the Add button sends
    public final String spotifyUri;      // "spotify:track:4uLU6hMCjMI75M1A2tKUQC" - what play() needs
    public final String title;
    public final String artist;          // multiple artists joined with ", "
    public final String albumArtUrl;     // may be null
    public final int durationMs;

    public TrackResult(String spotifyTrackId, String spotifyUri, String title,
                       String artist, String albumArtUrl, int durationMs) {
        this.spotifyTrackId = spotifyTrackId;
        this.spotifyUri = spotifyUri;
        this.title = title;
        this.artist = artist;
        this.albumArtUrl = albumArtUrl;
        this.durationMs = durationMs;
    }
}
