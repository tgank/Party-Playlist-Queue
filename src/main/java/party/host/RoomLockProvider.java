package party.host;

import java.util.concurrent.locks.Lock;

/**
 * PROPOSED contract with Connor (member 6).
 * Returns the ONE shared lock for a room. Every room change (queue, votes, host) must use
 * this same lock so two users can't change the same room at the same time.
 */
public interface RoomLockProvider {
    Lock lockFor(int roomId);
}
