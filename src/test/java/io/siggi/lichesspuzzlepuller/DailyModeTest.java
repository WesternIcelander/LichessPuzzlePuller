package io.siggi.lichesspuzzlepuller;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Daily mode, {@code --daily} (PLAN.md §3 Daily puzzles, §9 step A22), against a local {@link HttpServer}. */
class DailyModeTest {
    @TempDir
    Path dir;
    @TempDir
    Path remoteDir;
    Git git;
    HttpServer server;
    URI api;
    final AtomicInteger requests = new AtomicInteger();
    final AtomicReference<String> userAgent = new AtomicReference<>();
    final AtomicReference<String> body = new AtomicReference<>();
    final AtomicInteger status = new AtomicInteger(200);

    static final Config CONFIG = Config.defaults();
    static final String FEN = "r3Rr1k/ppp2Ppp/5b2/3b4/2B5/8/PPP3PP/4R1K1 b - - 1 19";
    static final String MOVES = "d5c4 e8a8 f8a8 e1e8 a8e8 f7e8q";
    static final String THEMES = "advancedPawn advantage clearance endgame long pin promotion";
    /** A sparse checkout: rating slots are listed, but d/ isn't there. */
    static final String MANIFEST = "#m1\nbuilt 2026-12-01\nsource lichess_db_puzzle 2026-12\n"
            + "rating 500 549 slots 0 1\nrating 550 599 slots 2 2\ndaily 2026 2026\ntheme mateIn2 slots 7 7\n";

