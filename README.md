# UpNext / Party Playlist Queue

UpNext is a CSCI 201 Team 4 web app. A Spotify-connected host creates a room, and guests and members join by code, link, or QR. Participants add and upvote songs. The server ranks the queue and sends live updates to everyone in the room. Hosts control playback and moderation, and registered users retain session statistics.

Queue entries display when they were added in each viewer's local time. The current host can select **Make host** next to another signed-in member in the room. That member must connect Spotify Premium and can then control playback on their own Spotify device.

Hosts can reorder upcoming songs in UpNext by dragging the handle or using the arrow buttons. UpNext controls which track plays next on Spotify. Manual order applies to the songs already in the queue, while new songs are ranked automatically behind them. Songs at the maximum wait limit still take priority. Select **Restore vote ranking** to return the whole queue to automatic ordering.

## Build

Use JDK 17 or newer and Maven 3.9 or newer. The build targets Java 17.

```sh
mvn clean verify
```

Deploy `target/PartyPlaylistQueue.war` with Apache Tomcat 10.1. The WAR contains the Java servlets and WebSocket server, plus the HTML, CSS, and JavaScript client. To use Eclipse, import this folder as an Existing Maven Project and select Java 17 and Tomcat 10.1 as the project and server runtimes.

## Deploy

1. Start MySQL 8.0.19 or newer and initialize a fresh database.

   ```sh
   mysql -u root -p < database/schema.sql
   ```

   In a MySQL administrator session, create an application user and grant access. Choose the MySQL account host that matches your setup and replace the password locally.

   ```sql
   CREATE USER 'partyqueue_app'@'localhost' IDENTIFIED BY 'REPLACE_LOCALLY';
   GRANT SELECT, INSERT, UPDATE, DELETE ON PartyMusicQueue.* TO 'partyqueue_app'@'localhost';
   ```

2. Copy [config/context.example.xml](config/context.example.xml) to `$CATALINA_BASE/conf/Catalina/localhost/PartyPlaylistQueue.xml`. Set the local JDBC URL and credentials there. Copy MySQL Connector/J 8.4.0 to `$CATALINA_BASE/lib` so Tomcat's JNDI connection pool can load the driver.
3. In the Spotify Developer Dashboard, register the exact callback URL `http://127.0.0.1:8080/PartyPlaylistQueue/api/spotify/callback` for this local deployment. Set the Spotify client ID and secret in the copied Tomcat context. Approve the Premium accounts used for hosting and backup takeover. Each host should have Spotify open on their playback device.
4. Copy the WAR to `$CATALINA_BASE/webapps` and start Tomcat. Open [the application](http://127.0.0.1:8080/PartyPlaylistQueue/). For a different port or public HTTPS deployment, update both the Tomcat context and Spotify Dashboard callback. Use HTTPS and Secure cookies for public deployments. Keep a single JVM to share the in-memory room locks and live connection registry.
5. Run `mysql -u partyqueue_app -p < database/verify.sql`. Register, log in, connect Spotify, and start a room. Join as a guest from a private window and confirm that queue updates appear in both windows. End the room and check the summaries.

Keep the populated Tomcat context outside source control. Use `database/schema.sql` for fresh setups only. Before updating an existing installation that predates manual queue ordering, apply [the host-order migration](database/migrations/001-host-queue-order.sql) once to its existing database. The connection pool uses UTC.

## Cloud hosting

The [Dockerfile](Dockerfile) builds the Java 17 WAR and starts a single Tomcat instance. The container requires a separate MySQL database.

1. Provision MySQL 8 and initialize an empty database with [database/schema.sql](database/schema.sql). If the provider assigns a database name, select the assigned database in the client and omit the opening `CREATE DATABASE` and `USE` statements. Use the provider-issued application credentials or create an application account with the grants listed above.
2. Build one web service from the Dockerfile and expose HTTP port `8080` through the host's HTTPS ingress. The landing page and HTTP health check are available at `/PartyPlaylistQueue/`. The ingress must support WebSockets for live room updates.
3. Set these runtime variables in the service. Use a private database hostname when available. For a database on a separate public network, use certificate and hostname verification. Set `UPNEXT_DB_CA_PEM` to the provider's CA certificate and leave the SSL parameters out of the JDBC URL, or use `sslMode=VERIFY_IDENTITY` when the server's CA is already in Java's trust store.

   | Variable | Value |
   | --- | --- |
   | `UPNEXT_JDBC_URL` | `jdbc:mysql://DB_HOST:3306/PartyMusicQueue?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&preserveInstants=true` |
   | `UPNEXT_DB_USER` | Application database user |
   | `UPNEXT_DB_PASSWORD` | Application database password |
   | `SPOTIFY_CLIENT_ID` | Team app Client ID |
   | `SPOTIFY_CLIENT_SECRET` | Team app Client Secret |
   | `SPOTIFY_REDIRECT_URI` | `https://APP_HOST/PartyPlaylistQueue/api/spotify/callback` |

4. Add the exact HTTPS callback to the team app's Spotify Developer Dashboard. Test a new Spotify connection and verify live room updates in a second browser. Keep credentials in the provider's runtime variables.

## Tests

- `mvn clean verify` runs the JUnit suite and packages the WAR. The host DAO tests require a disposable MySQL database and the `HOST_DAO_TEST_*` variables described in [the host controls handoff](docs/host-controls.md).
- The statistics DAO suite uses a separate schema named `PartyMusicQueue_statistics_test`. Load the schema there and set `STATISTICS_DAO_TEST_URL`, `STATISTICS_DAO_TEST_USER`, and `STATISTICS_DAO_TEST_PASSWORD`.
- `node --test tests/*.cjs` runs the browser-side queue and WebSocket tests.
- `MYSQL_TEST_SOCKET=/absolute/path/to/test-mysql.sock python3 tests/schema_test.py` runs the schema tests on an isolated MySQL instance with the schema loaded.
- [The Week 5 reference tests](tests/reference/README.md) exercise the original in-memory design separately. The assembled app uses the MySQL-backed services.

The final app uses `/api/rooms/*`, `/api/host/*`, and `/ws/rooms/{roomId}`. Mutations use the session's CSRF token from `GET /api/me`. The room scheduler reranks waiting entries every 30 seconds and closes expired rooms. The playback monitor checks the host's player and advances the queue when it detects a finished track.

Room listening totals estimate overlap between playback timestamps and membership. Spotify eligibility uses the account's stored connection. Spotify enforces Premium playback when a player action is attempted.
