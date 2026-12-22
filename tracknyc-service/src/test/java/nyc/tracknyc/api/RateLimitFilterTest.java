package nyc.tracknyc.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import nyc.tracknyc.config.TrackNycProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {

    private static RateLimitFilter filter(int hops) {
        TrackNycProperties.RateLimit cfg = new TrackNycProperties.RateLimit();
        cfg.setForwardedForHops(hops);
        cfg.setRequestsPerSecond(1);
        cfg.setBurst(2);
        return new RateLimitFilter(cfg);
    }

    private static MockHttpServletRequest request(String remoteAddr, String xff) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/trains");
        req.setRemoteAddr(remoteAddr);
        if (xff != null) {
            req.addHeader("X-Forwarded-For", xff);
        }
        return req;
    }

    @Test
    void zeroHopsIgnoresTheHeader() {
        assertEquals("10.0.0.5", filter(0).clientKey(request("10.0.0.5", "1.2.3.4")));
    }

    @Test
    void oneHopTakesTheEntryNginxAppended() {
        // Client sent "6.6.6.6" itself; nginx appended the real socket address.
        assertEquals("203.0.113.7", filter(1).clientKey(request("172.18.0.3", "6.6.6.6, 203.0.113.7")));
    }

    @Test
    void twoHopsTakesTheEntryCloudFrontAppendedNotTheAlbOne() {
        String xff = "6.6.6.6, 203.0.113.7, 130.176.1.1"; // spoofed, client (by CloudFront), edge (by ALB)
        assertEquals("203.0.113.7", filter(2).clientKey(request("10.0.1.20", xff)));
    }

    @Test
    void spoofedLeftEntriesDoNotChangeTheKey() {
        RateLimitFilter f = filter(2);
        String a = f.clientKey(request("10.0.1.20", "1.1.1.1, 203.0.113.7, 130.176.1.1"));
        String b = f.clientKey(request("10.0.1.20", "9.9.9.9, 8.8.8.8, 203.0.113.7, 130.176.1.1"));
        assertEquals(a, b);
    }

    @Test
    void shortHeaderFallsBackToLeftMostEntry() {
        assertEquals("203.0.113.7", filter(2).clientKey(request("10.0.1.20", "203.0.113.7")));
    }

    @Test
    void missingOrBlankHeaderFallsBackToSocketAddress() {
        assertEquals("10.0.1.20", filter(2).clientKey(request("10.0.1.20", null)));
        assertEquals("10.0.1.20", filter(2).clientKey(request("10.0.1.20", "  ")));
        assertEquals("10.0.1.20", filter(1).clientKey(request("10.0.1.20", "1.1.1.1, ")));
    }

    @Test
    void negativeHopsRejected() {
        TrackNycProperties.RateLimit cfg = new TrackNycProperties.RateLimit();
        assertThrows(IllegalArgumentException.class, () -> cfg.setForwardedForHops(-1));
    }

    @Test
    void spoofingCannotEscapeTheBucket() throws Exception {
        RateLimitFilter f = filter(1);
        int rejected = 0;
        for (int i = 0; i < 10; i++) {
            MockHttpServletResponse res = new MockHttpServletResponse();
            // A fresh spoofed left-most entry each time, same real client appended by the proxy.
            f.doFilter(request("172.18.0.3", "6.6.6." + i + ", 203.0.113.7"), res, new MockFilterChain());
            if (res.getStatus() == 429) {
                rejected++;
            }
        }
        assertEquals(8, rejected, "burst of 2, then every request in the same instant is limited");
    }
}
