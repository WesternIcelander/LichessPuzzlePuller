package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

class RepoStateReaderTest {
    @TempDir
    Path dir;

    static final int LIMIT = 40000;

    static StoredPuzzle p(String id, int rating) {
        return new StoredPuzzle(id, "r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24",
                "f2g3 e6e7 b2b1 b3c1 b1c1 h6c1", rating, "crushing hangingPiece long middlegame");
    }

    /** Writes a state the way the writer will (step 10): m.txt plus each slot file. */
    static void write(Path repo, RepoState state) throws IOException {
        Files.writeString(repo.resolve(Manifest.FILE_NAME), state.manifest().format(), StandardCharsets.UTF_8);
        for (SlotFile f : state.files().values()) {
            Path file = repo.resolve(SlotFile.fileName(f.slot()));
            Files.createDirectories(file.getParent());
            Files.writeString(file, f.format(), StandardCharsets.UTF_8);
        }
    }

    static RepoState sample() {
        Manifest m = new Manifest("2026-12-07", "lichess_db_puzzle 2026-12",
                List.of(new Band(500, 549, List.of(0, 1)),
                        new Band(550, 599, List.of(2, 3, 4000))),
                List.of("theme mateIn2 slots 1000 1001", "notice hello world"));
        Map<Integer, SlotFile> files = new TreeMap<>();
        files.put(0, new SlotFile(0, List.of(p("00008", 510), p("0000D", 549))));
        files.put(1, new SlotFile(1, List.of(p("0009B", 520), p("000aY", 500))));
        files.put(2, new SlotFile(2, List.of(p("000bA", 560))));
        files.put(3, new SlotFile(3, List.of(p("000cC", 575))));
        files.put(4000, new SlotFile(4000, List.of()));
        return new RepoState(m, new TreeMap<>(files), new TreeSet<>());
    }

    @Test
    void emptyRepoGivesEmptyState() throws IOException {
        RepoState s = RepoStateReader.read(dir, LIMIT);
        assertTrue(s.isEmpty());
        assertEquals(RepoState.empty(), s);
        assertTrue(s.index().isEmpty());
        assertTrue(s.bands().isEmpty());
    }

    @Test
    void roundTrip() throws IOException {
        RepoState s = sample();
        write(dir, s);
        RepoState read = RepoStateReader.read(dir, LIMIT);
        assertEquals(s, read);
        // Writing what was read gives byte-identical files.
        Path again = Files.createDirectory(dir.resolve("again"));
        write(again, read);
        assertEquals(Files.readString(dir.resolve("m.txt")), Files.readString(again.resolve("m.txt")));
        for (int slot : read.files().keySet()) {
            assertEquals(Files.readString(dir.resolve(SlotFile.fileName(slot))),
                    Files.readString(again.resolve(SlotFile.fileName(slot))));
        }
    }

    @Test
    void manifestTextAndIndex() throws IOException {
        write(dir, sample());
        assertEquals("""
                #m1
                built 2026-12-07
                source lichess_db_puzzle 2026-12
                rating 500 549 slots 0 1
                rating 550 599 slots 2 3 4000 4000
                theme mateIn2 slots 1000 1001
                notice hello world
                """, Files.readString(dir.resolve("m.txt")));
        assertEquals("#v1\n" + p("0009B", 520).toLine() + "\n" + p("000aY", 500).toLine() + "\n",
                Files.readString(dir.resolve("d/00001.txt")));

        RepoState s = RepoStateReader.read(dir, LIMIT);
        assertEquals(List.of(new Band(500, 549, List.of(0, 1)), new Band(550, 599, List.of(2, 3, 4000))), s.bands());
        assertEquals(Set.of(1000, 1001), s.manifest().reservedSlots());
        Map<String, RepoState.Location> idx = s.index();
        assertEquals(List.of("00008", "0000D", "0009B", "000aY", "000bA", "000cC"), new ArrayList<>(idx.keySet()));
        assertEquals(new RepoState.Location(0, 1, 549), idx.get("0000D"));
        assertEquals(new RepoState.Location(1, 1, 500), idx.get("000aY"));
        assertEquals(2, s.files().get(1).puzzleCount());
        assertEquals(0, s.files().get(4000).puzzleCount());
    }

    @Test
    void handlesCrlfBlankLinesAndMissingFinalNewline() throws IOException {
        Files.writeString(dir.resolve("m.txt"), "#m1\r\n\r\nbuilt  x y \r\nrating 1500 1549 slots 7 7");
        Files.createDirectories(dir.resolve("d"));
        Files.writeString(dir.resolve("d/00007.txt"), "#v1\r\n" + p("abc", 1500).toLine().replace("long middlegame", "") );
        RepoState s = RepoStateReader.read(dir, LIMIT);
        assertEquals("x y", s.manifest().built());
        assertNull(s.manifest().source());
        assertEquals(new RepoState.Location(7, 0, 1500), s.index().get("abc"));
        assertEquals("crushing hangingPiece ", s.files().get(7).lines().getFirst().themes());
    }

    @Test
    void emptyThemesRoundTrip() {
        StoredPuzzle q = new StoredPuzzle("x", "f", "m", 1200, "");
        assertEquals("x;f;m;1200;", q.toLine());
        assertEquals(q, StoredPuzzle.parse(q.toLine()));
    }

