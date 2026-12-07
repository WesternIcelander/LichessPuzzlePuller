package io.siggi.lichesspuzzlepuller;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Daily mode, {@code --daily} (PLAN.md §3 Daily puzzles, §9 step A22): records today's Lichess daily puzzle.
 * <ol>
 *   <li>Runs the {@code .gitignore} guard (§4.2 step 5).</li>
 *   <li>Validates what it will touch: {@code m.txt} parses and {@code daily/} is consistent with its {@code daily} line.
 *       Nothing else is read: {@code d/} may be absent (a sparse checkout), and the CSV/zst are neither downloaded nor
 *       decompressed.</li>
 *   <li>{@code today} is the UTC date of the (injectable) clock. If today already has a line, nothing happens.</li>
 *   <li>Otherwise one {@code GET /api/puzzle/daily}. If its puzzle id is already recorded on any day (Lichess hasn't
 *       rotated yet), nothing happens.</li>
 *   <li>Otherwise the line {@code today;HH:MM:SS;id;fen;moves;rating;themes} (the clock's UTC time) is appended to
 *       {@code daily/YYYY.txt}. Its FEN and moves come from a local CSV row if a CSV exists and has the id, otherwise
 *       from replaying the game's PGN ({@link PgnReplay#puzzleStart}, which self-checks against the API's {@code fen}).
 *       Rating and themes (sorted, like the CSV's) come from the API in that case.</li>
 *   <li>Only {@code m.txt}'s {@code daily first last} line is updated; every other line stays byte-identical.</li>
 *   <li>Validates again, then commits only the touched files ({@code Daily puzzle YYYY-MM-DD}) and pushes unless
 *       {@code --no-push}. With {@code --dry-run}, nothing is written or committed.</li>
 * </ol>
 */
public final class DailyMode {
    public static final URI DEFAULT_API = URI.create("https://lichess.org/api/puzzle/daily");
    public static final String COMMIT_PREFIX = "Daily puzzle ";

    private final URI api;
    private final Clock clock;
    private final HttpClient client;

    public DailyMode() {
        this(DEFAULT_API, Clock.systemUTC());
    }

    public DailyMode(URI api, Clock clock) {
        this.api = Objects.requireNonNull(api);
        this.clock = Objects.requireNonNull(clock);
        this.client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /** What the API said, reduced to what a daily line needs. */
    public record ApiPuzzle(String id, int rating, List<String> themes, String pgn, String lastMove,
                            List<String> solution, String fen) {
    }

    /**
     * What happened.
     *
     * @param ignore    what the {@code .gitignore} guard did
     * @param today     the UTC date of the run
     * @param added     the line appended (or that would be, with {@code dryRun}), or {@code null} if nothing changed
     * @param reason    why nothing changed, or {@code null}
     * @param fromCsv   whether the line came from a local CSV row
     * @param written   paths written (or that would be)
     * @param validated the validation result after the change (or of the unchanged state)
     * @param published the commit/push result, or {@code null} with {@code dryRun}
     */
    public record Result(GitignoreGuard.Result ignore, LocalDate today, DailyPuzzle added, String reason, boolean fromCsv, List<String> written,
                         Validator.Result validated, Publisher.Result published) {
        public Result {
            written = List.copyOf(written);
        }

        public String describe() {
            return added == null ? "nothing to add: " + reason
                    : "added " + added.date() + " " + added.timeText() + " " + added.id()
                    + (fromCsv ? " (from the local CSV)" : " (from the API)") + ", " + String.join(", ", written);
        }
    }

    /** {@code Daily puzzle 2026-12-07}. */
    public static String commitMessage(LocalDate day) {
        return COMMIT_PREFIX + day;
    }

    public Result run(Git git, Config config, boolean dryRun, boolean noPush) throws IOException {
        Path repoDir = git.workTree();
        GitignoreGuard.Result ignore = GitignoreGuard.ensure(git, dryRun);

        // Only m.txt and daily/ are read, so this works without d/.
        Validator.Result before = Validator.validateDaily(git, config);
        Path manifestFile = repoDir.resolve(Manifest.FILE_NAME);
        String manifestText = Files.readString(manifestFile, StandardCharsets.UTF_8);
        SortedMap<Integer, DailyFile> daily = RepoStateReader.readDaily(repoDir);

        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        LocalDate today = Puzzle.utcDay(now);
        String reason = null;
        for (DailyFile f : daily.values()) {
            for (DailyPuzzle d : f.lines()) {
                if (d.date().equals(today)) {
                    reason = today + " already has a line (" + d.id() + ")";
                    break;
                }
            }
        }
        if (reason != null) return unchanged(git, config, ignore, before, today, reason, dryRun, noPush);

        ApiPuzzle apiPuzzle = fetch();
        Map<String, LocalDate> recorded = new HashMap<>();
        for (DailyFile f : daily.values()) for (DailyPuzzle d : f.lines()) recorded.put(d.id(), d.date());
        if (recorded.containsKey(apiPuzzle.id())) {
            return unchanged(git, config, ignore, before, today, "the API's puzzle " + apiPuzzle.id() + " is already recorded on "
                    + recorded.get(apiPuzzle.id()) + " (Lichess hasn't rotated yet)", dryRun, noPush);
        }

        Puzzle csvRow = findInCsv(repoDir.resolve(Decompressor.FILE_NAME), apiPuzzle.id());
        StoredPuzzle puzzle;
        try {
            puzzle = csvRow != null ? StoredPuzzle.of(csvRow) : fromApi(apiPuzzle);
        } catch (IllegalArgumentException e) {
            throw new IOException("daily puzzle " + apiPuzzle.id() + ": " + e.getMessage(), e);
        }
        DailyPuzzle line = DailyPuzzle.at(now, puzzle);

        int year = today.getYear();
        List<DailyPuzzle> lines = new ArrayList<>(daily.containsKey(year) ? daily.get(year).lines() : List.of());
        lines.add(line);
        lines.sort(DailyPuzzle.ORDER); // stable; the new line is the latest in practice, so it's appended
        SortedMap<Integer, DailyFile> newDaily = new TreeMap<>(daily);
        newDaily.put(year, new DailyFile(year, lines));
        Manifest.DailyRange range = RepoState.empty().withDaily(newDaily).dailyRange();
        String newManifestText;
        try {
            newManifestText = withDailyLine(manifestText, range, config.slotLimit());
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }

        String yearFile = DailyFile.fileName(year);
        List<String> written = new ArrayList<>(List.of(yearFile));
        if (!newManifestText.equals(manifestText)) written.add(Manifest.FILE_NAME);
        if (dryRun) {
            Validator.Result v = Validator.validateDailyPlanned(git, newManifestText, newDaily, config);
            return new Result(ignore, today, line, null, csvRow != null, written, v, null);
        }
        Writer.atomicWrite(repoDir.resolve(yearFile), newDaily.get(year).format());
        if (written.contains(Manifest.FILE_NAME)) Writer.atomicWrite(manifestFile, newManifestText);
        Validator.Result v = Validator.validateDaily(git, config);
        Publisher.Result p = Publisher.publish(git, commitMessage(today), config.maxStagedFileSize(), noPush, written);
        return new Result(ignore, today, line, null, csvRow != null, written, v, p);
    }

    private static Result unchanged(Git git, Config config, GitignoreGuard.Result ignore, Validator.Result validated,
                                    LocalDate today, String reason, boolean dryRun, boolean noPush) throws IOException {
        Publisher.Result p = dryRun ? null
                : Publisher.publish(git, commitMessage(today), config.maxStagedFileSize(), noPush, List.of());
        return new Result(ignore, today, null, reason, false, List.of(), validated, p);
    }

    /** {@code GET} the daily puzzle and parse it. Any non-2xx status or unexpected shape is an {@link IOException}. */
    public ApiPuzzle fetch() throws IOException {
        HttpRequest req = HttpRequest.newBuilder(api).GET()
                .header("User-Agent", SourceDownloader.USER_AGENT)
                .header("Accept", "application/json")
                .timeout(Duration.ofMinutes(1))
                .build();
        HttpResponse<String> response;
        try {
            response = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during GET " + api, e);
        }
        if (response.statusCode() / 100 != 2) {
            throw new IOException("GET " + api + " returned HTTP " + response.statusCode());
        }
        try {
            return parse(response.body());
        } catch (IllegalArgumentException e) {
            throw new IOException("GET " + api + ": unexpected response: " + e.getMessage(), e);
        }
    }

    /** Parses an {@code /api/puzzle/daily} response. */
    public static ApiPuzzle parse(String json) {
        Map<String, Object> root = MiniJson.object(MiniJson.parse(json), "the response");
        Map<String, Object> game = MiniJson.object(root, "game");
        Map<String, Object> puzzle = MiniJson.object(root, "puzzle");
        return new ApiPuzzle(MiniJson.string(puzzle, "id"), MiniJson.integer(puzzle, "rating"),
                MiniJson.strings(puzzle, "themes"), MiniJson.string(game, "pgn"),
                MiniJson.optString(puzzle, "lastMove"), MiniJson.strings(puzzle, "solution"),
                MiniJson.optString(puzzle, "fen"));
    }

    /**
     * The stored form of an API puzzle without the CSV (PLAN.md §3 "Building the line without the CSV"): FEN and moves
     * from replaying the PGN (self-checked against {@code lastMove} and {@code fen}), the API's rating, and its themes
     * sorted and space-separated, as in the CSV.
     */
    public static StoredPuzzle fromApi(ApiPuzzle p) {
        if (p.fen() == null) throw new IllegalArgumentException("the API's puzzle has no fen to check the replay against");
        PgnReplay.PuzzleStart start = PgnReplay.puzzleStart(p.pgn(), p.lastMove(), p.solution(), p.fen());
        List<String> themes = new ArrayList<>(p.themes());
        themes.sort(null);
        return new StoredPuzzle(p.id(), start.fen(), start.moves(), p.rating(), String.join(" ", themes));
    }

    /**
     * The CSV row of {@code id}, or {@code null} if there's no CSV or it doesn't have the id. Lines are matched on their
     * {@code id,} prefix, and only the match is parsed.
     */
    static Puzzle findInCsv(Path csv, String id) throws IOException {
        if (!Files.isRegularFile(csv)) return null;
        String prefix = id + ",";
        try (BufferedReader in = Files.newBufferedReader(csv, StandardCharsets.UTF_8)) {
            String header = in.readLine();
            if (header == null) return null;
            String line;
            while ((line = in.readLine()) != null) {
                if (!line.startsWith(prefix)) continue;
                try (PuzzleCsvReader r = new PuzzleCsvReader(new StringReader(header + "\n" + line + "\n"))) {
                    Puzzle p = r.next();
                    if (p != null && p.id().equals(id)) return p;
                }
            }
        }
        return null;
    }

    /**
     * {@code text} (an {@code m.txt}) with its {@code daily} line set to {@code range} ({@code null}: removed). Every other
     * line stays byte-identical. A missing {@code daily} line is inserted where {@link Manifest#format()} puts it: before
     * the first line whose key isn't {@code built}, {@code source} or {@code rating} (or at the end).
     *
     * @throws IllegalArgumentException if the text doesn't parse, or the result wouldn't read back as the same manifest
     *                                  with only the {@code daily} line changed
     */
    static String withDailyLine(String text, Manifest.DailyRange range, int slotLimit) {
        Manifest before = Manifest.parse(text, slotLimit);
        List<String> lines = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int nl = text.indexOf('\n', start);
            int end = nl < 0 ? text.length() : nl + 1;
            lines.add(text.substring(start, end));
            start = end;
        }
        String newLine = range == null ? null : "daily " + range;
        boolean done = false;
        int insertAt = -1;
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String key = key(raw);
            if (i > 0 && key.equals("daily")) {
                if (newLine != null) {
                    String eol = raw.endsWith("\r\n") ? "\r\n" : raw.endsWith("\n") ? "\n" : "";
                    lines.set(i, newLine + eol);
                } else {
                    lines.set(i, "");
                }
                done = true;
            } else if (insertAt < 0 && i > 0 && !key.isEmpty()
                    && !key.equals("built") && !key.equals("source") && !key.equals("rating")) {
                insertAt = i;
            }
        }
        if (!done && newLine != null) {
            if (insertAt < 0) {
                if (!lines.isEmpty() && !lines.getLast().endsWith("\n")) lines.set(lines.size() - 1, lines.getLast() + "\n");
                lines.add(newLine + "\n");
            } else {
                lines.add(insertAt, newLine + "\n");
            }
        }
        String result = String.join("", lines);
        Manifest after = Manifest.parse(result, slotLimit);
        if (!after.equals(before.withDaily(range))) {
            throw new IllegalArgumentException(Manifest.FILE_NAME + ": changing the daily line changed something else");
        }
        return result;
    }

    private static String key(String rawLine) {
        String s = rawLine.strip();
        if (s.isEmpty()) return "";
        int sp = 0;
        while (sp < s.length() && !Character.isWhitespace(s.charAt(sp))) sp++;
        return s.substring(0, sp);
    }
}
