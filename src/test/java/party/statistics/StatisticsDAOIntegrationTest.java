package party.statistics;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.partyqueue.queue.Participant;
import com.partyqueue.queue.QueueEntry;
import party.model.PlaybackStatus;
import party.model.UserStats;
import party.statistics.StatisticsDAO.AddedSong;
import party.statistics.StatisticsDAO.MembershipInterval;
import party.statistics.StatisticsDAO.PlaybackRecord;
import party.statistics.StatisticsDAO.TopQueuer;
import party.statistics.StatisticsDAO.TopSong;

/**
 * Real MySQL tests for StatisticsDAO (P21/P22 and room isolation).
 * Load database/schema.sql into a separate, empty schema named
 * PartyMusicQueue_statistics_test before enabling these tests.
 * Fixture inserts and DAO writes are rolled back after each test.
 * No Tomcat, Spotify connection, or room service is needed.
 */
@EnabledIfEnvironmentVariable(named = "STATISTICS_DAO_TEST_URL", matches = ".+")
class StatisticsDAOIntegrationTest {

    static final String TEST_SCHEMA = "PartyMusicQueue_statistics_test";
    static final int ROOM = 1, OTHER_ROOM = 2, EMPTY_ROOM = 3;
    static final int ALICE = 10, BOB = 20, CARA = 30;
    static final String GUEST = "stats-test-guest";
    static final LocalDateTime START = LocalDateTime.of(2026, 11, 29, 20, 0);

    Connection conn;
    StatisticsDAO dao;

    static LocalDateTime at(int minutes) {
        return START.plusMinutes(minutes);
    }

