# Member 3: Spotify OAuth, search and playback (Tali)

## What's in this section

| File | What it does |
| --- | --- |
| `party/spotify/SpotifyClient.java` | Every Spotify call: `authorize`, `exchangeCode`, `refresh`, `search`, `getTrack`, `getPlayback`, `play`, `pause`, `resume`, `skip`, `isConnected`. Takes the **host's userId** and uses that user's tokens. |
| `party/spotify/SpotifyPlaybackGateway.java` | Implements Leen's `party.host.PlaybackGateway` (`isEligibleHost`, `play`, `pause`, `resume`) |
| `party/spotify/SpotifyAuthServlet.java` + `SpotifyAuthService.java` | `GET /api/spotify/connect`, `/callback`, `/status` (OAuth 2.0 authorization code flow) |
| `party/spotify/SongSearchHandler.java` | Logic for `GET /api/rooms/{roomId}/songs?q=` that Justine's RoomServlet calls |
| `party/spotify/SpotifySongResolver.java` | Ruth's `SongResolver`: turns a Spotify track ID into a local `songs.song_id` |
| `party/spotify/SpotifyTokenStore.java` + `JdbcSpotifyTokenStore.java` | Reads/writes the `users` Spotify columns (see the Jonathan proposal below) |
| `party/spotify/SpotifyConfig.java` | Client ID/secret/redirect URI from the Tomcat context file (JNDI), like DBConnection |
| `SpotifyException`, `SpotifyTokens`, `TrackResult`, `PlaybackState`, `SpotifyHttp`, `JavaSpotifyHttp` | Error type with HTTP status, token holder (redacted `toString`), DTOs, HTTP wrapper |
| `webapp/js/song-search.js`, `webapp/room-search-snippet.html` | Search bar and results UI for room.html |
| `docs/spotify-context-snippet.xml` | Three lines to add to your local Tomcat context file |
| `test/.../party/spotify/*` | 80 unit tests plus `FakeSpotifyHttp` (a fake Spotify server other sections can reuse) |
| `docs/proposed-joint-test/HostServiceSpotifyGatewayTest.java` | 7 tests running Leen's real HostService with my real gateway (proposed for `src/test/java/party/host/`) |

## Routes

| Route | Who | Success | Errors |
| --- | --- | --- | --- |
| `GET /api/spotify/connect?returnTo=…` | logged-in user | 302 to Spotify | 401 LOGIN_REQUIRED |
| `GET /api/spotify/callback?code=…&state=…` | Spotify redirects the browser | 302 to `/PartyPlaylistQueue/<returnTo>?spotify=connected` (or `=denied`) | HTML page: 400 INVALID_STATE, 403 "This Spotify account isn't authorized for this app.", 502/503 Spotify down |
| `GET /api/spotify/status` | logged-in user | 200 `{"connected": true}` | 401 |

`returnTo` may only be `menu.html`, `summary.html` or `room.html?code=XXXXXX`; anything else becomes `menu.html`. No CSRF header is needed: these are GETs, and the callback is protected by the one-time OAuth `state` (CONTRIBUTING.md).

**Leen's `spotifyConnectUrl`:** `'api/spotify/connect?returnTo=' + encodeURIComponent('room.html?code=' + roomCode)`

## Setup

1. In the Spotify Developer Dashboard, register the redirect URI **exactly** as `http://127.0.0.1:8080/PartyPlaylistQueue/api/spotify/callback`. The context root is `/PartyPlaylistQueue` (README and pom.xml); the Week 6 doc's `/upnext` is out of date. Spotify rejects `localhost`.
2. Add up to 5 **Premium** accounts under User Management.
3. Paste `docs/spotify-context-snippet.xml` into your local `PartyPlaylistQueue.xml` Tomcat context file (outside the repo, next to the database settings) and fill in the ID and secret.
4. Open Spotify on the host's laptop and play any song once so a device is active.

## Contracts

```text
Status: IMPLEMENTED (Tali side) / AGREED? (needs Leen's OK)
Provider owner and consumer owner: Tali -> Leen
Source: party.spotify.SpotifyPlaybackGateway implements party.host.PlaybackGateway
Signature: boolean isEligibleHost(int userId); void play(int userId, String spotifyUri);
           void pause(int userId); void resume(int userId); all throw PlaybackException
Identity: userId = the host chosen by HostService (never from the client)
Lock/transaction: Leen holds the room lock + transaction while calling play/pause/resume.
           isEligibleHost is a DB read only (no Spotify call), so it is cheap inside the lock.
           Spotify HTTP timeouts: 3 s connect, 4 s per request. Worst case for one play is ~16 s
           (refresh + play + device lookup + retry); the normal case is one ~200 ms call.
Errors: every SpotifyException -> PlaybackException(user-safe message, cause = SpotifyException).
           Pausing an already-paused player = success. No active device: plays on any open
           Spotify app if one exists, otherwise fails.
Broadcast: none from Section 3.
Tests: SpotifyPlaybackGatewayTest (7) + HostServiceSpotifyGatewayTest (7, joint).
```

