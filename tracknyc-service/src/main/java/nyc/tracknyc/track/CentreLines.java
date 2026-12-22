package nyc.tracknyc.track;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Shapes that share track are snapped onto one centreline: the first shape along a piece of track
 * lays the nodes and later ones reuse them.
 */
final class CentreLines {

    static final double SAMPLE_M = 10;
    /** Shapes closer than this and nearly parallel are the same piece of track. */
    static final double SHARE_M = 20;
    private static final double PARALLEL_COS = 0.94;

    /** A point of a centreline. {@code chain} is the centreline, {@code index} the place along it. */
    static final class Node {
        final int id;
        final double x;
        final double y;
        private final double hx;
        private final double hy;
        private final String group;
        final int chain;
        final int index;

        private Node(int id, double[] p, double[] h, String group, int chain, int index) {
            this.id = id;
            this.x = p[0];
            this.y = p[1];
            this.hx = h[0];
            this.hy = h[1];
            this.group = group;
            this.chain = chain;
            this.index = index;
        }

        double distance(double px, double py) {
            return Math.hypot(px - x, py - y);
        }

        double distance(Node other) {
            return distance(other.x, other.y);
        }
    }

    final List<Node> nodes = new ArrayList<>();
    final List<List<Integer>> chains = new ArrayList<>();
    private final Map<Long, List<Node>> grid = new HashMap<>();

    /** Points every {@link #SAMPLE_M} metres along a line of [x, y] points, ends included. */
    static List<double[]> resample(List<double[]> pts) {
        List<double[]> out = new ArrayList<>();
        out.add(pts.get(0));
        double carry = 0;
        for (int i = 1; i < pts.size(); i++) {
            double[] a = pts.get(i - 1);
            double[] b = pts.get(i);
            double len = Math.hypot(b[0] - a[0], b[1] - a[1]);
            for (double d = SAMPLE_M - carry; d <= len; d += SAMPLE_M) {
                out.add(new double[] {a[0] + (b[0] - a[0]) * d / len, a[1] + (b[1] - a[1]) * d / len});
            }
            carry = (carry + len) % SAMPLE_M;
        }
        double[] last = pts.get(pts.size() - 1);
        double[] tail = out.get(out.size() - 1);
        if (Math.hypot(last[0] - tail[0], last[1] - tail[1]) > 1) {
            out.add(last);
        }
        return out;
    }

    /** Direction of travel at point {@code i}, as a unit vector. */
    static double[] heading(List<double[]> pts, int i) {
        double[] a = pts.get(Math.max(0, i - 2));
        double[] b = pts.get(Math.min(pts.size() - 1, i + 2));
        double len = Math.hypot(b[0] - a[0], b[1] - a[1]);
        if (len == 0) {
            len = 1;
        }
        return new double[] {(b[0] - a[0]) / len, (b[1] - a[1]) / len};
    }

    private static long cell(int x, int y) {
        return ((long) x << 32) ^ (y & 0xffffffffL);
    }

    private static boolean near(Node a, Node b) {
        return a.chain == b.chain && Math.abs(a.index - b.index) <= 4;
    }

