package party.statistics;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.partyqueue.queue.Participant;
import com.partyqueue.queue.QueueEntry;
import party.model.PlaybackStatus;
import party.model.UserStats;

/** Statistics queries. The caller owns the Connection and transaction. */
public class StatisticsDAO {

    // ==================================================
    // Result types
    // ==================================================

    public record AddedSong(String title, String artist) {}

    public record TopSong(String title, String artist, int votes) {}

    public record TopQueuer(String displayName, int songsAdded) {}

    public record MembershipInterval(
        LocalDateTime joinedAt,
        LocalDateTime leftAt
    ) {}

    public record PlaybackRecord(
        int queueId,
        String title,
        String artist,
        int durationMs,
        PlaybackStatus playbackStatus,
        LocalDateTime startedAt,
        LocalDateTime endedAt
    ) {}

    // ==================================================
    // Room statistics
    // ==================================================

    // Count everyone who has joined, including former members.
    List<Integer> currentUsers(Connection c, int room) throws SQLException {
        try (var p = c.prepareStatement("""
                SELECT user_id FROM room_memberships WHERE room_id=? AND user_id IS NOT NULL AND left_at IS NULL
                """)) {
            p.setInt(1, room);
            List<Integer> users = new ArrayList<>();
            try (var rows = p.executeQuery()) {
                while (rows.next()) users.add(rows.getInt(1));
            }
            return users;
        }
    }

    public int countParticipants(Connection conn, int roomId)
            throws SQLException {
        String sql = "SELECT COUNT(*) FROM room_memberships WHERE room_id = ?";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    // Count completed playback entries, not unique tracks.
    public int countCompletedSongs(Connection conn, int roomId)
            throws SQLException {
        String sql = """
            SELECT COUNT(*) FROM queue_entries
            WHERE room_id = ? AND playback_status = ?
            """;

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            ps.setString(2, PlaybackStatus.PLAYED.name());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    // Count retained upvotes across the room's history.
    public int countRoomVotes(Connection conn, int roomId)
            throws SQLException {
        String sql = """
            SELECT COUNT(*)
            FROM queue_entries q
            INNER JOIN votes v ON q.queue_id = v.queue_id
            WHERE q.room_id = ?
            """;

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    // Combine retained votes across submissions of the same track.
    public List<TopSong> getTopSongs(Connection conn, int roomId)
            throws SQLException {
        String sql = """
            SELECT s.title, s.artist, COUNT(*) AS vote_count
            FROM queue_entries q
            INNER JOIN songs s ON q.song_id = s.song_id
            INNER JOIN votes v ON q.queue_id = v.queue_id
            WHERE q.room_id = ?
            GROUP BY s.song_id, s.title, s.artist
            ORDER BY vote_count DESC, s.title ASC, s.song_id ASC
            """;

        List<TopSong> topSongs = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    topSongs.add(new TopSong(
                        rs.getString("title"),
                        rs.getString("artist"),
                        rs.getInt("vote_count")
                    ));
                }
            }
        }
        return topSongs;
    }

