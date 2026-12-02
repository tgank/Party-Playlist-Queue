package com.partyqueue.queue;

import com.google.gson.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;
import java.util.regex.*;

/** Optional adapter: delegate from the team's servlet mapped to /api/rooms/*.
 * No @WebServlet annotation: do not create a second competing rooms servlet.
 * Requires the project's existing Gson 2.10 and Jakarta Servlet 6.0 dependencies.
 */
public final class QueueHttpHandler {
    private static final Pattern ROUTE = Pattern.compile("/(\\d+)/queue(?:/(\\d+)/vote)?/?");
    private static final System.Logger LOG = System.getLogger(QueueHttpHandler.class.getName());
    private final QueueService service;
    private final SongResolver songs;
    private final Gson gson = new Gson();

    @FunctionalInterface public interface SongResolver {
        /** Validate track against Spotify/server cache, upsert songs by spotify_uri,
         * then return LOCAL songs.song_id. Never trust client title/artist/submitter. */
        int resolveAndStore(int roomId, String spotifyTrackId) throws SQLException;
    }

    public QueueHttpHandler(QueueService service, SongResolver songs) {
        this.service = Objects.requireNonNull(service);
        this.songs = Objects.requireNonNull(songs);
    }

    /** Returns false for routes belonging to other features. Call BEFORE other routing.
     * Pass a servlet mapping /api/rooms/* so getPathInfo() is /{roomId}/queue/.... */
    public boolean handle(HttpServletRequest request, HttpServletResponse response) throws IOException {
        return handle(request, response, request.getPathInfo());
    }

    public boolean handle(HttpServletRequest request, HttpServletResponse response, String roomPath) throws IOException {
        Matcher route = ROUTE.matcher(Objects.toString(roomPath, ""));
        if (!route.matches()) return false;
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.setHeader("Cache-Control", "no-store");
        try {
            int roomId = positiveId(route.group(1));
            Integer queueId = route.group(2) == null ? null : positiveId(route.group(2));
            HttpSession session = request.getSession(false);
            Participant actor = actor(session);
            String method = request.getMethod();
            boolean read = queueId == null && "GET".equals(method);
            boolean add = queueId == null && "POST".equals(method);
            boolean vote = queueId != null && "PUT".equals(method);
            if (!read && !add && !vote) {
                response.setHeader("Allow", queueId == null ? "GET, POST" : "PUT");
                throw new QueueService.QueueException(405, "METHOD_NOT_ALLOWED", "Unsupported queue method.");
            }
            if (!read) requireCsrf(request, session);
            if (read) {
                write(response, 200, service.getQueue(roomId, actor));
            } else if (add) {
                JsonObject body = body(request);
                JsonElement track = body.get("spotifyTrackId");
                if (track == null || !track.isJsonPrimitive() || !track.getAsJsonPrimitive().isString()
                        || !track.getAsString().matches("[A-Za-z0-9]{22}"))
                    throw new QueueService.QueueException(400, "INVALID_TRACK", "A Spotify track ID is required.");
                // Authorize before contacting Spotify. Service checks again in the mutation transaction.
                service.getQueue(roomId, actor);
                int songId = songs.resolveAndStore(roomId, track.getAsString());
                QueueService.Result result = service.addSong(roomId, songId, actor);
                write(response, "ADDED".equals(result.outcome()) ? 201 : 200, result);
            } else {
                JsonElement upvoted = body(request).get("upvoted");
                if (upvoted == null || !upvoted.isJsonPrimitive() || !upvoted.getAsJsonPrimitive().isBoolean())
                    throw new QueueService.QueueException(400, "INVALID_VOTE", "upvoted must be a boolean.");
                write(response, 200, service.setVote(roomId, queueId, actor, upvoted.getAsBoolean()));
            }
        } catch (QueueService.QueueException e) {
            write(response, e.status, Map.of("error", e.code, "message", e.getMessage()));
        } catch (JsonParseException | IllegalStateException | NumberFormatException e) {
            write(response, 400, Map.of("error", "INVALID_JSON", "message", "Invalid request data."));
        } catch (SQLException e) {
            LOG.log(System.Logger.Level.ERROR, "Queue database request failed", e);
            write(response, 500, Map.of("error", "DATABASE_ERROR", "message", "Unable to update the queue. Please try again."));
        }
        return true;
    }

    private static Participant actor(HttpSession session) {
        if (session == null) throw new QueueService.QueueException(401, "LOGIN_REQUIRED", "An active session is required.");
        Object userId = session.getAttribute("userId");
        if (userId instanceof Number number && number.intValue() > 0) return Participant.user(number.intValue());
        Object guestId = session.getAttribute("guestId");
        if (guestId instanceof String id && !id.isBlank() && id.length() <= 64) return Participant.guest(id);
        throw new QueueService.QueueException(401, "LOGIN_REQUIRED", "An active session is required.");
    }

    private static void requireCsrf(HttpServletRequest request, HttpSession session) {
        Object saved = session.getAttribute("csrfToken");
        String supplied = request.getHeader("X-CSRF-Token");
        if (!(saved instanceof String expected) || expected.isBlank() || supplied == null
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8)))
            throw new QueueService.QueueException(403, "CSRF_FAILED", "Reload the room and try again.");
    }

    private static int positiveId(String raw) {
        try {
            int id = Integer.parseInt(raw);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) { }
        throw new QueueService.QueueException(400, "INVALID_ID", "Invalid room or queue ID.");
    }

    private static JsonObject body(HttpServletRequest request) throws IOException {
        String type = request.getContentType();
        if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/json"))
            throw new QueueService.QueueException(415, "JSON_REQUIRED", "Send application/json.");
        StringBuilder text = new StringBuilder();
        Reader reader = request.getReader();
        char[] buffer = new char[1024];
        int count;
        while ((count = reader.read(buffer)) != -1) {
            text.append(buffer, 0, count);
            if (text.length() > 4096)
                throw new QueueService.QueueException(413, "BODY_TOO_LARGE", "Request is too large.");
        }
        JsonElement json = JsonParser.parseString(text.toString());
        if (!json.isJsonObject()) throw new JsonParseException("Expected an object");
        return json.getAsJsonObject();
    }

    private void write(HttpServletResponse response, int status, Object data) throws IOException {
        response.setStatus(status);
        gson.toJson(data, response.getWriter());
    }
}
