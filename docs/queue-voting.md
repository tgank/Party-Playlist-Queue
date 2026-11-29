# Queue Ranking & Voting Engine — Ruth's section

This package implements the queue portion of Party Playlist Queue against the **Week 4 Detailed Design** and **Week 6 Deployment Document**. It targets Java 17, MySQL 8, and Tomcat 10.1. The Java core needs only the JDK/JDBC API at compile time; the running app needs the team's MySQL Connector/J dependency. The optional HTTP handler uses the team's Gson 2.10 and Jakarta Servlet dependencies.

**Integration status:** the actual group repository was not supplied. These are complete implementations against the documented schema and a supplied API contract, rather than verified edits to your group's current source. Match package names, existing model classes, session attributes, servlet routing, and JSON formats when merging. The Spotify resolver, login/session setup, RoomService publisher, WebSocket endpoint, and playback engine are supplied by the other team sections.

## What is included

| File | Purpose |
|---|---|
| `src/main/java/com/partyqueue/queue/QueueDAO.java` | JDBC operations for queue entries, votes, room checks, and memberships |
| `src/main/java/com/partyqueue/queue/QueueService.java` | Ranking, addSong, toggleVote, idempotent setVote, transactions, and room locks |
| `src/main/java/com/partyqueue/queue/Participant.java` | Distinguishes registered accounts and guest identities |
| `src/main/java/com/partyqueue/queue/QueueEntry.java` | Immutable database snapshot used for ranking |
| `src/main/webapp/js/room.js` | Queue rendering, Add integration, upvote controls, HTTP calls, and update hooks |
| `src/main/webapp/css/queue.css` | Queue styles; use the group's existing styles if preferred |
| `integration/room-fragment.html` | Queue markup to merge into room.html |
| `integration/QueueHttpHandler.java` | Optional request handler to call from the team's existing rooms servlet |
| `tests/QueueRankingTest.java` | Executable ranking and identity checks |
| `tests/QueueMySqlTest.java` | Executable database/concurrency checks for a disposable test database |
| `tests/room.test.cjs` | JavaScript behavior checks using a small DOM fixture |
| `verify.sh` | Local Java/core and optional JavaScript check commands |

## Implemented rules

1. Score = vote count + **floor(seconds waiting / 300)**. Points increase in full five-minute steps.
2. At **wait >= maxWaitMinutes** (default 20), a song goes ahead of every non-overdue song. Overdue songs use oldest-first order regardless of votes.
3. Otherwise, sort by score descending, then submission time ascending. Queue ID breaks exact timestamp ties deterministically.
4. New entries have **zero votes**. Submitters cannot vote for their own entries.
5. A duplicate upcoming song from another member creates a vote, unless that member already voted. It never toggles an existing vote off. A duplicate from its own submitter produces `SELF_VOTE` (403), consistent with the API section of the detailed design.
6. `toggleVote` supports internal toggle callers. HTTP **PUT uses `setVote` with the desired boolean** so a repeated network request does not undo a successful vote.
7. Both registered users and guests must have a current room_memberships row. The server determines identity from HttpSession.
8. All mutations are transactions. The process uses a per-room ReentrantLock and locks the rooms row with `FOR UPDATE` before checking/changing data. Existing unique vote constraints remain the database safeguard.
9. Only `QUEUED` rows appear in Upcoming Queue. Playing/history rows are excluded. The schema says `QUEUED`, while the pseudocode calls this state `WAITING`; this implementation follows the schema.

Duplicate detection applies to upcoming songs, following the detailed algorithm. A song that is currently PLAYING can be queued again for later. Change this only if your group agrees on a different rule.

## 1. Clone the group repository in VS Code

Accept the repository invitation on GitHub. Install VS Code, Git, JDK **17**, and Microsoft's **Extension Pack for Java**.

In VS Code: Command Palette → **Git: Clone** → paste your group's repository URL → choose a local folder → **Open**. Open the entire repository, not an individual Java file.

Read its README and select the correct integration branch before making yours. In Terminal → New Terminal:

```sh
git status
git branch --show-current
git pull --ff-only
git switch -c ruth/queue-voting
java -version
javac -version
```

Both Java commands should show 17. If the team uses `develop`, first switch to `develop` and pull there. Commit or stash any existing work before switching branches. Do not run `git init` in the cloned project.

