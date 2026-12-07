package io.siggi.lichesspuzzlepuller;

import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.IntStream;

/**
 * How many files each band may have (PLAN.md §6 Bands): bands average about {@link Config#avgFilesPerBand()}
 * files, shared out in proportion to each band's eligible supply, so dense bands get more.
 * <p>
 * The total is {@code bands × avgFilesPerBand}. Each band gets {@code k × supply} files for one common factor
 * {@code k}, clamped per band to:
 * <ul>
 *   <li>at most {@link Config#maxFilesPerBand()} (the hard cap), and no more files than its supply can fill
 *       ({@code ceil(supply / fileTarget)});</li>
 *   <li>at least {@link Config#minFilesPerBand()} (if the supply can fill that many);</li>
 *   <li>at least the band's current file count: a published band's budget only grows and never forces removals
 *       (this also wins over the hard cap and the supply limit).</li>
 * </ul>
 * {@code k} is solved so the clamped shares add up to the total again (re-normalized after clamping), so files a
 * clamped band can't use go to the others. If even every band at its upper bound falls short, each gets its upper
 * bound; if the lower bounds alone exceed it, each gets its lower bound. The shares are rounded by largest
 * remainder (ties to the lower band index), so the result adds up to the rounded total. Pure and deterministic.
 */
public final class FileBudget {
    private FileBudget() {
    }

    /**
     * @param supply    per band, the puzzles eligible for it (rated inside it, passing its floor; published ones included)
     * @param published per band, its current file count (0 for a new band)
     * @return per band, its file budget
     */
    public static int[] allocate(long[] supply, int[] published, Config config) {
        int n = supply.length;
        if (published.length != n) throw new IllegalArgumentException("supply and published differ in length");
        if (n == 0) return new int[0];
        double[] lo = new double[n], hi = new double[n];
        for (int i = 0; i < n; i++) {
            if (supply[i] < 0 || published[i] < 0) throw new IllegalArgumentException("negative supply or file count");
            long fillable = (supply[i] + config.fileTarget() - 1) / config.fileTarget();
            long upper = Math.min(config.maxFilesPerBand(), fillable);
            long lower = Math.min(config.minFilesPerBand(), upper);
            hi[i] = Math.max(upper, published[i]);
            lo[i] = Math.max(lower, published[i]);
        }
        double total = (double) n * config.avgFilesPerBand();

        double[] share;
        if (sum(lo) >= total) {
            share = lo;
        } else if (sum(hi) <= total) {
            share = hi;
        } else {
            // f(k) = Σ clamp(k × supply) is continuous and non-decreasing; find k with f(k) = total.
            double kHigh = 0;
            for (int i = 0; i < n; i++) if (supply[i] > 0) kHigh = Math.max(kHigh, hi[i] / supply[i]);
            double kLow = 0;
            for (int iter = 0; iter < 200; iter++) {
                double k = (kLow + kHigh) / 2;
                if (sum(clamped(k, supply, lo, hi)) < total) kLow = k;
                else kHigh = k;
            }
            share = clamped(kHigh, supply, lo, hi);
        }
        return round(share);
    }

    private static double[] clamped(double k, long[] supply, double[] lo, double[] hi) {
        double[] out = new double[supply.length];
        for (int i = 0; i < out.length; i++) out[i] = Math.min(hi[i], Math.max(lo[i], k * supply[i]));
        return out;
    }

    private static double sum(double[] a) {
        double s = 0;
        for (double v : a) s += v;
        return s;
    }

    /** Largest-remainder rounding: floors, then the remaining units to the largest fractions. */
    private static int[] round(double[] share) {
        int n = share.length;
        int[] out = new int[n];
        long target = Math.round(sum(share));
        long floors = 0;
        for (int i = 0; i < n; i++) {
            out[i] = (int) Math.floor(share[i]);
            floors += out[i];
        }
        Integer[] order = IntStream.range(0, n).boxed().toArray(Integer[]::new);
        Arrays.sort(order, Comparator.<Integer>comparingDouble(i -> -(share[i] - Math.floor(share[i])))
                .thenComparingInt(i -> i));
        for (int j = 0; j < n && floors < target; j++) {
            int i = order[j];
            if (share[i] > out[i]) {
                out[i]++;
                floors++;
            }
        }
        return out;
    }
}
