package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/** Daily history from the CSV in monthly mode (PLAN.md §3 Daily puzzles, §9 step A20). */
class DailyHistoryTest {
    @TempDir
    Path dir;

    static final Config CONFIG = Config.defaults();
    /** After every daily in the fixture. */
    static final LocalDate SOURCE_DATE = LocalDate.of(2026, 12, 1);
    static final String FEN = "8/8/8/8/8/8/8/K6k w - - 0 1";

    static List<Puzzle> fixture() throws Exception {
        Path csv = Path.of(DailyHistoryTest.class.getResource("/dailies.csv").toURI());
        List<Puzzle> out = new ArrayList<>();
        PuzzleCsvReader.Counts counts = PuzzleCsvReader.forEach(csv, out::add);
        assertEquals(1, counts.skipped(), counts.skipSamples().toString()); // baddy: DailyDate "soon"
        return out;
    }

    static Puzzle source(String id, int rating, String themes, String dailyTime) {
        return new Puzzle(id, FEN, "a1a2 h1h2", rating, 75, 90, 1000, themes,
                dailyTime == null ? null : Instant.parse(dailyTime));
    }

    static DailyPuzzle line(String date, String id, int rating, String themes) {
        return line(date, "12:00:00", id, rating, themes);
    }

    static DailyPuzzle line(String date, String time, String id, int rating, String themes) {
        return new DailyPuzzle(LocalDate.parse(date), LocalTime.parse(time),
                new StoredPuzzle(id, FEN, "a1a2 h1h2", rating, themes));
    }

    static RepoState stateWith(DailyPuzzle... lines) {
        SortedMap<Integer, List<DailyPuzzle>> byYear = new TreeMap<>();
        for (DailyPuzzle d : lines) byYear.computeIfAbsent(d.date().getYear(), y -> new ArrayList<>()).add(d);
        SortedMap<Integer, DailyFile> daily = new TreeMap<>();
        byYear.forEach((y, l) -> daily.put(y, new DailyFile(y, l)));
        return RepoState.empty().withDaily(daily);
    }

    static List<String> lines(DailyHistory.Result r) {
        List<String> out = new ArrayList<>();
        for (DailyFile f : r.daily().values()) {
            for (DailyPuzzle d : f.lines()) out.add(d.date() + " " + d.id());
        }
        return out;
    }

    static List<String> timedLines(DailyHistory.Result r) {
        List<String> out = new ArrayList<>();
        for (DailyFile f : r.daily().values()) {
            for (DailyPuzzle d : f.lines()) out.add(d.date() + " " + d.timeText() + " " + d.id());
        }
        return out;
    }

    // --- CSV reader ---

    @Test
    void csvReaderParsesDailyDateAsUtcDay() throws Exception {
        List<Puzzle> puzzles = fixture();
        Puzzle first = puzzles.getFirst();
        assertEquals(Instant.parse("2020-12-17T05:10:00Z"), first.dailyDate());
        assertEquals(LocalDate.of(2020, 12, 17), first.dailyDay());
        Puzzle plain = puzzles.stream().filter(p -> p.id().equals("plain")).findFirst().orElseThrow();
        assertNull(plain.dailyDate());
        assertNull(plain.dailyDay());
        Puzzle shortRow = puzzles.stream().filter(p -> p.id().equals("short")).findFirst().orElseThrow();
        assertNull(shortRow.dailyDate()); // the row ends before DailyDate
        // Last millisecond of a UTC day vs the first of the next.
        assertEquals(LocalDate.of(2020, 12, 20),
                puzzles.stream().filter(p -> p.id().equals("dly04")).findFirst().orElseThrow().dailyDay());
        assertEquals(LocalDate.of(2020, 12, 21),
                puzzles.stream().filter(p -> p.id().equals("dly05")).findFirst().orElseThrow().dailyDay());
    }

