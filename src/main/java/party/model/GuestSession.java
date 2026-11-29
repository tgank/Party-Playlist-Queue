package party.model;

import java.time.LocalDateTime;

/** Database row model. Dates represent UTC; use explicit public DTOs for API responses. */
public class GuestSession {
    private String guestId;
    private String displayName;
    private LocalDateTime createdAt;

    public GuestSession() {}

    public String getGuestId() { return guestId; }
    public void setGuestId(String guestId) { this.guestId = guestId; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
