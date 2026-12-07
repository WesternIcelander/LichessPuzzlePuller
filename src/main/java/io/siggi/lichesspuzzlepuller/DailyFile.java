package io.siggi.lichesspuzzlepuller;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The contents of one {@code daily/YYYY.txt} file in format {@code #d1} (PLAN.md §3 Daily puzzles): a
 * header line, then one {@link DailyPuzzle} per line.
 * <p>
 * Every date is in the file's (UTC) year, and lines are sorted by date, then time. A day may have no line or more
 * than one (the prefab shows a day's last line, the latest time). No id appears twice. There are no blank lines. The list is
 * unmodifiable.
 */
public record DailyFile(int year, List<DailyPuzzle> lines) {
    public static final String HEADER = "#d1";
    public static final String DIR = "daily";

    public DailyFile {
        if (year < 1000 || year > 9999) throw new IllegalArgumentException("year must have 4 digits: " + year);
        lines = List.copyOf(lines); // rejects null entries
        Map<String, Integer> ids = new HashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            DailyPuzzle d = lines.get(i);
            String where = fileName(year) + " line " + (i + 2) + ": ";
            if (d.date().getYear() != year) {
                throw new IllegalArgumentException(where + d.date() + " is not in " + year);
            }
            if (i > 0 && DailyPuzzle.ORDER.compare(d, lines.get(i - 1)) < 0) {
                DailyPuzzle prev = lines.get(i - 1);
                throw new IllegalArgumentException(where + d.date() + " " + d.timeText() + " is before the previous line's "
                        + prev.date() + " " + prev.timeText() + " (not sorted)");
            }
            Integer prev = ids.putIfAbsent(d.id(), i);
            if (prev != null) {
                throw new IllegalArgumentException(where + "puzzle " + d.id() + " already on line " + (prev + 2));
            }
        }
    }

    /** Relative path of a year's file, e.g. {@code daily/2026.txt}. */
    public static String fileName(int year) {
        return String.format("%s/%04d.txt", DIR, year);
    }

    /**
     * Parses a daily file. Line breaks may be {@code \n} or {@code \r\n}; a final line break is optional.
     *
     * @throws IllegalArgumentException if the header isn't {@code #d1}, a line is blank or doesn't parse,
     *                                  a date is outside {@code year}, the lines aren't sorted by date and time, or an id repeats
     */
    public static DailyFile parse(int year, String text) {
        List<String> raw = SlotFile.splitLines(text);
        if (raw.isEmpty() || !raw.getFirst().equals(HEADER)) {
            throw new IllegalArgumentException(fileName(year) + ": first line must be " + HEADER);
        }
        List<DailyPuzzle> lines = new ArrayList<>(raw.size() - 1);
        for (int i = 1; i < raw.size(); i++) {
            String line = raw.get(i);
            if (line.isBlank()) {
                throw new IllegalArgumentException(fileName(year) + " line " + (i + 1) + ": blank line");
            }
            try {
                lines.add(DailyPuzzle.parse(line));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(fileName(year) + " line " + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        return new DailyFile(year, lines);
    }

    /** The file's text: the header and one line per entry, each ending in {@code \n}. */
    public String format() {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        for (DailyPuzzle d : lines) sb.append(d.toLine()).append('\n');
        return sb.toString();
    }
}
