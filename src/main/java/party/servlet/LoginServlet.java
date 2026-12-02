package party.servlet;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import party.db.UserDAO;
import party.model.User;
import party.util.PasswordUtil;

import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

@WebServlet("/api/login")
public class LoginServlet extends BaseApiServlet {
    private final UserDAO userDAO = new UserDAO();

    private record LoginRequest(String username, String password) {}

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!requireCsrf(req, resp)) return;

        LoginRequest body = readJson(req, resp, LoginRequest.class);
        if (body == null) return;

        String username = body.username() != null ? body.username().trim() : "";
        String password = body.password() != null ? body.password() : "";

        if (username.isEmpty() || password.isEmpty()) {
            sendError(resp, 400, "MISSING_FIELDS", "Username and password are required.");
            return;
        }

        try {
            User user = userDAO.findByUsername(username);
            if (user == null || !PasswordUtil.verify(password, user.getPasswordHash())) {
                sendError(resp, 401, "INVALID_CREDENTIALS", "Invalid username or password.");
                return;
            }

            HttpSession oldSession = req.getSession(false);
            if (oldSession != null) {
                oldSession.invalidate();
            }

            HttpSession session = req.getSession(true);
            session.setAttribute(USER_ID, user.getUserId());
            session.setAttribute(DISPLAY_NAME, user.getUsername());
            String csrfToken = getOrCreateCsrfToken(req);

            boolean spotifyConnected = user.getSpotifyAccessToken() != null
                    && user.getSpotifyRefreshToken() != null && !user.getSpotifyRefreshToken().isBlank();

            Map<String, Object> payload = new HashMap<>();
            payload.put("userId", user.getUserId());
            payload.put("username", user.getUsername());
            payload.put("accountType", "USER");
            payload.put("spotifyConnected", spotifyConnected);
            payload.put("csrfToken", csrfToken);

            sendJson(resp, 200, payload);
        } catch (SQLException e) {
            sendError(resp, 500, "DB_ERROR", "Authentication failed due to a server error.");
        }
    }
}
