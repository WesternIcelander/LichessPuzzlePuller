package io.siggi.lichesspuzzlepuller;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One line of a {@code daily/YYYY.txt} file (PLAN.md §3 Daily puzzles): the UTC date and the UTC time (to the second)
 * the puzzle became the Lichess daily, then the same fields as a puzzle line,
 * {@code YYYY-MM-DD;HH:MM:SS;id;fen;moves;rating;themes}. The date stays left-most, so a reader can compare dates by
 * cutting at the first {@code ;}.
 */
public record DailyPuzzle(LocalDate date, LocalTime time, StoredPuzzle puzzle) {
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern TIME = Pattern.compile("\\d{2}:\\d{2}:\\d{2}");

    /** Sort order of a daily file's lines: by date, then time. */
    public static final Comparator<DailyPuzzle> ORDER =
            Comparator.comparing(DailyPuzzle::date).thenComparing(DailyPuzzle::time);

    public DailyPuzzle {
        Objects.requireNonNull(date, "date");
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(puzzle, "puzzle");
        if (date.getYear() < 1000 || date.getYear() > 9999) {
            throw new IllegalArgumentException("year must have 4 digits: " + date);
        }
        if (time.getNano() != 0) throw new IllegalArgumentException("time must be whole seconds: " + time);
    }

    /** A daily that became the daily at {@code instant}: its UTC date and time, truncated to the second. */
    public static DailyPuzzle at(Instant instant, StoredPuzzle puzzle) {
        var utc = instant.truncatedTo(ChronoUnit.SECONDS).atOffset(ZoneOffset.UTC);
        return new DailyPuzzle(utc.toLocalDate(), utc.toLocalTime(), puzzle);
    }

    public String id() {
        return puzzle.id();
    }

    /** This line with another puzzle (same date and time). */
    public DailyPuzzle withPuzzle(StoredPuzzle p) {
        return new DailyPuzzle(date, time, p);
    }

    /** This line with another time (same date and puzzle). */
    public DailyPuzzle withTime(LocalTime t) {
        return new DailyPuzzle(date, t, puzzle);
    }

    /** Parses one {@code YYYY-MM-DD;HH:MM:SS;id;fen;moves;rating;themes} line. */
    public static DailyPuzzle parse(String line) {
        String[] f = line.split(";", -1);
        if (f.length != 7) throw new IllegalArgumentException("expected 7 ';'-separated fields, got " + f.length);
        if (!DATE.matcher(f[0]).matches()) throw new IllegalArgumentException("bad date: " + f[0]);
        LocalDate date;
        try {
            date = LocalDate.parse(f[0]);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("bad date: " + f[0]);
        }
        if (!TIME.matcher(f[1]).matches()) throw new IllegalArgumentException("bad time: " + f[1]);
        LocalTime time;
        try {
            time = LocalTime.parse(f[1]);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("bad time: " + f[1]);
        }
        int semi = f[0].length() + 1 + f[1].length() + 1;
        return new DailyPuzzle(date, time, StoredPuzzle.parse(line.substring(semi)));
    }

    /** The {@code HH:MM:SS} form of the time (always with seconds). */
    public String timeText() {
        return String.format("%02d:%02d:%02d", time.getHour(), time.getMinute(), time.getSecond());
    }

    /** The line form, without a line break. */
    public String toLine() {
        return date + ";" + timeText() + ";" + puzzle.toLine();
    }
}
