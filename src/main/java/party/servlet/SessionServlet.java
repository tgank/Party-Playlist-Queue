package party.servlet;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import party.db.UserDAO;
import party.model.GuestSession;
import party.model.User;

import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@WebServlet(urlPatterns = {"/api/guest", "/api/me", "/api/me/statistics"})
public class SessionServlet extends BaseApiServlet {
    private final UserDAO userDAO = new UserDAO();

    private record GuestRequest(String displayName) {}

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!"/api/guest".equals(req.getServletPath())) {
            sendError(resp, 405, "METHOD_NOT_ALLOWED", "Method not allowed.");
            return;
        }
        if (!requireCsrf(req, resp)) return;

        GuestRequest body = readJson(req, resp, GuestRequest.class);
        if (body == null) return;

        String displayName = body.displayName() != null ? body.displayName().trim() : "";
        if (displayName.isEmpty() || displayName.length() > 50) {
            sendError(resp, 400, "INVALID_DISPLAY_NAME", "Display name must be between 1 and 50 characters.");
            return;
        }

        try {
            HttpSession oldSession = req.getSession(false);
            if (oldSession != null) {
                oldSession.invalidate();
            }

            String guestId = "guest_" + UUID.randomUUID();
            GuestSession guest = userDAO.createGuest(guestId, displayName);

            HttpSession session = req.getSession(true);
            session.setAttribute(GUEST_ID, guest.getGuestId());
            session.setAttribute(DISPLAY_NAME, guest.getDisplayName());
            String csrfToken = getOrCreateCsrfToken(req);

            Map<String, Object> payload = new HashMap<>();
            payload.put("guestId", guest.getGuestId());
            payload.put("displayName", guest.getDisplayName());
            payload.put("accountType", "GUEST");
            payload.put("spotifyConnected", false);
            payload.put("csrfToken", csrfToken);

            sendJson(resp, 201, payload);
        } catch (SQLException e) {
            sendError(resp, 500, "DB_ERROR", "Unable to create guest session.");
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String path = req.getServletPath();

        if ("/api/me/statistics".equals(path)) {
            if (!requireAuthenticatedUser(req, resp)) return;
            int userId = getLoggedInUserId(req);
            try {
                List<Map<String, Object>> stats = userDAO.getUserStats(userId);
                sendJson(resp, 200, Map.of("statistics", stats));
            } catch (SQLException e) {
                sendError(resp, 500, "DB_ERROR", "Unable to retrieve user statistics.");
            }
            return;
        }

        // GET /api/me: bootstraps an anonymous session + CSRF token so login/register/guest calls pass requireCsrf()
        String csrfToken = getOrCreateCsrfToken(req);
        Integer userId = getLoggedInUserId(req);
        String guestId = getGuestId(req);

        try {
            if (userId != null) {
                User user = userDAO.findById(userId);
                if (user == null) {
                    req.getSession(false).invalidate();
                    sendError(resp, 401, "NO_SESSION", "User account no longer exists.");
                    return;
                }
                boolean spotifyConnected = user.getSpotifyAccessToken() != null
                        && user.getSpotifyRefreshToken() != null && !user.getSpotifyRefreshToken().isBlank();

                Map<String, Object> payload = new HashMap<>();
                payload.put("userId", user.getUserId());
                payload.put("username", user.getUsername());
                payload.put("displayName", user.getUsername());
                payload.put("accountType", "USER");
                payload.put("spotifyConnected", spotifyConnected);
                payload.put("csrfToken", csrfToken);
                sendJson(resp, 200, payload);
            } else if (guestId != null) {
                GuestSession guest = userDAO.findGuestById(guestId);
                if (guest == null) {
                    req.getSession(false).invalidate();
                    sendError(resp, 401, "NO_SESSION", "Guest session expired.");
                    return;
                }
                Map<String, Object> payload = new HashMap<>();
                payload.put("guestId", guest.getGuestId());
                payload.put("displayName", guest.getDisplayName());
                payload.put("accountType", "GUEST");
                payload.put("spotifyConnected", false);
                payload.put("csrfToken", csrfToken);
                sendJson(resp, 200, payload);
            } else {
                Map<String, Object> payload = new HashMap<>();
                payload.put("authenticated", false);
                payload.put("csrfToken", csrfToken);
                sendJson(resp, 401, payload);
            }
        } catch (SQLException e) {
            sendError(resp, 500, "DB_ERROR", "Unable to verify session.");
        }
    }
}
