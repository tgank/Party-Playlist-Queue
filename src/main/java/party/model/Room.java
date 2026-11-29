package party.model;

import java.time.LocalDateTime;

/** Database row model. Dates represent UTC; use explicit public DTOs for API responses. */
public class Room {
    private Integer roomId;
    private String roomCode;
    private Integer hostUserId;
    private Integer backupHostUserId;
    private int maxWaitTimeMinutes = 20;
    private RoomStatus status = RoomStatus.ACTIVE;
    private boolean isActive = true;
    private LocalDateTime pausedAt;
    private LocalDateTime createdAt;
    private LocalDateTime lastActiveAt;
    private LocalDateTime closedAt;
    private long stateVersion;

    public Room() {}

    public Integer getRoomId() { return roomId; }
    public void setRoomId(Integer roomId) { this.roomId = roomId; }

    public String getRoomCode() { return roomCode; }
    public void setRoomCode(String roomCode) { this.roomCode = roomCode; }

    public Integer getHostUserId() { return hostUserId; }
    public void setHostUserId(Integer hostUserId) { this.hostUserId = hostUserId; }

    public Integer getBackupHostUserId() { return backupHostUserId; }
    public void setBackupHostUserId(Integer backupHostUserId) { this.backupHostUserId = backupHostUserId; }

    public int getMaxWaitTimeMinutes() { return maxWaitTimeMinutes; }
    public void setMaxWaitTimeMinutes(int maxWaitTimeMinutes) { this.maxWaitTimeMinutes = maxWaitTimeMinutes; }

    public RoomStatus getStatus() { return status; }
    public void setStatus(RoomStatus status) { this.status = status; }

    public boolean isActive() { return isActive; }
    public void setActive(boolean isActive) { this.isActive = isActive; }

    public LocalDateTime getPausedAt() { return pausedAt; }
    public void setPausedAt(LocalDateTime pausedAt) { this.pausedAt = pausedAt; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getLastActiveAt() { return lastActiveAt; }
    public void setLastActiveAt(LocalDateTime lastActiveAt) { this.lastActiveAt = lastActiveAt; }

    public LocalDateTime getClosedAt() { return closedAt; }
    public void setClosedAt(LocalDateTime closedAt) { this.closedAt = closedAt; }

    public long getStateVersion() { return stateVersion; }
    public void setStateVersion(long stateVersion) { this.stateVersion = stateVersion; }
}
