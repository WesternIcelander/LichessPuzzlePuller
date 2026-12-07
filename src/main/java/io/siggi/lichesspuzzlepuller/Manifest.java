package io.siggi.lichesspuzzlepuller;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The manifest {@code m.txt} (PLAN.md §3): line-based {@code key args…} under a {@code #m1} header.
 * <pre>
 * #m1
 * built 2026-12-07
 * source lichess_db_puzzle 2026-12-01T10:15:30Z
 * rating 500 549 slots 0 19
 * rating 550 599 slots 20 39 4000 4004
 * daily 2020 2026
 * </pre>
 * {@code rating lo hi slots a b [c d …]}: puzzles rated {@code lo..hi} (inclusive) are in the slots of
 * the inclusive ranges {@code a..b}, {@code c..d}, …, in that order. A band that grows later gets
 * more ranges appended, so its existing slots never move.
 * <p>
 * {@code daily first last}: the files {@code daily/first.txt … daily/last.txt} are published (PLAN.md §3
 * Daily puzzles). The line is absent when there are no daily files.
 * <p>
 * Lines with any other key are kept verbatim in {@link #otherLines()} (old prefabs and this tool
 * ignore unknown keys, but the tool must not drop them). If such a line contains a {@code slots}
 * token, the ranges after it are treated as taken ({@link #reservedSlots()}), so the tool never
 * allocates a slot another content type uses. Blank lines are ignored.
 *
 * @param built  value of the {@code built} line, or {@code null} if absent
 * @param source value of the {@code source} line, or {@code null} if absent
 * @param daily  the {@code daily} line's years, or {@code null} if absent
 */
public record Manifest(String built, String source, List<Band> bands, DailyRange daily, List<String> otherLines) {
    public static final String FILE_NAME = "m.txt";
    public static final String HEADER = "#m1";

    /** The published daily years, {@code first..last} inclusive. */
    public record DailyRange(int first, int last) {
        public DailyRange {
            if (first < 1000 || last > 9999 || first > last) {
                throw new IllegalArgumentException("bad daily range " + first + " " + last);
            }
        }

        @Override
        public String toString() {
            return first + " " + last;
        }
    }

    /** A manifest without a {@code daily} line. */
    public Manifest(String built, String source, List<Band> bands, List<String> otherLines) {
        this(built, source, bands, null, otherLines);
    }

    /** This manifest with {@code daily} replaced. */
    public Manifest withDaily(DailyRange daily) {
        return new Manifest(built, source, bands, daily, otherLines);
    }

    public Manifest {
        bands = List.copyOf(bands);
        otherLines = List.copyOf(otherLines);
        // Bands must not overlap in rating and must not share slots, with each other or with other content.
        List<Band> byLo = new ArrayList<>(bands);
        byLo.sort(Comparator.comparingInt(Band::lo));
        for (int i = 1; i < byLo.size(); i++) {
            Band a = byLo.get(i - 1), b = byLo.get(i);
            if (b.lo() <= a.hi()) {
                throw new IllegalArgumentException("bands overlap: " + a.lo() + "-" + a.hi()
                        + " and " + b.lo() + "-" + b.hi());
            }
        }
        SortedSet<Integer> seen = new TreeSet<>(reservedSlots(otherLines));
        for (Band b : bands) {
            for (int s : b.slots()) {
                if (!seen.add(s)) throw new IllegalArgumentException("slot " + s + " is used twice");
            }
        }
    }

    /** The manifest of an empty repo. */
    public static Manifest empty() {
        return new Manifest(null, null, List.of(), List.of());
    }

    /** Slots taken by lines other than {@code rating} bands. */
    public SortedSet<Integer> reservedSlots() {
        return reservedSlots(otherLines);
    }

    /** Every slot the manifest refers to. */
    public SortedSet<Integer> usedSlots() {
        SortedSet<Integer> out = new TreeSet<>(reservedSlots());
        for (Band b : bands) out.addAll(b.slots());
        return Collections.unmodifiableSortedSet(out);
    }

    /**
     * Parses manifest text.
     *
     * @throws IllegalArgumentException on a missing header, a malformed {@code built}/{@code source}/
     *                                  {@code rating} line, overlapping bands, or a slot outside
     *                                  {@code 0..slotLimit-1} or used twice
     */
    public static Manifest parse(String text, int slotLimit) {
        List<String> lines = SlotFile.splitLines(text);
        if (lines.isEmpty() || !lines.getFirst().equals(HEADER)) {
            throw new IllegalArgumentException(FILE_NAME + ": first line must be " + HEADER);
        }
        String built = null, source = null;
        List<Band> bands = new ArrayList<>();
        DailyRange daily = null;
        List<String> other = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) continue;
            String where = FILE_NAME + " line " + (i + 1) + ": ";
            String[] t = line.trim().split("\\s+");
            try {
                switch (t[0]) {
                    case "built" -> {
                        if (built != null) throw new IllegalArgumentException("second 'built' line");
                        built = rest(line, t);
                    }
                    case "source" -> {
                        if (source != null) throw new IllegalArgumentException("second 'source' line");
                        source = rest(line, t);
                    }
                    case "rating" -> {
                        if (t.length < 4 || !t[3].equals("slots")) {
                            throw new IllegalArgumentException("expected 'rating lo hi slots a b …'");
                        }
                        bands.add(new Band(parseInt(t[1]), parseInt(t[2]), parseRanges(t, 4)));
                    }
                    case "daily" -> {
                        if (daily != null) throw new IllegalArgumentException("second 'daily' line");
                        if (t.length != 3) throw new IllegalArgumentException("expected 'daily first last'");
                        daily = new DailyRange(parseInt(t[1]), parseInt(t[2]));
                    }
                    default -> {
                        int k = List.of(t).indexOf("slots");
                        if (k >= 0) parseRanges(t, k + 1); // validate now
                        other.add(line);
                    }
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(where + e.getMessage(), e);
            }
        }
        Manifest m;
        try {
            m = new Manifest(built, source, bands, daily, other);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(FILE_NAME + ": " + e.getMessage(), e);
        }
        for (int s : m.usedSlots()) {
            if (s >= slotLimit) {
                throw new IllegalArgumentException(FILE_NAME + ": slot " + s + " is not below the slot limit " + slotLimit);
            }
        }
        return m;
    }

    /** The manifest text: header, {@code built}, {@code source}, bands in order, {@code daily}, then other lines. */
    public String format() {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        if (built != null) sb.append("built ").append(built).append('\n');
        if (source != null) sb.append("source ").append(source).append('\n');
        for (Band b : bands) {
            sb.append("rating ").append(b.lo()).append(' ').append(b.hi()).append(" slots");
            List<Integer> s = b.slots();
            for (int i = 0; i < s.size(); ) {
                int j = i;
                while (j + 1 < s.size() && s.get(j + 1) == s.get(j) + 1) j++;
                sb.append(' ').append(s.get(i)).append(' ').append(s.get(j));
                i = j + 1;
            }
            sb.append('\n');
        }
        if (daily != null) sb.append("daily ").append(daily).append('\n');
        for (String line : otherLines) sb.append(line).append('\n');
        return sb.toString();
    }

    private static String rest(String line, String[] t) {
        if (t.length < 2) throw new IllegalArgumentException("'" + t[0] + "' needs a value");
        String s = line.trim();
        return s.substring(t[0].length()).trim();
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a number: " + s);
        }
    }

    /** Parses inclusive {@code a b} slot ranges from {@code t[from]} to the end. */
    private static List<Integer> parseRanges(String[] t, int from) {
        int n = t.length - from;
        if (n <= 0 || n % 2 != 0) throw new IllegalArgumentException("'slots' needs pairs of numbers");
        List<Integer> out = new ArrayList<>();
        for (int i = from; i < t.length; i += 2) {
            int a = parseInt(t[i]), b = parseInt(t[i + 1]);
            if (a < 0 || a > b) throw new IllegalArgumentException("bad slot range " + a + " " + b);
            if ((long) b - a >= 1_000_000) throw new IllegalArgumentException("slot range too large: " + a + " " + b);
            for (int s = a; s <= b; s++) out.add(s);
        }
        return out;
    }

    private static SortedSet<Integer> reservedSlots(List<String> otherLines) {
        SortedSet<Integer> out = new TreeSet<>();
        for (String line : otherLines) {
            String[] t = line.trim().split("\\s+");
            int k = List.of(t).indexOf("slots");
            if (k >= 0) {
                for (int s : parseRanges(t, k + 1)) {
                    if (!out.add(s)) throw new IllegalArgumentException("slot " + s + " is used twice");
                }
            }
        }
        return out;
    }
}
