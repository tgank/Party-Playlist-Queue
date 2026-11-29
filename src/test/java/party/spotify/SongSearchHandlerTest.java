package party.spotify;

import static org.junit.jupiter.api.Assertions.*;
import static party.spotify.TestSupport.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** GET /api/rooms/{roomId}/songs?q=  - test P09 (plus P08's membership check). */
class SongSearchHandlerTest {

    private FakeSpotifyHttp http;
    private SongSearchHandler handler;

    @BeforeEach
    void setUp() {
        InMemoryTokenStore store = new InMemoryTokenStore();
        http = new FakeSpotifyHttp();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-01T20:00:00Z"));
        store.tokens.put(HOST, new SpotifyTokens("host-access", "r", clock.instant().plusSeconds(1800)));
        handler = new SongSearchHandler(new SpotifyClient(config(), store, http, clock));
    }

    @Test
    @DisplayName("P09: missing query -> 400")
    void missingQuery_400() {
        assertEquals(400, handler.handle(true, HOST, null).status);
        assertEquals(400, handler.handle(true, HOST, "  ").status);
    }

    @Test
    @DisplayName("P08: not a member of the room -> 403, Spotify not called")
    void notMember_403() {
        assertEquals(403, handler.handle(false, HOST, "song").status);
        assertEquals(0, http.calls().size());
    }

    @Test
    @DisplayName("P09: room has no host right now -> 409")
    void noHost_409() {
        assertEquals(409, handler.handle(true, null, "song").status);
    }

    @Test
    @DisplayName("P09: host's Spotify not connected -> 409")
    void hostNotConnected_409() {
        assertEquals(409, handler.handle(true, OTHER_HOST, "song").status);
    }

    @Test
    @DisplayName("P09/BB19: no matches -> 200 with an empty list")
    void noMatches_200Empty() {
        http.on("GET", API + "/search", ok("{\"tracks\":{\"items\":[]}}"));
        SongSearchHandler.Result r = handler.handle(true, HOST, "zxqvbnm123");
        assertEquals(200, r.status);
        assertTrue(((List<?>) ((Map<?, ?>) r.body).get("results")).isEmpty());
    }

    @Test
    @DisplayName("P09/BB18: matches -> 200 with title/artist/art/length")
    void matches_200() {
        http.on("GET", API + "/search", ok(searchJson(trackJson(id("A"), "Mr. Brightside", "The Killers", 222075))));
        SongSearchHandler.Result r = handler.handle(true, HOST, "Mr. Brightside");
        assertEquals(200, r.status);
        TrackResult t = (TrackResult) ((List<?>) ((Map<?, ?>) r.body).get("results")).get(0);
        assertEquals("Mr. Brightside", t.title);
        assertEquals("host-access", http.lastCallTo("GET", API + "/search").bearerToken());
    }

    @Test
    @DisplayName("P20: Spotify failure -> 502 with error JSON")
    void spotifyFails_502() {
        http.on("GET", API + "/search", status(500, "oops"));
        SongSearchHandler.Result r = handler.handle(true, HOST, "song");
        assertEquals(502, r.status);
        assertEquals("SPOTIFY_ERROR", ((SpotifyException.ErrorBody) r.body).error);
    }
}
