package io.siggi.lichesspuzzlepuller;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Daily history from the CSV in monthly mode (PLAN.md §3 Daily puzzles, "History"):
 * <ul>
 *   <li>Every source row with a {@code DailyDate} is a daily on the UTC date and time (to the second) of that
 *       timestamp. It's added only if
 *       its id isn't in {@code daily/} yet <b>and</b> that date has no line yet (in the published state), so days
 *       recorded by daily mode win. Several CSV dailies on one free day are all added, in timestamp order (the
 *       prefab shows a day's last line).</li>
 *   <li>Every published daily still in the source gets the same refresh rules as a {@code d/} line: its rating is
 *       rewritten if it changed by at least {@link Config#ratingRewriteMargin()}; FEN, moves and themes if they
 *       changed. Its day never changes.</li>
 *   <li>A published daily's time is corrected to the source's exact {@code DailyDate} time if that timestamp's UTC
 *       date equals the recorded date (daily mode records the time of the first check that saw the puzzle, up to about
 *       an hour late). If the dates differ (a rotation just before midnight UTC), the line is kept as recorded.
 *       Lines are kept sorted by date, then time.</li>
 *   <li>A published daily whose puzzle is missing from a source published <em>after</em> its day is removed
 *       (Lichess deleted it). Days on or after the source's date are kept: daily mode may have recorded them after
 *       the dump.</li>
 *   <li>No quality floor applies.</li>
 * </ul>
 * Usage: feed every source puzzle to {@link #add(Puzzle)} (alongside the {@link Planner}), then {@link #finish()}.
 * Only published dailies and the source's dailies are kept in memory. The result doesn't depend on the input order
 * (a duplicate source id: the first row counts).
 */
public final class DailyHistory {
    /**
     * @param kept           published dailies that stay (refreshed or not)
     * @param ratingUpdated  of those, how many got a new rating
     * @param contentUpdated of those, how many got a new FEN, moves or themes
     * @param timeCorrected  of those, how many got the source's exact time
     * @param removed        published dailies missing from a source published after their day
     * @param added          dailies added from the source
     * @param skippedTaken   new source dailies not added because their day already has a published line
     */
    public record Summary(int kept, int ratingUpdated, int contentUpdated, int timeCorrected, int removed, int added,
                          int skippedTaken) {
        public String describe() {
            return "kept " + kept + ", rating-updated " + ratingUpdated + ", content-updated " + contentUpdated
                    + ", time-corrected " + timeCorrected + ", removed " + removed + ", added " + added
                    + (skippedTaken == 0 ? "" : " (" + skippedTaken + " in the CSV skipped: day already recorded)");
        }
    }

    /**
     * @param daily   the new daily files, by year (years without lines are left out)
     * @param summary what changed
     * @param changed whether any daily line differs from the published state
     */
    public record Result(SortedMap<Integer, DailyFile> daily, Summary summary, boolean changed) {
    }

    private record SourceDaily(Instant time, StoredPuzzle puzzle) {
    }

    private final RepoState state;
    private final LocalDate sourceDate;
    private final Config config;
    private final Map<String, LocalDate> published;
    private final Set<LocalDate> publishedDays = new HashSet<>();
    /** Source data of published dailies, by id. */
    private final Map<String, Puzzle> current = new HashMap<>();
    /** Source dailies, by id (the first row of an id counts). */
    private final Map<String, SourceDaily> sourceDailies = new HashMap<>();
    private final Set<String> seen = new HashSet<>();
    private boolean finished;

    /**
     * @param state      the published state (its {@code daily/} files)
     * @param sourceDate the UTC date the source CSV was published ({@code Last-Modified})
     */
    public DailyHistory(RepoState state, LocalDate sourceDate, Config config) {
        this.state = Objects.requireNonNull(state);
        this.sourceDate = Objects.requireNonNull(sourceDate);
        this.config = Objects.requireNonNull(config);
        this.published = state.dailyIndex();
        publishedDays.addAll(published.values());
    }

    /** Convenience: runs over all of {@code puzzles} at once. */
    public static Result plan(RepoState state, LocalDate sourceDate, Iterable<Puzzle> puzzles, Config config) {
        DailyHistory h = new DailyHistory(state, sourceDate, config);
        for (Puzzle p : puzzles) h.add(p);
        return h.finish();
    }

    /** Feeds one source puzzle. */
    public void add(Puzzle p) {
        if (finished) throw new IllegalStateException("already finished");
        if (!published.containsKey(p.id()) && p.dailyDate() == null) return;
        if (!seen.add(p.id())) return; // duplicate source row
        if (published.containsKey(p.id())) {
            current.put(p.id(), p);
        } else {
            sourceDailies.put(p.id(), new SourceDaily(p.dailyDate(), StoredPuzzle.of(p)));
        }
    }

    /** Computes the new daily files. The instance can't be used afterwards. */
    public Result finish() {
        if (finished) throw new IllegalStateException("already finished");
        finished = true;
        int kept = 0, ratingUpdated = 0, contentUpdated = 0, timeCorrected = 0, removed = 0, added = 0, skippedTaken = 0;

        // Published lines, in order: refreshed, kept or removed.
        List<DailyPuzzle> lines = new ArrayList<>();
        for (DailyFile f : state.daily().values()) {
            for (DailyPuzzle old : f.lines()) {
                Puzzle now = current.get(old.id());
                if (now == null) {
                    if (sourceDate.isAfter(old.date())) {
                        removed++;
                    } else {
                        kept++;
                        lines.add(old);
                    }
                    continue;
                }
                kept++;
                StoredPuzzle o = old.puzzle();
                int rating = o.rating();
                if (Math.abs(now.rating() - o.rating()) >= config.ratingRewriteMargin()) {
                    rating = now.rating();
                    ratingUpdated++;
                }
                StoredPuzzle np = new StoredPuzzle(o.id(), now.fen(), now.moves(), rating, now.themes());
                if (!np.fen().equals(o.fen()) || !np.moves().equals(o.moves()) || !np.themes().equals(o.themes())) {
                    contentUpdated++;
                }
                DailyPuzzle line = old.withPuzzle(np);
                if (now.dailyDate() != null) {
                    DailyPuzzle exact = DailyPuzzle.at(now.dailyDate(), np);
                    if (exact.date().equals(old.date()) && !exact.time().equals(old.time())) {
                        line = line.withTime(exact.time());
                        timeCorrected++;
                    }
                }
                lines.add(line);
            }
        }

        // Source dailies on days that have no published line, in time order (then id).
        List<SourceDaily> fresh = new ArrayList<>(sourceDailies.values());
        fresh.sort(Comparator.comparing(SourceDaily::time).thenComparing(d -> d.puzzle().id()));
        for (SourceDaily d : fresh) {
            DailyPuzzle line = DailyPuzzle.at(d.time(), d.puzzle());
            if (publishedDays.contains(line.date())) {
                skippedTaken++;
                continue;
            }
            lines.add(line);
            added++;
        }
        // By date, then time. Stable: lines with the same date and time keep their order (published first, then
        // new ones in timestamp-then-id order).
        lines.sort(DailyPuzzle.ORDER);

        Map<Integer, List<DailyPuzzle>> byYear = new TreeMap<>();
        for (DailyPuzzle d : lines) byYear.computeIfAbsent(d.date().getYear(), y -> new ArrayList<>()).add(d);
        SortedMap<Integer, DailyFile> daily = new TreeMap<>();
        for (Map.Entry<Integer, List<DailyPuzzle>> e : byYear.entrySet()) {
            daily.put(e.getKey(), new DailyFile(e.getKey(), e.getValue()));
        }
        SortedMap<Integer, DailyFile> old = new TreeMap<>();
        for (DailyFile f : state.daily().values()) if (!f.lines().isEmpty()) old.put(f.year(), f);
        boolean changed = !old.equals(daily);
        return new Result(daily, new Summary(kept, ratingUpdated, contentUpdated, timeCorrected, removed, added,
                skippedTaken), changed);
    }
}
