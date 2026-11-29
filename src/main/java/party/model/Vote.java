package party.model;

import java.time.LocalDateTime;

/** Database row model. Dates represent UTC; use explicit public DTOs for API responses. */
public class Vote {
    private Integer voteId;
    private Integer queueId;
    private Integer userId;
    private String guestId;
    private LocalDateTime votedAt;

    public Vote() {}

    public Integer getVoteId() { return voteId; }
    public void setVoteId(Integer voteId) { this.voteId = voteId; }

    public Integer getQueueId() { return queueId; }
    public void setQueueId(Integer queueId) { this.queueId = queueId; }

    public Integer getUserId() { return userId; }
    public void setUserId(Integer userId) { this.userId = userId; }

    public String getGuestId() { return guestId; }
    public void setGuestId(String guestId) { this.guestId = guestId; }

    public LocalDateTime getVotedAt() { return votedAt; }
    public void setVotedAt(LocalDateTime votedAt) { this.votedAt = votedAt; }
}
