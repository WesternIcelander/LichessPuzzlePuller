package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** PGN replay and the chess rules behind it (PLAN.md §9 step A21). */
class PgnReplayTest {

    // --- the saved /api/puzzle/daily response ---

    static String fixture() throws IOException {
        try (InputStream in = PgnReplayTest.class.getResourceAsStream("/puzzle-daily-V2uuI.json")) {
            assertNotNull(in, "fixture missing");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** A string field from the fixture (each key used here occurs once). Not a JSON parser; A22 brings one. */
    static String field(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\":\"([^\"]*)\"").matcher(json);
        assertTrue(m.find(), key);
        return m.group(1);
    }

    static List<String> solution(String json) {
        Matcher m = Pattern.compile("\"solution\":\\[([^]]*)]").matcher(json);
        assertTrue(m.find());
        List<String> moves = new ArrayList<>();
        for (String s : m.group(1).split(",")) moves.add(s.replace("\"", "").trim());
        return moves;
    }

    @Test
    void dailyFixtureMatchesCsvRow() throws IOException {
        String json = fixture();
        PgnReplay.PuzzleStart start = PgnReplay.puzzleStart(field(json, "pgn"), field(json, "lastMove"),
                solution(json), field(json, "fen"));
        assertEquals("r3Rr1k/ppp2Ppp/5b2/3b4/2B5/8/PPP3PP/4R1K1 b - - 1 19", start.fen());
        assertEquals("d5c4 e8a8 f8a8 e1e8 a8e8 f7e8q", start.moves());
        assertTrue(json.contains("\"id\":\"V2uuI\""));
    }

    @Test
    void dailyFixtureSelfChecks() throws IOException {
        String json = fixture();
        String pgn = field(json, "pgn");
        List<String> solution = solution(json);
        String wrongLast = "c4d5";
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.puzzleStart(pgn, wrongLast, solution, null));
        String wrongFen = "r3Rr1k/ppp2Ppp/5b2/8/2b5/8/PPP3PP/4R1K1 b - - 0 1"; // wrong side to move
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.puzzleStart(pgn, null, solution, wrongFen));
        assertThrows(IllegalArgumentException.class,
                () -> PgnReplay.puzzleStart(pgn, null, List.of("e8a8", "f8a7"), null));
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.puzzleStart(pgn, null, List.of(), null));
        // one ply short: the position no longer matches
        String shorter = pgn.substring(0, pgn.lastIndexOf(' '));
        assertThrows(IllegalArgumentException.class,
                () -> PgnReplay.puzzleStart(shorter, null, solution, field(json, "fen")));
    }

    // --- move generation (perft counts from the Chess Programming Wiki) ---

    static long perft(ChessPosition pos, int depth) {
        if (depth == 0) return 1;
        List<ChessMove> moves = pos.legalMoves();
        if (depth == 1) return moves.size();
        long n = 0;
        for (ChessMove m : moves) n += perft(pos.play(m), depth - 1);
        return n;
    }

    @Test
    void perftStart() {
        ChessPosition p = ChessPosition.start();
        assertEquals(20, perft(p, 1));
        assertEquals(400, perft(p, 2));
        assertEquals(8902, perft(p, 3));
        assertEquals(197281, perft(p, 4));
    }

    @Test
    void perftKiwipete() {
        ChessPosition p = ChessPosition.fromFen("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1");
        assertEquals(48, perft(p, 1));
        assertEquals(2039, perft(p, 2));
        assertEquals(97862, perft(p, 3));
    }

    @Test
    void perftEnPassantAndPins() {
        ChessPosition p = ChessPosition.fromFen("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1");
        assertEquals(14, perft(p, 1));
        assertEquals(191, perft(p, 2));
        assertEquals(2812, perft(p, 3));
        assertEquals(43238, perft(p, 4));
    }

    @Test
    void perftPromotionsAndCastling() {
        ChessPosition p4 = ChessPosition.fromFen("r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1");
        assertEquals(6, perft(p4, 1));
        assertEquals(264, perft(p4, 2));
        assertEquals(9467, perft(p4, 3));
        ChessPosition p5 = ChessPosition.fromFen("rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8");
        assertEquals(44, perft(p5, 1));
        assertEquals(1486, perft(p5, 2));
        assertEquals(62379, perft(p5, 3));
    }

    // --- FEN ---

    @Test
    void fenRoundTripAndValidation() {
        assertEquals(ChessPosition.START_FEN, ChessPosition.start().toFen());
        String kiwi = "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1";
        assertEquals(kiwi, ChessPosition.fromFen(kiwi).toFen());
        assertEquals("4k3/8/8/8/8/8/8/4K3 w - - 0 1", ChessPosition.fromFen("4k3/8/8/8/8/8/8/4K3 w - -").toFen());
        for (String bad : List.of("", "8/8/8/8/8/8/8/8 w - - 0 1", "4k3/8/8/8/8/8/8/4K3 x - - 0 1",
                "4k3/8/8/8/8/8/8/4K2 w - - 0 1", "4k3/8/8/8/8/8/8/4K4 w - - 0 1", "4k3/8/8/8/8/8/8/4K3 w KX - 0 1",
                "4k3/8/8/8/8/8/8/4K3 w - e4 0 1", "4k3/8/8/8/8/8/8/4K3 w - - a 1", "P3k3/8/8/8/8/8/8/4K3 w - - 0 1",
                "4k3/8/8/8/8/8/8/4K3/8 w - - 0 1", "4k3/8/8/8/8/8/8/4KK2 w - - 0 1")) {
            assertThrows(IllegalArgumentException.class, () -> ChessPosition.fromFen(bad), bad);
        }
    }

    @Test
    void enPassantFieldOnlyWhenCaptureIsLegal() {
        // after 1.e4 no black pawn can take: Lichess writes "-"
        assertEquals("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1",
                PgnReplay.replay("e4").finalPosition().toFen());
        PgnReplay.Game g = PgnReplay.replay("e4 Nf6 e5 d5");
        assertEquals("rnbqkb1r/ppp1pppp/5n2/3pP3/8/8/PPPP1PPP/RNBQKBNR w KQkq d6 0 3", g.finalPosition().toFen());
        assertEquals("rnbqkb1r/ppp1pppp/3P1n2/8/8/8/PPPP1PPP/RNBQKBNR b KQkq - 0 3",
                PgnReplay.replay("e4 Nf6 e5 d5 exd6").finalPosition().toFen());
        // the capture would expose the king along the rank: not legal, so no field
        ChessPosition pinned = ChessPosition.fromFen("8/8/8/K2pP2r/8/8/8/7k w - d6 0 1");
        assertEquals("8/8/8/K2pP2r/8/8/8/7k w - - 0 1", pinned.toFen());
        assertFalse(pinned.legalMoves().stream().anyMatch(m -> m.uci().equals("e5d6")));
        assertThrows(IllegalArgumentException.class, () -> pinned.parseSan("exd6"));
        // an en passant field with no pawn that could have just double-pushed is ignored
        assertEquals("4k3/8/8/8/8/8/8/4K3 w - - 0 1", ChessPosition.fromFen("4k3/8/8/8/8/8/8/4K3 w - d6 0 1").toFen());
        assertTrue(ChessPosition.samePosition("8/8/8/K2pP2r/8/8/8/7k w - d6 0 1", "8/8/8/K2pP2r/8/8/8/7k w - - 5 9"));
    }

    // --- SAN ---

    @Test
    void castlingBothSides() {
        assertEquals("r1bqk2r/pppp1ppp/2n2n2/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQ1RK1 w kq - 6 5",
                PgnReplay.replay("e4 e5 Nf3 Nc6 Bc4 Bc5 O-O Nf6").finalPosition().toFen());
        PgnReplay.Game q = PgnReplay.replay("d4 d5 Nc3 Nc6 Bf4 Bf5 Qd2 Qd7 O-O-O 0-0-0");
        assertEquals("2kr1bnr/pppqpppp/2n5/3p1b2/3P1B2/2N5/PPPQPPPP/2KR1BNR w - - 8 6", q.finalPosition().toFen());
        assertEquals("e1c1", q.moves().get(8).uci());
        assertEquals("e8c8", q.moves().get(9).uci());
        // through an attacked square, and with the king or rook moved
        assertThrows(IllegalArgumentException.class,
                () -> ChessPosition.fromFen("4k3/8/8/8/8/8/5r2/4K2R w K - 0 1").parseSan("O-O"));
        assertThrows(IllegalArgumentException.class,
                () -> PgnReplay.replay("e4 e5 Nf3 Nc6 Bc4 Bc5 Ke2 Nf6 Ke1 d6 O-O"));
        assertThrows(IllegalArgumentException.class,
                () -> PgnReplay.replay("e4 e5 Nf3 Nc6 Bc4 Bc5 Rg1 Nf6 Rh1 d6 O-O"));
        // castling is never written as a king move
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.replay("e4 e5 Nf3 Nc6 Bc4 Bc5 Kg1"));
    }

    @Test
    void capturingARookRemovesItsCastlingRight() {
        ChessPosition p = ChessPosition.fromFen("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1");
        assertEquals("R3k2r/8/8/8/8/8/8/4K2R b Kk - 0 1", p.play(p.parseSan("Rxa8+")).toFen());
    }

    @Test
    void promotion() {
        ChessPosition p = ChessPosition.fromFen("1n2k3/P7/8/8/8/8/8/4K3 w - - 0 1");
        ChessPosition q = p.play(p.parseSan("axb8=Q+"));
        assertEquals("1Q2k3/8/8/8/8/8/8/4K3 b - - 0 1", q.toFen());
        assertTrue(q.inCheck());
        assertEquals("a7b8q", p.parseSan("axb8Q").uci());
        assertEquals("a7a8n", p.parseSan("a8=N").uci());
        assertEquals("a7b8r", p.parseUci("a7b8r").uci());
        assertThrows(IllegalArgumentException.class, () -> p.parseSan("axb8")); // promotion piece missing
        assertThrows(IllegalArgumentException.class, () -> p.parseSan("a8=K"));
        assertThrows(IllegalArgumentException.class, () -> p.parseUci("a7a8"));
        ChessPosition black = ChessPosition.fromFen("4k3/8/8/8/8/8/p7/4K3 b - - 0 1");
        assertEquals("4k3/8/8/8/8/8/8/n3K3 w - - 0 2", black.play(black.parseSan("a1=N")).toFen());
    }

    @Test
    void disambiguation() {
        ChessPosition knights = ChessPosition.fromFen("4k3/8/8/8/8/5N2/8/1N2K3 w - - 0 1");
        assertThrows(IllegalArgumentException.class, () -> knights.parseSan("Nd2"));
        assertEquals("b1d2", knights.parseSan("Nbd2").uci());
        assertEquals("f3d2", knights.parseSan("Nfd2").uci());
        ChessPosition rooks = ChessPosition.fromFen("4k3/8/8/R7/8/8/8/R3K3 w - - 0 1");
        assertThrows(IllegalArgumentException.class, () -> rooks.parseSan("Ra3"));
        assertEquals("a1a3", rooks.parseSan("R1a3").uci());
        assertEquals("a5a3", rooks.parseSan("R5a3").uci());
        ChessPosition queens = ChessPosition.fromFen("4k3/8/8/8/8/Q7/8/Q1Q1K3 w - - 0 1");
        assertThrows(IllegalArgumentException.class, () -> queens.parseSan("Qab2"));
        assertThrows(IllegalArgumentException.class, () -> queens.parseSan("Q1b2"));
        assertEquals("a1b2", queens.parseSan("Qa1b2").uci());
        assertEquals("a1b2", queens.parseSan("Qa1xb2").uci());
        // a pinned knight doesn't count, so the bare SAN is unique
        ChessPosition pinned = ChessPosition.fromFen("4k3/8/8/8/1b6/6N1/3N4/4K3 w - - 0 1");
        assertEquals("g3e4", pinned.parseSan("Ne4").uci());
    }

    @Test
    void checkAndMateSuffixesAndMovetextNoise() {
        PgnReplay.Game g = PgnReplay.replay("f3 e5 g4 Qh4#");
        assertTrue(g.finalPosition().inCheck());
        assertTrue(g.finalPosition().legalMoves().isEmpty());
        PgnReplay.Game n = PgnReplay.replay("[Event \"x\"]\n\n1. e4 {best by test} e5 2.Nf3 $1 Nc6!? 3... 1-0");
        assertEquals(List.of("e2e4", "e7e5", "g1f3", "b8c6"), n.moves().stream().map(ChessMove::uci).toList());
        assertEquals(5, n.positions().size());
        assertEquals(ChessPosition.START_FEN, PgnReplay.replay("").finalPosition().toFen());
    }

    @Test
    void badMovesAreRejectedWithTheirPly() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> PgnReplay.replay("e4 e5 Ke3"));
        assertTrue(e.getMessage().startsWith("ply 3:"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.replay("e5"));
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.replay("e4 zz"));
        assertThrows(IllegalArgumentException.class, () -> PgnReplay.replay("e4 (d4) e5"));
        // moving a pinned piece
        assertThrows(IllegalArgumentException.class,
                () -> ChessPosition.fromFen("4k3/8/8/8/1b6/5N2/3N4/4K3 w - - 0 1").parseSan("Nb3"));
    }
}
