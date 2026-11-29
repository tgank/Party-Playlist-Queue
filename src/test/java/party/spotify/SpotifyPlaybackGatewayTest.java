package party.spotify;

import static org.junit.jupiter.api.Assertions.*;
import static party.spotify.TestSupport.*;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import party.host.PlaybackException;

/** SpotifyPlaybackGateway implements Leen's party.host.PlaybackGateway. */
class SpotifyPlaybackGatewayTest {

    private InMemoryTokenStore store;
    private FakeSpotifyHttp http;
    private SpotifyPlaybackGateway gateway;

    @BeforeEach
    void setUp() {
        store = new InMemoryTokenStore();
        http = new FakeSpotifyHttp();
        MutableClock clock = new MutableClock(Instant.parse("2026-12-01T20:00:00Z"));
        store.tokens.put(HOST, new SpotifyTokens("host-access", "r", clock.instant().plusSeconds(1800)));
        gateway = new SpotifyPlaybackGateway(new SpotifyClient(config(), store, http, clock));
    }

    @Test
    @DisplayName("BB37/WB49: isEligibleHost is true only for users with Spotify connected")
    void eligibility() throws Exception {
        assertTrue(gateway.isEligibleHost(HOST));
        assertFalse(gateway.isEligibleHost(OTHER_HOST));
    }

    @Test
    @DisplayName("isEligibleHost never calls Spotify (Leen calls it inside the room lock)")
    void eligibility_noNetwork() throws Exception {
        gateway.isEligibleHost(HOST);
        gateway.isEligibleHost(OTHER_HOST);
        assertEquals(0, http.calls().size());
    }

    @Test
    @DisplayName("Database failure during the eligibility check -> PlaybackException (Leen treats it as not eligible)")
    void eligibility_storeFailure() {
        SpotifyTokenStore broken = new SpotifyTokenStore() {
            public SpotifyTokens load(int userId) { throw new SpotifyStoreException("db down", null); }
            public void save(int userId, SpotifyTokens t) { }
            public void clear(int userId) { }
        };
        SpotifyPlaybackGateway g = new SpotifyPlaybackGateway(
            new SpotifyClient(config(), broken, http, new MutableClock(Instant.now())));
        assertThrows(PlaybackException.class, () -> g.isEligibleHost(HOST));
    }

    @Test
    @DisplayName("BB30/WB30: play() starts that track with the given host's token")
    void play_delegates() throws Exception {
        http.on("PUT", API + "/me/player/play", noContent());
        gateway.play(HOST, "spotify:track:" + id("B"));
        FakeSpotifyHttp.Call c = http.lastCallTo("PUT", API + "/me/player/play");
        assertTrue(c.body.contains(id("B")));
        assertEquals("host-access", c.bearerToken());
    }

    @Test
    @DisplayName("BB31: pause() and resume() each make one Spotify call")
    void pauseResume_delegate() throws Exception {
        http.on("PUT", API + "/me/player/pause", noContent());
        http.on("PUT", API + "/me/player/play", noContent());
        gateway.pause(HOST);
        gateway.resume(HOST);
        assertEquals(1, http.callsTo("PUT", API + "/me/player/pause"));
        assertEquals(1, http.callsTo("PUT", API + "/me/player/play"));
    }

    @Test
    @DisplayName("WB34: Spotify failure -> PlaybackException with a safe message and the real reason as cause")
    void failure_wrapped() {
        http.on("PUT", API + "/me/player/play", spotifyError(404, "No active device found", "NO_ACTIVE_DEVICE"));
        http.on("GET", API + "/me/player/devices", ok("{\"devices\":[]}"));

        PlaybackException e = assertThrows(PlaybackException.class,
            () -> gateway.play(HOST, "spotify:track:" + id("B")));

        assertTrue(e.getMessage().startsWith("Open Spotify"));
        assertFalse(e.getMessage().contains("host-access"));
        assertEquals(SpotifyException.Reason.NO_ACTIVE_DEVICE, ((SpotifyException) e.getCause()).getReason());
    }

    @Test
    @DisplayName("Host without Spotify connected -> PlaybackException, not a crash")
    void notConnected_wrapped() {
        assertThrows(PlaybackException.class, () -> gateway.pause(OTHER_HOST));
    }
}
