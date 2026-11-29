package party.spotify;

import static org.junit.jupiter.api.Assertions.*;
import static party.TestProxy.of;
import static party.spotify.TestSupport.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * SpotifyAuthServlet through Kenzie's BaseApiServlet, using her TestProxy
 * to fake the request/response/session (same style as BaseApiServletTest).
 */
class SpotifyAuthServletTest {

    private InMemoryTokenStore store;
    private FakeSpotifyHttp http;
    private SpotifyAuthServlet servlet;

    private final Map<String, Object> attributes = new HashMap<>();
    private final Map<String, String> params = new HashMap<>();
    private final Map<String, String> headers = new HashMap<>();
    private String pathInfo;
    private boolean hasSession;
    private int status = 200;
    private String redirect;
    private final StringWriter output = new StringWriter();

    private final HttpSession session = of(HttpSession.class, (proxy, method, args) -> switch (method.getName()) {
        case "getAttribute" -> attributes.get(args[0]);
        case "setAttribute" -> { attributes.put((String) args[0], args[1]); yield null; }
        case "removeAttribute" -> { attributes.remove(args[0]); yield null; }
        default -> null;
    });

    private final HttpServletRequest request = of(HttpServletRequest.class, (proxy, method, args) -> switch (method.getName()) {
        case "getSession" -> {
            if (args != null && args.length == 1 && Boolean.TRUE.equals(args[0])) hasSession = true;
            yield hasSession ? session : null;
        }
        case "getPathInfo" -> pathInfo;
        case "getParameter" -> params.get(args[0]);
        case "getContextPath" -> "/PartyPlaylistQueue";
        default -> null;
    });

    private final HttpServletResponse response = of(HttpServletResponse.class, (proxy, method, args) -> switch (method.getName()) {
        case "setStatus" -> { status = (int) args[0]; yield null; }
        case "sendRedirect" -> { status = 302; redirect = (String) args[0]; yield null; }
        case "getWriter" -> new PrintWriter(output, true);
        case "setHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
        default -> null;
    });

    @BeforeEach
    void setUp() {
        store = new InMemoryTokenStore();
        http = new FakeSpotifyHttp();
        SpotifyClient client = new SpotifyClient(config(), store, http,
            new MutableClock(Instant.parse("2026-12-01T20:00:00Z")));
        servlet = new SpotifyAuthServlet() {
            private static final long serialVersionUID = 1L;
            @Override SpotifyClient client() { return client; }
            @Override public void log(String msg) { /* no servlet container in unit tests */ }
            @Override public void log(String msg, Throwable t) { }
        };
    }

    private void loggedIn(int userId) {
        hasSession = true;
        attributes.put("userId", userId);   // BaseApiServlet.USER_ID
    }

    private void get(String path) throws Exception {
        pathInfo = path;
        servlet.doGet(request, response);
    }

    // ---------------------------------------------------------------- /connect

    @Test
    @DisplayName("Guest cannot connect Spotify -> 401 LOGIN_REQUIRED, no redirect")
    void connect_guest401() throws Exception {
        hasSession = true;
        attributes.put("guestId", "guest-1");
        get("/connect");
        assertEquals(401, status);
        assertNull(redirect);
        assertTrue(output.toString().contains("LOGIN_REQUIRED"));
    }

    @Test
    @DisplayName("No session -> 401 and no session is created")
    void connect_noSession401() throws Exception {
        get("/connect");
        assertEquals(401, status);
        assertFalse(hasSession);
    }

    @Test
    @DisplayName("BB10: logged-in user is sent to Spotify, with a one-time state saved in the session")
    void connect_redirectsToSpotify() throws Exception {
        loggedIn(7);
        params.put("returnTo", "room.html?code=AB12cd");
        get("/connect");

        assertEquals(302, status);
        assertTrue(redirect.startsWith("https://accounts.spotify.com/authorize?"));
        String state = (String) attributes.get(SpotifyAuthService.STATE_ATTR);
        assertNotNull(state);
        assertTrue(redirect.contains("state=" + state));
        assertEquals("room.html?code=AB12cd", attributes.get(SpotifyAuthService.RETURN_ATTR));
    }

