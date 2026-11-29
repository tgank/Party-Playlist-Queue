# Member 1 handoff

Start with [the development guide and interface inventory](development-guide.md) and [contributor guidelines](../CONTRIBUTING.md). This document provides the detailed integration contract.

## Ownership and file layout

| Owner | What this foundation provides | Work left with that owner |
| --- | --- | --- |
| Kenzie, database/core | `database/schema.sql`, `database/verify.sql`, `party.db.DBConnection`, `party.util.PasswordUtil`, `party.model.*`, `party.servlet.BaseApiServlet`, build/config templates | Adapt package/build layout once the team GitHub is available |
| Jonathan, auth/guests | User and GuestSession models, password helpers, session/CSRF helpers | UserDAO, register/login/logout/guest/me routes, migration, auth UI |
| Tali, Spotify | Server-only token fields on User, expiry timestamp | OAuth state, Premium eligibility, token refresh, search/playback integration |
| Justine, rooms | Room and RoomMembership models, membership constraints and history | RoomDAO, RoomService, invite creation/join/UI |
| Ruth, queue/votes | Song/QueueEntry/Vote models, duplicate/vote constraints | QueueDAO, ranking, duplicate-as-upvote, own-song voting checks |
| Connor, concurrency/live updates | Transaction helper, room version and activity columns | Room locks, scheduler, WebSockets, reconnects and publishing |
| Leen, host controls | Nullable host, room status/paused timestamp, host guard | Moderation, playback commands, takeover/transfer |
| Member 8, summary/UI/integration | UserStats, persisted membership and playback timestamps | Summary queries/metrics, global UI, integrated tests; confirm owner in team assignment |

Packages are provisional `party.model`, `party.db`, `party.util`, `party.servlet`; `party` matches the existing reference-core namespace without overwriting it. Copy files into the actual team repo and reconcile its build before merging. No GitHub changes have been made.

## Database contract

Column names follow Week 4 section 3.4. Bean names map snake_case columns to camelCase fields, e.g. `queue_id` → `QueueEntry.queueId`. IDs are nullable `Integer` until inserted; guest IDs are strings. All models have a no-arg constructor and getters/setters. The embedded class diagram also names RoomMembership, so it is supplied alongside the seven models explicitly listed in Week 7.

All SQL should use PreparedStatement parameters. MySQL stores UTC `DATETIME(3)`; map with `getObject(column, LocalDateTime.class)` and `setObject`. BaseApiServlet serializes these UTC values as ISO timestamps ending in `Z`.

| Conflict or gap in sources | Implemented foundation choice | Integration requirement |
| --- | --- | --- |
| SQL/API uses QUEUED; pseudocode says WAITING | Persist `QUEUED`; enum also includes PLAYING, PLAYED, SKIPPED, REMOVED | Translate reference/pseudocode names at boundaries; never persist WAITING |
| SQL host is NOT NULL; takeover clears host | Nullable `host_user_id`, added status and paused timestamp | Change host/status/paused_at together in one UPDATE |
| Room active flag overlaps status | Retain `is_active` for compatibility, CHECK consistency | ACTIVE/PAUSED_NO_HOST use true; CLOSED uses false and needs closed_at |
| SET NULL author deletion conflicts with identity CHECK | RESTRICT deletion of referenced users/guests; retain authors | Leaving/logging out must not delete identity rows; no account deletion feature is specified |
| No unique memberships or waiting-song restriction | Unique per room/identity, generated unique waiting-song and playing-slot indexes | Duplicate errors are race safeguards; service still implements intended behavior |
| Summary requires previous membership | Keep membership with `left_at` | Mark leave, filter current members on `left_at IS NULL`; rejoin clears left_at |
| Statistics retry semantics undefined | One cumulative user_stats row per user/room | Upsert final room totals; agree rejoin/listening attribution before metrics are finalized |
| Join code case unspecified in schema | ASCII binary collation, six alphanumeric characters | Preserve code case; retry generation on unique collisions |
| Expiry rules vary by design section | Store last_active_at, paused_at, closed_at explicitly | Scheduler owner confirms 10-minute hostless/12-hour idle/30-minute empty policies |

Generated indexes allow the same track to be queued again after it becomes PLAYED, SKIPPED, REMOVED or PLAYING. Exactly one row per room may be PLAYING. Move the previous playing row out of PLAYING before promoting the next one, within one transaction. Duplicate waiting-track detection does not consider the current playing entry, matching the pseudocode/reference core.

