package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import static io.siggi.lichesspuzzlepuller.RepoStateReaderTest.p;
import static org.junit.jupiter.api.Assertions.*;

class WriterTest {
    @TempDir
    Path dir;

    static final int LIMIT = 40000;
    static final String SOURCE = "lichess_db_puzzle 2026-12";
    static final LocalDate DAY1 = LocalDate.of(2026, 12, 7);
    static final LocalDate DAY2 = LocalDate.of(2026, 12, 8);

    static RepoState state(Map<Integer, SlotFile> files, List<Band> bands, List<String> other) {
        return new RepoState(new Manifest(null, null, bands, other), new TreeMap<>(files), new TreeSet<>());
    }

    static RepoState sample() {
        Map<Integer, SlotFile> files = new TreeMap<>();
        files.put(0, new SlotFile(0, List.of(p("00008", 510), p("0000D", 549))));
        files.put(1, new SlotFile(1, List.of(p("0009B", 520), p("000aY", 500))));
        files.put(2, new SlotFile(2, List.of(p("000bA", 560))));
        return state(files, List.of(new Band(500, 549, List.of(0, 1)), new Band(550, 599, List.of(2))),
                List.of("theme mateIn2 slots 7 7"));
    }

    @Test
    void firstWriteWritesEverythingAndReadsBack() throws IOException {
        Writer.Result r = Writer.write(dir, sample(), SOURCE, DAY1, false);
        assertEquals(List.of("d/00000.txt", "d/00001.txt", "d/00002.txt", "index.html", "README.md", ".nojekyll",
                        ".github/workflows/update.yml", "m.txt"),
                r.written());
        assertTrue(r.deleted().isEmpty());
        assertEquals(3, r.dataFilesWritten());
        assertEquals("""
                #m1
                built 2026-12-07
                source lichess_db_puzzle 2026-12
                rating 500 549 slots 0 1
                rating 550 599 slots 2 2
                theme mateIn2 slots 7 7
                """, Files.readString(dir.resolve("m.txt")));
        assertEquals("#v1\n" + p("0009B", 520).toLine() + "\n" + p("000aY", 500).toLine() + "\n",
                Files.readString(dir.resolve("d/00001.txt")));
        assertEquals(0, Files.size(dir.resolve(".nojekyll")));
        RepoState read = RepoStateReader.read(dir, LIMIT);
        assertEquals(sample().files(), read.files());
        assertEquals(sample().bands(), read.bands());
        assertEquals("2026-12-07", read.manifest().built());
        assertEquals(SOURCE, read.manifest().source());
        try (Stream<Path> s = Files.list(dir)) {
            assertTrue(s.noneMatch(f -> f.getFileName().toString().endsWith(".tmp")), "temp files left over");
        }
    }

