package party.host;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import party.model.Room;

/**
 * PROPOSED contract with Ruth (member 5). Ruth's QueueService can implement this by running
 * rankQueue on the room's QUEUED entries and returning the first one.
 * Must use the given connection (it is inside HostService's transaction).
 */
public interface NextSongPicker {
    /** queue_id of the top-ranked QUEUED entry, or null if the queue is empty. */
    Integer nextQueueId(Connection connection, Room room, LocalDateTime now) throws SQLException;
}
