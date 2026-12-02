package party.room;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;
import com.partyqueue.queue.Participant;
import com.partyqueue.queue.QueueService.QueueException;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;
import javax.imageio.ImageIO;
import party.host.HostException;
import party.live.RoomRuntime;
import party.servlet.BaseApiServlet;
import party.spotify.SongSearchHandler;
import party.spotify.SpotifyClient;

@WebServlet("/api/rooms/*")
public final class RoomServlet extends BaseApiServlet {
    private record JoinBody(String joinCode) {}
    private record MemberBody(Integer memberId) {}
    private record PlaybackBody(String action, Integer queueId) {}
    private record SettingsBody(Integer maxWaitMinutes) {}
    private record QueueMoveBody(Integer queueId, Integer targetId, Boolean before) {}

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!requireParticipant(request, response)) return;
        String method = request.getMethod();
        if (!"GET".equals(method) && !requireCsrf(request, response)) return;
        Integer user = getLoggedInUserId(request);
        Participant actor = user != null ? Participant.user(user) : Participant.guest(getGuestId(request));
        String path = request.getPathInfo();
        if (path == null || path.equals("/")) path = "";
        String[] parts = path.isEmpty() ? new String[0] : path.substring(1).split("/", -1);
        RoomRuntime runtime = RoomRuntime.from(getServletContext());
        RoomService rooms = new RoomService(runtime);
        try {
            if (parts.length == 0 && "POST".equals(method)) {
                sendJson(response, 201, rooms.create(requireUser(user), request.getContextPath()));
                return;
            }
            if (parts.length == 1 && "join".equals(parts[0]) && "POST".equals(method)) {
                JoinBody body = readJson(request, response, JoinBody.class);
                if (body != null) sendJson(response, 200, rooms.join(body.joinCode(), actor));
                return;
            }
            if (parts.length == 0) throw notFound();
            int id = positiveId(parts[0]);
            String route = parts.length == 1 ? "" : parts[1];
            if (parts.length > 2) route += "/" + parts[2];
            if (parts.length > 3) throw notFound();
            switch (method + " " + route) {
                case "GET " -> sendJson(response, 200, rooms.state(id, actor));
                case "GET members" -> {
                    var state = rooms.state(id, actor);
                    sendJson(response, 200, Map.of("members", state.get("members"),
                            "hostUserId", state.get("hostUserId"), "backupHostUserId", state.get("backupHostUserId")));
                }
                case "GET songs" -> {
                    var room = rooms.currentRoom(id, actor);
                    var result = new SongSearchHandler(SpotifyClient.getInstance())
                            .handle(true, room.host(), request.getParameter("q"));
                    sendJson(response, result.status, result.body);
                }
                case "GET qr" -> sendQr(request, response, rooms.currentRoom(id, actor));
                case "GET summary" -> sendJson(response, 200, rooms.summary(id, actor));
                case "PUT queue/order" -> {
                    var body = readJson(request, response, QueueMoveBody.class);
                    if (body == null) return;
                    if (body.queueId() == null || body.targetId() == null || body.before() == null) {
                        throw new QueueException(400, "INVALID_MOVE", "Choose a song and where to move it.");
                    }
                    sendJson(response, 200, runtime.queue().moveSong(id, actor, body.queueId(), body.targetId(), body.before()));
                }
                case "DELETE queue/order" -> sendJson(response, 200, runtime.queue().resetOrder(id, actor));
                case "POST leave" -> sendJson(response, 200, rooms.leave(id, actor));
                case "POST close" -> sendJson(response, 200, rooms.close(id, requireUser(user)));
                case "POST playback" -> {
                    int host = requireUser(user);
                    var body = readJson(request, response, PlaybackBody.class);
                    if (body == null) return;
                    var view = switch (body.action() == null ? "" : body.action()) {
                        case "pause" -> runtime.host().pause(id, host);
                        case "resume" -> runtime.host().resume(id, host);
                        case "skip" -> runtime.host().skip(id, host, body.queueId());
                        default -> throw new QueueException(400, "INVALID_ACTION", "Choose pause, resume or skip.");
                    };
                    sendJson(response, 200, view);
                }
                case "PATCH settings" -> {
                    int host = requireUser(user);
                    var body = readJson(request, response, SettingsBody.class);
                    if (body == null) return;
                    runtime.host().setMaxWait(id, host, body.maxWaitMinutes());
                    sendJson(response, 200, rooms.state(id, actor));
                }
                case "PUT backup-host" -> {
                    int host = requireUser(user);
                    var body = readJson(request, response, MemberBody.class);
                    if (body == null) return;
                    rooms.currentRoom(id, actor);
                    runtime.host().designateBackup(id, host,
                            body.memberId() == null ? null : rooms.memberUser(id, body.memberId()));
                    sendJson(response, 200, rooms.state(id, actor));
                }
                case "POST host/transfer" -> {
                    int host = requireUser(user);
                    var body = readJson(request, response, MemberBody.class);
                    if (body == null) return;
                    if (body.memberId() == null) throw new QueueException(400, "INVALID_ID", "Choose a member.");
                    sendJson(response, 200, runtime.host().transferHost(id, host, body.memberId()));
                }
                case "POST host/claim" -> sendJson(response, 200, runtime.host().claimHost(id, requireUser(user)));
                default -> {
                    if (!"DELETE".equals(method) || parts.length != 3) throw notFound();
                    int host = requireUser(user);
                    switch (parts[1]) {
                        case "queue" -> runtime.host().removeSong(id, host, positiveId(parts[2]));
                        case "members" -> runtime.host().removeMember(id, host, positiveId(parts[2]));
                        default -> throw notFound();
                    }
                    sendJson(response, 204, null);
                }
            }
        } catch (QueueException e) {
            sendError(response, e.status, e.code, e.getMessage());
        } catch (HostException e) {
            if (e.getStatus() >= 500) log("Host action failed", e);
            sendError(response, e.getStatus(), e.getCode(), e.getMessage());
        } catch (SQLException e) {
            log("Room database request failed", e);
            sendError(response, 500, "DATABASE_ERROR", "The room is temporarily unavailable.");
        } catch (IllegalStateException e) {
            log("Room service unavailable", e);
            sendError(response, 503, "NOT_READY", "The requested service is temporarily unavailable.");
        }
    }

    private static int requireUser(Integer user) {
        if (user == null) throw new QueueException(403, "LOGIN_REQUIRED", "Log in to use host controls.");
        return user;
    }

    private static int positiveId(String value) {
        try {
            int id = Integer.parseInt(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // Handled as a bad route parameter below.
        }
        throw new QueueException(400, "INVALID_ID", "Invalid ID in the URL.");
    }

    private static QueueException notFound() {
        return new QueueException(404, "NOT_FOUND", "Unknown room route.");
    }

    private static void sendQr(HttpServletRequest request, HttpServletResponse response, RoomDAO.RoomRow room)
            throws IOException {
        String resource = request.getRequestURL().toString();
        String invite = resource.substring(0, resource.length() - request.getRequestURI().length())
                + request.getContextPath() + "/room.html?code=" + room.code();
        try {
            var bits = new QRCodeWriter().encode(invite, BarcodeFormat.QR_CODE, 192, 192);
            var image = new BufferedImage(bits.getWidth(), bits.getHeight(), BufferedImage.TYPE_BYTE_BINARY);
            for (int y = 0; y < bits.getHeight(); y++) {
                for (int x = 0; x < bits.getWidth(); x++) {
                    image.setRGB(x, y, bits.get(x, y) ? 0xff000000 : 0xffffffff);
                }
            }
            response.setContentType("image/png");
            response.setHeader("Cache-Control", "no-store");
            ImageIO.write(image, "PNG", response.getOutputStream());
        } catch (WriterException e) {
            throw new IOException("Couldn't render the room invite", e);
        }
    }
}