## 2. Copy/merge your files

For a Maven-style project, copy the four core Java files into:

`src/main/java/com/partyqueue/queue/`

For a typical Eclipse Dynamic Web Project, its Java source root might instead be `src/main/java` or `src`. Put the `com/partyqueue/queue` package beneath the actual source root. VS Code's Java Projects view can show the source folders.

If the group already has QueueDAO, QueueService, Participant, or QueueEntry classes, merge the implementation and adapt imports/method signatures to those types. Do not create conflicting versions. If changing the package to your team's package, update the package declarations, imports, and tests together.

Merge the supplied JavaScript into the existing room.js. The supplied code exposes `window.PartyQueue.createQueueUI` and does not open another WebSocket. Copying it as `queue-ui.js` and loading it separately is also fine if that better fits the shared file; the supplied filename corresponds to your assignment table.

Merge `integration/room-fragment.html` into the existing room.html and copy/merge queue.css. Adjust paths if the team's HTML is in a subfolder. In a traditional Eclipse web project these files may be under `WebContent` rather than `src/main/webapp`.

## 3. Initialize the Java service once

The server/bootstrap owner supplies the existing **DataSource** and room-state publisher. For example, inside application initialization:

```java
QueueService queueService = new QueueService(
    new QueueDAO(dataSource),
    roomId -> roomService.publishRoomState(roomId)
);
```

`dataSource` and `roomService` above refer to your team's actual initialized objects, not additional classes included in this package. Pass the single shared queueService to the servlet/router that handles queue requests. Never put database credentials in browser JavaScript.

The publisher must enqueue/send a fresh `queueUpdated` room event after commit. Do not broadcast the caller's `Result.state` to everyone: `upvoted` and `ownSong` depend on who is viewing. Broadcast an invalidation or have the team's room-state builder personalize each connection. The browser then fetches its own fresh snapshot.

The callback runs after releasing the room lock. Publishers must preserve the team's room-state version ordering, preferably by queueing room IDs and building the latest state when publishing. This module does not allocate a second independent room-version counter. A notification failure is logged without claiming that the committed database write failed.

### Shared locking contract for your teammates

**Playback, skip, removal, room closure, settings changes, membership changes, and queue writes must cooperate with the same locking protocol.** Use `QueueService.getLock(roomId)` and lock `SELECT room_id FROM rooms WHERE room_id=? FOR UPDATE` first inside each mutation transaction. Otherwise a separate writer can race this engine. Do not instantiate a separate lock map in another service.

The course deployment uses one application instance. The static lock map deliberately retains locks for used room IDs; do not remove entries while requests could hold references. A long-lived production service would need managed lock lifecycle and a shared event/version design.

Store and read `added_at` in **UTC**. This DAO writes UTC_TIMESTAMP and explicitly interprets DATETIME timestamps as UTC. Existing rows written as local time must be normalized by the database owner before mixing them with UTC data.

## 4. Connect your team's servlet

The documented routes are POST queue and PUT vote. This adapter also provides a small **GET queue endpoint** so each participant can fetch a fresh, personalized upcoming queue.

| Request | Body | Response |
|---|---|---|
| `GET /api/rooms/{roomId}/queue` | None | `QueueService.Snapshot` |
| `POST /api/rooms/{roomId}/queue` | `{"spotifyTrackId":"22-character-Spotify-ID"}` | 201 for ADDED, otherwise 200, with `QueueService.Result` |
| `PUT /api/rooms/{roomId}/queue/{queueId}/vote` | `{"upvoted":true}` or false | 200 with `QueueService.Result` |

**Option A — use the supplied HTTP handler.** Copy `integration/QueueHttpHandler.java` into the same Java source package. It requires the group's existing Jakarta Servlet 6.0 API and Gson 2.10; Tomcat supplies the servlet API at runtime. Do not package another servlet API JAR inside the WAR.

Initialize it using your existing Spotify/Song service:

```java
QueueHttpHandler queueHandler = new QueueHttpHandler(
    queueService,
    (roomId, spotifyTrackId) -> songService.resolveAndStore(roomId, spotifyTrackId)
);
```

`songService.resolveAndStore` is an **adapter example**: replace it with your teammate's actual method. It must validate/load the song on the server, insert or reuse a songs row by unique spotify_uri, and return its local integer song_id. Resolve/upsert must handle concurrent requests for the same song. This queue section does not implement Spotify access tokens or search.

