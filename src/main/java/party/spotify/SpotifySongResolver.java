package party.spotify;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

import com.partyqueue.queue.QueueService;

import party.db.DBConnection;

/**
 * Section 3 (Tali) side of Ruth's QueueHttpHandler.SongResolver:
 *
 *   int resolveAndStore(int roomId, String spotifyTrackId) throws SQLException
 *
 * Wiring, where the team builds Ruth's handler (in RoomServlet's init):
 *
 *   SpotifySongResolver songs = new SpotifySongResolver(SpotifyClient.getInstance());
 *   QueueHttpHandler queueHandler = new QueueHttpHandler(queueService, songs::resolveAndStore);
 *
 * (Uses a method reference instead of "implements" because QueueHttpHandler still
 * lives in integration/, outside src/, so Maven doesn't compile it yet.)
 *
 * What it does:
 *   1. Checks the track ID format (22 letters/digits).
 *   2. Reads the room's CURRENT host (rooms.host_user_id).
 *   3. Asks Spotify for the track using the host's token. The browser only sends
 *      the ID, so title/artist/art/length are never trusted from the client.
 *   4. Inserts the song into `songs`, or reuses the existing row (spotify_uri is UNIQUE),
 *      and returns the local song_id for QueueService.addSong.
 *
 * Locks and transactions: none. Ruth's handler calls this BEFORE addSong takes the
 * room lock, so the Spotify call never holds the lock or a transaction
 * (CONTRIBUTING.md: no slow external I/O inside a transaction). Each SQL statement
 * is a single autocommit read or write. The songs row is shared by all rooms and
 * never deleted, so saving it early is safe even if addSong is later rejected.
 *
 * Errors are thrown as Ruth's QueueService.QueueException, so her handler returns
 * them as {"error","message"} with the right status:
 *   400 INVALID_TRACK, 404 ROOM_NOT_FOUND, 404 TRACK_NOT_FOUND,
 *   409 HOST_UNAVAILABLE / NOT_CONNECTED / RECONNECT_REQUIRED / NO_ACTIVE_DEVICE,
 *   403 ACCOUNT_NOT_AUTHORIZED, 502 SPOTIFY_ERROR, 503 SPOTIFY_UNREACHABLE / RATE_LIMITED.
 * Database failures stay SQLException (Ruth's handler logs them and returns 500).
 */
public class SpotifySongResolver {

    /** Lets tests supply a fake JDBC connection. Production uses Kenzie's pool. */
    @FunctionalInterface
    public interface ConnectionSource {
        Connection get() throws SQLException;
    }

    // Column limits from database/schema.sql (songs table).
    static final int MAX_TITLE = 255;
    static final int MAX_ARTIST = 255;
    static final int MAX_ART_URL = 512;

    static final String HOST_SQL = "SELECT host_user_id FROM rooms WHERE room_id = ?";

    /** Insert, or do nothing if this spotify_uri already exists (UNIQUE), even if two requests race. */
    static final String UPSERT_SQL =
        "INSERT INTO songs (spotify_uri, title, artist, album_art_url, duration_ms) VALUES (?, ?, ?, ?, ?) "
      + "ON DUPLICATE KEY UPDATE song_id = song_id";

    static final String FIND_SQL = "SELECT song_id FROM songs WHERE spotify_uri = ?";

    private final SpotifyClient spotify;
    private final ConnectionSource connections;

    public SpotifySongResolver(SpotifyClient spotify) {
        this(spotify, DBConnection::getConnection);
    }

    public SpotifySongResolver(SpotifyClient spotify, ConnectionSource connections) {
        this.spotify = Objects.requireNonNull(spotify);
        this.connections = Objects.requireNonNull(connections);
    }

    public int resolveAndStore(int roomId, String spotifyTrackId) throws SQLException {
        String trackId;
        try {
            trackId = SpotifyClient.toTrackId(spotifyTrackId);   // format check before any I/O
        } catch (SpotifyException e) {
            throw toQueueException(e);
        }

        Integer hostUserId = findHost(roomId);

        TrackResult track;
        try {
            track = spotify.getTrack(hostUserId, trackId);
        } catch (SpotifyException e) {
            throw toQueueException(e);
        }
        if (track.spotifyUri == null || track.title == null || track.durationMs <= 0) {
            // songs has CHECK (duration_ms > 0) and NOT NULL title/artist.
            throw new QueueService.QueueException(400, "INVALID_TRACK", "That song can't be added.");
        }
        return storeSong(track);
    }

    // ---------------------------------------------------------------- database

    private Integer findHost(int roomId) throws SQLException {
        try (Connection c = connections.get();
             PreparedStatement ps = c.prepareStatement(HOST_SQL)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new QueueService.QueueException(404, "ROOM_NOT_FOUND", "Room not found.");
                }
                Integer host = rs.getObject("host_user_id", Integer.class);
                if (host == null) {
                    throw new QueueService.QueueException(409, "HOST_UNAVAILABLE",
                        "Songs can't be added until someone becomes the host.");
                }
                return host;
            }
        }
    }

    private int storeSong(TrackResult track) throws SQLException {
        try (Connection c = connections.get()) {
            try (PreparedStatement ps = c.prepareStatement(UPSERT_SQL)) {
                ps.setString(1, track.spotifyUri);
                ps.setString(2, clip(track.title, MAX_TITLE));
                ps.setString(3, clip(track.artist == null || track.artist.isBlank() ? "Unknown artist" : track.artist,
                                     MAX_ARTIST));
                String art = track.albumArtUrl;
                ps.setString(4, art != null && art.length() <= MAX_ART_URL ? art : null);
                ps.setInt(5, track.durationMs);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(FIND_SQL)) {
                ps.setString(1, track.spotifyUri);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new SQLException("Song row missing after upsert");
                    return rs.getInt("song_id");
                }
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Cut to the column size without splitting an emoji (UTF-16 surrogate pair). */
    static String clip(String s, int max) {
        if (s.length() <= max) return s;
        int end = max;
        if (Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, end);
    }

    static QueueService.QueueException toQueueException(SpotifyException e) {
        SpotifyException.Reason r = e.getReason();
        return new QueueService.QueueException(r.httpStatus, r.name(), r.userMessage);
    }
}
