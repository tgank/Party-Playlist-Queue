package party.host;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import party.model.PlaybackStatus;
import party.model.RoomStatus;
import party.spotify.FakeSpotifyHttp;
import party.spotify.SpotifyClient;
import party.spotify.SpotifyConfig;
import party.spotify.SpotifyHttp;
import party.spotify.SpotifyPlaybackGateway;
import party.spotify.SpotifyTokenStore;
import party.spotify.SpotifyTokens;

/**
 * PROPOSED joint test (Leen + Tali). Runs Leen's real HostService with Tali's
 * real SpotifyPlaybackGateway/SpotifyClient. Only Spotify's servers are faked
 * (FakeSpotifyHttp), and the database is Leen's in-memory FakeStore from HostServiceTest.
 *
 * Belongs in src/test/java/party/host/ once Leen agrees.
 */
class HostServiceSpotifyGatewayTest {

    static final int ROOM = 1, HOST = 10, MEMBER = 20, NO_SPOTIFY = 30;
    static final String API = "https://api.spotify.com/v1";

    HostServiceTest.FakeStore db;
    HostServiceTest.Locks locks;
    HostServiceTest.Events events;
    FakeSpotifyHttp spotifyServer;
    Map<Integer, SpotifyTokens> tokens;
    HostService service;

    /** Real songs table URIs have 22-character track IDs; Leen's fake uses "spotify:track:<queueId>". */
    static String uri(int queueId) {
        return "spotify:track:" + String.valueOf((char) ('A' + queueId)).repeat(22);
    }

    @BeforeEach
    void setUp() {
        db = new HostServiceTest.FakeStore();
        locks = new HostServiceTest.Locks();
        events = new HostServiceTest.Events(locks);
        spotifyServer = new FakeSpotifyHttp();
        Clock clock = Clock.fixed(Instant.parse("2026-11-29T20:00:00Z"), ZoneOffset.UTC);

        tokens = new ConcurrentHashMap<>();
        tokens.put(HOST, new SpotifyTokens("host-token", "r1", clock.instant().plusSeconds(1800)));
        tokens.put(MEMBER, new SpotifyTokens("member-token", "r2", clock.instant().plusSeconds(1800)));
        SpotifyTokenStore tokenStore = new SpotifyTokenStore() {
            public SpotifyTokens load(int userId) { return tokens.get(userId); }
            public void save(int userId, SpotifyTokens t) { tokens.put(userId, t); }
            public void clear(int userId) { tokens.remove(userId); }
        };
        SpotifyClient client = new SpotifyClient(
            new SpotifyConfig("id", "secret", "http://127.0.0.1:8080/PartyPlaylistQueue/api/spotify/callback"),
            tokenStore, spotifyServer, clock);

        // Same FakeStore, but with realistic 22-character Spotify URIs.
        HostStore store = (HostStore) Proxy.newProxyInstance(HostStore.class.getClassLoader(),
            new Class<?>[]{HostStore.class}, (proxy, method, args) -> {
                if (method.getName().equals("findSpotifyUri")) return uri((Integer) args[1]);
                try { return method.invoke(db, args); }
                catch (InvocationTargetException e) { throw e.getCause(); }
            });

        service = new HostService(store, db, locks, new SpotifyPlaybackGateway(client),
            db::nextQueued, events, clock);
    }

    @Test
    @DisplayName("WB30 end-to-end: skip marks A SKIPPED, B PLAYING, and Spotify plays B on the host's account")
    void skipPlaysNextOnHostAccount() {
        spotifyServer.on("PUT", API + "/me/player/play", new SpotifyHttp.Response(204, ""));
        service.skip(ROOM, HOST, 1);

        assertEquals(PlaybackStatus.SKIPPED, db.status(1));
        assertEquals(PlaybackStatus.PLAYING, db.status(2));
        FakeSpotifyHttp.Call call = spotifyServer.lastCallTo("PUT", API + "/me/player/play");
        assertEquals("host-token", call.bearerToken());
        assertTrue(call.body.contains(uri(2).substring("spotify:track:".length())));
    }

