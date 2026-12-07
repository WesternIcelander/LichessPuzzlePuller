package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

import static io.siggi.lichesspuzzlepuller.RepoStateReaderTest.p;
import static io.siggi.lichesspuzzlepuller.ValidatorTest.messageOf;
import static org.junit.jupiter.api.Assertions.*;

/** Daily files (PLAN.md §3 Daily puzzles, §9 step A19): model, reader, writer, validator. */
class DailyFilesTest {
    @TempDir
    Path dir;
    Git git;

    static final int LIMIT = 40000;
    static final String SOURCE = WriterTest.SOURCE;
    static final String V2UUI = "2026-12-07;17:49:07;V2uuI;r3Rr1k/ppp2Ppp/5b2/3b4/2B5/8/PPP3PP/4R1K1 b - - 1 19;"
            + "d5c4 e8a8 f8a8 e1e8 a8e8 f7e8q;1989;advancedPawn advantage clearance endgame long pin promotion";

    @BeforeEach
    void initRepo() throws IOException {
        git = new Git(dir);
        git.run("init", "--quiet");
        Files.writeString(dir.resolve(".gitignore"), "/*.csv\n/*.zst\n/*.part\n");
    }

    static DailyPuzzle d(String date, String id) {
        return d(date, "12:00:00", id);
    }

    static DailyPuzzle d(String date, String time, String id) {
        return new DailyPuzzle(LocalDate.parse(date), LocalTime.parse(time), p(id, 1500));
    }

    static SortedMap<Integer, DailyFile> sampleDaily() {
        SortedMap<Integer, DailyFile> daily = new TreeMap<>();
        daily.put(2020, new DailyFile(2020, List.of(d("2020-12-17", "aaaaa"), d("2020-12-31", "bbbbb"))));
        daily.put(2021, new DailyFile(2021, List.of(d("2021-01-01", "ccccc"), d("2021-01-01", "ddddd"),
                d("2021-03-05", "eeeee"))));
        return daily;
    }

    static RepoState sample() {
        return WriterTest.sample().withDaily(sampleDaily());
    }

    // --- model ---

    @Test
    void lineRoundTrip() {
        DailyPuzzle d = DailyPuzzle.parse(V2UUI);
        assertEquals(LocalDate.of(2026, 12, 7), d.date());
        assertEquals(LocalTime.of(17, 49, 7), d.time());
        assertEquals("17:49:07", d.timeText());
        assertEquals("V2uuI", d.id());
        assertEquals(1989, d.puzzle().rating());
        assertEquals("d5c4 e8a8 f8a8 e1e8 a8e8 f7e8q", d.puzzle().moves());
        assertEquals(V2UUI, d.toLine());
        // Midnight still has its seconds.
        assertEquals("2026-01-01;00:00:00;", d("2026-01-01", "00:00", "x").toLine().substring(0, 20));
        assertEquals(d, DailyPuzzle.at(Instant.parse("2026-12-07T17:49:07.999Z"), d.puzzle()));
    }

