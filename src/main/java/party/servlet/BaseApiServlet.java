package party.servlet;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonElement;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonSerializer;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;

/** Shared helpers only; concrete feature servlets own route mappings and authorization. */
public abstract class BaseApiServlet extends HttpServlet {
    public static final String USER_ID = "userId";
    public static final String GUEST_ID = "guestId";
    public static final String DISPLAY_NAME = "displayName";
    public static final String CSRF_TOKEN = "csrfToken";
    private static final int MAX_JSON_CHARS = 65536;
    private static final SecureRandom RANDOM = new SecureRandom();
    protected static final Gson GSON = new GsonBuilder()
        .registerTypeAdapter(LocalDateTime.class, (JsonSerializer<LocalDateTime>)
            (value, type, context) -> context.serialize(value.atOffset(ZoneOffset.UTC)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)))
        .registerTypeAdapter(LocalDateTime.class, (JsonDeserializer<LocalDateTime>)
            (value, type, context) -> java.time.OffsetDateTime.parse(value.getAsString())
                .withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime())
        .create();

    protected void sendJson(HttpServletResponse response, int status, Object body) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        if (status != HttpServletResponse.SC_NO_CONTENT) {
            GSON.toJson(body, response.getWriter());
        }
    }

    protected void sendError(HttpServletResponse response, int status, String error, String message)
            throws IOException {
        sendJson(response, status, new ApiError(error, message));
    }

    /** Returns null after writing the error. Caller must return immediately in that case. */
    protected <T> T readJson(HttpServletRequest request, HttpServletResponse response, Class<T> type)
            throws IOException {
        String contentType = request.getContentType();
        if (contentType == null || !contentType.split(";", 2)[0].trim()
                .toLowerCase(Locale.ROOT).equals("application/json")) {
            sendError(response, 415, "UNSUPPORTED_MEDIA_TYPE", "Use application/json.");
            return null;
        }
        request.setCharacterEncoding("UTF-8");
        StringBuilder body = new StringBuilder();
        char[] buffer = new char[2048];
        int count;
        var reader = request.getReader();
        while ((count = reader.read(buffer)) != -1) {
            body.append(buffer, 0, count);
            if (body.length() > MAX_JSON_CHARS) {
                sendError(response, 413, "BODY_TOO_LARGE", "JSON body is too large.");
                return null;
            }
        }
        try {
            // Gson's convenience parser is lenient; the streaming reader below enforces JSON syntax.
            var jsonReader = new com.google.gson.stream.JsonReader(new java.io.StringReader(body.toString()));
            jsonReader.setLenient(false);
            JsonElement json = GSON.getAdapter(JsonElement.class).read(jsonReader);
            if (jsonReader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT || !json.isJsonObject()) {
                throw new JsonParseException("Expected one object");
            }
            return GSON.fromJson(json, type);
        } catch (JsonParseException | IllegalStateException | IOException e) {
            sendError(response, 400, "INVALID_JSON", "Provide one valid JSON object.");
            return null;
        }
    }

    protected Integer getLoggedInUserId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) return null;
        Object id = session.getAttribute(USER_ID);
        return id instanceof Integer && (Integer) id > 0 ? (Integer) id : null;
    }

    protected String getGuestId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || getLoggedInUserId(request) != null) return null;
        Object id = session.getAttribute(GUEST_ID);
        return id instanceof String && !((String) id).isBlank() ? (String) id : null;
    }

    /** Matches the reference core identity format while keeping user and guest IDs distinct. */
    protected String getSessionIdentity(HttpServletRequest request) {
        Integer userId = getLoggedInUserId(request);
        if (userId != null) return "u:" + userId;
        String guestId = getGuestId(request);
        return guestId == null ? null : "g:" + guestId;
    }

    /** Caller loads the authoritative room inside the room mutation lock/transaction. */
    protected boolean requireHost(HttpServletRequest request, HttpServletResponse response,
            party.model.Room room) throws IOException {
        if (!requireAuthenticatedUser(request, response)) return false;
        if (room == null) {
            sendError(response, 404, "ROOM_NOT_FOUND", "Room not found.");
            return false;
        }
        if (getLoggedInUserId(request).equals(room.getHostUserId())) return true;
        sendError(response, 403, "NOT_HOST", "Only the host can perform this action.");
        return false;
    }

    protected boolean requireAuthenticatedUser(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (getLoggedInUserId(request) != null) return true;
        sendError(response, 401, "LOGIN_REQUIRED", "Login required.");
        return false;
    }

    protected boolean requireParticipant(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (getLoggedInUserId(request) != null || getGuestId(request) != null) return true;
        sendError(response, 401, "SESSION_REQUIRED", "An active session is required.");
        return false;
    }

    /** Auth owner calls this for GET /api/me; it may create an anonymous session for login CSRF. */
    protected String getOrCreateCsrfToken(HttpServletRequest request) {
        HttpSession session = request.getSession(true);
        synchronized (session) {
            Object existing = session.getAttribute(CSRF_TOKEN);
            if (existing instanceof String) return (String) existing;
            byte[] bytes = new byte[32];
            RANDOM.nextBytes(bytes);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            session.setAttribute(CSRF_TOKEN, token);
            return token;
        }
    }

    /** Call for every state-changing endpoint, including login/register/guest/logout. */
    protected boolean requireCsrf(HttpServletRequest request, HttpServletResponse response) throws IOException {
        HttpSession session = request.getSession(false);
        Object expected = session == null ? null : session.getAttribute(CSRF_TOKEN);
        String supplied = request.getHeader("X-CSRF-Token");
        if (expected instanceof String && supplied != null
                && MessageDigest.isEqual(((String) expected).getBytes(StandardCharsets.UTF_8),
                    supplied.getBytes(StandardCharsets.UTF_8))) return true;
        sendError(response, 403, "CSRF_INVALID", "Refresh your session and retry.");
        return false;
    }

    protected record ApiError(String error, String message) {}
}