    @BeforeEach
    void setUp() throws Exception {
        git = new Git(dir);
        git.run("init", "--quiet", "--initial-branch=main");
        git.run("config", "user.name", "Test");
        git.run("config", "user.email", "test@example.invalid");
        git.run("config", "commit.gpgsign", "false");
        git.run("config", "core.hooksPath", "/dev/null");
        body.set(fixture());
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/puzzle/daily", ex -> {
            requests.incrementAndGet();
            userAgent.set(ex.getRequestHeaders().getFirst("User-Agent"));
            byte[] b = body.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(status.get(), b.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(b);
            }
        });
        server.start();
        api = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/puzzle/daily");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    static String fixture() throws Exception {
        return Files.readString(Path.of(DailyModeTest.class.getResource("/puzzle-daily-V2uuI.json").toURI()));
    }

    DailyMode mode(String instant) {
        return new DailyMode(api, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    static String line(String date, String id) {
        return date + ";" + id + ";8/8/8/8/8/8/8/K6k w - - 0 1;a1a2 h1h2;1500;endgame";
    }

    /** m.txt, .gitignore and the given daily files, committed. No d/. */
    void publish(String manifest, Map<Integer, List<String>> daily) throws IOException {
        Files.writeString(dir.resolve(".gitignore"), "/*.csv\n/*.zst\n/*.part\n");
        Files.writeString(dir.resolve("m.txt"), manifest);
        for (var e : daily.entrySet()) {
            Files.createDirectories(dir.resolve("daily"));
            Files.writeString(dir.resolve(DailyFile.fileName(e.getKey())), "#d1\n" + String.join("\n", e.getValue()) + "\n");
        }
        git.run("add", "-A");
        git.run("commit", "--quiet", "-m", "published");
    }

    int commitCount() throws IOException {
        return Integer.parseInt(git.run("rev-list", "--count", "HEAD").strip());
    }

    String read(String rel) throws IOException {
        return Files.readString(dir.resolve(rel));
    }

    List<String> lastCommitFiles() throws IOException {
        return git.run("show", "--name-only", "--format=", "HEAD").lines().filter(s -> !s.isEmpty()).toList();
    }

    // --- daily mode ---

    @Test
    void newDayAppends() throws Exception {
        String prev = line("2026-12-06", "prev1");
        publish(MANIFEST, Map.of(2026, List.of(prev)));
        DailyMode.Result r = mode("2026-12-07T18:17:05.123Z").run(git, CONFIG, false, true);

        String expected = "2026-12-07;V2uuI;" + FEN + ";" + MOVES + ";1926;" + THEMES;
        assertNotNull(r.added());
        assertEquals(expected, r.added().toLine());
        assertFalse(r.fromCsv());
        assertEquals("#d1\n" + prev + "\n" + expected + "\n", read("daily/2026.txt"));
        assertEquals(MANIFEST, read("m.txt")); // the daily line already says 2026 2026
        assertEquals(List.of("daily/2026.txt"), r.written());
        assertEquals(1, requests.get());
        assertEquals("LichessPuzzlePuller", userAgent.get());

        assertEquals(2, commitCount());
        assertEquals("Daily puzzle 2026-12-07", git.run("log", "-1", "--format=%s").strip());
        assertEquals(List.of("daily/2026.txt"), lastCommitFiles());
        assertEquals("", git.run("status", "--porcelain"));
        assertFalse(Files.exists(dir.resolve("d")));
        assertEquals("not pushed (--no-push)", r.published().pushNote());
        assertEquals(1, r.validated().dailyFiles());
        assertEquals(2, r.validated().dailyPuzzles());

        // A later run the same day: a no-op without asking the API.
        DailyMode.Result again = mode("2026-12-07T19:17:00Z").run(git, CONFIG, false, true);
        assertNull(again.added());
        assertTrue(again.reason().contains("2026-12-07 already has a line (V2uuI)"), again.reason());
        assertEquals(1, requests.get());
        assertEquals(2, commitCount());
    }

    @Test
    void sameIdIsANoOp() throws Exception {
        publish(MANIFEST, Map.of(2026, List.of(line("2026-12-06", "V2uuI"))));
        String before = read("daily/2026.txt");
        DailyMode.Result r = mode("2026-12-07T10:17:00Z").run(git, CONFIG, false, true);
        assertNull(r.added());
        assertTrue(r.reason().contains("V2uuI is already recorded on 2026-12-06"), r.reason());
        assertEquals(1, requests.get());
        assertEquals(before, read("daily/2026.txt"));
        assertEquals(MANIFEST, read("m.txt"));
        assertEquals(1, commitCount());
        assertNull(r.published().commit());
    }

    @Test
    void dayThatAlreadyHasALineIsANoOp() throws Exception {
        publish(MANIFEST, Map.of(2026, List.of(line("2026-12-07", "other"))));
        DailyMode.Result r = mode("2026-12-07T23:59:59Z").run(git, CONFIG, false, true);
        assertNull(r.added());
        assertTrue(r.reason().contains("already has a line (other)"), r.reason());
        assertEquals(0, requests.get());
        assertEquals(1, commitCount());
    }

    @Test
    void yearRolloverMakesANewFileAndUpdatesTheManifestLine() throws Exception {
        String manifest = MANIFEST.replace("daily 2026 2026", "daily 2025 2026");
        publish(manifest, Map.of(2025, List.of(line("2025-06-01", "old25")),
                2026, List.of(line("2026-12-31", "dec31"))));
        String y2026 = read("daily/2026.txt");
        DailyMode.Result r = mode("2027-01-01T00:17:00Z").run(git, CONFIG, false, true);

        assertEquals("#d1\n2027-01-01;V2uuI;" + FEN + ";" + MOVES + ";1926;" + THEMES + "\n",
                read("daily/2027.txt"));
        assertEquals(y2026, read("daily/2026.txt"));
        assertEquals(manifest.replace("daily 2025 2026", "daily 2025 2027"), read("m.txt"));
        assertEquals(List.of("daily/2027.txt", "m.txt"), r.written());
        assertEquals(List.of("daily/2027.txt", "m.txt"), lastCommitFiles());
        assertEquals("Daily puzzle 2027-01-01", git.run("log", "-1", "--format=%s").strip());
        assertEquals(LocalDate.of(2027, 1, 1), r.today());
        Validator.validateDaily(git, CONFIG);
        assertEquals("", git.run("status", "--porcelain"));
    }

    @Test
    void firstDailyInsertsTheManifestLine() throws Exception {
        String manifest = MANIFEST.replace("daily 2026 2026\n", "");
        publish(manifest, Map.of());
        DailyMode.Result r = mode("2026-12-07T18:17:00Z").run(git, CONFIG, false, true);
        assertNotNull(r.added());
        assertEquals(MANIFEST, read("m.txt")); // inserted where Manifest.format puts it
        assertEquals(List.of("daily/2026.txt", "m.txt"), lastCommitFiles());
    }

    @Test
    void localCsvRowWins() throws Exception {
        publish(MANIFEST, Map.of(2026, List.of(line("2026-12-06", "prev1"))));
        Files.writeString(dir.resolve("lichess_db_puzzle.csv"), PuzzleCsvReaderTest.HEADER
                + "V2uuH,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2 h1h2,1500,75,90,1000,endgame,u,,\n"
                + "V2uuI," + FEN + "," + MOVES + ",1989,79,94,14488," + THEMES
                + ",https://lichess.org/game/EKVq4zZb/black#38,,\n");
        DailyMode.Result r = mode("2026-12-07T18:17:00Z").run(git, CONFIG, false, true);
        assertTrue(r.fromCsv());
        assertEquals("2026-12-07;V2uuI;" + FEN + ";" + MOVES + ";1989;" + THEMES, r.added().toLine());
        assertEquals(List.of("daily/2026.txt"), lastCommitFiles()); // the CSV is ignored, never committed
    }

    @Test
    void dryRunWritesNothing() throws Exception {
        publish(MANIFEST.replace("daily 2026 2026\n", ""), Map.of());
        DailyMode.Result r = mode("2026-12-07T18:17:00Z").run(git, CONFIG, true, true);
        assertNotNull(r.added());
        assertEquals(List.of("daily/2026.txt", "m.txt"), r.written());
        assertNull(r.published());
        assertEquals(1, r.validated().dailyPuzzles());
        assertFalse(Files.exists(dir.resolve("daily")));
        assertEquals(MANIFEST.replace("daily 2026 2026\n", ""), read("m.txt"));
        assertEquals(1, commitCount());
    }

    @Test
    void replayMismatchAborts() throws Exception {
        publish(MANIFEST, Map.of(2026, List.of(line("2026-12-06", "prev1"))));
        body.set(fixture().replace("\"fen\":\"r3Rr1k/", "\"fen\":\"r3R1rk/"));
        IOException e = assertThrows(IOException.class, () -> mode("2026-12-07T18:17:00Z").run(git, CONFIG, false, true));
        assertTrue(e.getMessage().contains("doesn't match the API's fen"), e.getMessage());
        assertEquals("", git.run("status", "--porcelain"));
        assertEquals(1, commitCount());
    }

    @Test
    void httpErrorAborts() throws Exception {
        publish(MANIFEST, Map.of(2026, List.of(line("2026-12-06", "prev1"))));
        status.set(503);
        IOException e = assertThrows(IOException.class, () -> mode("2026-12-07T18:17:00Z").run(git, CONFIG, false, true));
        assertTrue(e.getMessage().contains("HTTP 503"), e.getMessage());
        status.set(200);
        body.set("{\"puzzle\":{}}");
        e = assertThrows(IOException.class, () -> mode("2026-12-07T18:17:00Z").run(git, CONFIG, false, true));
        assertTrue(e.getMessage().contains("unexpected response"), e.getMessage());
        assertEquals(1, commitCount());
    }

    @Test
    void brokenDailyStateAbortsBeforeTheRequest() throws Exception {
        publish(MANIFEST.replace("daily 2026 2026", "daily 2020 2026"),
                Map.of(2026, List.of(line("2026-12-06", "prev1"))));
        IOException e = assertThrows(IOException.class, () -> mode("2026-12-07T18:17:00Z").run(git, CONFIG, false, true));
        assertTrue(e.getMessage().contains("daily 2020 2026"), e.getMessage());
        assertEquals(0, requests.get());
    }

    @Test
    void runsTheGitignoreGuardAndPushes() throws Exception {
        // No .gitignore yet, and a bare remote to push to.
        Path remote = remoteDir.resolve("remote.git");
        new Git(remoteDir).run("init", "--quiet", "--bare", remote.toString());
        git.run("remote", "add", "origin", remote.toString());
        Files.writeString(dir.resolve("m.txt"), MANIFEST.replace("daily 2026 2026\n", ""));
        git.run("add", "m.txt");
        git.run("commit", "--quiet", "-m", "published");
        Files.writeString(dir.resolve("lichess_db_puzzle.csv"), PuzzleCsvReaderTest.HEADER);
        Options options = Options.parse(dir.toString(), "--daily");
        DailyMode.Result r = Main.runDaily(options, CONFIG, mode("2026-12-07T18:17:00Z"));
        assertEquals(GitignoreGuard.REQUIRED_LINES, r.ignore().addedLines());
        assertEquals(List.of("Daily puzzle 2026-12-07", "Ignore Lichess source data", "published"),
                git.run("log", "--format=%s").lines().toList());
        assertEquals("origin/main", r.published().pushedTo());
        assertEquals(git.run("rev-parse", "HEAD").strip(),
                new Git(remote).run("rev-parse", "refs/heads/main").strip());
    }

    /**
     * §9 step B3: the GitHub Action runs daily mode in a shallow, sparse (cone: {@code daily}) clone, where d/ is
     * in the index but skip-worktree. Only the daily file is committed; d/ stays in the pushed tree.
     */
    @Test
    void worksInAShallowSparseCheckout() throws Exception {
        Path remote = remoteDir.resolve("remote.git");
        new Git(remoteDir).run("init", "--quiet", "--bare", "--initial-branch=main", remote.toString());
        git.run("remote", "add", "origin", remote.toString());
        Files.createDirectories(dir.resolve("d"));
        Files.writeString(dir.resolve("d/00000.txt"), "#v1\n00008;8/8/8/8/8/8/8/K6k w - - 0 1;a1a2 h1h2;520;endgame\n");
        publish(MANIFEST, Map.of(2026, List.of(line("2026-12-06", "prev1"))));
        git.run("commit", "--quiet", "--allow-empty", "-m", "second");
        git.run("push", "--quiet", "origin", "main");

        Path clone = remoteDir.resolve("clone");
        new Git(remoteDir).run("clone", "--quiet", "--depth", "1", "--sparse", remote.toUri().toString(), clone.toString());
        Git sparse = new Git(clone);
        sparse.run("sparse-checkout", "set", "--cone", "daily");
        sparse.run("config", "user.name", "Test");
        sparse.run("config", "user.email", "test@example.invalid");
        sparse.run("config", "commit.gpgsign", "false");
        sparse.run("config", "core.hooksPath", "/dev/null");
        assertTrue(Files.exists(clone.resolve("m.txt")));
        assertTrue(Files.exists(clone.resolve("daily/2026.txt")));
        assertFalse(Files.exists(clone.resolve("d")));
        assertEquals("true", sparse.run("rev-parse", "--is-shallow-repository").strip());

        DailyMode.Result r = mode("2026-12-07T18:17:00Z").run(sparse, CONFIG, false, false);
        assertNotNull(r.added());
        assertEquals("origin/main", r.published().pushedTo());
        Git bare = new Git(remote);
        assertEquals(sparse.run("rev-parse", "HEAD").strip(), bare.run("rev-parse", "main").strip());
        assertEquals("daily/2026.txt\n", bare.run("diff", "--name-only", "main~1", "main"));
        assertEquals(Files.readString(dir.resolve("d/00000.txt")), bare.run("show", "main:d/00000.txt"));
        assertEquals("", sparse.run("status", "--porcelain"));
        assertFalse(Files.exists(clone.resolve("d")));
    }

    // --- m.txt daily line ---

    @Test
    void dailyLineKeepsEveryOtherLineByteIdentical() {
        int limit = CONFIG.slotLimit();
        var r2027 = new Manifest.DailyRange(2020, 2027);
        // Replaced in place, keeping \r\n, odd spacing elsewhere and a missing final newline.
        String crlf = "#m1\r\nbuilt  2026-12-01\r\nrating 500 549 slots 0 1\r\ndaily 2020 2026\r\nnote  hi  there";
        assertEquals(crlf.replace("daily 2020 2026", "daily 2020 2027"), DailyMode.withDailyLine(crlf, r2027, limit));
        // Inserted before the first other key.
        assertEquals("#m1\nrating 500 549 slots 0 1\n\ndaily 2020 2027\nnote x\n",
                DailyMode.withDailyLine("#m1\nrating 500 549 slots 0 1\n\nnote x\n", r2027, limit));
        // Appended at the end (adding the final newline if missing).
        assertEquals("#m1\nbuilt 2026-12-01\ndaily 2020 2027\n",
                DailyMode.withDailyLine("#m1\nbuilt 2026-12-01", r2027, limit));
        assertEquals("#m1\ndaily 2020 2027\n", DailyMode.withDailyLine("#m1\n", r2027, limit));
        // Removed.
        assertEquals("#m1\nnote x\n", DailyMode.withDailyLine("#m1\ndaily 2020 2026\nnote x\n", null, limit));
        // Unchanged.
        assertEquals(MANIFEST, DailyMode.withDailyLine(MANIFEST, new Manifest.DailyRange(2026, 2026), limit));
        assertThrows(IllegalArgumentException.class, () -> DailyMode.withDailyLine("#v1\n", r2027, limit));
    }

    // --- API parsing ---

    @Test
    void parsesTheApiResponse() throws Exception {
        DailyMode.ApiPuzzle p = DailyMode.parse(fixture());
        assertEquals("V2uuI", p.id());
        assertEquals(1926, p.rating());
        assertEquals("d5c4", p.lastMove());
        assertEquals(List.of("e8a8", "f8a8", "e1e8", "a8e8", "f7e8q"), p.solution());
        StoredPuzzle s = DailyMode.fromApi(p);
        assertEquals(new StoredPuzzle("V2uuI", FEN, MOVES, 1926, THEMES), s);
    }

    @Test
    void miniJson() {
        Object v = MiniJson.parse(" {\"a\": [1, -2.5e1, true, false, null, \"x\\\"\\u00e9\\n\"], \"b\": {}} ");
        Map<String, Object> m = MiniJson.object(v, "root");
        List<?> a = (List<?>) m.get("a");
        assertEquals(new BigDecimal("1"), a.get(0));
        assertEquals(0, new BigDecimal("-25").compareTo((BigDecimal) a.get(1)));
        assertEquals(Boolean.TRUE, a.get(2));
        assertEquals(Boolean.FALSE, a.get(3));
        assertSame(MiniJson.NULL, a.get(4));
        assertEquals("x\"é\n", a.get(5));
        assertEquals(Map.of(), m.get("b"));
        for (String bad : List.of("", "{", "[1,]", "{\"a\":1,}", "01", "1.", "\"\\x\"", "tru", "{\"a\":1}x",
                "{\"a\":1,\"a\":2}", "\"a\nb\"", "{a:1}")) {
            assertThrows(IllegalArgumentException.class, () -> MiniJson.parse(bad), bad);
        }
    }
}
