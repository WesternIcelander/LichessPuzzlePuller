package io.siggi.lichesspuzzlepuller;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Puzzle quality (PLAN.md §4.1): a hard floor that decides whether a puzzle may <em>stay</em>
 * published, a ranking that decides which <em>new</em> puzzles get in, and per-band floor
 * relaxation for bands too thin to reach their minimum file count.
 */
public final class Quality {
    private Quality() {
    }

    /** Whether {@code p} passes {@code floor}: popularity, plays and rating deviation all within it. */
    public static boolean passes(Puzzle p, Config.Floor floor) {
        return p.popularity() >= floor.minPopularity()
                && p.plays() >= floor.minPlays()
                && p.ratingDeviation() <= floor.maxRatingDeviation();
    }

    /** The floor levels to try, strictest first: {@code config.floor()}, then each relaxed floor in order. */
    public static List<Config.Floor> levels(Config config) {
        List<Config.Floor> levels = new ArrayList<>(1 + config.relaxedFloors().size());
        levels.add(config.floor());
        levels.addAll(config.relaxedFloors());
        return List.copyOf(levels);
    }

    /**
     * Best-first ranking: higher popularity, then more plays, then lower rating deviation, then a
     * seeded hash of the id, then the id itself. The id makes the order total, so the result is
     * deterministic for any input order.
     */
    public static Comparator<Puzzle> ranking(long seed) {
        return Comparator.comparingInt(Puzzle::popularity).reversed()
                .thenComparing(Comparator.comparingInt(Puzzle::plays).reversed())
                .thenComparingInt(Puzzle::ratingDeviation)
                .thenComparing((a, b) -> Long.compareUnsigned(idHash(a.id(), seed), idHash(b.id(), seed)))
                .thenComparing(Puzzle::id);
    }

    /**
     * Stable 64-bit hash of a puzzle id under {@code seed}: FNV-1a over the UTF-8 bytes, started from
     * the seed, then a SplitMix64 finalizer. Independent of the JVM and of {@link String#hashCode()},
     * so the tie-break is the same on every run and machine.
     */
    public static long idHash(String id, long seed) {
        long h = 0xcbf29ce484222325L ^ mix(seed);
        for (byte b : id.getBytes(StandardCharsets.UTF_8)) {
            h ^= (b & 0xff);
            h *= 0x100000001b3L;
        }
        return mix(h);
    }

    private static long mix(long z) {
        z += 0x9e3779b97f4a7c15L;
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    /**
     * The floor a band uses.
     *
     * @param level   index into {@link #levels(Config)}: 0 is the normal floor, higher is more relaxed
     * @param floor   the floor itself
     * @param passing how many of the band's candidates pass it
     * @param reachedMinimum whether {@code passing} reaches the band's minimum; if no level does,
     *                the loosest level is chosen and this is {@code false} (the band may need widening)
     */
    public record FloorChoice(int level, Config.Floor floor, int passing, boolean reachedMinimum) {
    }

    /**
     * Counts, for one band, how many candidate puzzles pass each floor level, so the band's floor can
     * be chosen in a single streaming pass over the CSV.
     */
    public static final class FloorCounter {
        private final List<Config.Floor> levels;
        private final int[] counts;

        public FloorCounter(Config config) {
            this.levels = levels(config);
            this.counts = new int[levels.size()];
        }

        public void add(Puzzle p) {
            for (int i = 0; i < counts.length; i++) {
                if (passes(p, levels.get(i))) counts[i]++;
            }
        }

        /** Candidates passing level {@code level}. */
        public int count(int level) {
            return counts[level];
        }

        /**
         * The strictest level with at least {@code minPuzzles} passing candidates; if none has, the
         * loosest level (most candidates), with {@code reachedMinimum = false}.
         */
        public FloorChoice choose(int minPuzzles) {
            for (int i = 0; i < counts.length; i++) {
                if (counts[i] >= minPuzzles) return new FloorChoice(i, levels.get(i), counts[i], true);
            }
            int last = counts.length - 1;
            return new FloorChoice(last, levels.get(last), counts[last], false);
        }
    }

    /**
     * Chooses the floor for one band from its candidates (all puzzles whose rating falls in the band):
     * the normal floor if it leaves at least {@link Config#minPuzzlesPerBand()}, otherwise the first
     * relaxed floor that does, otherwise the loosest.
     */
    public static FloorChoice chooseFloor(Config config, Iterable<Puzzle> bandCandidates) {
        FloorCounter counter = new FloorCounter(config);
        for (Puzzle p : bandCandidates) counter.add(p);
        return counter.choose(config.minPuzzlesPerBand());
    }
}
