package nyc.tracknyc.track;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import nyc.live.core.geo.LatLon;
import nyc.tracknyc.network.Route;
import nyc.tracknyc.network.Stop;
import nyc.tracknyc.network.SystemNetwork;
import nyc.tracknyc.network.Trip;
import nyc.tracknyc.track.CentreLines.Node;
import nyc.tracknyc.track.SystemTracks.Complex;
import nyc.tracknyc.track.SystemTracks.Crossing;
import nyc.tracknyc.track.SystemTracks.Platform;
import nyc.tracknyc.track.SystemTracks.Ribbon;
import nyc.tracknyc.track.SystemTracks.TrackShape;

/**
 * Turns the timetable's route shapes (centrelines, one per route and direction) into track data:
 * shapes that share track are snapped onto one centreline, each gets a lane (right-hand running,
 * express inside, local outside) and a height per vertex, and the shared track is cut into ribbons
 * for drawing. Pure and deterministic.
 */
public final class TrackBuilder {

    /** What the MTA station list says about a station and GTFS does not. */
    public record StationFacts(String complex, String structure, String division) {
    }

    /** A river bridge: {@code from} and {@code to} are [lat, lon], {@code height} is the deck's. */
    public record Bridge(String name, double[] from, double[] to, double halfWidth, double height,
                         List<String> routes) {
    }

    /** A hand-written crossing order: {@code over} passes above the others at {@code at} [lat, lon]. */
    public record CrossingOrder(String over, double[] at, String note) {
    }

    /** Facts no feed provides. */
    public record Overrides(String note, List<Bridge> bridges, List<String> neverExpress,
                            List<CrossingOrder> crossings) {

        public static final Overrides NONE = new Overrides(null, null, null, null);

        public Overrides {
            bridges = bridges == null ? List.of() : bridges;
            neverExpress = neverExpress == null ? List.of() : neverExpress;
            crossings = crossings == null ? List.of() : crossings;
        }
    }

    private static final double M_PER_DEG_LAT = 110_540;
    private static final double M_PER_DEG_LON = 111_320 * Math.cos(Math.toRadians(40.73));
    /** A stop this close to a sample is at it. */
    private static final double AT_STOP_M = 150;
    /** Lane changes and height ramps are spread over these distances. */
    static final double LANE_BLEND_M = 80;
    private static final double RAMP_M = 200;
    static final double LOCAL_LANE = 1.5;
    static final double EXPRESS_LANE = 0.5;

    /** Display heights (metres) of structure types; anything else is at ground level. */
    private static final Map<String, Double> LIFT = Map.of("embankment", 3.0, "elevated", 7.5, "viaduct", 7.5);
    /** Drawing order. Tunnels are ordered by the age of the line: later ones were dug underneath. */
    private static final Map<String, Double> TUNNEL_LEVEL = Map.of("IRT", -1.0, "BMT", -2.0, "IND", -3.0);
    private static final double SURFACE_LEVEL = 0;
    private static final double ELEVATED_LEVEL = 1;
    private static final double BRIDGE_LEVEL = 2;

    /** A route shape while it is being laid out. */
    private static final class Shape {
        final String id;
        final String routeId;
        final List<String> stops;
        final List<double[]> points;
        List<Integer> path;
        /** [station index in {@code stops}, index in {@code path}], in path order. */
        final List<int[]> at = new ArrayList<>();
        boolean[] express;

        Shape(String id, String routeId, List<String> stops, List<double[]> points) {
            this.id = id;
            this.routeId = routeId;
            this.stops = stops;
            this.points = points;
        }
    }

    private final SystemNetwork net;
    private final Map<String, StationFacts> facts;
    private final Overrides overrides;
    private final CentreLines lines = new CentreLines();
    private final List<Shape> shapes = new ArrayList<>();
    private final Map<String, Integer> routeOrder = new HashMap<>();
    private final Set<Integer> expressNodes = new HashSet<>();
    private final Map<Integer, Double> height = new HashMap<>();
    private final Map<Integer, Double> level = new HashMap<>();
    private final Map<Integer, String> why = new HashMap<>();

    private TrackBuilder(SystemNetwork net, Map<String, StationFacts> facts, Overrides overrides) {
        this.net = net;
        this.facts = facts;
        this.overrides = overrides;
    }

