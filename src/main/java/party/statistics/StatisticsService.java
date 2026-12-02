package party.statistics;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.partyqueue.queue.QueueEntry;
import com.partyqueue.queue.QueueService;
import party.model.PlaybackStatus;
import party.model.Room;
import party.model.RoomStatus;
import party.model.UserStats;

import party.statistics.StatisticsDAO.AddedSong;
import party.statistics.StatisticsDAO.TopSong;
import party.statistics.StatisticsDAO.TopQueuer;
import party.statistics.StatisticsDAO.MembershipInterval;
import party.statistics.StatisticsDAO.PlaybackRecord;

/** Coordinates statistics. The caller owns locking and the JDBC transaction. */
public class StatisticsService {

    private final StatisticsDAO statisticsDAO;

    public StatisticsService(StatisticsDAO statisticsDAO) {
        this.statisticsDAO = Objects.requireNonNull(statisticsDAO);
    }

    // ==================================================
    // Response records
    // ==================================================

    public record RoomStats(
        int songsPlayed,
        int playbackMinutes,
        int participants,
        int upvotes
    ) {}

    public record PersonalStats(
        int songsHeard,
        int minutesListened,
        int songsAdded,
        int upvotes,
        String topArtist
    ) {}

    public record ListeningStats(
        int songsHeard,
        long listeningMilliseconds,
        String topArtist
    ) {}

    // Do not serialize Ruth's full QueueEntry directly.
    public record RemainingQueueSong(String title, String artist, int votes) {}

    public record SummaryResponse(
        int roomId,
        String roomCode,
        boolean roomClosed,
        RoomStats roomStats,
        PersonalStats personalStats,
        List<TopSong> topSongs,
        List<TopQueuer> topQueuers,
        List<AddedSong> addedSongs,
        List<RemainingQueueSong> remainingQueue,
        boolean statisticsSaved
    ) {}

    // ==================================================
    // Summary construction
    // ==================================================

    /**
     * Read-only summary. Caller supplies session-derived identity, a trusted
     * UTC cutoff (normally request time), and Room loaded in the same read
     * transaction. The caller must map missing room to 404 and SecurityException
     * to 403, and use the team's shared consistency/locking contract.
     * Rankings and retained contributions reflect the current database state,
     * not a historical snapshot of the room at the participant's departure.
     */
    public SummaryResponse getSummary(
            Connection conn, Room room, Integer userId, String guestId,
            LocalDateTime cutoff) throws SQLException {
        Objects.requireNonNull(room, "room");
        Objects.requireNonNull(cutoff, "cutoff");
        int roomId = room.getRoomId();
        boolean roomClosed = room.getStatus() == RoomStatus.CLOSED;

        // Current OR former membership permits viewing a summary.
        List<MembershipInterval> membershipHistory =
            statisticsDAO.getMembershipHistory(conn, roomId, userId, guestId);
        if (membershipHistory.isEmpty()) {
            throw new SecurityException("No current or previous room membership.");
        }

        // A closed room's final totals and ranking always use its closure time.
        LocalDateTime roomCutoff = roomClosed
            ? Objects.requireNonNull(room.getClosedAt(), "closedAt") : cutoff;

        // A former member's listening cutoff cannot extend past departure.
        LocalDateTime personalCutoff = earlier(cutoff, roomCutoff);
        personalCutoff = membershipCutoff(membershipHistory, personalCutoff);

        List<PlaybackRecord> playbackHistory =
            statisticsDAO.getPlaybackHistory(conn, roomId);
        List<AddedSong> addedSongs =
            statisticsDAO.getAddedSongs(conn, roomId, userId, guestId);

        RoomStats roomStats = roomClosed
            ? getRoomStats(conn, roomId, playbackHistory, roomCutoff) : null;
        PersonalStats personalStats = getPersonalStats(
            conn, roomId, userId, guestId, addedSongs,
            playbackHistory, membershipHistory, personalCutoff
        );

        List<TopSong> topSongs = statisticsDAO.getTopSongs(conn, roomId);
        List<TopQueuer> topQueuers = statisticsDAO.getTopQueuers(conn, roomId);

        // All participants see remaining queue on roomclosure.
        List<RemainingQueueSong> remainingQueue = List.of();
        if (roomClosed) {
            List<QueueEntry> entries = statisticsDAO.getRemainingQueue(
                conn, roomId, userId, guestId
            );
            remainingQueue = rankRemainingQueue(
                entries, roomCutoff, room.getMaxWaitTimeMinutes()
            );
        }

        // Check persistence rather than assuming every registered user is saved.
        // No writes take place here; lifecycle events own finalization.
        boolean statisticsSaved = false;
        if (userId != null && (roomClosed || allMembershipsEnded(membershipHistory))) {
            UserStats saved = statisticsDAO.findSavedStatistics(conn, roomId, userId);
            statisticsSaved = saved != null
                && personalCutoff.equals(saved.getSessionEndedAt())
                && saved.getTotalSongsListened() == personalStats.songsHeard()
                && saved.getTotalMinutesListened() == personalStats.minutesListened()
                && saved.getSongsQueuedCount() == personalStats.songsAdded();
        }

        return new SummaryResponse(
            roomId, room.getRoomCode(), roomClosed,
            roomStats, personalStats, topSongs, topQueuers,
            addedSongs, remainingQueue, statisticsSaved
        );
    }

