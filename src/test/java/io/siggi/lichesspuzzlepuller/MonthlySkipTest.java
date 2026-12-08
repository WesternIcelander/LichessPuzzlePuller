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
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** §9 step A23: monthly mode stops after one {@code HEAD} when {@code m.txt}'s source equals {@code Last-Modified}. */
class MonthlySkipTest {
    @TempDir
    Path dir;
    @TempDir
    Path remoteDir;
    Git git;
    HttpServer server;
    URI uri;
    final List<String> requests = new CopyOnWriteArrayList<>();
    volatile Instant lastModified = Instant.parse("2026-12-01T10:15:30Z");
    static final byte[] BODY = "not really zstd".getBytes(StandardCharsets.UTF_8);
    static final Config CONFIG = Config.defaults();

    @BeforeEach
    void setUp() throws IOException {
        git = new Git(dir);
        git.run("init", "--quiet", "--initial-branch=main");
        git.run("config", "user.name", "Test");
        git.run("config", "user.email", "test@example.invalid");
        git.run("config", "commit.gpgsign", "false");
        git.run("config", "core.hooksPath", "/dev/null");
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/db.zst", ex -> {
            requests.add(ex.getRequestMethod());
            ex.getResponseHeaders().set("Last-Modified",
                    DateTimeFormatter.RFC_1123_DATE_TIME.format(lastModified.atZone(ZoneOffset.UTC)));
            if (ex.getRequestMethod().equals("HEAD")) {
                ex.getResponseHeaders().set("Content-Length", Integer.toString(BODY.length));
                ex.sendResponseHeaders(200, -1);
            } else {
                ex.sendResponseHeaders(200, BODY.length);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(BODY);
                }
            }
            ex.close();
        });
        server.start();
        uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/db.zst");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /**
     * A committed m.txt with the given source line. With {@code missingSlot}, it lists a rating slot whose file isn't
     * there: a skip never opens it, but a run that goes ahead would fail reading the state before the download.
     */
    void publish(String source, boolean missingSlot) throws IOException {
        Files.writeString(dir.resolve(".gitignore"), "/*.csv\n/*.zst\n/*.part\n");
        Files.writeString(dir.resolve("m.txt"), "#m1\nbuilt 2026-12-02\nsource " + source + "\n"
                + (missingSlot ? "rating 500 549 slots 0 0\n" : ""));
        git.run("add", "-A");
        git.run("commit", "--quiet", "-m", "published");
    }

    boolean run(String... flags) throws IOException {
        String[] args = new String[flags.length + 1];
        args[0] = dir.toString();
        System.arraycopy(flags, 0, args, 1, flags.length);
        return Main.run(Options.parse(args), CONFIG, new SourceDownloader(uri));
    }

    String head() throws IOException {
        return git.run("rev-parse", "HEAD").strip();
    }

    @Test
    void sameTimestampStopsAfterHead() throws IOException {
        publish(Writer.sourceValue(lastModified), true);
        String mtxt = Files.readString(dir.resolve("m.txt"));
        String before = head();
        assertFalse(run("--no-push"));
        assertEquals(List.of("HEAD"), requests);
        assertFalse(Files.exists(dir.resolve(SourceDownloader.FILE_NAME)));
        // §9 step B3: only the static files are written and committed; m.txt (and its `built`) stays as it was.
        assertEquals(List.of(Publisher.STATIC_COMMIT_MESSAGE, "published"), git.run("log", "--format=%s").lines().toList());
        assertEquals(before, git.run("rev-parse", "HEAD~1").strip());
        assertEquals(List.of(".github/workflows/update.yml", ".nojekyll", "README.md", "index.html"),
                git.run("diff", "--name-only", "HEAD~1", "HEAD").lines().sorted().toList());
        assertEquals(Writer.workflow(), Files.readString(dir.resolve(Writer.WORKFLOW)));
        assertEquals(mtxt, Files.readString(dir.resolve("m.txt")));
        assertEquals("", git.run("status", "--porcelain"));

        // A rerun is a no-op: nothing written, nothing committed.
        String after = head();
        assertFalse(run("--no-push"));
        assertEquals(after, head());
        assertEquals("", git.run("status", "--porcelain"));
    }

    @Test
    void sameTimestampRefreshesOnlyChangedStaticFiles() throws IOException {
        publish(Writer.sourceValue(lastModified), true);
        assertFalse(run("--no-push"));
        Files.writeString(dir.resolve(Writer.README_MD), "edited by hand\n");
        Files.writeString(dir.resolve(Writer.WORKFLOW), "old: workflow\n");
        git.run("commit", "--quiet", "-am", "stale");
        assertFalse(run("--no-push", "--keep-workflow"));
        assertEquals(List.of(Writer.README_MD), git.run("diff", "--name-only", "HEAD~1", "HEAD").lines().toList());
        assertEquals(Writer.readme(), Files.readString(dir.resolve(Writer.README_MD)));
        assertEquals("old: workflow\n", Files.readString(dir.resolve(Writer.WORKFLOW)));
        assertFalse(run("--no-push"));
        assertEquals(List.of(Writer.WORKFLOW), git.run("diff", "--name-only", "HEAD~1", "HEAD").lines().toList());
        assertEquals(Writer.workflow(), Files.readString(dir.resolve(Writer.WORKFLOW)));
    }

    @Test
    void sameTimestampDryRunAlsoStops() throws IOException {
        publish(Writer.sourceValue(lastModified), true);
        String before = head();
        assertFalse(run("--no-push", "--dry-run"));
        assertEquals(List.of("HEAD"), requests);
        assertEquals(before, head());
        assertFalse(Files.exists(dir.resolve(Writer.WORKFLOW)));
        assertEquals("", git.run("status", "--porcelain"));
    }

    @Test
    void sameTimestampStillPushesEarlierCommits() throws IOException {
        Git remote = new Git(remoteDir);
        remote.run("init", "--quiet", "--bare", "--initial-branch=main");
        git.run("remote", "add", "origin", remoteDir.toString());
        publish(Writer.sourceValue(lastModified), true);
        assertFalse(run());
        assertEquals(List.of("HEAD"), requests);
        assertEquals(head(), remote.run("rev-parse", "main").strip());
        assertEquals(Writer.workflow(), remote.run("show", "main:" + Writer.WORKFLOW));
    }

    @Test
    void newerDbGoesAheadWithOneHead() throws IOException {
        publish(Writer.sourceValue(lastModified), false);
        lastModified = Instant.parse("2027-01-01T09:00:00Z");
        // The fake body isn't a real DB, so the run fails after the download; what matters is that it downloaded.
        assertThrows(Exception.class, () -> run("--no-push"));
        assertEquals(List.of("HEAD", "GET"), requests);
        assertEquals(lastModified, Files.getLastModifiedTime(dir.resolve(SourceDownloader.FILE_NAME)).toInstant());
    }

    @Test
    void monthOnlySourceGoesAhead() throws IOException {
        publish("lichess_db_puzzle 2026-12", false);
        assertThrows(Exception.class, () -> run("--no-push"));
        assertEquals(List.of("HEAD", "GET"), requests);
    }

    @Test
    void noManifestGoesAhead() throws IOException {
        assertThrows(Exception.class, () -> run("--no-push"));
        assertEquals(List.of("HEAD", "GET"), requests);
    }

    @Test
    void offlineMakesNoRequest() throws IOException {
        publish(Writer.sourceValue(lastModified), true);
        assertThrows(IOException.class, () -> run("--offline", "--no-push"));
        assertEquals(List.of(), requests);
    }
}