    @Test
    void csvReaderWithoutDailyDateColumn() throws IOException {
        String csv = "PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes\n"
                + "aaaaa," + FEN + ",a1a2 h1h2,1500,75,90,1000,endgame\n";
        try (PuzzleCsvReader r = new PuzzleCsvReader(new StringReader(csv))) {
            Puzzle p = r.next();
            assertNotNull(p);
            assertNull(p.dailyDate());
        }
    }

    @Test
    void csvReaderSkipsNegativeDailyDate() throws IOException {
        String csv = PuzzleCsvReaderTest.HEADER + "aaaaa," + FEN + ",a1a2 h1h2,1500,75,90,1000,endgame,u,,-5\n";
        try (PuzzleCsvReader r = new PuzzleCsvReader(new StringReader(csv))) {
            assertNull(r.next());
            assertEquals(1, r.skipped());
        }
    }

    // --- history ---

    @Test
    void firstBuildFromFixture() throws Exception {
        DailyHistory.Result r = DailyHistory.plan(RepoState.empty(), SOURCE_DATE, fixture(), CONFIG);
        // Same day twice (12-20, 01-01) in time order, whatever the CSV order; gap days (12-19, 01-02) have no line;
        // the 2020/2021 boundary is by UTC date; no quality floor (dly06 has popularity -5 and 3 plays).
        assertEquals(List.of("2020-12-17 dly01", "2020-12-18 dly02", "2020-12-20 dly03", "2020-12-20 dly04",
                "2020-12-21 dly05", "2020-12-31 dly06", "2021-01-01 dly07", "2021-01-01 dly08",
                "2021-01-03 dly09"), lines(r));
        assertEquals(List.of(2020, 2021), List.copyOf(r.daily().keySet()));
        assertTrue(r.changed());
        assertEquals(new DailyHistory.Summary(0, 0, 0, 0, 0, 9, 0), r.summary());
        DailyPuzzle first = r.daily().get(2020).lines().getFirst();
        assertEquals("2020-12-17;05:10:00;dly01;" + FEN + ";a1a2 h1h2;1500;endgame short", first.toLine());
        // The exact time from DailyDate, truncated to the second.
        assertEquals("2020-12-20 23:59:59 dly04", timedLines(r).get(3));
        assertEquals("2020-12-20 00:00:00 dly03", timedLines(r).get(2));
        assertEquals(new Manifest.DailyRange(2020, 2021), RepoState.empty().withDaily(r.daily()).dailyRange());
    }

    @Test
    void rerunIsANoOp() throws Exception {
        List<Puzzle> source = fixture();
        DailyHistory.Result first = DailyHistory.plan(RepoState.empty(), SOURCE_DATE, source, CONFIG);
        RepoState state = RepoState.empty().withDaily(first.daily());
        DailyHistory.Result again = DailyHistory.plan(state, SOURCE_DATE, source, CONFIG);
        assertFalse(again.changed());
        assertEquals(first.daily(), again.daily());
        assertEquals(new DailyHistory.Summary(9, 0, 0, 0, 0, 0, 0), again.summary());
        // Input order doesn't matter.
        List<Puzzle> reversed = new ArrayList<>(source);
        Collections.reverse(reversed);
        assertEquals(first.daily(), DailyHistory.plan(RepoState.empty(), SOURCE_DATE, reversed, CONFIG).daily());
        assertFalse(DailyHistory.plan(state, SOURCE_DATE, reversed, CONFIG).changed());
    }

    @Test
    void rerunThroughWriterAndReaderIsANoOp() throws Exception {
        Git git = new Git(dir);
        git.run("init", "--quiet");
        List<Puzzle> source = fixture();
        DailyHistory.Result first = DailyHistory.plan(RepoState.empty(), SOURCE_DATE, source, CONFIG);
        Writer.write(dir, WriterTest.sample().withDaily(first.daily()), WriterTest.SOURCE, WriterTest.DAY1, false);
        assertTrue(Files.readString(dir.resolve("m.txt")).contains("\ndaily 2020 2021\n"));
        RepoState read = RepoStateReader.read(dir, CONFIG.slotLimit());
        DailyHistory.Result again = DailyHistory.plan(read, SOURCE_DATE, source, CONFIG);
        assertFalse(again.changed());
        Writer.Result w = Writer.write(dir, read.withDaily(again.daily()), WriterTest.SOURCE, WriterTest.DAY2, false);
        assertEquals(List.of(), w.written(), w.describe());
    }