    private RoomStats getRoomStats(
            Connection conn, int roomId, List<PlaybackRecord> playbackHistory,
            LocalDateTime cutoff) throws SQLException {
        int upvotes = statisticsDAO.countRoomVotes(conn, roomId);
        int participants = statisticsDAO.countParticipants(conn, roomId);
        int songsPlayed = statisticsDAO.countCompletedSongs(conn, roomId);
        int playbackMinutes = calculatePlaybackMinutes(playbackHistory, cutoff);

        return new RoomStats(songsPlayed, playbackMinutes, participants, upvotes);
    }

    private PersonalStats getPersonalStats(
            Connection conn, int roomId, Integer userId, String guestId,
            List<AddedSong> addedSongs, List<PlaybackRecord> playbackHistory,
            List<MembershipInterval> membershipHistory, LocalDateTime cutoff)
            throws SQLException {
        int upvotes = statisticsDAO.countPersonalVotes(conn, roomId, userId, guestId);
        int songsAdded = addedSongs.size();
        ListeningStats listeningStats = calculateListeningStats(
            playbackHistory, membershipHistory, cutoff
        );
        int minutesListened = (int) (listeningStats.listeningMilliseconds() / 60000);

        return new PersonalStats(
            listeningStats.songsHeard(), minutesListened,
            songsAdded, upvotes, listeningStats.topArtist()
        );
    }

    // ==================================================
    // Statistics calculations
    // ==================================================

    // PROVISIONAL: full completed tracks use track duration; partial playback
    // uses elapsed timestamps. Paused time cannot yet be excluded accurately.
    private int calculatePlaybackMinutes(
            List<PlaybackRecord> playbackHistory, LocalDateTime cutoff) {
        long playbackMilliseconds = 0;

        for (PlaybackRecord record : playbackHistory) {
            LocalDateTime start = record.startedAt();
            LocalDateTime end = record.endedAt();
            if (start == null || !start.isBefore(cutoff)
                    || (end != null && !end.isAfter(start))) {
                continue;
            }

            if (record.playbackStatus() == PlaybackStatus.PLAYED
                    && end != null && !end.isAfter(cutoff)) {
                playbackMilliseconds += record.durationMs();
            } else {
                if (end == null || end.isAfter(cutoff)) {
                    end = cutoff;
                }
                if (end.isAfter(start)) {
                    playbackMilliseconds += Duration.between(start, end).toMillis();
                }
            }
        }
        return (int) (playbackMilliseconds / 60000);
    }

    // PROVISIONAL: assumes one row per playback and non-overlapping
    // membership intervals. Multiple visits and pauses require better history.
    // Any positive overlap counts as one song heard; top artist is by time.
    private ListeningStats calculateListeningStats(
            List<PlaybackRecord> playbackHistory,
            List<MembershipInterval> membershipHistory, LocalDateTime cutoff) {
        int songsHeard = 0;
        long totalMilliseconds = 0;
        Map<String, Long> artistListeningTime = new HashMap<>();

        for (PlaybackRecord record : playbackHistory) {
            LocalDateTime playbackStart = record.startedAt();
            LocalDateTime playbackEnd = record.endedAt();
            if (playbackStart == null) {
                continue;
            }
            if (playbackEnd == null || playbackEnd.isAfter(cutoff)) {
                playbackEnd = cutoff;
            }

            long songListeningTime = 0;
            for (MembershipInterval interval : membershipHistory) {
                LocalDateTime joinedAt = interval.joinedAt();
                LocalDateTime leftAt = interval.leftAt();
                if (leftAt == null || leftAt.isAfter(cutoff)) {
                    leftAt = cutoff;
                }
                songListeningTime += calculateOverlap(
                    playbackStart, playbackEnd, joinedAt, leftAt
                );
            }

            // Count one queue entry even if the member heard several portions.
            if (songListeningTime > 0) {
                songsHeard++;
                totalMilliseconds += songListeningTime;
                String artist = record.artist();
                artistListeningTime.put(artist,
                    artistListeningTime.getOrDefault(artist, 0L) + songListeningTime);
            }
        }

        String topArtist = null;
        long maxListeningTime = 0;
        for (Map.Entry<String, Long> entry : artistListeningTime.entrySet()) {
            String artist = entry.getKey();
            long listeningTime = entry.getValue();
            if (listeningTime > maxListeningTime
                    || (listeningTime == maxListeningTime
                        && (topArtist == null || artist.compareTo(topArtist) < 0))) {
                topArtist = artist;
                maxListeningTime = listeningTime;
            }
        }
        return new ListeningStats(songsHeard, totalMilliseconds, topArtist);
    }