    @BeforeEach
    void seed() throws SQLException {
        String url = System.getenv("STATISTICS_DAO_TEST_URL");
        String user = System.getenv().getOrDefault("STATISTICS_DAO_TEST_USER", "partyqueue_app");
        String password = System.getenv().getOrDefault("STATISTICS_DAO_TEST_PASSWORD", "");

        // Reject the normal application database before any writes.
        if (!url.startsWith("jdbc:mysql://")) {
            throw new IllegalArgumentException("Use a MySQL JDBC test URL.");
        }
        conn = DriverManager.getConnection(url, user, password);
        try {
            if (!TEST_SCHEMA.equals(conn.getCatalog())) {
                throw new IllegalStateException("Use only the dedicated schema " + TEST_SCHEMA);
            }
            conn.setAutoCommit(false);
            dao = new StatisticsDAO();

            try (Statement s = conn.createStatement()) {
                String hash = "x".repeat(60);
                s.executeUpdate("INSERT INTO users (user_id, username, password_hash) VALUES "
                    + "(10, 'Alice', '" + hash + "'), (20, 'Bob', '" + hash + "'), "
                    + "(30, 'Cara', '" + hash + "')");
                s.executeUpdate("INSERT INTO guest_sessions (guest_id, display_name) "
                    + "VALUES ('stats-test-guest', 'Sam')");
                s.executeUpdate("""
                    INSERT INTO rooms (room_id, room_code, host_user_id, created_at)
                    VALUES (1, 'ST0001', 10, '2026-11-29 20:00:00'),
                           (2, 'ST0002', 20, '2026-11-29 20:00:00'),
                           (3, 'ST0003', 10, '2026-11-29 20:00:00')
                    """);
                s.executeUpdate("""
                    INSERT INTO room_memberships (room_id, user_id, guest_id, joined_at, left_at)
                    VALUES (1, 10, NULL, '2026-11-29 20:00:00', NULL),
                           (1, 20, NULL, '2026-11-29 20:01:00', '2026-11-29 20:07:00'),
                           (1, 30, NULL, '2026-11-29 20:00:00', NULL),
                           (1, NULL, 'stats-test-guest', '2026-11-29 20:02:00', NULL),
                           (2, 20, NULL, '2026-11-29 20:00:00', NULL),
                           (2, 10, NULL, '2026-11-29 20:00:00', NULL)
                    """);
                s.executeUpdate("""
                    INSERT INTO songs (song_id, spotify_uri, title, artist, album_art_url, duration_ms)
                    VALUES (1, 'spotify:track:stats1', 'Alpha', 'Artist A', 'https://example.com/alpha.png', 240000),
                           (2, 'spotify:track:stats2', 'Beta', 'Artist B', NULL, 300000),
                           (3, 'spotify:track:stats3', 'Gamma', 'Artist C', NULL, 180000),
                           (4, 'spotify:track:stats4', 'Delta', 'Artist D', NULL, 180000),
                           (5, 'spotify:track:stats5', 'Epsilon', 'Artist E', NULL, 300000)
                    """);
                s.executeUpdate("""
                    INSERT INTO queue_entries (queue_id, room_id, song_id, added_by_user_id,
                        added_by_guest_id, added_at, playback_status, playback_started_at, playback_ended_at)
                    VALUES (1, 1, 1, 10, NULL, '2026-11-29 20:00:00', 'PLAYED', '2026-11-29 20:00:00', '2026-11-29 20:04:00'),
                           (2, 1, 2, 20, NULL, '2026-11-29 20:01:00', 'SKIPPED', '2026-11-29 20:04:00', '2026-11-29 20:06:00'),
                           (3, 1, 1, NULL, 'stats-test-guest', '2026-11-29 20:05:00', 'QUEUED', NULL, NULL),
                           (4, 1, 3, 20, NULL, '2026-11-29 20:06:00', 'QUEUED', NULL, NULL),
                           (5, 1, 4, 10, NULL, '2026-11-29 20:02:00', 'REMOVED', NULL, NULL),
                           (6, 1, 5, NULL, 'stats-test-guest', '2026-11-29 20:03:00', 'PLAYING', '2026-11-29 20:06:00', NULL),
                           (7, 2, 1, 20, NULL, '2026-11-29 20:01:00', 'QUEUED', NULL, NULL)
                    """);
                s.executeUpdate("""
                    INSERT INTO votes (queue_id, user_id, guest_id) VALUES
                        (1, 20, NULL), (1, NULL, 'stats-test-guest'),
                        (2, 10, NULL), (2, 30, NULL), (2, NULL, 'stats-test-guest'),
                        (3, 10, NULL), (7, 10, NULL)
                    """);
            }
        } catch (SQLException | RuntimeException e) {
            // Also clean up if seeding fails partway through.
            try { cleanUp(); } catch (SQLException cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }

    @AfterEach
    void cleanUp() throws SQLException {
        if (conn != null) {
            try (Connection c = conn) {
                if (!c.getAutoCommit()) c.rollback();
            } finally {
                conn = null;
            }
        }
    }

    @Test
    void roomCountsAreScopedAndIncludeFormerMembers_P22() throws SQLException {
        assertEquals(4, dao.countParticipants(conn, ROOM));
        assertEquals(1, dao.countCompletedSongs(conn, ROOM));
        assertEquals(6, dao.countRoomVotes(conn, ROOM));
        assertEquals(2, dao.countParticipants(conn, OTHER_ROOM));
        assertEquals(0, dao.countCompletedSongs(conn, OTHER_ROOM));
        assertEquals(1, dao.countRoomVotes(conn, OTHER_ROOM));
    }

    @Test
    void leaderboardsGroupTracksAndBreakTies_P22() throws SQLException {
        // Alpha appears twice, with 2 + 1 votes. Beta also has 3.
        assertEquals(List.of(new TopSong("Alpha", "Artist A", 3),
                             new TopSong("Beta", "Artist B", 3)),
                     dao.getTopSongs(conn, ROOM));
        // All three submitters have two entries, including the removed song.
        assertEquals(List.of(new TopQueuer("Alice", 2), new TopQueuer("Bob", 2),
                             new TopQueuer("Sam", 2)), dao.getTopQueuers(conn, ROOM));
        assertEquals(List.of(new TopSong("Alpha", "Artist A", 1)),
                     dao.getTopSongs(conn, OTHER_ROOM));
    }

    @Test
    void personalQueriesSeparateUsersGuestsAndRooms_P22() throws SQLException {
        assertEquals(2, dao.countPersonalVotes(conn, ROOM, ALICE, null));
        assertEquals(1, dao.countPersonalVotes(conn, ROOM, BOB, null));
        assertEquals(2, dao.countPersonalVotes(conn, ROOM, null, GUEST));
        assertEquals(1, dao.countPersonalVotes(conn, OTHER_ROOM, ALICE, null));
        assertEquals(List.of(new AddedSong("Alpha", "Artist A"), new AddedSong("Delta", "Artist D")),
                     dao.getAddedSongs(conn, ROOM, ALICE, null));
        assertEquals(List.of(new AddedSong("Epsilon", "Artist E"), new AddedSong("Alpha", "Artist A")),
                     dao.getAddedSongs(conn, ROOM, null, GUEST));
        assertEquals(List.of(new AddedSong("Alpha", "Artist A")),
                     dao.getAddedSongs(conn, OTHER_ROOM, BOB, null));
        assertTrue(dao.getAddedSongs(conn, ROOM, CARA, null).isEmpty());
    }

    @Test
    void remainingQueueMapsOwnersVotesAndViewerState_P22() throws SQLException {
        // Closure preserves queued rows. The service, not DAO, ranks them.
        try (Statement s = conn.createStatement()) {
            s.executeUpdate("UPDATE rooms SET status = 'CLOSED', is_active = FALSE, "
                + "closed_at = '2026-11-29 20:10:00' WHERE room_id = 1");
        }
        List<QueueEntry> entries = dao.getRemainingQueue(conn, ROOM, ALICE, null);
        assertEquals(List.of(3, 4), entries.stream().map(QueueEntry::queueId).toList());
        QueueEntry alpha = entries.get(0);
        assertEquals(new QueueEntry(3, 1, "spotify:track:stats1", "Alpha", "Artist A",
            "https://example.com/alpha.png", 240000, Participant.guest(GUEST), "Sam",
            at(5).toInstant(ZoneOffset.UTC), "QUEUED", 1, true), alpha);
        QueueEntry gamma = entries.get(1);
        assertEquals(Participant.user(BOB), gamma.addedBy());
        assertEquals("Bob", gamma.addedByName());
        assertEquals(0, gamma.voteCount());
        assertFalse(gamma.viewerUpvoted());
        assertFalse(dao.getRemainingQueue(conn, ROOM, null, GUEST).get(0).viewerUpvoted());
        assertEquals(List.of(7), dao.getRemainingQueue(conn, OTHER_ROOM, ALICE, null)
                     .stream().map(QueueEntry::queueId).toList());
    }

    @Test
    void historiesMapTimestampsAndExcludeUnstartedSongs_P21() throws SQLException {
        assertEquals(List.of(new MembershipInterval(at(1), at(7))),
                     dao.getMembershipHistory(conn, ROOM, BOB, null));
        assertEquals(List.of(new MembershipInterval(at(2), null)),
                     dao.getMembershipHistory(conn, ROOM, null, GUEST));
        assertTrue(dao.getMembershipHistory(conn, OTHER_ROOM, null, GUEST).isEmpty());
        assertEquals(List.of(
            new PlaybackRecord(1, "Alpha", "Artist A", 240000, PlaybackStatus.PLAYED, at(0), at(4)),
            new PlaybackRecord(2, "Beta", "Artist B", 300000, PlaybackStatus.SKIPPED, at(4), at(6)),
            new PlaybackRecord(6, "Epsilon", "Artist E", 300000, PlaybackStatus.PLAYING, at(6), null)),
            dao.getPlaybackHistory(conn, ROOM));
        assertTrue(dao.getPlaybackHistory(conn, OTHER_ROOM).isEmpty());
    }

    @Test
    void saveUpsertsCumulativeStatsAndHistoryIsUserScoped_P22() throws SQLException {
        assertNull(dao.findSavedStatistics(conn, ROOM, ALICE));
        dao.saveUserStatistics(conn, stats(ALICE, ROOM, 2, 5, 1, at(7)));
        UserStats first = dao.findSavedStatistics(conn, ROOM, ALICE);
        assertNotNull(first);
        assertNotNull(first.getStatId());
        Integer firstId = first.getStatId();

        UserStats updated = stats(ALICE, ROOM, 3, 8, 2, at(10));
        dao.saveUserStatistics(conn, updated);
        dao.saveUserStatistics(conn, updated); // Retrying must not add or duplicate totals.
        dao.saveUserStatistics(conn, stats(ALICE, OTHER_ROOM, 1, 2, 0, at(20)));
        dao.saveUserStatistics(conn, stats(BOB, ROOM, 1, 3, 2, at(7)));

        List<UserStats> history = dao.getSavedStatistics(conn, ALICE);
        assertEquals(2, history.size());
        assertEquals(OTHER_ROOM, history.get(0).getRoomId().intValue());
        UserStats saved = history.get(1);
        assertEquals(firstId, saved.getStatId());
        assertEquals(ALICE, saved.getUserId().intValue());
        assertEquals(ROOM, saved.getRoomId().intValue());
        assertEquals(3, saved.getTotalSongsListened());
        assertEquals(8, saved.getTotalMinutesListened());
        assertEquals(2, saved.getSongsQueuedCount());
        assertEquals(at(10), saved.getSessionEndedAt());
        assertEquals(1, dao.getSavedStatistics(conn, BOB).size());
        assertTrue(dao.getSavedStatistics(conn, CARA).isEmpty());
    }

    @Test
    void invalidParticipantIdentityIsRejected_P22() throws SQLException {
        assertThrows(IllegalArgumentException.class, () -> dao.countPersonalVotes(conn, ROOM, null, null));
        assertThrows(IllegalArgumentException.class, () -> dao.getAddedSongs(conn, ROOM, ALICE, GUEST));
        assertThrows(IllegalArgumentException.class, () -> dao.getMembershipHistory(conn, ROOM, 0, null));
        assertThrows(IllegalArgumentException.class, () -> dao.getRemainingQueue(conn, ROOM, null, " "));
        UserStats noUser = stats(ALICE, ROOM, 1, 1, 1, at(7));
        noUser.setUserId(null);
        assertThrows(IllegalArgumentException.class, () -> dao.saveUserStatistics(conn, noUser));
        assertTrue(dao.getSavedStatistics(conn, ALICE).isEmpty());
    }

    @Test
    void emptyRoomQueriesReturnZerosAndEmptyLists_P22() throws SQLException {
        assertEquals(0, dao.countParticipants(conn, EMPTY_ROOM));
        assertEquals(0, dao.countCompletedSongs(conn, EMPTY_ROOM));
        assertEquals(0, dao.countRoomVotes(conn, EMPTY_ROOM));
        assertEquals(0, dao.countPersonalVotes(conn, EMPTY_ROOM, ALICE, null));
        assertTrue(dao.getTopSongs(conn, EMPTY_ROOM).isEmpty());
        assertTrue(dao.getTopQueuers(conn, EMPTY_ROOM).isEmpty());
        assertTrue(dao.getRemainingQueue(conn, EMPTY_ROOM, ALICE, null).isEmpty());
        assertTrue(dao.getAddedSongs(conn, EMPTY_ROOM, ALICE, null).isEmpty());
        assertTrue(dao.getMembershipHistory(conn, EMPTY_ROOM, ALICE, null).isEmpty());
        assertTrue(dao.getPlaybackHistory(conn, EMPTY_ROOM).isEmpty());
        assertNull(dao.findSavedStatistics(conn, EMPTY_ROOM, ALICE));
    }

    private static UserStats stats(int userId, int roomId, int songs, int minutes,
                                   int added, LocalDateTime endedAt) {
        UserStats stats = new UserStats();
        stats.setUserId(userId);
        stats.setRoomId(roomId);
        stats.setTotalSongsListened(songs);
        stats.setTotalMinutesListened(minutes);
        stats.setSongsQueuedCount(added);
        stats.setSessionEndedAt(endedAt);
        return stats;
    }
}

