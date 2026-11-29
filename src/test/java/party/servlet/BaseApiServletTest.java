package party.servlet;

import jakarta.servlet.http.*;
import org.junit.jupiter.api.Test;
import party.model.User;
import java.io.*;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static party.TestProxy.of;

class BaseApiServletTest {
    BaseApiServlet servlet = new BaseApiServlet() {};
    Map<String, Object> attributes = new HashMap<>();
    Map<String, String> headers = new HashMap<>();
    String body = "{}", contentType = "application/json", csrfHeader;
    int status;
    boolean hasSession;
    StringWriter output = new StringWriter();
    HttpSession session = of(HttpSession.class, (proxy, method, args) -> {
        return switch (method.getName()) {
            case "getAttribute" -> attributes.get(args[0]);
            case "setAttribute" -> { attributes.put((String) args[0], args[1]); yield null; }
            default -> null;
        };
    });
    HttpServletRequest request = of(HttpServletRequest.class, (proxy, method, args) -> {
        return switch (method.getName()) {
            case "getSession" -> { if (Boolean.TRUE.equals(args[0])) hasSession = true; yield hasSession ? session : null; }
            case "getContentType" -> contentType;
            case "getReader" -> new BufferedReader(new StringReader(body));
            case "getHeader" -> csrfHeader;
            default -> null;
        };
    });
    HttpServletResponse response = of(HttpServletResponse.class, (proxy, method, args) -> {
        return switch (method.getName()) {
            case "setStatus" -> { status = (int) args[0]; yield null; }
            case "getWriter" -> new PrintWriter(output);
            case "setHeader" -> { headers.put((String) args[0], (String) args[1]); yield null; }
            default -> null;
        };
    });
    record Payload(String username) {}

    @Test void missingSessionDoesNotCreateOne() throws Exception {
        assertFalse(servlet.requireParticipant(request, response));
        assertFalse(hasSession);
        assertEquals(401, status);
        assertTrue(output.toString().contains("SESSION_REQUIRED"));
    }
    @Test void guestsCanParticipateButNeedLoginForAuthenticatedActions() throws Exception {
        hasSession = true; attributes.put("guestId", "guest-1");
        assertTrue(servlet.requireParticipant(request, response));
        assertFalse(servlet.requireAuthenticatedUser(request, response));
        assertEquals(401, status);
    }
    @Test void userIdentityTakesPrecedenceOverStaleGuest() throws Exception {
        hasSession = true; attributes.put("userId", 12); attributes.put("guestId", "old");
        assertEquals(12, servlet.getLoggedInUserId(request));
        assertNull(servlet.getGuestId(request));
        assertTrue(servlet.requireAuthenticatedUser(request, response));
    }
    @Test void csrfRequiresMatchingSessionToken() throws Exception {
        assertFalse(servlet.requireCsrf(request, response));
        String token = servlet.getOrCreateCsrfToken(request);
        assertEquals(token, servlet.getOrCreateCsrfToken(request));
        assertTrue(token.length() >= 40);
        csrfHeader = "wrong";
        assertFalse(servlet.requireCsrf(request, response));
        csrfHeader = token;
        assertTrue(servlet.requireCsrf(request, response));
    }
    @Test void hostGuardUsesAuthoritativeRoomOwner() throws Exception {
        hasSession = true; attributes.put("userId", 12);
        party.model.Room room = new party.model.Room(); room.setHostUserId(13);
        assertFalse(servlet.requireHost(request, response, room));
        assertEquals(403, status);
        room.setHostUserId(12);
        assertTrue(servlet.requireHost(request, response, room));
        room.setHostUserId(null);
        assertFalse(servlet.requireHost(request, response, room));
    }
    @Test void identityNamespacesDoNotCollide() {
        hasSession = true; attributes.put("guestId", "12");
        assertEquals("g:12", servlet.getSessionIdentity(request));
        attributes.put("userId", 12);
        assertEquals("u:12", servlet.getSessionIdentity(request));
    }
    @Test void acceptsJsonObject() throws Exception {
        body = "{\"username\":\"Kenzie\"}";
        assertEquals("Kenzie", servlet.readJson(request, response, Payload.class).username());
    }
    @Test void rejectsInvalidJsonForms() throws Exception {
        for (String value : new String[]{"", "null", "[]", "{", "{} {}", "{name:'x'}", "{\"name\":NaN}"}) {
            body = value;
            assertNull(servlet.readJson(request, response, Payload.class), value);
            assertEquals(400, status, value);
        }
    }
    @Test void rejectsWrongMediaTypeAndOversizedBody() throws Exception {
        contentType = "text/plain";
        assertNull(servlet.readJson(request, response, Payload.class));
        assertEquals(415, status);
        contentType = "application/json"; body = " ".repeat(65537);
        assertNull(servlet.readJson(request, response, Payload.class));
        assertEquals(413, status);
    }
    @Test void doesNotSerializeSecretsAndWritesUtcDates() throws Exception {
        User user = new User(); user.setUserId(1); user.setUsername("Kenzie");
        user.setPasswordHash("secret-hash"); user.setSpotifyAccessToken("secret-access");
        user.setSpotifyRefreshToken("secret-refresh");
        user.setCreatedAt(LocalDateTime.of(2026, 11, 25, 12, 0));
        servlet.sendJson(response, 200, user);
        String json = output.toString();
        assertFalse(json.contains("secret"));
        assertFalse(json.contains("passwordHash"));
        assertTrue(json.contains("2026-11-25T12:00:00Z"));
        assertEquals("no-store", headers.get("Cache-Control"));
    }
    @Test void noContentHasNoBody() throws Exception {
        servlet.sendJson(response, 204, Map.of("unused", true));
        assertEquals("", output.toString());
    }
}
