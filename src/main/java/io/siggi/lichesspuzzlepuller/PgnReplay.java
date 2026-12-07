package io.siggi.lichesspuzzlepuller;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Replays a game's SAN movetext from the start position (PLAN.md §3 Daily mode, §9 step A21), and turns a Lichess
 * {@code /api/puzzle/daily} game + puzzle into the CSV's {@code FEN} and {@code Moves}.
 */
public final class PgnReplay {
    private PgnReplay() {
    }

    /**
     * The replayed game: {@code positions.get(i)} is the position before {@code moves.get(i)}, and the last
     * position is the one after the last move, so there is one more position than moves.
     */
    public record Game(List<ChessPosition> positions, List<ChessMove> moves) {
        public Game {
            positions = List.copyOf(positions);
            moves = List.copyOf(moves);
        }

        public ChessPosition finalPosition() {
            return positions.getLast();
        }
    }

    /** A puzzle's start in the CSV's form: the FEN before the setup move, and the UCI moves (setup move first). */
    public record PuzzleStart(String fen, String moves) {
    }

    /**
     * Replays SAN movetext from the standard start position. Accepts Lichess's bare form ({@code e4 e5 Nf3 …}) as well
     * as move numbers ({@code 1.} / {@code 1...} / {@code 1.e4}), {@code {comments}}, {@code $n} NAGs, a result token
     * and tag-pair lines. Variations in parentheses aren't supported. Throws {@link IllegalArgumentException} on an
     * illegal, ambiguous or malformed move, naming its ply.
     */
    public static Game replay(String pgn) {
        ChessPosition pos = ChessPosition.start();
        List<ChessPosition> positions = new ArrayList<>();
        List<ChessMove> moves = new ArrayList<>();
        positions.add(pos);
        for (String san : sanTokens(pgn)) {
            ChessMove m;
            try {
                m = pos.parseSan(san);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("ply " + (moves.size() + 1) + ": " + e.getMessage(), e);
            }
            pos = pos.play(m);
            moves.add(m);
            positions.add(pos);
        }
        return new Game(positions, moves);
    }

    /** The SAN move tokens of the movetext, in order. */
    static List<String> sanTokens(String pgn) {
        StringBuilder text = new StringBuilder();
        for (String line : pgn.split("\r?\n")) {
            if (!line.stripLeading().startsWith("[")) text.append(line).append(' ');
        }
        String s = text.toString().replaceAll("\\{[^}]*}", " ");
        if (s.indexOf('(') >= 0 || s.indexOf(')') >= 0) {
            throw new IllegalArgumentException("PGN variations aren't supported");
        }
        List<String> tokens = new ArrayList<>();
        for (String t : s.trim().split("\\s+")) {
            t = t.replaceFirst("^\\d+\\.+", "");
            if (t.isEmpty() || t.startsWith("$")) continue;
            if (t.equals("1-0") || t.equals("0-1") || t.equals("1/2-1/2") || t.equals("*")) continue;
            tokens.add(t);
        }
        return tokens;
    }

    /**
     * Builds the CSV's {@code FEN} and {@code Moves} for a puzzle from its game (PLAN.md §3 Daily mode): the FEN is the
     * position before the game's last move, and the moves are that last move followed by the solution.
     *
     * @param pgn       the game's SAN movetext, up to and including the puzzle's setup move
     * @param lastMove  the API's {@code lastMove} (UCI); the game's last move must equal it, or {@code null} to skip
     * @param solution  the solution's UCI moves; each must be legal in turn
     * @param apiFen    the API's {@code fen} (the position after the last move); the replayed position must equal it in
     *                  placement, side to move, castling and en passant, or {@code null} to skip
     * @throws IllegalArgumentException if anything doesn't replay or match
     */
    public static PuzzleStart puzzleStart(String pgn, String lastMove, List<String> solution, String apiFen) {
        Objects.requireNonNull(solution, "solution");
        Game game = replay(pgn);
        if (game.moves().isEmpty()) {
            throw new IllegalArgumentException("the game has no moves");
        }
        int last = game.moves().size() - 1;
        ChessMove setup = game.moves().get(last);
        if (lastMove != null && !setup.uci().equals(lastMove)) {
            throw new IllegalArgumentException("the game's last move is " + setup.uci() + ", not lastMove " + lastMove);
        }
        ChessPosition after = game.finalPosition();
        if (apiFen != null && !ChessPosition.samePosition(after.toFen(), apiFen)) {
            throw new IllegalArgumentException("replayed position " + after.fenWithoutCounters()
                    + " doesn't match the API's fen " + apiFen);
        }
        StringBuilder moves = new StringBuilder(setup.uci());
        ChessPosition pos = after;
        for (String uci : solution) {
            try {
                pos = pos.play(pos.parseUci(uci));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("solution: " + e.getMessage(), e);
            }
            moves.append(' ').append(uci);
        }
        if (solution.isEmpty()) {
            throw new IllegalArgumentException("the solution is empty");
        }
        return new PuzzleStart(game.positions().get(last).toFen(), moves.toString());
    }
}
