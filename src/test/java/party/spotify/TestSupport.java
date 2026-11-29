package party.spotify;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Shared test helpers: in-memory token store, a clock tests can move, canned JSON. */
final class TestSupport {

    private TestSupport() { }

    static final String API = SpotifyClient.API_URL;
    static final String TOKEN_URL = SpotifyClient.ACCOUNTS_URL + "/api/token";

    static final int HOST = 1;
    static final int OTHER_HOST = 2;

    static SpotifyConfig config() {
        return new SpotifyConfig("test-client-id", "test-client-secret",
            "http://127.0.0.1:8080/PartyPlaylistQueue/api/spotify/callback");
    }

    /** Stores tokens in a map instead of MySQL. Counts saves so tests can check them. */
    static final class InMemoryTokenStore implements SpotifyTokenStore {
        final Map<Integer, SpotifyTokens> tokens = new ConcurrentHashMap<>();
        volatile int saves = 0;
        public SpotifyTokens load(int userId) { return tokens.get(userId); }
        public synchronized void save(int userId, SpotifyTokens t) { tokens.put(userId, t); saves++; }
        public void clear(int userId) { tokens.remove(userId); }
    }

    /** A clock that only moves when the test says so. */
    static final class MutableClock extends Clock {
        private volatile Instant now;
        MutableClock(Instant start) { this.now = start; }
        void advanceSeconds(long s) { now = now.plusSeconds(s); }
        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
    }

    static SpotifyHttp.Response ok(String json) { return new SpotifyHttp.Response(200, json); }
    static SpotifyHttp.Response noContent() { return new SpotifyHttp.Response(204, ""); }
    static SpotifyHttp.Response status(int s, String json) { return new SpotifyHttp.Response(s, json); }

    static SpotifyHttp.Response spotifyError(int status, String message, String reason) {
        return new SpotifyHttp.Response(status,
            "{\"error\":{\"status\":" + status + ",\"message\":\"" + message + "\""
            + (reason == null ? "" : ",\"reason\":\"" + reason + "\"") + "}}");
    }

    static String tokenJson(String access, String refreshOrNull) {
        return "{\"access_token\":\"" + access + "\",\"token_type\":\"Bearer\",\"expires_in\":3600"
            + (refreshOrNull == null ? "" : ",\"refresh_token\":\"" + refreshOrNull + "\"") + "}";
    }

    static String trackJson(String id, String name, String artist, int durationMs) {
        return "{\"id\":\"" + id + "\",\"uri\":\"spotify:track:" + id + "\",\"name\":\"" + name + "\","
            + "\"duration_ms\":" + durationMs + ","
            + "\"artists\":[{\"name\":\"" + artist + "\"}],"
            + "\"album\":{\"images\":["
            + "{\"url\":\"https://i.scdn.co/640/" + id + "\",\"width\":640,\"height\":640},"
            + "{\"url\":\"https://i.scdn.co/300/" + id + "\",\"width\":300,\"height\":300},"
            + "{\"url\":\"https://i.scdn.co/64/" + id + "\",\"width\":64,\"height\":64}]}}";
    }

    static String searchJson(String... tracks) {
        return "{\"tracks\":{\"items\":[" + String.join(",", tracks) + "]}}";
    }

    /** 22-char track ID built from a short seed, e.g. id("A") -> "AAAAAAAAAAAAAAAAAAAAAA". */
    static String id(String seed) {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 22) sb.append(seed);
        return sb.substring(0, 22);
    }

    static Map<String, String> map(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }
}
