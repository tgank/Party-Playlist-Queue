package party.spotify;

import static org.junit.jupiter.api.Assertions.*;
import static party.spotify.TestSupport.*;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for SpotifyClient. Each test name starts with the ID of the
 * Week 5 test case it implements (P05, P09, P11, P20, RG06, BB18, BB19, WB31, WB32).
 */
class SpotifyClientTest {

    private InMemoryTokenStore store;
    private FakeSpotifyHttp http;
    private MutableClock clock;
    private SpotifyClient client;

    @BeforeEach
    void setUp() {
        store = new InMemoryTokenStore();
        http = new FakeSpotifyHttp();
        clock = new MutableClock(Instant.parse("2026-12-01T20:00:00Z"));
        client = new SpotifyClient(config(), store, http, clock);
        // Host 1 is connected with a token valid for 30 more minutes.
        store.tokens.put(HOST, new SpotifyTokens("host-access", "host-refresh", clock.instant().plusSeconds(1800)));
    }

    // ================================================================ search (BB18, BB19, P09)

    @Test
    @DisplayName("BB18/P09: search asks Spotify for at most 10 tracks using the host's token")
    void search_usesLimit10AndHostToken() throws Exception {
        http.on("GET", API + "/search", ok(searchJson(trackJson(id("A"), "Mr. Brightside", "The Killers", 222075))));

        client.search(HOST, "Mr. Brightside");

        FakeSpotifyHttp.Call call = http.lastCallTo("GET", API + "/search");
        assertTrue(call.url.contains("limit=10"), call.url);
        assertTrue(call.url.contains("type=track"), call.url);
        assertTrue(call.url.contains("q=Mr.%20Brightside"), call.url);
        assertEquals("host-access", call.bearerToken());
    }

    @Test
    @DisplayName("BB18/P09: results include title, artist, album art and length")
    void search_mapsFields() throws Exception {
        http.on("GET", API + "/search", ok(searchJson(trackJson(id("A"), "Mr. Brightside", "The Killers", 222075))));

        List<TrackResult> results = client.search(HOST, "Mr. Brightside");

        assertEquals(1, results.size());
        TrackResult t = results.get(0);
        assertEquals("Mr. Brightside", t.title);
        assertEquals("The Killers", t.artist);
        assertEquals(222075, t.durationMs);
        assertEquals("https://i.scdn.co/300/" + id("A"), t.albumArtUrl, "should pick the ~300px image");
        assertEquals("spotify:track:" + id("A"), t.spotifyUri);
        assertEquals(id("A"), t.spotifyTrackId);
    }

    @Test
    @DisplayName("BB18: never returns more than 10 results even if Spotify sends more")
    void search_capsAtTen() throws Exception {
        String[] many = new String[12];
        for (int i = 0; i < many.length; i++) many[i] = trackJson(id("T" + i), "Song " + i, "Artist", 1000);
        http.on("GET", API + "/search", ok(searchJson(many)));

        assertEquals(10, client.search(HOST, "song").size());
    }

    @Test
    @DisplayName("BB19/P09: no matches returns an empty list, not an error")
    void search_noMatches_emptyList() throws Exception {
        http.on("GET", API + "/search", ok("{\"tracks\":{\"items\":[]}}"));

        assertTrue(client.search(HOST, "zxqvbnm123").isEmpty());
    }

