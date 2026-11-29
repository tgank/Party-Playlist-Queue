package party.spotify;

import static org.junit.jupiter.api.Assertions.*;
import static party.TestProxy.of;
import static party.spotify.TestSupport.*;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.partyqueue.queue.QueueService;

/**
 * SpotifySongResolver = Ruth's QueueHttpHandler.SongResolver. The database is faked with
 * Kenzie's TestProxy (like DBConnectionTest); Spotify is faked with FakeSpotifyHttp.
 */
class SpotifySongResolverTest {

    static final int ROOM = 5;

    private FakeSpotifyHttp http;
    private InMemoryTokenStore tokens;
    private SpotifySongResolver resolver;

    // ---- fake database state
    private Integer roomHost = HOST;           // rooms.host_user_id (null = PAUSED_NO_HOST)
    private boolean roomExists = true;
    private final Map<String, Integer> songsByUri = new HashMap<>();
    private int nextSongId = 41;
    private final List<String> sqlRun = new ArrayList<>();
    private final List<Object> lastUpsertParams = new ArrayList<>();
    private int openConnections = 0;

    @BeforeEach
    void setUp() {
        http = new FakeSpotifyHttp();
        tokens = new InMemoryTokenStore();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-01T20:00:00Z"));
        tokens.tokens.put(HOST, new SpotifyTokens("host-access", "r", clock.instant().plusSeconds(1800)));
        SpotifyClient client = new SpotifyClient(config(), tokens, http, clock);
        resolver = new SpotifySongResolver(client, this::connection);
    }

    // ---------------------------------------------------------------- fake JDBC

    private Connection connection() {
        openConnections++;
        return of(Connection.class, (proxy, method, args) -> switch (method.getName()) {
            case "prepareStatement" -> statement((String) args[0]);
            case "close" -> { openConnections--; yield null; }
            default -> null;
        });
    }

    private PreparedStatement statement(String sql) {
        sqlRun.add(sql);
        Map<Integer, Object> params = new HashMap<>();
        return of(PreparedStatement.class, (proxy, method, args) -> switch (method.getName()) {
            case "setInt", "setString" -> { params.put((Integer) args[0], args[1]); yield null; }
            case "executeUpdate" -> {
                // INSERT ... ON DUPLICATE KEY UPDATE: insert only if the uri is new
                String uri = (String) params.get(1);
                lastUpsertParams.clear();
                for (int i = 1; i <= 5; i++) lastUpsertParams.add(params.get(i));
                if (!songsByUri.containsKey(uri)) songsByUri.put(uri, nextSongId++);
                yield 1;
            }
            case "executeQuery" -> sql.equals(SpotifySongResolver.HOST_SQL)
                ? rows(roomExists ? row("host_user_id", roomHost) : null)
                : rows(songsByUri.containsKey((String) params.get(1))
                        ? row("song_id", songsByUri.get((String) params.get(1))) : null);
            default -> null;
        });
    }

    private static Map<String, Object> row(String column, Object value) {
        Map<String, Object> r = new HashMap<>();
        r.put(column, value);
        return r;
    }

