package party.statistics;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.partyqueue.queue.Participant;
import com.partyqueue.queue.QueueEntry;
import party.model.PlaybackStatus;
import party.model.Room;
import party.model.RoomStatus;
import party.model.UserStats;
import party.statistics.StatisticsDAO.AddedSong;
import party.statistics.StatisticsDAO.MembershipInterval;
import party.statistics.StatisticsDAO.PlaybackRecord;
import party.statistics.StatisticsDAO.TopQueuer;
import party.statistics.StatisticsDAO.TopSong;
import party.statistics.StatisticsService.SummaryResponse;
import party.statistics.StatisticsService.RemainingQueueSong;

/** Tests the real service with synthetic data; no MySQL or Tomcat required. */
class StatisticsServiceTest {
    static final int ROOM = 1, MEMBER = 20, OTHER = 30;
    static final String GUEST = "guest-1";
    static final LocalDateTime START = LocalDateTime.of(2026, 11, 30, 19, 0);

    FakeStatisticsDAO dao;
    StatisticsService service;
    Room room;

    @BeforeEach
    void setUp() {
        dao = new FakeStatisticsDAO();
        service = new StatisticsService(dao);
        room = new Room();
        room.setRoomId(ROOM);
        room.setRoomCode("AB12CD");
        room.setStatus(RoomStatus.ACTIVE);
        room.setMaxWaitTimeMinutes(20);
        dao.memberships.put(MEMBER, List.of(new MembershipInterval(START, null)));
    }

    // P21: full and partial listening, multiple visits, and different participants.
    @Test
    void listeningAcrossVisitsDoesNotDoubleCount_P21() throws SQLException {
        dao.playback = List.of(
            played(1, "Song A", "Artist A", 0, 4),
            played(2, "Song B", "Artist B", 4, 10),
            played(3, "Song C", "Artist B", 10, 12)
        );
        dao.memberships.put(MEMBER, List.of(
            new MembershipInterval(at(0), at(5)),
            new MembershipInterval(at(8), at(10))
        ));
        dao.memberships.put(OTHER, List.of(new MembershipInterval(at(0), null)));

        SummaryResponse member = service.getSummary(null, room, MEMBER, null, at(12));
        assertEquals(2, member.personalStats().songsHeard());
        assertEquals(7, member.personalStats().minutesListened());
        assertEquals("Artist A", member.personalStats().topArtist());

        SummaryResponse other = service.getSummary(null, room, OTHER, null, at(12));
        assertEquals(3, other.personalStats().songsHeard());
        assertEquals(12, other.personalStats().minutesListened());
        assertEquals("Artist B", other.personalStats().topArtist());
    }

    @Test
    void skippedAndOngoingSongsStopAtCutoff_P21() throws SQLException {
        dao.playback = List.of(
            new PlaybackRecord(1, "Skipped", "A", 300000,
                PlaybackStatus.SKIPPED, at(0), at(2)),
            new PlaybackRecord(2, "Current", "B", 300000,
                PlaybackStatus.PLAYING, at(2), null)
        );
        SummaryResponse summary = service.getSummary(null, room, MEMBER, null, at(5));
        assertEquals(2, summary.personalStats().songsHeard());
        assertEquals(5, summary.personalStats().minutesListened());
        assertEquals("B", summary.personalStats().topArtist());
    }

    @Test
    void artistTieAndSubMinuteDurations_P21_P22() throws SQLException {
        // Artist B: 40 sec. Artist A: 20 + 20 sec. Total: 80 sec.
        dao.playback = List.of(
            new PlaybackRecord(1, "B1", "Artist B", 40000, PlaybackStatus.PLAYED,
                START, START.plusSeconds(40)),
            new PlaybackRecord(2, "A1", "Artist A", 20000, PlaybackStatus.PLAYED,
                START.plusSeconds(40), START.plusSeconds(60)),
            new PlaybackRecord(3, "A2", "Artist A", 20000, PlaybackStatus.PLAYED,
                START.plusSeconds(60), START.plusSeconds(80))
        );
        SummaryResponse summary = service.getSummary(null, room, MEMBER, null, at(2));
        assertEquals(3, summary.personalStats().songsHeard());
        assertEquals(1, summary.personalStats().minutesListened());
        assertEquals("Artist A", summary.personalStats().topArtist());
    }