    @Test
    void badLinesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> DailyPuzzle.parse("2026-12-07;10:00:00;a;b;c;1;x;extra"));
        assertThrows(IllegalArgumentException.class, () -> DailyPuzzle.parse("2026-12-07;a;b;c;1;x")); // no time
        assertThrows(IllegalArgumentException.class, () -> DailyPuzzle.parse("a;b;c;1;x"));
        assertThrows(IllegalArgumentException.class, () -> DailyPuzzle.parse("2026-12-7;10:00:00;a;b;c;1;x"));
        assertThrows(IllegalArgumentException.class, () -> DailyPuzzle.parse("2026-02-30;10:00:00;a;b;c;1;x"));
        assertThrows(IllegalArgumentException.class, () -> DailyPuzzle.parse("2026-12-07;10:00:00;a;b;c;x;x"));
        assertThrows(IllegalArgumentException.class, () -> DailyPuzzle.parse("+2026-12-07;10:00:00;a;b;c;1;x"));
        for (String t : List.of("10:00", "1:00:00", "24:00:00", "10:60:00", "10:00:60", "10:00:00.5", "10-00-00")) {
            assertThrows(IllegalArgumentException.class, () -> DailyPuzzle.parse("2026-12-07;" + t + ";a;b;c;1;x"), t);
        }
    }

    @Test
    void fileRoundTrip() {
        DailyFile f = sampleDaily().get(2021);
        String text = f.format();
        assertEquals("#d1\n" + d("2021-01-01", "ccccc").toLine() + "\n" + d("2021-01-01", "ddddd").toLine() + "\n"
                + d("2021-03-05", "eeeee").toLine() + "\n", text);
        assertEquals(f, DailyFile.parse(2021, text));
        assertEquals(f, DailyFile.parse(2021, text.replace("\n", "\r\n")));
        assertEquals(f, DailyFile.parse(2021, text.substring(0, text.length() - 1)));
        assertEquals("daily/2021.txt", DailyFile.fileName(2021));
        assertEquals(new DailyFile(2030, List.of()), DailyFile.parse(2030, "#d1\n"));
    }

    @Test
    void fileRejectsWrongYearUnsortedBlankDuplicateAndHeader() {
        String a = d("2021-01-02", "aaaaa").toLine(), b = d("2021-01-01", "bbbbb").toLine();
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DailyFile.parse(2022, "#d1\n" + a + "\n")).getMessage().contains("is not in 2022"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DailyFile.parse(2021, "#d1\n" + a + "\n" + b + "\n")).getMessage().contains("not sorted"));
        // Same day: sorted by time.
        String late = d("2021-01-01", "18:00:00", "ccccc").toLine(), early = d("2021-01-01", "06:00:00", "ddddd").toLine();
        assertEquals(2, DailyFile.parse(2021, "#d1\n" + early + "\n" + late + "\n").lines().size());
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DailyFile.parse(2021, "#d1\n" + late + "\n" + early + "\n")).getMessage()
                .contains("2021-01-01 06:00:00 is before the previous line's 2021-01-01 18:00:00 (not sorted)"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DailyFile.parse(2021, "#d1\n" + b + "\n\n" + a + "\n")).getMessage().contains("line 3: blank line"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DailyFile.parse(2021, "#d1\n" + b + "\n\n")).getMessage().contains("blank line"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DailyFile.parse(2021, "#d1\n" + b + "\n" + d("2021-01-03", "bbbbb").toLine() + "\n"))
                .getMessage().contains("already on line 2"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DailyFile.parse(2021, "#v1\n" + b + "\n")).getMessage().contains("first line must be #d1"));
        assertThrows(IllegalArgumentException.class, () -> DailyFile.parse(2021, ""));
    }

    @Test
    void manifestDailyLine() {
        Manifest m = Manifest.parse("#m1\nbuilt 2026-12-07\nrating 500 549 slots 0 1\ndaily 2020 2026\nnotice hi\n", LIMIT);
        assertEquals(new Manifest.DailyRange(2020, 2026), m.daily());
        assertEquals(List.of("notice hi"), m.otherLines());
        assertEquals("#m1\nbuilt 2026-12-07\nrating 500 549 slots 0 1\ndaily 2020 2026\nnotice hi\n", m.format());
        assertNull(Manifest.parse("#m1\nrating 500 549 slots 0 1\n", LIMIT).daily());
        for (String bad : List.of("daily 2020", "daily 2020 2019", "daily x 2020", "daily 2020 2021 2022",
                "daily 2020 2021\ndaily 2020 2021", "daily 999 2021")) {
            assertThrows(IllegalArgumentException.class, () -> Manifest.parse("#m1\n" + bad + "\n", LIMIT), bad);
        }
    }

    @Test
    void stateRejectsAnIdOnTwoDays() {
        SortedMap<Integer, DailyFile> daily = sampleDaily();
        daily.put(2022, new DailyFile(2022, List.of(d("2022-05-05", "aaaaa"))));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> sample().withDaily(daily));
        assertTrue(e.getMessage().contains("daily puzzle aaaaa appears twice: 2020-12-17 and 2022-05-05"), e.getMessage());
    }

    @Test
    void dailyRangeSkipsEmptyYears() {
        SortedMap<Integer, DailyFile> daily = sampleDaily();
        assertEquals(new Manifest.DailyRange(2020, 2021), sample().dailyRange());
        daily.put(2019, new DailyFile(2019, List.of()));
        daily.put(2023, new DailyFile(2023, List.of()));
        assertEquals(new Manifest.DailyRange(2020, 2021), sample().withDaily(daily).dailyRange());
        assertNull(WriterTest.sample().dailyRange());
    }

    // --- reader + writer ---

    @Test
    void writeThenReadRoundTrips() throws IOException {
        Writer.Result r = Writer.write(dir, sample(), SOURCE, WriterTest.DAY1, false);
        assertTrue(r.written().containsAll(List.of("daily/2020.txt", "daily/2021.txt")), r.written().toString());
        String m = Files.readString(dir.resolve("m.txt"));
        assertTrue(m.endsWith("rating 550 599 slots 2 2\ndaily 2020 2021\ntheme mateIn2 slots 7 7\n"), m);
        assertEquals(sampleDaily().get(2020).format(), Files.readString(dir.resolve("daily/2020.txt")));

        RepoState read = RepoStateReader.read(dir, LIMIT);
        assertEquals(sampleDaily(), read.daily());
        assertEquals(new Manifest.DailyRange(2020, 2021), read.manifest().daily());
        assertEquals(List.of("aaaaa", "bbbbb", "ccccc", "ddddd", "eeeee"), List.copyOf(read.dailyIndex().keySet()));

        // Rerun: byte-for-byte no-op, built kept.
        Writer.Result again = Writer.write(dir, read, SOURCE, WriterTest.DAY2, false);
        assertFalse(again.changedAnything(), again.written().toString());
        assertEquals("2026-12-07", again.manifest().built());
    }

    @Test
    void onlyChangedYearsAreWritten() throws IOException {
        Writer.write(dir, sample(), SOURCE, WriterTest.DAY1, false);
        FileTime old = FileTime.from(Instant.parse("2020-01-01T00:00:00Z"));
        Files.setLastModifiedTime(dir.resolve("daily/2020.txt"), old);
        RepoState read = RepoStateReader.read(dir, LIMIT);
        SortedMap<Integer, DailyFile> daily = new TreeMap<>(read.daily());
        daily.put(2021, new DailyFile(2021, List.of(d("2021-01-01", "ccccc"), d("2021-01-01", "ddddd"),
                d("2021-03-05", "eeeee"), d("2021-03-06", "fffff"))));
        Writer.Result r = Writer.write(dir, read.withDaily(daily), SOURCE, WriterTest.DAY2, false);
        assertEquals(List.of("daily/2021.txt", "m.txt"), r.written());
        assertEquals(old, Files.getLastModifiedTime(dir.resolve("daily/2020.txt")));
        assertTrue(Files.readString(dir.resolve("m.txt")).contains("built 2026-12-08\n"));
        assertEquals(daily, RepoStateReader.read(dir, LIMIT).daily());
    }

    @Test
    void newYearExtendsTheManifestLine() throws IOException {
        writeValid();
        RepoState read = RepoStateReader.read(dir, LIMIT);
        SortedMap<Integer, DailyFile> daily = new TreeMap<>(read.daily());
        daily.put(2022, new DailyFile(2022, List.of(d("2022-01-01", "ggggg"))));
        Writer.Result r = Writer.write(dir, read.withDaily(daily), SOURCE, WriterTest.DAY2, false);
        assertEquals(List.of("daily/2022.txt", "m.txt"), r.written());
        assertEquals(new Manifest.DailyRange(2020, 2022), r.manifest().daily());
        assertTrue(Files.readString(dir.resolve("m.txt")).contains("\ndaily 2020 2022\n"));
        Validator.validateRepo(git, Config.defaults());
    }

    @Test
    void emptyAndDroppedYearsAreDeleted() throws IOException {
        Writer.write(dir, sample(), SOURCE, WriterTest.DAY1, false);
        Files.writeString(dir.resolve("daily/notes.txt"), "not a year\n");
        RepoState read = RepoStateReader.read(dir, LIMIT);
        SortedMap<Integer, DailyFile> daily = new TreeMap<>(read.daily());
        daily.put(2020, new DailyFile(2020, List.of())); // every line removed
        Writer.Result r = Writer.write(dir, read.withDaily(daily), SOURCE, WriterTest.DAY2, false);
        assertEquals(List.of("daily/2020.txt"), r.deleted());
        assertEquals(new Manifest.DailyRange(2021, 2021), r.manifest().daily());
        assertFalse(Files.exists(dir.resolve("daily/2020.txt")));
        assertTrue(Files.exists(dir.resolve("daily/notes.txt")));

        // No dailies at all: every year file goes, and so does the manifest line.
        read = RepoStateReader.read(dir, LIMIT);
        r = Writer.write(dir, read.withDaily(new TreeMap<>()), SOURCE, WriterTest.DAY2, false);
        assertEquals(List.of("daily/2021.txt"), r.deleted());
        assertNull(r.manifest().daily());
        assertFalse(Files.readString(dir.resolve("m.txt")).contains("daily"));
        assertTrue(RepoStateReader.read(dir, LIMIT).daily().isEmpty());
    }

    @Test
    void dryRunWritesNoDailyFiles() throws IOException {
        Writer.Result r = Writer.write(dir, sample(), SOURCE, WriterTest.DAY1, true);
        assertTrue(r.written().contains("daily/2021.txt"));
        assertEquals(new Manifest.DailyRange(2020, 2021), r.manifest().daily());
        assertFalse(Files.exists(dir.resolve("daily")));
        writeThemeSlot();
        Validator.validatePlanned(git, sample(), r.manifest(), Config.defaults());
    }

    @Test
    void readerRejectsBrokenDailyFiles() throws IOException {
        Writer.write(dir, sample(), SOURCE, WriterTest.DAY1, false);
        Files.writeString(dir.resolve("daily/2022.txt"), "#d1\n" + d("2022-01-01", "ccccc").toLine() + "\n");
        IOException e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("daily puzzle ccccc appears twice"), e.getMessage());
        Files.writeString(dir.resolve("daily/2022.txt"), "#d1\n" + d("2021-01-01", "zzzzz").toLine() + "\n");
        e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("daily/2022.txt line 2: 2021-01-01 is not in 2022"), e.getMessage());
    }

    @Test
    void readerWorksWithoutManifest() throws IOException {
        // Daily files are read from daily/ itself (daily mode may run in a checkout without d/).
        Files.createDirectories(dir.resolve("daily"));
        Files.writeString(dir.resolve("daily/2026.txt"), "#d1\n" + V2UUI + "\n");
        RepoState read = RepoStateReader.read(dir, LIMIT);
        assertEquals(List.of(DailyPuzzle.parse(V2UUI)), read.daily().get(2026).lines());
        assertFalse(read.isEmpty());
    }

    // --- validator ---

    @Test
    void validRepoWithDailiesPasses() throws IOException {
        Writer.write(dir, sample(), SOURCE, WriterTest.DAY1, false);
        Files.createDirectories(dir.resolve("d"));
        Files.writeString(dir.resolve("d/00007.txt"), "#t1\nwhatever\n");
        Validator.Result r = Validator.validateRepo(git, Config.defaults());
        assertEquals(2, r.dailyFiles());
        assertEquals(5, r.dailyPuzzles());
        assertEquals(11, r.publishedFiles()); // the 9 of ValidatorTest.validRepoPasses + 2 daily files
        assertTrue(r.describe().contains("2 daily files, 5 daily puzzles"), r.describe());
    }

    void writeValid() throws IOException {
        Writer.write(dir, sample(), SOURCE, WriterTest.DAY1, false);
        writeThemeSlot();
    }

    void writeThemeSlot() throws IOException {
        Files.createDirectories(dir.resolve("d"));
        Files.writeString(dir.resolve("d/00007.txt"), "#t1\nwhatever\n");
    }

    void replaceInManifest(String from, String to) throws IOException {
        String m = Files.readString(dir.resolve("m.txt"));
        assertTrue(m.contains(from));
        Files.writeString(dir.resolve("m.txt"), m.replace(from, to));
    }

    @Test
    void manifestRangeMustMatchTheFiles() throws IOException {
        writeValid();
        replaceInManifest("daily 2020 2021\n", "daily 2020 2026\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults()))
                .contains("m.txt says 'daily 2020 2026' but the daily files cover 2020 2021"));
        replaceInManifest("daily 2020 2026\n", "");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults()))
                .contains("m.txt has no 'daily' line, but daily files cover 2020 2021"));
        replaceInManifest("theme", "daily 2020 2021\ntheme");
        Validator.validateRepo(git, Config.defaults());
        Files.delete(dir.resolve("daily/2020.txt"));
        Files.delete(dir.resolve("daily/2021.txt"));
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults()))
                .contains("m.txt says 'daily 2020 2021' but there are no daily files"));
    }

    @Test
    void brokenDailyFilesFailValidation() throws IOException {
        writeValid();
        String y2021 = Files.readString(dir.resolve("daily/2021.txt"));
        Files.writeString(dir.resolve("daily/2021.txt"), "#d1\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults()))
                .contains("daily/2021.txt has no puzzles"));
        String[] lines = y2021.split("\n");
        Files.writeString(dir.resolve("daily/2021.txt"), lines[0] + "\n" + lines[3] + "\n" + lines[1] + "\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults())).contains("not sorted"));
        Files.writeString(dir.resolve("daily/2021.txt"), lines[0] + "\n" + lines[1] + "\n\n" + lines[3] + "\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults())).contains("blank line"));
        Files.writeString(dir.resolve("daily/2021.txt"), lines[0] + "\n" + lines[1].replace("2021-", "2022-") + "\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults())).contains("is not in 2021"));
        Files.writeString(dir.resolve("daily/2021.txt"), lines[0] + "\n" + d("2021-06-01", "aaaaa").toLine() + "\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults()))
                .contains("daily puzzle aaaaa appears twice"));
        Files.writeString(dir.resolve("daily/2021.txt"), y2021);
        Validator.validateRepo(git, Config.defaults());
    }

    @Test
    void plannedManifestRangeIsChecked() throws IOException {
        Files.createDirectories(dir.resolve("d"));
        Files.writeString(dir.resolve("d/00007.txt"), "#t1\nwhatever\n");
        Writer.Result w = Writer.write(dir, sample(), SOURCE, WriterTest.DAY1, true);
        Validator.Result r = Validator.validatePlanned(git, sample(), w.manifest(), Config.defaults());
        assertEquals(2, r.dailyFiles());
        assertEquals(5, r.dailyPuzzles());
        assertTrue(messageOf(() -> Validator.validatePlanned(git, sample(),
                w.manifest().withDaily(new Manifest.DailyRange(2020, 2022)), Config.defaults()))
                .contains("but the daily files cover 2020 2021"));
        assertTrue(messageOf(() -> Validator.validatePlanned(git, sample(),
                w.manifest().withDaily(null), Config.defaults())).contains("has no 'daily' line"));
    }
}