    @Test
    @DisplayName("WB34 end-to-end: Spotify has no device -> 502, database rolled back, no event, lock released")
    void spotifyFailureRollsBack() {
        spotifyServer.on("PUT", API + "/me/player/play",
            new SpotifyHttp.Response(404, "{\"error\":{\"status\":404,\"message\":\"No active device found\",\"reason\":\"NO_ACTIVE_DEVICE\"}}"));
        spotifyServer.on("GET", API + "/me/player/devices", new SpotifyHttp.Response(200, "{\"devices\":[]}"));

        HostException e = assertThrows(HostException.class, () -> service.skip(ROOM, HOST, 1));

        assertEquals(502, e.getStatus());
        assertEquals(PlaybackStatus.PLAYING, db.status(1));
        assertEquals(PlaybackStatus.QUEUED, db.status(2));
        assertTrue(events.list.isEmpty());
        assertFalse(locks.lockFor(ROOM).isLocked());
    }

    @Test
    @DisplayName("BB31 end-to-end: pause then resume reach Spotify once each")
    void pauseResume() {
        spotifyServer.on("PUT", API + "/me/player/pause", new SpotifyHttp.Response(204, ""));
        spotifyServer.on("PUT", API + "/me/player/play", new SpotifyHttp.Response(204, ""));
        service.pause(ROOM, HOST);
        service.resume(ROOM, HOST);
        assertEquals(1, spotifyServer.callsTo("PUT", API + "/me/player/pause"));
        assertEquals(1, spotifyServer.callsTo("PUT", API + "/me/player/play"));
    }

    @Test
    @DisplayName("BB38/WB25 end-to-end: backup with Spotify takes over and music moves to THEIR account")
    void backupTakeoverUsesBackupToken() {
        spotifyServer.on("PUT", API + "/me/player/pause", new SpotifyHttp.Response(204, ""));
        spotifyServer.on("PUT", API + "/me/player/play", new SpotifyHttp.Response(204, ""));
        service.designateBackup(ROOM, HOST, MEMBER);
        service.handleHostDisconnect(ROOM, HOST);

        assertEquals(MEMBER, db.room.getHostUserId());
        assertEquals("member-token", spotifyServer.lastCallTo("PUT", API + "/me/player/play").bearerToken());
        assertEquals("host-token", spotifyServer.lastCallTo("PUT", API + "/me/player/pause").bearerToken(),
            "old host's Spotify was paused");
    }

    @Test
    @DisplayName("BB37/WB49 end-to-end: member without Spotify tokens can't be backup (409)")
    void backupWithoutTokensRejected() {
        HostException e = assertThrows(HostException.class, () -> service.designateBackup(ROOM, HOST, NO_SPOTIFY));
        assertEquals(409, e.getStatus());
        assertEquals(0, spotifyServer.calls().size(), "eligibility check never hit Spotify");
    }

    @Test
    @DisplayName("WB29 end-to-end: Become Host without Spotify -> 403 SPOTIFY_REQUIRED; room stays paused")
    void claimWithoutTokensRejected() {
        spotifyServer.on("PUT", API + "/me/player/pause", new SpotifyHttp.Response(204, ""));
        service.handleHostDisconnect(ROOM, HOST);
        HostException e = assertThrows(HostException.class, () -> service.claimHost(ROOM, NO_SPOTIFY));
        assertEquals("SPOTIFY_REQUIRED", e.getCode());
        assertEquals(RoomStatus.PAUSED_NO_HOST, db.room.getStatus());
    }

    @Test
    @DisplayName("WB41 end-to-end: member with Spotify claims the paused room and the current song restarts for them")
    void claimMovesMusic() {
        spotifyServer.on("PUT", API + "/me/player/pause", new SpotifyHttp.Response(204, ""));
        spotifyServer.on("PUT", API + "/me/player/play", new SpotifyHttp.Response(204, ""));
        service.handleHostDisconnect(ROOM, HOST);
        service.claimHost(ROOM, MEMBER);

        assertEquals(MEMBER, db.room.getHostUserId());
        assertEquals("member-token", spotifyServer.lastCallTo("PUT", API + "/me/player/play").bearerToken());
        assertTrue(events.names().containsAll(List.of("roomPaused", "hostChanged")));
    }
}
