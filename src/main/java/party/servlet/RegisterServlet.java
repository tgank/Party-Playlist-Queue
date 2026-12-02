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

@WebServlet("/api/register")
public class RegisterServlet extends BaseApiServlet {
    private final UserDAO userDAO = new UserDAO();

    private record RegisterRequest(String username, String password) {}

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (!requireCsrf(req, resp)) return;

        RegisterRequest body = readJson(req, resp, RegisterRequest.class);
        if (body == null) return;

        String username = body.username() != null ? body.username().trim() : "";
        String password = body.password() != null ? body.password() : "";

        if (username.isEmpty() || password.isEmpty()) {
            sendError(resp, 400, "MISSING_FIELDS", "Username and password are required.");
            return;
        }
        if (username.length() > 50) {
            sendError(resp, 400, "INVALID_USERNAME", "Username must be 50 characters or fewer.");
            return;
        }
        if (password.length() < 6) {
            sendError(resp, 400, "WEAK_PASSWORD", "Password must be at least 6 characters.");
            return;
        }

        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            sendError(resp, 400, "INVALID_PASSWORD", "Password must be 72 UTF-8 bytes or fewer.");
            return;
        }

        try {
            if (userDAO.findByUsername(username) != null) {
                sendError(resp, 409, "USERNAME_TAKEN", "Username is already taken");
                return;
            }

            String activeGuestId = getGuestId(req);
            String passwordHash = PasswordUtil.hash(password);
            User createdUser = userDAO.createUserWithOptionalGuestMigration(
                    username, passwordHash, activeGuestId);

            HttpSession oldSession = req.getSession(false);
            if (oldSession != null) {
                oldSession.invalidate();
            }

            HttpSession newSession = req.getSession(true);
            newSession.setAttribute(USER_ID, createdUser.getUserId());
            newSession.setAttribute(DISPLAY_NAME, createdUser.getUsername());
            String csrfToken = getOrCreateCsrfToken(req);

            Map<String, Object> payload = new HashMap<>();
            payload.put("userId", createdUser.getUserId());
            payload.put("username", createdUser.getUsername());
            payload.put("accountType", "USER");
            payload.put("spotifyConnected", false);
            payload.put("csrfToken", csrfToken);

            sendJson(resp, 201, payload);
        } catch (SQLException e) {
            if (e.getErrorCode() == 1062) {
                sendError(resp, 409, "USERNAME_TAKEN", "Username is already taken");
            } else {
                sendError(resp, 500, "DB_ERROR", "Unable to create account.");
            }
        }
    }
}
