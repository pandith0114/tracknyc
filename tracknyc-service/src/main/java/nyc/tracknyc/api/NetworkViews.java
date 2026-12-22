package nyc.tracknyc.api;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import nyc.tracknyc.network.NetworkModel;
import nyc.tracknyc.network.Route;
import nyc.tracknyc.network.Stop;
import nyc.tracknyc.network.SystemNetwork;
import nyc.tracknyc.network.Trip;
import nyc.tracknyc.track.SystemTracks;

/** Builds the static JSON / GeoJSON documents served to the map. Pure functions over the model. */
public final class NetworkViews {

    private NetworkViews() {
    }

    public record RouteView(String system, String id, String publicId, String shortName, String longName,
                            String color, String textColor) {
        static RouteView of(Route r) {
            return new RouteView(r.system(), r.id(), NetworkModel.publicId(r.system(), r.id()), r.displayName(),
                    r.longName(), "#" + r.color(), "#" + r.textColor());
        }
    }

    public static List<RouteView> routes(SystemNetwork net) {
        List<RouteView> out = new ArrayList<>();
        net.routes().stream().sorted((a, b) -> a.displayName().compareToIgnoreCase(b.displayName()))
                .forEach(r -> out.add(RouteView.of(r)));
        return out;
    }

    /** One LineString feature per track shape, carrying the lane, height and level of each vertex. */
    public static Map<String, Object> lines(SystemNetwork net, SystemTracks tracks) {
        List<Map<String, Object>> features = new ArrayList<>();
        tracks.shapes().forEach((shapeId, shape) -> {
            Route r = net.route(shape.route()).orElse(null);
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("system", net.system());
            props.put("routeId", shape.route());
            props.put("route", r == null ? shape.route() : r.displayName());
            props.put("color", "#" + (r == null ? "808183" : r.color()));
            props.put("shapeId", shapeId);
            props.put("lane", shape.lane());
            props.put("z", shape.z());
            props.put("level", shape.level());
            List<double[]> coords = new ArrayList<>(shape.path().length / 2);
            for (int i = 0; i < shape.path().length; i += 2) {
                coords.add(new double[] {shape.path()[i + 1], shape.path()[i]});
            }
            features.add(feature(Map.of("type", "LineString", "coordinates", coords), props));
        });
        return featureCollection(features);
    }

    /** Stations with the routes that stop there. */
    public static Map<String, Object> stations(SystemNetwork net) {
        Map<String, Set<String>> routesAtStation = new HashMap<>();
        for (Trip t : net.trips()) {
            for (int i = 0; i < t.stopCount(); i++) {
                String station = net.stationOf(t.stopId(i)).map(Stop::id).orElse(t.stopId(i));
                routesAtStation.computeIfAbsent(station, k -> new TreeSet<>()).add(t.routeId());
            }
        }
        List<Map<String, Object>> features = new ArrayList<>();
        for (Stop s : net.stations()) {
            Set<String> routes = routesAtStation.get(s.id());
            if (routes == null) {
                continue; // stations nothing stops at are noise on the map
            }
            Map<String, Object> props = new LinkedHashMap<>();
            props.put("id", NetworkModel.publicId(net.system(), s.id()));
            props.put("system", net.system());
            props.put("name", s.name());
            props.put("routes", List.copyOf(routes));
            features.add(feature(Map.of("type", "Point",
                    "coordinates", new double[] {s.location().lon(), s.location().lat()}), props));
        }
        return featureCollection(features);
    }

    static Map<String, Object> feature(Map<String, Object> geometry, Map<String, Object> props) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("type", "Feature");
        f.put("geometry", geometry);
        f.put("properties", props);
        return f;
    }

    public static Map<String, Object> featureCollection(List<Map<String, Object>> features) {
        Map<String, Object> fc = new LinkedHashMap<>();
        fc.put("type", "FeatureCollection");
        fc.put("features", features);
        return fc;
    }

    /** Merges several FeatureCollections (one per system) into one. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> merge(List<Map<String, Object>> collections) {
        List<Map<String, Object>> all = new ArrayList<>();
        for (Map<String, Object> fc : collections) {
            all.addAll((List<Map<String, Object>>) fc.get("features"));
        }
        return featureCollection(all);
    }
}
