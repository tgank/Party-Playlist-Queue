package com.partyqueue.queue;

import java.sql.*;
import java.util.*;
import javax.sql.DataSource;

/** SQL for the Week 4 schema. QueueService owns connection/transaction boundaries. */
public final class QueueDAO {
    private final DataSource dataSource;
    public QueueDAO(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
    }
    Connection connect() throws SQLException { return dataSource.getConnection(); }

    /** Every queue/playback/settings writer must lock this SAME rooms row first. */
    int lockRoom(Connection c, int roomId) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(
                "SELECT is_active, max_wait_time_minutes FROM rooms WHERE room_id=? FOR UPDATE")) {
            p.setInt(1, roomId);
            try (ResultSet r = p.executeQuery()) {
                if (!r.next()) throw new QueueService.QueueException(404, "ROOM_NOT_FOUND", "Room not found.");
                if (!r.getBoolean(1)) throw new QueueService.QueueException(409, "ROOM_CLOSED", "This room is closed.");
                int maxWait = r.getInt(2);
                if (maxWait <= 0) throw new SQLException("Room max_wait_time_minutes must be positive");
                return maxWait;
            }
        }
    }

    public void requireMember(Connection c, int roomId, Participant actor) throws SQLException {
        String column = actor.userId() != null ? "user_id" : "guest_id";
        try (PreparedStatement p = c.prepareStatement(
                "SELECT membership_id FROM room_memberships WHERE room_id=? AND " + column + "=? AND left_at IS NULL LIMIT 1")) {
            p.setInt(1, roomId);
            bindActor(p, 2, actor);
            try (ResultSet r = p.executeQuery()) {
                if (!r.next()) throw new QueueService.QueueException(403, "NOT_MEMBER", "Join this room first.");
            }
        }
    }

    void requireHost(Connection c, int roomId, Participant actor) throws SQLException {
        try (var p = c.prepareStatement("SELECT host_user_id FROM rooms WHERE room_id=? AND status='ACTIVE'")) {
            p.setInt(1, roomId);
            try (var rows = p.executeQuery()) {
                if (actor.userId() != null && rows.next() && actor.userId().equals(rows.getObject(1, Integer.class))) return;
            }
        }
        throw new QueueService.QueueException(403, "NOT_HOST", "Only the current host can reorder the queue.");
    }

    void setHostOrder(Connection c, int roomId, List<Integer> order) throws SQLException {
        try (var p = c.prepareStatement("""
                UPDATE queue_entries SET host_position=? WHERE room_id=? AND queue_id=? AND playback_status='QUEUED'
                """)) {
            for (int i = 0; i < order.size(); i++) {
                p.setInt(1, i + 1);
                p.setInt(2, roomId);
                p.setInt(3, order.get(i));
                p.addBatch();
            }
            p.executeBatch();
        }
    }

    boolean clearHostOrder(Connection c, int roomId) throws SQLException {
        try (var p = c.prepareStatement("""
                UPDATE queue_entries SET host_position=NULL
                WHERE room_id=? AND playback_status='QUEUED' AND host_position IS NOT NULL
                """)) {
            p.setInt(1, roomId);
            return p.executeUpdate() > 0;
        }
    }

    private static void bindActor(PreparedStatement p, int index, Participant actor) throws SQLException {
        if (actor.userId() != null) p.setInt(index, actor.userId());
        else p.setString(index, actor.guestId());
    }

    List<QueueEntry> listQueued(Connection c, int roomId, Participant viewer) throws SQLException {
        String voteColumn = viewer != null && viewer.userId() != null ? "user_id" : "guest_id";
        String sql = """
                SELECT q.*, s.spotify_uri, s.title, s.artist, s.album_art_url, s.duration_ms,
                       COALESCE(u.username, g.display_name, 'Former member') AS added_by_name,
                       (SELECT COUNT(*) FROM votes v WHERE v.queue_id=q.queue_id) AS vote_count,
                       EXISTS(SELECT 1 FROM votes mine WHERE mine.queue_id=q.queue_id
                """ + " AND mine." + voteColumn + "=?) AS viewer_upvoted " + """
                FROM queue_entries q JOIN songs s ON s.song_id=q.song_id
                LEFT JOIN users u ON u.user_id=q.added_by_user_id
                LEFT JOIN guest_sessions g ON g.guest_id=q.added_by_guest_id
                WHERE q.room_id=? AND q.playback_status='QUEUED'
                """;
        try (PreparedStatement p = c.prepareStatement(sql)) {
            if (viewer == null) p.setNull(1, Types.VARCHAR);
            else bindActor(p, 1, viewer);
            p.setInt(2, roomId);
            try (ResultSet r = p.executeQuery()) {
                List<QueueEntry> entries = new ArrayList<>();
                while (r.next()) {
                    Integer uid = (Integer) r.getObject("added_by_user_id");
                    String gid = r.getString("added_by_guest_id");
                    Participant owner = uid == null && gid == null ? null : new Participant(uid, gid);
                    entries.add(new QueueEntry(r.getInt("queue_id"), r.getInt("song_id"),
                            r.getString("spotify_uri"), r.getString("title"), r.getString("artist"),
                            r.getString("album_art_url"), r.getInt("duration_ms"), owner,
                            r.getString("added_by_name"),
                            r.getTimestamp("added_at", Calendar.getInstance(TimeZone.getTimeZone("UTC"))).toInstant(),
                            r.getString("playback_status"), r.getInt("vote_count"), r.getBoolean("viewer_upvoted"),
                            r.getObject("host_position", Integer.class)));
                }
                return entries;
            }
        }
    }

    void requireSong(Connection c, int songId) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("SELECT song_id FROM songs WHERE song_id=?")) {
            p.setInt(1, songId);
            try (ResultSet r = p.executeQuery()) {
                if (!r.next()) throw new QueueService.QueueException(400, "INVALID_SONG", "Song must be resolved and stored first.");
            }
        }
    }

    void requireQueuedEntry(Connection c, int roomId, int queueId) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(
                "SELECT playback_status FROM queue_entries WHERE room_id=? AND queue_id=? FOR UPDATE")) {
            p.setInt(1, roomId);
            p.setInt(2, queueId);
            try (ResultSet r = p.executeQuery()) {
                if (!r.next()) throw new QueueService.QueueException(404, "ENTRY_NOT_FOUND", "Queue entry not found in this room.");
                if (!"QUEUED".equals(r.getString(1)))
                    throw new QueueService.QueueException(409, "NOT_QUEUED", "This song is no longer upcoming.");
            }
        }
    }

    int insertEntry(Connection c, int roomId, int songId, Participant actor) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("""
                INSERT INTO queue_entries (room_id,song_id,added_by_user_id,added_by_guest_id,added_at,playback_status)
                VALUES (?,?,?,?,UTC_TIMESTAMP(),'QUEUED')
                """, Statement.RETURN_GENERATED_KEYS)) {
            p.setInt(1, roomId);
            p.setInt(2, songId);
            p.setObject(3, actor.userId(), Types.INTEGER);
            p.setString(4, actor.guestId());
            p.executeUpdate();
            try (ResultSet r = p.getGeneratedKeys()) {
                if (!r.next()) throw new SQLException("Queue insert did not return an ID");
                return r.getInt(1);
            }
        }
    }

    void insertVote(Connection c, int queueId, Participant actor) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(
                "INSERT INTO votes (queue_id,user_id,guest_id,voted_at) VALUES (?,?,?,UTC_TIMESTAMP())")) {
            p.setInt(1, queueId);
            p.setObject(2, actor.userId(), Types.INTEGER);
            p.setString(3, actor.guestId());
            p.executeUpdate();
        }
    }

    void deleteVote(Connection c, int queueId, Participant actor) throws SQLException {
        String column = actor.userId() != null ? "user_id" : "guest_id";
        try (PreparedStatement p = c.prepareStatement("DELETE FROM votes WHERE queue_id=? AND " + column + "=?")) {
            p.setInt(1, queueId);
            bindActor(p, 2, actor);
            p.executeUpdate();
        }
    }

    void touchRoom(Connection c, int roomId) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("UPDATE rooms SET state_version=state_version+1, last_active_at=UTC_TIMESTAMP(3) WHERE room_id=?")) {
            p.setInt(1, roomId);
            p.executeUpdate();
        }
    }
}
