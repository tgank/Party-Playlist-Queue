package party.spotify;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * The OAuth 2.0 "Authorization Code" flow, written without any servlet
 * classes so it can be unit tested. SpotifyAuthServlet is a thin wrapper.
 *
 *   1. /connect  : make a random state, save it in the session, send the browser to Spotify
 *   2. Spotify   : user logs in and clicks Agree
 *   3. /callback : check state matches, trade code for tokens, check the
 *                  account is approved (GET /me), save tokens, go back to the app
 */
public class SpotifyAuthService {

    /** Session attribute names (prefixed so they can't clash with other sections). */
    public static final String STATE_ATTR = "spotify.oauthState";
    public static final String RETURN_ATTR = "spotify.returnTo";

    public static final String DEFAULT_RETURN = "menu.html";

    /**
     * Pages we are allowed to send people back to after connecting.
     * Only our own pages; this blocks "open redirect" tricks like returnTo=https://evil.com.
     * room.html?code=AB12cd is allowed so "Become Host" can come back to the room.
     */
    private static final Pattern SAFE_RETURN =
        Pattern.compile("^(menu|room|summary)\\.html(\\?code=[A-Za-z0-9]{6})?$");

    /** Tiny view of HttpSession so tests can use a HashMap instead. */
    public interface Session {
        Object get(String name);
        void set(String name, Object value);
        void remove(String name);
    }

    /** What the servlet should do after the callback. */
    public static final class Outcome {
        public final int status;           // 302 = redirect, otherwise an error status
        public final String redirectTo;    // page relative to the app root (when status == 302)
        public final String errorCode;     // e.g. "INVALID_STATE" (when status != 302)
        public final String message;       // user-facing message (when status != 302)

        private Outcome(int status, String redirectTo, String errorCode, String message) {
            this.status = status;
            this.redirectTo = redirectTo;
            this.errorCode = errorCode;
            this.message = message;
        }

        static Outcome redirect(String page) {
            return new Outcome(302, page, null, null);
        }

        static Outcome error(int status, String code, String message) {
            return new Outcome(status, null, code, message);
        }

        public boolean isRedirect() { return status == 302; }
    }

    private final SpotifyClient client;
    private final SecureRandom random = new SecureRandom();

    public SpotifyAuthService(SpotifyClient client) {
        this.client = client;
    }

    // ---------------------------------------------------------------- step 1

    /**
     * Starts the connect flow. Returns the Spotify URL to redirect to.
     * @param requestedReturn where to come back to (e.g. "room.html?code=AB12cd"); unsafe values fall back to menu.html
     */
    public String beginConnect(Session session, String requestedReturn) {
        String state = newState();
        session.set(STATE_ATTR, state);
        session.set(RETURN_ATTR, safeReturnTo(requestedReturn));
        return client.authorize(state);
    }

    // ---------------------------------------------------------------- step 3

    /**
     * Handles GET /api/spotify/callback?code=...&state=...  (or ?error=access_denied&state=...)
     *
     * Results (Tech Spec, API table, tests P05 and BB 10-11):
     *   not logged in              -> 401
     *   state missing / wrong      -> 400 INVALID_STATE (nothing saved)
     *   user clicked Cancel        -> back to the page with ?spotify=denied
     *   account not on approved list -> 403 "This Spotify account isn't authorized for this app" (nothing saved)
     *   success                    -> tokens saved, back to the page with ?spotify=connected
     */
    public Outcome handleCallback(Session session, Integer userId,
                                  String returnedState, String code, String spotifyError) {
        // Read and immediately delete the state, so it can only ever be used once.
        Object expected = session.get(STATE_ATTR);
        session.remove(STATE_ATTR);
        Object storedReturn = session.get(RETURN_ATTR);
        session.remove(RETURN_ATTR);
        String returnTo = storedReturn instanceof String ? (String) storedReturn : DEFAULT_RETURN;

        if (userId == null) {
            return Outcome.error(401, "NOT_LOGGED_IN", "Log in before connecting Spotify.");
        }
        if (!(expected instanceof String) || returnedState == null
                || !constantTimeEquals((String) expected, returnedState)) {
            return Outcome.error(400, "INVALID_STATE",
                "This Spotify sign-in link expired or didn't match. Please try connecting again.");
        }
        if (spotifyError != null) {
            return Outcome.redirect(withParam(returnTo, "spotify", "denied"));
        }
        if (code == null || code.isBlank()) {
            return Outcome.error(400, "INVALID_CODE", "Spotify didn't send an authorization code. Please try again.");
        }

        try {
            SpotifyTokens tokens = client.exchangeCode(code);
            client.fetchSpotifyUserId(tokens.getAccessToken());   // throws 403 if not approved
            client.saveTokens(userId, tokens);
            return Outcome.redirect(withParam(returnTo, "spotify", "connected"));
        } catch (SpotifyException e) {
            return Outcome.error(e.getHttpStatus(), e.getReason().name(), e.getReason().userMessage);
        }
    }

    // ---------------------------------------------------------------- helpers

    /** 32 random bytes, URL-safe. Unguessable, so a forged callback can't match it. */
    String newState() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String safeReturnTo(String requested) {
        if (requested != null && SAFE_RETURN.matcher(requested).matches()) return requested;
        return DEFAULT_RETURN;
    }

    private static String withParam(String page, String key, String value) {
        return page + (page.contains("?") ? "&" : "?") + key + "=" + value;
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
