package party.model;

import java.time.LocalDateTime;

/** Database row model. Dates represent UTC; use explicit public DTOs for API responses. */
public class UserStats {
    private Integer statId;
    private Integer userId;
    private Integer roomId;
    private int totalSongsListened;
    private int totalMinutesListened;
    private int songsQueuedCount;
    private LocalDateTime sessionEndedAt;

    public UserStats() {}

    public Integer getStatId() { return statId; }
    public void setStatId(Integer statId) { this.statId = statId; }

    public Integer getUserId() { return userId; }
    public void setUserId(Integer userId) { this.userId = userId; }

    public Integer getRoomId() { return roomId; }
    public void setRoomId(Integer roomId) { this.roomId = roomId; }

    public int getTotalSongsListened() { return totalSongsListened; }
    public void setTotalSongsListened(int totalSongsListened) { this.totalSongsListened = totalSongsListened; }

    public int getTotalMinutesListened() { return totalMinutesListened; }
    public void setTotalMinutesListened(int totalMinutesListened) { this.totalMinutesListened = totalMinutesListened; }

    public int getSongsQueuedCount() { return songsQueuedCount; }
    public void setSongsQueuedCount(int songsQueuedCount) { this.songsQueuedCount = songsQueuedCount; }

    public LocalDateTime getSessionEndedAt() { return sessionEndedAt; }
    public void setSessionEndedAt(LocalDateTime sessionEndedAt) { this.sessionEndedAt = sessionEndedAt; }
}