    @Test
    void rerunWritesNothingAndKeepsBuilt() throws IOException {
        Writer.write(dir, sample(), SOURCE, DAY1, false);
        Files.setLastModifiedTime(dir.resolve("d/00000.txt"), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        RepoState read = RepoStateReader.read(dir, LIMIT);
        Writer.Result r = Writer.write(dir, read, SOURCE, DAY2, false);
        assertFalse(r.changedAnything(), r.written().toString());
        assertEquals("2026-12-07", r.manifest().built());
        assertEquals(Instant.parse("2020-01-01T00:00:00Z"),
                Files.getLastModifiedTime(dir.resolve("d/00000.txt")).toInstant(), "unchanged file was rewritten");
    }

    @Test
    void onlyChangedFilesAreWrittenAndBuiltMoves() throws IOException {
        Writer.write(dir, sample(), SOURCE, DAY1, false);
        String file0 = Files.readString(dir.resolve("d/00000.txt"));
        RepoState read = RepoStateReader.read(dir, LIMIT);
        TreeMap<Integer, SlotFile> files = new TreeMap<>(read.files());
        files.put(1, new SlotFile(1, Arrays.asList(p("0009B", 520), p("000zz", 530), p("000aY", 500))));
        RepoState next = new RepoState(read.manifest(), files, read.orphanSlots());
        Writer.Result r = Writer.write(dir, next, SOURCE, DAY2, false);
        assertEquals(List.of("d/00001.txt", "m.txt"), r.written());
        assertEquals(file0, Files.readString(dir.resolve("d/00000.txt")));
        assertTrue(Files.readString(dir.resolve("m.txt")).contains("built 2026-12-08\n"));
        assertEquals(files, RepoStateReader.read(dir, LIMIT).files());
    }

    @Test
    void newSourceRewritesManifestOnly() throws IOException {
        Writer.write(dir, sample(), SOURCE, DAY1, false);
        RepoState read = RepoStateReader.read(dir, LIMIT);
        Writer.Result r = Writer.write(dir, read, Writer.sourceValue(Instant.parse("2027-01-02T03:04:05Z")), DAY2, false);
        assertEquals(List.of("m.txt"), r.written());
        String m = Files.readString(dir.resolve("m.txt"));
        assertTrue(m.contains("source lichess_db_puzzle 2027-01-02T03:04:05Z\n"), m);
        assertTrue(m.contains("built 2026-12-08\n"), m);
    }

    @Test
    void unusedSlotFilesAreDeletedButReservedOnesKept() throws IOException {
        Writer.write(dir, sample(), SOURCE, DAY1, false);
        Files.writeString(dir.resolve("d/00005.txt"), "#v1\n");
        Files.writeString(dir.resolve("d/00007.txt"), "#v2\nsomething else\n"); // listed by `theme … slots 7 7`
        Files.writeString(dir.resolve("d/notes.txt"), "not a slot\n");
        RepoState read = RepoStateReader.read(dir, LIMIT);
        assertEquals(new TreeSet<>(List.of(5)), read.orphanSlots());
        Writer.Result r = Writer.write(dir, read, SOURCE, DAY2, false);
        assertEquals(List.of("d/00005.txt"), r.deleted());
        assertEquals(List.of("m.txt"), r.written()); // built moves, since a file was deleted
        assertFalse(Files.exists(dir.resolve("d/00005.txt")));
        assertTrue(Files.exists(dir.resolve("d/00007.txt")));
        assertTrue(Files.exists(dir.resolve("d/notes.txt")));
        assertTrue(RepoStateReader.read(dir, LIMIT).orphanSlots().isEmpty());
    }

    @Test
    void dryRunWritesNothingButReportsTheSame() throws IOException {
        Writer.write(dir, sample(), SOURCE, DAY1, false);
        Files.writeString(dir.resolve("d/00009.txt"), "#v1\n");
        Files.delete(dir.resolve("index.html"));
        RepoState read = RepoStateReader.read(dir, LIMIT);
        TreeMap<Integer, SlotFile> files = new TreeMap<>(read.files());
        files.put(3, new SlotFile(3, List.of(p("000new", 590))));
        RepoState next = new RepoState(new Manifest(read.manifest().built(), read.manifest().source(),
                List.of(read.bands().get(0), new Band(550, 599, List.of(2, 3))), read.manifest().otherLines()),
                files, read.orphanSlots());
        String manifestBefore = Files.readString(dir.resolve("m.txt"));

        Writer.Result dry = Writer.write(dir, next, SOURCE, DAY2, true);
        assertTrue(dry.dryRun());
        assertEquals(List.of("d/00003.txt", "index.html", "m.txt"), dry.written());
        assertEquals(List.of("d/00009.txt"), dry.deleted());
        assertEquals(manifestBefore, Files.readString(dir.resolve("m.txt")));
        assertFalse(Files.exists(dir.resolve("d/00003.txt")));
        assertTrue(Files.exists(dir.resolve("d/00009.txt")));
        assertFalse(Files.exists(dir.resolve("index.html")));
        assertTrue(dry.describe().startsWith("would write 3 files (1 data files, index.html, m.txt), would delete 1"), dry.describe());

        Writer.Result real = Writer.write(dir, next, SOURCE, DAY2, false);
        assertEquals(dry.written(), real.written());
        assertEquals(dry.deleted(), real.deleted());
        assertEquals(dry.manifest(), real.manifest());
        assertEquals(next.files(), RepoStateReader.read(dir, LIMIT).files());
    }

    private static final String PREFAB = "https://github.com/WesternIcelander/UdonChessBoard";

    @Test
    void staticFilesUseRelativeLinksAndCreditLichess() {
        String html = Writer.indexHtml();
        assertTrue(html.contains("href=\"m.txt\""));
        assertTrue(html.contains("href=\"README.md\""));
        assertTrue(html.contains("CC0") && html.contains("database.lichess.org"));
        assertTrue(Writer.readme().contains("CC0") && Writer.readme().contains("database.lichess.org"));
        // Both name and link the consumer (§9 step C1), but never this repo's own name or base URL.
        assertTrue(html.contains("<a href=\"" + PREFAB + "\">UdonChessBoard</a>"));
        assertTrue(Writer.readme().contains("[UdonChessBoard](" + PREFAB + ")"));
        for (String text : List.of(html, Writer.readme())) {
            assertFalse(text.contains("ChessPuzzles") || text.contains("github.io") || text.contains("LichessPuzzlePuller"),
                    "no repo name or base URL");
            assertEquals(1, text.split("github", -1).length - 1, "github appears only in the prefab link");
        }
    }

    /** §9 step B3: the workflow file is a static file, written once, then left alone (byte-compared). */
    @Test
    void workflowIsWrittenOnceAndRerunIsANoOp() throws IOException {
        Writer.write(dir, sample(), SOURCE, DAY1, false);
        Path wf = dir.resolve(Writer.WORKFLOW);
        assertEquals(Writer.workflow(), Files.readString(wf));
        Files.setLastModifiedTime(wf, FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
        assertFalse(Writer.write(dir, RepoStateReader.read(dir, LIMIT), SOURCE, DAY2, false).changedAnything());
        assertEquals(List.of(), Writer.writeStatic(dir, true, false));
        assertEquals(Instant.parse("2020-01-01T00:00:00Z"), Files.getLastModifiedTime(wf).toInstant());

        // Changed on disk: rewritten (and `built` moves), unless the workflow is kept.
        Files.writeString(wf, "stale\n");
        Writer.Result kept = Writer.write(dir, RepoStateReader.read(dir, LIMIT), SOURCE, DAY2, false, false);
        assertFalse(kept.changedAnything());
        assertEquals("stale\n", Files.readString(wf));
        assertEquals(List.of(Writer.WORKFLOW), Writer.writeStatic(dir, true, true));
        assertEquals("stale\n", Files.readString(wf));
        Writer.Result r = Writer.write(dir, RepoStateReader.read(dir, LIMIT), SOURCE, DAY2, false);
        assertEquals(List.of(Writer.WORKFLOW, "m.txt"), r.written());
        assertEquals(Writer.workflow(), Files.readString(wf));
    }

    /** The workflow resource, checked structurally (no YAML parser): triggers, permissions, concurrency, both modes. */
    @Test
    void workflowResourceLooksRight() throws IOException {
        String y = Writer.workflow();
        assertFalse(y.contains("\t"), "YAML must not contain tabs");
        assertTrue(y.endsWith("\n"));
        List<String> lines = y.lines().toList();
        // Top-level keys, in order.
        assertEquals(List.of("name:", "on:", "permissions:", "concurrency:", "jobs:"),
                lines.stream().filter(l -> !l.isEmpty() && !l.startsWith("#") && !l.startsWith(" "))
                        .map(l -> l.substring(0, l.indexOf(':') + 1)).toList());
        assertTrue(lines.contains("    - cron: '17 * * * *'   # daily mode"));
        assertTrue(lines.contains("    - cron: '47 5 * * *'   # monthly mode"));
        assertTrue(y.contains("github.event.schedule == '47 5 * * *' && 'monthly' || 'daily'"),
                "the job must pick monthly mode by the monthly cron");
        assertTrue(y.contains("  workflow_dispatch:\n    inputs:\n      mode:\n"));
        assertTrue(y.contains("permissions:\n  contents: write\n"));
        assertTrue(y.contains("concurrency:\n  group: update\n  cancel-in-progress: false\n"));
        assertTrue(y.contains("sparse-checkout: daily\n"));
        assertTrue(y.contains("fetch-depth: 1\n"));
        assertTrue(y.contains("java-version: '25'"));
        assertTrue(y.contains("41898282+github-actions[bot]@users.noreply.github.com"));
        assertTrue(y.contains("java -jar \"$jar\" site --daily\n"));
        assertTrue(y.contains("java -jar \"$jar\" site --keep-workflow\n"));
        // No secrets: only the workflow's own GITHUB_TOKEN, which actions/checkout uses implicitly.
        assertFalse(y.contains("secrets."));
        assertFalse(y.toLowerCase(java.util.Locale.ROOT).contains("token:"));
        // Indentation is in steps of two spaces.
        for (String l : lines) {
            int indent = l.length() - l.stripLeading().length();
            assertEquals(0, indent % 2, l);
        }
    }

    @Test
    void sourceValueIsTheFullUtcTimestamp() {
        assertEquals("lichess_db_puzzle 2026-12-01T00:30:00Z", Writer.sourceValue(Instant.parse("2026-12-01T00:30:00Z")));
        assertEquals("lichess_db_puzzle 2026-11-30T23:59:59Z",
                Writer.sourceValue(Instant.parse("2026-11-30T23:59:59.999Z")));
    }

    @Test
    void sourceInstantRoundTrips() {
        Instant t = Instant.parse("2026-12-01T10:15:30Z");
        assertEquals(java.util.Optional.of(t), Writer.sourceInstant(Writer.sourceValue(t)));
        assertEquals(java.util.Optional.of(t), Writer.sourceInstant(" lichess_db_puzzle  2026-12-01T10:15:30Z "));
        // The older month-only form, other names and junk don't count: the monthly run then goes ahead.
        assertTrue(Writer.sourceInstant("lichess_db_puzzle 2026-12").isEmpty());
        assertTrue(Writer.sourceInstant("other_db 2026-12-01T10:15:30Z").isEmpty());
        assertTrue(Writer.sourceInstant("lichess_db_puzzle").isEmpty());
        assertTrue(Writer.sourceInstant("lichess_db_puzzle 2026-12-01T10:15:30Z extra").isEmpty());
        assertTrue(Writer.sourceInstant(null).isEmpty());
    }
}
