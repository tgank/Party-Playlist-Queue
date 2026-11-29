package party.spotify;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Everything the app does with Spotify goes through this class.
 *
 * Method names follow the class diagram (Detailed Design 3.5):
 *   authorize(), exchangeCode(), refresh(), search(), getPlayback(), play(), pause(), skip()
 * plus resume(), getTrack(), isConnected(), getValidAccessToken().
 *
 * Every playback/search method takes the HOST's userId. The client looks up
 * that user's tokens, refreshes them if needed, and calls Spotify with them.
 * So when the host changes (backup takeover, Become Host), callers just pass
 * the new host's userId and playback automatically uses the new account
 * (Tech Spec: "switches playback to the new host's Spotify tokens").
 *
 * Thread safety: one shared instance serves every Tomcat thread. The only
 * shared mutable state is the per-user refresh lock map, so two threads
 * that both see an expired token refresh it exactly once (RG06, P05).
 */
public class SpotifyClient {

    static final String ACCOUNTS_URL = "https://accounts.spotify.com";
    static final String API_URL = "https://api.spotify.com/v1";

    /** Permissions we ask the user for on Spotify's consent page. */
    static final String SCOPES =
        "user-read-playback-state user-modify-playback-state user-read-currently-playing";

    /** Spotify's development-mode maximum (Feb 2026 change); also Black Box test 18. */
    static final int SEARCH_LIMIT = 10;

    /** Refresh a little early so a token never expires mid-request. */
    static final long REFRESH_EARLY_SECONDS = 60;

    private static final Pattern TRACK_ID = Pattern.compile("[A-Za-z0-9]{22}");

    // ---------------------------------------------------------------- shared instance

    private static volatile SpotifyClient instance;

    /** The app-wide client. Teammates call SpotifyClient.getInstance().pause(hostUserId) etc. */
    public static SpotifyClient getInstance() {
        SpotifyClient c = instance;
        if (c == null) {
            synchronized (SpotifyClient.class) {
                c = instance;
                if (c == null) {
                    c = new SpotifyClient(SpotifyConfig.load(), new JdbcSpotifyTokenStore(),
                                          new JavaSpotifyHttp(), Clock.systemUTC());
                    instance = c;
                }
            }
        }
        return c;
    }

    /** For JUnit tests in any section: swap in a client built on fakes. Pass null to reset. */
    public static void setInstanceForTesting(SpotifyClient testClient) {
        instance = testClient;
    }

    // ---------------------------------------------------------------- fields

    private final SpotifyConfig config;
    private final SpotifyTokenStore store;
    private final SpotifyHttp http;
    private final Clock clock;
    private final ConcurrentHashMap<Integer, ReentrantLock> refreshLocks = new ConcurrentHashMap<>();

    public SpotifyClient(SpotifyConfig config, SpotifyTokenStore store, SpotifyHttp http, Clock clock) {
        this.config = config;
        this.store = store;
        this.http = http;
        this.clock = clock;
    }

    // ================================================================ OAuth (used by SpotifyAuthServlet)

    /**
     * Builds the Spotify consent-page URL. The servlet redirects the browser here.
     * @param state random one-time value saved in the HttpSession (CSRF protection)
     */
    public String authorize(String state) {
        return ACCOUNTS_URL + "/authorize"
            + "?response_type=code"
            + "&client_id=" + enc(config.getClientId())
            + "&scope=" + enc(SCOPES)
            + "&redirect_uri=" + enc(config.getRedirectUri())
            + "&state=" + enc(state)
            + "&show_dialog=true";  // lets people switch accounts on a shared laptop
    }

    /** Trades the one-time ?code= from the callback for access + refresh tokens. */
    public SpotifyTokens exchangeCode(String code) throws SpotifyException {
        String form = "grant_type=authorization_code"
            + "&code=" + enc(code)
            + "&redirect_uri=" + enc(config.getRedirectUri());
        SpotifyHttp.Response res = tokenRequest(form);
        if (res.status != 200) {
            // A bad/expired code is the browser's fault, not Spotify's: treat as a failed connect.
            throw statusToException(res, false);
        }
        return parseTokenResponse(res.body, null);
    }

