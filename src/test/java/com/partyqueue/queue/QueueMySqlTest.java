package com.partyqueue.queue;

import java.io.PrintWriter;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import javax.sql.DataSource;

/** Run only against disposable queue_engine_test with the team's Week 4 schema loaded.
 * Requires Connector/J at runtime. Does not create/drop tables or touch any other database.
 */
public final class QueueMySqlTest {
    private static int checks;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }
    @FunctionalInterface interface Action { void run() throws Exception; }
    private static void expect(String code, Action action) throws Exception {
        try { action.run(); throw new AssertionError("Expected " + code); }
        catch (QueueService.QueueException e) { check(e.code.equals(code), "Unexpected error " + e.code); }
    }
    private static int insert(Connection c, String sql, Object... values) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < values.length; i++) p.setObject(i + 1, values[i]);
            p.executeUpdate();
            try (ResultSet r = p.getGeneratedKeys()) { return r.next() ? r.getInt(1) : 0; }
        }
    }
    private static int votes(QueueService service, int room, int entry, Participant actor) throws SQLException {
        return service.getQueue(room, actor).queue().stream().filter(e -> e.queueId() == entry)
                .findFirst().orElseThrow().voteCount();
    }
    public static void main(String[] args) throws Exception {
        String url = System.getenv().getOrDefault("QUEUE_TEST_DB_URL",
                "jdbc:mysql://127.0.0.1:3306/queue_engine_test?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
        String user = Objects.requireNonNull(System.getenv("QUEUE_TEST_DB_USER"), "Set QUEUE_TEST_DB_USER");
        String password = Objects.requireNonNull(System.getenv("QUEUE_TEST_DB_PASSWORD"), "Set QUEUE_TEST_DB_PASSWORD");
        DataSource ds = new DriverDataSource(url, user, password);
        try (Connection c = ds.getConnection()) {
            if (!"queue_engine_test".equals(c.getCatalog())) throw new IllegalStateException("Use only queue_engine_test");
        }
        List<Integer> users = new ArrayList<>();
        List<Integer> songs = new ArrayList<>();
        List<Integer> rooms = new ArrayList<>();
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String guestId = "queue-test-" + suffix;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        QueueService service = new QueueService(new QueueDAO(ds), ignored -> { });
        try (Connection c = ds.getConnection()) {
            for (int i = 0; i < 3; i++) users.add(insert(c,
                    "INSERT INTO users(username,password_hash) VALUES (?,?)", "qt_" + i + suffix, "x".repeat(60)));
            insert(c, "INSERT INTO guest_sessions(guest_id,display_name) VALUES (?,?)", guestId, "Test Guest");
            for (int i = 0; i < 2; i++) songs.add(insert(c,
                    "INSERT INTO songs(spotify_uri,title,artist,duration_ms) VALUES (?,?,?,?)",
                    "spotify:track:test" + i + suffix, "Test Song " + i, "Test Artist", 180000));
            for (int i = 0; i < 2; i++) rooms.add(insert(c,
                    "INSERT INTO rooms(room_code,host_user_id) VALUES (?,?)", (i + suffix).substring(0, 6), users.get(0)));
            int room = rooms.get(0);
            for (int i = 0; i < 2; i++) insert(c,
                    "INSERT INTO room_memberships(room_id,user_id) VALUES (?,?)", room, users.get(i));
            insert(c, "INSERT INTO room_memberships(room_id,guest_id) VALUES (?,?)", room, guestId);
            insert(c, "INSERT INTO room_memberships(room_id,user_id) VALUES (?,?)", rooms.get(1), users.get(0));
            Participant alice = Participant.user(users.get(0));
            Participant bob = Participant.user(users.get(1));
            Participant guest = Participant.guest(guestId);
            Participant outsider = Participant.user(users.get(2));
            int first = service.addSong(room, songs.get(0), alice).queueId();
            check(votes(service, room, first, alice) == 0, "New entries start with zero votes");
            expect("SELF_VOTE", () -> service.toggleVote(room, first, alice));
            expect("SELF_VOTE", () -> service.addSong(room, songs.get(0), alice));
            check(service.addSong(room, songs.get(0), bob).outcome().equals("DUPLICATE_UPVOTED"), "Duplicate adds vote");
            check(service.addSong(room, songs.get(0), bob).outcome().equals("ALREADY_UPVOTED"), "Duplicate does not toggle off");
            check(votes(service, room, first, bob) == 1, "One vote only");
            service.setVote(room, first, bob, false);
            service.setVote(room, first, bob, false);
            check(votes(service, room, first, bob) == 0, "Repeated desired false is idempotent");
            service.setVote(room, first, guest, true);
            service.setVote(room, first, guest, true);
            check(votes(service, room, first, alice) == 1, "Guests can vote exactly once");
            check(!service.getQueue(room, alice).queue().get(0).upvoted(), "Viewer state is personal");
            check(service.getQueue(room, guest).queue().get(0).upvoted(), "Guest sees own vote");
            expect("NOT_MEMBER", () -> service.addSong(room, songs.get(0), outsider));
            expect("LOGIN_REQUIRED", () -> service.getQueue(room, null));
            expect("ENTRY_NOT_FOUND", () -> service.setVote(rooms.get(1), first, alice, true));

            // Two simultaneous different submitters: one entry and one duplicate-as-vote.
            CountDownLatch start = new CountDownLatch(1);
            Future<QueueService.Result> a = pool.submit(() -> { start.await(); return service.addSong(room, songs.get(1), alice); });
            Future<QueueService.Result> b = pool.submit(() -> { start.await(); return service.addSong(room, songs.get(1), bob); });
            start.countDown();
            QueueService.Result ar = a.get(10, TimeUnit.SECONDS), br = b.get(10, TimeUnit.SECONDS);
            check(ar.queueId() == br.queueId(), "Concurrent duplicates share one entry");
            check(Set.of(ar.outcome(), br.outcome()).equals(Set.of("ADDED", "DUPLICATE_UPVOTED")), "Concurrent add outcomes");
            check(votes(service, room, ar.queueId(), guest) == 1, "Concurrent duplicate creates one vote");

            List<Future<?>> toggles = new ArrayList<>();
            for (int i = 0; i < 10; i++) toggles.add(pool.submit(() -> { service.toggleVote(room, first, bob); return null; }));
            for (Future<?> future : toggles) future.get(10, TimeUnit.SECONDS);
            check(votes(service, room, first, bob) == 1, "Ten concurrent toggles cancel; guest vote remains");
            int second = ar.queueId();
            expect("NOT_HOST", () -> service.moveSong(room, bob, second, first, true));
            expect("NOT_HOST", () -> service.resetOrder(room, guest));
            check(service.moveSong(room, alice, second, first, true).queue().get(0).queueId() == second,
                    "The host can move a song before another");
            service.setVote(room, first, bob, true);
            check(service.getQueue(room, guest).queue().get(0).queueId() == second,
                    "Everyone sees the host order even after more votes");
            insert(c, "UPDATE queue_entries SET added_at=UTC_TIMESTAMP(3)-INTERVAL 30 MINUTE WHERE queue_id=?", first);
            check(service.getQueue(room, guest).queue().get(0).queueId() == first,
                    "Maximum wait still takes precedence");
            expect("MAX_WAIT_PRIORITY", () -> service.moveSong(room, alice, second, first, true));
            check(service.resetOrder(room, alice).queue().stream().noneMatch(QueueService.EntryView::hostOrdered),
                    "The host can restore automatic ranking");
            insert(c, "UPDATE queue_entries SET playback_status='PLAYING' WHERE queue_id=?", first);
            expect("NOT_QUEUED", () -> service.moveSong(room, alice, second, first, true));
            expect("NOT_QUEUED", () -> service.setVote(room, first, bob, true));
            check(service.getQueue(room, alice).queue().size() == 1, "Playing entry excluded");
            insert(c, "UPDATE rooms SET is_active=FALSE,status='CLOSED',closed_at=UTC_TIMESTAMP(3) WHERE room_id=?", room);
            expect("ROOM_CLOSED", () -> service.addSong(room, songs.get(0), bob));
            System.out.println("PASS: " + checks + " MySQL queue checks, including concurrent requests");
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(15, TimeUnit.SECONDS);
            try (Connection c = ds.getConnection()) {
                // Remove room -> cascading entries/votes/memberships before participants.
                for (int room : rooms) insert(c, "DELETE FROM rooms WHERE room_id=?", room);
                for (int song : songs) insert(c, "DELETE FROM songs WHERE song_id=?", song);
                insert(c, "DELETE FROM guest_sessions WHERE guest_id=?", guestId);
                for (int id : users) insert(c, "DELETE FROM users WHERE user_id=?", id);
            }
        }
    }

    private record DriverDataSource(String url, String user, String password) implements DataSource {
        @Override public Connection getConnection() throws SQLException { return DriverManager.getConnection(url, user, password); }
        @Override public Connection getConnection(String u, String p) throws SQLException { return DriverManager.getConnection(url, u, p); }
        @Override public PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(PrintWriter out) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public Logger getParentLogger() { return Logger.getGlobal(); }
        @Override public <T> T unwrap(Class<T> type) throws SQLException { throw new SQLException("Not a wrapper"); }
        @Override public boolean isWrapperFor(Class<?> type) { return false; }
    }
}
