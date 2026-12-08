package io.siggi.lichesspuzzlepuller;

import java.util.List;

/**
 * All tunable numbers of the builder, in one place (PLAN.md §4.1, §4.2, §6).
 * {@link #defaults()} gives values that should just work.
 * <p>
 * Deliberately contains no GitHub user, repo name, or base URL: the tool only knows the
 * repository directory it is given on the command line. The data's consumer is the VRChat chess prefab
 * <a href="https://github.com/WesternIcelander/UdonChessBoard">UdonChessBoard</a>.
 *
 * @param slotLimit              number of data slots {@code d/00000.txt … d/(slotLimit-1).txt};
 *                               must match the UdonChessBoard prefab
 * @param publishedSizeBudget    abort if the published files exceed this many bytes
 * @param packedSizeWarning      warn when the repo's packed git size passes this many bytes
 * @param maxStagedFileSize      refuse to stage any file larger than this many bytes
 * @param bandWidth              rating band width in points for newly created bands
 * @param fileTarget             target number of puzzles per data file
 * @param avgFilesPerBand        the average number of files per band; the total ({@code bands × this}) is
 *                               shared out in proportion to each band's eligible supply ({@link FileBudget})
 * @param maxFilesPerBand        hard cap on a band's file budget (unless it already has more files)
 * @param minFilesPerBand        the smallest file budget a band gets (if its supply allows); a band whose
 *                               supply is below this relaxes its floor and/or is widened
 * @param floor                  the hard quality floor a puzzle must pass to stay published
 * @param relaxedFloors          progressively looser floors for thin bands, tried in order
 * @param bandDriftMargin        a puzzle moves only if its rating leaves its band by more than this
 * @param ratingRewriteMargin    a stored rating is rewritten only if it changed by at least this
 * @param rankingSeed            seed for the id hash used as the final ranking tie-break
 */
public record Config(
        int slotLimit,
        long publishedSizeBudget,
        long packedSizeWarning,
        long maxStagedFileSize,
        int bandWidth,
        int fileTarget,
        int avgFilesPerBand,
        int maxFilesPerBand,
        int minFilesPerBand,
        Floor floor,
        List<Floor> relaxedFloors,
        int bandDriftMargin,
        int ratingRewriteMargin,
        long rankingSeed
) {
    private static final long MB = 1_000_000L;

    public Config {
        relaxedFloors = List.copyOf(relaxedFloors);
        if (slotLimit <= 0) throw new IllegalArgumentException("slotLimit must be positive");
        if (bandWidth <= 0) throw new IllegalArgumentException("bandWidth must be positive");
        if (fileTarget <= 0) throw new IllegalArgumentException("fileTarget must be positive");
        if (minFilesPerBand <= 0 || minFilesPerBand > avgFilesPerBand || avgFilesPerBand > maxFilesPerBand) {
            throw new IllegalArgumentException("need 0 < minFilesPerBand <= avgFilesPerBand <= maxFilesPerBand");
        }
        if (bandDriftMargin < 0 || ratingRewriteMargin < 0) {
            throw new IllegalArgumentException("margins must not be negative");
        }
    }

    /**
     * Quality floor: a puzzle passes if popularity ≥ {@code minPopularity},
     * plays ≥ {@code minPlays}, and rating deviation ≤ {@code maxRatingDeviation}.
     */
    public record Floor(int minPopularity, int minPlays, int maxRatingDeviation) {
    }

    public static Config defaults() {
        return new Config(
                40000,
                500 * MB,
                700 * MB,
                1 * MB,
                50,
                200,
                150,
                300,
                20,
                new Floor(50, 200, 100),
                List.of(
                        new Floor(50, 200, 120),
                        new Floor(50, 100, 120)
                ),
                25,
                25,
                0x4C69636865737350L // "LichessP"
        );
    }

    /** Puzzles in a band at the hard cap of files (the most new candidates a band can ever take at once). */
    public int maxPuzzlesPerBand() {
        return maxFilesPerBand * fileTarget;
    }

    /** Puzzles a band needs to reach its minimum file count. */
    public int minPuzzlesPerBand() {
        return minFilesPerBand * fileTarget;
    }
}
