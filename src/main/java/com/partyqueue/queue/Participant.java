package com.partyqueue.queue;

/** Construct ONLY from the authenticated HttpSession, never request JSON. */
public record Participant(Integer userId, String guestId) {
    public Participant {
        if ((userId == null) == (guestId == null)
                || (userId != null && userId <= 0)
                || (guestId != null && (guestId.isBlank() || guestId.length() > 64))) {
            throw new IllegalArgumentException("Exactly one valid userId or guestId is required");
        }
    }
    public static Participant user(int id) { return new Participant(id, null); }
    public static Participant guest(String id) { return new Participant(null, id); }
}