    /**
     * Calls GET /me with a brand-new access token. Spotify answers 403 when the
     * account isn't on the Developer Dashboard's User Management list, which is
     * how we detect "This Spotify account isn't authorized for this app" (BB 11).
     * @return the Spotify user ID
     */
    public String fetchSpotifyUserId(String accessToken) throws SpotifyException {
        SpotifyHttp.Response res = send("GET", API_URL + "/me", accessToken, null);
        if (res.status == 403) throw new SpotifyException(SpotifyException.Reason.ACCOUNT_NOT_AUTHORIZED);
        if (res.status != 200) throw statusToException(res, false);
        return getString(JsonParser.parseString(res.body).getAsJsonObject(), "id");
    }

    public void saveTokens(int userId, SpotifyTokens tokens) {
        store.save(userId, tokens);
    }

    /** True if the user has Spotify tokens saved. Use for backup-host eligibility and /api/me. */
    public boolean isConnected(int userId) {
        return store.load(userId) != null;
    }

    /** Forgets the user's tokens (e.g. a "Disconnect Spotify" button). */
    public void disconnect(int userId) {
        store.clear(userId);
    }

    // ================================================================ tokens

    /**
     * Returns an access token that is good for at least another minute,
     * refreshing it first if needed. Refreshes at most once even if many
     * threads ask at the same moment.
     */
    public String getValidAccessToken(int userId) throws SpotifyException {
        SpotifyTokens tokens = store.load(userId);
        if (tokens == null) throw new SpotifyException(SpotifyException.Reason.NOT_CONNECTED);
        if (!tokens.expiresWithin(clock.instant(), REFRESH_EARLY_SECONDS)) {
            return tokens.getAccessToken();  // fast path, no lock
        }
        return refreshIfStill(userId, tokens.getAccessToken(), true);
    }

    /** Forces a refresh right now and returns the new access token. */
    public String refresh(int userId) throws SpotifyException {
        SpotifyTokens tokens = store.load(userId);
        if (tokens == null) throw new SpotifyException(SpotifyException.Reason.NOT_CONNECTED);
        return refreshIfStill(userId, tokens.getAccessToken(), false);
    }

    /**
     * Refreshes the user's token, but only if nobody else already did.
     * @param staleAccessToken the token the caller thinks is bad
     * @param onlyIfExpiring   true = skip refresh if the stored token is no longer expiring
     */
    private String refreshIfStill(int userId, String staleAccessToken, boolean onlyIfExpiring)
            throws SpotifyException {
        ReentrantLock lock = refreshLocks.computeIfAbsent(userId, id -> new ReentrantLock());
        lock.lock();
        try {
            // Re-read inside the lock: another thread may have refreshed while we waited.
            SpotifyTokens current = store.load(userId);
            if (current == null) throw new SpotifyException(SpotifyException.Reason.NOT_CONNECTED);
            boolean someoneElseRefreshed = !current.getAccessToken().equals(staleAccessToken);
            boolean stillExpiring = current.expiresWithin(clock.instant(), REFRESH_EARLY_SECONDS);
            if (someoneElseRefreshed && (!onlyIfExpiring || !stillExpiring)) {
                return current.getAccessToken();
            }

            String form = "grant_type=refresh_token&refresh_token=" + enc(current.getRefreshToken());
            SpotifyHttp.Response res = tokenRequest(form);
            if (res.status == 400 && res.body.contains("invalid_grant")) {
                // Refresh token revoked or older than 6 months: user must connect again.
                store.clear(userId);
                throw new SpotifyException(SpotifyException.Reason.RECONNECT_REQUIRED);
            }
            if (res.status != 200) throw statusToException(res, false);

            // Spotify sometimes omits refresh_token on refresh: keep the old one then.
            SpotifyTokens fresh = parseTokenResponse(res.body, current.getRefreshToken());
            store.save(userId, fresh);
            return fresh.getAccessToken();
        } finally {
            lock.unlock();
        }
    }

    // ================================================================ search

