package io.siggi.lichesspuzzlepuller;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Streams the Lichess puzzle CSV one row at a time (the real file is about 1.1 GB, so it is never
 * loaded whole).
 * <p>
 * The header row is required and its column names are used to find the fields, so a reordered or
 * extended header still works. Rows are parsed as RFC 4180 CSV: the Lichess file has no quotes, so
 * the fast path is a plain split on {@code ,}, but quoted fields (with {@code ""} escapes and embedded
 * line breaks) are handled so that such rows are parsed correctly and then skipped.
 * <p>
 * A row is <b>skipped</b> (counted in {@link #skipped()}, never thrown) if it has too few fields,
 * a used text field is empty or contains {@code ;}, {@code \n} or {@code \r}, or a number doesn't parse
 * (including a non-empty {@code DailyDate}, which must be a non-negative epoch-ms timestamp). {@code DailyDate} is
 * optional: no such column, an empty value or a row that ends before it means the puzzle was never the daily.
 * A missing or incomplete header, or an unterminated quote at end of file, is an {@link IOException}.
 */
public final class PuzzleCsvReader implements Closeable {
    public static final String COL_ID = "PuzzleId";
    public static final String COL_FEN = "FEN";
    public static final String COL_MOVES = "Moves";
    public static final String COL_RATING = "Rating";
    public static final String COL_RD = "RatingDeviation";
    public static final String COL_POPULARITY = "Popularity";
    public static final String COL_PLAYS = "NbPlays";
    public static final String COL_THEMES = "Themes";
    /** Optional: epoch ms of the day the puzzle was the Lichess daily, empty if never. */
    public static final String COL_DAILY = "DailyDate";

    /** How many skip reasons are kept for reporting. */
    static final int MAX_SKIP_SAMPLES = 10;

    private final BufferedReader in;
    private final int iId, iFen, iMoves, iRating, iRd, iPopularity, iPlays, iThemes;
    /** -1 if the header has no {@code DailyDate} column. */
    private final int iDaily;
    private final int minFields;
    private long lineNumber; // physical lines read so far, header included
    private long rows;
    private long skipped;
    private final List<String> skipSamples = new ArrayList<>();

    public PuzzleCsvReader(Reader reader) throws IOException {
        this.in = reader instanceof BufferedReader b ? b : new BufferedReader(reader, 1 << 16);
        List<String> header = readRecord();
        if (header == null) throw new IOException("CSV is empty (no header row)");
        if (!header.isEmpty() && header.getFirst().startsWith("﻿")) {
            header.set(0, header.getFirst().substring(1));
        }
        iId = column(header, COL_ID);
        iFen = column(header, COL_FEN);
        iMoves = column(header, COL_MOVES);
        iRating = column(header, COL_RATING);
        iRd = column(header, COL_RD);
        iPopularity = column(header, COL_POPULARITY);
        iPlays = column(header, COL_PLAYS);
        iThemes = column(header, COL_THEMES);
        iDaily = header.indexOf(COL_DAILY);
        minFields = 1 + Math.max(Math.max(Math.max(iId, iFen), Math.max(iMoves, iRating)),
                Math.max(Math.max(iRd, iPopularity), Math.max(iPlays, iThemes)));
        // A row may end before DailyDate (it's the last column and often empty); a missing field means no daily.
    }

    public static PuzzleCsvReader open(Path csv) throws IOException {
        BufferedReader reader = new BufferedReader(Files.newBufferedReader(csv, StandardCharsets.UTF_8), 1 << 16);
        try {
            return new PuzzleCsvReader(reader);
        } catch (IOException | RuntimeException e) {
            reader.close();
            throw e;
        }
    }

    /** Reads every valid puzzle in {@code csv}, in file order. Returns the reader's counts. */
    public static Counts forEach(Path csv, Consumer<? super Puzzle> action) throws IOException {
        try (PuzzleCsvReader reader = open(csv)) {
            Puzzle p;
            while ((p = reader.next()) != null) action.accept(p);
            return reader.counts();
        }
    }

    /** The next valid puzzle, or {@code null} at end of file. Invalid rows are skipped. */
    public Puzzle next() throws IOException {
        List<String> fields;
        while ((fields = readRecord()) != null) {
            if (fields.size() == 1 && fields.getFirst().isEmpty()) continue; // blank line
            rows++;
            String reason = check(fields);
            Puzzle puzzle = null;
            if (reason == null) {
                try {
                    puzzle = new Puzzle(
                            fields.get(iId), fields.get(iFen), fields.get(iMoves),
                            Integer.parseInt(fields.get(iRating)),
                            Integer.parseInt(fields.get(iRd)),
                            Integer.parseInt(fields.get(iPopularity)),
                            Integer.parseInt(fields.get(iPlays)),
                            fields.get(iThemes),
                            dailyDate(fields));
                } catch (NumberFormatException e) {
                    reason = "bad number (" + e.getMessage() + ")";
                }
            }
            if (puzzle != null) return puzzle;
            skipped++;
            if (skipSamples.size() < MAX_SKIP_SAMPLES) skipSamples.add("line " + lineNumber + ": " + reason);
        }
        return null;
    }

    /** All remaining valid puzzles as a lazy, sequential stream. Closing the stream closes this reader. */
    public Stream<Puzzle> stream() {
        Spliterator<Puzzle> spliterator = new Spliterators.AbstractSpliterator<>(Long.MAX_VALUE,
                Spliterator.ORDERED | Spliterator.NONNULL) {
            @Override
            public boolean tryAdvance(Consumer<? super Puzzle> action) {
                Puzzle p;
                try {
                    p = next();
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
                if (p == null) return false;
                action.accept(p);
                return true;
            }
        };
        return StreamSupport.stream(spliterator, false).onClose(() -> {
            try {
                close();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    /** Data rows seen so far (valid and skipped; header and blank lines excluded). */
    public long rows() {
        return rows;
    }

    /** Data rows skipped so far. */
    public long skipped() {
        return skipped;
    }

    /** The first few skip reasons ({@code line N: reason}), for reporting. */
    public List<String> skipSamples() {
        return Collections.unmodifiableList(skipSamples);
    }

    public Counts counts() {
        return new Counts(rows, skipped, List.copyOf(skipSamples));
    }

    /** Row counts after reading: {@code rows - skipped} puzzles were returned. */
    public record Counts(long rows, long skipped, List<String> skipSamples) {
        public long puzzles() {
            return rows - skipped;
        }
    }

    @Override
    public void close() throws IOException {
        in.close();
    }

    private Instant dailyDate(List<String> fields) {
        if (iDaily < 0 || iDaily >= fields.size()) return null;
        String v = fields.get(iDaily);
        if (v.isEmpty()) return null;
        long ms = Long.parseLong(v);
        if (ms < 0) throw new NumberFormatException(COL_DAILY + " is negative: " + v);
        return Instant.ofEpochMilli(ms);
    }

    private String check(List<String> fields) {
        if (fields.size() < minFields) {
            return "expected at least " + minFields + " fields, got " + fields.size();
        }
        String r;
        if ((r = checkText(fields.get(iId), COL_ID, false)) != null) return r;
        if ((r = checkText(fields.get(iFen), COL_FEN, false)) != null) return r;
        if ((r = checkText(fields.get(iMoves), COL_MOVES, false)) != null) return r;
        if ((r = checkText(fields.get(iThemes), COL_THEMES, true)) != null) return r;
        return null;
    }

    private static String checkText(String value, String column, boolean mayBeEmpty) {
        if (!mayBeEmpty && value.isEmpty()) return column + " is empty";
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == ';' || c == '\n' || c == '\r') {
                return column + " contains " + (c == ';' ? "';'" : "a line break");
            }
        }
        return null;
    }

    private static int column(List<String> header, String name) throws IOException {
        int i = header.indexOf(name);
        if (i < 0) throw new IOException("CSV header has no " + name + " column: " + String.join(",", header));
        return i;
    }

    /**
     * Reads one CSV record (one or more physical lines if a quoted field spans lines),
     * or {@code null} at end of file.
     */
    private List<String> readRecord() throws IOException {
        String line = in.readLine();
        if (line == null) return null;
        lineNumber++;
        List<String> fields = new ArrayList<>(12);
        if (line.indexOf('"') < 0) {
            // Fast path: no quoting on this line (always the case for the Lichess file).
            int start = 0;
            int comma;
            while ((comma = line.indexOf(',', start)) >= 0) {
                fields.add(line.substring(start, comma));
                start = comma + 1;
            }
            fields.add(line.substring(start));
            return fields;
        }
        long startLine = lineNumber;
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        int i = 0;
        while (true) {
            if (i >= line.length()) {
                if (!quoted) break;
                // A quoted field continues on the next physical line.
                String more = in.readLine();
                if (more == null) throw new IOException("Unterminated quoted field starting on line " + startLine);
                lineNumber++;
                field.append('\n');
                line = more;
                i = 0;
                continue;
            }
            char c = line.charAt(i++);
            if (quoted) {
                if (c == '"') {
                    if (i < line.length() && line.charAt(i) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == ',') {
                fields.add(field.toString());
                field.setLength(0);
            } else if (c == '"') {
                quoted = true;
            } else {
                field.append(c);
            }
        }
        fields.add(field.toString());
        return fields;
    }
}
