package io.siggi.lichesspuzzlepuller;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What is currently published in the repository (PLAN.md §4.2: the repo itself is the state).
 *
 * @param manifest    the parsed {@code m.txt} ({@link Manifest#empty()} if there is none)
 * @param files       the slot files of every band slot, by slot number
 * @param orphanSlots slot files present in {@code d/} that the manifest doesn't list
 *                    (left over, to be deleted by the writer)
 * @param daily       the {@code daily/YYYY.txt} files, by year (PLAN.md §3 Daily puzzles). They're read from
 *                    {@code daily/} itself; whether {@code m.txt}'s {@code daily} line matches them is the
 *                    validator's check, and the writer sets that line from these files.
 */
public record RepoState(Manifest manifest, SortedMap<Integer, SlotFile> files, SortedSet<Integer> orphanSlots,
                        SortedMap<Integer, DailyFile> daily) {

    /** Where a published puzzle lives. {@code line} is 0-based, not counting the header. */
    public record Location(int slot, int line, int storedRating) {
    }

    /** A state without daily files. */
    public RepoState(Manifest manifest, SortedMap<Integer, SlotFile> files, SortedSet<Integer> orphanSlots) {
        this(manifest, files, orphanSlots, new TreeMap<>());
    }

    public RepoState {
        daily = Collections.unmodifiableSortedMap(new TreeMap<>(daily));
        for (Map.Entry<Integer, DailyFile> e : daily.entrySet()) {
            if (e.getKey() != e.getValue().year()) {
                throw new IllegalArgumentException("year " + e.getKey() + " maps to the daily file of " + e.getValue().year());
            }
        }
        dailyIndex(daily); // rejects an id on two days
        files = Collections.unmodifiableSortedMap(new TreeMap<>(files));
        orphanSlots = Collections.unmodifiableSortedSet(new TreeSet<>(orphanSlots));
        for (Map.Entry<Integer, SlotFile> e : files.entrySet()) {
            if (e.getKey() != e.getValue().slot()) {
                throw new IllegalArgumentException("slot " + e.getKey() + " maps to file of slot " + e.getValue().slot());
            }
        }
        for (Band b : manifest.bands()) {
            for (int s : b.slots()) {
                if (!files.containsKey(s)) {
                    throw new IllegalArgumentException("band " + b.lo() + "-" + b.hi() + ": " + SlotFile.fileName(s) + " is missing");
                }
            }
        }
        index(files); // rejects duplicate ids
    }

    public static RepoState empty() {
        return new RepoState(Manifest.empty(), new TreeMap<>(), new TreeSet<>());
    }

    public boolean isEmpty() {
        return manifest.bands().isEmpty() && manifest.otherLines().isEmpty() && files.isEmpty() && daily.isEmpty();
    }

    /** This state with the daily files replaced. */
    public RepoState withDaily(SortedMap<Integer, DailyFile> daily) {
        return new RepoState(manifest, files, orphanSlots, daily);
    }

    /**
     * The {@code daily} manifest line the daily files call for: the first and last year that has at least one
     * line, or {@code null} if none has. Years without lines aren't published.
     */
    public Manifest.DailyRange dailyRange() {
        Integer first = null, last = null;
        for (DailyFile f : daily.values()) {
            if (f.lines().isEmpty()) continue;
            if (first == null) first = f.year();
            last = f.year();
        }
        return first == null ? null : new Manifest.DailyRange(first, last);
    }

    /** Every daily puzzle id → its day, in date order. */
    public Map<String, LocalDate> dailyIndex() {
        return dailyIndex(daily);
    }

    private static Map<String, LocalDate> dailyIndex(Map<Integer, DailyFile> daily) {
        Map<String, LocalDate> out = new LinkedHashMap<>();
        for (DailyFile f : daily.values()) {
            for (DailyPuzzle d : f.lines()) {
                LocalDate prev = out.putIfAbsent(d.id(), d.date());
                if (prev != null) {
                    throw new IllegalArgumentException("daily puzzle " + d.id() + " appears twice: " + prev
                            + " and " + d.date());
                }
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public List<Band> bands() {
        return manifest.bands();
    }

    /** Every published puzzle id → its location, in slot then line order. */
    public Map<String, Location> index() {
        return index(files);
    }

    private static Map<String, Location> index(Map<Integer, SlotFile> files) {
        Map<String, Location> out = new LinkedHashMap<>();
        for (SlotFile f : files.values()) {
            List<StoredPuzzle> lines = f.lines();
            for (int i = 0; i < lines.size(); i++) {
                StoredPuzzle p = lines.get(i);
                Location prev = out.putIfAbsent(p.id(), new Location(f.slot(), i, p.rating()));
                if (prev != null) {
                    throw new IllegalArgumentException("puzzle " + p.id() + " appears twice: "
                            + SlotFile.fileName(prev.slot()) + " line " + (prev.line() + 2) + " and "
                            + SlotFile.fileName(f.slot()) + " line " + (i + 2));
                }
            }
        }
        return Collections.unmodifiableMap(out);
    }
}
