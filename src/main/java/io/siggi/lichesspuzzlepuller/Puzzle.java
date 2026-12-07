package io.siggi.lichesspuzzlepuller;

/**
 * One row of the Lichess puzzle CSV, reduced to the fields the builder uses.
 * <p>
 * {@code fen} is the position <em>before</em> the opponent's setup move {@code moves[0]};
 * {@code moves} and {@code themes} are space-separated, exactly as in the CSV.
 * None of the string fields contain {@code ;}, {@code \n} or {@code \r}
 * ({@link PuzzleCsvReader} skips such rows), so they can go straight into a {@code ;}-separated line.
 */
public record Puzzle(
        String id,
        String fen,
        String moves,
        int rating,
        int ratingDeviation,
        int popularity,
        int plays,
        String themes
) {
}
