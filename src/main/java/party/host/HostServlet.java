package party.host;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import party.servlet.BaseApiServlet;

/**
 * Host control routes (member 7, Leen). All take the room id from the URL:
 *
 *   POST   /api/host/{roomId}/skip          body {"queueId": currentQueueId}
 *   POST   /api/host/{roomId}/song-ended    body {"queueId": currentQueueId}
 *   POST   /api/host/{roomId}/pause
 *   POST   /api/host/{roomId}/resume
 *   POST   /api/host/{roomId}/claim         (Become Host button)
 *   DELETE /api/host/{roomId}/queue/{queueId}
 *   DELETE /api/host/{roomId}/members/{membershipId}
 *   PUT    /api/host/{roomId}/backup        body {"userId": 7}  (null clears it)
 *   PATCH  /api/host/{roomId}/settings      body {"maxWaitMinutes": 20}
 *
 * The acting user always comes from the session, never from the request body.
 */
@WebServlet("/api/host/*")
public class HostServlet extends BaseApiServlet {

    private record QueueIdBody(Integer queueId) {}
    private record BackupBody(Integer userId) {}
    private record SettingsBody(Integer maxWaitMinutes) {}

    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        if ("PATCH".equals(req.getMethod())) doPatch(req, resp); // HttpServlet has no doPatch
        else super.service(req, resp);
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String[] path = path(req);
        if (path.length != 2) { notFound(resp); return; }
        String action = path[1];
        Integer userId = actor(req, resp, action.equals("claim"));
        if (userId == null) return;
        Integer roomId = parseId(path[0], resp);
        if (roomId == null) return;

        HostService service = service(resp);
        if (service == null) return;
        try {
            switch (action) {
                case "skip", "song-ended" -> {
                    Integer expected = null;
                    if (req.getContentType() != null) {
                        QueueIdBody body = readJson(req, resp, QueueIdBody.class);
                        if (body == null) return;
                        expected = body.queueId();
                    }
                    Object view = action.equals("skip")
                        ? service.skip(roomId, userId, expected)
                        : service.songEnded(roomId, userId, expected);
                    sendJson(resp, 200, view);
                }
                case "pause" -> sendJson(resp, 200, service.pause(roomId, userId));
                case "resume" -> sendJson(resp, 200, service.resume(roomId, userId));
                case "claim" -> sendJson(resp, 200, service.claimHost(roomId, userId));
                default -> notFound(resp);
            }
        } catch (HostException e) {
            fail(resp, e);
        }
    }

    @Override
    protected void doDelete(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String[] path = path(req);
        if (path.length != 3) { notFound(resp); return; }
        Integer userId = actor(req, resp, false);
        if (userId == null) return;
        Integer roomId = parseId(path[0], resp);
        if (roomId == null) return;
        Integer targetId = parseId(path[2], resp);
        if (targetId == null) return;

        HostService service = service(resp);
        if (service == null) return;
        try {
            switch (path[1]) {
                case "queue" -> { service.removeSong(roomId, userId, targetId); sendJson(resp, 204, null); }
                case "members" -> { service.removeMember(roomId, userId, targetId); sendJson(resp, 204, null); }
                default -> notFound(resp);
            }
        } catch (HostException e) {
            fail(resp, e);
        }
    }

    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String[] path = path(req);
        if (path.length != 2 || !path[1].equals("backup")) { notFound(resp); return; }
        Integer userId = actor(req, resp, false);
        if (userId == null) return;
        Integer roomId = parseId(path[0], resp);
        if (roomId == null) return;
        BackupBody body = readJson(req, resp, BackupBody.class);
        if (body == null) return;

        HostService service = service(resp);
        if (service == null) return;
        try {
            service.designateBackup(roomId, userId, body.userId());
            sendJson(resp, 204, null);
        } catch (HostException e) {
            fail(resp, e);
        }
    }

    protected void doPatch(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String[] path = path(req);
        if (path.length != 2 || !path[1].equals("settings")) { notFound(resp); return; }
        Integer userId = actor(req, resp, false);
        if (userId == null) return;
        Integer roomId = parseId(path[0], resp);
        if (roomId == null) return;
        SettingsBody body = readJson(req, resp, SettingsBody.class);
        if (body == null) return;

        HostService service = service(resp);
        if (service == null) return;
        try {
            service.setMaxWait(roomId, userId, body.maxWaitMinutes());
            sendJson(resp, 204, null);
        } catch (HostException e) {
            fail(resp, e);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Session + CSRF checks. Returns the logged-in user id, or null after sending an error. */
    private Integer actor(HttpServletRequest req, HttpServletResponse resp, boolean claiming) throws IOException {
        Integer userId = getLoggedInUserId(req);
        if (userId == null) {
            if (getGuestId(req) == null) {
                sendError(resp, 401, "SESSION_REQUIRED", "An active session is required.");
            } else if (claiming) {
                sendError(resp, 403, "LOGIN_REQUIRED", "Login required");
            } else {
                sendError(resp, 403, "NOT_HOST", "Only the host can perform this action.");
            }
            return null;
        }
        if (!requireCsrf(req, resp)) return null;
        return userId;
    }

    private HostService service(HttpServletResponse resp) throws IOException {
        Object service = getServletContext().getAttribute(HostService.ATTRIBUTE);
        if (service instanceof HostService hs) return hs;
        log("HostService is not set up. The app's startup listener must create it.");
        sendError(resp, 503, "NOT_READY", "Host controls aren't available yet.");
        return null;
    }

    private void fail(HttpServletResponse resp, HostException e) throws IOException {
        if (e.getStatus() >= 500) log("Host action failed: " + e.getCode(), e.getCause() != null ? e.getCause() : e);
        sendError(resp, e.getStatus(), e.getCode(), e.getMessage());
    }

    private static String[] path(HttpServletRequest req) {
        String info = req.getPathInfo();
        if (info == null || info.length() < 2) return new String[0];
        return info.substring(1).split("/");
    }

    private Integer parseId(String text, HttpServletResponse resp) throws IOException {
        try {
            int id = Integer.parseInt(text);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // falls through to the error below
        }
        sendError(resp, 400, "INVALID_ID", "Invalid id in the URL.");
        return null;
    }

    private void notFound(HttpServletResponse resp) throws IOException {
        sendError(resp, 404, "NOT_FOUND", "Unknown host action.");
    }
}