```text
Status: PROPOSED
Provider owner and consumer owner: Tali -> Justine (RoomServlet)
HTTP: GET /api/rooms/{roomId}/songs?q=Mr.%20Brightside
Java: new SongSearchHandler(SpotifyClient.getInstance()).handle(boolean isCurrentMember, Integer hostUserId, String q)
      -> Result(status, body); RoomServlet does sendJson(response, r.status, r.body)
Response: 200 {"results":[{"spotifyTrackId","spotifyUri","title","artist","albumArtUrl","durationMs"}]} (at most 10)
Errors: 400 MISSING_QUERY, 403 NOT_MEMBER, 409 HOST_UNAVAILABLE / NOT_CONNECTED / RECONNECT_REQUIRED, 502/503
Identity/lock: requireParticipant + Justine's current-membership query. No lock or transaction.
Tests: SongSearchHandlerTest (7).
```

```text
Status: IMPLEMENTED (Tali side), matches Ruth's interface exactly
Provider owner and consumer owner: Tali -> Ruth (QueueHttpHandler.SongResolver)
Java: int SpotifySongResolver.resolveAndStore(int roomId, String spotifyTrackId) throws SQLException
Wiring (RoomServlet init, Justine/Ruth):
      SpotifySongResolver songs = new SpotifySongResolver(SpotifyClient.getInstance());
      QueueHttpHandler queueHandler = new QueueHttpHandler(queueService, songs::resolveAndStore);
      (QueueHttpHandler must first move from integration/ into src/main/java/com/partyqueue/queue/.)
Behavior: validates the 22-char ID, reads rooms.host_user_id, fetches the track from Spotify with the
      host's token, inserts or reuses the songs row (spotify_uri UNIQUE, ON DUPLICATE KEY), returns song_id.
Lock/transaction: none. Ruth's handler calls it BEFORE addSong takes the room lock, so the Spotify
      call never holds a lock or transaction. Single autocommit statements on Kenzie's pool.
Errors: thrown as QueueService.QueueException so Ruth's handler sends them:
      400 INVALID_TRACK, 404 ROOM_NOT_FOUND / TRACK_NOT_FOUND, 409 HOST_UNAVAILABLE / NOT_CONNECTED /
      RECONNECT_REQUIRED, 502 SPOTIFY_ERROR, 503 SPOTIFY_UNREACHABLE / RATE_LIMITED. SQL errors -> her 500.
Tests: SpotifySongResolverTest (13); compile check that songs::resolveAndStore fits SongResolver.
```

```text
Status: PROPOSED
Provider owner and consumer owner: Jonathan (UserDAO) -> Tali
Need: SpotifyTokens loadSpotifyTokens(int userId); void saveSpotifyTokens(int userId, access, refresh, LocalDateTime expiresAtUtc);
      void clearSpotifyTokens(int userId). Single-statement, own connection (not inside a room transaction).
Until agreed: JdbcSpotifyTokenStore does exactly this SQL on Kenzie's users columns. If Jonathan adds these
      methods, the store becomes an adapter over UserDAO and SpotifyClient doesn't change.
```

```text
Status: PROPOSED
Provider owner and consumer owner: Kenzie (config template) -> everyone running Tomcat
Change: add the three <Environment name="spotify/..."> lines from docs/spotify-context-snippet.xml
      to config/context.example.xml. No code or schema change.
```

## Open decisions for the team

1. **Spotify calls inside Leen's transaction.** CONTRIBUTING.md forbids slow external I/O in a transaction "without an agreed recovery strategy." Leen's strategy is rollback on failure (WB34), which the joint test confirms. The team should record that as agreed.
2. **Premium check.** Spotify development mode no longer reports subscription type, so `isEligibleHost` means "Spotify connected." A non-Premium host fails on their first play (502 and rollback). Policy: approve only Premium accounts in the Dashboard.
3. **Song-ended detection (BB30).** Leen's `songEnded(roomId, null, queueId)` needs a caller. I can write a poller that calls `getPlayback(hostId)` every ~2 s per active room, outside any lock, if the team agrees.
4. **Error detail.** Leen maps every PlaybackException to 502 PLAYBACK_FAILED. If she wants "open Spotify on your device" to be a 409 instead, she can read `((SpotifyException) e.getCause()).getHttpStatus()`.

## Completion note

```text
Section/owner: 3, Tali
Files changed: only party/spotify/*, webapp/js/song-search.js, webapp/room-search-snippet.html, docs/spotify-*
Public interfaces added: SpotifyClient, SpotifyPlaybackGateway, SongSearchHandler, SpotifyTokenStore,
      SpotifyException, TrackResult, PlaybackState, routes /api/spotify/{connect,callback,status}
Consumed: party.servlet.BaseApiServlet (getLoggedInUserId, requireAuthenticatedUser, sendJson, sendError),
      party.db.DBConnection.getConnection(), Kenzie's users columns, party.host.PlaybackGateway/PlaybackException
Shared files touched: none (context.example.xml change is proposed, not made)
Tests actually run (Nov 29): 80 Section 3 unit tests + 7 joint HostService tests: all pass, 4 repeat runs.
      Compiled with Kenzie's real BaseApiServlet/DBConnection/models/TestProxy and Leen's real party.host
      sources. Kenzie's DBConnectionTest (5) + BaseApiServletTest (11) and Leen's HostServiceTest (27)
      also pass in the same build. Built with JDK 21 using --release 17 and Gson 2.10.
      JUnit and the Servlet API were replaced by small local stand-ins (Maven Central was unreachable),
      so run `mvn verify` in the real project to confirm.
Not run: real Tomcat, real MySQL token reads/writes, real Spotify OAuth/search/playback, browser UI.
```
