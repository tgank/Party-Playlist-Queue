package party.live;

import com.partyqueue.queue.QueueHttpHandler;
import jakarta.servlet.*;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.*;
import java.io.IOException;
import party.spotify.*;

// This branch has no rooms dispatcher. Leave all other room URLs to the application.
@WebFilter("/api/rooms/*")
public final class QueueRoutes implements Filter {
    private QueueHttpHandler handler;

    @Override public void init(FilterConfig config) {
        var runtime = (RoomRuntime) config.getServletContext().getAttribute(RoomRuntime.KEY);
        handler = new QueueHttpHandler(runtime.queue, (room, track) ->
            new SpotifySongResolver(SpotifyClient.getInstance()).resolveAndStore(room, track));
    }

    @Override public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var req = (HttpServletRequest) request;
        String uri = req.getRequestURI();
        String prefix = req.getContextPath() + "/api/rooms";
        if (!uri.startsWith(prefix) || !handler.handle(req, (HttpServletResponse) response,
                uri.substring(prefix.length()))) chain.doFilter(request, response);
    }
}
