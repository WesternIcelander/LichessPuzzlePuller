package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Fetches the Lichess puzzle DB into the repository directory (PLAN.md §4.2 step 1).
 * <p>
 * A {@code HEAD} request reads {@code Last-Modified} and {@code Content-Length}. If the local
 * {@value #FILE_NAME} has that size and its mtime equals {@code Last-Modified}, nothing is downloaded.
 * Otherwise the file is downloaded to {@value #PART_FILE_NAME}, its size is checked against
 * {@code Content-Length}, its mtime is set to {@code Last-Modified}, and it is renamed atomically
 * into place, so an interrupted download never looks complete.
 * <p>
 * Requests carry the plain User-Agent {@value #USER_AGENT}, with no contact details.
 */
public final class SourceDownloader {
    public static final URI DEFAULT_SOURCE = URI.create("https://database.lichess.org/lichess_db_puzzle.csv.zst");
    public static final String FILE_NAME = "lichess_db_puzzle.csv.zst";
    public static final String PART_FILE_NAME = FILE_NAME + ".part";
    public static final String USER_AGENT = "LichessPuzzlePuller";

    private final URI source;
    private final HttpClient client;

    public SourceDownloader() {
        this(DEFAULT_SOURCE);
    }

    public SourceDownloader(URI source) {
        this.source = source;
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /**
     * Outcome of {@link #fetch}.
     *
     * @param file         the local {@code .zst} file
     * @param lastModified the source's date: {@code Last-Modified}, or the file's mtime when offline
     * @param size         the file's size in bytes
     * @param downloaded   whether the file was (re)downloaded in this run
     */
    public record Result(Path file, Instant lastModified, long size, boolean downloaded) {
    }

    /**
     * What the {@code HEAD} request says about the remote file.
     *
     * @param size         {@code Content-Length}
     * @param lastModified {@code Last-Modified}
     */
    public record Remote(long size, Instant lastModified) {
    }

    /**
     * One {@code HEAD} request for the source's size and date.
     *
     * @throws IOException if the request fails or lacks {@code Content-Length} or {@code Last-Modified}
     */
    public Remote head() throws IOException {
        HttpResponse<Void> head = send(HttpRequest.newBuilder(source)
                .method("HEAD", HttpRequest.BodyPublishers.noBody()), HttpResponse.BodyHandlers.discarding());
        return new Remote(requireContentLength(head.headers(), "HEAD"), requireLastModified(head.headers(), "HEAD"));
    }

    /**
     * Makes sure {@code repositoryDir/}{@value #FILE_NAME} is the current source file.
     *
     * @param offline if true, use the local file as is and make no network request
     * @throws IOException if the request or download fails, the size doesn't match, or (offline)
     *                     the local file is missing
     */
    public Result fetch(Path repositoryDir, boolean offline) throws IOException {
        Path file = repositoryDir.resolve(FILE_NAME);
        if (offline) {
            if (!Files.isRegularFile(file)) {
                throw new IOException("--offline, but " + file + " does not exist");
            }
            return new Result(file, Files.getLastModifiedTime(file).toInstant(), Files.size(file), false);
        }
        return fetch(repositoryDir, head());
    }

    /**
     * Like {@link #fetch(Path, boolean)} online, but with the {@code HEAD} result already in hand
     * (from {@link #head()}), so no second {@code HEAD} is sent.
     */
    public Result fetch(Path repositoryDir, Remote remote) throws IOException {
        Path file = repositoryDir.resolve(FILE_NAME);
        long remoteSize = remote.size();
        Instant remoteModified = remote.lastModified();

        if (isUpToDate(file, remoteSize, remoteModified)) {
            return new Result(file, remoteModified, remoteSize, false);
        }

        Path part = repositoryDir.resolve(PART_FILE_NAME);
        HttpResponse<InputStream> get = send(HttpRequest.newBuilder(source).GET(),
                HttpResponse.BodyHandlers.ofInputStream());
        // The file may have been replaced between HEAD and GET: trust the GET's headers when present.
        long expectedSize = get.headers().firstValueAsLong("Content-Length").orElse(remoteSize);
        Instant modified = parseHttpDate(get.headers().firstValue("Last-Modified").orElse(null))
                .orElse(remoteModified);
        long written;
        try (InputStream in = get.body();
             OutputStream out = Files.newOutputStream(part)) {
            written = in.transferTo(out);
        } catch (IOException e) {
            Files.deleteIfExists(part);
            throw new IOException("Download of " + source + " failed: " + e.getMessage(), e);
        }
        if (written != expectedSize) {
            Files.deleteIfExists(part);
            throw new IOException("Download of " + source + " is incomplete: got " + written
                    + " bytes, expected " + expectedSize);
        }
        // Set the mtime before the rename, so the final file never exists with a wrong mtime.
        Files.setLastModifiedTime(part, FileTime.from(modified));
        Files.move(part, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return new Result(file, modified, written, true);
    }

    /** Whether {@code file} exists with exactly {@code size} bytes and an mtime of {@code modified} (to the second). */
    static boolean isUpToDate(Path file, long size, Instant modified) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) != size) return false;
        Instant local = Files.getLastModifiedTime(file).toInstant().truncatedTo(ChronoUnit.SECONDS);
        return local.equals(modified.truncatedTo(ChronoUnit.SECONDS));
    }

    private <T> HttpResponse<T> send(HttpRequest.Builder request, HttpResponse.BodyHandler<T> handler)
            throws IOException {
        HttpRequest req = request.header("User-Agent", USER_AGENT)
                .timeout(Duration.ofMinutes(1))
                .build();
        HttpResponse<T> response;
        try {
            response = client.send(req, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during " + req.method() + " " + source, e);
        }
        if (response.statusCode() / 100 != 2) {
            if (response.body() instanceof InputStream in) in.close();
            throw new IOException(req.method() + " " + source + " returned HTTP " + response.statusCode());
        }
        return response;
    }

    private long requireContentLength(HttpHeaders headers, String method) throws IOException {
        OptionalLong length = headers.firstValueAsLong("Content-Length");
        if (length.isEmpty() || length.getAsLong() < 0) {
            throw new IOException(method + " " + source + " has no Content-Length");
        }
        return length.getAsLong();
    }

    private Instant requireLastModified(HttpHeaders headers, String method) throws IOException {
        String value = headers.firstValue("Last-Modified").orElse(null);
        return parseHttpDate(value).orElseThrow(
                () -> new IOException(method + " " + source + " has no valid Last-Modified: " + value));
    }

    /** Parses an RFC 1123 HTTP date such as {@code Tue, 01 Dec 2026 10:00:00 GMT}. */
    static Optional<Instant> parseHttpDate(String value) {
        if (value == null) return Optional.empty();
        try {
            return Optional.of(ZonedDateTime.parse(value.strip(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
