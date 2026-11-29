package party.spotify;

import java.util.List;
import java.util.Map;

/**
 * Logic for GET /api/rooms/{roomId}/songs?q=...
 *
 * STATUS: PROPOSED to Justine (RoomServlet owns /api/rooms/*).
 * RoomServlet adds ONE branch that calls this; every Spotify-specific
 * decision (400 / 403 / 409 / 502 / 503 and the result format) stays in Section 3.
 *
 * In RoomServlet.doGet, for path "/{roomId}/songs" (a GET, so no CSRF check):
 *
 *   if (!requireParticipant(request, response)) return;
 *   boolean member = roomDAO.isCurrentMember(roomId, getSessionIdentity(request)); // Justine's query
 *   Integer hostId = room.getHostUserId();          // null while PAUSED_NO_HOST
 *   SongSearchHandler.Result r = new SongSearchHandler(SpotifyClient.getInstance())
 *                                    .handle(member, hostId, request.getParameter("q"));
 *   sendJson(response, r.status, r.body);
 *
 * Membership is a plain read; no room lock or transaction is needed, and none
 * is held during the Spotify call.
 */
public class SongSearchHandler {

    public static final class Result {
        public final int status;
        public final Object body;
        Result(int status, Object body) {
            this.status = status;
            this.body = body;
        }
    }

    private final SpotifyClient client;

    public SongSearchHandler(SpotifyClient client) {
        this.client = client;
    }

    /**
     * @param isMember   whether the caller belongs to this room (checked by RoomServlet)
     * @param hostUserId the room's CURRENT host, or null if the room has no host right now
     * @param query      raw ?q= parameter
     */
    public Result handle(boolean isMember, Integer hostUserId, String query) {
        if (!isMember) {
            return new Result(403, new SpotifyException.ErrorBody("NOT_MEMBER", "Join this room to search for songs."));
        }
        if (query == null || query.trim().isEmpty()) {
            SpotifyException e = new SpotifyException(SpotifyException.Reason.MISSING_QUERY);
            return new Result(e.getHttpStatus(), e.toErrorBody());
        }
        if (hostUserId == null) {
            return new Result(409, new SpotifyException.ErrorBody("HOST_UNAVAILABLE",
                "Search is unavailable until someone becomes the host."));
        }
        try {
            List<TrackResult> results = client.search(hostUserId, query);
            return new Result(200, Map.of("results", results));
        } catch (SpotifyException e) {
            return new Result(e.getHttpStatus(), e.toErrorBody());
        }
    }
}
