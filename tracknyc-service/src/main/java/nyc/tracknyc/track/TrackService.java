package nyc.tracknyc.track;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import nyc.tracknyc.network.SystemNetwork;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Track layouts of the loaded networks, built on first use and again after a timetable refresh. The
 * station list and overrides are bundled under {@code resources/tracks/}.
 */
public class TrackService {

    private static final Logger log = LoggerFactory.getLogger(TrackService.class);

    private record Built(SystemNetwork network, SystemTracks tracks) {
    }

    private final Map<String, Built> cache = new ConcurrentHashMap<>();
    private final ObjectMapper json = new ObjectMapper();

    public SystemTracks tracks(SystemNetwork net) {
        Built built = cache.compute(net.system(), (system, held) -> {
            // The model is swapped as a whole on refresh, so identity tells whether it is current.
            if (held != null && held.network() == net) {
                return held;
            }
            long started = System.currentTimeMillis();
            SystemTracks tracks = TrackBuilder.build(net, stationFacts(system), overrides(system));
            log.info("built {} tracks in {} ms: {} ribbons, {} station complexes, {} crossings", system,
                    System.currentTimeMillis() - started, tracks.ribbons().size(), tracks.complexes().size(),
                    tracks.crossings().size());
            return new Built(net, tracks);
        });
        return built.tracks();
    }

    /** The complex a station belongs to. */
    public Optional<SystemTracks.Complex> complexOf(SystemNetwork net, String stationId) {
        return tracks(net).complexes().stream().filter(c -> c.stations().contains(stationId)).findFirst();
    }

    static Map<String, TrackBuilder.StationFacts> stationFacts(String system) {
        Map<String, TrackBuilder.StationFacts> out = new HashMap<>();
        try (InputStream in = TrackService.class.getResourceAsStream("/tracks/" + system + "-stations.csv")) {
            if (in == null) {
                return out;
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            reader.readLine(); // header: gtfs_stop_id,complex_id,structure,division
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                String[] f = line.split(",");
                out.put(f[0], new TrackBuilder.StationFacts(f[1], f[2], f[3]));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    TrackBuilder.Overrides overrides(String system) {
        try (InputStream in = TrackService.class.getResourceAsStream("/tracks/" + system + "-overrides.json")) {
            return in == null ? TrackBuilder.Overrides.NONE : json.readValue(in, TrackBuilder.Overrides.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
