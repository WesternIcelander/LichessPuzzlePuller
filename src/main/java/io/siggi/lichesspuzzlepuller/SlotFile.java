package io.siggi.lichesspuzzlepuller;

import java.util.ArrayList;
import java.util.List;

/**
 * The contents of one {@code d/NNNNN.txt} data slot in format {@code #v1}: a header line, then one
 * puzzle per line (PLAN.md §3).
 * <p>
 * {@code lines} is indexed by line number (0 = the first line after the header). There are no blank
 * lines and no {@code null} entries: a removed puzzle's line is deleted and later lines shift up
 * (PLAN.md §3, §4.2 step 4). The list is unmodifiable.
 */
public record SlotFile(int slot, List<StoredPuzzle> lines) {
    public static final String HEADER = "#v1";

    public SlotFile {
        if (slot < 0) throw new IllegalArgumentException("negative slot " + slot);
        lines = List.copyOf(lines); // rejects null entries
    }

    /** Relative path of a slot's file, e.g. {@code d/01200.txt}. */
    public static String fileName(int slot) {
        return String.format("d/%05d.txt", slot);
    }

    /** Number of puzzles (lines after the header). */
    public int puzzleCount() {
        return lines.size();
    }

    /**
     * Parses a slot file. Line breaks may be {@code \n} or {@code \r\n}; a final line break is optional.
     *
     * @throws IllegalArgumentException if the header isn't {@code #v1}, a line is blank, or a line doesn't parse
     */
    public static SlotFile parse(int slot, String text) {
        List<String> raw = splitLines(text);
        if (raw.isEmpty() || !raw.getFirst().equals(HEADER)) {
            throw new IllegalArgumentException(fileName(slot) + ": first line must be " + HEADER);
        }
        List<StoredPuzzle> lines = new ArrayList<>(raw.size() - 1);
        for (int i = 1; i < raw.size(); i++) {
            String line = raw.get(i);
            if (line.isBlank()) {
                throw new IllegalArgumentException(fileName(slot) + " line " + (i + 1) + ": blank line");
            }
            try {
                lines.add(StoredPuzzle.parse(line));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(fileName(slot) + " line " + (i + 1) + ": " + e.getMessage(), e);
            }
        }
        return new SlotFile(slot, lines);
    }

    /** The file's text: the header and one line per entry, each ending in {@code \n}. */
    public String format() {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        for (StoredPuzzle p : lines) {
            sb.append(p.toLine()).append('\n');
        }
        return sb.toString();
    }

    /** Splits text into lines; {@code \r\n} counts as one break, and a trailing break adds no empty line. */
    static List<String> splitLines(String text) {
        List<String> out = new ArrayList<>(List.of(text.split("\r?\n", -1)));
        if (!out.isEmpty() && out.getLast().isEmpty()) out.removeLast();
        return out;
    }
}
