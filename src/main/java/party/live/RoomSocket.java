package party.live;

import com.google.gson.*;
import com.partyqueue.queue.*;
import jakarta.servlet.http.HttpSession;
import jakarta.websocket.*;
import jakarta.websocket.server.*;
import java.io.IOException;
import java.net.URI;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import party.db.DBConnection;

@ServerEndpoint(value="/ws/rooms/{roomId}", configurator=RoomSocket.Handshake.class)
public final class RoomSocket {
    private static final ConcurrentMap<Integer, Set<RoomSocket>> ROOMS = new ConcurrentHashMap<>();
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private HttpSession http;
    private Session socket;
    private RoomRuntime runtime;
    private Participant viewer;
    private int id;
    private boolean registered;
    private boolean sending;
    private String pending;
    private boolean stopped;

    public static final class Handshake extends ServerEndpointConfig.Configurator {
        @Override public void modifyHandshake(ServerEndpointConfig config, HandshakeRequest request,
                                               HandshakeResponse response) {
            URI target = request.getRequestURI();
            var origins = request.getHeaders().entrySet().stream()
                .filter(h -> h.getKey().equalsIgnoreCase("Origin"))
                .flatMap(h -> h.getValue().stream()).toList();
            String scheme = Set.of("wss","https").contains(target.getScheme()) ? "https" : "http";
            if (origins.size() == 1 && (scheme + "://" + target.getRawAuthority()).equalsIgnoreCase(origins.get(0))
                    && request.getHttpSession() instanceof HttpSession session)
                config.getUserProperties().put("httpSession", session);
        }
    }

    @OnOpen public void open(Session session, EndpointConfig config, @PathParam("roomId") String raw) {
        socket = session;
        http = (HttpSession) config.getUserProperties().get("httpSession");
        try {
            id = Integer.parseInt(raw);
            viewer = identity();
            if (id <= 0 || viewer == null) { close(1008, "Join this room first"); return; }
            runtime = (RoomRuntime) http.getServletContext().getAttribute(RoomRuntime.KEY);
            var lock = QueueService.getLock(id);
            lock.lock();
            try (var c = DBConnection.getConnection()) {
                runtime.dao.requireMember(c, id, viewer);
                socket.getAsyncRemote().setSendTimeout(5000);
                ROOMS.compute(id, (key, clients) -> {
                    if (clients == null) clients = ConcurrentHashMap.newKeySet();
                    clients.add(this);
                    return clients;
                });
                registered = true;
            } finally { lock.unlock(); }
            offer("roomState");
        } catch (IllegalArgumentException | IllegalStateException | QueueService.QueueException denied) {
            close(1008, "Join this room first");
        } catch (SQLException failure) { close(1011, "Room unavailable"); }
    }

    private Participant identity() {
        if (http == null) return null;
        Object user = http.getAttribute("userId");
        if (user instanceof Number n) return Participant.user(n.intValue());
        Object guest = http.getAttribute("guestId");
        return guest instanceof String s ? Participant.guest(s) : null;
    }

    static boolean connected(int id, int userId) {
        return ROOMS.getOrDefault(id, Set.of()).stream()
                .anyMatch(client -> Objects.equals(client.viewer.userId(), userId));
    }

    public static void publish(int room, String event) {
        for (RoomSocket client : ROOMS.getOrDefault(room, Set.of())) client.offer(event);
    }

    // At most one send in flight and one pending full snapshot per browser.
    private synchronized void offer(String type) {
        if (stopped) return;
        if (sending) { pending = type; return; }
        sending = true;
        runtime.deliveries.execute(() -> deliver(type));
    }

    private void deliver(String type) {
        try {
            if (!viewer.equals(identity())) { close(1008, "Session ended"); return; }
            var lock = QueueService.getLock(id);
            JsonObject message;
            lock.lock();
            try { message = DBConnection.inTransaction(c -> snapshot(c, runtime, id, viewer, type)); }
            finally { lock.unlock(); }
            boolean closed = message.get("type").getAsString().equals("roomClosed");
            socket.getAsyncRemote().sendText(JSON.toJson(message), result -> {
                if (!result.isOK()) close(1011, "Delivery failed");
                else if (closed) close(1000, "Room closed");
                else sent();
            });
        } catch (IllegalStateException | QueueService.QueueException denied) { close(1008, "Session or membership ended"); }
        catch (Exception e) { close(1011, "Room unavailable"); }
    }

    private synchronized void sent() {
        sending = false;
        String next = pending;
        pending = null;
        if (next != null) offer(next);
    }

