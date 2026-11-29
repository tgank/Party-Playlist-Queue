# Member 7: Host controls and host takeover (Leen)

## What's in this section

| File | What it does |
| --- | --- |
| `party/host/HostService.java` | All host logic: skip, song ended, pause, resume, remove song, remove member, backup host, max wait, host disconnect, Become Host |
| `party/host/HostDAO.java` + `HostStore.java` | The SQL for those actions, against Kenzie's schema |
| `party/host/HostServlet.java` | HTTP routes under `/api/host/{roomId}/...` |
| `party/host/HostException.java` | Error with HTTP status + code, e.g. 403 `NOT_HOST` |
| `party/host/RoomLockProvider`, `RoomEventPublisher`, `PlaybackGateway`, `PlaybackException`, `NextSongPicker`, `TransactionRunner` | Small interfaces for the parts other members own (see below) |
| `webapp/js/host-controls.js`, `webapp/css/host-controls.css` | Host panel (Pause/Resume, Skip, max wait, backup dropdown, Remove buttons) and the "host has left" overlay |
| `test/.../HostServiceTest.java` | 27 tests with a fake database (no MySQL needed) |
| `test/.../HostDAOIntegrationTest.java` | 6 tests against a real database; skipped unless `HOST_DAO_TEST_URL` is set |

Every action follows Detailed Design 3.7: room lock, one transaction, commit, unlock, then send the event.

## Routes

The acting user always comes from the session. All routes need the `X-CSRF-Token` header.

| Route | Body | Success | Main errors |
| --- | --- | --- | --- |
| `POST /api/host/{roomId}/skip` | `{"queueId": <current>}` | 200 `{roomId, currentQueueId, paused}` | 403 NOT_HOST, 409 STALE_PLAYBACK (double click), 502 PLAYBACK_FAILED |
| `POST /api/host/{roomId}/song-ended` | `{"queueId": <current>}` | 200 same as skip | 409 STALE_PLAYBACK |
| `POST /api/host/{roomId}/pause` | none | 200 | 409 NOTHING_PLAYING |
| `POST /api/host/{roomId}/resume` | none | 200 (starts the top song if nothing is playing) | 502 |
| `POST /api/host/{roomId}/claim` | none | 200 `{roomId, status, hostUserId}` | 403 LOGIN_REQUIRED (guest), 403 SPOTIFY_REQUIRED, 403 NOT_MEMBER, 409 ALREADY_HOSTED |
| `DELETE /api/host/{roomId}/queue/{queueId}` | none | 204 | 404 ENTRY_NOT_FOUND, 409 SONG_PLAYING |
| `DELETE /api/host/{roomId}/members/{membershipId}` | none | 204 | 404 MEMBER_NOT_FOUND, 409 "cannot remove current host." |
| `PUT /api/host/{roomId}/backup` | `{"userId": 20}` or `{"userId": null}` | 204 | 404 MEMBER_NOT_FOUND, 409 "member lacks an eligible Spotify account" |
| `PATCH /api/host/{roomId}/settings` | `{"maxWaitMinutes": 15}` (1 to 180) | 204 | 400 INVALID_WAIT |

The testing doc used paths like `/api/rooms/{roomId}/queue/{entryId}`. Host routes use `/api/host/...` instead so they don't collide with Justine's RoomServlet on `/api/rooms/*`. If the team prefers `/api/rooms/...`, RoomServlet can forward those paths here.

## What I need from teammates (PROPOSED, not agreed yet)

**Connor (locks + WebSockets)**
- `RoomLockProvider.lockFor(int roomId)` returns the same `Lock` for a room every time. Your per-room `ReentrantLock` map can implement this directly.
- `RoomEventPublisher.publish(roomId, eventName, payload)`. I only call it after commit and unlock. Events: `playbackUpdated`, `queueUpdated`, `membersUpdated`, `hostChanged`, `roomPaused`.
- On `membersUpdated` with `removedMembershipId`, please close that member's sockets.
- When the host's last socket closes, call `hostService.handleHostDisconnect(roomId, userId)`. A short grace period (10 to 15 seconds) before calling it would stop a page refresh from triggering a takeover.
- The 30-second background task can close rooms that stay `PAUSED_NO_HOST` for 10 minutes. `rooms.paused_at` has the time. Please call `hostService.forgetRoom(roomId)` when a room closes.
- The full room state you send should include `playback.paused`; `hostService.isPaused(roomId)` gives it.