    /**
     * @param facts station id → facts; empty for railroads, which are then drawn at ground level
     */
    public static SystemTracks build(SystemNetwork net, Map<String, StationFacts> facts, Overrides overrides) {
        return new TrackBuilder(net, facts, overrides).build();
    }

    private SystemTracks build() {
        List<Route> routes = new ArrayList<>(net.routes());
        routes.sort(Comparator.comparing(Route::displayName, String.CASE_INSENSITIVE_ORDER).thenComparing(Route::id));
        routes.forEach(r -> routeOrder.put(r.id(), routeOrder.size()));
        readShapes();
        for (Shape s : shapes) {
            s.path = lines.add(s.points, family(s.routeId));
        }
        locateStops();
        findExpress();
        assignHeights();
        List<Ribbon> ribbons = ribbons();
        List<Platform> platforms = platforms();
        return new SystemTracks(net.system(), trackShapes(), ribbons, crossings(ribbons), platforms,
                complexes(platforms));
    }

    /** The numbered subway lines' tunnels are narrower than the lettered ones': they never share. */
    private String family(String routeId) {
        if (!"subway".equals(net.system())) {
            return "";
        }
        return routeId.matches("(\\d|GS).*") ? "A" : "B";
    }

    private static double[] xy(LatLon p) {
        return new double[] {p.lon() * M_PER_DEG_LON, p.lat() * M_PER_DEG_LAT};
    }

    private static double lon(double x) {
        return Math.round(x / M_PER_DEG_LON * 1e6) / 1e6;
    }

    private static double lat(double y) {
        return Math.round(y / M_PER_DEG_LAT * 1e6) / 1e6;
    }

    private static double round(double v, int decimals) {
        double f = Math.pow(10, decimals);
        return Math.round(v * f) / f;
    }

    private String parentOf(String stopId) {
        return net.stop(stopId).map(Stop::stationId).orElse(stopId);
    }

    private double[] stationXy(String stationId) {
        return net.stop(stationId).map(s -> xy(s.location())).orElse(null);
    }

    /** One entry per shape: its route and the stations its most common trip calls at. */
    private void readShapes() {
        Map<String, Map<List<String>, Integer>> patterns = new TreeMap<>();
        Map<String, String> routeByShape = new HashMap<>();
        List<Trip> trips = new ArrayList<>(net.trips());
        trips.sort(Comparator.comparing(Trip::id));
        for (Trip t : trips) {
            if (t.stopCount() < 2) {
                continue;
            }
            List<String> stops = Arrays.asList(t.stopIds());
            // Feeds without shapes.txt get straight lines between the stops of each pattern.
            String key = t.shapeId() != null && net.shapes().containsKey(t.shapeId())
                    ? t.shapeId() : t.routeId() + ':' + String.join(",", stops);
            routeByShape.putIfAbsent(key, t.routeId());
            patterns.computeIfAbsent(key, k -> new LinkedHashMap<>()).merge(stops, 1, Integer::sum);
        }
        patterns.forEach((key, counts) -> {
            List<String> usual = Collections.max(counts.entrySet(), Map.Entry.comparingByValue()).getKey();
            List<LatLon> geometry = net.shapes().containsKey(key)
                    ? net.shapes().get(key).points()
                    : usual.stream().flatMap(id -> net.stop(id).stream()).map(Stop::location).toList();
            if (geometry.size() < 2) {
                return;
            }
            List<String> stations = usual.stream().map(this::parentOf).distinct().toList();
            shapes.add(new Shape(key, routeByShape.get(key), stations,
                    geometry.stream().map(TrackBuilder::xy).toList()));
        });
        // The first shape along a piece of track lays its centreline, so longest first per route.
        shapes.sort(Comparator.<Shape>comparingInt(s -> routeOrder.getOrDefault(s.routeId, 0))
                .thenComparing(s -> -s.points.size()).thenComparing(s -> s.id));
    }

