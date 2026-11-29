package party.model;

import java.time.LocalDateTime;

/** Database row model. Dates represent UTC; use explicit public DTOs for API responses. */
public class QueueEntry {
    private Integer queueId;
    private Integer roomId;
    private Integer songId;
    private Integer addedByUserId;
    private String addedByGuestId;
    private LocalDateTime addedAt;
    private PlaybackStatus playbackStatus = PlaybackStatus.QUEUED;
    private LocalDateTime playbackStartedAt;
    private LocalDateTime playbackEndedAt;

    public QueueEntry() {}

    public Integer getQueueId() { return queueId; }
    public void setQueueId(Integer queueId) { this.queueId = queueId; }

    public Integer getRoomId() { return roomId; }
    public void setRoomId(Integer roomId) { this.roomId = roomId; }

    public Integer getSongId() { return songId; }
    public void setSongId(Integer songId) { this.songId = songId; }

    public Integer getAddedByUserId() { return addedByUserId; }
    public void setAddedByUserId(Integer addedByUserId) { this.addedByUserId = addedByUserId; }

    public String getAddedByGuestId() { return addedByGuestId; }
    public void setAddedByGuestId(String addedByGuestId) { this.addedByGuestId = addedByGuestId; }

    public LocalDateTime getAddedAt() { return addedAt; }
    public void setAddedAt(LocalDateTime addedAt) { this.addedAt = addedAt; }

    public PlaybackStatus getPlaybackStatus() { return playbackStatus; }
    public void setPlaybackStatus(PlaybackStatus playbackStatus) { this.playbackStatus = playbackStatus; }

    public LocalDateTime getPlaybackStartedAt() { return playbackStartedAt; }
    public void setPlaybackStartedAt(LocalDateTime playbackStartedAt) { this.playbackStartedAt = playbackStartedAt; }

    public LocalDateTime getPlaybackEndedAt() { return playbackEndedAt; }
    public void setPlaybackEndedAt(LocalDateTime playbackEndedAt) { this.playbackEndedAt = playbackEndedAt; }
}
