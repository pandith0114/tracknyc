package nyc.tracknyc.accuracy;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import nyc.live.core.state.InMemoryLatestStateStore;
import nyc.tracknyc.TestClock;
import nyc.tracknyc.position.TrainState;
import org.junit.jupiter.api.Test;

class AccuracyReportsTest {

    private static final Instant T0 = Instant.parse("2026-01-01T12:00:00Z");

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    private final TestClock clock = new TestClock(T0);
    private final InMemoryLatestStateStore<TrainState> store = new InMemoryLatestStateStore<>(clock);

    private AccuracyReports process(AccuracyTracker tracker, boolean ingest) {
        return new AccuracyReports(tracker, store, mapper, clock, Duration.ofMinutes(5), ingest);
    }

    @Test
    void aPushOnlyProcessServesWhatIngestMeasured() {
        AccuracyTracker measured = new AccuracyTracker() {
            @Override
            public List<Row> report() {
                return List.of(new Row("subway", null, List.of(new Horizon(2, 40, 12, 60, -3))));
            }
        };
        AccuracyReports ingest = process(measured, true);
        AccuracyReports push = process(new AccuracyTracker(), false);
        assertThat(push.current().rows()).isEmpty();

        ingest.publish();
        clock.advance(AccuracyReports.REFRESH);
        push.publish(); // must not overwrite the shared report with its own empty one
        assertThat(push.current()).isEqualTo(ingest.current());
        assertThat(push.current().rows()).hasSize(1);
    }
}
