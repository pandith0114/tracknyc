package nyc.tracknyc.track;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import nyc.live.core.geo.LatLon;
import nyc.live.core.geo.Polyline;
import nyc.tracknyc.Fixtures;
import nyc.tracknyc.network.Route;
import nyc.tracknyc.network.ServiceCalendar;
import nyc.tracknyc.network.Stop;
import nyc.tracknyc.network.SystemNetwork;
import nyc.tracknyc.network.Trip;
import org.junit.jupiter.api.Test;

class TrackBuilderTest {

    private static final double LON = -73.99;

    private static double lat(int k) {
        return 40.7 + k * 0.006;
    }

    /** A trunk of four stations: 2 runs express past B and C, 3 and 1 call everywhere. */
    private static SystemNetwork trunk() {
        Map<String, Stop> stops = new java.util.HashMap<>();
        String[] ids = {"A", "B", "C", "D"};
        List<LatLon> north = new ArrayList<>();
        for (int k = 0; k < ids.length; k++) {
            north.add(LatLon.of(lat(k), LON));
            stops.put(ids[k], new Stop(ids[k], "Stop " + ids[k], LatLon.of(lat(k), LON), 1, null));
        }
        List<LatLon> south = new ArrayList<>(north);
        java.util.Collections.reverse(south);
        Map<String, Polyline> shapes = Map.of("1N", Polyline.of(north), "2N", Polyline.of(north),
                "2S", Polyline.of(south), "3N", Polyline.of(north));
        Map<String, Route> routes = Map.of("1", route("1", "00AA00"), "2", route("2", "EE352E"),
                "3", route("3", "EE352E"));
        Map<String, Trip> trips = Map.of(
                "a", trip("a", "1", "1N", "A", "B", "C", "D"),
                "b", trip("b", "2", "2N", "A", "D"),
                "c", trip("c", "2", "2S", "D", "A"),
                "d", trip("d", "3", "3N", "A", "B", "C", "D"));
        return new SystemNetwork("subway", ZoneId.of("America/New_York"), stops, routes, trips, shapes, Map.of(),
                Map.of(), new ServiceCalendar(), "test");
    }

    private static Route route(String id, String color) {
        return new Route(id, "subway", id, "", 1, color, "FFFFFF");
    }

    private static Trip trip(String id, String route, String shape, String... stops) {
        int[] times = java.util.stream.IntStream.range(0, stops.length).map(i -> i * 60).toArray();
        return new Trip(id, route, "x", "", 0, shape, stops, times, times);
    }

    private static Map<String, TrackBuilder.StationFacts> facts(String complexOfC) {
        TrackBuilder.StationFacts a = new TrackBuilder.StationFacts("A", "subway", "IRT");
        TrackBuilder.StationFacts b = new TrackBuilder.StationFacts("B", "subway", "IRT");
        TrackBuilder.StationFacts c = new TrackBuilder.StationFacts(complexOfC, "subway", "IRT");
        TrackBuilder.StationFacts d = new TrackBuilder.StationFacts("D", "subway", "IRT");
        return Map.of("A", a, "B", b, "C", c, "D", d);
    }

    private static double middleLane(SystemTracks tracks, String shape) {
        double[] lane = tracks.shapes().get(shape).lane();
        return lane[lane.length / 2];
    }

    @Test
    void putsExpressTrainsInsideAndLocalTrainsOutside() {
        SystemTracks tracks = TrackBuilder.build(trunk(), facts("C"), TrackBuilder.Overrides.NONE);
        assertEquals(TrackBuilder.EXPRESS_LANE, middleLane(tracks, "2N"));
        assertEquals(TrackBuilder.LOCAL_LANE, middleLane(tracks, "1N"));
    }

    @Test
    void drawsSharedTrackOnceWithOneStripePerColour() {
        SystemTracks tracks = TrackBuilder.build(trunk(), facts("C"), TrackBuilder.Overrides.NONE);
        SystemTracks.Ribbon shared = tracks.ribbons().stream().filter(r -> r.tracks() == 4).findFirst().orElseThrow();
        assertEquals(List.of("1", "2", "3"), shared.routes());
        assertEquals(List.of("00AA00", "EE352E"), shared.colors());
    }

    @Test
    void givesEachStationComplexOneEntryWithAllItsLines() {
        SystemTracks tracks = TrackBuilder.build(trunk(), facts("B"), TrackBuilder.Overrides.NONE);
        assertEquals(3, tracks.complexes().size());
        SystemTracks.Complex b = tracks.complexes().stream().filter(c -> c.id().equals("B")).findFirst().orElseThrow();
        assertEquals(List.of("B", "C"), b.stations());
        assertEquals(List.of("1", "3"), b.routes());
        assertTrue(b.at()[0] > 40, "[lat, lon]");
    }

    @Test
    void spreadsALaneChangeOutInsteadOfJumping() {
        double[] cum = new double[40];
        double[] lanes = new double[40];
        for (int i = 0; i < 40; i++) {
            cum[i] = i * 10;
            lanes[i] = i < 20 ? 0.5 : 1.5;
        }
        double[] out = TrackBuilder.blend(lanes, cum, TrackBuilder.LANE_BLEND_M);
        for (int i = 1; i < out.length; i++) {
            assertTrue(out[i] - out[i - 1] < 0.2);
        }
    }

    @Test
    void namesTheHigherLineAsTheOneOnTop() {
        SystemTracks.Ribbon low = ribbon("low", -3, new double[] {-74, 40.7, 0, -73.98, 40.7, 0});
        SystemTracks.Ribbon high = ribbon("high", 1, new double[] {-73.99, 40.69, 7.5, -73.99, 40.71, 7.5});
        SystemTracks.Crossing crossing = TrackBuilder.crossings(List.of(low, high)).get(0);
        assertEquals(List.of("high"), crossing.over());
        assertEquals(List.of("low"), crossing.under());
    }

    private static SystemTracks.Ribbon ribbon(String route, double level, double[] path) {
        return new SystemTracks.Ribbon(List.of(route), List.of("000000"), List.of("000000"), 2, level, path, route);
    }

    @Test
    void buildsTheRecordedNetworksWithTheBundledStationList() {
        TrackService service = new TrackService();
        SystemTracks subway = service.tracks(Fixtures.network("subway"));
        assertFalse(subway.ribbons().isEmpty());
        assertFalse(subway.shapes().isEmpty());
        assertFalse(TrackService.stationFacts("subway").isEmpty());
        assertFalse(service.overrides("subway").bridges().isEmpty());
        assertFalse(service.tracks(Fixtures.network("lirr")).ribbons().isEmpty());
    }
}