    // Count all successful submissions, including removed entries.
    public List<TopQueuer> getTopQueuers(Connection conn, int roomId)
            throws SQLException {
        String sql = """
            SELECT COALESCE(u.username, g.display_name) AS display_name,
                   COUNT(*) AS songs_added
            FROM queue_entries q
            LEFT JOIN users u ON q.added_by_user_id = u.user_id
            LEFT JOIN guest_sessions g ON q.added_by_guest_id = g.guest_id
            WHERE q.room_id = ?
            GROUP BY q.added_by_user_id, q.added_by_guest_id,
                     u.username, g.display_name
            ORDER BY songs_added DESC, display_name ASC,
                     q.added_by_user_id ASC, q.added_by_guest_id ASC
            """;

        List<TopQueuer> topQueuers = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    topQueuers.add(new TopQueuer(
                        rs.getString("display_name"),
                        rs.getInt("songs_added")
                    ));
                }
            }
        }
        return topQueuers;
    }

    // Read queued entries even after closure. Adapted from Ruth's listQueued.
    // The service ranks them at closed_at, not at the time of the request.
    // Assumes closure preserves the remaining QUEUED rows and their votes.
    public List<QueueEntry> getRemainingQueue(
            Connection conn, int roomId, Integer userId, String guestId)
            throws SQLException {
        String sql = """
            SELECT q.queue_id, q.song_id, s.spotify_uri, s.title,
                   s.artist, s.album_art_url, s.duration_ms,
                   q.added_by_user_id, q.added_by_guest_id,
                   COALESCE(u.username, g.display_name) AS added_by_name,
                   q.added_at, q.playback_status, q.host_position,
                   (SELECT COUNT(*) FROM votes v
                    WHERE v.queue_id = q.queue_id) AS vote_count,
                   EXISTS(SELECT 1 FROM votes mine
                          WHERE mine.queue_id = q.queue_id
                            AND (mine.user_id = ? OR mine.guest_id = ?))
                        AS viewer_upvoted
            FROM queue_entries q
            INNER JOIN songs s ON q.song_id = s.song_id
            LEFT JOIN users u ON q.added_by_user_id = u.user_id
            LEFT JOIN guest_sessions g ON q.added_by_guest_id = g.guest_id
            WHERE q.room_id = ? AND q.playback_status = ?
            ORDER BY q.added_at ASC, q.queue_id ASC
            """;

        List<QueueEntry> remainingQueue = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            // The first two placeholders are in the SELECT subquery.
            bindParticipant(ps, 1, userId, guestId);
            ps.setInt(3, roomId);
            ps.setString(4, PlaybackStatus.QUEUED.name());

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Participant owner = new Participant(
                        rs.getObject("added_by_user_id", Integer.class),
                        rs.getString("added_by_guest_id")
                    );
                    LocalDateTime addedAt =
                        rs.getObject("added_at", LocalDateTime.class);

                    remainingQueue.add(new QueueEntry(
                        rs.getInt("queue_id"),
                        rs.getInt("song_id"),
                        rs.getString("spotify_uri"),
                        rs.getString("title"),
                        rs.getString("artist"),
                        rs.getString("album_art_url"),
                        rs.getInt("duration_ms"),
                        owner,
                        rs.getString("added_by_name"),
                        addedAt.toInstant(ZoneOffset.UTC),
                        rs.getString("playback_status"),
                        rs.getInt("vote_count"),
                        rs.getBoolean("viewer_upvoted"),
                        rs.getObject("host_position", Integer.class)
                    ));
                }
            }
        }
        return remainingQueue;
    }

    // ==================================================
    // Personal statistics
    // ==================================================

    public int countPersonalVotes(
            Connection conn, int roomId, Integer userId, String guestId)
            throws SQLException {
        String sql = """
            SELECT COUNT(*)
            FROM votes v
            INNER JOIN queue_entries q ON v.queue_id = q.queue_id
            WHERE q.room_id = ? AND (v.user_id = ? OR v.guest_id = ?)
            """;

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            bindParticipant(ps, 2, userId, guestId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public List<AddedSong> getAddedSongs(
            Connection conn, int roomId, Integer userId, String guestId)
            throws SQLException {
        String sql = """
            SELECT s.title, s.artist
            FROM queue_entries q
            INNER JOIN songs s ON q.song_id = s.song_id
            WHERE q.room_id = ?
              AND (q.added_by_user_id = ? OR q.added_by_guest_id = ?)
            ORDER BY q.added_at ASC, q.queue_id ASC
            """;

        List<AddedSong> addedSongs = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            bindParticipant(ps, 2, userId, guestId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    addedSongs.add(new AddedSong(
                        rs.getString("title"), rs.getString("artist")
                    ));
                }
            }
        }
        return addedSongs;
    }

    // ==================================================
    // Historical data retrieval
    // ==================================================

    public List<MembershipInterval> getMembershipHistory(
            Connection conn, int roomId, Integer userId, String guestId)
            throws SQLException {
        // TODO: Read a dedicated interval history once agreed with Kenzie
        // and Justine. Currently only one membership row is preserved.
        String sql = """
            SELECT joined_at, left_at
            FROM room_memberships
            WHERE room_id = ? AND (user_id = ? OR guest_id = ?)
            ORDER BY joined_at ASC
            """;

        List<MembershipInterval> intervals = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            bindParticipant(ps, 2, userId, guestId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    intervals.add(new MembershipInterval(
                        rs.getObject("joined_at", LocalDateTime.class),
                        rs.getObject("left_at", LocalDateTime.class)
                    ));
                }
            }
        }
        return intervals;
    }

    public List<PlaybackRecord> getPlaybackHistory(Connection conn, int roomId)
            throws SQLException {
        // TODO: Retrieve active playback segments when pause/resume
        // history is available. The current timestamps include pauses.
        String sql = """
            SELECT q.queue_id, s.title, s.artist, s.duration_ms,
                   q.playback_status,
                   q.playback_started_at, q.playback_ended_at
            FROM queue_entries q
            INNER JOIN songs s ON q.song_id = s.song_id
            WHERE q.room_id = ? AND q.playback_started_at IS NOT NULL
            ORDER BY q.playback_started_at ASC, q.queue_id ASC
            """;

        List<PlaybackRecord> history = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    history.add(new PlaybackRecord(
                        rs.getInt("queue_id"),
                        rs.getString("title"),
                        rs.getString("artist"),
                        rs.getInt("duration_ms"),
                        PlaybackStatus.valueOf(rs.getString("playback_status")),
                        rs.getObject("playback_started_at", LocalDateTime.class),
                        rs.getObject("playback_ended_at", LocalDateTime.class)
                    ));
                }
            }
        }
        return history;
    }

    // ==================================================
    // Statistics persistence
    // ==================================================

    public void saveUserStatistics(Connection conn, UserStats stats)
            throws SQLException {
        Objects.requireNonNull(stats, "stats");
        if (stats.getUserId() == null || stats.getUserId() <= 0
                || stats.getRoomId() == null || stats.getRoomId() <= 0
                || stats.getSessionEndedAt() == null) {
            throw new IllegalArgumentException("Invalid statistics identity or end time.");
        }

        // Replace cumulative values instead of adding them again on retry.
        // Repeated parameters avoid the deprecated MySQL VALUES(column) syntax.
        String sql = """
            INSERT INTO user_stats (
                user_id, room_id, total_songs_listened,
                total_minutes_listened, songs_queued_count, session_ended_at
            ) VALUES (?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                total_songs_listened = ?,
                total_minutes_listened = ?,
                songs_queued_count = ?,
                session_ended_at = ?
            """;

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, stats.getUserId());
            ps.setInt(2, stats.getRoomId());
            bindStatisticsValues(ps, 3, stats);
            bindStatisticsValues(ps, 7, stats);
            ps.executeUpdate();
        }
    }

    public List<UserStats> getSavedStatistics(Connection conn, int userId)
            throws SQLException {
        String sql = """
            SELECT stat_id, user_id, room_id, total_songs_listened,
                   total_minutes_listened, songs_queued_count, session_ended_at
            FROM user_stats
            WHERE user_id = ?
            ORDER BY session_ended_at DESC, stat_id DESC
            """;

        List<UserStats> history = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    history.add(readUserStats(rs));
                }
            }
        }
        return history;
    }

    // Retrieve a single saved record to verify statisticsSaved.
    public UserStats findSavedStatistics(Connection conn, int roomId, int userId)
            throws SQLException {
        String sql = """
            SELECT stat_id, user_id, room_id, total_songs_listened,
                   total_minutes_listened, songs_queued_count, session_ended_at
            FROM user_stats
            WHERE room_id = ? AND user_id = ?
            """;

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, roomId);
            ps.setInt(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readUserStats(rs) : null;
            }
        }
    }

    // ==================================================
    // Helpers
    // ==================================================

    private UserStats readUserStats(ResultSet rs) throws SQLException {
        UserStats stats = new UserStats();
        stats.setStatId(rs.getInt("stat_id"));
        stats.setUserId(rs.getInt("user_id"));
        stats.setRoomId(rs.getInt("room_id"));
        stats.setTotalSongsListened(rs.getInt("total_songs_listened"));
        stats.setTotalMinutesListened(rs.getInt("total_minutes_listened"));
        stats.setSongsQueuedCount(rs.getInt("songs_queued_count"));
        stats.setSessionEndedAt(rs.getObject("session_ended_at", LocalDateTime.class));
        return stats;
    }

    private void bindStatisticsValues(PreparedStatement ps, int index, UserStats stats)
            throws SQLException {
        ps.setInt(index, stats.getTotalSongsListened());
        ps.setInt(index + 1, stats.getTotalMinutesListened());
        ps.setInt(index + 2, stats.getSongsQueuedCount());
        ps.setObject(index + 3, stats.getSessionEndedAt());
    }

    // Exactly one registered user ID or guest ID is supplied by the caller.
    private void bindParticipant(PreparedStatement ps, int index,
            Integer userId, String guestId) throws SQLException {
        if ((userId == null) == (guestId == null)) {
            throw new IllegalArgumentException("Exactly one participant identity is required.");
        }
        if (userId != null && userId <= 0) {
            throw new IllegalArgumentException("Invalid user ID.");
        }
        if (guestId != null && (guestId.isBlank() || guestId.length() > 64)) {
            throw new IllegalArgumentException("Invalid guest ID.");
        }

        if (userId != null) {
            ps.setInt(index, userId);
        } else {
            ps.setNull(index, Types.INTEGER);
        }
        if (guestId != null) {
            ps.setString(index + 1, guestId);
        } else {
            ps.setNull(index + 1, Types.VARCHAR);
        }
    }
}
