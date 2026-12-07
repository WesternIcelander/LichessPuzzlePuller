package io.siggi.lichesspuzzlepuller;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * One row of the Lichess puzzle CSV, reduced to the fields the builder uses.
 * <p>
 * {@code fen} is the position <em>before</em> the opponent's setup move {@code moves[0]};
 * {@code moves} and {@code themes} are space-separated, exactly as in the CSV.
 * None of the string fields contain {@code ;}, {@code \n} or {@code \r}
 * ({@link PuzzleCsvReader} skips such rows), so they can go straight into a {@code ;}-separated line.
 *
 * @param dailyDate when the puzzle was the Lichess daily (the CSV's {@code DailyDate}, epoch ms), or {@code null}
 */
public record Puzzle(
        String id,
        String fen,
        String moves,
        int rating,
        int ratingDeviation,
        int popularity,
        int plays,
        String themes,
        Instant dailyDate
) {
    /** A puzzle that was never the daily. */
    public Puzzle(String id, String fen, String moves, int rating, int ratingDeviation, int popularity, int plays,
                  String themes) {
        this(id, fen, moves, rating, ratingDeviation, popularity, plays, themes, null);
    }

    /** The UTC day of {@link #dailyDate()}, or {@code null} if the puzzle was never the daily (PLAN.md §3). */
    public LocalDate dailyDay() {
        return dailyDate == null ? null : utcDay(dailyDate);
    }

    /** The UTC calendar date of an instant. */
    public static LocalDate utcDay(Instant instant) {
        return LocalDate.ofInstant(instant, ZoneOffset.UTC);
    }
}