    @Test
    void orphanSlotFilesAreReported() throws IOException {
        write(dir, sample());
        Files.writeString(dir.resolve("d/00099.txt"), "#v1\n");
        Files.writeString(dir.resolve("d/01000.txt"), "#v2\nwhatever\n"); // reserved by 'theme', not parsed
        Files.writeString(dir.resolve("d/readme.txt"), "not a slot");
        RepoState s = RepoStateReader.read(dir, LIMIT);
        assertEquals(Set.of(99), s.orphanSlots());
    }

    @Test
    void orphansWithoutManifest() throws IOException {
        Files.createDirectories(dir.resolve("d"));
        Files.writeString(dir.resolve("d/00003.txt"), "#v1\n");
        RepoState s = RepoStateReader.read(dir, LIMIT);
        assertTrue(s.bands().isEmpty());
        assertEquals(Set.of(3), s.orphanSlots());
    }

    private void assertReadFails(String manifest, String expected) throws IOException {
        Files.writeString(dir.resolve("m.txt"), manifest);
        IOException e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains(expected), e.getMessage());
    }

    @Test
    void rejectsBadManifests() throws IOException {
        Files.createDirectories(dir.resolve("d"));
        for (int i = 0; i < 3; i++) Files.writeString(dir.resolve(SlotFile.fileName(i)), "#v1\n");
        assertReadFails("built x\n", "first line must be #m1");
        assertReadFails("", "first line must be #m1");
        assertReadFails("#m1\nrating 500 549 slots 0\n", "pairs");
        assertReadFails("#m1\nrating 500 549 0 0\n", "expected 'rating lo hi slots");
        assertReadFails("#m1\nrating 549 500 slots 0 0\n", "lo > hi");
        assertReadFails("#m1\nrating 500 549 slots 1 0\n", "bad slot range");
        assertReadFails("#m1\nrating 500 549 slots 0 0\nrating 549 600 slots 1 1\n", "overlap");
        assertReadFails("#m1\nrating 500 549 slots 0 1\nrating 550 600 slots 1 2\n", "slot 1 is used twice");
        assertReadFails("#m1\nrating 500 549 slots 0 0\ntheme x slots 0 0\n", "slot 0 is used twice");
        assertReadFails("#m1\nrating 500 549 slots 0 0 39999 40000\n", "slot limit");
        assertReadFails("#m1\nrating 500 549 slots 5 5\n", "d/00005.txt is missing");
        assertReadFails("#m1\nbuilt a\nbuilt b\n", "second 'built'");
        assertReadFails("#m1\nsource\n", "needs a value");
        assertReadFails("#m1\nrating x 549 slots 0 0\n", "not a number: x");
    }

    @Test
    void rejectsBadSlotFiles() throws IOException {
        Files.createDirectories(dir.resolve("d"));
        Files.writeString(dir.resolve("m.txt"), "#m1\nrating 500 549 slots 0 1\n");
        Files.writeString(dir.resolve("d/00001.txt"), "#v1\n");

        Files.writeString(dir.resolve("d/00000.txt"), "#v2\n");
        IOException e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("d/00000.txt: first line must be #v1"), e.getMessage());

        Files.writeString(dir.resolve("d/00000.txt"), "#v1\na;b;c;1500\n");
        e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("d/00000.txt line 2: expected 5"), e.getMessage());

        Files.writeString(dir.resolve("d/00000.txt"), "#v1\na;b;c;high;t\n");
        e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("bad rating"), e.getMessage());

        Files.writeString(dir.resolve("d/00000.txt"), "#v1\n;b;c;1500;t\n");
        e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("must not be empty"), e.getMessage());

        Files.writeString(dir.resolve("d/00000.txt"), "#v1\na;b;c;1500;t\n\nz;b;c;1505;t\n");
        e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("d/00000.txt line 3: blank line"), e.getMessage());

        Files.writeString(dir.resolve("d/00000.txt"), "#v1\na;b;c;1500;t\n\n");
        e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("d/00000.txt line 3: blank line"), e.getMessage());

        Files.writeString(dir.resolve("d/00000.txt"), "#v1\na;b;c;1500;t\n");
        Files.writeString(dir.resolve("d/00001.txt"), "#v1\nz;b;c;1505;t\na;b;c;1510;t\n");
        e = assertThrows(IOException.class, () -> RepoStateReader.read(dir, LIMIT));
        assertTrue(e.getMessage().contains("puzzle a appears twice: d/00000.txt line 2 and d/00001.txt line 3"), e.getMessage());
    }

    @Test
    void manifestFormatMergesConsecutiveSlotsIntoRanges() {
        Manifest m = new Manifest(null, null, List.of(new Band(1500, 1549, List.of(5, 6, 7, 9, 3, 4))), List.of());
        assertEquals("#m1\nrating 1500 1549 slots 5 7 9 9 3 4\n", m.format());
        assertEquals(m, Manifest.parse(m.format(), LIMIT));
        assertEquals(List.of(5, 6, 7, 9, 3, 4), Manifest.parse(m.format(), LIMIT).bands().getFirst().slots());
    }
}