    static JsonObject snapshot(Connection c, RoomRuntime runtime, int id, Participant viewer, String type) throws SQLException {
        runtime.dao.requireMember(c, id, viewer);
        var state = new JsonObject();
        try (var p = c.prepareStatement("SELECT status,host_user_id,backup_host_user_id,max_wait_time_minutes,state_version,room_code FROM rooms WHERE room_id=?")) {
            p.setInt(1, id);
            try (var r = p.executeQuery()) {
                if (!r.next()) throw new QueueService.QueueException(404,"ROOM_NOT_FOUND","Room gone");
                state.addProperty("roomId", id);
                state.addProperty("joinCode", r.getString(6));
                state.addProperty("version", r.getLong(5));
                state.addProperty("status", r.getString(1));
                state.addProperty("type", "CLOSED".equals(r.getString(1)) ? "roomClosed" : type);
                state.add("hostUserId", JSON.toJsonTree(r.getObject(2)));
                state.add("backupHostUserId", JSON.toJsonTree(r.getObject(3)));
                state.addProperty("maxWaitMinutes", r.getInt(4));
                state.add("queue", JSON.toJsonTree(runtime.queue.snapshot(c,id,r.getInt(4),viewer).queue()));
            }
        }
        try (var p = c.prepareStatement("""
            SELECT q.queue_id AS queueId,s.title,s.artist,s.spotify_uri AS spotifyUri,s.album_art_url AS albumArtUrl,
                   s.duration_ms AS durationMs,
                   COALESCE(ROUND(UNIX_TIMESTAMP(q.playback_started_at)*1000),0) AS startedMs
            FROM queue_entries q JOIN songs s USING(song_id)
            WHERE q.room_id=? AND q.playback_status='PLAYING'
            """)) {
            var songs = rows(p, id);
            var current = songs.isEmpty() ? JsonNull.INSTANCE : songs.get(0);
            state.add("currentSong", current);
            var playback = new JsonObject();
            playback.add("currentQueueId", current.isJsonNull() ? JsonNull.INSTANCE : current.getAsJsonObject().get("queueId"));
            boolean paused = runtime.host.isPaused(id) || !"ACTIVE".equals(state.get("status").getAsString());
            playback.addProperty("paused", paused);
            if (!current.isJsonNull()) {
                var song = current.getAsJsonObject();
                Integer host = state.get("hostUserId").isJsonNull() ? null : state.get("hostUserId").getAsInt();
                playback.addProperty("progressMs", runtime.currentProgress(id, song.get("queueId").getAsInt(),
                        host, song.remove("startedMs").getAsLong(), song.get("durationMs").getAsInt(), paused));
            }
            state.add("playback", playback);
        }
        try (var p = c.prepareStatement("""
            SELECT m.membership_id AS membershipId,m.user_id AS userId,
                   COALESCE(u.username,g.display_name) AS displayName,
                   (u.spotify_refresh_token IS NOT NULL) AS spotifyEligible
            FROM room_memberships m LEFT JOIN users u USING(user_id)
            LEFT JOIN guest_sessions g USING(guest_id) WHERE m.room_id=? AND m.left_at IS NULL
            ORDER BY m.membership_id
            """)) {
            var members = rows(p, id);
            for (var member : members) {
                var row = member.getAsJsonObject();
                row.addProperty("isHost", !row.get("userId").isJsonNull()
                        && row.get("userId").equals(state.get("hostUserId")));
            }
            state.add("members", members);
        }
        return state;
    }

    private static JsonArray rows(PreparedStatement p, int id) throws SQLException {
        var out = new JsonArray();
        p.setInt(1, id);
        try (var r = p.executeQuery()) {
            var meta = r.getMetaData();
            while (r.next()) {
                var row = new JsonObject();
                for (int i=1; i<=meta.getColumnCount(); i++)
                    row.add(meta.getColumnLabel(i), "spotifyEligible".equals(meta.getColumnLabel(i))
                            ? new JsonPrimitive(r.getBoolean(i)) : JSON.toJsonTree(r.getObject(i)));
                out.add(row);
            }
        }
        return out;
    }

    private void close(int code, String reason) {
        try { socket.close(new CloseReason(CloseReason.CloseCodes.getCloseCode(code), reason)); }
        catch (IOException ignored) { /* Already disconnected. */ }
    }

    @OnClose public void disconnected() {
        synchronized (this) { stopped = true; pending = null; }
        if (!registered) return;
        ROOMS.computeIfPresent(id, (key, clients) -> {
            clients.remove(this);
            return clients.isEmpty() ? null : clients;
        });
        if (viewer.userId() != null) runtime.hostDisconnected(id, viewer.userId());
    }

    @OnError public void error(Session session, Throwable failure) {
        if (session.isOpen()) close(1011, "Connection failed");
    }
}