    /**
     * Searches the host's Spotify for tracks by title or artist.
     * Returns at most 10 results; an empty list (not an error) when nothing matches.
     *
     * @throws SpotifyException MISSING_QUERY (400) for blank input,
     *         NOT_CONNECTED / RECONNECT_REQUIRED (409) if the host has no usable tokens,
     *         SPOTIFY_ERROR (502) / SPOTIFY_UNREACHABLE (503) / RATE_LIMITED (503)
     */
    public List<TrackResult> search(int hostUserId, String query) throws SpotifyException {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new SpotifyException(SpotifyException.Reason.MISSING_QUERY);
        if (q.length() > 100) q = q.substring(0, 100);

        String url = API_URL + "/search?type=track&limit=" + SEARCH_LIMIT + "&q=" + enc(q);
        SpotifyHttp.Response res = callApi(hostUserId, "GET", url, null);
        if (res.status != 200) throw statusToException(res, false);

        List<TrackResult> results = new ArrayList<>();
        JsonObject root = JsonParser.parseString(res.body).getAsJsonObject();
        JsonObject tracks = root.has("tracks") && root.get("tracks").isJsonObject()
            ? root.getAsJsonObject("tracks") : null;
        if (tracks == null || !tracks.has("items")) return results;

        for (JsonElement item : tracks.getAsJsonArray("items")) {
            if (item == null || !item.isJsonObject()) continue;  // Spotify can return null items
            results.add(parseTrack(item.getAsJsonObject()));
            if (results.size() == SEARCH_LIMIT) break;
        }
        return results;
    }

    /**
     * Looks up one track by ID or URI so the server can save trustworthy song
     * details when someone clicks Add (the browser only sends spotifyTrackId).
     */
    public TrackResult getTrack(int hostUserId, String trackIdOrUri) throws SpotifyException {
        String id = toTrackId(trackIdOrUri);
        SpotifyHttp.Response res = callApi(hostUserId, "GET", API_URL + "/tracks/" + id, null);
        if (res.status == 404 || res.status == 400) {
            throw new SpotifyException(SpotifyException.Reason.TRACK_NOT_FOUND);
        }
        if (res.status != 200) throw statusToException(res, false);
        return parseTrack(JsonParser.parseString(res.body).getAsJsonObject());
    }

    // ================================================================ playback

    /** What's playing on the host's Spotify right now, or null if nothing / no device. */
    public PlaybackState getPlayback(int hostUserId) throws SpotifyException {
        SpotifyHttp.Response res = callApi(hostUserId, "GET", API_URL + "/me/player", null);
        if (res.status == 204 || res.body.isBlank()) return null;
        if (res.status != 200) throw statusToException(res, true);

        JsonObject root = JsonParser.parseString(res.body).getAsJsonObject();
        boolean playing = root.has("is_playing") && root.get("is_playing").getAsBoolean();
        int progress = getInt(root, "progress_ms");
        String uri = null;
        int duration = 0;
        if (root.has("item") && root.get("item").isJsonObject()) {
            JsonObject item = root.getAsJsonObject("item");
            uri = getString(item, "uri");
            duration = getInt(item, "duration_ms");
        }
        String device = null;
        if (root.has("device") && root.get("device").isJsonObject()) {
            device = getString(root.getAsJsonObject("device"), "name");
        }
        return new PlaybackState(playing, uri, progress, duration, device);
    }

    /**
     * Starts playing one specific song on the host's device (replaces whatever
     * Spotify was playing). Use this when the queue picks the next song.
     * If no device is "active" but Spotify is open somewhere, plays there.
     */
    public void play(int hostUserId, String spotifyUri) throws SpotifyException {
        String uri = toTrackUri(spotifyUri);
        String body = "{\"uris\":[\"" + uri + "\"]}";
        playerCommand(hostUserId, "PUT", "/me/player/play", body, false);
    }

    /** Continues the paused song from where it stopped. */
    public void resume(int hostUserId) throws SpotifyException {
        playerCommand(hostUserId, "PUT", "/me/player/play", null, true);
    }

    /** Pauses the host's Spotify. Pausing when already paused counts as success. */
    public void pause(int hostUserId) throws SpotifyException {
        playerCommand(hostUserId, "PUT", "/me/player/pause", null, true);
    }

    /**
     * App-level skip: plays OUR next queued song.
     *
     * IMPORTANT: this does NOT call Spotify's /me/player/next, because that
     * skips to the next song in Spotify's own queue, not the party queue.
     *
     * @param nextSpotifyUri the song QueueService picked next, or null if
     *        the queue is empty (then we just pause; no play call is made,
     *        matching White Box WB31/WB32)
     */
    public void skip(int hostUserId, String nextSpotifyUri) throws SpotifyException {
        if (nextSpotifyUri == null) {
            pause(hostUserId);
        } else {
            play(hostUserId, nextSpotifyUri);
        }
    }

