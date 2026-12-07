package io.siggi.lichesspuzzlepuller;

import io.airlift.compress.zstd.ZstdInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Decompresses the Lichess puzzle DB {@code .zst} into {@value #FILE_NAME} (PLAN.md §4.2 step 1).
 * <p>
 * Uses aircompressor's pure-Java zstd decoder, so nothing native is needed. Skippable frames (which
 * the Lichess file contains and aircompressor rejects) are dropped by {@link SkippableFrameFilter}.
 * The output is written to {@value #PART_FILE_NAME} and renamed atomically into place, so an
 * interrupted run never leaves a CSV that looks complete. The CSV gets the {@code .zst}'s mtime, and it is only rebuilt when it's
 * missing or its mtime is older than the {@code .zst}'s (to the second).
 */
public final class Decompressor {
    public static final String FILE_NAME = "lichess_db_puzzle.csv";
    public static final String PART_FILE_NAME = FILE_NAME + ".part";
    private static final int BUFFER = 1 << 20;

    private Decompressor() {
    }

    /**
     * Outcome of {@link #ensure}.
     *
     * @param file         the CSV file
     * @param size         the CSV's size in bytes
     * @param decompressed whether the CSV was (re)built in this run
     */
    public record Result(Path file, long size, boolean decompressed) {
    }

    /**
     * Makes sure {@code repositoryDir/}{@value #FILE_NAME} matches {@code zst}.
     *
     * @throws IOException if {@code zst} is missing or isn't valid zstd; the old CSV is then kept
     */
    public static Result ensure(Path repositoryDir, Path zst) throws IOException {
        Path csv = repositoryDir.resolve(FILE_NAME);
        if (!Files.isRegularFile(zst)) {
            throw new IOException(zst + " does not exist");
        }
        FileTime zstTime = Files.getLastModifiedTime(zst);
        if (isUpToDate(csv, zstTime.toInstant())) {
            return new Result(csv, Files.size(csv), false);
        }
        Path part = repositoryDir.resolve(PART_FILE_NAME);
        try (InputStream in = new ZstdInputStream(new SkippableFrameFilter(
                new BufferedInputStream(Files.newInputStream(zst), BUFFER)));
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(part), BUFFER)) {
            in.transferTo(out);
        } catch (IOException | RuntimeException e) {
            // aircompressor reports corrupt input as an unchecked exception.
            Files.deleteIfExists(part);
            throw new IOException("Decompressing " + zst + " failed: " + e.getMessage(), e);
        }
        // Set the mtime before the rename, so the final file never exists with a wrong mtime.
        Files.setLastModifiedTime(part, zstTime);
        Files.move(part, csv, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return new Result(csv, Files.size(csv), true);
    }

    /** Whether {@code csv} exists and its mtime is not older than {@code zstModified} (to the second). */
    static boolean isUpToDate(Path csv, Instant zstModified) throws IOException {
        if (!Files.isRegularFile(csv)) return false;
        Instant local = Files.getLastModifiedTime(csv).toInstant().truncatedTo(ChronoUnit.SECONDS);
        return !local.isBefore(zstModified.truncatedTo(ChronoUnit.SECONDS));
    }
}