    @Test
    void emptyActiveSummary_P22() throws SQLException {
        SummaryResponse summary = service.getSummary(null, room, MEMBER, null, at(1));
        assertEquals(ROOM, summary.roomId());
        assertEquals("AB12CD", summary.roomCode());
        assertFalse(summary.roomClosed());
        assertNull(summary.roomStats());
        assertEquals(0, summary.personalStats().songsHeard());
        assertEquals(0, summary.personalStats().minutesListened());
        assertEquals(0, summary.personalStats().songsAdded());
        assertEquals(0, summary.personalStats().upvotes());
        assertNull(summary.personalStats().topArtist());
        assertTrue(summary.topSongs().isEmpty());
        assertTrue(summary.topQueuers().isEmpty());
        assertTrue(summary.addedSongs().isEmpty());
        assertTrue(summary.remainingQueue().isEmpty());
        assertFalse(summary.statisticsSaved());
        assertEquals(0, dao.remainingQueueReads);
        assertEquals(0, dao.saveCalls);
    }

    @Test
    void closedSummaryUsesRoomAndPersonalCutoffsAndClosureRanking_P22() throws SQLException {
        room.setStatus(RoomStatus.CLOSED);
        room.setActive(false);
        room.setClosedAt(at(20));
        room.setMaxWaitTimeMinutes(10);
        dao.memberships.put(MEMBER, List.of(new MembershipInterval(at(0), at(2))));
        dao.playback = List.of(
            played(1, "Song A", "Artist A", 0, 4),
            new PlaybackRecord(2, "Skipped", "Artist B", 300000,
                PlaybackStatus.SKIPPED, at(4), at(6)),
            new PlaybackRecord(3, "Interrupted", "Artist B", 300000,
                PlaybackStatus.PLAYING, at(18), null)
        );
        dao.completedSongs = 1;
        dao.participants = 3;
        dao.roomVotes = 10;
        dao.personalVotes = 1;
        dao.added = List.of(new AddedSong("Song A", "Artist A"));
        dao.topSongs = List.of(new TopSong("Song A", "Artist A", 5));
        dao.topQueuers = List.of(new TopQueuer("member", 1));
        // At closure, Older has waited 9 minutes and Popular has waited 1.
        // At request time, both would be overdue, incorrectly putting Older first.
        dao.remaining = List.of(queued(4, "Older", 0, at(11)), queued(5, "Popular", 5, at(19)));

        SummaryResponse summary = service.getSummary(null, room, MEMBER, null, at(40));
        assertTrue(summary.roomClosed());
        assertEquals(1, summary.roomStats().songsPlayed());
        assertEquals(8, summary.roomStats().playbackMinutes());
        assertEquals(3, summary.roomStats().participants());
        assertEquals(10, summary.roomStats().upvotes());
        assertEquals(1, summary.personalStats().songsHeard());
        assertEquals(2, summary.personalStats().minutesListened());
        assertEquals(1, summary.personalStats().songsAdded());
        assertEquals(1, summary.personalStats().upvotes());
        assertEquals(dao.added, summary.addedSongs());
        assertEquals(dao.topSongs, summary.topSongs());
        assertEquals(dao.topQueuers, summary.topQueuers());
        assertEquals(List.of("Popular", "Older"), summary.remainingQueue().stream()
            .map(RemainingQueueSong::title).toList());
        assertEquals(1, dao.remainingQueueReads);
        assertEquals(0, dao.saveCalls);
    }

    @Test
    void finalizeSavesRegisteredStatsAndSummaryChecksTheyMatch_P22() throws SQLException {
        dao.memberships.put(MEMBER, List.of(new MembershipInterval(at(0), at(3))));
        dao.playback = List.of(played(1, "Song A", "Artist A", 0, 4));
        dao.added = List.of(new AddedSong("Song A", "Artist A"));

        assertFalse(service.getSummary(null, room, MEMBER, null, at(5)).statisticsSaved());
        service.finalizeUserStatistics(null, ROOM, MEMBER, at(3));
        UserStats saved = dao.saved.get(MEMBER);
        assertNotNull(saved);
        assertEquals(MEMBER, saved.getUserId());
        assertEquals(ROOM, saved.getRoomId());
        assertEquals(1, saved.getTotalSongsListened());
        assertEquals(3, saved.getTotalMinutesListened());
        assertEquals(1, saved.getSongsQueuedCount());
        assertEquals(at(3), saved.getSessionEndedAt());
        assertTrue(service.getSummary(null, room, MEMBER, null, at(5)).statisticsSaved());
        assertEquals(1, dao.saveCalls, "GET summary must not write statistics");
        assertEquals(List.of(saved), service.getSavedStatistics(null, MEMBER));

        // An old or mismatching saved record must not be reported as current.
        saved.setTotalMinutesListened(1);
        assertFalse(service.getSummary(null, room, MEMBER, null, at(5)).statisticsSaved());
        assertEquals(1, dao.saveCalls);
    }

