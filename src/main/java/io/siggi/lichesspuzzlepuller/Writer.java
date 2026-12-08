package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes a planned state into the repository directory (PLAN.md §4.2 step 6, §9 step 10).
 * <ul>
 *   <li>Every band slot file, {@code m.txt}, {@code index.html}, {@code README.md}, {@code .nojekyll} and
 *       {@link #WORKFLOW}
 *       are written <b>only if their bytes differ</b> from what is on disk, so git sees no diff for
 *       unchanged files.</li>
 *   <li>{@code d/NNNNN.txt} files whose slot the new manifest doesn't use (bands or other keys) are deleted.</li>
 *   <li>Each year of daily puzzles with at least one line is written to {@code daily/YYYY.txt} (only if it changed);
 *       {@code daily/YYYY.txt} files of other years are deleted. {@code m.txt}'s {@code daily first last} line is
 *       set from those years ({@link RepoState#dailyRange()}), or left out if there are none.</li>
 *   <li>{@code m.txt} gets {@code source lichess_db_puzzle <ISO timestamp>} from the source date. Its
 *       {@code built} date is today only if anything else changes (a data file, the bands, the source,
 *       or one of the static files); otherwise the old {@code built} line is kept, so a rerun is a no-op.</li>
 *   <li>With {@code dryRun}, the same decisions are made and reported, but nothing is written or deleted.</li>
 * </ul>
 * Files are written to a temporary sibling and moved into place, so a crash never leaves a half-written file.
 */
public final class Writer {
    public static final String INDEX_HTML = "index.html";
    public static final String README_MD = "README.md";
    public static final String NOJEKYLL = ".nojekyll";
    /** The GitHub Actions workflow that runs this tool on a schedule (§9 step B3). Its text is a resource. */
    public static final String WORKFLOW = ".github/workflows/update.yml";
    private static final String WORKFLOW_RESOURCE = "update.yml";
    public static final String SOURCE_NAME = "lichess_db_puzzle";
    private static final Pattern SLOT_FILE = Pattern.compile("(\\d{5})\\.txt");

    private Writer() {
    }

    /**
     * What the writer did (or, with {@code dryRun}, would do). Paths are relative to the repository, with
     * {@code /} separators, in order.
     *
     * @param manifest the manifest as written (with the new {@code built}/{@code source})
     */
    public record Result(Manifest manifest, List<String> written, List<String> deleted, boolean dryRun) {
        public Result {
            written = List.copyOf(written);
            deleted = List.copyOf(deleted);
        }

        public boolean changedAnything() {
            return !written.isEmpty() || !deleted.isEmpty();
        }

        /** Number of {@code d/} files written. */
        public long dataFilesWritten() {
            return written.stream().filter(p -> p.startsWith(RepoStateReader.DATA_DIR + "/")).count();
        }

        /** One line: e.g. {@code wrote 12 files (10 data files, m.txt, index.html), deleted 1}. */
        public String describe() {
            List<String> other = written.stream().filter(p -> !p.startsWith(RepoStateReader.DATA_DIR + "/")).toList();
            String verb = dryRun ? "would write " : "wrote ";
            StringBuilder sb = new StringBuilder(verb).append(written.size()).append(" files (")
                    .append(dataFilesWritten()).append(" data files");
            for (String o : other) sb.append(", ").append(o);
            sb.append("), ").append(dryRun ? "would delete " : "deleted ").append(deleted.size());
            if (!deleted.isEmpty() && deleted.size() <= 10) sb.append(" (").append(String.join(", ", deleted)).append(')');
            return sb.toString();
        }
    }

    /**
     * The {@code source} value for a source file dated {@code lastModified}: the full UTC timestamp to the second,
     * e.g. {@code lichess_db_puzzle 2026-12-01T10:15:30Z}, so a later run can tell from {@code HEAD} alone whether a
     * new DB is out (§9 step A23).
     */
    public static String sourceValue(Instant lastModified) {
        return SOURCE_NAME + " " + DateTimeFormatter.ISO_INSTANT.format(lastModified.truncatedTo(ChronoUnit.SECONDS));
    }

    /**
     * The source timestamp in a {@code source} value written by {@link #sourceValue(Instant)}, or empty if
     * {@code source} is {@code null} or in another form (such as the older {@code lichess_db_puzzle 2026-12}).
     */
    public static Optional<Instant> sourceInstant(String source) {
        if (source == null) return Optional.empty();
        String[] t = source.trim().split("\\s+");
        if (t.length != 2 || !t[0].equals(SOURCE_NAME)) return Optional.empty();
        try {
            return Optional.of(Instant.parse(t[1]));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /**
     * Writes {@code state} into {@code repoDir}.
     *
     * @param state  the planned state; its manifest's {@code built}/{@code source} are replaced
     * @param source the new {@code source} value (see {@link #sourceValue(Instant)})
     * @param today  the date for {@code built} if anything changed
     */
    public static Result write(Path repoDir, RepoState state, String source, LocalDate today, boolean dryRun)
            throws IOException {
        return write(repoDir, state, source, today, dryRun, true);
    }

    /**
     * Like {@link #write(Path, RepoState, String, LocalDate, boolean)}; with {@code writeWorkflow = false},
     * {@link #WORKFLOW} is left as it is (see {@link Options#keepWorkflow()}).
     */
    public static Result write(Path repoDir, RepoState state, String source, LocalDate today, boolean dryRun,
                               boolean writeWorkflow) throws IOException {
        // Everything except m.txt, in a stable order: data files by slot, then the static files.
        Map<String, String> wanted = new LinkedHashMap<>();
        for (SlotFile f : state.files().values()) wanted.put(SlotFile.fileName(f.slot()), f.format());
        for (DailyFile f : state.daily().values()) {
            if (!f.lines().isEmpty()) wanted.put(DailyFile.fileName(f.year()), f.format());
        }
        wanted.putAll(staticFiles(writeWorkflow));

        List<String> written = new ArrayList<>();
        for (Map.Entry<String, String> e : wanted.entrySet()) {
            if (differs(repoDir.resolve(e.getKey()), e.getValue())) written.add(e.getKey());
        }
        List<String> deleted = new ArrayList<>();
        SortedSet<Integer> used = state.manifest().usedSlots();
        Path dataDir = repoDir.resolve(RepoStateReader.DATA_DIR);
        if (Files.isDirectory(dataDir)) {
            List<String> names = new ArrayList<>();
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dataDir)) {
                for (Path p : ds) {
                    Matcher m = SLOT_FILE.matcher(p.getFileName().toString());
                    if (m.matches() && Files.isRegularFile(p) && !used.contains(Integer.parseInt(m.group(1)))) {
                        names.add(RepoStateReader.DATA_DIR + "/" + p.getFileName());
                    }
                }
            }
            names.sort(null);
            deleted.addAll(names);
        }
        Path dailyDir = repoDir.resolve(DailyFile.DIR);
        if (Files.isDirectory(dailyDir)) {
            List<String> names = new ArrayList<>();
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dailyDir)) {
                for (Path p : ds) {
                    String rel = DailyFile.DIR + "/" + p.getFileName();
                    if (RepoStateReader.DAILY_FILE.matcher(p.getFileName().toString()).matches()
                            && Files.isRegularFile(p) && !wanted.containsKey(rel)) {
                        names.add(rel);
                    }
                }
            }
            names.sort(null);
            deleted.addAll(names);
        }

        // m.txt: keep the old `built` unless something changes.
        Manifest planned = state.manifest().withDaily(state.dailyRange());
        Path manifestFile = repoDir.resolve(Manifest.FILE_NAME);
        Manifest keepBuilt = new Manifest(planned.built() != null ? planned.built() : today.toString(), source,
                planned.bands(), planned.daily(), planned.otherLines());
        boolean changed = !written.isEmpty() || !deleted.isEmpty() || differs(manifestFile, keepBuilt.format());
        Manifest manifest = changed
                ? new Manifest(today.toString(), source, planned.bands(), planned.daily(), planned.otherLines())
                : keepBuilt;
        String manifestText = manifest.format();
        boolean writeManifest = differs(manifestFile, manifestText);

        if (!dryRun) {
            for (String rel : written) atomicWrite(repoDir.resolve(rel), wanted.get(rel));
            for (String rel : deleted) Files.deleteIfExists(repoDir.resolve(rel));
            // The manifest last: if anything above fails, the old manifest still describes the old files
            // that are still there (new slots aren't listed yet, kept slots were rewritten in place).
            if (writeManifest) atomicWrite(manifestFile, manifestText);
        }
        List<String> report = new ArrayList<>(written);
        if (writeManifest) report.add(Manifest.FILE_NAME);
        return new Result(manifest, report, deleted, dryRun);
    }

    /**
     * The static files ({@code index.html}, {@code README.md}, {@code .nojekyll} and, if {@code withWorkflow},
     * {@link #WORKFLOW}), by path, in a stable order. None of them depends on the data.
     */
    static Map<String, String> staticFiles(boolean withWorkflow) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        files.put(INDEX_HTML, indexHtml());
        files.put(README_MD, readme());
        files.put(NOJEKYLL, "");
        if (withWorkflow) files.put(WORKFLOW, workflow());
        return files;
    }

    /**
     * Writes only the static files ({@link #staticFiles(boolean)}) that differ from the disk, and returns their paths.
     * Monthly mode's early exit (§9 step A23) uses this, so a change to them goes out without a new Lichess DB. It
     * doesn't read or write {@code m.txt} or any data file. With {@code dryRun}, it only reports.
     */
    public static List<String> writeStatic(Path repoDir, boolean withWorkflow, boolean dryRun) throws IOException {
        Map<String, String> files = staticFiles(withWorkflow);
        List<String> written = new ArrayList<>();
        for (Map.Entry<String, String> e : files.entrySet()) {
            if (differs(repoDir.resolve(e.getKey()), e.getValue())) written.add(e.getKey());
        }
        if (!dryRun) for (String rel : written) atomicWrite(repoDir.resolve(rel), files.get(rel));
        return written;
    }

    /** The workflow file's text (resource {@code update.yml} next to this class). Contains no secrets. */
    static String workflow() throws IOException {
        try (var in = Writer.class.getResourceAsStream(WORKFLOW_RESOURCE)) {
            if (in == null) throw new IOException("missing resource " + WORKFLOW_RESOURCE);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static boolean differs(Path file, String content) throws IOException {
        if (!Files.isRegularFile(file)) return true;
        byte[] want = content.getBytes(StandardCharsets.UTF_8);
        if (Files.size(file) != want.length) return true;
        return !Arrays.equals(Files.readAllBytes(file), want);
    }

    static void atomicWrite(Path file, String content) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = dir.resolve("." + file.getFileName() + ".tmp");
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** The landing page. Static (no dates or counts), so it only changes when the tool's text changes. */
    static String indexHtml() {
        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Chess puzzles</title>
                <style>
                body { font-family: system-ui, sans-serif; max-width: 40em; margin: 2em auto; padding: 0 1em; line-height: 1.5; }
                code { background: #eee; padding: 0 .2em; }
                </style>
                </head>
                <body>
                <h1>Chess puzzles</h1>
                <p>Static chess puzzle data for the VRChat chess prefab
                <a href="https://github.com/WesternIcelander/UdonChessBoard">UdonChessBoard</a>, grouped by puzzle rating.
                It is meant to be read by the prefab, not browsed.</p>
                <ul>
                <li><a href="m.txt">m.txt</a>: the manifest. It maps rating bands to data files.</li>
                <li><code>d/NNNNN.txt</code>: the data files, one puzzle per line
                (<code>id;fen;moves;rating;themes</code>).</li>
                <li><code>daily/YYYY.txt</code>: the Lichess daily puzzles of one year, one per line
                (<code>YYYY-MM-DD;id;fen;moves;rating;themes</code>).</li>
                <li><a href="README.md">README.md</a>: the file formats in detail.</li>
                </ul>
                <h2>Credits</h2>
                <p>All puzzles come from the <a href="https://database.lichess.org/#puzzles">Lichess puzzle database</a>,
                which <a href="https://lichess.org/">Lichess</a> releases under
                <a href="https://creativecommons.org/publicdomain/zero/1.0/">CC0</a>. Thank you, Lichess!
                A puzzle's id can be opened at <code>https://lichess.org/training/&lt;id&gt;</code>.</p>
                </body>
                </html>
                """;
    }

    /** The repository's README. Static, like {@link #indexHtml()}. */
    static String readme() {
        return """
                # Chess puzzles

                Static chess puzzle data for the VRChat chess prefab
                [UdonChessBoard](https://github.com/WesternIcelander/UdonChessBoard), served by GitHub Pages.
                This repository is generated by a tool. Don't edit it by hand: the next update would overwrite the changes.

                ## Files

                - `m.txt`: the manifest. It starts with `#m1`, then one `key args…` line each:
                  - `built yyyy-mm-dd`: when the data last changed.
                  - `source lichess_db_puzzle yyyy-mm-ddThh:mm:ssZ`: the Lichess database release it was built from
                    (its `Last-Modified` time, UTC).
                  - `rating lo hi slots a b [c d …]`: puzzles rated `lo..hi` (inclusive) are in the data files of
                    the inclusive slot ranges `a..b`, `c..d`, …
                  - `daily first last`: the years `first..last` of daily puzzles are published (see below).
                  - Readers ignore keys they don't know.
                - `d/NNNNN.txt`: data slot `NNNNN` (five digits). The first line is the format, `#v1`. Each other
                  line is one puzzle, `id;fen;moves;rating;themes`:
                  - `fen` is the position before the opponent's move, and `moves` (UCI, space-separated) start
                    with that move. The player solves from the second move on.
                  - `themes` are space-separated Lichess puzzle themes.
                  - There are no blank lines. The number of puzzles per file varies, so count the lines.
                - Slots the manifest doesn't list don't exist.
                - `daily/YYYY.txt`: the Lichess daily puzzles of UTC year `YYYY`. The first line is the format, `#d1`.
                  Each other line is `YYYY-MM-DD;id;fen;moves;rating;themes`: the UTC day, then the same fields as
                  in `d/`. Lines are sorted by day, with no blank lines. A day can have no line (show the nearest earlier
                  day's) or more than one, in the order Lichess published them (show the last). Years outside the
                  manifest's `daily` range don't exist.

                Data files are updated in place each month. Removed puzzles' lines are deleted, so line
                positions can shift; they carry no meaning.

                ## Credits

                All puzzles come from the [Lichess puzzle database](https://database.lichess.org/#puzzles),
                which [Lichess](https://lichess.org/) releases under
                [CC0](https://creativecommons.org/publicdomain/zero/1.0/). Thank you, Lichess!
                A puzzle's id can be opened at `https://lichess.org/training/<id>`.
                """;
    }
}
