# What's in this repository so far

Snapshot assembled Nov 29, 2026 from the `queue-voting` branch (Ruth) plus Kenzie's, Leen's and Tali's sections. Each folder below is owned by the member listed.
Edit only your own section's files; shared files belong to Kenzie (see CONTRIBUTING.md).

| Member | Section | Files |
| --- | --- | --- |
| 1, Kenzie | Database and core | `pom.xml`, `README.md`, `CONTRIBUTING.md`, `config/`, `database/`, `tests/`, `docs/{development-guide,handoff,project-review,validation}.md`, `src/main/java/party/{db,model,servlet,util}/`, `src/main/webapp/WEB-INF/web.xml`, `src/test/java/party/{TestProxy.java,db,servlet,util}/` |
| 3, Tali | Spotify OAuth, search, playback | `src/main/java/party/spotify/`, `src/test/java/party/spotify/`, `src/main/webapp/js/song-search.js`, `src/main/webapp/room-search-snippet.html`, `docs/spotify-*`, `docs/proposed-joint-test/` |
| 5, Ruth | Queue ranking and voting | `src/main/java/com/partyqueue/queue/`, `integration/` (QueueHttpHandler, room-fragment.html), `src/main/webapp/js/room.js`, `src/main/webapp/css/queue.css`, `tests/Queue*.java`, `tests/room.test.cjs`, `verify.sh`, `docs/queue-voting.md` (her README), `docs/queue-validation.md` |
| 7, Leen | Host controls and takeover | `src/main/java/party/host/`, `src/test/java/party/host/`, `src/main/webapp/{css,js}/host-controls.*`, `docs/host-controls.md` |
| 2, 4, 6, 8 | Auth, rooms, WebSockets, summary/UI | Not added yet |

Read each section's handoff doc (`docs/handoff.md`, `docs/host-controls.md`, `docs/spotify-handoff.md`)
for its interfaces and the decisions still marked PROPOSED. Ruth's is `docs/queue-voting.md`.

Ruth's code keeps her package `com.partyqueue.queue`; Kenzie's CONTRIBUTING.md asks for `party.*`. Renaming is Ruth's call, so it was not changed here.

`docs/proposed-joint-test/HostServiceSpotifyGatewayTest.java` is a test for Leen and Tali together.
It is kept outside `src/` (so Maven doesn't run it) until Leen agrees; then move it to `src/test/java/party/host/`.
