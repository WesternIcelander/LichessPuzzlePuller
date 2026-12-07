package io.siggi.lichesspuzzlepuller;

import java.util.Objects;

/**
 * One published puzzle, as stored on a line of a {@code #v1} slot file:
 * {@code id;fen;moves;rating;themes} (PLAN.md §3). {@code rating} is the <em>stored</em> rating,
 * which may lag the current Lichess rating by less than the rewrite margin.
 */
public record StoredPuzzle(String id, String fen, String moves, int rating, String themes) {
    public StoredPuzzle {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(fen, "fen");
        Objects.requireNonNull(moves, "moves");
        Objects.requireNonNull(themes, "themes");
        if (id.isEmpty() || fen.isEmpty() || moves.isEmpty()) {
            throw new IllegalArgumentException("id, fen and moves must not be empty");
        }
        for (String s : new String[]{id, fen, moves, themes}) {
            if (s.indexOf(';') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("field contains ';' or a line break: " + s);
            }
        }
    }

    /** The stored form of a source puzzle (drops the fields the prefab doesn't need). */
    public static StoredPuzzle of(Puzzle p) {
        return new StoredPuzzle(p.id(), p.fen(), p.moves(), p.rating(), p.themes());
    }

    /** Parses one {@code id;fen;moves;rating;themes} line. */
    public static StoredPuzzle parse(String line) {
        String[] f = line.split(";", -1);
        if (f.length != 5) {
            throw new IllegalArgumentException("expected 5 ';'-separated fields, got " + f.length);
        }
        int rating;
        try {
            rating = Integer.parseInt(f[3]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad rating: " + f[3]);
        }
        return new StoredPuzzle(f[0], f[1], f[2], rating, f[4]);
    }

    /** The line form, without a line break. */
    public String toLine() {
        return id + ';' + fen + ';' + moves + ';' + rating + ';' + themes;
    }
}