    @Test
    void existingDayWinsOverTheCsv() {
        // Daily mode recorded "mine1" on 12-20 (what was shown that day) and "mine2" on 12-18.
        RepoState state = stateWith(line("2020-12-18", "mine2", 1500, "x"), line("2020-12-20", "mine1", 1500, "x"));
        List<Puzzle> source = List.of(
                source("mine1", 1500, "x", null),
                source("mine2", 1500, "x", "2020-12-17T23:59:00Z"), // CSV says 12-17: the recorded day stays
                source("other", 1500, "x", "2020-12-20T08:00:00Z"), // day taken: not added
                source("free1", 1500, "x", "2020-12-19T08:00:00Z")); // free day: added
        DailyHistory.Result r = DailyHistory.plan(state, SOURCE_DATE, source, CONFIG);
        assertEquals(List.of("2020-12-18 mine2", "2020-12-19 free1", "2020-12-20 mine1"), lines(r));
        assertEquals(new DailyHistory.Summary(2, 0, 0, 0, 0, 1, 1), r.summary());
        assertTrue(r.changed());
    }

    @Test
    void publishedDailiesAreRefreshedLikeSlotLines() {
        RepoState state = stateWith(line("2021-01-01", "aaaaa", 1500, "x"), line("2021-01-02", "bbbbb", 1500, "x"),
                line("2021-01-03", "ccccc", 1500, "x"));
        int margin = CONFIG.ratingRewriteMargin();
        List<Puzzle> source = List.of(
                source("aaaaa", 1500 + margin - 1, "x", null), // under the margin: stored rating stays
                source("bbbbb", 1500 - margin, "x", null),     // at the margin: rewritten
                source("ccccc", 1500, "x y", null));           // themes changed
        DailyHistory.Result r = DailyHistory.plan(state, SOURCE_DATE, source, CONFIG);
        List<DailyPuzzle> l = r.daily().get(2021).lines();
        assertEquals(1500, l.get(0).puzzle().rating());
        assertEquals(1500 - margin, l.get(1).puzzle().rating());
        assertEquals("x y", l.get(2).puzzle().themes());
        assertEquals(new DailyHistory.Summary(3, 1, 1, 0, 0, 0, 0), r.summary());
        assertTrue(r.changed());

        // Under the margin only: nothing changes.
        DailyHistory.Result same = DailyHistory.plan(state, SOURCE_DATE, List.of(
                source("aaaaa", 1500 + margin - 1, "x", null), source("bbbbb", 1500, "x", null),
                source("ccccc", 1500, "x", null)), CONFIG);
        assertFalse(same.changed());
    }

    @Test
    void missingPuzzleIsRemovedOnlyIfTheSourceIsNewerThanItsDay() {
        RepoState state = stateWith(line("2025-12-31", "gone1", 1500, "x"), line("2026-11-30", "gone2", 1500, "x"),
                line("2026-12-01", "today", 1500, "x"), line("2026-12-05", "later", 1500, "x"));
        DailyHistory.Result r = DailyHistory.plan(state, SOURCE_DATE, List.of(), CONFIG);
        // 2025 is emptied, so its file goes away.
        assertEquals(List.of("2026-12-01 today", "2026-12-05 later"), lines(r));
        assertEquals(List.of(2026), List.copyOf(r.daily().keySet()));
        assertEquals(new DailyHistory.Summary(2, 0, 0, 0, 2, 0, 0), r.summary());
        assertTrue(r.changed());
    }