    private static ResultSet rows(Map<String, Object> onlyRow) {
        boolean[] consumed = {false};
        return of(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
            case "next" -> { boolean has = onlyRow != null && !consumed[0]; consumed[0] = true; yield has; }
            case "getObject" -> onlyRow.get(args[0]);
            case "getInt" -> onlyRow.get(args[0]);
            default -> null;
        });
    }

    private void spotifyHasTrack(String id, String title, String artist, int durationMs) {
        http.on("GET", API + "/tracks/" + id, ok(trackJson(id, title, artist, durationMs)));
    }

    // ---------------------------------------------------------------- tests

    @Test
    @DisplayName("Tech Spec + BB21: new song -> fetched from Spotify with the HOST's token, saved, local song_id returned")
    void newSong_storedAndReturned() throws Exception {
        spotifyHasTrack(id("A"), "Mr. Brightside", "The Killers", 222075);

        int songId = resolver.resolveAndStore(ROOM, id("A"));

        assertEquals(41, songId);
        assertEquals("host-access", http.lastCallTo("GET", API + "/tracks/" + id("A")).bearerToken());
        assertEquals(List.of("spotify:track:" + id("A"), "Mr. Brightside", "The Killers",
            "https://i.scdn.co/300/" + id("A"), 222075), lastUpsertParams);
    }

    @Test
    @DisplayName("Same song added again (any room) -> reuses the existing songs row")
    void existingSong_reused() throws Exception {
        spotifyHasTrack(id("A"), "Song", "Artist", 1000);
        int first = resolver.resolveAndStore(ROOM, id("A"));
        int second = resolver.resolveAndStore(ROOM + 1, id("A"));
        assertEquals(first, second);
        assertEquals(1, songsByUri.size());
    }

    @Test
    @DisplayName("All SQL uses ? parameters: a malicious title never ends up in the SQL text")
    void sqlIsParameterized() throws Exception {
        spotifyHasTrack(id("A"), "x'); DROP TABLE songs;--", "Artist", 1000);
        resolver.resolveAndStore(ROOM, id("A"));
        assertTrue(sqlRun.stream().noneMatch(s -> s.contains("DROP")));
        assertEquals("x'); DROP TABLE songs;--", lastUpsertParams.get(1));
    }

    @Test
    @DisplayName("P14: values fit the songs columns (title/artist <= 255, art url <= 512)")
    void longValues_clipped() throws Exception {
        String longTitle = "T".repeat(300);
        spotifyHasTrack(id("A"), longTitle, "Artist", 1000);
        resolver.resolveAndStore(ROOM, id("A"));
        assertEquals(255, ((String) lastUpsertParams.get(1)).length());
    }

    @Test
    @DisplayName("Clipping never splits an emoji in half")
    void clip_keepsSurrogatePairs() {
        String s = "a".repeat(254) + "🎵";   // 254 letters + one emoji (2 chars)
        assertEquals(254, SpotifySongResolver.clip(s, 255).length());
    }

    @Test
    @DisplayName("Ruth's 400 INVALID_TRACK: bad id -> rejected before touching the DB or Spotify")
    void badTrackId_400() {
        QueueService.QueueException e = assertThrows(QueueService.QueueException.class,
            () -> resolver.resolveAndStore(ROOM, "not-a-real-id"));
        assertEquals(400, e.status);
        assertEquals("INVALID_TRACK", e.code);
        assertTrue(sqlRun.isEmpty());
        assertEquals(0, http.calls().size());
    }

    @Test
    @DisplayName("Room doesn't exist -> 404 ROOM_NOT_FOUND, no Spotify call")
    void noRoom_404() {
        roomExists = false;
        QueueService.QueueException e = assertThrows(QueueService.QueueException.class,
            () -> resolver.resolveAndStore(ROOM, id("A")));
        assertEquals(404, e.status);
        assertEquals(0, http.calls().size());
    }

    @Test
    @DisplayName("BB39: room waiting for a host -> 409 HOST_UNAVAILABLE, no Spotify call")
    void noHost_409() {
        roomHost = null;
        QueueService.QueueException e = assertThrows(QueueService.QueueException.class,
            () -> resolver.resolveAndStore(ROOM, id("A")));
        assertEquals(409, e.status);
        assertEquals("HOST_UNAVAILABLE", e.code);
        assertEquals(0, http.calls().size());
    }

    @Test
    @DisplayName("Host's Spotify not connected -> 409 NOT_CONNECTED, nothing saved")
    void hostNotConnected_409() {
        roomHost = OTHER_HOST;
        QueueService.QueueException e = assertThrows(QueueService.QueueException.class,
            () -> resolver.resolveAndStore(ROOM, id("A")));
        assertEquals(409, e.status);
        assertEquals("NOT_CONNECTED", e.code);
        assertTrue(songsByUri.isEmpty());
    }

    @Test
    @DisplayName("Spotify doesn't know the track -> 404 TRACK_NOT_FOUND, nothing saved")
    void unknownTrack_404() {
        http.on("GET", API + "/tracks/" + id("A"), spotifyError(404, "Non existing id", null));
        QueueService.QueueException e = assertThrows(QueueService.QueueException.class,
            () -> resolver.resolveAndStore(ROOM, id("A")));
        assertEquals(404, e.status);
        assertTrue(songsByUri.isEmpty());
    }

    @Test
    @DisplayName("P20: Spotify down -> 502 SPOTIFY_ERROR with a safe message, nothing saved")
    void spotifyDown_502() {
        http.on("GET", API + "/tracks/" + id("A"), status(500, "oops"));
        QueueService.QueueException e = assertThrows(QueueService.QueueException.class,
            () -> resolver.resolveAndStore(ROOM, id("A")));
        assertEquals(502, e.status);
        assertFalse(e.getMessage().contains("host-access"));
        assertTrue(songsByUri.isEmpty());
    }

    @Test
    @DisplayName("Track with zero length -> 400 (songs CHECK duration_ms > 0), nothing saved")
    void zeroDuration_400() {
        spotifyHasTrack(id("A"), "Song", "Artist", 0);
        QueueService.QueueException e = assertThrows(QueueService.QueueException.class,
            () -> resolver.resolveAndStore(ROOM, id("A")));
        assertEquals(400, e.status);
        assertTrue(songsByUri.isEmpty());
    }

    @Test
    @DisplayName("P16: every connection is closed, on success and on failure")
    void connectionsAlwaysClosed() throws Exception {
        spotifyHasTrack(id("A"), "Song", "Artist", 1000);
        resolver.resolveAndStore(ROOM, id("A"));
        roomHost = null;
        assertThrows(QueueService.QueueException.class, () -> resolver.resolveAndStore(ROOM, id("A")));
        assertEquals(0, openConnections);
    }
}
