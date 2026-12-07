package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.StringReader;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PuzzleCsvReaderTest {
    @TempDir
    Path dir;

    static final String HEADER =
            "PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags,DailyDate\n";

    private static Path fixture() throws URISyntaxException {
        return Path.of(PuzzleCsvReaderTest.class.getResource("/puzzles.csv").toURI());
    }

    private static List<Puzzle> readAll(String csv) throws IOException {
        List<Puzzle> out = new ArrayList<>();
        try (PuzzleCsvReader r = new PuzzleCsvReader(new StringReader(csv))) {
            Puzzle p;
            while ((p = r.next()) != null) out.add(p);
        }
        return out;
    }

    @Test
    void readsFixtureAndSkipsBadRows() throws Exception {
        List<Puzzle> puzzles = new ArrayList<>();
        PuzzleCsvReader.Counts counts = PuzzleCsvReader.forEach(fixture(), puzzles::add);

        assertEquals(List.of("00008", "0000D", "0009B", "000aY"), puzzles.stream().map(Puzzle::id).toList());
        assertEquals(new Puzzle("00008", "r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24",
                "f2g3 e6e7 b2b1 b3c1 b1c1 h6c1", 1866, 76, 95, 10675,
                "crushing hangingPiece long middlegame"), puzzles.getFirst());
        // Quoted unused fields with commas and "" escapes don't disturb the row; popularity may be negative.
        Puzzle quoted = puzzles.get(2);
        assertEquals("b6c5 e2g4 h3g4 d1g4", quoted.moves());
        assertEquals(-2, quoted.popularity());
        assertEquals(421, quoted.plays());
        assertEquals("advantage middlegame short", quoted.themes());
        // Empty themes are allowed.
        assertEquals("", puzzles.get(3).themes());

        assertEquals(9, counts.rows());
        assertEquals(5, counts.skipped());
        assertEquals(4, counts.puzzles());
        List<String> samples = counts.skipSamples();
        assertEquals(5, samples.size());
        assertTrue(samples.get(0).startsWith("line 4: Themes contains ';'"), samples.get(0));
        assertTrue(samples.get(1).startsWith("line 6: FEN contains a line break"), samples.get(1));
        assertTrue(samples.get(2).startsWith("line 7: bad number"), samples.get(2));
        assertTrue(samples.get(3).startsWith("line 8: expected at least 8 fields"), samples.get(3));
        assertTrue(samples.get(4).startsWith("line 11: PuzzleId is empty"), samples.get(4));
    }

    @Test
    void noPuzzleFieldContainsSeparatorOrLineBreak() throws Exception {
        PuzzleCsvReader.forEach(fixture(), p -> {
            for (String s : List.of(p.id(), p.fen(), p.moves(), p.themes())) {
                assertFalse(s.contains(";") || s.contains("\n") || s.contains("\r"), s);
            }
        });
    }

    @Test
    void semicolonInIdFenOrMovesIsSkipped() throws IOException {
        String csv = HEADER
                + "a;b,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2,1500,75,96,1000,endgame,,,\n"
                + "x1,8/8/8/8/8/8/8/K6k w - - 0 1;,a1a2,1500,75,96,1000,endgame,,,\n"
                + "x2,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2;h1h2,1500,75,96,1000,endgame,,,\n"
                + "ok,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2,1500,75,96,1000,endgame,,,\n";
        assertEquals(List.of("ok"), readAll(csv).stream().map(Puzzle::id).toList());
    }

    @Test
    void semicolonInUnusedFieldIsFine() throws IOException {
        String csv = HEADER + "ok,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2,1500,75,96,1000,endgame,https://x;y,a;b,\n";
        assertEquals(1, readAll(csv).size());
    }

    @Test
    void crlfLineEndingsAndMissingFinalNewline() throws IOException {
        String csv = HEADER.replace("\n", "\r\n")
                + "a,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2,1500,75,96,1000,endgame,,,\r\n"
                + "b,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2,1600,75,96,1000,mate mateIn1,,,";
        List<Puzzle> ps = readAll(csv);
        assertEquals(2, ps.size());
        assertEquals("endgame", ps.get(0).themes());
        assertEquals("mate mateIn1", ps.get(1).themes());
        assertEquals(1600, ps.get(1).rating());
    }

    @Test
    void quotedCarriageReturnIsSkipped() throws IOException {
        String csv = HEADER
                + "a,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2,1500,75,96,1000,\"end\rgame\",,,\n"
                + "b,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2,1500,75,96,1000,endgame,,,\n";
        assertEquals(List.of("b"), readAll(csv).stream().map(Puzzle::id).toList());
    }

    @Test
    void headerColumnsAreFoundByName() throws IOException {
        String csv = "Themes,Rating,PuzzleId,Extra,Moves,FEN,NbPlays,Popularity,RatingDeviation\n"
                + "fork,1234,abc,zzz,e2e4 e7e5,8/8/8/8/8/8/8/K6k w - - 0 1,500,90,80\n";
        assertEquals(List.of(new Puzzle("abc", "8/8/8/8/8/8/8/K6k w - - 0 1", "e2e4 e7e5", 1234, 80, 90, 500, "fork")),
                readAll(csv));
    }

    @Test
    void byteOrderMarkIsIgnored() throws IOException {
        String csv = "﻿" + HEADER + "a,8/8/8/8/8/8/8/K6k w - - 0 1,a1a2,1500,75,96,1000,endgame,,,\n";
        assertEquals(1, readAll(csv).size());
    }

    @Test
    void missingColumnOrEmptyFileIsAnError() {
        IOException e = assertThrows(IOException.class,
                () -> readAll("PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,Themes\n"));
        assertTrue(e.getMessage().contains("NbPlays"), e.getMessage());
        assertThrows(IOException.class, () -> readAll(""));
    }

    @Test
    void unterminatedQuoteIsAnError() {
        assertThrows(IOException.class, () -> readAll(HEADER + "a,\"8/8/8/8/8/8/8/K6k w - - 0 1,a1a2\n"));
    }

    @Test
    void headerOnlyGivesNoPuzzles() throws IOException {
        Path csv = dir.resolve("h.csv");
        Files.writeString(csv, HEADER);
        PuzzleCsvReader.Counts counts = PuzzleCsvReader.forEach(csv, p -> fail());
        assertEquals(0, counts.rows());
        assertEquals(0, counts.skipped());
    }

    @Test
    void streamIsLazyAndClosesReader() throws Exception {
        try (PuzzleCsvReader r = PuzzleCsvReader.open(fixture());
             Stream<Puzzle> s = r.stream()) {
            assertEquals("00008", s.findFirst().orElseThrow().id());
            assertEquals(1, r.rows()); // only the first row was read
        }
        try (Stream<Puzzle> s = PuzzleCsvReader.open(fixture()).stream()) {
            assertEquals(4, s.count());
        }
    }
}
