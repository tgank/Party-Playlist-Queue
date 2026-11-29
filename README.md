# UpNext / Party Playlist Queue — database foundation

Kenzie's Member 1 contribution for CSCI 201 Team 4. Implements the shared MySQL schema, Tomcat connection-pool access, BCrypt helpers, row models, and servlet helpers. This is a compilable foundation for teammates' features; the application routes, DAOs, Spotify integration, UI and WebSockets belong to their assigned owners.

Start with [the chronological review](docs/project-review.md) for project context, then [the handoff contract](docs/handoff.md) for integration details and decisions needing team agreement.

## Team development

Start with [the development guide](docs/development-guide.md) and [contributor guidelines](CONTRIBUTING.md) for section responsibilities, shared interfaces and integration rules. Check actual source before implementing your assigned section.

## Build

Requires JDK 17+ and Maven 3.9+. Compiles for Java 17.

```sh
mvn clean verify
```

Output: `target/PartyPlaylistQueue.war`. Eclipse: Import → Existing Maven Projects, select this folder, then target Tomcat 10.1 and JDK 17. There is no landing page yet: the UI owner supplies `login.html` and the feature owners supply servlet mappings.

## Database and Tomcat

1. Start a MySQL 8.0.16+ instance. For a **new installation**, run `mysql -u root -p < database/schema.sql`. This creates `PartyMusicQueue` with eight tables. Existing databases need reviewed migration scripts; do not rerun this file as an upgrade.
2. Create a local application account using an administrator connection:

   ```sql
   CREATE USER 'partyqueue_app'@'localhost' IDENTIFIED BY 'REPLACE_LOCALLY';
   GRANT SELECT, INSERT, UPDATE, DELETE ON PartyMusicQueue.* TO 'partyqueue_app'@'localhost';
   ```

3. Copy `config/context.example.xml` to `$CATALINA_BASE/conf/Catalina/localhost/PartyPlaylistQueue.xml`. Replace the database credentials locally. Put MySQL Connector/J **8.4.0** in `$CATALINA_BASE/lib`. The driver is `provided` in Maven because Tomcat's shared pool must load it. Do not commit the populated configuration.
4. Copy the built WAR to Tomcat's `webapps` directory and restart Tomcat. Its context root is `/PartyPlaylistQueue`. No DB connection is opened until a feature checks one out.
5. Run `mysql -u partyqueue_app -p < database/verify.sql`. Review the table/constraint counts and zero-violation results. An administrator may be needed to inspect all metadata in restricted environments.

Tomcat owns a pool of at most 20 connections. Its configured JDBC sessions use UTC. Enable Secure session cookies and HTTPS in the final hosted environment; the local HTTP setup only sets HttpOnly cookies. Secrets stay server-side. See [Tomcat's JNDI datasource documentation](https://tomcat.apache.org/tomcat-10.1-doc/jndi-datasource-examples-howto.html).

## Validate the schema independently

`mvn test` runs 19 Java unit tests without a running database. Real MySQL tests are separate and require an isolated instance with the schema already loaded:

```sh
MYSQL_TEST_SOCKET=/absolute/path/to/test-mysql.sock python3 tests/schema_test.py
```

The 19 schema tests use transactions and roll back all fixtures. Use an otherwise empty test schema; never point them at a shared environment. Optional variables: `MYSQL_TEST_USER`, `MYSQL_TEST_CLIENT`; the MySQL client's `MYSQL_PWD` environment variable can supply a test password. No credentials are included in this repository.

See [validation evidence and limits](docs/validation.md). The supplied Week 5 reference tests are not production integration tests.
