package nyc.tracknyc.accuracy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import nyc.tracknyc.realtime.RtFeed;

/**
 * Measures how good the arrival predictions behind the drawn positions are. For every trip and
 * stop it remembers what the feed predicted 1, 2, 5 and 10 minutes ahead; when the train reaches
 * the stop, the feed's LAST prediction is taken as the arrival and each earlier one is scored
 * against it.
 *
 * <p>That is prediction stability, not ground truth: there is no independent observation of an
 * underground train. All times are in the feed's own clock. State is in memory only.
 */
public class AccuracyTracker {

    /** Look-ahead horizons in minutes. */
    static final int[] HORIZONS = {1, 2, 5, 10};
    /** A prediction counts for a horizon when its lead is within this of it. */
    private static final long WINDOW_SEC = 30;
    /** The final prediction only stands in for the arrival if it was made this close to it. */
    private static final long ARRIVAL_SLACK_SEC = 90;
    private static final Duration TRIP_TTL = Duration.ofMinutes(10);
    private static final int MAX_SAMPLES = 2000;

    public record Horizon(int minutes, int samples, int medianAbsSec, int p90AbsSec, int biasSec) {
    }

    /** {@code routeId} is null for the whole-system row. */
    public record Row(String system, String routeId, List<Horizon> horizons) {
    }

    private static final class StopTrack {
        final Instant[] predicted = new Instant[HORIZONS.length];
        Instant last;
        /** When {@code last} was predicted. */
        Instant lastSeen;
        boolean done;
    }

    private static final class TripTrack {
        final Map<String, StopTrack> stops = new HashMap<>();
        String routeId;
        Instant seen;
    }

    private record Key(String system, String routeId, int horizon) {
    }

    private final Map<String, Map<String, TripTrack>> byFeed = new HashMap<>();
    private final Map<String, Instant> lastHeader = new HashMap<>();
    /** Signed errors in seconds (positive: predicted later than it arrived), newest last. */
    private final Map<Key, Deque<Integer>> samples = new HashMap<>();

    public synchronized void observe(String system, RtFeed feed, Function<RtFeed.TripUpdate, String> routeOf) {
        Instant now = feed.headerTimestamp();
        Instant previous = lastHeader.put(feed.feedId(), now);
        if (previous != null && !now.isAfter(previous)) {
            if (now.isBefore(previous)) {
                byFeed.remove(feed.feedId()); // a replay loop restarted: forget half-tracked trips
            }
            return;
        }
        Map<String, TripTrack> trips = byFeed.computeIfAbsent(feed.feedId(), k -> new HashMap<>());
        for (RtFeed.TripUpdate tu : feed.tripUpdates()) {
            if (tu.tripId() == null || tu.tripId().isEmpty()
                    || tu.relationship() == RtFeed.TripRelationship.CANCELED
                    || (tu.nyct() != null && !tu.nyct().assigned())) {
                continue;
            }
            TripTrack trip = trips.computeIfAbsent(tu.tripId() + "|" + tu.startDate(), k -> new TripTrack());
            if (trip.routeId == null) {
                trip.routeId = routeOf.apply(tu);
            }
            trip.seen = now;
            observeTrip(system, trip, tu, now);
        }
        trips.values().removeIf(t -> Duration.between(t.seen, now).compareTo(TRIP_TTL) > 0);
    }

    private void observeTrip(String system, TripTrack trip, RtFeed.TripUpdate tu, Instant now) {
        Map<String, Instant> listed = new HashMap<>();
        for (RtFeed.StopTimeUpdate s : tu.stopTimeUpdates()) {
            if (!s.skipped() && s.arrivalOrDeparture() != null) {
                listed.put(s.stopId(), s.arrivalOrDeparture());
            }
        }
        // Stops the feed has dropped since last time: the train has passed them.
        trip.stops.forEach((stopId, track) -> {
            if (!listed.containsKey(stopId)) {
                finish(system, trip.routeId, track);
            }
        });
        listed.forEach((stopId, arrival) -> {
            StopTrack track = trip.stops.computeIfAbsent(stopId, k -> new StopTrack());
            if (track.done) {
                return;
            }
            long lead = Duration.between(now, arrival).getSeconds();
            track.last = arrival;
            track.lastSeen = now;
            for (int i = 0; i < HORIZONS.length; i++) {
                if (track.predicted[i] == null && Math.abs(lead - HORIZONS[i] * 60L) <= WINDOW_SEC) {
                    track.predicted[i] = arrival;
                }
            }
            // Some feeds (LIRR) keep passed stops listed.
            if (lead < -ARRIVAL_SLACK_SEC) {
                finish(system, trip.routeId, track);
            }
        });
    }

    private void finish(String system, String routeId, StopTrack track) {
        if (track.done) {
            return;
        }
        track.done = true;
        // Last predicted while still far away: a reroute, a skip, or a feed outage that hid the
        // arrival. None of them tells us when the train got there.
        boolean arrived = track.last != null
                && Duration.between(track.lastSeen, track.last).getSeconds() <= ARRIVAL_SLACK_SEC;
        if (!arrived) {
            return;
        }
        for (int i = 0; i < HORIZONS.length; i++) {
            if (track.predicted[i] == null) {
                continue;
            }
            int error = (int) Duration.between(track.last, track.predicted[i]).getSeconds();
            add(new Key(system, null, HORIZONS[i]), error);
            if (routeId != null) {
                add(new Key(system, routeId, HORIZONS[i]), error);
            }
        }
    }

    private void add(Key key, int error) {
        Deque<Integer> q = samples.computeIfAbsent(key, k -> new ArrayDeque<>());
        q.addLast(error);
        if (q.size() > MAX_SAMPLES) {
            q.removeFirst();
        }
    }

    /** One row per system and per route that has at least one sample. */
    public List<Row> report() {
        // Sorting happens on a copy, outside the lock, so it never holds up the feed pollers.
        Map<Key, int[]> copy = new HashMap<>();
        synchronized (this) {
            samples.forEach((key, q) -> copy.put(key, q.stream().mapToInt(Integer::intValue).toArray()));
        }
        Map<List<String>, List<Horizon>> rows = new HashMap<>();
        copy.forEach((key, signed) -> {
            int[] abs = Arrays.stream(signed).map(Math::abs).sorted().toArray();
            Arrays.sort(signed);
            rows.computeIfAbsent(Arrays.asList(key.system(), key.routeId()), k -> new ArrayList<>())
                    .add(new Horizon(key.horizon(), abs.length, percentile(abs, 0.5), percentile(abs, 0.9),
                            percentile(signed, 0.5)));
        });
        return rows.entrySet().stream()
                .map(e -> new Row(e.getKey().get(0), e.getKey().get(1),
                        e.getValue().stream().sorted(Comparator.comparingInt(Horizon::minutes)).toList()))
                .sorted(Comparator.comparing(Row::system)
                        .thenComparing(Row::routeId, Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
    }

    /** Nearest-rank percentile of a sorted, non-empty array. */
    static int percentile(int[] sorted, double p) {
        return sorted[Math.max(0, (int) Math.ceil(p * sorted.length) - 1)];
    }
}
