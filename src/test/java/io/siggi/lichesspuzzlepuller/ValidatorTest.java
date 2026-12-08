package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import java.util.TreeMap;
import java.util.TreeSet;

import static io.siggi.lichesspuzzlepuller.RepoStateReaderTest.p;
import static org.junit.jupiter.api.Assertions.*;

class ValidatorTest {
    @TempDir
    Path dir;
    Git git;

    static final String SOURCE = "lichess_db_puzzle 2026-12";

    @BeforeEach
    void initRepo() throws IOException {
        git = new Git(dir);
        git.run("init", "--quiet");
        git.run("config", "user.name", "Test");
        git.run("config", "user.email", "test@example.invalid");
        git.run("config", "commit.gpgsign", "false");
        git.run("config", "core.hooksPath", "/dev/null");
        Files.writeString(dir.resolve(".gitignore"), "/*.csv\n/*.zst\n/*.part\n");
    }

    static Config config(int slotLimit, long budget, long maxFile, long packedWarning) {
        Config d = Config.defaults();
        return new Config(slotLimit, budget, packedWarning, maxFile, d.bandWidth(), d.fileTarget(),
                d.avgFilesPerBand(), d.maxFilesPerBand(), d.minFilesPerBand(), d.floor(), d.relaxedFloors(), d.bandDriftMargin(),
                d.ratingRewriteMargin(), d.rankingSeed());
    }

    Writer.Result writeSample() throws IOException {
        return Writer.write(dir, WriterTest.sample(), SOURCE, WriterTest.DAY1, false);
    }

    void writeThemeSlot() throws IOException {
        Files.createDirectories(dir.resolve("d"));
        Files.writeString(dir.resolve("d/00007.txt"), "#t1\nwhatever\n");
    }

    static String messageOf(Executable e) {
        Validator.ValidationException ex = assertThrows(Validator.ValidationException.class, e::run);
        return ex.getMessage();
    }

    interface Executable {
        void run() throws IOException;
    }

    @Test
    void validRepoPasses() throws IOException {
        writeSample();
        writeThemeSlot();
        Validator.Result r = Validator.validateRepo(git, Config.defaults());
        assertEquals(3, r.slotFiles());
        assertEquals(5, r.puzzles());
        // 3 band files + theme slot + m.txt + index.html + README.md + .nojekyll + workflow + .gitignore
        assertEquals(10, r.publishedFiles());
        assertTrue(r.publishedBytes() > 0);
        assertTrue(r.warnings().isEmpty());
    }

    @Test
    void sourceDataIsNotCountedAsPublished() throws IOException {
        writeSample();
        writeThemeSlot();
        Files.write(dir.resolve("lichess_db_puzzle.csv"), new byte[2_000_000]);
        Validator.Result r = Validator.validateRepo(git, Config.defaults());
        assertEquals(10, r.publishedFiles());
        assertTrue(r.publishedBytes() < 1_000_000);
    }