    /** Where each shape stops. */
    private void locateStops() {
        for (Shape s : shapes) {
            for (int k = 0; k < s.stops.size(); k++) {
                double[] p = stationXy(s.stops.get(k));
                if (p == null) {
                    continue;
                }
                int best = -1;
                double bestDistance = AT_STOP_M;
                for (int i = 0; i < s.path.size(); i++) {
                    double d = lines.nodes.get(s.path.get(i)).distance(p[0], p[1]);
                    if (d < bestDistance) {
                        bestDistance = d;
                        best = i;
                    }
                }
                if (best >= 0) {
                    s.at.add(new int[] {k, best});
                }
            }
            s.at.sort(Comparator.comparingInt(a -> a[1]));
        }
    }

    /** Express: between two of its stops a shape passes a station that other trains call at. */
    private void findExpress() {
        Map<Integer, Set<String>> served = new HashMap<>();
        for (Shape s : shapes) {
            for (int[] a : s.at) {
                served.computeIfAbsent(s.path.get(a[1]), k -> new LinkedHashSet<>()).add(s.stops.get(a[0]));
            }
        }
        for (Shape s : shapes) {
            s.express = new boolean[s.path.size()];
            if (overrides.neverExpress().contains(s.routeId)) {
                continue;
            }
            List<double[]> own = s.stops.stream().map(this::stationXy).filter(p -> p != null).toList();
            for (int k = 1; k < s.at.size(); k++) {
                int from = s.at.get(k - 1)[1];
                int to = s.at.get(k)[1];
                boolean passes = false;
                for (int i = from + 1; i < to && !passes; i++) {
                    for (String id : served.getOrDefault(s.path.get(i), Set.of())) {
                        double[] p = stationXy(id);
                        if (own.stream().allMatch(o -> Math.hypot(o[0] - p[0], o[1] - p[1]) > 250)) {
                            passes = true;
                        }
                    }
                }
                if (!passes) {
                    continue;
                }
                for (int i = from; i <= to; i++) {
                    s.express[i] = true;
                    expressNodes.add(s.path.get(i));
                }
            }
        }
    }

    /**
     * Height and drawing level of each node: from the structure of the stations either side, then
     * bridges, then hand-written crossing order.
     */
    private void assignHeights() {
        StationFacts ground = new StationFacts(null, "at grade", null);
        for (Shape s : shapes) {
            int k = 0;
            for (int i = 0; i < s.path.size(); i++) {
                int n = s.path.get(i);
                if (height.containsKey(n)) {
                    continue;
                }
                while (k + 1 < s.at.size() && s.at.get(k + 1)[1] <= i) {
                    k++;
                }
                StationFacts at = ground;
                if (!s.at.isEmpty()) {
                    int next = Math.min(s.at.size() - 1, k + 1);
                    double mid = (s.at.get(k)[1] + s.at.get(next)[1]) / 2.0;
                    at = facts.getOrDefault(s.stops.get(s.at.get(i > mid ? next : k)[0]), ground);
                }
                double lift = LIFT.getOrDefault(at.structure(), 0.0);
                height.put(n, lift);
                if ("subway".equals(at.structure())) {
                    level.put(n, TUNNEL_LEVEL.getOrDefault(at.division(), -1.0));
                    why.put(n, "tunnel, estimated from the " + at.division() + " being built in that order");
                } else {
                    level.put(n, lift > 3 ? ELEVATED_LEVEL : SURFACE_LEVEL);
                    why.put(n, at.structure() + ", from the MTA station list");
                }
            }
        }
        Set<String> present = new HashSet<>();
        shapes.forEach(s -> present.add(s.routeId));
        for (Bridge bridge : overrides.bridges()) {
            if (Collections.disjoint(bridge.routes(), present)) {
                continue;
            }
            for (Node node : lines.nodes) {
                Double t = onBridge(bridge, node);
                if (t == null) {
                    continue;
                }
                double deck = bridge.height() * Math.min(1, Math.min(t, 1 - t) / 0.3);
                height.put(node.id, Math.max(deck, height.getOrDefault(node.id, 0.0)));
                level.put(node.id, BRIDGE_LEVEL);
                why.put(node.id, bridge.name());
            }
        }
        for (CrossingOrder c : overrides.crossings()) {
            double[] p = xy(LatLon.of(c.at()[0], c.at()[1]));
            Set<Integer> onRoute = new HashSet<>();
            shapes.stream().filter(s -> s.routeId.equals(c.over())).forEach(s -> onRoute.addAll(s.path));
            for (int n : onRoute) {
                if (lines.nodes.get(n).distance(p[0], p[1]) <= 120) {
                    level.merge(n, 0.5, Double::sum);
                    why.put(n, c.note());
                }
            }
        }
    }

