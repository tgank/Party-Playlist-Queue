# Development guide

Use the complete source package or team checkout when implementing a section. Read [CONTRIBUTING.md](../CONTRIBUTING.md), [the setup instructions](../README.md), [the handoff contract](handoff.md), and the actual shared Java/schema files before editing. Inspect the checkout for existing teammates' work and keep changes within your assigned section.

## Implementation brief

Identify the existing interfaces your section can call and dependencies whose interfaces are not agreed yet. Distinguish implemented source, reference-only code and proposed contracts. Verify imports, method signatures, routes and payloads against the checkout. For a missing cross-owner dependency, document the smallest explicit interface proposal and continue independent work. Test doubles belong in test sources.

Use scoped edits in shared files. Follow the session, SQL/transaction, per-room lock, CSRF, secret-handling and queue-state contracts in CONTRIBUTING.md. Report changed files, interfaces/dependencies, actual test results and remaining integration work when handing off a section.

## Section responsibilities

File names below describe intended ownership from Week 7; they do not imply those files already exist.

| Section | Responsibilities and integration boundaries |
| --- | --- |
| 2 — Jonathan: auth/guests | Implement UserDAO, RegisterServlet, LoginServlet, LogoutServlet, SessionServlet and login/register UI. Use existing User/GuestSession, PasswordUtil and BaseApiServlet. Keep userId as Integer and guestId as String; rotate session IDs and migrate guest references transactionally. Resolve anonymous CSRF bootstrap with the UI/integration owner before wiring mutations. Do not implement room lifecycle or Spotify OAuth. |
| 3 — Tali: Spotify | Implement SpotifyAuthServlet and SpotifyClient for OAuth state, callback, refresh, search and playback. Use User token fields server-side; coordinate save-token DAO methods with Jonathan. Coordinate search UI edits in room.js with its other owners. Provide explicit playback/search interfaces for services; do not take over queue ranking, room membership or host transfer logic. |
| 4 — Justine: rooms | Implement room lifecycle/invites, RoomDAO room/membership queries, RoomService create/join/leave/close, RoomServlet lifecycle routes, menu UI and room sharing panel. Use existing Room/RoomMembership and case-sensitive six-character codes. Preserve left_at history. Reserve host-control methods for Leen and summary queries for Member 8; coordinate shared RoomService/RoomDAO edits. |
| 5 — Ruth: queue/votes | Implement QueueDAO, QueueService rank/add/desired-state-vote behavior, and queue/upvote rendering. Use QUEUED, not WAITING; rank by votes plus floor(waitMinutes/5), then maximum-wait override and submission-time ties. Enforce no self-vote and duplicate-add-as-idempotent-upvote within one transaction. Coordinate the lock interface with Connor and playback/moderation methods with Leen; do not create another lock manager. |
| 6 — Connor: concurrency/live updates | Implement the shared room-lock facility, RoomSocket, 30-second scheduler and reconnecting WebSocket client. Share one lock for every room mutation; broadcast after commit/unlock. Coordinate exact lock/publisher interfaces with Ruth/Justine/Leen. Confirm route, event envelope and expiry policy before coding both server and client around them. Keep feature-specific queue/host rules with their owners. |
| 7 — Leen: host controls | Implement playback/moderation and disconnect/takeover methods in coordination with the owners of QueueServlet, QueueService and RoomService. Load current ownership/membership under the shared room lock; validate Premium/Spotify eligibility through Tali's agreed interface. Preserve queue and history, update host/status atomically, and coordinate external playback failure handling. Do not replace the lifecycle/ranking implementations or add a competing lock map. |
| 8 — summary/UI/integration; confirm owner | Implement summary UI, statistics queries with RoomDAO's owner, common.js/style.css, responsive accessibility and application integration tests. Use UserStats and membership/playback history; agree listening/rejoin accounting before calculating metrics. Establish shared route/JSON/event contracts with feature owners; do not silently rewrite their services. Keep full-team documentation packaging and contribution records attributable. |

## Implemented shared interfaces

Read these files in the current checkout for exact signatures. They are supplied by Member 1; feature service/DAO interfaces are not supplied.

| Source | Implemented entry points / meaning |
| --- | --- |
| `src/main/java/party/db/DBConnection.java` | static getConnection(); static inTransaction(TransactionWork<T>); overload accepting DataSource for testability. Work receives the shared Connection and may throw SQLException. |
| `src/main/java/party/util/PasswordUtil.java` | static hash(String); static verify(String plain, String hash). BCrypt and UTF-8 byte-length checks. |
| `src/main/java/party/servlet/BaseApiServlet.java` | sendJson(response,status,body); sendError(response,status,error,message); readJson(request,response,Class<T>); getLoggedInUserId(request); getGuestId(request); getSessionIdentity(request); requireParticipant(request,response); requireAuthenticatedUser(request,response); requireHost(request,response,Room); getOrCreateCsrfToken(request); requireCsrf(request,response). All are protected helpers; guards return boolean. |
| `src/main/java/party/model/` | User, GuestSession, Room, RoomMembership, Song, QueueEntry, Vote, UserStats; RoomStatus and PlaybackStatus enums. Beans have getters/setters. Room uses isActive()/setActive(boolean). No ranking, DAO, UI or membership authorization logic lives in these beans. |
| `database/schema.sql` | Canonical implemented columns, constraints, defaults and generated indexes. Read this instead of generating SQL from memory or the older design alone. |

The baseline WAR has no application endpoints, DAO classes, RoomService, QueueService, SpotifyClient, RoomSocket, or browser pages. Check the actual checkout: teammates may have added them since this handoff was created. A compiling skeleton is not a functioning music application.

## Agree on a dependency in a small, reviewable form

When two sections meet, share this filled-in block with the owner. Do not fabricate the owner's implementation or add empty production stubs that falsely report success.

```text
Status: PROPOSED / AGREED / IMPLEMENTED (choose one; provide evidence)
Provider owner and consumer owner:
Source file/package or HTTP method + path:
Exact Java signature or request/response example:
Actor/session identity and room-membership requirements:
Who acquires the room lock and owns the JDBC transaction/Connection:
Success, retry/idempotency and error behavior:
Commit/version/activity update and broadcast responsibility:
Test fixture or check both owners will run:
```

For service methods, spell out parameters, return type, nullability and checked exceptions. For JSON, agree field names/types and examples; avoid serializing arbitrary whole room/user objects. For WebSockets, agree event name, room ID, version and payload envelope with reconnect behavior. Current source documents propose these events but do not implement their final envelope.

## Completion note to send back

```text
Section/owner:
Files changed:
Public interfaces added or consumed:
Shared files touched and why:
Contract decisions: agreed versus still proposed:
Tests actually run and results:
Integration checks not run / missing dependencies:
Contribution summary and review status:
```

Keep Member 1 files and the build template intact until a coordinated change is needed. When the GitHub repository arrives, first reconcile its existing layout, package names and build; then merge this foundation once and have feature branches build against that shared revision.