**Tali (Spotify)**
- `PlaybackGateway`: `isEligibleHost(userId)` (Spotify connected + Premium), `play(userId, spotifyUri)`, `pause(userId)`, `resume(userId)`. Throw `PlaybackException` on any Spotify failure; I turn it into a 502 and roll back.
- Become Host sends users without Spotify to `spotifyConnectUrl`. Please tell me the URL and make it return them to the room.

**Ruth (queue ranking)**
- `NextSongPicker.nextQueueId(connection, room, now)`: top-ranked `QUEUED` entry, or null. Use the connection I pass in (it's inside my transaction).
- When a song is added to an empty room with nothing playing, the host presses Play (my `resume` starts the top song). If the team wants auto-start, your `addSong` can call `hostService.resume(roomId, room.getHostUserId())` after its own commit and unlock.

**Justine (rooms)**
- I read the room with my own `SELECT ... FOR UPDATE` in HostDAO. If your RoomDAO has an equivalent, I can switch to it.
- End Room (`close`) is yours. Kicking a member uses `room_memberships.left_at`, same as Leave.

**Whoever wires the app (member 8?)**
Once the pieces exist, a startup listener creates the service:

```java
@WebListener
public class AppStartup implements ServletContextListener {
    @Override
    public void contextInitialized(ServletContextEvent e) {
        HostService host = new HostService(roomLocks, spotifyClient, queueService, roomSocketPublisher);
        e.getServletContext().setAttribute(HostService.ATTRIBUTE, host);
    }
}
```

Until then, host routes return 503 "Host controls aren't available yet." on purpose, so nothing pretends to work.

## Decisions I made (the team can change these)

- Pause state lives in memory, since the schema has no column for it. Fine for one server, which the design already assumes.
- Skip and song-ended take the current `queueId`, so a double click returns 409 instead of skipping two songs (White Box 24).
- Spotify `play` runs inside the transaction. If Spotify fails, nothing changes in the database (White Box WB34).
- After a host change, the current song keeps its PLAYING status. The server tries to start it on the new host's Spotify; if that fails, the new host presses Resume.
- Removed songs become `REMOVED`, and their votes are kept for the summary page (Kenzie's handoff).
- Removing the backup host also clears the backup setting.

## Tests actually run (Nov 28)

- `mvn verify`: 27/27 HostServiceTest pass, and Kenzie's 19 tests still pass. The race test (two users clicking Become Host at once) passed 5 runs in a row.
- `HostDAOIntegrationTest`: 6/6 pass against MariaDB 10.11 with `database/schema.sql` loaded (collation changed to `utf8mb4_general_ci` only for that test copy). This found one bug, now fixed: removing someone in the same second they joined broke the `left_at >= joined_at` check.
- `host-controls.js` checked in headless Chromium with fake room data: panel shows only for the host, Remove buttons, backup dropdown lists only Spotify-eligible members, correct requests sent, overlay shows Become Host for members and "Log in to host" for guests.

## Not tested yet

- Real MySQL 8 (only MariaDB), real Tomcat, real Spotify, real WebSockets. Those need Tali's and Connor's code.
- The JS with the real room.js and real room-state field names.

## To run the database tests yourself

Load `database/schema.sql` into an EMPTY test database (the test deletes all rows), then:

```
HOST_DAO_TEST_URL='jdbc:mysql://127.0.0.1:3306/PartyMusicQueue?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&preserveInstants=true' \
HOST_DAO_TEST_USER=partyqueue_app HOST_DAO_TEST_PASSWORD=yourpassword \
mvn test -Dtest=HostDAOIntegrationTest
```
