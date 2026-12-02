package party.spotify;

import javax.naming.InitialContext;
import javax.naming.NamingException;

/**
 * Spotify app settings, read the same way Kenzie's DBConnection reads the
 * database: from the Tomcat context file that lives OUTSIDE the repository
 * ($CATALINA_BASE/conf/Catalina/localhost/PartyPlaylistQueue.xml), so the
 * client secret is never committed.
 *
 * Add these three lines inside <Context> in that file (see
 * docs/spotify-context-snippet.xml):
 *
 *   <Environment name="spotify/clientId"     type="java.lang.String" value="..." override="false"/>
 *   <Environment name="spotify/clientSecret" type="java.lang.String" value="..." override="false"/>
 *   <Environment name="spotify/redirectUri"  type="java.lang.String"
 *       value="http://127.0.0.1:8080/PartyPlaylistQueue/api/spotify/callback" override="false"/>
 *
 * Environment variables SPOTIFY_CLIENT_ID / SPOTIFY_CLIENT_SECRET /
 * SPOTIFY_REDIRECT_URI override them (handy in Eclipse launch configs).
 *
 * The redirect URI must match the Developer Dashboard EXACTLY and use
 * 127.0.0.1, never localhost.
 */
public final class SpotifyConfig {

    static final String JNDI_PREFIX = "java:comp/env/spotify/";
    public static final String DEFAULT_REDIRECT_URI =
        "http://127.0.0.1:8080/PartyPlaylistQueue/api/spotify/callback";

    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;

    public SpotifyConfig(String clientId, String clientSecret, String redirectUri) {
        this.clientId = require(clientId, "spotify/clientId or SPOTIFY_CLIENT_ID");
        this.clientSecret = require(clientSecret, "spotify/clientSecret or SPOTIFY_CLIENT_SECRET");
        this.redirectUri = require(redirectUri, "spotify/redirectUri or SPOTIFY_REDIRECT_URI");
    }

    public static SpotifyConfig load() {
        return new SpotifyConfig(
            pick("SPOTIFY_CLIENT_ID", "clientId"),
            pick("SPOTIFY_CLIENT_SECRET", "clientSecret"),
            orDefault(pick("SPOTIFY_REDIRECT_URI", "redirectUri"), DEFAULT_REDIRECT_URI));
    }

    public String getClientId() { return clientId; }
    public String getClientSecret() { return clientSecret; }
    public String getRedirectUri() { return redirectUri; }

    private static String pick(String envName, String jndiName) {
        String env = System.getenv(envName);
        if (env != null && !env.isBlank()) return env;
        InitialContext context = null;
        try {
            context = new InitialContext();
            Object value = context.lookup(JNDI_PREFIX + jndiName);
            return value instanceof String ? (String) value : null;
        } catch (NamingException e) {
            return null;
        } finally {
            if (context != null) {
                try { context.close(); } catch (NamingException ignored) { /* lookup finished */ }
            }
        }
    }

    private static String orDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value;
    }

    private static String require(String value, String name) {
        if (value == null || value.isBlank() || "REPLACE_LOCALLY".equals(value.trim())) {
            throw new IllegalStateException("Missing Spotify setting: " + name
                + ". Add it to the Tomcat context file (see config/context.example.xml).");
        }
        return value.trim();
    }

    @Override
    public String toString() {
        return "SpotifyConfig[clientId=" + clientId + ", clientSecret=***, redirectUri=" + redirectUri + "]";
    }
}
