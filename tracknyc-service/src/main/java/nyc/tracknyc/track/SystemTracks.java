package nyc.tracknyc.track;

import java.util.List;
import java.util.Map;

/** The track layout of one system, built from its timetable and served to the map as it is. */
public record SystemTracks(String system, Map<String, TrackShape> shapes, List<Ribbon> ribbons,
                           List<Crossing> crossings, List<Platform> platforms, List<Complex> complexes) {

    /**
     * The path of one route in one direction, on the shared centrelines.
     *
     * @param path  [lat, lon, lat, lon, …] in the direction of travel
     * @param lane  per vertex: lane, in lane spacings to the right of travel
     * @param z     per vertex: display height in metres
     * @param level per vertex: drawing level; higher levels cross over lower ones
     */
    public record TrackShape(String route, double[] path, double[] lane, double[] z, double[] level) {
    }

    /**
     * A stretch of track to draw, shared by {@code routes}.
     *
     * @param routeColors colour of each of the routes
     * @param colors      the distinct colours to stripe the bed with, at most four
     * @param path        [lon, lat, height, …]
     * @param why         where the drawing level came from
     */
    public record Ribbon(List<String> routes, List<String> routeColors, List<String> colors, int tracks,
                         double level, double[] path, String why) {
    }

    /** Where two lines on different levels cross. {@code at} is [lon, lat]. */
    public record Crossing(double[] at, List<String> over, List<String> under, String overWhy, String underWhy) {
    }

    /** One station's platform. {@code at} is [lon, lat]. */
    public record Platform(String id, String complex, double[] at, double bearing, double z, double level,
                           int tracks) {
    }

    /**
     * Stations joined by a transfer: one label, one departure board.
     *
     * @param at   [lat, lon]
     * @param main the member station with the most lines
     */
    public record Complex(String id, String name, double[] at, List<String> routes, List<String> stations,
                          String main) {
    }
}