CHECK constraints require MySQL 8.0.16+. [MySQL CHECK documentation](https://dev.mysql.com/doc/refman/8.0/en/create-table-check-constraints.html) and [generated indexes documentation](https://dev.mysql.com/doc/refman/8.0/en/create-index.html) explain the features used here. The schema has no data migration for a previously deployed version.

Membership, self-vote prevention, vote eligibility, host/backup membership and Spotify Premium eligibility require service checks; foreign keys alone cannot enforce those cross-row rules. Votes are retained with historical entries for summaries. Do not interpret a vote on a PLAYED entry as evidence it was cast after playback.

## Transactions and concurrency

For a single read:

```java
try (Connection connection = DBConnection.getConnection();
     PreparedStatement statement = connection.prepareStatement(
         "SELECT room_id FROM rooms WHERE room_code = ? AND is_active = TRUE")) {
    statement.setString(1, code);
    try (ResultSet rows = statement.executeQuery()) {
        // Map results here; never return a live ResultSet.
    }
}
```

For related writes, obtain Connor's per-room lock, then use:

```java
DBConnection.inTransaction(connection -> {
    // Pass THIS connection into every DAO method in this operation.
    // Validate current membership, room state, and actor before changes.
    // Apply all changes and increment rooms.state_version.
    // Explicitly set last_active_at for user activity.
    return null;
});
// Release the room lock in finally. Broadcast only after commit and unlock.
```

The helper commits on success, rolls back on SQL/runtime failure and closes the connection. Tomcat resets pool auto-commit on return. Do not close the shared connection inside a DAO or open independent connections for parts of the transaction. Do not nest inTransaction calls. State_version increments and activity writes belong in the service transaction. Background reranks must not count as human activity. A single JVM is assumed for room locks; horizontal scaling needs another coordination design.

Duplicate SQL error 1062 must be handled according to the operation, not turned into a blanket success. Desired-state voting (`upvoted: true/false`) is idempotent; duplicate adds never toggle an existing vote off. Connection/transaction errors should become generic API errors with details logged server-side. Do not include tokens, hashes, or DB credentials in logs or responses.

Guest-to-account migration belongs to Jonathan's transaction: update queue authors, votes and memberships from guest columns to user columns in the same UPDATE per row (to maintain XOR checks), resolve user/guest membership and vote collisions, remove any now-self votes, then remove the unused guest record. Retain history if login migrates into an existing account. Never delete the guest first while foreign keys still reference it.

## Servlet/session contract

Concrete servlets extend BaseApiServlet. It deliberately maps no routes. Its guards return boolean; return immediately on false. `readJson(request,response,Payload.class)` returns null after sending an error; return immediately on null. Validate required fields and business rules in the feature servlet/service after parsing.

- Session: `userId` is a positive Integer; guests use `guestId` String and `displayName` String. Identity helper returns `u:<id>` or `g:<id>`. Acting IDs come from the session.
- `requireParticipant` accepts either identity; it does **not** check room membership. `requireAuthenticatedUser` rejects missing/guest login with 401. `requireHost(request,response,room)` checks ownership against a server-loaded Room; perform it while holding the mutation lock. Service checks room open state and membership separately.
- JSON errors: `{"error":"NOT_HOST","message":"Only the host can perform this action."}`. Responses use UTF-8 JSON, no-store, and nosniff. `sendJson(...,204,...)` writes no body.
- PasswordUtil.hash/verify uses BCrypt cost 12. Rejects passwords beyond 72 UTF-8 bytes to avoid truncation; auth owner defines any stronger minimum/password UI rules. Current verify accepts jBCrypt `$2a$` hashes with cost 4–16; importing hashes from a different system needs explicit compatibility work.
- User's passwordHash and Spotify token fields are transient so default Gson excludes them. DAOs still access them through getters/setters; construct explicit public response DTOs rather than serializing a whole database row.
- Auth owner must rotate the HTTP session ID on successful login/registration, remove guest attributes after migration, and invalidate on logout. No servlet stores a connection or per-user data in fields.

CSRF flow to implement with the auth/frontend owners: GET `/api/me` calls `getOrCreateCsrfToken`, returning it for an existing participant; for an anonymous visitor it returns 401 with the csrfToken available in the JSON response. This is a proposed extension to the original error payload so the login page can obtain an anonymous-session token. Frontend sends `X-CSRF-Token` for POST/PUT/PATCH/DELETE. Feature routes explicitly call `requireCsrf` including login/register/guest/logout. Rotate/remove the token on privilege change and fetch it again. Spotify callback uses separately validated OAuth state rather than this header. None of these routes is implemented in Member 1.

Team should confirm exact `/api/me` anonymous token payload before integrating the login page. A dedicated CSRF bootstrap endpoint is an alternative if the team wants error responses to remain exactly two fields.

## Other agreements before merging

Use proposed WebSocket path `/ws/rooms/{roomId}` from section 3.6/Week 7; section 3.7 still says `/ws/room/{joinCode}`. Events proposed in 3.6: queueUpdated, playbackUpdated, membersUpdated, hostChanged, roomPaused, roomClosed. This foundation stores state_version but supplies no event serializer. Agree the payload structure and JSON field names with Connor and the UI owners.

Confirm package names, build format (Maven WAR versus existing Eclipse layout), routes shared between RoomServlet and QueueServlet, statistics/rejoin semantics, expiry policy, and final integration owner once the GitHub repository is available. The duplicated ClassScheduler example at the end of Week 4 is unrelated and was excluded.