    /**
     * Sends a player command. If Spotify says there's no active device,
     * looks for any open Spotify app on the host's account and retries there once.
     */
    private void playerCommand(int hostUserId, String method, String path, String body,
                               boolean alreadyInStateIsOk) throws SpotifyException {
        SpotifyHttp.Response res = callApi(hostUserId, method, API_URL + path, body);

        if (res.status == 404 && isNoActiveDevice(res)) {
            String deviceId = findAvailableDevice(hostUserId);
            if (deviceId == null) throw new SpotifyException(SpotifyException.Reason.NO_ACTIVE_DEVICE);
            res = callApi(hostUserId, method, API_URL + path + "?device_id=" + enc(deviceId), body);
        }

        if (isSuccess(res.status)) return;
        // Pausing an already-paused player (or resuming a playing one) gives
        // 403 "Restriction violated". The end state is what the host wanted.
        if (alreadyInStateIsOk && res.status == 403 && isRestrictionViolated(res)) return;
        throw statusToException(res, true);
    }

    /** Returns a device ID where Spotify is open (active first), or null. */
    private String findAvailableDevice(int hostUserId) throws SpotifyException {
        SpotifyHttp.Response res = callApi(hostUserId, "GET", API_URL + "/me/player/devices", null);
        if (res.status != 200) return null;
        JsonObject root = JsonParser.parseString(res.body).getAsJsonObject();
        if (!root.has("devices")) return null;
        String fallback = null;
        for (JsonElement el : root.getAsJsonArray("devices")) {
            JsonObject d = el.getAsJsonObject();
            boolean restricted = d.has("is_restricted") && d.get("is_restricted").getAsBoolean();
            String id = getString(d, "id");
            if (restricted || id == null) continue;
            if (d.has("is_active") && d.get("is_active").getAsBoolean()) return id;
            if (fallback == null) fallback = id;
        }
        return fallback;
    }

    // ================================================================ HTTP helpers

    /**
     * Calls the Web API as this user. On 401 (token revoked early), refreshes
     * once and retries once (RG06: refresh happens transparently).
     */
    private SpotifyHttp.Response callApi(int userId, String method, String url, String body)
            throws SpotifyException {
        String token = getValidAccessToken(userId);
        SpotifyHttp.Response res = send(method, url, token, body);
        if (res.status == 401) {
            token = refreshIfStill(userId, token, false);
            res = send(method, url, token, body);
            if (res.status == 401) {
                throw new SpotifyException(SpotifyException.Reason.RECONNECT_REQUIRED);
            }
        }
        return res;
    }