    @Test
    void guestCanViewSummaryWithoutSavingHistory_P22() throws SQLException {
        dao.memberships.put(GUEST, List.of(new MembershipInterval(at(0), at(2))));
        dao.playback = List.of(played(1, "Song A", "Artist A", 0, 4));
        SummaryResponse summary = service.getSummary(null, room, null, GUEST, at(5));
        assertEquals(1, summary.personalStats().songsHeard());
        assertEquals(2, summary.personalStats().minutesListened());
        assertFalse(summary.statisticsSaved());
        assertEquals(0, dao.savedReads);
        assertEquals(0, dao.saveCalls);
    }

    @Test
    void nonmemberCannotViewSummary_P08_P13() {
        assertThrows(SecurityException.class,
            () -> service.getSummary(null, room, 99, null, at(5)));
    }

    // Test-data helpers
    private static LocalDateTime at(int minutes) {
        return START.plusMinutes(minutes);
    }

    private static PlaybackRecord played(int id, String title, String artist, int start, int end) {
        return new PlaybackRecord(id, title, artist, (end - start) * 60000,
            PlaybackStatus.PLAYED, at(start), at(end));
    }

    private static QueueEntry queued(int id, String title, int votes, LocalDateTime addedAt) {
        return new QueueEntry(id, id, "spotify:track:" + id, title, "Artist", null, 180000,
            Participant.user(OTHER), "other", addedAt.toInstant(ZoneOffset.UTC),
            "QUEUED", votes, false);
    }

    // Test double: replaces SQL methods with predetermined data and records saves.
    static class FakeStatisticsDAO extends StatisticsDAO {
        final Map<Object, List<MembershipInterval>> memberships = new HashMap<>();
        final Map<Integer, UserStats> saved = new HashMap<>();
        List<PlaybackRecord> playback = List.of();
        List<AddedSong> added = List.of();
        List<TopSong> topSongs = List.of();
        List<TopQueuer> topQueuers = List.of();
        List<QueueEntry> remaining = List.of();
        int completedSongs, participants, roomVotes, personalVotes;
        int remainingQueueReads, savedReads, saveCalls;

        @Override
        public List<MembershipInterval> getMembershipHistory(Connection conn, int roomId,
                Integer userId, String guestId) {
            assertEquals(ROOM, roomId);
            assertTrue((userId == null) != (guestId == null));
            return memberships.getOrDefault(userId != null ? userId : guestId, List.of());
        }

        @Override
        public List<PlaybackRecord> getPlaybackHistory(Connection conn, int roomId) {
            return playback;
        }

        @Override
        public List<AddedSong> getAddedSongs(Connection conn, int roomId, Integer userId, String guestId) {
            return added;
        }

        @Override
        public int countPersonalVotes(Connection conn, int roomId, Integer userId, String guestId) {
            return personalVotes;
        }

        @Override
        public int countParticipants(Connection conn, int roomId) { return participants; }

        @Override
        public int countCompletedSongs(Connection conn, int roomId) { return completedSongs; }

        @Override
        public int countRoomVotes(Connection conn, int roomId) { return roomVotes; }

        @Override
        public List<TopSong> getTopSongs(Connection conn, int roomId) { return topSongs; }

        @Override
        public List<TopQueuer> getTopQueuers(Connection conn, int roomId) { return topQueuers; }

        @Override
        public List<QueueEntry> getRemainingQueue(Connection conn, int roomId,
                Integer userId, String guestId) {
            remainingQueueReads++;
            return remaining;
        }

        @Override
        public UserStats findSavedStatistics(Connection conn, int roomId, int userId) {
            savedReads++;
            return saved.get(userId);
        }

        @Override
        public void saveUserStatistics(Connection conn, UserStats stats) {
            saveCalls++;
            saved.put(stats.getUserId(), stats);
        }

        @Override
        public List<UserStats> getSavedStatistics(Connection conn, int userId) {
            UserStats stats = saved.get(userId);
            return stats == null ? List.of() : List.of(stats);
        }
    }
}

