package io.siggi.lichesspuzzlepuller;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One line of a {@code daily/YYYY.txt} file (PLAN.md §3 Daily puzzles): the UTC day the puzzle was the
 * Lichess daily, then the same fields as a puzzle line, {@code YYYY-MM-DD;id;fen;moves;rating;themes}. The date is
 * left-most, so a reader can compare dates by cutting at the first {@code ;}.
 */
public record DailyPuzzle(LocalDate date, StoredPuzzle puzzle) {
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    public DailyPuzzle {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(puzzle, "puzzle");
        if (date.getYear() < 1000 || date.getYear() > 9999) {
            throw new IllegalArgumentException("year must have 4 digits: " + date);
        }
    }

    public String id() {
        return puzzle.id();
    }

    /** This line with another puzzle (same date). */
    public DailyPuzzle withPuzzle(StoredPuzzle p) {
        return new DailyPuzzle(date, p);
    }

    /** Parses one {@code YYYY-MM-DD;id;fen;moves;rating;themes} line. */
    public static DailyPuzzle parse(String line) {
        int fields = line.split(";", -1).length;
        if (fields != 6) throw new IllegalArgumentException("expected 6 ';'-separated fields, got " + fields);
        int semi = line.indexOf(';');
        String day = line.substring(0, semi);
        if (!DATE.matcher(day).matches()) throw new IllegalArgumentException("bad date: " + day);
        LocalDate date;
        try {
            date = LocalDate.parse(day);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("bad date: " + day);
        }
        return new DailyPuzzle(date, StoredPuzzle.parse(line.substring(semi + 1)));
    }

    /** The line form, without a line break. */
    public String toLine() {
        return date + ";" + puzzle.toLine();
    }
}
