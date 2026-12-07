package io.siggi.lichesspuzzlepuller;

/**
 * One chess move: from and to squares ({@code a1 = 0 … h8 = 63}, index {@code rank * 8 + file}) and the promotion
 * piece as a lowercase letter ({@code q r b n}), or {@code 0} for none. Castling is the king's two-square move
 * ({@code e1g1}), as in UCI.
 */
public record ChessMove(int from, int to, char promotion) {
    public ChessMove {
        if (from < 0 || from > 63 || to < 0 || to > 63) {
            throw new IllegalArgumentException("square out of range: " + from + " " + to);
        }
        if (promotion != 0 && "qrbn".indexOf(promotion) < 0) {
            throw new IllegalArgumentException("bad promotion piece: " + promotion);
        }
    }

    /** The UCI form, e.g. {@code e2e4} or {@code f7e8q}. */
    public String uci() {
        String s = squareName(from) + squareName(to);
        return promotion == 0 ? s : s + promotion;
    }

    @Override
    public String toString() {
        return uci();
    }

    /** {@code 0 → "a1"}, {@code 63 → "h8"}. */
    public static String squareName(int square) {
        return "" + (char) ('a' + square % 8) + (char) ('1' + square / 8);
    }

    /** {@code "a1" → 0}; throws on anything else. */
    public static int parseSquare(String s) {
        if (s.length() != 2 || s.charAt(0) < 'a' || s.charAt(0) > 'h' || s.charAt(1) < '1' || s.charAt(1) > '8') {
            throw new IllegalArgumentException("bad square: " + s);
        }
        return (s.charAt(1) - '1') * 8 + (s.charAt(0) - 'a');
    }
}
