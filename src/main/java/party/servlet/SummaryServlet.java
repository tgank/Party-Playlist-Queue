package party.servlet;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import party.db.DBConnection;
import party.model.Room;
import party.statistics.StatisticsDAO;
import party.statistics.StatisticsService;
import party.statistics.StatisticsService.SummaryResponse;

// TODO: Coordinate URL mapping with RoomServlet, web servlet name yet to be defined 
// Endpoint: GET /api/rooms/{roomId}/summary

public class SummaryServlet extends BaseApiServlet {

    private static final long serialVersionUID = 1L;

    private final StatisticsDAO statisticsDAO =
            new StatisticsDAO();

    private final StatisticsService statisticsService =
            new StatisticsService(statisticsDAO);


    // ==================================================
    // Request handling
    // ==================================================

    @Override
    protected void doGet(
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {

        int roomId;

        try {
            roomId = parseRoomId(request.getPathInfo());
        } catch (IllegalArgumentException e) {
            sendError(
                response, 400,
                "INVALID_ROOM_ID",
                "Invalid room summary path or room ID."
            );
            return;
        }

        handleRoomSummary(request, response, roomId);
    }


    // Extract room ID from a path such as /12/summary.
    private int parseRoomId(String pathInfo) {

        if (pathInfo == null) {
            throw new IllegalArgumentException("Missing path.");
        }

        String[] parts = pathInfo.split("/", -1);

        if (parts.length != 3
                || !parts[0].isEmpty()
                || !parts[2].equals("summary")) {

            throw new IllegalArgumentException("Invalid path.");
        }

        if (!parts[1].matches("[1-9][0-9]*")) {
            throw new IllegalArgumentException("Invalid room ID.");
        }

        return Integer.parseInt(parts[1]);
    }


    // ==================================================
    // Room summary
    // ==================================================

    public void handleRoomSummary(
            HttpServletRequest request,
            HttpServletResponse response,
            int roomId)
            throws IOException {

        // Require either a registered user or guest session.
        if (!requireParticipant(request, response)) {
            return;
        }

        if (roomId <= 0) {
            sendError(
                response, 400,
                "INVALID_ROOM_ID",
                "Invalid room ID."
            );
            return;
        }

        Integer userId = getLoggedInUserId(request);
        String guestId = getGuestId(request);

        SummaryResponse summary;

        try {

            // TODO: Integrate with the team's shared room
            // locking and transaction consistency convention.

            summary = DBConnection.inTransaction(conn -> {

                Room room = findRoom(conn, roomId);

                if (room == null) {
                    return null;
                }

                LocalDateTime cutoff =
                        LocalDateTime.now(ZoneOffset.UTC);

                return statisticsService.getSummary(
                    conn,
                    room,
                    userId,
                    guestId,
                    cutoff
                );
            });

        } catch (SQLFeatureNotSupportedException e) {

            // Temporary response until room lookup is integrated.
            log("Room lookup is not ready.", e);

            sendError(
                response, 503,
                "NOT_READY",
                "Room summaries are not available yet."
            );
            return;

        } catch (SecurityException e) {

            sendError(
                response, 403,
                "NOT_MEMBER",
                "You are not a current or former member of this room."
            );
            return;

        } catch (SQLException | RuntimeException e) {

            log("Failed to retrieve summary for room " + roomId, e);

            sendError(
                response, 500,
                "INTERNAL_ERROR",
                "Unable to retrieve room summary."
            );
            return;
        }

        if (summary == null) {
            sendError(
                response, 404,
                "ROOM_NOT_FOUND",
                "Room not found."
            );
            return;
        }

        sendJson(response, 200, summary);
    }


    // ==================================================
    // Room retrieval
    // ==================================================

    private Room findRoom(Connection conn, int roomId)
            throws SQLException {

        // TODO: Reuse RoomDAO method to retrieve
        // a Room object using the supplied connection.
        //
        // Return null if the room does not exist.

        throw new SQLFeatureNotSupportedException(
            "RoomDAO integration pending."
        );
    }
}