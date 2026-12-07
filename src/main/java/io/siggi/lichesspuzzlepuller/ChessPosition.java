package io.siggi.lichesspuzzlepuller;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An immutable standard-chess position with legal move generation, FEN in/out, and SAN/UCI move parsing
 * (PLAN.md §9 step A21). Just enough to replay a Lichess game's PGN for daily mode; no engine, no variants.
 *
 * <p>FEN output follows Lichess's convention (checked against every puzzle FEN in the Lichess CSV): the en passant
 * field names the target square only when a legal en passant capture exists, otherwise {@code -}.
 */
public final class ChessPosition {
    public static final String START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

    private static final int WK = 1, WQ = 2, BK = 4, BQ = 8;
    private static final int[][] KNIGHT = {{1, 2}, {2, 1}, {2, -1}, {1, -2}, {-1, -2}, {-2, -1}, {-2, 1}, {-1, 2}};
    private static final int[][] KING = {{1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}, {1, -1}};
    private static final int[][] ROOK_DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] BISHOP_DIRS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final Pattern SAN = Pattern.compile("([KQRBN])?([a-h])?([1-8])?x?([a-h][1-8])(?:=?([QRBN]))?");

    /** {@code a1 = 0 … h8 = 63}; uppercase white, lowercase black, {@code 0} empty. */
    private final char[] board;
    private final boolean whiteToMove;
    private final int castling;
    /** The square a pawn just skipped with a double push, or -1 (stored even when no capture is possible). */
    private final int epSquare;
    private final int halfmoveClock;
    private final int fullmoveNumber;
    private List<ChessMove> legalMoves;

    private ChessPosition(char[] board, boolean whiteToMove, int castling, int epSquare, int halfmoveClock,
                          int fullmoveNumber) {
        this.board = board;
        this.whiteToMove = whiteToMove;
        this.castling = castling;
        this.epSquare = epSquare;
        this.halfmoveClock = halfmoveClock;
        this.fullmoveNumber = fullmoveNumber;
    }

    public static ChessPosition start() {
        return fromFen(START_FEN);
    }

    /**
     * Parses a FEN. The halfmove clock and fullmove number may be left out (they default to {@code 0 1}). Requires
     * exactly one king per side and no pawns on the first or last rank.
     */
    public static ChessPosition fromFen(String fen) {
        String[] f = fen.trim().split(" +");
        if (f.length != 4 && f.length != 6) {
            throw new IllegalArgumentException("FEN needs 4 or 6 fields: " + fen);
        }
        char[] board = new char[64];
        String[] ranks = f[0].split("/", -1);
        if (ranks.length != 8) {
            throw new IllegalArgumentException("FEN needs 8 ranks: " + fen);
        }
        int whiteKings = 0, blackKings = 0;
        for (int i = 0; i < 8; i++) {
            int rank = 7 - i, file = 0;
            for (char c : ranks[i].toCharArray()) {
                if (c >= '1' && c <= '8') {
                    file += c - '0';
                } else if ("PNBRQKpnbrqk".indexOf(c) >= 0) {
                    if (file > 7) {
                        throw new IllegalArgumentException("FEN rank too long: " + fen);
                    }
                    if ((c == 'P' || c == 'p') && (rank == 0 || rank == 7)) {
                        throw new IllegalArgumentException("pawn on the first or last rank: " + fen);
                    }
                    if (c == 'K') whiteKings++;
                    if (c == 'k') blackKings++;
                    board[rank * 8 + file++] = c;
                } else {
                    throw new IllegalArgumentException("bad FEN character '" + c + "': " + fen);
                }
            }
            if (file != 8) {
                throw new IllegalArgumentException("FEN rank " + (rank + 1) + " doesn't have 8 squares: " + fen);
            }
        }
        if (whiteKings != 1 || blackKings != 1) {
            throw new IllegalArgumentException("FEN needs exactly one king per side: " + fen);
        }
        boolean white = switch (f[1]) {
            case "w" -> true;
            case "b" -> false;
            default -> throw new IllegalArgumentException("bad side to move: " + fen);
        };
        int castling = 0;
        if (!f[2].equals("-")) {
            for (char c : f[2].toCharArray()) {
                int bit = switch (c) {
                    case 'K' -> WK;
                    case 'Q' -> WQ;
                    case 'k' -> BK;
                    case 'q' -> BQ;
                    default -> throw new IllegalArgumentException("bad castling field: " + fen);
                };
                if ((castling & bit) != 0) {
                    throw new IllegalArgumentException("bad castling field: " + fen);
                }
                castling |= bit;
            }
        }
        int ep = -1;
        if (!f[3].equals("-")) {
            ep = ChessMove.parseSquare(f[3]);
            if (ep / 8 != (white ? 5 : 2)) {
                throw new IllegalArgumentException("bad en passant square: " + fen);
            }
            int pawnSquare = ep + (white ? -8 : 8), originSquare = ep + (white ? 8 : -8);
            if (board[ep] != 0 || board[originSquare] != 0 || board[pawnSquare] != (white ? 'p' : 'P')) {
                ep = -1; // no pawn can have just double-pushed past it: ignore the field
            }
        }
        int halfmove = 0, fullmove = 1;
        if (f.length == 6) {
            try {
                halfmove = Integer.parseInt(f[4]);
                fullmove = Integer.parseInt(f[5]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bad move counters: " + fen);
            }
            if (halfmove < 0 || fullmove < 1) {
                throw new IllegalArgumentException("bad move counters: " + fen);
            }
        }
        return new ChessPosition(board, white, castling, ep, halfmove, fullmove);
    }

    /** The full six-field FEN. */
    public String toFen() {
        return fenWithoutCounters() + ' ' + halfmoveClock + ' ' + fullmoveNumber;
    }

    /** The first four FEN fields: placement, side to move, castling, en passant (Lichess's convention). */
    public String fenWithoutCounters() {
        StringBuilder sb = new StringBuilder();
        for (int rank = 7; rank >= 0; rank--) {
            int empty = 0;
            for (int file = 0; file < 8; file++) {
                char c = board[rank * 8 + file];
                if (c == 0) {
                    empty++;
                } else {
                    if (empty > 0) sb.append(empty);
                    empty = 0;
                    sb.append(c);
                }
            }
            if (empty > 0) sb.append(empty);
            if (rank > 0) sb.append('/');
        }
        sb.append(whiteToMove ? " w " : " b ");
        if (castling == 0) {
            sb.append('-');
        } else {
            if ((castling & WK) != 0) sb.append('K');
            if ((castling & WQ) != 0) sb.append('Q');
            if ((castling & BK) != 0) sb.append('k');
            if ((castling & BQ) != 0) sb.append('q');
        }
        sb.append(' ');
        boolean epCapture = false;
        if (epSquare >= 0) {
            for (ChessMove m : legalMoves()) {
                if (m.to() == epSquare && Character.toUpperCase(board[m.from()]) == 'P') {
                    epCapture = true;
                    break;
                }
            }
        }
        sb.append(epCapture ? ChessMove.squareName(epSquare) : "-");
        return sb.toString();
    }

    /**
     * Whether two FENs describe the same position for repetition purposes: placement, side to move, castling and en
     * passant, ignoring the move counters. Both are normalized through this class, so a FEN that names an en
     * passant square with no capture possible still matches one that writes {@code -}.
     */
    public static boolean samePosition(String fenA, String fenB) {
        return fromFen(fenA).fenWithoutCounters().equals(fromFen(fenB).fenWithoutCounters());
    }

    public boolean whiteToMove() {
        return whiteToMove;
    }

    /** The piece on a square (uppercase white, lowercase black), or {@code 0}. */
    public char pieceAt(int square) {
        return board[square];
    }

    public boolean inCheck() {
        return isAttacked(kingSquare(whiteToMove), !whiteToMove);
    }

    /** Every legal move, in a fixed order (by from square, then generation order). */
    public List<ChessMove> legalMoves() {
        if (legalMoves == null) {
            List<ChessMove> legal = new ArrayList<>();
            for (ChessMove m : pseudoLegalMoves()) {
                ChessPosition next = playUnchecked(m);
                if (!next.isAttacked(next.kingSquare(whiteToMove), !whiteToMove)) {
                    legal.add(m);
                }
            }
            legalMoves = List.copyOf(legal);
        }
        return legalMoves;
    }

    /** Plays a legal move; throws if it isn't one. */
    public ChessPosition play(ChessMove move) {
        if (!legalMoves().contains(move)) {
            throw new IllegalArgumentException("illegal move " + move.uci() + " in " + toFen());
        }
        return playUnchecked(move);
    }

    /** Parses a UCI move ({@code e2e4}, {@code e7e8q}, castling as {@code e1g1}) and checks it's legal here. */
    public ChessMove parseUci(String uci) {
        if (uci.length() != 4 && uci.length() != 5) {
            throw new IllegalArgumentException("bad UCI move: " + uci);
        }
        ChessMove m = new ChessMove(ChessMove.parseSquare(uci.substring(0, 2)),
                ChessMove.parseSquare(uci.substring(2, 4)), uci.length() == 5 ? uci.charAt(4) : 0);
        if (!legalMoves().contains(m)) {
            throw new IllegalArgumentException("illegal move " + uci + " in " + toFen());
        }
        return m;
    }

    /**
     * Parses a SAN move ({@code e4}, {@code Nbd7}, {@code R1e2}, {@code Qh4xe1}, {@code exd6}, {@code bxa8=Q+},
     * {@code O-O-O#}) against the legal moves here. Check and mate suffixes and annotations ({@code + # ! ?}) are
     * ignored; {@code 0-0} and a promotion without {@code =} are accepted too. Exactly one legal move must match,
     * otherwise it throws (illegal, ambiguous or malformed).
     */
    public ChessMove parseSan(String san) {
        String s = san;
        int end = s.length();
        while (end > 0 && "+#!?".indexOf(s.charAt(end - 1)) >= 0) end--;
        s = s.substring(0, end);
        if (s.equals("O-O") || s.equals("0-0") || s.equals("O-O-O") || s.equals("0-0-0")) {
            int from = whiteToMove ? 4 : 60;
            int to = from + (s.length() == 3 ? 2 : -2);
            ChessMove m = new ChessMove(from, to, (char) 0);
            if (Character.toUpperCase(board[from]) != 'K' || !legalMoves().contains(m)) {
                throw new IllegalArgumentException("illegal move " + san + " in " + toFen());
            }
            return m;
        }
        Matcher mt = SAN.matcher(s);
        if (!mt.matches()) {
            throw new IllegalArgumentException("bad SAN move: " + san);
        }
        char piece = mt.group(1) == null ? 'P' : mt.group(1).charAt(0);
        int fromFile = mt.group(2) == null ? -1 : mt.group(2).charAt(0) - 'a';
        int fromRank = mt.group(3) == null ? -1 : mt.group(3).charAt(0) - '1';
        int to = ChessMove.parseSquare(mt.group(4));
        char promotion = mt.group(5) == null ? 0 : Character.toLowerCase(mt.group(5).charAt(0));
        if (promotion != 0 && piece != 'P') {
            throw new IllegalArgumentException("bad SAN move: " + san);
        }
        ChessMove found = null;
        for (ChessMove m : legalMoves()) {
            char p = Character.toUpperCase(board[m.from()]);
            if (p != piece || m.to() != to || m.promotion() != promotion) continue;
            if (p == 'K' && Math.abs(m.to() - m.from()) == 2) continue; // castling is only written as O-O
            if (fromFile >= 0 && m.from() % 8 != fromFile) continue;
            if (fromRank >= 0 && m.from() / 8 != fromRank) continue;
            if (found != null) {
                throw new IllegalArgumentException("ambiguous move " + san + " in " + toFen());
            }
            found = m;
        }
        if (found == null) {
            throw new IllegalArgumentException("illegal move " + san + " in " + toFen());
        }
        return found;
    }

    private int kingSquare(boolean white) {
        char k = white ? 'K' : 'k';
        for (int i = 0; i < 64; i++) {
            if (board[i] == k) return i;
        }
        throw new IllegalStateException("no king");
    }

    private static boolean isWhite(char c) {
        return c >= 'A' && c <= 'Z';
    }

    private char at(int file, int rank) {
        return file < 0 || file > 7 || rank < 0 || rank > 7 ? 1 : board[rank * 8 + file];
    }

    /** Whether {@code square} is attacked by a piece of the given side. */
    boolean isAttacked(int square, boolean byWhite) {
        int f = square % 8, r = square / 8;
        int pawnRank = byWhite ? r - 1 : r + 1;
        char pawn = byWhite ? 'P' : 'p';
        if (at(f - 1, pawnRank) == pawn || at(f + 1, pawnRank) == pawn) return true;
        char knight = byWhite ? 'N' : 'n', king = byWhite ? 'K' : 'k';
        for (int[] d : KNIGHT) {
            if (at(f + d[0], r + d[1]) == knight) return true;
        }
        for (int[] d : KING) {
            if (at(f + d[0], r + d[1]) == king) return true;
        }
        if (slidingAttack(f, r, ROOK_DIRS, byWhite ? 'R' : 'r', byWhite ? 'Q' : 'q')) return true;
        return slidingAttack(f, r, BISHOP_DIRS, byWhite ? 'B' : 'b', byWhite ? 'Q' : 'q');
    }

    private boolean slidingAttack(int f, int r, int[][] dirs, char slider, char queen) {
        for (int[] d : dirs) {
            int ff = f + d[0], rr = r + d[1];
            while (true) {
                char c = at(ff, rr);
                if (c == 0) {
                    ff += d[0];
                    rr += d[1];
                    continue;
                }
                if (c == slider || c == queen) return true;
                break;
            }
        }
        return false;
    }

    private List<ChessMove> pseudoLegalMoves() {
        List<ChessMove> moves = new ArrayList<>();
        for (int sq = 0; sq < 64; sq++) {
            char c = board[sq];
            if (c == 0 || isWhite(c) != whiteToMove) continue;
            int f = sq % 8, r = sq / 8;
            switch (Character.toUpperCase(c)) {
                case 'P' -> pawnMoves(sq, f, r, moves);
                case 'N' -> stepMoves(sq, f, r, KNIGHT, moves);
                case 'K' -> {
                    stepMoves(sq, f, r, KING, moves);
                    castlingMoves(moves);
                }
                case 'B' -> slideMoves(sq, f, r, BISHOP_DIRS, moves);
                case 'R' -> slideMoves(sq, f, r, ROOK_DIRS, moves);
                case 'Q' -> {
                    slideMoves(sq, f, r, ROOK_DIRS, moves);
                    slideMoves(sq, f, r, BISHOP_DIRS, moves);
                }
                default -> throw new IllegalStateException();
            }
        }
        return moves;
    }

    private boolean isEnemy(char c) {
        return c > 1 && isWhite(c) != whiteToMove;
    }

    private void pawnMoves(int sq, int f, int r, List<ChessMove> moves) {
        int dir = whiteToMove ? 1 : -1;
        int startRank = whiteToMove ? 1 : 6;
        if (at(f, r + dir) == 0) {
            addPawnMove(sq, sq + 8 * dir, moves);
            if (r == startRank && at(f, r + 2 * dir) == 0) {
                moves.add(new ChessMove(sq, sq + 16 * dir, (char) 0));
            }
        }
        for (int df = -1; df <= 1; df += 2) {
            char c = at(f + df, r + dir);
            if (c == 1) continue;
            int to = (r + dir) * 8 + f + df;
            if (isEnemy(c) || (c == 0 && to == epSquare)) {
                addPawnMove(sq, to, moves);
            }
        }
    }

    private static void addPawnMove(int from, int to, List<ChessMove> moves) {
        if (to / 8 == 0 || to / 8 == 7) {
            for (char p : new char[]{'q', 'r', 'b', 'n'}) moves.add(new ChessMove(from, to, p));
        } else {
            moves.add(new ChessMove(from, to, (char) 0));
        }
    }

    private void stepMoves(int sq, int f, int r, int[][] steps, List<ChessMove> moves) {
        for (int[] d : steps) {
            char c = at(f + d[0], r + d[1]);
            if (c == 0 || isEnemy(c)) moves.add(new ChessMove(sq, (r + d[1]) * 8 + f + d[0], (char) 0));
        }
    }

    private void slideMoves(int sq, int f, int r, int[][] dirs, List<ChessMove> moves) {
        for (int[] d : dirs) {
            int ff = f + d[0], rr = r + d[1];
            while (true) {
                char c = at(ff, rr);
                if (c == 1) break;
                if (c == 0 || isEnemy(c)) moves.add(new ChessMove(sq, rr * 8 + ff, (char) 0));
                if (c != 0) break;
                ff += d[0];
                rr += d[1];
            }
        }
    }

    private void castlingMoves(List<ChessMove> moves) {
        int base = whiteToMove ? 0 : 56;
        char king = whiteToMove ? 'K' : 'k', rook = whiteToMove ? 'R' : 'r';
        int kingSide = whiteToMove ? WK : BK, queenSide = whiteToMove ? WQ : BQ;
        if (board[base + 4] != king || (castling & (kingSide | queenSide)) == 0) return;
        boolean enemy = !whiteToMove;
        if ((castling & kingSide) != 0 && board[base + 7] == rook && board[base + 5] == 0 && board[base + 6] == 0
                && !isAttacked(base + 4, enemy) && !isAttacked(base + 5, enemy) && !isAttacked(base + 6, enemy)) {
            moves.add(new ChessMove(base + 4, base + 6, (char) 0));
        }
        if ((castling & queenSide) != 0 && board[base] == rook && board[base + 1] == 0 && board[base + 2] == 0
                && board[base + 3] == 0
                && !isAttacked(base + 4, enemy) && !isAttacked(base + 3, enemy) && !isAttacked(base + 2, enemy)) {
            moves.add(new ChessMove(base + 4, base + 2, (char) 0));
        }
    }

    private static int castlingMask(int square) {
        return switch (square) {
            case 0 -> WQ;
            case 4 -> WK | WQ;
            case 7 -> WK;
            case 56 -> BQ;
            case 60 -> BK | BQ;
            case 63 -> BK;
            default -> 0;
        };
    }

    private ChessPosition playUnchecked(ChessMove m) {
        char[] b = Arrays.copyOf(board, 64);
        char piece = b[m.from()];
        char type = Character.toUpperCase(piece);
        boolean capture = b[m.to()] != 0;
        if (type == 'P' && m.to() == epSquare && b[m.to()] == 0 && m.from() % 8 != m.to() % 8) {
            b[m.to() + (whiteToMove ? -8 : 8)] = 0;
            capture = true;
        }
        if (type == 'K' && Math.abs(m.to() - m.from()) == 2) {
            int base = m.from() - 4;
            if (m.to() > m.from()) {
                b[base + 5] = b[base + 7];
                b[base + 7] = 0;
            } else {
                b[base + 3] = b[base];
                b[base] = 0;
            }
        }
        b[m.from()] = 0;
        b[m.to()] = m.promotion() == 0 ? piece
                : whiteToMove ? Character.toUpperCase(m.promotion()) : m.promotion();
        int newCastling = castling & ~castlingMask(m.from()) & ~castlingMask(m.to());
        int newEp = type == 'P' && Math.abs(m.to() - m.from()) == 16 ? (m.from() + m.to()) / 2 : -1;
        int halfmove = type == 'P' || capture ? 0 : halfmoveClock + 1;
        int fullmove = whiteToMove ? fullmoveNumber : fullmoveNumber + 1;
        return new ChessPosition(b, !whiteToMove, newCastling, newEp, halfmove, fullmove);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ChessPosition p && toFen().equals(p.toFen());
    }

    @Override
    public int hashCode() {
        return toFen().hashCode();
    }

    @Override
    public String toString() {
        return toFen();
    }
}
