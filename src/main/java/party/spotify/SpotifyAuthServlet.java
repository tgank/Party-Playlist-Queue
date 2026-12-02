package party.spotify;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.Map;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import party.servlet.BaseApiServlet;

/**
 * Section 3 (Tali). Routes, all GET:
 *
 *   /api/spotify/connect?returnTo=room.html%3Fcode%3DAB12cd
 *        302 to Spotify's consent page. 401 LOGIN_REQUIRED for guests / no session.
 *   /api/spotify/callback?code=..&state=..
 *        Spotify sends the browser here. Saves tokens, then 302 back into the app
 *        (returnTo + ?spotify=connected). Errors render a small HTML page with
 *        the right status: 400 bad state, 403 account not approved, 5xx Spotify down.
 *   /api/spotify/status
 *        200 {"connected": true|false} for the logged-in user. 401 for guests.
 *
 * CSRF: these are GETs that change nothing on our server except /callback,
 * which is protected by the one-time OAuth state (CONTRIBUTING.md:
 * "OAuth callbacks validate OAuth state separately"), not X-CSRF-Token.
 *
 * Front end (e.g. Leen's spotifyConnectUrl):
 *   'api/spotify/connect?returnTo=' + encodeURIComponent('room.html?code=' + roomCode)
 */
@WebServlet("/api/spotify/*")
public class SpotifyAuthServlet extends BaseApiServlet {

    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String path = request.getPathInfo() == null ? "" : request.getPathInfo();
        try {
            switch (path) {
                case "/connect" -> connect(request, response);
                case "/callback" -> callback(request, response);
                case "/status" -> status(request, response);
                default -> sendError(response, 404, "NOT_FOUND", "Unknown Spotify endpoint.");
            }
        } catch (IllegalStateException e) {
            log("Spotify configuration unavailable", e);
            if ("/status".equals(path)) {
                sendError(response, 503, "SPOTIFY_UNAVAILABLE", "Spotify is unavailable on this server.");
            } else {
                sendPage(response, 503, "Spotify is unavailable on this server. Ask the administrator to check its configuration.");
            }
        }
    }

    private void connect(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!requireAuthenticatedUser(request, response)) return;   // 401 LOGIN_REQUIRED for guests
        HttpSession session = request.getSession(false);
        SpotifyAuthService auth = new SpotifyAuthService(client());
        response.sendRedirect(auth.beginConnect(wrap(session), request.getParameter("returnTo")));
    }

    private void callback(HttpServletRequest request, HttpServletResponse response) throws IOException {
        HttpSession session = request.getSession(false);
        if (session == null) {
            // Usually a localhost vs 127.0.0.1 mix-up: the session cookie belongs to the other host name.
            sendPage(response, 400, "Your session was lost while connecting Spotify. "
                + "Open UpNext at the same origin as the configured Spotify callback. For local testing, use 127.0.0.1 consistently.");
            return;
        }
        SpotifyAuthService auth = new SpotifyAuthService(client());
        SpotifyAuthService.Outcome out = auth.handleCallback(
            wrap(session), getLoggedInUserId(request),
            request.getParameter("state"), request.getParameter("code"), request.getParameter("error"));
        if (out.isRedirect()) {
            response.sendRedirect(request.getContextPath() + "/" + out.redirectTo);
        } else {
            if (out.status >= 500) log("Spotify connect failed: " + out.errorCode);   // never log tokens
            sendPage(response, out.status, out.message);
        }
    }

    private void status(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!requireAuthenticatedUser(request, response)) return;
        try {
            sendJson(response, 200, Map.of("connected", client().isConnected(getLoggedInUserId(request))));
        } catch (SpotifyTokenStore.SpotifyStoreException e) {
            log("Could not read Spotify connection status", e);
            sendError(response, 500, "SERVER_ERROR", "Something went wrong. Please try again.");
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Overridable so tests can inject a client built on fakes. */
    SpotifyClient client() {
        return SpotifyClient.getInstance();
    }

    private static SpotifyAuthService.Session wrap(HttpSession s) {
        return new SpotifyAuthService.Session() {
            public Object get(String name) { return s.getAttribute(name); }
            public void set(String name, Object value) { s.setAttribute(name, value); }
            public void remove(String name) { s.removeAttribute(name); }
        };
    }

    /**
     * The callback is a full-page browser visit, so errors are a small HTML page
     * (with the correct status code) instead of raw JSON. Messages are our own
     * constants, escaped anyway.
     */
    private static void sendPage(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("text/html");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        PrintWriter out = response.getWriter();
        out.println("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
            + "<title>Spotify connection</title><link rel=\"stylesheet\" href=\"../../css/style.css\"></head>"
            + "<body><main class=\"card page-container\" role=\"alert\"><h1>Couldn't connect Spotify</h1>"
            + "<p>" + escape(message) + "</p>"
            + "<p><a class=\"btn-secondary\" href=\"../../menu.html\">Back to Menu</a></p>"
            + "</main></body></html>");
        out.flush();
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
