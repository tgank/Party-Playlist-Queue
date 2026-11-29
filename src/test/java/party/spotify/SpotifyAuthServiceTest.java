package party.spotify;

import static org.junit.jupiter.api.Assertions.*;
import static party.spotify.TestSupport.*;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** OAuth connect + callback. Covers P05 (state, approved/unapproved) and BB 10-11. */
class SpotifyAuthServiceTest {

    private InMemoryTokenStore store;
    private FakeSpotifyHttp http;
    private SpotifyAuthService auth;
    private MapSession session;

    /** HashMap pretending to be an HttpSession. */
    static final class MapSession implements SpotifyAuthService.Session {
        final Map<String, Object> attrs = new HashMap<>();
        public Object get(String n) { return attrs.get(n); }
        public void set(String n, Object v) { attrs.put(n, v); }
        public void remove(String n) { attrs.remove(n); }
    }

    @BeforeEach
    void setUp() {
        store = new InMemoryTokenStore();
        http = new FakeSpotifyHttp();
        SpotifyClient client = new SpotifyClient(config(), store, http,
            new MutableClock(Instant.parse("2026-12-01T20:00:00Z")));
        auth = new SpotifyAuthService(client);
        session = new MapSession();
    }

    private String startConnect(String returnTo) {
        String url = auth.beginConnect(session, returnTo);
        assertTrue(url.startsWith("https://accounts.spotify.com/authorize?"));
        return (String) session.get(SpotifyAuthService.STATE_ATTR);
    }

    private void spotifyApprovesCode() {
        http.on("POST", TOKEN_URL, ok(tokenJson("acc", "ref")));
        http.on("GET", API + "/me", ok("{\"id\":\"tali_spotify\"}"));
    }

    @Test
    @DisplayName("BB10/P05: matching state + approved account -> tokens saved, back to the app")
    void callback_success() {
        String state = startConnect("menu.html");
        spotifyApprovesCode();

        SpotifyAuthService.Outcome out = auth.handleCallback(session, 7, state, "the-code", null);

        assertTrue(out.isRedirect());
        assertEquals("menu.html?spotify=connected", out.redirectTo);
        assertEquals("acc", store.load(7).getAccessToken());
        assertTrue(http.lastCallTo("POST", TOKEN_URL).body.contains("code=the-code"));
    }

    @Test
    @DisplayName("BB41: Become Host flow returns to the same room after connecting")
    void callback_returnsToRoom() {
        String state = startConnect("room.html?code=AB12cd");
        spotifyApprovesCode();

        SpotifyAuthService.Outcome out = auth.handleCallback(session, 7, state, "c", null);
        assertEquals("room.html?code=AB12cd&spotify=connected", out.redirectTo);
    }

    @Test
    @DisplayName("P05: mismatched state -> 400, Spotify never called, nothing saved")
    void callback_wrongState_400() {
        startConnect("menu.html");

        SpotifyAuthService.Outcome out = auth.handleCallback(session, 7, "forged-state", "c", null);

        assertEquals(400, out.status);
        assertEquals("INVALID_STATE", out.errorCode);
        assertEquals(0, http.calls().size());
        assertNull(store.load(7));
    }

    @Test
    @DisplayName("P05: callback with no state in the session (never started) -> 400")
    void callback_noSessionState_400() {
        assertEquals(400, auth.handleCallback(session, 7, "anything", "c", null).status);
    }

    @Test
    @DisplayName("P05: state works only once (replayed callback -> 400)")
    void callback_stateIsOneTime() {
        String state = startConnect("menu.html");
        spotifyApprovesCode();

        assertTrue(auth.handleCallback(session, 7, state, "c", null).isRedirect());
        assertEquals(400, auth.handleCallback(session, 7, state, "c", null).status);
    }

    @Test
    @DisplayName("BB11/P05: account not on approved list -> 403 with the exact message, nothing saved")
    void callback_unapprovedAccount_403() {
        String state = startConnect("menu.html");
        http.on("POST", TOKEN_URL, ok(tokenJson("acc", "ref")));
        http.on("GET", API + "/me", spotifyError(403, "User not registered in the Developer Dashboard", null));

        SpotifyAuthService.Outcome out = auth.handleCallback(session, 7, state, "c", null);

        assertEquals(403, out.status);
        assertEquals("This Spotify account isn't authorized for this app.", out.message);
        assertNull(store.load(7), "no room can be created with this account");
    }

    @Test
    @DisplayName("User clicks Cancel on Spotify's page -> back to the app with ?spotify=denied")
    void callback_userDenied() {
        String state = startConnect("menu.html");

        SpotifyAuthService.Outcome out = auth.handleCallback(session, 7, state, null, "access_denied");

        assertEquals("menu.html?spotify=denied", out.redirectTo);
        assertNull(store.load(7));
    }

    @Test
    @DisplayName("Not logged in (guest or expired session) -> 401")
    void callback_notLoggedIn_401() {
        String state = startConnect("menu.html");
        assertEquals(401, auth.handleCallback(session, null, state, "c", null).status);
    }

    @Test
    @DisplayName("P20: Spotify down during code exchange -> controlled 5xx, nothing saved")
    void callback_spotifyDown() {
        String state = startConnect("menu.html");
        http.on("POST", TOKEN_URL, status(503, "down"));

        SpotifyAuthService.Outcome out = auth.handleCallback(session, 7, state, "c", null);

        assertEquals(502, out.status);
        assertNull(store.load(7));
    }

    @Test
    @DisplayName("Security: returnTo can't send users to another website")
    void returnTo_onlyOwnPages() {
        assertEquals("menu.html", SpotifyAuthService.safeReturnTo("https://evil.example.com"));
        assertEquals("menu.html", SpotifyAuthService.safeReturnTo("//evil.example.com"));
        assertEquals("menu.html", SpotifyAuthService.safeReturnTo("room.html?code=AB12cd&x=<script>"));
        assertEquals("menu.html", SpotifyAuthService.safeReturnTo(null));
        assertEquals("room.html?code=AB12cd", SpotifyAuthService.safeReturnTo("room.html?code=AB12cd"));
    }

    @Test
    @DisplayName("Each connect attempt gets a new unguessable state")
    void states_areUnique() {
        String a = startConnect("menu.html");
        String b = startConnect("menu.html");
        assertNotEquals(a, b);
        assertTrue(a.length() >= 40);
    }
}
