# Contributing to UpNext

This repository starts with Kenzie's Member 1 database/core contribution. It is a partial team application. Work within your assigned section; do not implement the other seven sections just because their code is absent.

## Read before editing

1. Read `README.md`, `docs/development-guide.md`, and `docs/handoff.md`.
2. Inspect the current checkout and any directory-specific contributor instructions. The eventual team repository may already have different packages, build files or completed features.
3. Read the actual schema, shared model classes and BaseApiServlet signatures you will use. Documentation is context; source files are the implemented contract. `docs/project-review.md` links the original requirements.
4. Identify your assigned feature and owned files. For missing dependencies, describe the exact interface needed and continue independent work. Never silently generate a second implementation of another member's component.

## Shared compatibility rules

- Baseline: Java 17, Tomcat 10.1, `jakarta.servlet`, MySQL 8.0.16+, Gson, jBCrypt. Current layout is Maven WAR with packages under `party`. Inspect the real team checkout before assuming this layout is final.
- Reuse `party.db.DBConnection`, `party.util.PasswordUtil`, `party.model.*`, and `party.servlet.BaseApiServlet`. Do not introduce another connection pool, password scheme, schema or base servlet.
- Database: `PartyMusicQueue`; persist queue status `QUEUED`, never `WAITING`. Room states are `ACTIVE`, `PAUSED_NO_HOST`, `CLOSED`. Read the actual CHECK constraints before updates.
- Sessions use Integer `userId`, or String `guestId` and `displayName`. Session identity format is `u:<id>` or `g:<id>`. Obtain actor identity from the session, never client-supplied actor IDs.
- Base servlet guards return boolean. Return immediately on false. `readJson` returns null after an error; return immediately on null. Participant identity is not proof of room membership.
- State-changing feature routes must call CSRF validation. The bootstrap route/payload is still proposed: see `docs/handoff.md`. OAuth callbacks validate OAuth state separately.
- Never expose password hashes or Spotify tokens. User secret fields are transient for Gson; use explicit public DTOs. Never commit populated configuration or credentials.
- Use PreparedStatement parameters. Pass ONE Connection through every DAO in a multi-write transaction. Only the outer transaction owns commit/rollback/close. Do not nest transaction helpers.
- Share Connor's per-room lock for all room mutations. Commit, release the lock in finally, then broadcast. Do not invent a competing lock map. Do not perform slow external I/O while holding a DB connection/transaction without an agreed recovery strategy.
- Votes set desired state (`upvoted` boolean), rather than blindly toggling on retry. Duplicate additions do not remove votes. Service logic must check membership, self-votes, queue status and host eligibility.
- Leaving preserves identities, queued songs and historical memberships; set `left_at`. Referenced identity deletion is restricted by the schema.
- Store/map DATETIME values as UTC LocalDateTime. JSON timestamps from the shared Gson end in `Z`. Read the schema for nullability and generated columns; never insert generated columns.

## Ownership and unresolved decisions

The ownership table in `docs/handoff.md` is the starting point. RoomService, QueueService, RoomDAO and room.js have multiple contributors. Coordinate method/route responsibilities and use scoped edits; do not replace those entire files. Preserve existing collaborators' changes.

Shared schema/models/base helpers/build changes affect everyone. If a feature needs a contract change, record the exact proposed change, affected consumers and migration/compatibility impact in the handoff. Implement it only when authorized by the assigned scope or the team's agreed contract. Continue work that does not depend on that decision. Never label a proposal as already implemented.

Unresolved: final repo packages/build, anonymous CSRF bootstrap, WebSocket payload structure, expiry policy, rejoin/listening statistics, exact cross-owner service methods and the eighth integration owner. `/ws/rooms/{roomId}` is the proposed route; an alternate path exists in the original design. Avoid hardcoding a guessed resolution in multiple components.

## Validation and handoff

Run relevant checks for the changed feature. `mvn clean verify` builds the foundation and runs Java helper tests. Schema checks: `MYSQL_TEST_SOCKET=/path/to/isolated.sock python3 tests/schema_test.py`, after loading the schema in that isolated instance. Do not target a shared/personal database. No default socket is selected by the test script.

The Week 5 PartyCore and 57 tests are an in-memory reference, not production integration proof. Do not copy those feature implementations into this app as a shortcut. Do not claim unrun browser, Spotify, WebSocket or concurrency checks passed.

At completion, list files changed, public interfaces used/added, unresolved dependencies or proposed contracts, and tests actually run with their results. Distinguish implemented behavior from planned integration work.