    /**
     * @param prefer the node just used: staying on its stretch of track, going the same way, wins over
     *               a slightly nearer neighbour, as hopping between two stretches would zigzag
     */
    private Node nearest(double[] p, double[] h, Node prefer, int way, String group) {
        Node best = null;
        double bestScore = SHARE_M;
        int cx = (int) Math.floor(p[0] / SHARE_M);
        int cy = (int) Math.floor(p[1] / SHARE_M);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (Node n : grid.getOrDefault(cell(cx + dx, cy + dy), List.of())) {
                    if (!Objects.equals(n.group, group)) {
                        continue;
                    }
                    double d = n.distance(p[0], p[1]);
                    double score = d - (prefer != null && near(n, prefer) ? SHARE_M / 2 : 0);
                    if (score < bestScore && d < SHARE_M
                            && Math.abs(h[0] * n.hx + h[1] * n.hy) > PARALLEL_COS) {
                        bestScore = score;
                        best = n;
                    }
                }
            }
        }
        // Never step back along the stretch being followed: stay where we are instead.
        if (best != null && prefer != null && near(best, prefer) && (best.index - prefer.index) * way < 0) {
            return prefer;
        }
        return best;
    }

    /**
     * Snaps one shape (projected [x, y] points) and returns the ids of the nodes it passes. Shapes
     * only ever share nodes with others of the same {@code group}.
     */
    List<Integer> add(List<double[]> shape, String group) {
        List<double[]> pts = resample(shape);
        List<Node> fresh = new ArrayList<>();
        List<Integer> path = new ArrayList<>();
        int own = -1;
        int way = 0;
        for (int i = 0; i < pts.size(); i++) {
            double[] p = pts.get(i);
            double[] h = heading(pts, i);
            Node last = path.isEmpty() ? null : nodes.get(path.get(path.size() - 1));
            Node n = nearest(p, h, last, way, group);
            if (n != null) {
                own = -1;
            } else {
                if (own < 0) {
                    own = chains.size();
                    chains.add(new ArrayList<>());
                }
                n = new Node(nodes.size(), p, h, group, own, chains.get(own).size());
                nodes.add(n);
                chains.get(own).add(n.id);
                fresh.add(n);
            }
            if (last == n) {
                continue;
            }
            if (last != null && last.chain != n.chain) {
                way = 0;
            }
            // Fill in nodes skipped on the same stretch, so shared track is made of the same edges.
            if (last != null && near(last, n)) {
                int dir = Integer.signum(n.index - last.index);
                way = dir;
                for (int k = last.index + dir; k != n.index; k += dir) {
                    path.add(chains.get(n.chain).get(k));
                }
            }
            if (path.size() > 1 && path.get(path.size() - 2) == n.id) {
                path.remove(path.size() - 1);
            } else {
                path.add(n.id);
            }
        }
        dropNoise(path, fresh);
        removeDoublingBack(path);
        List<Integer> whole = refill(path);
        // Added after the shape is done, so a shape never snaps onto itself (loops, terminals).
        for (Node n : fresh) {
            long key = cell((int) Math.floor(n.x / SHARE_M), (int) Math.floor(n.y / SHARE_M));
            grid.computeIfAbsent(key, k -> new ArrayList<>()).add(n);
        }
        return whole;
    }

    /** A centreline of one or two points is noise from sampling, not a piece of track. */
    private void dropNoise(List<Integer> path, List<Node> fresh) {
        Set<Integer> noise = new HashSet<>();
        for (Node n : fresh) {
            if (chains.get(n.chain).size() < 3) {
                noise.add(n.id);
            }
        }
        for (int i = path.size() - 2; i > 0; i--) {
            if (noise.contains(path.get(i))) {
                path.remove(i);
            }
        }
        fresh.removeIf(n -> noise.contains(n.id) && !path.contains(n.id));
    }

    /** What zigzags remain are sideways steps between stretches. */
    private void removeDoublingBack(List<Integer> path) {
        for (int i = 1; i + 1 < path.size();) {
            Node a = nodes.get(path.get(i - 1));
            Node b = nodes.get(path.get(i));
            Node c = nodes.get(path.get(i + 1));
            double len = a.distance(b) * b.distance(c);
            double cos = ((b.x - a.x) * (c.x - b.x) + (b.y - a.y) * (c.y - b.y)) / (len == 0 ? 1 : len);
            if (cos < 0.5) {
                path.remove(i);
                i = Math.max(1, i - 1);
            } else {
                i++;
            }
        }
    }

    /** Dropping points leaves shortcuts; puts back the track's own nodes. */
    private List<Integer> refill(List<Integer> path) {
        List<Integer> whole = new ArrayList<>(path.subList(0, Math.min(1, path.size())));
        for (int i = 1; i < path.size(); i++) {
            Node a = nodes.get(path.get(i - 1));
            Node b = nodes.get(path.get(i));
            int gap = b.index - a.index;
            if (a.chain == b.chain && Math.abs(gap) <= 6) {
                for (int k = 1; k < Math.abs(gap); k++) {
                    whole.add(chains.get(a.chain).get(a.index + k * Integer.signum(gap)));
                }
            }
            whole.add(b.id);
        }
        return whole;
    }
}
