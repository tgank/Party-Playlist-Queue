package party.spotify;

import java.io.IOException;
import java.util.Map;

/**
 * The only thing that actually talks to the network.
 *
 * SpotifyClient depends on this interface instead of calling HttpClient
 * directly, so JUnit tests can plug in a fake that records every call and
 * returns canned Spotify responses. That is how the tests prove things like
 * "exactly one gateway call per success" (P11) and "search sends the
 * current host's token" (P09) without a real Spotify account.
 */
public interface SpotifyHttp {

    /**
     * @param method  "GET", "PUT", "POST"
     * @param url     full URL including query string
     * @param headers request headers (Authorization, Content-Type)
     * @param body    request body, or null for none
     */
    Response send(String method, String url, Map<String, String> headers, String body)
        throws IOException;

    /** Status code + body text. retryAfterSeconds comes from Spotify's Retry-After header on 429. */
    final class Response {
        public final int status;
        public final String body;
        public final long retryAfterSeconds;

        public Response(int status, String body) {
            this(status, body, 0);
        }

        public Response(int status, String body, long retryAfterSeconds) {
            this.status = status;
            this.body = body == null ? "" : body;
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }
}
