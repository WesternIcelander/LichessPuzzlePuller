package io.siggi.lichesspuzzlepuller;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * The rating ranges of the bands (PLAN.md §9 step 8, §4.2 step 2).
 * <p>
 * On the first build (nothing published yet) the bands are computed from the data: a grid of
 * {@link Config#bandWidth()}-point cells aligned to multiples of the width ({@code 1500..1549}), and
 * cells too thin to reach {@link Config#minPuzzlesPerBand()} on their own are merged with their
 * neighbours, so the sparse edges get wider bands. A band "meets the minimum" if any floor level of
 * {@link Quality#levels(Config)} leaves enough puzzles in it, which is the same test the per-band floor
 * relaxation ({@link Quality.FloorCounter#choose(int)}) uses.
 * <p>
 * Once published, the bands come from {@code m.txt} and are never redrawn: {@link #forState} returns
 * the published ranges unchanged.
 */
public final class BandLayout {
    /** A band's rating range, {@code lo..hi} inclusive, before slots are assigned. */
    public record Range(int lo, int hi) {
        public Range {
            if (lo > hi) throw new IllegalArgumentException("range lo > hi: " + lo + " " + hi);
        }

        public boolean contains(int rating) {
            return rating >= lo && rating <= hi;
        }
    }

    /**
     * Per-cell candidate counts for each floor level, filled in one streaming pass over the CSV.
     * Cell {@code c} covers ratings {@code c*width .. c*width+width-1}.
     */
    public static final class Histogram {
        private final List<Config.Floor> levels;
        private final int width;
        private final TreeMap<Integer, int[]> cells = new TreeMap<>();

        public Histogram(Config config) {
            this.levels = Quality.levels(config);
            this.width = config.bandWidth();
        }

        public void add(Puzzle p) {
            int[] counts = null;
            for (int i = 0; i < levels.size(); i++) {
                if (Quality.passes(p, levels.get(i))) {
                    if (counts == null) counts = cells.computeIfAbsent(Math.floorDiv(p.rating(), width), k -> new int[levels.size()]);
                    counts[i]++;
                }
            }
        }

        /** Whether no puzzle passed any floor level. */
        public boolean isEmpty() {
            return cells.isEmpty();
        }
    }

    private BandLayout() {
    }

    /**
     * The bands to use: the published ones if any are published (frozen, §4.2 step 2), otherwise
     * {@link #compute} on {@code histogram}.
     */
    public static List<Range> forState(RepoState state, Config config, Histogram histogram) {
        if (!state.bands().isEmpty()) {
            List<Range> out = new ArrayList<>();
            for (Band b : state.bands()) out.add(new Range(b.lo(), b.hi()));
            out.sort((a, b) -> Integer.compare(a.lo(), b.lo()));
            return List.copyOf(out);
        }
        return compute(config, histogram);
    }

    /**
     * Computes the first-build layout, lowest band first. The bands are contiguous and cover every cell
     * from the lowest to the highest one holding a candidate.
     * <p>
     * The cell with the most candidates (the lowest such cell on a tie) splits the grid. Below it, cells
     * are grouped greedily upward from the bottom edge: a group closes as soon as it meets the minimum.
     * Above it, the same happens downward from the top edge. So each edge band is exactly as wide as it
     * needs to be. A trailing group next to the peak that never met the minimum is merged into the band
     * on its inner side. If even the whole range can't meet the minimum, it becomes a single band.
     * An empty histogram gives no bands.
     */
    public static List<Range> compute(Config config, Histogram h) {
        if (h.isEmpty()) return List.of();
        int width = h.width;
        int min = config.minPuzzlesPerBand();
        int first = h.cells.firstKey(), last = h.cells.lastKey();
        int nCells = last - first + 1;
        int[][] cells = new int[nCells][];
        int peak = 0, peakTotal = -1;
        for (int i = 0; i < nCells; i++) {
            int[] c = h.cells.get(first + i);
            cells[i] = c != null ? c : new int[h.levels.size()];
            int total = 0;
            for (int v : cells[i]) total = Math.max(total, v);
            if (total > peakTotal) {
                peakTotal = total;
                peak = i;
            }
        }
        if (!meets(sum(cells, 0, nCells - 1), min)) {
            return List.of(new Range(first * width, (last + 1) * width - 1));
        }

        // Groups as inclusive cell-index ranges [a, b].
        List<int[]> lower = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < peak; i++) {
            if (meets(sum(cells, start, i), min)) {
                lower.add(new int[]{start, i});
                start = i + 1;
            }
        }
        int coreLo = start; // cells start..peak-1 didn't meet the minimum: they join the core band

        List<int[]> upper = new ArrayList<>(); // built top-down
        int end = nCells - 1;
        for (int i = nCells - 1; i > peak; i--) {
            if (meets(sum(cells, i, end), min)) {
                upper.add(new int[]{i, end});
                end = i - 1;
            }
        }
        int coreHi = end;

        // The core band around the peak. If it can't meet the minimum (possible only when the peak cell
        // alone doesn't), merge it into its neighbours until it does.
        while (!meets(sum(cells, coreLo, coreHi), min)) {
            if (!lower.isEmpty() && (upper.isEmpty() || lower.size() >= upper.size())) {
                coreLo = lower.removeLast()[0];
            } else if (!upper.isEmpty()) {
                coreHi = upper.removeLast()[1];
            } else {
                break; // unreachable: the whole range meets the minimum
            }
        }

        List<Range> out = new ArrayList<>();
        for (int[] g : lower) out.add(toRange(first, width, g[0], g[1]));
        out.add(toRange(first, width, coreLo, coreHi));
        for (int i = upper.size() - 1; i >= 0; i--) out.add(toRange(first, width, upper.get(i)[0], upper.get(i)[1]));
        return List.copyOf(out);
    }

    private static Range toRange(int firstCell, int width, int a, int b) {
        return new Range((firstCell + a) * width, (firstCell + b + 1) * width - 1);
    }

    private static int[] sum(int[][] cells, int a, int b) {
        int[] out = new int[cells[0].length];
        for (int i = a; i <= b; i++) {
            for (int k = 0; k < out.length; k++) out[k] += cells[i][k];
        }
        return out;
    }

    /** Whether some floor level leaves at least {@code min} candidates. */
    private static boolean meets(int[] counts, int min) {
        for (int c : counts) {
            if (c >= min) return true;
        }
        return false;
    }
}
