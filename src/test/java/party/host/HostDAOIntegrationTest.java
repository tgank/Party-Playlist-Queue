package party.host;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import party.db.DBConnection;

/**
 * Runs HostService + HostDAO against a real, EMPTY test database loaded with database/schema.sql.
 * Skipped unless HOST_DAO_TEST_URL is set. This test DELETES all rows, so never point it at real data.
 *
 *   HOST_DAO_TEST_URL=jdbc:mysql://127.0.0.1:3306/PartyMusicQueue \
 *   HOST_DAO_TEST_USER=partyqueue_app HOST_DAO_TEST_PASSWORD=... mvn test -Dtest=HostDAOIntegrationTest
 */
@EnabledIfEnvironmentVariable(named = "HOST_DAO_TEST_URL", matches = ".+")
class HostDAOIntegrationTest {

    static final int ROOM = 1, HOST = 10, MEMBER = 20, OTHER = 30;
    static final String URL = System.getenv("HOST_DAO_TEST_URL");
    static final String USER = System.getenv().getOrDefault("HOST_DAO_TEST_USER", "partyqueue_app");
    static final String PASSWORD = System.getenv().getOrDefault("HOST_DAO_TEST_PASSWORD", "");

    HostServiceTest.FakeSpotify spotify;
    HostServiceTest.Events events;
    HostService service;

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(URL, USER, PASSWORD);
    }

    /** Same commit/rollback behavior as DBConnection.inTransaction, without Tomcat's pool. */
    static final TransactionRunner TX = new TransactionRunner() {
        @Override
        public <T> T run(DBConnection.TransactionWork<T> work) throws SQLException {
            try (Connection c = connect()) {
                c.setAutoCommit(false);
                try {
                    T result = work.execute(c);
                    c.commit();
                    return result;
                } catch (SQLException | RuntimeException e) {
                    c.rollback();
                    throw e;
                }
            }
        }
    };

    @BeforeEach
    void seed() throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String table : List.of("votes", "user_stats", "queue_entries", "songs",
                    "room_memberships", "rooms", "guest_sessions", "users")) {
                s.executeUpdate("DELETE FROM " + table);
            }
            String hash = "x".repeat(60);
            for (int id : new int[]{HOST, MEMBER, OTHER}) {
                s.executeUpdate("INSERT INTO users (user_id, username, password_hash) VALUES ("
                    + id + ", 'user" + id + "', '" + hash + "')");
            }
            s.executeUpdate("INSERT INTO guest_sessions (guest_id, display_name) VALUES ('guest-1', 'Sam')");
            s.executeUpdate("INSERT INTO rooms (room_id, room_code, host_user_id) VALUES (1, 'AB12cd', 10)");
            s.executeUpdate("INSERT INTO room_memberships (membership_id, room_id, user_id) VALUES "
                + "(100, 1, 10), (200, 1, 20), (300, 1, 30)");
            s.executeUpdate("INSERT INTO room_memberships (membership_id, room_id, guest_id) VALUES (400, 1, 'guest-1')");
            for (int id = 1; id <= 3; id++) {
                s.executeUpdate("INSERT INTO songs (song_id, spotify_uri, title, artist, duration_ms) VALUES ("
                    + id + ", 'spotify:track:" + id + "', 'Song " + id + "', 'Artist', 200000)");
            }
            s.executeUpdate("INSERT INTO queue_entries (queue_id, room_id, song_id, added_by_user_id, playback_status) "
                + "VALUES (1, 1, 1, 20, 'PLAYING'), (2, 1, 2, 30, 'QUEUED')");
            s.executeUpdate("INSERT INTO queue_entries (queue_id, room_id, song_id, added_by_guest_id) "
                + "VALUES (3, 1, 3, 'guest-1')");
        }
        HostServiceTest.Locks locks = new HostServiceTest.Locks();
        spotify = new HostServiceTest.FakeSpotify();
        spotify.eligible.addAll(List.of(HOST, MEMBER, OTHER));
        events = new HostServiceTest.Events(locks);
        NextSongPicker lowestQueued = (c, room, now) -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT queue_id FROM queue_entries WHERE room_id = ? AND playback_status = 'QUEUED' "
                    + "ORDER BY queue_id LIMIT 1")) {
                ps.setInt(1, room.getRoomId());
                try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : null; }
            }
        };
        service = new HostService(new HostDAO(), TX, locks, spotify, lowestQueued, events, Clock.systemUTC());
    }

    static String query(String sql) throws SQLException {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    static String status(int queueId) throws SQLException {
        return query("SELECT playback_status FROM queue_entries WHERE queue_id = " + queueId);
    }

    @Test
    void skipUpdatesRealRows() throws SQLException {
        service.skip(ROOM, HOST, 1);
        assertEquals("SKIPPED", status(1));
        assertEquals("PLAYING", status(2));
        assertNotNull(query("SELECT playback_ended_at FROM queue_entries WHERE queue_id = 1"));
        assertEquals("1", query("SELECT state_version FROM rooms WHERE room_id = 1"));
    }

    @Test
    void spotifyFailureRollsBackRealRows() throws SQLException {
        spotify.failPlay = true;
        assertThrows(HostException.class, () -> service.skip(ROOM, HOST, 1));
        assertEquals("PLAYING", status(1));
        assertEquals("QUEUED", status(2));
        assertEquals("0", query("SELECT state_version FROM rooms WHERE room_id = 1"));
    }

    @Test
    void pauseAndClaimSatisfyRoomCheckConstraint() throws SQLException {
        service.handleHostDisconnect(ROOM, HOST);
        assertEquals("PAUSED_NO_HOST", query("SELECT status FROM rooms WHERE room_id = 1"));
        assertNull(query("SELECT host_user_id FROM rooms WHERE room_id = 1"));
        assertNotNull(query("SELECT paused_at FROM rooms WHERE room_id = 1"));

        service.claimHost(ROOM, MEMBER);
        assertEquals("ACTIVE", query("SELECT status FROM rooms WHERE room_id = 1"));
        assertEquals("20", query("SELECT host_user_id FROM rooms WHERE room_id = 1"));
        assertNull(query("SELECT paused_at FROM rooms WHERE room_id = 1"));
    }

    @Test
    void backupTakeoverWithRealRows() throws SQLException {
        service.designateBackup(ROOM, HOST, MEMBER);
        assertEquals("20", query("SELECT backup_host_user_id FROM rooms WHERE room_id = 1"));
        service.handleHostDisconnect(ROOM, HOST);
        assertEquals("20", query("SELECT host_user_id FROM rooms WHERE room_id = 1"));
        assertNull(query("SELECT backup_host_user_id FROM rooms WHERE room_id = 1"));
    }

    @Test
    void moderationWithRealRows() throws SQLException {
        service.removeSong(ROOM, HOST, 2);
        assertEquals("REMOVED", status(2));
        service.removeMember(ROOM, HOST, 400);
        assertNotNull(query("SELECT left_at FROM room_memberships WHERE membership_id = 400"));
        assertEquals("QUEUED", status(3), "guest's song stays");
        service.setMaxWait(ROOM, HOST, 12);
        assertEquals("12", query("SELECT max_wait_time_minutes FROM rooms WHERE room_id = 1"));
    }

    @Test
    void concurrentClaimsWithRealDatabase() throws Exception {
        service.handleHostDisconnect(ROOM, HOST);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();
        for (int user : new int[]{MEMBER, OTHER}) {
            futures.add(pool.submit(() -> {
                start.await();
                try { service.claimHost(ROOM, user); return "won"; }
                catch (HostException e) { return e.getCode(); }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> f : futures) outcomes.add(f.get(10, TimeUnit.SECONDS));
        pool.shutdownNow();
        Collections.sort(outcomes);
        assertEquals(List.of("ALREADY_HOSTED", "won"), outcomes);
        assertEquals("ACTIVE", query("SELECT status FROM rooms WHERE room_id = 1"));
    }
}
