package nyc.tracknyc.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import nyc.tracknyc.config.TrackNycProperties;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Per-client-IP token bucket on {@code /api/**} (the SSE stream is limited by the gateway's
 * connection cap instead). Answers 429 with Retry-After when a client exceeds its budget.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private final TrackNycProperties.RateLimit cfg;
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public RateLimitFilter(TrackNycProperties.RateLimit cfg) {
        this.cfg = cfg;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !cfg.isEnabled() || !uri.startsWith("/api/") || uri.startsWith("/api/stream");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long now = System.nanoTime();
        if (buckets.size() > 50_000) {
            buckets.entrySet().removeIf(e -> e.getValue().isFull(now)); // forget idle clients
        }
        TokenBucket bucket = buckets.computeIfAbsent(clientKey(request),
                k -> new TokenBucket(cfg.getRequestsPerSecond(), cfg.getBurst(), now));
        if (!bucket.tryAcquire(now)) {
            response.setStatus(429);
            response.setHeader("Retry-After", Long.toString(Math.max(1, bucket.secondsUntilToken())));
            response.setContentType("application/json");
            response.getWriter().write("{\"error\":\"rate limit exceeded\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    /**
     * The client address to rate-limit on.
     *
     * <p>Each trusted proxy in front of the app appends the address it received the request from
     * to {@code X-Forwarded-For}, so with {@code hops} trusted proxies the real client is the
     * {@code hops}-th entry from the right. Everything to the left of it was supplied by the
     * client and is ignored: taking the left-most entry would let anyone mint a fresh bucket per
     * request by sending their own header. Example, CloudFront then ALB ({@code hops = 2}):
     * {@code "spoofed, client, cloudfront-edge"} resolves to {@code client}.
     *
     * <p>If the header has fewer entries than expected, the left-most one is the best available
     * (the request skipped an outer proxy, which the network layer should prevent). With
     * {@code hops = 0} the header is ignored entirely.
     */
    String clientKey(HttpServletRequest request) {
        int hops = cfg.getForwardedForHops();
        if (hops > 0) {
            String xff = request.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                String[] entries = xff.split(",");
                String candidate = entries[Math.max(0, entries.length - hops)].trim();
                if (!candidate.isEmpty()) {
                    return candidate;
                }
            }
        }
        return request.getRemoteAddr();
    }
}
