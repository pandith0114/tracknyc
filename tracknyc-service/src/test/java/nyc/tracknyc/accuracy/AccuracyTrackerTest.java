package nyc.tracknyc.accuracy;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import nyc.tracknyc.realtime.RtFeed;
import org.junit.jupiter.api.Test;

class AccuracyTrackerTest {

    private static final Instant T0 = Instant.parse("2026-01-01T12:00:00Z");

    private static RtFeed.StopTimeUpdate stop(String id, int arrivalSec) {
        return new RtFeed.StopTimeUpdate(id, null, T0.plusSeconds(arrivalSec), null, null, false, null, null);
    }

    private static RtFeed feed(int atSec, RtFeed.StopTimeUpdate... stops) {
        RtFeed.TripUpdate tu = new RtFeed.TripUpdate("e", "trip", "L", null, null,
                RtFeed.TripRelationship.SCHEDULED, null, null, Arrays.asList(stops));
        return new RtFeed("f", T0.plusSeconds(atSec), List.of(tu), List.of());
    }

    @Test
    void scoresEarlierPredictionsAgainstTheLastOne() {
        AccuracyTracker t = new AccuracyTracker();
        t.observe("subway", feed(0, stop("A", 130), stop("B", 600)), RtFeed.TripUpdate::routeId); // A: 2 min ahead
        t.observe("subway", feed(100, stop("A", 160), stop("B", 600)), RtFeed.TripUpdate::routeId); // A: 1 min ahead
        t.observe("subway", feed(165, stop("A", 170), stop("B", 600)), RtFeed.TripUpdate::routeId);
        t.observe("subway", feed(180, stop("B", 600)), RtFeed.TripUpdate::routeId); // A passed

        AccuracyTracker.Row line = t.report().stream().filter(r -> "L".equals(r.routeId())).findFirst().orElseThrow();
        assertThat(line.horizons()).containsExactly(
                new AccuracyTracker.Horizon(1, 1, 10, 10, -10),
                new AccuracyTracker.Horizon(2, 1, 40, 40, -40));
        assertThat(t.report()).anyMatch(r -> r.routeId() == null);
    }

    @Test
    void ignoresStopsDroppedWhileStillFarAway() {
        AccuracyTracker t = new AccuracyTracker();
        t.observe("subway", feed(0, stop("A", 300), stop("B", 600)), RtFeed.TripUpdate::routeId);
        t.observe("subway", feed(30, stop("B", 600)), RtFeed.TripUpdate::routeId); // A rerouted away
        assertThat(t.report()).isEmpty();
    }

    @Test
    void doesNotScoreAStopWhoseArrivalAnOutageHid() {
        AccuracyTracker t = new AccuracyTracker();
        t.observe("subway", feed(0, stop("A", 600), stop("B", 2000)), RtFeed.TripUpdate::routeId);
        t.observe("subway", feed(120, stop("A", 600), stop("B", 2000)), RtFeed.TripUpdate::routeId); // 8 min ahead
        t.observe("subway", feed(660, stop("B", 2000)), RtFeed.TripUpdate::routeId); // back after 9 min
        assertThat(t.report()).isEmpty();
    }

    @Test
    void finalisesStopsAFeedKeepsListingAfterTheTrainPassed() {
        AccuracyTracker t = new AccuracyTracker();
        t.observe("lirr", feed(0, stop("A", 120)), RtFeed.TripUpdate::routeId);
        t.observe("lirr", feed(250, stop("A", 150)), RtFeed.TripUpdate::routeId);
        assertThat(t.report()).isNotEmpty();
    }

    @Test
    void percentileUsesNearestRank() {
        assertThat(AccuracyTracker.percentile(new int[] {1, 2, 3, 4}, 0.5)).isEqualTo(2);
        assertThat(AccuracyTracker.percentile(new int[] {1, 2, 3, 4}, 0.9)).isEqualTo(4);
    }
}
