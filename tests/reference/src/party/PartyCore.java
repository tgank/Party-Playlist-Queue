package party;

import java.time.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/** Design-derived reference core. Not a replacement for the deployed application. */
public final class PartyCore {
    public enum Status { QUEUED, PLAYING, PLAYED, SKIPPED }
    public record User(String id, boolean authenticated, boolean spotify, boolean premium) {
        boolean eligible() { return authenticated && spotify && premium; }
    }
    public static final class Entry {
        public final String track, addedBy;
        public final Instant addedAt;
        public Status status = Status.QUEUED;
        public final Set<String> votes = new HashSet<>();
        public Entry(String track, String addedBy, Instant addedAt) {
            this.track = track; this.addedBy = addedBy; this.addedAt = addedAt;
        }
    }
    public static final class Room {
        public final ReentrantLock lock = new ReentrantLock();
        public final List<Entry> entries = new ArrayList<>();
        public final Map<String, User> members = new HashMap<>();
        public User host, backup;
        public Entry current;
        public boolean active = true, paused;
        public int maxWait = 20;
        public Instant lastActivity, hostLostAt;
        public Room(User host, Instant now) {
            this.host = host; lastActivity = now;
            if (host != null) members.put(host.id(), host);
        }
    }
    public interface Playback {
        void play(User host, Entry entry);
        void pause(User host);
        void transfer(User host);
    }
    private final Clock clock;
    private final Playback playback;
    private final Consumer<Room> publish;
    public PartyCore(Clock clock, Playback playback, Consumer<Room> publish) {
        this.clock = clock; this.playback = playback; this.publish = publish;
    }
    static void require(boolean condition, String error) {
        if (!condition) throw new IllegalStateException(error);
    }
    static void member(Room r, User u) {
        require(u != null && r.members.containsKey(u.id()), "NOT_MEMBER");
    }
    static void open(Room r) { require(r.active, "ROOM_CLOSED"); }
    static void host(Room r, User u) {
        member(r, u); open(r);
        require(r.host != null && r.host.id().equals(u.id()), "NOT_HOST");
    }
    public static List<Entry> rank(List<Entry> entries, Instant now, int maxWait) {
        if (maxWait <= 0) throw new IllegalArgumentException("INVALID_WAIT");
        List<Entry> waiting = new ArrayList<>();
        for (Entry e : entries) if (e.status == Status.QUEUED) waiting.add(e);
        waiting.sort((a,b) -> {
            long wa = Math.max(0, Duration.between(a.addedAt, now).toSeconds());
            long wb = Math.max(0, Duration.between(b.addedAt, now).toSeconds());
            boolean oa = wa >= maxWait * 60L, ob = wb >= maxWait * 60L;
            if (oa != ob) return oa ? -1 : 1;
            if (!oa) {
                int byScore = Long.compare(b.votes.size() + wb / 300, a.votes.size() + wa / 300);
                if (byScore != 0) return byScore;
            }
            return a.addedAt.compareTo(b.addedAt);
        });
        return waiting;
    }
    public Entry add(Room r, User u, String track) {
        Entry result;
        r.lock.lock();
        try {
            open(r); member(r,u);
            require(track != null && !track.isBlank(), "INVALID_TRACK");
            result = r.entries.stream().filter(e -> e.status == Status.QUEUED && e.track.equals(track)).findFirst().orElse(null);
            if (result != null) {
                require(!result.addedBy.equals(u.id()), "SELF_VOTE");
                result.votes.add(u.id()); // Repeated duplicate add never toggles a vote off.
            } else {
                result = new Entry(track,u.id(),clock.instant()); r.entries.add(result);
            }
            r.lastActivity = clock.instant();
        } finally { r.lock.unlock(); }
        publish.accept(r); return result;
    }
    public void vote(Room r, User u, Entry e, boolean upvoted) {
        r.lock.lock();
        try {
            open(r); member(r,u);
            require(r.entries.contains(e), "ENTRY_NOT_FOUND");
            require(e.status == Status.QUEUED, "NOT_QUEUED");
            require(!e.addedBy.equals(u.id()), "SELF_VOTE");
            if (upvoted) e.votes.add(u.id()); else e.votes.remove(u.id());
            r.lastActivity = clock.instant();
        } finally { r.lock.unlock(); }
        publish.accept(r);
    }
    public void next(Room r, User actor, boolean skipped) {
        r.lock.lock();
        try {
            host(r,actor);
            List<Entry> ordered = rank(r.entries,clock.instant(),r.maxWait);
            Entry next = ordered.isEmpty() ? null : ordered.get(0);
            // Failure must leave current/next statuses intact for a retry.
            if (next != null) playback.play(r.host,next);
            if (r.current != null) r.current.status = skipped ? Status.SKIPPED : Status.PLAYED;
            r.current = next;
            if (next != null) next.status = Status.PLAYING;
            r.lastActivity = clock.instant();
        } finally { r.lock.unlock(); }
        publish.accept(r);
    }
    public void disconnect(Room r) {
        r.lock.lock();
        try {
            open(r);
            if (r.host != null) playback.pause(r.host);
            User b = r.backup == null ? null : r.members.get(r.backup.id());
            if (b != null && b.eligible()) {
                playback.transfer(b); r.host = b; r.backup = null; r.paused = false; r.hostLostAt = null;
            } else {
                r.host = null; r.paused = true; r.hostLostAt = clock.instant();
            }
        } finally { r.lock.unlock(); }
        publish.accept(r);
    }
    public void claim(Room r, User u) {
        r.lock.lock();
        try {
            open(r); member(r,u); require(u.eligible(), "INELIGIBLE_HOST");
            require(r.host == null && r.paused, "ALREADY_HOSTED");
            playback.transfer(u); r.host = u; r.paused = false; r.hostLostAt = null;
            r.lastActivity = clock.instant();
        } finally { r.lock.unlock(); }
        publish.accept(r);
    }
    public void settings(Room r, User u, int minutes) {
        r.lock.lock();
        try { host(r,u); require(minutes > 0, "INVALID_WAIT"); r.maxWait = minutes; r.lastActivity = clock.instant(); }
        finally { r.lock.unlock(); }
        publish.accept(r);
    }
    public void leave(Room r, User u) {
        r.lock.lock();
        try {
            open(r); member(r,u); require(r.host == null || !r.host.id().equals(u.id()), "USE_HOST_DISCONNECT");
            r.members.remove(u.id()); r.lastActivity = clock.instant();
            // Submission and voting history are intentionally retained.
        } finally { r.lock.unlock(); }
        publish.accept(r);
    }
    /** Explicit provisional policy: empty=zero members and no queued/current song. */
    public boolean expire(Room r) {
        boolean changed = false;
        r.lock.lock();
        try {
            if (!r.active) return false;
            Instant now = clock.instant();
            boolean noHost = r.paused && r.hostLostAt != null && !now.isBefore(r.hostLostAt.plusSeconds(600));
            boolean idle12h = !now.isBefore(r.lastActivity.plusSeconds(43200));
            boolean empty30m = r.members.isEmpty() && r.current == null
                && r.entries.stream().noneMatch(e -> e.status == Status.QUEUED)
                && !now.isBefore(r.lastActivity.plusSeconds(1800));
            if (noHost || idle12h || empty30m) { r.active = false; changed = true; }
        } finally { r.lock.unlock(); }
        if (changed) publish.accept(r);
        return changed;
    }
}