    private long calculateOverlap(LocalDateTime start1, LocalDateTime end1,
            LocalDateTime start2, LocalDateTime end2) {
        LocalDateTime overlapStart = start1.isAfter(start2) ? start1 : start2;
        LocalDateTime overlapEnd = end1.isBefore(end2) ? end1 : end2;
        if (!overlapEnd.isAfter(overlapStart)) {
            return 0;
        }
        return Duration.between(overlapStart, overlapEnd).toMillis();
    }

    // ==================================================
    // Remaining queue
    // ==================================================

    private List<RemainingQueueSong> rankRemainingQueue(
            List<QueueEntry> remainingQueue, LocalDateTime closedAt,
            int maxWaitMinutes) {
        List<QueueService.RankedEntry> ranked = QueueService.rankQueue(
            remainingQueue, closedAt.toInstant(ZoneOffset.UTC), maxWaitMinutes
        );

        List<RemainingQueueSong> result = new ArrayList<>();
        for (QueueService.RankedEntry rankedEntry : ranked) {
            QueueEntry entry = rankedEntry.entry();
            result.add(new RemainingQueueSong(
                entry.title(), entry.artist(), entry.voteCount()
            ));
        }
        return result;
    }

    // ==================================================
    // Statistics persistence
    // ==================================================

    /**
     * PROVISIONAL: call only from authorized room lifecycle operations, using
     * the same transaction and shared room lock. End membership first and
     * pass the persisted UTC departure/closure time. Do not finalize former
     * members again at closure or use an older snapshot to overwrite new data.
     * TODO: Confirm problems about membership and playback history first.
     */
    public void finalizeUserStatistics(Connection conn, int roomId,
            int userId, LocalDateTime sessionEndedAt) throws SQLException {
        Objects.requireNonNull(sessionEndedAt, "sessionEndedAt");
        List<MembershipInterval> membershipHistory =
            statisticsDAO.getMembershipHistory(conn, roomId, userId, null);
        if (membershipHistory.isEmpty()) {
            throw new SecurityException("No room membership to finalize.");
        }
        LocalDateTime cutoff = membershipCutoff(membershipHistory, sessionEndedAt);

        // Guard against an older lifecycle request replacing newer totals.
        UserStats existing = statisticsDAO.findSavedStatistics(conn, roomId, userId);
        if (existing != null && existing.getSessionEndedAt().isAfter(cutoff)) {
            throw new IllegalStateException("Cannot overwrite newer saved statistics.");
        }

        List<PlaybackRecord> playbackHistory = statisticsDAO.getPlaybackHistory(conn, roomId);
        List<AddedSong> addedSongs = statisticsDAO.getAddedSongs(conn, roomId, userId, null);
        ListeningStats listeningStats = calculateListeningStats(
            playbackHistory, membershipHistory, cutoff
        );

        UserStats stats = new UserStats();
        stats.setUserId(userId);
        stats.setRoomId(roomId);
        stats.setTotalSongsListened(listeningStats.songsHeard());
        stats.setTotalMinutesListened((int) (listeningStats.listeningMilliseconds() / 60000));
        stats.setSongsQueuedCount(addedSongs.size());
        stats.setSessionEndedAt(cutoff);
        statisticsDAO.saveUserStatistics(conn, stats);
    }

    public void finalizeRoomStatistics(Connection conn, int roomId, LocalDateTime sessionEndedAt)
            throws SQLException {
        for (int userId : statisticsDAO.currentUsers(conn, roomId)) {
            finalizeUserStatistics(conn, roomId, userId, sessionEndedAt);
        }
    }

    public List<UserStats> getSavedStatistics(Connection conn, int userId)
            throws SQLException {
        return statisticsDAO.getSavedStatistics(conn, userId);
    }

    // ==================================================
    // Cutoff helpers
    // ==================================================

    private LocalDateTime earlier(LocalDateTime a, LocalDateTime b) {
        return a.isBefore(b) ? a : b;
    }

    private boolean allMembershipsEnded(List<MembershipInterval> intervals) {
        for (MembershipInterval interval : intervals) {
            if (interval.leftAt() == null) {
                return false;
            }
        }
        return !intervals.isEmpty();
    }

    // If the participant has left, use their most recent departure, not the
    // time at which the summary was requested or the room later closed.
    private LocalDateTime membershipCutoff(
            List<MembershipInterval> intervals, LocalDateTime cutoff) {
        if (!allMembershipsEnded(intervals)) {
            return cutoff;
        }
        LocalDateTime lastDeparture = null;
        for (MembershipInterval interval : intervals) {
            LocalDateTime left = interval.leftAt();
            if (lastDeparture == null || left.isAfter(lastDeparture)) {
                lastDeparture = left;
            }
        }
        return earlier(cutoff, lastDeparture);
    }
}
