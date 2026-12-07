package io.siggi.lichesspuzzlepuller;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class SourceDownloaderTest {
    @TempDir
    Path dir;

    HttpServer server;
    URI uri;
    final List<String> requests = new CopyOnWriteArrayList<>();
    final List<String> userAgents = new CopyOnWriteArrayList<>();
    volatile byte[] body = "hello puzzles".getBytes(StandardCharsets.UTF_8);
    volatile Instant lastModified = Instant.parse("2026-12-01T10:15:30Z");
    /** If non-negative, the Content-Length the HEAD response claims instead of the real size. */
    volatile long headLengthOverride = -1;
    /** If true, GET responses use chunked encoding (no Content-Length). */
    volatile boolean chunkedGet = false;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/db.zst", exchange -> {
            requests.add(exchange.getRequestMethod());
            userAgents.add(exchange.getRequestHeaders().getFirst("User-Agent"));
            exchange.getResponseHeaders().set("Last-Modified",
                    DateTimeFormatter.RFC_1123_DATE_TIME.format(lastModified.atZone(ZoneOffset.UTC)));
            byte[] b = body;
            if (exchange.getRequestMethod().equals("HEAD")) {
                long len = headLengthOverride >= 0 ? headLengthOverride : b.length;
                exchange.getResponseHeaders().set("Content-Length", Long.toString(len));
                exchange.sendResponseHeaders(200, -1);
            } else {
                exchange.sendResponseHeaders(200, chunkedGet ? 0 : b.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(b);
                }
            }
            exchange.close();
        });
        server.createContext("/missing", exchange -> {
            requests.add(exchange.getRequestMethod());
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/db.zst");
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private Path target() {
        return dir.resolve(SourceDownloader.FILE_NAME);
    }

    @Test
    void downloadsWhenMissingAndSetsMtime() throws IOException {
        SourceDownloader.Result r = new SourceDownloader(uri).fetch(dir, false);
        assertTrue(r.downloaded());
        assertEquals(target(), r.file());
        assertArrayEquals(body, Files.readAllBytes(target()));
        assertEquals(lastModified, Files.getLastModifiedTime(target()).toInstant());
        assertEquals(lastModified, r.lastModified());
        assertEquals(body.length, r.size());
        assertFalse(Files.exists(dir.resolve(SourceDownloader.PART_FILE_NAME)));
        assertEquals(List.of("HEAD", "GET"), requests);
        assertEquals(List.of("LichessPuzzlePuller", "LichessPuzzlePuller"), userAgents);
    }

    @Test
    void secondRunSkipsDownload() throws IOException {
        new SourceDownloader(uri).fetch(dir, false);
        requests.clear();
        SourceDownloader.Result r = new SourceDownloader(uri).fetch(dir, false);
        assertFalse(r.downloaded());
        assertEquals(lastModified, r.lastModified());
        assertEquals(List.of("HEAD"), requests);
    }

    @Test
    void headReadsSizeAndDate() throws IOException {
        SourceDownloader.Remote r = new SourceDownloader(uri).head();
        assertEquals(new SourceDownloader.Remote(body.length, lastModified), r);
        assertEquals(List.of("HEAD"), requests);
        assertFalse(Files.exists(target()));
    }

    @Test
    void fetchWithRemoteSendsNoSecondHead() throws IOException {
        SourceDownloader d = new SourceDownloader(uri);
        SourceDownloader.Result r = d.fetch(dir, d.head());
        assertTrue(r.downloaded());
        assertEquals(List.of("HEAD", "GET"), requests);
        requests.clear();
        assertFalse(d.fetch(dir, d.head()).downloaded());
        assertEquals(List.of("HEAD"), requests);
    }

    @Test
    void redownloadsWhenRemoteIsNewer() throws IOException {
        new SourceDownloader(uri).fetch(dir, false);
        body = "new month, new puzzles".getBytes(StandardCharsets.UTF_8);
        lastModified = Instant.parse("2027-01-01T09:00:00Z");
        requests.clear();
        SourceDownloader.Result r = new SourceDownloader(uri).fetch(dir, false);
        assertTrue(r.downloaded());
        assertArrayEquals(body, Files.readAllBytes(target()));
        assertEquals(lastModified, Files.getLastModifiedTime(target()).toInstant());
        assertEquals(List.of("HEAD", "GET"), requests);
    }

    @Test
    void redownloadsWhenOnlyMtimeDiffers() throws IOException {
        Files.write(target(), body);
        Files.setLastModifiedTime(target(), FileTime.from(lastModified.minusSeconds(3600)));
        assertTrue(new SourceDownloader(uri).fetch(dir, false).downloaded());
        assertEquals(lastModified, Files.getLastModifiedTime(target()).toInstant());
    }

    @Test
    void redownloadsWhenOnlySizeDiffers() throws IOException {
        Files.write(target(), "partial".getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(target(), FileTime.from(lastModified));
        assertTrue(new SourceDownloader(uri).fetch(dir, false).downloaded());
        assertArrayEquals(body, Files.readAllBytes(target()));
    }

    @Test
    void sizeMismatchFailsAndKeepsOldFile() throws IOException {
        byte[] old = "old".getBytes(StandardCharsets.UTF_8);
        Files.write(target(), old);
        // HEAD claims more bytes than the (chunked, so length-less) GET delivers.
        headLengthOverride = body.length + 10;
        chunkedGet = true;
        IOException e = assertThrows(IOException.class, () -> new SourceDownloader(uri).fetch(dir, false));
        assertTrue(e.getMessage().contains("incomplete"), e.getMessage());
        assertArrayEquals(old, Files.readAllBytes(target()));
        assertFalse(Files.exists(dir.resolve(SourceDownloader.PART_FILE_NAME)));
    }

    @Test
    void chunkedGetFallsBackToHeadLength() throws IOException {
        chunkedGet = true;
        assertTrue(new SourceDownloader(uri).fetch(dir, false).downloaded());
        assertArrayEquals(body, Files.readAllBytes(target()));
    }

    @Test
    void httpErrorFails() {
        URI missing = uri.resolve("/missing");
        IOException e = assertThrows(IOException.class, () -> new SourceDownloader(missing).fetch(dir, false));
        assertTrue(e.getMessage().contains("404"), e.getMessage());
        assertFalse(Files.exists(target()));
    }

    @Test
    void offlineUsesLocalFileWithoutNetwork() throws IOException {
        Files.write(target(), body);
        Instant mtime = Instant.parse("2026-11-01T00:00:00Z");
        Files.setLastModifiedTime(target(), FileTime.from(mtime));
        SourceDownloader.Result r = new SourceDownloader(uri).fetch(dir, true);
        assertFalse(r.downloaded());
        assertEquals(mtime, r.lastModified());
        assertEquals(body.length, r.size());
        assertTrue(requests.isEmpty());
    }

    @Test
    void offlineWithoutLocalFileFails() {
        assertThrows(IOException.class, () -> new SourceDownloader(uri).fetch(dir, true));
        assertTrue(requests.isEmpty());
    }

    @Test
    void stalePartFileIsReplaced() throws IOException {
        Files.writeString(dir.resolve(SourceDownloader.PART_FILE_NAME), "garbage from an interrupted run, much longer");
        assertTrue(new SourceDownloader(uri).fetch(dir, false).downloaded());
        assertArrayEquals(body, Files.readAllBytes(target()));
        assertFalse(Files.exists(dir.resolve(SourceDownloader.PART_FILE_NAME)));
    }

    @Test
    void parsesHttpDates() {
        assertEquals(Instant.parse("2026-12-01T10:15:30Z"),
                SourceDownloader.parseHttpDate("Tue, 1 Dec 2026 10:15:30 GMT").orElseThrow());
        assertTrue(SourceDownloader.parseHttpDate("not a date").isEmpty());
        assertTrue(SourceDownloader.parseHttpDate(null).isEmpty());
    }
}
