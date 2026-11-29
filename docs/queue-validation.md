# Validation

Prepared against the uploaded Week 6 Deployment Document and the current Week 4 Detailed Design, Week 3 Technical Specifications, and Week 2 High Level Requirements read for this request.

## Executed successfully

- Compiled the four core Java files and both Java test runners with the available OpenJDK 21 compiler using `-source 17 -target 17 -Xlint:all`. The installed runtime lacks release-17 system signatures, so `--release 17` was unavailable. Compilation emitted the expected source/system-modules-path warning. The implementation uses Java 17 language features and APIs; it still needs a build on the group's actual JDK 17.
- Executed QueueRankingTest on the available Java 21 runtime: **15 checks passed**. Includes five-minute boundaries, exact maximum-wait boundary, overdue FIFO, score/time/ID ties, configurable wait limits, future timestamp clamping, exclusion of playback/history rows, non-mutating sort, and participant validation.
- Passed `node --check` for room.js.
- Executed `node tests/room.test.cjs`: passed tests covering context-path URLs, disabled self-vote buttons, safe text rendering, PUT desired-state payloads, CSRF header, same-origin session use, vote state changes, keyboard focus restoration, duplicate-add notices, stale GET invalidation, missing CSRF handling, and teardown.

## Requires the actual project/environment

- MySQL integration runner was **compiled but not executed**. No MySQL server or Connector/J dependency was available here. Run it against a disposable queue_engine_test database using the real table definitions.
- The optional integration/QueueHttpHandler.java was **not compiled** here; Gson/Jakarta dependencies were unavailable. Compile it inside the group project and verify servlet mapping, session keys, CSRF, and JSON handling there.
- Tomcat deployment, JDK 17 runtime verification, Spotify resolver integration, live WebSocket updates, one-second synchronization, and the group's JUnit suite remain to be run in the actual application.
- No GitHub repository was provided, so these files have not been committed, pushed, or tested against teammates' current code.

The ZIP is a queue implementation and integration package, not a standalone deployable WAR or the complete team application.