In the existing HttpServlet mapped to `/api/rooms/*`, delegate before its other routes:

```java
@Override
protected void service(HttpServletRequest req, HttpServletResponse resp)
        throws jakarta.servlet.ServletException, java.io.IOException {
    if (queueHandler.handle(req, resp)) return;
    // Continue your existing routing here, e.g. super.service(req, resp)
    // if your existing implementation routes through doGet/doPost/doPut.
    super.service(req, resp);
}
```

Keep queueHandler as an initialized servlet field. **Merge with the existing service method if there is one; don't replace its other routes.** The handler has no @WebServlet annotation and should not become a competing `/api/rooms/*` servlet. This mapping matters: getPathInfo must be `/{roomId}/queue...`. If the group routes with a different servlet mapping, adapt the handler's path extraction.

**Option B — retain the team's existing queue routes.** Have those routes call getQueue/addSong/setVote, convert session identity into Participant, validate CSRF, and return the same DTO shape (or adjust room.js to the existing JSON). Do not wire HTTP PUT to toggleVote.

### Session and CSRF contract

The handler expects `HttpSession.userId` as a Number, or `HttpSession.guestId` as a String, following the design. It checks database membership again for every queue operation. Adjust these attribute names to the real authentication implementation if needed.

State-changing requests require header `X-CSRF-Token`, matching a nonempty `HttpSession.csrfToken` string. Your authentication/bootstrap owner must generate a random token per session, deliver it through the authenticated bootstrap response, and refresh it when the session changes. Use the group's existing CSRF filter instead if already implemented and adapt the handler to that policy. Never disable the check merely to make a request succeed.

HTTP responses use safe error objects such as `{"error":"SELF_VOTE","message":"You cannot upvote a song you added."}`. Database exceptions are logged server-side without exposing SQL/credentials to the browser.

## 5. Initialize the queue UI in your existing room startup

After your team's bootstrap has obtained the current room ID and CSRF token:

```javascript
const queueUI = window.PartyQueue.createQueueUI({
  roomId: roomState.roomId,             // integer from your existing room response
  contextPath: "/PartyPlaylistQueue",   // use the ACTUAL deployed context; "" at root
  csrfToken: () => sessionState.csrfToken,
  container: document.getElementById("upcoming-queue"),
  announcement: document.getElementById("queue-announcement")
});
queueUI.start();
```

`roomState` and `sessionState` above are placeholders for your existing bootstrap variables. A room invitation contains a join code, not the integer roomId: first complete the team's join/bootstrap flow and use its returned numeric roomId.

Wire a search result's Add button into the existing search rendering code:

```javascript
addButton.addEventListener("click", async () => {
  addButton.disabled = true;
  try {
    await queueUI.addSong(track.id); // Spotify track ID, not songs.song_id or spotify:track: URI
  } catch (_) {
    // The queue module already displays the error in its status region.
  } finally {
    addButton.disabled = false;
  }
});
```

In your **existing WebSocket message handler**, retain all existing playback/member/host handling and add:

```javascript
if (message.type === "queueUpdated") {
  void queueUI.onQueueUpdated();
}
```

Use the actual event discriminator if the group calls it `event` instead of `type`. Also call `queueUI.refresh()` after WebSocket reconnect and after a full room-state message. The documents disagree between `/ws/rooms/{roomId}` and `/ws/room/{joinCode}`; this module deliberately uses your existing connection rather than picking another endpoint.

The module refreshes every 30 seconds as a fallback for time-based ranking and missed notifications. **The one-second update requirement depends on the existing WebSocket publisher being connected.** Polling every 30 seconds alone does not satisfy it. The team's existing background task should continue to recompute/publish time-based changes; use rankQueue rather than duplicating ranking logic.

On leave/room teardown, call `queueUI.destroy()`. It clears the timer and ignores in-flight responses. Full room-close UI remains the room owner's responsibility.

## 6. Test your section

From this extracted package with JDK 17 installed:

```sh
sh verify.sh
```

This compiles the four core classes and both Java test runners, runs ranking checks, and runs the browser-module checks if Node is installed. **Node is only an optional test tool, not a requirement to run your Java/Tomcat app.**

