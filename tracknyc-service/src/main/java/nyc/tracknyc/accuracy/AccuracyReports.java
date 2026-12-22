package nyc.tracknyc.accuracy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import nyc.live.core.state.LatestStateStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Hands the accuracy report from the ingest process, which measures it, to whichever process
 * serves the API. Ingest computes it on a schedule and shares it through the state store; requests
 * only ever read a finished report, so their number does not affect feed processing.
 */
public class AccuracyReports {

    public record Report(Instant since, List<AccuracyTracker.Row> rows) {
    }

    static final String DOCUMENT = "accuracy";
    /** How long a push instance serves its copy before asking the store again. */
    static final Duration REFRESH = Duration.ofSeconds(10);

    private static final Logger log = LoggerFactory.getLogger(AccuracyReports.class);

    private final AccuracyTracker tracker;
    private final LatestStateStore<?> store;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Duration ttl;
    private final boolean measuresHere;
    private final Instant since;
    private volatile Report current;
    private Instant readAt = Instant.MIN;

    public AccuracyReports(AccuracyTracker tracker, LatestStateStore<?> store, ObjectMapper mapper, Clock clock,
                           Duration ttl, boolean measuresHere) {
        this.tracker = tracker;
        this.store = store;
        this.mapper = mapper;
        this.clock = clock;
        this.ttl = ttl;
        this.measuresHere = measuresHere;
        this.since = clock.instant();
        this.current = new Report(since, List.of());
    }

    /** Recomputes and shares the report; does nothing in a process that does not ingest feeds. */
    public void publish() {
        if (!measuresHere) {
            return;
        }
        Report report = new Report(since, tracker.report());
        current = report;
        try {
            store.putDocument(DOCUMENT, mapper.writeValueAsString(report), ttl);
        } catch (JsonProcessingException e) {
            log.error("cannot serialise the accuracy report", e);
        } catch (RuntimeException e) {
            log.warn("cannot share the accuracy report: {}", e.toString());
        }
    }

    public Report current() {
        if (!measuresHere) {
            refresh();
        }
        return current;
    }

    private synchronized void refresh() {
        Instant now = clock.instant();
        if (now.isBefore(readAt.plus(REFRESH))) {
            return;
        }
        readAt = now;
        try {
            Optional<String> json = store.getDocument(DOCUMENT);
            current = json.isPresent() ? mapper.readValue(json.get(), Report.class) : new Report(since, List.of());
        } catch (JsonProcessingException e) {
            log.warn("unreadable accuracy report: {}", e.getOriginalMessage());
        } catch (RuntimeException e) {
            // Store down: keep serving the last copy.
            log.warn("cannot read the accuracy report: {}", e.toString());
        }
    }
}