    @Test
    void missingManifestFails() {
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults())).contains("m.txt is missing"));
    }

    @Test
    void missingBandSlotFails() throws IOException {
        writeSample();
        writeThemeSlot();
        Files.delete(dir.resolve("d/00001.txt"));
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults())).contains("d/00001.txt is missing"));
    }

    @Test
    void unparsableSlotFails() throws IOException {
        writeSample();
        writeThemeSlot();
        Files.writeString(dir.resolve("d/00002.txt"), "#v1\nnot a puzzle\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults())).contains("d/00002.txt line 2"));
    }

    @Test
    void blankLineFails() throws IOException {
        writeSample();
        writeThemeSlot();
        Files.writeString(dir.resolve("d/00002.txt"), "#v1\n" + p("000bA", 560).toLine() + "\n\n" + p("000bB", 570).toLine() + "\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults())).contains("d/00002.txt line 3: blank line"));
    }

    @Test
    void slotAtOrAboveLimitFails() throws IOException {
        writeSample();
        writeThemeSlot();
        assertTrue(messageOf(() -> Validator.validateRepo(git, config(7, 500_000_000, 1_000_000, Long.MAX_VALUE)))
                .contains("not below the slot limit 7"));
    }

    @Test
    void duplicateIdFails() throws IOException {
        writeSample();
        writeThemeSlot();
        Files.writeString(dir.resolve("d/00002.txt"), "#v1\n" + p("00008", 560).toLine() + "\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults())).contains("puzzle 00008 appears twice"));
    }

    @Test
    void otherKeySlotMustExistAndStateItsFormat() throws IOException {
        writeSample();
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults()))
                .contains("d/00007.txt is listed in m.txt but missing"));
        Files.writeString(dir.resolve("d/00007.txt"), "no header\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults()))
                .contains("d/00007.txt doesn't start with a '#' format line"));
    }

    @Test
    void unlistedSlotFileFails() throws IOException {
        writeSample();
        writeThemeSlot();
        Files.writeString(dir.resolve("d/00009.txt"), "#v1\n");
        assertTrue(messageOf(() -> Validator.validateRepo(git, Config.defaults()))
                .contains("d/00009.txt exists but m.txt doesn't list it"));
    }

    @Test
    void fileOverLimitFails() throws IOException {
        writeSample();
        writeThemeSlot();
        Files.write(dir.resolve("big.bin"), new byte[1_000_001]);
        String msg = messageOf(() -> Validator.validateRepo(git, Config.defaults()));
        assertTrue(msg.contains("big.bin is 1000001 bytes, over the file limit of 1000000"), msg);
    }

    @Test
    void budgetExceededFails() throws IOException {
        writeSample();
        writeThemeSlot();
        assertTrue(messageOf(() -> Validator.validateRepo(git, config(40000, 100, 1_000_000, Long.MAX_VALUE)))
                .contains("over the budget of 100"));
    }

    @Test
    void packedSizeOverThresholdWarnsButPasses() throws IOException {
        writeSample();
        writeThemeSlot();
        git.run("add", "-A");
        git.run("commit", "--quiet", "-m", "x");
        git.run("gc", "--quiet");
        assertTrue(Validator.packedSize(git) > 0);
        Validator.Result r = Validator.validateRepo(git, config(40000, 500_000_000, 1_000_000, 0));
        assertEquals(1, r.warnings().size());
        assertTrue(r.warnings().getFirst().startsWith("packed git size"));
    }

    @Test
    void manyProblemsAreAllCountedButListIsCapped() throws IOException {
        writeSample();
        writeThemeSlot();
        for (int i = 100; i < 130; i++) Files.writeString(dir.resolve(SlotFile.fileName(i)), "#v1\n");
        Validator.ValidationException e = assertThrows(Validator.ValidationException.class,
                () -> Validator.validateRepo(git, Config.defaults()));
        assertEquals(30, e.problems().size());
        assertTrue(e.getMessage().contains("… and 10 more"));
    }

    @Test
    void plannedStatePassesWithoutWriting() throws IOException {
        writeThemeSlot();
        Writer.Result w = Writer.write(dir, WriterTest.sample(), SOURCE, WriterTest.DAY1, true);
        Validator.Result r = Validator.validatePlanned(git, WriterTest.sample(), w.manifest(), Config.defaults());
        assertEquals(3, r.slotFiles());
        assertEquals(5, r.puzzles());
        // m.txt + 3 band files + theme slot + index.html + README.md + .nojekyll
        assertEquals(8, r.publishedFiles());
        assertFalse(Files.exists(dir.resolve("m.txt")));
    }

    @Test
    void plannedStateChecksLimitsAndOtherSlots() throws IOException {
        Writer.Result w = Writer.write(dir, WriterTest.sample(), SOURCE, WriterTest.DAY1, true);
        assertTrue(messageOf(() -> Validator.validatePlanned(git, WriterTest.sample(), w.manifest(), Config.defaults()))
                .contains("d/00007.txt is listed in m.txt but missing"));
        writeThemeSlot();
        assertTrue(messageOf(() -> Validator.validatePlanned(git, WriterTest.sample(), w.manifest(),
                config(40000, 500_000_000, 50, Long.MAX_VALUE))).contains("would be"));
        assertTrue(messageOf(() -> Validator.validatePlanned(git, WriterTest.sample(), w.manifest(),
                config(5, 500_000_000, 1_000_000, Long.MAX_VALUE))).contains("not below the slot limit 5"));
        assertTrue(messageOf(() -> Validator.validatePlanned(git, WriterTest.sample(), w.manifest(),
                config(40000, 10, 1_000_000, Long.MAX_VALUE))).contains("over the budget of 10"));
    }

    @Test
    void plannedStateWithMissingBandFile() throws IOException {
        writeThemeSlot();
        TreeMap<Integer, SlotFile> files = new TreeMap<>(WriterTest.sample().files());
        files.remove(2);
        RepoState partial = new RepoState(Manifest.empty(), files, new TreeSet<>());
        Manifest manifest = new Manifest("2026-12-07", SOURCE, WriterTest.sample().bands(),
                List.of("theme mateIn2 slots 7 7"));
        assertTrue(messageOf(() -> Validator.validatePlanned(git, partial, manifest, Config.defaults()))
                .contains("band 550-599: d/00002.txt is missing"));
    }

    @Test
    void stagedFilesWithinLimitPass() throws IOException {
        writeSample();
        writeThemeSlot();
        git.run("add", "-A");
        Validator.checkStaged(git, 1_000_000);
    }

    @Test
    void stagedFileOverLimitFails() throws IOException {
        writeSample();
        writeThemeSlot();
        Files.write(dir.resolve("big.bin"), new byte[1_000_001]);
        git.run("add", "-A");
        // Shrinking the work tree file afterwards doesn't matter: the staged blob is what gets committed.
        Files.write(dir.resolve("big.bin"), new byte[1]);
        String msg = messageOf(() -> Validator.checkStaged(git, 1_000_000));
        assertTrue(msg.contains("staged big.bin is 1000001 bytes"), msg);
    }

    @Test
    void emptyIndexPasses() throws IOException {
        Validator.checkStaged(git, 1);
    }
}