For MySQL integration, have the database owner create an empty **queue_engine_test** database and load the same table definitions used by the app into that database. If the group's schema script contains `USE PartyMusicQueue`, make a test-only copy that selects queue_engine_test before running it. Do not load test fixtures into the live database.

Configure QUEUE_TEST_DB_URL, QUEUE_TEST_DB_USER, and QUEUE_TEST_DB_PASSWORD in your local test environment. Then, after compiling, run (macOS/Linux; replace the JAR path):

```sh
java -cp "build:/absolute/path/to/mysql-connector-j-8.x.x.jar" com.partyqueue.queue.QueueMySqlTest
```

Default URL: `jdbc:mysql://127.0.0.1:3306/queue_engine_test?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true`. The runner refuses any other database name, creates temporary test records, and cleans them up. It checks duplicate voting, guest voting, self-vote rejection, membership, idempotent PUT behavior, simultaneous additions/toggles, current-song exclusion, and closed rooms.

The optional HTTP handler must be compiled in the actual app with Gson and Jakarta dependencies, then verified through browser requests. Your team's full JUnit suite remains required by the deployment document; these focused runners are additional checks.

### Manual integration acceptance check

1. Run MySQL and deploy the team app to Tomcat 10.1 with JDK 17. Open the room in two browser profiles; use an authenticated user in one and a guest in the other.
2. Add a song as the first participant. It appears once, with zero votes; their own vote control is disabled.
3. As the second participant, add the same song. It stays one entry and gains one vote. Repeat: the vote stays at one.
4. Click Voted to remove that second participant's vote. Click Upvote to restore it. Their vote highlight changes; the submitter's personal state remains unchanged.
5. Open a third participant and vote simultaneously. Counts remain correct, and connected clients refresh within one second through WebSocket events.
6. Try voting using a nonmember's session or no session: expect 403/401. Try an entry from another room: expect 404. Missing/wrong CSRF token: 403.
7. Set a short max wait using the host's existing control. Wait for the next time-based refresh: an overdue low-vote song moves ahead of non-overdue high-vote songs.
8. Begin playback through the existing playback controls. That entry leaves Upcoming Queue and rejects further voting with 409.
9. Navigate the queue by keyboard, vote, and confirm focus follows that song after reordering.

## 7. Commit and push to GitHub

Inside your **cloned group repo** (not this separate extracted folder), review the changes in VS Code's Source Control panel. Stage only the intended source, integration, and test files. Include no passwords, real tokens, build output, or teammates' unrelated edits.

```sh
git status
git diff
```

After staging the intended files through the Source Control `+` buttons:

```sh
git diff --cached
git commit -m "Implement queue ranking and voting engine"
git push -u origin ruth/queue-voting
```

On GitHub, create a pull request into your team's agreed integration branch. Describe the ranking rules, duplicate behavior, guest support, API shape, and the checks actually run. Link the teammate responsible for servlet/Spotify/WebSocket integration through your normal team workflow. Resolve any conflicts before merging according to the team's process.

For a source ZIP, compress the completed project folder in Finder. For deployment, use the **group's complete build** to make the WAR; this section alone is not a deployable application. The deployment document describes Eclipse and also permits the submitted build process, so VS Code editing can fit that workflow, while the final project still needs the expected Tomcat-compatible packaging.

## Integration notes for the database/auth owners

- Uses the existing tables and columns: rooms, room_memberships, users, guest_sessions, songs, queue_entries, votes. No destructive migration or replacement schema is included.
- Keep UNIQUE(queue_id,user_id), UNIQUE(queue_id,guest_id), and exactly-one-identity constraints on votes. Current membership requires an existing room_memberships row; leaving/kicking should remove that row using the shared lock protocol.
- If a guest registers, migrate queued entries, votes, and memberships to the new identity atomically using the authentication owner's migration strategy. This engine does not invent an account-linking workflow.
- The design combines ON DELETE SET NULL on queue submitter foreign keys with an exactly-one-submitter CHECK. Deleting a submitter with existing entries can violate that check. Coordinate a retention/migration policy instead of deleting active submitter records.
- No playback advancement, host moderation, search, membership management, or second WebSocket implementation is included in this queue section.

## Verification performed while preparing this package

See [queue-validation.md](queue-validation.md) for the exact checks executed and checks that still require the group's environment.