    @Test
    @DisplayName("P09: missing or blank query -> MISSING_QUERY (400) and Spotify is not called")
    void search_blankQuery_400() {
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.search(HOST, "   "));
        assertEquals(400, e.getHttpStatus());
        assertThrows(SpotifyException.class, () -> client.search(HOST, null));
        assertEquals(0, http.calls().size());
    }

    @Test
    @DisplayName("P09: host without Spotify connected -> NOT_CONNECTED (409)")
    void search_hostNotConnected_409() {
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.search(OTHER_HOST, "anything"));
        assertEquals(SpotifyException.Reason.NOT_CONNECTED, e.getReason());
        assertEquals(409, e.getHttpStatus());
    }

    @Test
    @DisplayName("Tech Spec host change: after takeover, search uses the NEW host's token")
    void search_afterHostChange_usesNewHostToken() throws Exception {
        store.tokens.put(OTHER_HOST, new SpotifyTokens("backup-access", "backup-refresh", clock.instant().plusSeconds(1800)));
        http.on("GET", API + "/search", ok(searchJson()));

        client.search(OTHER_HOST, "song");

        assertEquals("backup-access", http.lastCallTo("GET", API + "/search").bearerToken());
    }

    // ================================================================ tokens (P05, RG06)

    @Test
    @DisplayName("P05: token still valid -> no refresh call")
    void token_beforeExpiry_noRefresh() throws Exception {
        assertEquals("host-access", client.getValidAccessToken(HOST));
        assertEquals(0, http.callsTo("POST", TOKEN_URL));
    }

    @Test
    @DisplayName("P05/RG06: token at expiry -> refreshes exactly once and saves the new token")
    void token_atExpiry_refreshesOnce() throws Exception {
        clock.advanceSeconds(1800);   // now exactly at expiry
        http.on("POST", TOKEN_URL, ok(tokenJson("new-access", "new-refresh")));

        assertEquals("new-access", client.getValidAccessToken(HOST));
        assertEquals("new-access", client.getValidAccessToken(HOST));   // second call uses saved token

        assertEquals(1, http.callsTo("POST", TOKEN_URL));
        SpotifyTokens saved = store.load(HOST);
        assertEquals("new-refresh", saved.getRefreshToken());
        assertEquals(clock.instant().plusSeconds(3600), saved.getExpiresAt());
        assertTrue(http.lastCallTo("POST", TOKEN_URL).body.contains("refresh_token=host-refresh"));
        assertTrue(http.lastCallTo("POST", TOKEN_URL).headers.get("Authorization").startsWith("Basic "));
    }

    @Test
    @DisplayName("P05: Spotify omits refresh_token in the refresh reply -> keep the old one")
    void token_refreshWithoutNewRefreshToken_keepsOld() throws Exception {
        clock.advanceSeconds(1800);
        http.on("POST", TOKEN_URL, ok(tokenJson("new-access", null)));

        client.getValidAccessToken(HOST);

        assertEquals("host-refresh", store.load(HOST).getRefreshToken());
    }

    @Test
    @DisplayName("P05: refresh token revoked (invalid_grant) -> RECONNECT_REQUIRED and tokens cleared")
    void token_refreshRevoked_controlledError() {
        clock.advanceSeconds(1800);
        http.on("POST", TOKEN_URL, status(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Refresh token revoked\"}"));

        SpotifyException e = assertThrows(SpotifyException.class, () -> client.getValidAccessToken(HOST));

        assertEquals(SpotifyException.Reason.RECONNECT_REQUIRED, e.getReason());
        assertNull(store.load(HOST), "revoked tokens are removed so the UI shows Connect Spotify");
        assertFalse(client.isConnected(HOST));
    }

    @Test
    @DisplayName("P05/P20: refresh fails because Spotify is down -> controlled 502, tokens kept")
    void token_refreshServerError_keepsTokens() {
        clock.advanceSeconds(1800);
        http.on("POST", TOKEN_URL, status(503, "Service Unavailable"));

        SpotifyException e = assertThrows(SpotifyException.class, () -> client.getValidAccessToken(HOST));

        assertEquals(502, e.getHttpStatus());
        assertNotNull(store.load(HOST), "a temporary outage must not disconnect the host");
    }

    @Test
    @DisplayName("RG06: Spotify rejects the token mid-session (401) -> refresh once, retry once, success")
    void api401_refreshesAndRetries() throws Exception {
        http.on("GET", API + "/search",
            spotifyError(401, "The access token expired", null),
            ok(searchJson(trackJson(id("A"), "Song", "Artist", 1000))));
        http.on("POST", TOKEN_URL, ok(tokenJson("new-access", "new-refresh")));

        assertEquals(1, client.search(HOST, "song").size());

        assertEquals(1, http.callsTo("POST", TOKEN_URL));
        assertEquals(2, http.callsTo("GET", API + "/search"));
        assertEquals("new-access", http.lastCallTo("GET", API + "/search").bearerToken());
    }

    @Test
    @DisplayName("RG06/3.7: 8 threads hit an expired token at once -> only ONE refresh request")
    void concurrentRefresh_onlyOnce() throws Exception {
        clock.advanceSeconds(1800);
        http.on("POST", TOKEN_URL, ok(tokenJson("new-access", "new-refresh")));
        http.setDelayMillis(50);   // make the refresh slow so the threads really overlap

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> { start.await(); return client.getValidAccessToken(HOST); }));
        }
        start.countDown();
        for (Future<String> f : results) assertEquals("new-access", f.get(5, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals(1, http.callsTo("POST", TOKEN_URL));
    }

    @Test
    @DisplayName("P05: tokens never appear in toString(), exceptions, or error JSON")
    void tokens_neverLeak() {
        SpotifyTokens t = new SpotifyTokens("SECRET-ACCESS", "SECRET-REFRESH", clock.instant());
        assertFalse(t.toString().contains("SECRET"));
        assertFalse(config().toString().contains("test-client-secret"));

        http.on("GET", API + "/search", status(500, "{\"error\":{\"status\":500,\"message\":\"host-access leaked?\"}}"));
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.search(HOST, "x"));
        assertFalse(e.getMessage().contains("host-access"));
        assertFalse(e.toErrorBody().message.contains("host-access"));
    }

    // ================================================================ OAuth helpers

    @Test
    @DisplayName("authorize() URL has client id, exact redirect URI, playback scopes and state; never the secret")
    void authorizeUrl() {
        String url = client.authorize("abc123");
        assertTrue(url.startsWith("https://accounts.spotify.com/authorize?"));
        assertTrue(url.contains("client_id=test-client-id"));
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A8080%2FPartyPlaylistQueue%2Fapi%2Fspotify%2Fcallback"));
        assertTrue(url.contains("user-modify-playback-state"));
        assertTrue(url.contains("user-read-playback-state"));
        assertTrue(url.contains("state=abc123"));
        assertFalse(url.contains("test-client-secret"));
    }

    @Test
    @DisplayName("BB11: GET /me returns 403 for an account not on the approved list")
    void fetchUserId_unapproved_403() {
        http.on("GET", API + "/me", spotifyError(403, "User not registered in the Developer Dashboard", null));
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.fetchSpotifyUserId("t"));
        assertEquals(SpotifyException.Reason.ACCOUNT_NOT_AUTHORIZED, e.getReason());
        assertEquals("This Spotify account isn't authorized for this app.", e.getReason().userMessage);
    }

    // ================================================================ playback (BB30-32, P11, WB31-32)

    @Test
    @DisplayName("BB30: play() sends exactly that one song to the host's device")
    void play_sendsUri() throws Exception {
        http.on("PUT", API + "/me/player/play", noContent());

        client.play(HOST, id("A"));

        FakeSpotifyHttp.Call call = http.lastCallTo("PUT", API + "/me/player/play");
        assertEquals("{\"uris\":[\"spotify:track:" + id("A") + "\"]}", call.body);
        assertEquals("host-access", call.bearerToken());
        assertEquals(1, http.calls().size());
    }

    @Test
    @DisplayName("P11/BB31: pause and resume each make exactly one Spotify call")
    void pauseResume_oneCallEach() throws Exception {
        http.on("PUT", API + "/me/player/pause", noContent());
        http.on("PUT", API + "/me/player/play", noContent());

        client.pause(HOST);
        assertEquals(1, http.calls().size());
        client.resume(HOST);
        assertEquals(2, http.calls().size());
        assertNull(http.lastCallTo("PUT", API + "/me/player/play").body, "resume sends no body");
    }

    @Test
    @DisplayName("P11: pausing an already-paused player counts as success")
    void pause_alreadyPaused_ok() throws Exception {
        http.on("PUT", API + "/me/player/pause",
            spotifyError(403, "Player command failed: Restriction violated", "UNKNOWN"));
        assertDoesNotThrow(() -> client.pause(HOST));
    }

    @Test
    @DisplayName("P11: no Spotify app open anywhere -> NO_ACTIVE_DEVICE (409)")
    void pause_noDevice_409() {
        http.on("PUT", API + "/me/player/pause", spotifyError(404, "Player command failed: No active device found", "NO_ACTIVE_DEVICE"));
        http.on("GET", API + "/me/player/devices", ok("{\"devices\":[]}"));

        SpotifyException e = assertThrows(SpotifyException.class, () -> client.pause(HOST));
        assertEquals(SpotifyException.Reason.NO_ACTIVE_DEVICE, e.getReason());
        assertEquals(409, e.getHttpStatus());
    }

    @Test
    @DisplayName("Deployment troubleshooting: no ACTIVE device but Spotify is open -> plays there")
    void play_inactiveDevice_retriesWithDeviceId() throws Exception {
        http.on("PUT", API + "/me/player/play",
            spotifyError(404, "Player command failed: No active device found", "NO_ACTIVE_DEVICE"),
            noContent());
        http.on("GET", API + "/me/player/devices",
            ok("{\"devices\":[{\"id\":\"laptop123\",\"is_active\":false,\"is_restricted\":false,\"name\":\"Laptop\"}]}"));

        client.play(HOST, id("A"));

        assertTrue(http.lastCallTo("PUT", API + "/me/player/play").url.endsWith("device_id=laptop123"));
    }

    @Test
    @DisplayName("Non-Premium host -> PREMIUM_REQUIRED (403)")
    void play_notPremium_403() {
        http.on("PUT", API + "/me/player/play", spotifyError(403, "Player command failed: Premium required", "PREMIUM_REQUIRED"));
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.play(HOST, id("A")));
        assertEquals(SpotifyException.Reason.PREMIUM_REQUIRED, e.getReason());
    }

    @Test
    @DisplayName("BB32/WB30: skip(next) plays the next queued song, never Spotify's own /next")
    void skip_withNext_playsIt() throws Exception {
        http.on("PUT", API + "/me/player/play", noContent());

        client.skip(HOST, "spotify:track:" + id("B"));

        assertTrue(http.lastCallTo("PUT", API + "/me/player/play").body.contains(id("B")));
        assertEquals(0, http.callsTo("POST", API + "/me/player/next"));
    }

    @Test
    @DisplayName("WB31/WB32: skip with an empty queue pauses and makes NO play call")
    void skip_emptyQueue_pausesOnly() throws Exception {
        http.on("PUT", API + "/me/player/pause", noContent());

        client.skip(HOST, null);

        assertEquals(1, http.callsTo("PUT", API + "/me/player/pause"));
        assertEquals(0, http.callsTo("PUT", API + "/me/player/play"));
    }

    @Test
    @DisplayName("Invalid track id -> INVALID_TRACK (400) and no Spotify call")
    void play_invalidTrack_400() {
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.play(HOST, "not-a-track"));
        assertEquals(400, e.getHttpStatus());
        assertEquals(0, http.calls().size());
    }

    @Test
    @DisplayName("getPlayback(): nothing playing (204) -> null")
    void getPlayback_nothing_null() throws Exception {
        http.on("GET", API + "/me/player", noContent());
        assertNull(client.getPlayback(HOST));
    }

    @Test
    @DisplayName("getPlayback(): parses is_playing, uri, progress, duration, device")
    void getPlayback_parses() throws Exception {
        http.on("GET", API + "/me/player", ok("{\"is_playing\":true,\"progress_ms\":42000,"
            + "\"device\":{\"name\":\"Tali's MacBook\"},"
            + "\"item\":" + trackJson(id("A"), "Song", "Artist", 200000) + "}"));

        PlaybackState s = client.getPlayback(HOST);
        assertTrue(s.isPlaying);
        assertEquals("spotify:track:" + id("A"), s.trackUri);
        assertEquals(42000, s.progressMs);
        assertEquals(200000, s.durationMs);
        assertEquals("Tali's MacBook", s.deviceName);
    }

    // ================================================================ gateway failures (P20)

    @Test
    @DisplayName("P20: Spotify 5xx -> SPOTIFY_ERROR (502)")
    void spotify5xx_502() {
        http.on("PUT", API + "/me/player/play", status(502, "Bad Gateway"));
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.play(HOST, id("A")));
        assertEquals(502, e.getHttpStatus());
    }

    @Test
    @DisplayName("P20: network failure -> SPOTIFY_UNREACHABLE (503)")
    void network_503() {
        http.on("GET", API + "/search", new IOException("Connection refused"));
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.search(HOST, "x"));
        assertEquals(SpotifyException.Reason.SPOTIFY_UNREACHABLE, e.getReason());
        assertEquals(503, e.getHttpStatus());
    }

    @Test
    @DisplayName("P20: rate limited (429) -> RATE_LIMITED (503)")
    void rateLimited_503() {
        http.on("GET", API + "/search", spotifyError(429, "API rate limit exceeded", null));
        SpotifyException e = assertThrows(SpotifyException.class, () -> client.search(HOST, "x"));
        assertEquals(SpotifyException.Reason.RATE_LIMITED, e.getReason());
    }

    // ================================================================ getTrack (for Ruth's addSong)

    @Test
    @DisplayName("getTrack accepts an id or a spotify:track: uri")
    void getTrack_idOrUri() throws Exception {
        http.on("GET", API + "/tracks/" + id("A"), ok(trackJson(id("A"), "Song", "Artist", 1000)));
        assertEquals("Song", client.getTrack(HOST, id("A")).title);
        assertEquals("Song", client.getTrack(HOST, "spotify:track:" + id("A")).title);
    }
}