    private SpotifyHttp.Response send(String method, String url, String accessToken, String body)
            throws SpotifyException {
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + accessToken);
        if (body != null) headers.put("Content-Type", "application/json");
        try {
            return http.send(method, url, headers, body);
        } catch (IOException e) {
            throw new SpotifyException(SpotifyException.Reason.SPOTIFY_UNREACHABLE, e);
        }
    }

    private SpotifyHttp.Response tokenRequest(String form) throws SpotifyException {
        String basic = Base64.getEncoder().encodeToString(
            (config.getClientId() + ":" + config.getClientSecret()).getBytes(StandardCharsets.UTF_8));
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Basic " + basic);
        headers.put("Content-Type", "application/x-www-form-urlencoded");
        try {
            return http.send("POST", ACCOUNTS_URL + "/api/token", headers, form);
        } catch (IOException e) {
            throw new SpotifyException(SpotifyException.Reason.SPOTIFY_UNREACHABLE, e);
        }
    }

    private SpotifyTokens parseTokenResponse(String body, String fallbackRefreshToken)
            throws SpotifyException {
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            String access = getString(o, "access_token");
            String refresh = getString(o, "refresh_token");
            int expiresIn = o.has("expires_in") ? o.get("expires_in").getAsInt() : 3600;
            if (refresh == null) refresh = fallbackRefreshToken;
            if (access == null || refresh == null) {
                throw new SpotifyException(SpotifyException.Reason.SPOTIFY_ERROR);
            }
            return new SpotifyTokens(access, refresh, clock.instant().plusSeconds(expiresIn));
        } catch (RuntimeException e) {
            throw new SpotifyException(SpotifyException.Reason.SPOTIFY_ERROR, e);
        }
    }

    /** Turns a non-success Spotify response into the right SpotifyException. */
    private SpotifyException statusToException(SpotifyHttp.Response res, boolean playerEndpoint) {
        int s = res.status;
        String reason = errorField(res, "reason");
        if (s == 403) {
            if ("PREMIUM_REQUIRED".equals(reason)) {
                return new SpotifyException(SpotifyException.Reason.PREMIUM_REQUIRED);
            }
            return new SpotifyException(SpotifyException.Reason.ACCOUNT_NOT_AUTHORIZED);
        }
        if (s == 404 && (playerEndpoint || "NO_ACTIVE_DEVICE".equals(reason))) {
            return new SpotifyException(SpotifyException.Reason.NO_ACTIVE_DEVICE);
        }
        if (s == 429) return new SpotifyException(SpotifyException.Reason.RATE_LIMITED);
        return new SpotifyException(SpotifyException.Reason.SPOTIFY_ERROR);
    }

    private static boolean isSuccess(int status) {
        return status >= 200 && status < 300;
    }

    private static boolean isNoActiveDevice(SpotifyHttp.Response res) {
        String reason = errorField(res, "reason");
        return reason == null || "NO_ACTIVE_DEVICE".equals(reason);
    }

    private static boolean isRestrictionViolated(SpotifyHttp.Response res) {
        String msg = errorField(res, "message");
        return !"PREMIUM_REQUIRED".equals(errorField(res, "reason"))
            && msg != null && msg.toLowerCase().contains("restriction violated");
    }

    /** Reads {"error":{"reason":...,"message":...}} from a Spotify error body. Null if absent. */
    private static String errorField(SpotifyHttp.Response res, String field) {
        try {
            JsonElement root = JsonParser.parseString(res.body);
            if (!root.isJsonObject()) return null;
            JsonElement err = root.getAsJsonObject().get("error");
            if (err == null || !err.isJsonObject()) return null;
            return getString(err.getAsJsonObject(), field);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ================================================================ JSON / ID helpers

    private static TrackResult parseTrack(JsonObject t) {
        String id = getString(t, "id");
        String uri = getString(t, "uri");
        String title = getString(t, "name");

        List<String> artistNames = new ArrayList<>();
        if (t.has("artists") && t.get("artists").isJsonArray()) {
            for (JsonElement a : t.getAsJsonArray("artists")) {
                String n = getString(a.getAsJsonObject(), "name");
                if (n != null) artistNames.add(n);
            }
        }

        String art = null;
        if (t.has("album") && t.get("album").isJsonObject()) {
            art = pickAlbumArt(t.getAsJsonObject("album"));
        }
        return new TrackResult(id, uri, title, String.join(", ", artistNames), art, getInt(t, "duration_ms"));
    }

    /** Spotify lists images largest first (640, 300, 64). Pick the ~300px one for the UI. */
    private static String pickAlbumArt(JsonObject album) {
        if (!album.has("images") || !album.get("images").isJsonArray()) return null;
        JsonArray images = album.getAsJsonArray("images");
        String best = null;
        int bestDiff = Integer.MAX_VALUE;
        for (JsonElement el : images) {
            JsonObject img = el.getAsJsonObject();
            String url = getString(img, "url");
            if (url == null) continue;
            int width = getInt(img, "width");
            int diff = Math.abs(width - 300);
            if (best == null || diff < bestDiff) {
                best = url;
                bestDiff = diff;
            }
        }
        return best;
    }

    /** Accepts "4uLU6hMCjMI75M1A2tKUQC" or "spotify:track:4uLU6hMCjMI75M1A2tKUQC". */
    static String toTrackId(String idOrUri) throws SpotifyException {
        if (idOrUri == null) throw new SpotifyException(SpotifyException.Reason.INVALID_TRACK);
        String s = idOrUri.trim();
        if (s.startsWith("spotify:track:")) s = s.substring("spotify:track:".length());
        if (!TRACK_ID.matcher(s).matches()) throw new SpotifyException(SpotifyException.Reason.INVALID_TRACK);
        return s;
    }

    static String toTrackUri(String idOrUri) throws SpotifyException {
        return "spotify:track:" + toTrackId(idOrUri);
    }

    private static String getString(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return (e == null || e.isJsonNull()) ? null : e.getAsString();
    }

    private static int getInt(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return (e == null || e.isJsonNull()) ? 0 : e.getAsInt();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
