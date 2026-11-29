package party.host;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import party.model.PlaybackStatus;
import party.model.QueueEntry;
import party.model.Room;

/**
 * Database reads/writes host controls need. HostDAO is the real MySQL version.
 * Every method uses the caller's connection, so all of them share one transaction.
 */
public interface HostStore {

    /** A row of room_memberships. current = still in the room (left_at IS NULL). */
    record MemberRef(int membershipId, Integer userId, String guestId, boolean current) {}

    /** Loads the room and locks its row until commit. Null if the room doesn't exist. */
    Room loadRoomForUpdate(Connection c, int roomId) throws SQLException;

    /** membership_id if this logged-in user is currently in the room, else null. */
    Integer findCurrentMembershipId(Connection c, int roomId, int userId) throws SQLException;

    /** Any membership (current or past) in this room, or null. */
    MemberRef findMember(Connection c, int roomId, int membershipId) throws SQLException;

    /** The room's PLAYING entry, or null. */
    QueueEntry findPlaying(Connection c, int roomId) throws SQLException;

    /** One queue entry, only if it belongs to this room. */
    QueueEntry findEntry(Connection c, int roomId, int queueId) throws SQLException;

    String findSpotifyUri(Connection c, int queueId) throws SQLException;

    /** PLAYING -> PLAYED or SKIPPED, records the end time. */
    void finishPlaying(Connection c, int queueId, PlaybackStatus endStatus, LocalDateTime at) throws SQLException;

    /** QUEUED -> PLAYING, records the start time. */
    void startPlaying(Connection c, int queueId, LocalDateTime at) throws SQLException;

    /** QUEUED -> REMOVED. Votes stay for the summary page. */
    void removeQueued(Connection c, int queueId) throws SQLException;

    void markLeft(Connection c, int membershipId, LocalDateTime at) throws SQLException;

    /** hostUserId != null: ACTIVE with that host. null: PAUSED_NO_HOST with paused_at = pausedAt. */
    void setHost(Connection c, int roomId, Integer hostUserId, LocalDateTime pausedAt) throws SQLException;

    void setBackup(Connection c, int roomId, Integer backupUserId) throws SQLException;

    void setMaxWait(Connection c, int roomId, int minutes) throws SQLException;

    /** state_version + 1. activityAt null = system change (doesn't count as user activity). */
    void bumpVersion(Connection c, int roomId, LocalDateTime activityAt) throws SQLException;
}