    /** How far along a bridge (0..1) a node is, or null if it is not on it. */
    private static Double onBridge(Bridge bridge, Node node) {
        double[] a = xy(LatLon.of(bridge.from()[0], bridge.from()[1]));
        double[] b = xy(LatLon.of(bridge.to()[0], bridge.to()[1]));
        double dx = b[0] - a[0];
        double dy = b[1] - a[1];
        double t = ((node.x - a[0]) * dx + (node.y - a[1]) * dy) / (dx * dx + dy * dy);
        if (t < 0 || t > 1) {
            return null;
        }
        return Math.hypot(node.x - a[0] - t * dx, node.y - a[1] - t * dy) <= bridge.halfWidth() ? t : null;
    }

    /** Fills gaps of up to {@code max} entries between two true ones. */
    private static boolean[] close(boolean[] flags, int max) {
        int last = -1;
        for (int i = 0; i < flags.length; i++) {
            if (!flags[i]) {
                continue;
            }
            if (last >= 0 && i - last - 1 <= max) {
                Arrays.fill(flags, last + 1, i, true);
            }
            last = i;
        }
        return flags;
    }

    /** What a ribbon looks like; equal looks are drawn as one. */
    private record Look(List<String> routes, List<String> routeColors, List<String> colors, int tracks,
                        double level) {
    }

    private Look look(Set<String> routeIds, boolean express, double lvl) {
        List<String> routes = routeIds.stream()
                .sorted(Comparator.comparing(r -> routeOrder.getOrDefault(r, 0))).toList();
        List<String> colors = routes.stream()
                .map(r -> net.route(r).map(Route::color).orElse("808183")).toList();
        return new Look(routes, colors, colors.stream().distinct().limit(4).toList(), express ? 4 : 2, lvl);
    }

    /**
     * The track to draw: each canonical centreline cut where its routes, width or level change, plus
     * short connectors where routes move from one centreline to another.
     */
    private List<Ribbon> ribbons() {
        Map<Integer, Set<String>> routesAt = new HashMap<>();
        Map<List<Integer>, Set<String>> links = new LinkedHashMap<>();
        for (Shape s : shapes) {
            for (int i = 0; i < s.path.size(); i++) {
                Node b = lines.nodes.get(s.path.get(i));
                routesAt.computeIfAbsent(b.id, k -> new HashSet<>()).add(s.routeId);
                if (i == 0) {
                    continue;
                }
                Node a = lines.nodes.get(s.path.get(i - 1));
                if (a.chain != b.chain && a.distance(b) <= 3 * CentreLines.SHARE_M) {
                    links.computeIfAbsent(List.of(Math.min(a.id, b.id), Math.max(a.id, b.id)),
                            k -> new HashSet<>()).add(s.routeId);
                }
            }
        }
        List<Ribbon> ribbons = new ArrayList<>();
        for (List<Integer> chain : lines.chains) {
            int n = chain.size();
            // A route that leaves a centreline for a few nodes and returns has not really left it.
            Set<String> passing = new TreeSet<>();
            chain.forEach(id -> passing.addAll(routesAt.getOrDefault(id, Set.of())));
            Map<String, boolean[]> on = new LinkedHashMap<>();
            for (String route : passing) {
                boolean[] flags = new boolean[n];
                for (int i = 0; i < n; i++) {
                    flags[i] = routesAt.getOrDefault(chain.get(i), Set.of()).contains(route);
                }
                on.put(route, close(flags, 15));
            }
            boolean[] express = new boolean[n];
            for (int i = 0; i < n; i++) {
                express[i] = expressNodes.contains(chain.get(i));
            }
            close(express, 40);
            Look[] looks = new Look[n];
            for (int i = 0; i < n; i++) {
                int at = i;
                Set<String> here = new LinkedHashSet<>();
                on.forEach((route, flags) -> {
                    if (flags[at]) {
                        here.add(route);
                    }
                });
                looks[i] = look(here, express[i], level.getOrDefault(chain.get(i), SURFACE_LEVEL));
            }
            // Runs too short to see take on their neighbour's look.
            for (int i = 0, start = 0; i <= n; i++) {
                if (i < n && looks[i].equals(looks[start])) {
                    continue;
                }
                if (i - start < 8 && (start > 0 || i < n)) {
                    Arrays.fill(looks, start, i, start > 0 ? looks[start - 1] : looks[i]);
                }
                start = i;
            }
            for (int i = 1, start = 0; i <= n; i++) {
                if (i < n && looks[i].equals(looks[start])) {
                    continue;
                }
                List<Integer> ids = chain.subList(start, Math.min(n, i + 1));
                if (!looks[start].routes().isEmpty() && ids.size() > 1) {
                    ribbons.add(ribbon(ids, looks[start]));
                }
                start = i;
            }
        }
        links.forEach((ends, routes) -> ribbons.add(ribbon(ends, look(routes,
                expressNodes.containsAll(ends),
                Math.max(level.getOrDefault(ends.get(0), SURFACE_LEVEL),
                        level.getOrDefault(ends.get(1), SURFACE_LEVEL))))));
        return ribbons;
    }

