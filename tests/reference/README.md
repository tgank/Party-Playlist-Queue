# Party Playlist Queue: white-box testing code

This is a design-derived Java 17 reference core with 57 executable white-box tests. The supplied files did not contain the team's application source. Passing this suite verifies the included core, not the deployed application. The plan identifies P01-P26 integration tests that are not implemented or executed here.

## Run

Requires Java 17 with the `jdk.compiler` module (normally provided by a JDK).

macOS/Linux: `sh run-tests.sh`

Windows Command Prompt: `run-tests.cmd`

Eclipse: use Java 17, add `src` and `test` as source folders, and run `party.WhiteBoxTests` as a Java Application.

Success: `RESULT: 57 passed; 0 failed`. Failures exit nonzero. No JUnit, Maven, account credentials or network connection is required. Assertions work without `-ea`.

## Contents

- `src/party/PartyCore.java`: ranking, add/vote, playback state, host disconnect/claim, settings, leave, expiry, per-room locks.
- `test/party/WhiteBoxTests.java`: actual reference-core code is exercised using a fake clock, recording playback gateway and publish callback.
- `TEST_CASES.md`: inputs and expected results, mapped by WB identifiers.
- `TEST_RESULTS.txt`: observed execution result and unexecuted scope.

## Integrate with the project

1. Keep a copy of the original tests as a baseline.
2. Replace the fixture's PartyCore construction with adapters around the real QueueService and RoomService. Translate IDs, statuses and exceptions; keep test expectations independent of implementation calculations.
3. Keep fake Clock, playback and publisher dependencies injectable. Exercise the real service methods; do not stub methods under test or duplicate their algorithms in assertions.
4. Add servlet tests using real session fixtures and MySQL DAO tests in an isolated schema. Assert rollback and connection cleanup with injected failures. Implement P01-P26 from the document.
5. Add JUnit/JaCoCo in the team's build if desired; the portable runner does not generate coverage reports. Repeat concurrency scenarios for stress validation.

## Explicit limitations and policies

This reference uses in-memory collections and one lock per Room. It does not implement JDBC transactions, OAuth, authentication servlets, browser UI, WebSockets, search, summaries, persistent storage or real Spotify playback. The ranking function is invoked on demand; the production scheduler/event serializer must request ranked state after mutations.

The vote API sets a desired boolean, rather than toggling on retry. Duplicate self-add rejects as SELF_VOTE, following design section 3.6. QUEUED matches the SQL/API terminology for pseudocode WAITING. Age points use integer seconds/300; max wait applies at equality. Exact timestamp ties retain input order (the design specifies no further tie-breaker).

Expiry is provisional: hostless pause >=10 minutes, idle >=12 hours, or no members/current/queued song idle >=30 minutes. The design contains competing expiry descriptions; confirm before integration.

Playback failure is tested before local status changes. This is not proof of rollback for JDBC or recovery after an uncertain external response. Token refresh, transfer failures and post-commit notification failures need the application tests. The plan calls out host nullability, author deletion constraints, statistics schema, WebSocket route and code collation conflicts.

The assignment asks for multiple testing types. This package is the requested white-box portion and a unit/regression baseline; complete the black-box and integration portions with the actual application.
