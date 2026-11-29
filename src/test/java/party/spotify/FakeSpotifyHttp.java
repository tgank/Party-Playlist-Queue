package party.spotify;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/**
 * Pretend Spotify for unit tests. Records every request and answers with
 * canned responses, so tests run with no internet and no real account.
 *
 *   fake.on("GET", "https://api.spotify.com/v1/search", new Response(200, json));
 *   fake.callsTo("PUT", ".../me/player/pause")  -> how many times it was called
 *
 * Other sections can reuse this to test code that calls SpotifyClient.
 */
public class FakeSpotifyHttp implements SpotifyHttp {

    public static final class Call {
        public final String method, url, body;
        public final Map<String, String> headers;
        Call(String method, String url, Map<String, String> headers, String body) {
            this.method = method; this.url = url; this.headers = headers; this.body = body;
        }
        public String bearerToken() {
            String h = headers.get("Authorization");
            return h != null && h.startsWith("Bearer ") ? h.substring(7) : null;
        }
    }

    private static final class Route {
        final String method, urlPrefix;
        final Deque<Object> answers = new ArrayDeque<>();   // Response or IOException
        Route(String method, String urlPrefix) { this.method = method; this.urlPrefix = urlPrefix; }
    }

    private final List<Route> routes = new ArrayList<>();
    private final List<Call> calls = new ArrayList<>();
    private volatile long delayMillis = 0;

    /** Answers for requests whose URL starts with urlPrefix. The last answer repeats forever. */
    public synchronized FakeSpotifyHttp on(String method, String urlPrefix, Object... answers) {
        Route r = new Route(method, urlPrefix);
        for (Object a : answers) r.answers.add(a);
        routes.add(0, r);   // newest route wins, so tests can override
        return this;
    }

    /** Makes every call slow, to force threads to overlap in concurrency tests. */
    public void setDelayMillis(long ms) { this.delayMillis = ms; }

    @Override
    public Response send(String method, String url, Map<String, String> headers, String body) throws IOException {
        Object answer;
        synchronized (this) {
            calls.add(new Call(method, url, Map.copyOf(headers), body));
            answer = null;
            for (Route r : routes) {
                if (r.method.equals(method) && url.startsWith(r.urlPrefix)) {
                    answer = r.answers.size() > 1 ? r.answers.poll() : r.answers.peek();
                    break;
                }
            }
        }
        if (delayMillis > 0) {
            try { Thread.sleep(delayMillis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        if (answer == null) return new Response(500, "{\"error\":{\"status\":500,\"message\":\"no fake route for " + method + " " + url + "\"}}");
        if (answer instanceof IOException) throw (IOException) answer;
        return (Response) answer;
    }

    public synchronized List<Call> calls() { return new ArrayList<>(calls); }

    public synchronized long callsTo(String method, String urlPrefix) {
        return calls.stream().filter(c -> c.method.equals(method) && c.url.startsWith(urlPrefix)).count();
    }

    public synchronized Call lastCallTo(String method, String urlPrefix) {
        for (int i = calls.size() - 1; i >= 0; i--) {
            Call c = calls.get(i);
            if (c.method.equals(method) && c.url.startsWith(urlPrefix)) return c;
        }
        return null;
    }
}
