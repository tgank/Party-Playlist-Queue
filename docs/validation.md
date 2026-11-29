# Validation evidence

Run date: November 25, 2026, America/Chicago.

| Check | Result | Scope |
| --- | --- | --- |
| `mvn clean verify` | Passed; WAR built successfully | Java 17 target compilation, Java tests and WAR packaging |
| Java helper tests | 19 tests: all passed | 5 transaction tests, 11 servlet/helper tests, 3 password tests |
| `MYSQL_TEST_SOCKET=... python3 tests/schema_test.py` | 19 tests: all passed | Real MySQL 8.0.46 constraints and rollback, isolated temporary instance |
| `database/verify.sql` | Eight tables, 11 CHECKs, 14 foreign keys, 10 unique constraints; zero queried violations | New empty schema, not a production data migration |
| Original `party.WhiteBoxTests` | 57 passed, zero failed | Existing design-derived in-memory PartyCore, compiled/run separately from this project |

Java execution environment: Oracle JDK 25.0.4.1, compiler `--release 17`; Maven 3.9.9 downloaded into temporary storage with a temporary dependency cache. Java 17 runtime execution still needs to be checked in the team's actual environment. Declared dependencies: Jakarta Servlet 6.0.0 (provided), Connector/J 8.4.0 (provided by Tomcat), Gson 2.10.1, jBCrypt 0.4, JUnit Jupiter 5.11.4 (test).

Schema was initialized in a newly created temporary MySQL instance, separate from existing databases, reached only through a local socket. The initial sandboxed MySQL initialization crashed; initialization and tests succeeded outside the sandbox in the separate test directory. No personal or shared database was modified. Test instance is stopped after verification.

The WAR is a foundation without application route mappings or UI. No live Tomcat/JNDI checkout, browser journey, Spotify call, scheduler, WebSocket broadcast or teammates' service integration was tested. Transaction-helper unit tests use JDBC interface doubles to verify commit/rollback/close; MySQL tests exercise actual relational behavior separately. The full application's black-box, DAO transaction, guest migration, concurrency and playback-recovery tests remain for feature/integration owners.

`schema.sql` is for fresh installations; migration/rollback of existing deployments has not been implemented or verified. No Spotify or database secrets are in the project.