    private Ribbon ribbon(List<Integer> ids, Look look) {
        List<double[]> pts = ids.stream().map(id -> {
            Node n = lines.nodes.get(id);
            return new double[] {n.x, n.y, height.getOrDefault(id, 0.0)};
        }).toList();
        List<Integer> keep = simplify(pts, 2);
        double[] path = new double[keep.size() * 3];
        int k = 0;
        for (int i : keep) {
            path[k++] = lon(pts.get(i)[0]);
            path[k++] = lat(pts.get(i)[1]);
            path[k++] = round(pts.get(i)[2], 1);
        }
        return new Ribbon(look.routes(), look.routeColors(), look.colors(), look.tracks(), look.level(), path,
                why.get(ids.get(ids.size() / 2)));
    }

    /**
     * Douglas–Peucker on [x, y, extra…] points: the indices to keep so no dropped point is more than
     * {@code tol} from the line. Extra values (lane, height) must survive too.
     */
    private static List<Integer> simplify(List<double[]> points, double tol) {
        Set<Integer> keep = new TreeSet<>(List.of(0, points.size() - 1));
        Deque<int[]> stack = new ArrayDeque<>();
        stack.push(new int[] {0, points.size() - 1});
        while (!stack.isEmpty()) {
            int[] span = stack.pop();
            double[] a = points.get(span[0]);
            double[] b = points.get(span[1]);
            double worst = tol;
            int at = -1;
            for (int i = span[0] + 1; i < span[1]; i++) {
                double[] p = points.get(i);
                double dx = b[0] - a[0];
                double dy = b[1] - a[1];
                double len2 = dx * dx + dy * dy;
                double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len2));
                double d = Math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy);
                for (int v = 2; v < p.length; v++) {
                    d = Math.max(d, Math.abs(p[v] - (a[v] + (b[v] - a[v]) * t)) * 10);
                }
                if (d > worst) {
                    worst = d;
                    at = i;
                }
            }
            if (at >= 0) {
                keep.add(at);
                stack.push(new int[] {span[0], at});
                stack.push(new int[] {at, span[1]});
            }
        }
        return List.copyOf(keep);
    }

    /** Moving average over {@code window} metres of a value per vertex. */
    static double[] blend(double[] values, double[] cum, double window) {
        int n = values.length;
        double[] sum = new double[n + 1];
        double[] total = new double[n + 1];
        for (int i = 0; i < n; i++) {
            double w = (cum[Math.min(n - 1, i + 1)] - cum[Math.max(0, i - 1)]) / 2;
            if (w == 0) {
                w = 1e-6;
            }
            sum[i + 1] = sum[i] + values[i] * w;
            total[i + 1] = total[i] + w;
        }
        double[] out = new double[n];
        for (int i = 0, lo = 0, hi = 0; i < n; i++) {
            while (cum[i] - cum[lo] > window / 2) {
                lo++;
            }
            while (hi + 1 < n && cum[hi + 1] - cum[i] <= window / 2) {
                hi++;
            }
            double w = total[hi + 1] - total[lo];
            out[i] = w > 0 ? (sum[hi + 1] - sum[lo]) / w : values[i];
        }
        return out;
    }

    private Map<String, TrackShape> trackShapes() {
        Map<String, TrackShape> out = new LinkedHashMap<>();
        for (Shape s : shapes) {
            int n = s.path.size();
            double[] cum = new double[n];
            double[] lane = new double[n];
            double[] z = new double[n];
            for (int i = 0; i < n; i++) {
                int id = s.path.get(i);
                cum[i] = i == 0 ? 0 : cum[i - 1] + lines.nodes.get(s.path.get(i - 1)).distance(lines.nodes.get(id));
                lane[i] = !s.express[i] && expressNodes.contains(id) ? LOCAL_LANE : EXPRESS_LANE;
                z[i] = height.getOrDefault(id, 0.0);
            }
            double[] lanes = blend(lane, cum, LANE_BLEND_M);
            double[] heights = blend(z, cum, RAMP_M);
            List<double[]> full = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                Node node = lines.nodes.get(s.path.get(i));
                full.add(new double[] {node.x, node.y, lanes[i], heights[i]});
            }
            List<Integer> keep = simplify(full, 2);
            double[] path = new double[keep.size() * 2];
            double[] keptLane = new double[keep.size()];
            double[] keptZ = new double[keep.size()];
            double[] keptLevel = new double[keep.size()];
            for (int k = 0; k < keep.size(); k++) {
                int i = keep.get(k);
                path[2 * k] = lat(full.get(i)[1]);
                path[2 * k + 1] = lon(full.get(i)[0]);
                keptLane[k] = round(lanes[i], 2);
                keptZ[k] = round(heights[i], 1);
                keptLevel[k] = level.getOrDefault(s.path.get(i), SURFACE_LEVEL);
            }
            out.put(s.id, new TrackShape(s.routeId, path, keptLane, keptZ, keptLevel));
        }
        return out;
    }

    private record Segment(Ribbon ribbon, double[] a, double[] b) {
    }

    /** Where ribbons on different levels cross, and which one is on top. */
    static List<Crossing> crossings(List<Ribbon> ribbons) {
        double cell = 200;
        Map<String, List<Segment>> grid = new LinkedHashMap<>();
        for (Ribbon r : ribbons) {
            double[] p = r.path();
            for (int i = 3; i < p.length; i += 3) {
                Segment s = new Segment(r, xy(LatLon.of(p[i - 2], p[i - 3])), xy(LatLon.of(p[i + 1], p[i])));
                for (int x = (int) Math.floor(Math.min(s.a()[0], s.b()[0]) / cell);
                        x <= (int) Math.floor(Math.max(s.a()[0], s.b()[0]) / cell); x++) {
                    for (int y = (int) Math.floor(Math.min(s.a()[1], s.b()[1]) / cell);
                            y <= (int) Math.floor(Math.max(s.a()[1], s.b()[1]) / cell); y++) {
                        grid.computeIfAbsent(x + "," + y, k -> new ArrayList<>()).add(s);
                    }
                }
            }
        }
        List<Crossing> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (List<Segment> here : grid.values()) {
            for (int i = 0; i < here.size(); i++) {
                for (int j = i + 1; j < here.size(); j++) {
                    cross(here.get(i), here.get(j), seen, out);
                }
            }
        }
        return out;
    }

    private static void cross(Segment s, Segment t, Set<String> seen, List<Crossing> out) {
        if (s.ribbon().level() == t.ribbon().level()
                || !Collections.disjoint(s.ribbon().routes(), t.ribbon().routes())) {
            return;
        }
        double[] d1 = {s.b()[0] - s.a()[0], s.b()[1] - s.a()[1]};
        double[] d2 = {t.b()[0] - t.a()[0], t.b()[1] - t.a()[1]};
        double den = d1[0] * d2[1] - d1[1] * d2[0];
        if (den == 0) {
            return;
        }
        double[] w = {t.a()[0] - s.a()[0], t.a()[1] - s.a()[1]};
        double u = (w[0] * d2[1] - w[1] * d2[0]) / den;
        double v = (w[0] * d1[1] - w[1] * d1[0]) / den;
        if (u < 0 || u > 1 || v < 0 || v > 1) {
            return;
        }
        double[] p = {s.a()[0] + d1[0] * u, s.a()[1] + d1[1] * u};
        Ribbon over = s.ribbon().level() > t.ribbon().level() ? s.ribbon() : t.ribbon();
        Ribbon under = over == s.ribbon() ? t.ribbon() : s.ribbon();
        String key = over.routes() + "|" + under.routes() + "|" + Math.round(p[0] / 100) + "," + Math.round(p[1] / 100);
        if (seen.add(key)) {
            out.add(new Crossing(new double[] {lon(p[0]), lat(p[1])}, over.routes(), under.routes(),
                    over.why(), under.why()));
        }
    }

    /** Station id → routes calling there. */
    private Map<String, Set<String>> routesByStation() {
        Map<String, Set<String>> out = new TreeMap<>();
        for (Trip t : net.trips()) {
            for (int i = 0; i < t.stopCount(); i++) {
                out.computeIfAbsent(parentOf(t.stopId(i)), k -> new HashSet<>()).add(t.routeId());
            }
        }
        return out;
    }

    private List<Platform> platforms() {
        List<Platform> out = new ArrayList<>();
        for (String id : routesByStation().keySet()) {
            Stop stop = net.stop(id).orElse(null);
            if (stop == null) {
                continue;
            }
            double[] p = xy(stop.location());
            double[] h = {0, 1};
            double z = 0;
            double lvl = SURFACE_LEVEL;
            int tracks = 2;
            double best = AT_STOP_M;
            for (Shape s : shapes) {
                for (int[] a : s.at) {
                    if (!s.stops.get(a[0]).equals(id)) {
                        continue;
                    }
                    int i = a[1];
                    if (s.express[i]) {
                        tracks = 4;
                    }
                    double d = lines.nodes.get(s.path.get(i)).distance(p[0], p[1]);
                    if (d >= best) {
                        continue;
                    }
                    best = d;
                    List<double[]> pts = s.path.stream().map(n -> {
                        Node node = lines.nodes.get(n);
                        return new double[] {node.x, node.y};
                    }).toList();
                    h = CentreLines.heading(pts, i);
                    z = height.getOrDefault(s.path.get(i), 0.0);
                    lvl = level.getOrDefault(s.path.get(i), SURFACE_LEVEL);
                }
            }
            double bearing = Math.round((Math.toDegrees(Math.atan2(h[0], h[1])) + 360) % 180);
            StationFacts f = facts.get(id);
            out.add(new Platform(id, f == null ? id : f.complex(),
                    new double[] {stop.location().lon(), stop.location().lat()}, bearing, z, lvl, tracks));
        }
        return out;
    }

    private List<Complex> complexes(List<Platform> platforms) {
        Map<String, Set<String>> routesAt = routesByStation();
        Map<String, List<Platform>> members = new LinkedHashMap<>();
        platforms.forEach(p -> members.computeIfAbsent(p.complex(), k -> new ArrayList<>()).add(p));
        List<Complex> out = new ArrayList<>();
        members.forEach((id, list) -> {
            Set<String> all = new HashSet<>();
            list.forEach(p -> all.addAll(routesAt.get(p.id())));
            List<String> routes = all.stream()
                    // "6X" is the 6 running express: one bullet is enough.
                    .filter(r -> !(r.endsWith("X") && all.contains(r.substring(0, r.length() - 1))))
                    .sorted(Comparator.comparing(r -> routeOrder.getOrDefault(r, 0))).toList();
            Platform main = Collections.max(list, Comparator.comparingInt(p -> routesAt.get(p.id()).size()));
            double[] at = {
                round(list.stream().mapToDouble(p -> p.at()[1]).average().orElse(0), 6),
                round(list.stream().mapToDouble(p -> p.at()[0]).average().orElse(0), 6)};
            out.add(new Complex(id, net.stop(main.id()).map(Stop::name).orElse(id), at, routes,
                    list.stream().map(Platform::id).toList(), main.id()));
        });
        return out;
    }
}
