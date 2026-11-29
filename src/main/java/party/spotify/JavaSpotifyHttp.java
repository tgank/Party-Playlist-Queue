package party.spotify;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * Real implementation of SpotifyHttp using Java 11+'s built-in HttpClient.
 * No extra JAR needed. HttpClient is thread-safe, so one instance is shared
 * by every Tomcat request thread.
 *
 * Timeouts are short on purpose: Leen's HostService calls play()/pause()
 * while holding the room lock and a DB transaction, so a slow Spotify must
 * fail fast instead of freezing the room. Worst case for one play():
 * refresh (4s) + play (4s) + device lookup (4s) + retry (4s) = 16s;
 * the normal case is one call of about 200 ms.
 */
public class JavaSpotifyHttp implements SpotifyHttp {

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build();

    @Override
    public Response send(String method, String url, Map<String, String> headers, String body)
            throws IOException {
        HttpRequest.BodyPublisher publisher = (body == null)
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body);

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(4))
            .method(method, publisher);
        headers.forEach(builder::header);

        try {
            HttpResponse<String> res = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            long retryAfter = res.headers().firstValue("Retry-After")
                .map(JavaSpotifyHttp::parseLongOrZero).orElse(0L);
            return new Response(res.statusCode(), res.body(), retryAfter);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while calling Spotify", e);
        }
    }

    private static long parseLongOrZero(String s) {
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return 0; }
    }
}