    // ---------------------------------------------------------------- /callback

    @Test
    @DisplayName("BB10/P05: full connect -> tokens saved, back to /PartyPlaylistQueue/<returnTo>")
    void callback_success() throws Exception {
        loggedIn(7);
        params.put("returnTo", "room.html?code=AB12cd");
        get("/connect");
        String state = (String) attributes.get(SpotifyAuthService.STATE_ATTR);

        http.on("POST", TOKEN_URL, ok(tokenJson("acc", "ref")));
        http.on("GET", API + "/me", ok("{\"id\":\"tali\"}"));
        params.clear();
        params.put("state", state);
        params.put("code", "auth-code");
        redirect = null;
        get("/callback");

        assertEquals(302, status);
        assertEquals("/PartyPlaylistQueue/room.html?code=AB12cd&spotify=connected", redirect);
        assertEquals("acc", store.load(7).getAccessToken());
        assertNull(attributes.get(SpotifyAuthService.STATE_ATTR), "state is single-use");
    }

    @Test
    @DisplayName("P05: forged state -> 400 HTML page, nothing saved")
    void callback_badState400() throws Exception {
        loggedIn(7);
        get("/connect");
        params.put("state", "forged");
        params.put("code", "c");
        get("/callback");

        assertEquals(400, status);
        assertTrue(output.toString().contains("<!DOCTYPE html>"));
        assertNull(store.load(7));
        assertEquals(0, http.callsTo("POST", TOKEN_URL));
    }

    @Test
    @DisplayName("BB11: unapproved Spotify account -> 403 page with the exact message")
    void callback_unapproved403() throws Exception {
        loggedIn(7);
        get("/connect");
        http.on("POST", TOKEN_URL, ok(tokenJson("acc", "ref")));
        http.on("GET", API + "/me", spotifyError(403, "User not registered in the Developer Dashboard", null));
        params.put("state", (String) attributes.get(SpotifyAuthService.STATE_ATTR));
        params.put("code", "c");
        get("/callback");

        assertEquals(403, status);
        assertTrue(output.toString().contains("This Spotify account isn&#39;t authorized for this app.")
                || output.toString().contains("This Spotify account isn't authorized for this app."));
        assertNull(store.load(7));
    }

    @Test
    @DisplayName("Callback with no session (localhost vs 127.0.0.1) -> 400 page with the fix")
    void callback_noSession400() throws Exception {
        get("/callback");
        assertEquals(400, status);
        assertTrue(output.toString().contains("127.0.0.1"));
    }

    // ---------------------------------------------------------------- /status and errors

    @Test
    @DisplayName("/status reports connected false then true; tokens never in the JSON (P25)")
    void status_reportsConnection() throws Exception {
        loggedIn(1);
        get("/status");
        assertEquals(200, status);
        assertTrue(output.toString().contains("\"connected\":false"));

        store.tokens.put(1, new SpotifyTokens("SECRET-ACCESS", "SECRET-REFRESH", Instant.now().plusSeconds(600)));
        output.getBuffer().setLength(0);
        get("/status");
        assertTrue(output.toString().contains("\"connected\":true"));
        assertFalse(output.toString().contains("SECRET"));
    }

    @Test
    @DisplayName("/status for a guest -> 401")
    void status_guest401() throws Exception {
        get("/status");
        assertEquals(401, status);
    }

    @Test
    @DisplayName("Unknown path -> 404 in the team error format")
    void unknown404() throws Exception {
        get("/nope");
        assertEquals(404, status);
        assertTrue(output.toString().contains("\"error\":\"NOT_FOUND\""));
    }
}
