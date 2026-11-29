package party.host;

/**
 * PROPOSED contract with Connor (member 6).
 * Sends an event to every WebSocket client in the room. HostService only calls this
 * after the database commit AND after the room lock is released.
 *
 * Events used by host controls: playbackUpdated, queueUpdated, membersUpdated,
 * hostChanged, roomPaused. For membersUpdated with a removedMembershipId, RoomSocket
 * should also close that member's connections.
 */
public interface RoomEventPublisher {
    void publish(int roomId, String eventName, Object payload);
}
