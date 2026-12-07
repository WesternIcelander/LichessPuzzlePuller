package io.siggi.lichesspuzzlepuller;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The incremental planner (PLAN.md §4.2 steps 3–4): from the published state and the new source data,
 * computes the new state with as few line changes as possible.
 * <ul>
 *   <li>A published puzzle that is gone from the source, or now fails its band's floor, is removed,
 *       and its line is deleted: the later lines in the file shift up (there are never blank lines, §3).</li>
 *   <li>A published puzzle whose rating left its band by more than {@link Config#bandDriftMargin()} is
 *       removed and offered to the band its rating now falls in, ahead of new puzzles. This is the only
 *       reason a puzzle moves.</li>
 *   <li>Every other published puzzle stays on its line. Its stored rating is rewritten only if it changed by
 *       at least {@link Config#ratingRewriteMargin()}; FEN, moves and themes are rewritten if they changed.</li>
 *   <li>Then each band is filled up to its budget ({@link FileBudget}: its file count × {@link Config#fileTarget()};
 *       about {@link Config#avgFilesPerBand()} files on average, in proportion to the band's eligible supply, never
 *       below its current file count) with its best-ranked
 *       unpublished candidates passing the band's floor. The chosen puzzles are placed in a seeded-random order
 *       (so every file is an even mix of the band's quality range and ratings): first into the open lines of
 *       files shorter than {@link Config#fileTarget()}, spread at random over those files (new lines go at
 *       the end), and only then into new slots (the lowest free slot numbers, appended to the band's slot list).</li>
 * </ul>
 * Each band's floor is the strictest level of {@link Quality#levels(Config)} that leaves at least
 * {@link Config#minPuzzlesPerBand()} candidates rated inside the band (§4.1 step 3). It governs both staying
 * and entry.
 * <p>
 * Usage: create, feed every source puzzle to {@link #add(Puzzle)} (one streaming pass), then {@link #finish()}.
 * Only published puzzles and each band's best {@code maxPuzzlesPerBand} (the hard cap) candidates per floor level are
 * kept in memory. The result depends only on the state, the bands, the set of puzzles and the config, not
 * on the input order (unless the source has duplicate ids).
 */
public final class Planner {
    /** Per-band counts of what changed. {@code moved*} count puzzles leaving / joining the band by drift. */
    public record BandSummary(int lo, int hi, boolean isNew, int floorLevel, int kept, int ratingUpdated,
                              int contentUpdated, int removedGone, int removedBelowFloor, int movedOut,
                              int movedIn, int added, int newSlots, int puzzles, int files, int budgetFiles) {
        public int removed() {
            return removedGone + removedBelowFloor;
        }
    }

    /**
     * @param bands        per band, lowest first
     * @param outsideBands source puzzles (passing the loosest floor) whose rating is in no band; not published
     */
    public record Summary(List<BandSummary> bands, int outsideBands) {
        public Summary {
            bands = List.copyOf(bands);
        }

        public int total(java.util.function.ToIntFunction<BandSummary> f) {
            return bands.stream().mapToInt(f).sum();
        }

        /** One line of totals. */
        public String totals() {
            return "kept " + total(BandSummary::kept)
                    + ", rating-updated " + total(BandSummary::ratingUpdated)
                    + ", content-updated " + total(BandSummary::contentUpdated)
                    + ", removed " + total(BandSummary::removed)
                    + " (gone " + total(BandSummary::removedGone) + ", below floor " + total(BandSummary::removedBelowFloor) + ")"
                    + ", moved " + total(BandSummary::movedIn) + " (drifted " + total(BandSummary::movedOut) + ")"
                    + ", added " + total(BandSummary::added)
                    + ", new slots " + total(BandSummary::newSlots)
                    + "; now " + total(BandSummary::puzzles) + " puzzles in " + total(BandSummary::files) + " files";
        }
    }

    /**
     * @param state           the new state to write
     * @param summary         what changed
     * @param changedSlots    band slots whose file content differs from the old state (new slots included)
     * @param manifestChanged whether the band list (ranges or slots) differs from the old manifest
     */
    public record Plan(RepoState state, Summary summary, SortedSet<Integer> changedSlots, boolean manifestChanged) {
        public Plan {
            changedSlots = Collections.unmodifiableSortedSet(new TreeSet<>(changedSlots));
        }

        public boolean isNoOp() {
            return changedSlots.isEmpty() && !manifestChanged;
        }
    }

    /** Convenience: plans over all of {@code puzzles} at once. */
    public static Plan plan(RepoState state, List<BandLayout.Range> bands, Iterable<Puzzle> puzzles, Config config) {
        Planner planner = new Planner(state, bands, config);
        for (Puzzle p : puzzles) planner.add(p);
        return planner.finish();
    }

    private final RepoState state;
    private final Config config;
    private final List<Config.Floor> levels;
    private final Comparator<Puzzle> ranking;
    private final Map<String, RepoState.Location> index;
    /** Bands, lowest first. */
    private final List<BandAcc> bands = new ArrayList<>();
    private final Map<Integer, BandAcc> bandBySlot = new HashMap<>();
    /** Source data of published puzzles that stay in their band (subject to the floor). */
    private final Map<String, Puzzle> stayers = new HashMap<>();
    /** Published ids already seen in the source (a duplicate row is ignored). */
    private final Set<String> seenPublished = new HashSet<>();
    private int outsideBands;
    private boolean finished;

    /** Per-band accumulator. */
    private final class BandAcc {
        final int lo, hi;
        final Band published; // null for a new band
        final int[] counts = new int[levels.size()];
        /** Best candidates per floor level (worst at the head); null once the level can't be chosen. */
        final List<PriorityQueue<Puzzle>> heaps = new ArrayList<>();
        /** Published puzzles that drifted into this band. */
        final List<Puzzle> driftedIn = new ArrayList<>();
        int maxLevel = levels.size() - 1;
        int movedOut, removedGone, removedBelowFloor, kept, ratingUpdated, contentUpdated, movedIn, added, newSlots;

        BandAcc(int lo, int hi, Band published) {
            this.lo = lo;
            this.hi = hi;
            this.published = published;
            for (int i = 0; i < levels.size(); i++) heaps.add(new PriorityQueue<>(ranking.reversed()));
        }

        void count(Puzzle p) {
            for (int i = 0; i <= maxLevel; i++) {
                if (Quality.passes(p, levels.get(i)) && ++counts[i] >= config.minPuzzlesPerBand() && i < maxLevel) {
                    // Levels looser than i can no longer be chosen (counts only grow).
                    for (int k = i + 1; k <= maxLevel; k++) heaps.set(k, null);
                    maxLevel = i;
                }
            }
        }

        void offer(Puzzle p) {
            int budget = config.maxPuzzlesPerBand();
            for (int i = 0; i <= maxLevel; i++) {
                if (!Quality.passes(p, levels.get(i))) continue;
                PriorityQueue<Puzzle> h = heaps.get(i);
                if (h.size() < budget) {
                    h.add(p);
                } else if (ranking.compare(p, h.peek()) < 0) {
                    h.poll();
                    h.add(p);
                }
            }
        }

        /** The chosen floor level: the strictest with enough candidates, else the loosest. */
        int chosenLevel() {
            for (int i = 0; i < counts.length; i++) {
                if (counts[i] >= config.minPuzzlesPerBand()) return i;
            }
            return counts.length - 1;
        }
    }

    /**
     * @param state the published state
     * @param bands the band ranges to use ({@link BandLayout#forState}); must include every published band
     *              exactly, and must not overlap
     */
    public Planner(RepoState state, List<BandLayout.Range> bands, Config config) {
        this.state = Objects.requireNonNull(state);
        this.config = Objects.requireNonNull(config);
        this.levels = Quality.levels(config);
        this.ranking = Quality.ranking(config.rankingSeed());
        this.index = state.index();
        Map<Long, Band> publishedByRange = new HashMap<>();
        for (Band b : state.bands()) publishedByRange.put(key(b.lo(), b.hi()), b);
        List<BandLayout.Range> sorted = new ArrayList<>(bands);
        sorted.sort(Comparator.comparingInt(BandLayout.Range::lo));
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).lo() <= sorted.get(i - 1).hi()) {
                throw new IllegalArgumentException("bands overlap: " + sorted.get(i - 1) + " and " + sorted.get(i));
            }
        }
        int matched = 0;
        for (BandLayout.Range r : sorted) {
            Band pub = publishedByRange.get(key(r.lo(), r.hi()));
            if (pub != null) matched++;
            BandAcc acc = new BandAcc(r.lo(), r.hi(), pub);
            this.bands.add(acc);
            if (pub != null) for (int s : pub.slots()) bandBySlot.put(s, acc);
        }
        if (matched != state.bands().size()) {
            throw new IllegalArgumentException("the band ranges must include every published band unchanged");
        }
    }

    private static long key(int lo, int hi) {
        return ((long) lo << 32) | (hi & 0xffffffffL);
    }

    private BandAcc bandFor(int rating) {
        int a = 0, b = bands.size() - 1;
        while (a <= b) {
            int m = (a + b) >>> 1;
            BandAcc acc = bands.get(m);
            if (rating < acc.lo) b = m - 1;
            else if (rating > acc.hi) a = m + 1;
            else return acc;
        }
        return null;
    }

    /** Feeds one source puzzle. */
    public void add(Puzzle p) {
        if (finished) throw new IllegalStateException("already finished");
        BandAcc target = bandFor(p.rating());
        RepoState.Location loc = index.get(p.id());
        if (loc != null) {
            if (!seenPublished.add(p.id())) return; // duplicate source row
            BandAcc home = bandBySlot.get(loc.slot());
            if (target != null) target.count(p);
            if (p.rating() < home.lo - config.bandDriftMargin() || p.rating() > home.hi + config.bandDriftMargin()) {
                home.movedOut++;
                if (target != null) target.driftedIn.add(p);
            } else {
                stayers.put(p.id(), p);
            }
            return;
        }
        if (target == null) {
            if (Quality.passes(p, levels.getLast())) outsideBands++;
            return;
        }
        target.count(p);
        target.offer(p);
    }

    /** Computes the plan. The planner can't be used afterwards. */
    public Plan finish() {
        if (finished) throw new IllegalStateException("already finished");
        finished = true;

        SortedSet<Integer> taken = new TreeSet<>(state.manifest().usedSlots());
        SlotAllocator allocator = new SlotAllocator(taken, state.orphanSlots(), config.slotLimit());
        Set<String> placed = new HashSet<>();
        SortedMap<Integer, SlotFile> newFiles = new TreeMap<>();
        List<Band> newBands = new ArrayList<>();
        List<BandSummary> summaries = new ArrayList<>();
        SortedSet<Integer> reusedOrphans = new TreeSet<>();
        int target = config.fileTarget();

        Map<BandAcc, Integer> floorLevel = new HashMap<>();
        for (BandAcc b : bands) floorLevel.put(b, b.chosenLevel());

        // File budgets (§6 Bands): shared out by each band's eligible supply (puzzles rated inside it passing
        // its floor, published ones included), never below a published band's current file count.
        long[] supply = new long[bands.size()];
        int[] publishedFiles = new int[bands.size()];
        for (int i = 0; i < bands.size(); i++) {
            BandAcc b = bands.get(i);
            supply[i] = b.counts[floorLevel.get(b)];
            publishedFiles[i] = b.published == null ? 0 : b.published.slots().size();
        }
        int[] budgetFiles = FileBudget.allocate(supply, publishedFiles, config);
        Map<BandAcc, Integer> budgetOf = new HashMap<>();
        for (int i = 0; i < bands.size(); i++) budgetOf.put(bands.get(i), budgetFiles[i]);

        // Pass 1: decide stayers in every band, so `placed` holds all of them before any filling
        // (a drifted or new puzzle can't be placed twice).
        Map<BandAcc, List<List<StoredPuzzle>>> lines = new HashMap<>();
        for (BandAcc b : bands) {
            List<List<StoredPuzzle>> files = new ArrayList<>();
            lines.put(b, files);
            if (b.published == null) continue;
            Config.Floor floor = levels.get(floorLevel.get(b));
            for (int slot : b.published.slots()) {
                List<StoredPuzzle> out = new ArrayList<>();
                for (StoredPuzzle old : state.files().get(slot).lines()) {
                    Puzzle now = stayers.get(old.id());
                    if (now == null) {
                        // Gone, or drifted (counted in movedOut): the line is deleted.
                        if (!seenPublished.contains(old.id())) b.removedGone++;
                    } else if (!Quality.passes(now, floor)) {
                        b.removedBelowFloor++;
                    } else {
                        b.kept++;
                        int rating = old.rating();
                        if (Math.abs(now.rating() - old.rating()) >= config.ratingRewriteMargin()) {
                            rating = now.rating();
                            b.ratingUpdated++;
                        }
                        StoredPuzzle np = new StoredPuzzle(old.id(), now.fen(), now.moves(), rating, now.themes());
                        if (!np.fen().equals(old.fen()) || !np.moves().equals(old.moves()) || !np.themes().equals(old.themes())) {
                            b.contentUpdated++;
                        }
                        out.add(np);
                        placed.add(old.id());
                    }
                }
                files.add(out);
            }
        }

        // Pass 2: fill each band, lowest first.
        for (BandAcc b : bands) {
            int level = floorLevel.get(b);
            Config.Floor floor = levels.get(level);
            List<List<StoredPuzzle>> files = lines.get(b);
            List<Integer> slots = new ArrayList<>(b.published == null ? List.of() : b.published.slots());

            // Candidates, best first: drifted-in puzzles, then new ones.
            List<Puzzle> drifted = new ArrayList<>();
            for (Puzzle p : b.driftedIn) if (Quality.passes(p, floor)) drifted.add(p);
            drifted.sort(ranking);
            List<Puzzle> fresh = new ArrayList<>(b.heaps.get(level));
            fresh.sort(ranking);
            Candidates cands = new Candidates(drifted, fresh, placed);

            int count = 0;
            for (List<StoredPuzzle> f : files) count += f.size();
            int budget = budgetOf.get(b) * target;

            // Choose the best candidates up to the budget (§4.1), then place them in seeded-random order:
            // first into the open lines of files below the target (spread over those files), then new slots.
            List<Candidate> chosen = new ArrayList<>();
            while (count + chosen.size() < budget) {
                Candidate c = cands.next();
                if (c == null) break;
                chosen.add(c);
            }
            for (Candidate c : chosen) {
                if (c.drifted()) b.movedIn++;
                else b.added++;
            }
            count += chosen.size();
            Shuffler rng = new Shuffler(placementSeed(b, chosen));
            rng.shuffle(chosen);
            List<List<StoredPuzzle>> openLines = new ArrayList<>();
            for (List<StoredPuzzle> f : files) {
                for (int k = f.size(); k < target; k++) openLines.add(f);
            }
            rng.shuffle(openLines);
            int next = 0;
            for (; next < chosen.size() && next < openLines.size(); next++) {
                openLines.get(next).add(chosen.get(next).stored());
            }
            while (next < chosen.size()) {
                int slot = allocator.next();
                if (state.orphanSlots().contains(slot)) reusedOrphans.add(slot);
                slots.add(slot);
                b.newSlots++;
                List<StoredPuzzle> f = new ArrayList<>();
                files.add(f);
                while (f.size() < target && next < chosen.size()) f.add(chosen.get(next++).stored());
            }

            for (int k = 0; k < files.size(); k++) {
                newFiles.put(slots.get(k), new SlotFile(slots.get(k), files.get(k)));
            }
            if (!slots.isEmpty()) newBands.add(new Band(b.lo, b.hi, slots));
            summaries.add(new BandSummary(b.lo, b.hi, b.published == null, level, b.kept, b.ratingUpdated,
                    b.contentUpdated, b.removedGone, b.removedBelowFloor, b.movedOut, b.movedIn, b.added,
                    b.newSlots, count, slots.size(), budgetOf.get(b)));
        }

        Manifest old = state.manifest();
        Manifest manifest = new Manifest(old.built(), old.source(), newBands, old.daily(), old.otherLines());
        SortedSet<Integer> orphans = new TreeSet<>(state.orphanSlots());
        orphans.removeAll(reusedOrphans);
        RepoState newState = new RepoState(manifest, newFiles, orphans, state.daily());

        SortedSet<Integer> changed = new TreeSet<>();
        for (SlotFile f : newFiles.values()) {
            if (!f.equals(state.files().get(f.slot()))) changed.add(f.slot());
        }
        List<Band> oldBands = new ArrayList<>(old.bands());
        oldBands.sort(Comparator.comparingInt(Band::lo));
        boolean manifestChanged = !oldBands.equals(newBands);
        return new Plan(newState, new Summary(summaries, outsideBands), changed, manifestChanged);
    }

    private record Candidate(StoredPuzzle stored, boolean drifted) {
    }

    /**
     * The seed for placing a band's chosen puzzles: the ranking seed, the band's range and the chosen ids
     * (in rank order), so the placement is deterministic for the same input but differs between bands and updates.
     */
    private long placementSeed(BandAcc b, List<Candidate> chosen) {
        long h = Shuffler.mix(config.rankingSeed() ^ key(b.lo, b.hi));
        for (Candidate c : chosen) h = Shuffler.mix(h ^ Quality.idHash(c.stored().id(), config.rankingSeed()));
        return h;
    }

    /**
     * A seeded Fisher–Yates shuffle over a SplitMix64 stream. Written out (rather than {@link Collections#shuffle})
     * so the placement never depends on the JDK's implementation.
     */
    static final class Shuffler {
        private long state;

        Shuffler(long seed) {
            this.state = seed;
        }

        static long mix(long z) {
            z += 0x9e3779b97f4a7c15L;
            z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
            z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
            return z ^ (z >>> 31);
        }

        long nextLong() {
            state += 0x9e3779b97f4a7c15L;
            long z = state;
            z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
            z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
            return z ^ (z >>> 31);
        }

        /** In {@code [0, bound)}: the high 32 random bits scaled to the bound (the bias is negligible here). */
        int nextInt(int bound) {
            return (int) (((nextLong() >>> 32) * bound) >>> 32);
        }

        <T> void shuffle(List<T> list) {
            for (int i = list.size() - 1; i > 0; i--) Collections.swap(list, i, nextInt(i + 1));
        }
    }

    /** Drifted-in puzzles first, then new ones, skipping ids already placed. */
    private static final class Candidates {
        private final List<Puzzle> drifted, fresh;
        private final Set<String> placed;
        private int di, fi;

        Candidates(List<Puzzle> drifted, List<Puzzle> fresh, Set<String> placed) {
            this.drifted = drifted;
            this.fresh = fresh;
            this.placed = placed;
        }

        private void skipPlaced() {
            while (di < drifted.size() && placed.contains(drifted.get(di).id())) di++;
            while (di >= drifted.size() && fi < fresh.size() && placed.contains(fresh.get(fi).id())) fi++;
        }

        boolean hasNext() {
            skipPlaced();
            return di < drifted.size() || fi < fresh.size();
        }

        Candidate next() {
            if (!hasNext()) return null;
            boolean isDrifted = di < drifted.size();
            Puzzle p = isDrifted ? drifted.get(di++) : fresh.get(fi++);
            placed.add(p.id());
            return new Candidate(StoredPuzzle.of(p), isDrifted);
        }
    }

    /**
     * Hands out free slots, lowest first: slots the manifest doesn't use, avoiding slots whose files are
     * still present as orphans (just retired, possibly still in a prefab's stale manifest) until nothing else is left.
     */
    private static final class SlotAllocator {
        private final Set<Integer> taken;
        private final Set<Integer> orphans;
        private final int limit;
        private int next;
        private boolean orphansAllowed;

        SlotAllocator(Set<Integer> taken, Set<Integer> orphans, int limit) {
            this.taken = new HashSet<>(taken);
            this.orphans = orphans;
            this.limit = limit;
        }

        int next() {
            while (true) {
                while (next < limit && (taken.contains(next) || (!orphansAllowed && orphans.contains(next)))) next++;
                if (next < limit) {
                    taken.add(next);
                    return next++;
                }
                if (orphansAllowed) throw new IllegalStateException("out of slots: all " + limit + " are in use");
                orphansAllowed = true;
                next = 0;
            }
        }
    }
}