    @Test
    void newDailiesMergeIntoTheRightPlaceAndYear() {
        RepoState state = stateWith(line("2026-12-01", "aaaaa", 1500, "x"), line("2026-12-07", "ccccc", 1500, "x"));
        List<Puzzle> source = List.of(source("aaaaa", 1500, "x", "2026-12-01T10:00:00Z"),
                source("bbbbb", 1500, "x", "2026-12-03T10:00:00Z"),
                source("ccccc", 1500, "x", null),
                source("ddddd", 1500, "x", "2027-01-01T00:00:00Z"));
        DailyHistory.Result r = DailyHistory.plan(state, LocalDate.of(2027, 1, 2), source, CONFIG);
        assertEquals(List.of("2026-12-01 aaaaa", "2026-12-03 bbbbb", "2026-12-07 ccccc", "2027-01-01 ddddd"), lines(r));
        assertEquals(new Manifest.DailyRange(2026, 2027), RepoState.empty().withDaily(r.daily()).dailyRange());
    }

    @Test
    void recordedTimeIsCorrectedOnlyOnTheSameDate() {
        // Daily mode recorded these at the first hourly check that saw them.
        RepoState state = stateWith(
                line("2026-12-02", "17:17:00", "early", 1500, "x"),  // exact 16:49:59 the same day: corrected
                line("2026-12-03", "00:17:00", "night", 1500, "x"),  // exact 12-02 23:50: dates differ, kept
                line("2026-12-04", "09:17:00", "aaaaa", 1500, "x"),  // two on one day: re-sorted by exact time
                line("2026-12-04", "10:17:00", "bbbbb", 1500, "x"),
                line("2026-12-05", "08:00:00", "exact", 1500, "x")); // already exact: unchanged
        List<Puzzle> source = List.of(
                source("early", 1500, "x", "2026-12-02T16:49:59.750Z"),
                source("night", 1500, "x", "2026-12-02T23:50:00Z"),
                source("aaaaa", 1500, "x", "2026-12-04T10:00:00Z"),
                source("bbbbb", 1500, "x", "2026-12-04T09:00:00Z"),
                source("exact", 1500, "x", "2026-12-05T08:00:00Z"));
        DailyHistory.Result r = DailyHistory.plan(state, LocalDate.of(2027, 1, 1), source, CONFIG);
        assertEquals(List.of("2026-12-02 16:49:59 early", "2026-12-03 00:17:00 night", "2026-12-04 09:00:00 bbbbb",
                "2026-12-04 10:00:00 aaaaa", "2026-12-05 08:00:00 exact"), timedLines(r));
        assertEquals(new DailyHistory.Summary(5, 0, 0, 3, 0, 0, 0), r.summary());
        assertTrue(r.changed());
        // Rerun: no-op.
        DailyHistory.Result again = DailyHistory.plan(RepoState.empty().withDaily(r.daily()), LocalDate.of(2027, 1, 1),
                source, CONFIG);
        assertFalse(again.changed());
        assertEquals(0, again.summary().timeCorrected());
    }

    @Test
    void duplicateSourceRowFirstWins() {
        List<Puzzle> source = List.of(source("aaaaa", 1500, "x", "2026-12-01T10:00:00Z"),
                source("aaaaa", 1600, "y", "2026-12-02T10:00:00Z"));
        DailyHistory.Result r = DailyHistory.plan(RepoState.empty(), SOURCE_DATE, source, CONFIG);
        assertEquals(List.of("2026-12-01 aaaaa"), lines(r));
        assertEquals(1500, r.daily().get(2026).lines().getFirst().puzzle().rating());
    }

    @Test
    void noDailiesAtAll() {
        DailyHistory.Result r = DailyHistory.plan(RepoState.empty(), SOURCE_DATE,
                List.of(source("aaaaa", 1500, "x", null)), CONFIG);
        assertTrue(r.daily().isEmpty());
        assertFalse(r.changed());
    }
}
