package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Checks the output before anything is committed (PLAN.md §4.2 step 7, §9 step 11). A broken manifest
 * breaks every shipped world, so any failure aborts with a {@link ValidationException}.
 * <ul>
 *   <li>{@code m.txt} exists and parses, and every slot it lists is below the slot limit and exists.
 *       Band slots parse as {@code #v1}; slots of other keys must at least start with a {@code #} format line.</li>
 *   <li>No puzzle id appears twice, and no {@code d/NNNNN.txt} file is left that the manifest doesn't list.</li>
 *   <li>No published file (everything {@code git add -A} would stage) is over {@link Config#maxStagedFileSize()},
 *       and together they stay within {@link Config#publishedSizeBudget()}.</li>
 *   <li>Every {@code daily/YYYY.txt} parses as {@code #d1}: its dates are in year {@code YYYY} and sorted, no blank lines,
 *       no id on two days anywhere in {@code daily/}, and none is empty. {@code m.txt}'s {@code daily first last} line
 *       names exactly the first and last of those years, and is absent when there are none.</li>
 *   <li>A warning (not a failure) when the packed git size passes {@link Config#packedSizeWarning()}.</li>
 * </ul>
 * {@link #validatePlanned} does the same checks on a planned state in memory, for {@code --dry-run}, which
 * writes nothing. {@link #checkStaged} checks the staged blobs right before the commit.
 */
public final class Validator {
    /** How many individual problems a failure message lists. */
    static final int MAX_LISTED = 20;

    private Validator() {
    }

    /** The output failed validation. The message lists the problems. */
    public static final class ValidationException extends IOException {
        private final List<String> problems;

        public ValidationException(List<String> problems) {
            super(message(problems));
            this.problems = List.copyOf(problems);
        }

        public List<String> problems() {
            return problems;
        }

        private static String message(List<String> problems) {
            StringBuilder sb = new StringBuilder("validation failed (").append(problems.size())
                    .append(problems.size() == 1 ? " problem):" : " problems):");
            for (int i = 0; i < Math.min(MAX_LISTED, problems.size()); i++) sb.append("\n  ").append(problems.get(i));
            if (problems.size() > MAX_LISTED) sb.append("\n  … and ").append(problems.size() - MAX_LISTED).append(" more");
            return sb.toString();
        }
    }

    /**
     * What was checked.
     *
     * @param slotFiles      band slot files
     * @param puzzles        puzzles in them
     * @param dailyFiles     {@code daily/YYYY.txt} files
 * @param dailyPuzzles   lines in them
 * @param publishedFiles files that are (or would be) published
     * @param publishedBytes their total size
     * @param packedBytes    the repo's packed git size ({@code size-pack}), or -1 if unknown
     * @param warnings       problems that don't abort
     */
    public record Result(int slotFiles, int puzzles, int dailyFiles, int dailyPuzzles, int publishedFiles, long publishedBytes, long packedBytes,
                         List<String> warnings) {
        public Result {
            warnings = List.copyOf(warnings);
        }

        public String describe() {
            return slotFiles + " slot files, " + puzzles + " puzzles, "
                    + (dailyFiles == 0 ? "" : dailyFiles + " daily files, " + dailyPuzzles + " daily puzzles, ")
                    + publishedFiles + " published files, "
                    + mb(publishedBytes) + (packedBytes >= 0 ? ", packed git " + mb(packedBytes) : "");
        }

        private static String mb(long bytes) {
            return String.format("%.1f MB", bytes / 1_000_000.0);
        }
    }

    /** Validates the repository as written on disk. */
    public static Result validateRepo(Git git, Config config) throws IOException {
        Path repoDir = git.workTree();
        List<String> problems = new ArrayList<>();
        Path manifestFile = repoDir.resolve(Manifest.FILE_NAME);
        if (!Files.isRegularFile(manifestFile)) {
            throw new ValidationException(List.of(Manifest.FILE_NAME + " is missing"));
        }
        RepoState state;
        try {
            state = RepoStateReader.read(repoDir, config.slotLimit()); // parse, < limit, exist, parse, no dup ids
        } catch (IOException e) {
            throw new ValidationException(List.of(e.getMessage()));
        }
        for (int slot : state.orphanSlots()) {
            problems.add(SlotFile.fileName(slot) + " exists but m.txt doesn't list it");
        }
        checkOtherSlots(repoDir, state.manifest(), problems);
        checkDaily(state.manifest(), state.daily(), problems);

        // Everything `git add -A` would stage: tracked files plus untracked, non-ignored ones.
        long total = 0;
        int count = 0;
        String listing = git.run("ls-files", "-z", "--cached", "--others", "--exclude-standard");
        for (String rel : listing.split("\0")) {
            if (rel.isEmpty()) continue;
            Path file = repoDir.resolve(rel);
            if (!Files.isRegularFile(file)) continue; // deleted from the work tree: won't be published
            long size = Files.size(file);
            if (size > config.maxStagedFileSize()) {
                problems.add(rel + " is " + size + " bytes, over the file limit of " + config.maxStagedFileSize());
            }
            total += size;
            count++;
        }
        checkBudget(total, config, problems);
        if (!problems.isEmpty()) throw new ValidationException(problems);
        return finish(git, config, state, count, total);
    }

    /**
     * Validates a planned state without writing it (for {@code --dry-run}): every band slot file and the
     * manifest are formatted and parsed back, and the sizes are those of the formatted text. Slots of other
     * manifest keys are checked on disk, since the tool doesn't write them.
     *
     * @param manifest the manifest as the writer would write it ({@link Writer.Result#manifest()})
     */
    public static Result validatePlanned(Git git, RepoState planned, Manifest manifest, Config config)
            throws IOException {
        Path repoDir = git.workTree();
        List<String> problems = new ArrayList<>();
        String manifestText = manifest.format();
        Manifest parsed;
        try {
            parsed = Manifest.parse(manifestText, config.slotLimit());
        } catch (IllegalArgumentException e) {
            throw new ValidationException(List.of(e.getMessage()));
        }
        if (!parsed.equals(manifest)) problems.add(Manifest.FILE_NAME + " doesn't read back as written");
        long total = manifestText.getBytes(StandardCharsets.UTF_8).length;
        int count = 1;
        SortedMap<Integer, SlotFile> files = new TreeMap<>();
        for (Band band : parsed.bands()) {
            for (int slot : band.slots()) {
                SlotFile f = planned.files().get(slot);
                if (f == null) {
                    problems.add("band " + band.lo() + "-" + band.hi() + ": " + SlotFile.fileName(slot) + " is missing");
                    continue;
                }
                byte[] bytes = f.format().getBytes(StandardCharsets.UTF_8);
                try {
                    SlotFile back = SlotFile.parse(slot, new String(bytes, StandardCharsets.UTF_8));
                    if (!back.equals(f)) problems.add(SlotFile.fileName(slot) + " doesn't read back as written");
                    files.put(slot, back);
                } catch (IllegalArgumentException e) {
                    problems.add(e.getMessage());
                }
                if (bytes.length > config.maxStagedFileSize()) {
                    problems.add(SlotFile.fileName(slot) + " would be " + bytes.length
                            + " bytes, over the file limit of " + config.maxStagedFileSize());
                }
                total += bytes.length;
                count++;
            }
        }
        checkDuplicateIds(files, problems);
        checkOtherSlots(repoDir, parsed, problems);
        SortedMap<Integer, DailyFile> daily = new TreeMap<>();
        for (DailyFile f : planned.daily().values()) {
            if (f.lines().isEmpty()) continue; // not written (the writer leaves out empty years)
            byte[] bytes = f.format().getBytes(StandardCharsets.UTF_8);
            try {
                DailyFile back = DailyFile.parse(f.year(), new String(bytes, StandardCharsets.UTF_8));
                if (!back.equals(f)) problems.add(DailyFile.fileName(f.year()) + " doesn't read back as written");
                daily.put(f.year(), back);
            } catch (IllegalArgumentException e) {
                problems.add(e.getMessage());
            }
            if (bytes.length > config.maxStagedFileSize()) {
                problems.add(DailyFile.fileName(f.year()) + " would be " + bytes.length
                        + " bytes, over the file limit of " + config.maxStagedFileSize());
            }
            total += bytes.length;
            count++;
        }
        checkDaily(parsed, daily, problems);
        for (int slot : parsed.reservedSlots()) {
            Path file = repoDir.resolve(SlotFile.fileName(slot));
            if (Files.isRegularFile(file)) {
                total += Files.size(file);
                count++;
            }
        }
        for (String s : new String[]{Writer.indexHtml(), Writer.readme(), ""}) {
            total += s.getBytes(StandardCharsets.UTF_8).length;
            count++;
        }
        checkBudget(total, config, problems);
        if (!problems.isEmpty()) throw new ValidationException(problems);
        RepoState state = new RepoState(parsed, files, new TreeSet<>(), daily);
        return finish(git, config, state, count, total);
    }

    /**
     * Daily mode (PLAN.md §3 Daily mode, §9 step A22): validates only what daily mode touches, so it works in a sparse
     * checkout without {@code d/}. {@code m.txt} must exist and parse (its slots are not opened), every
     * {@code daily/YYYY.txt} must parse, the daily checks of {@link #validateRepo} apply, and {@code m.txt} and each daily
     * file must be within {@link Config#maxStagedFileSize()}.
     */
    public static Result validateDaily(Git git, Config config) throws IOException {
        Path repoDir = git.workTree();
        Path manifestFile = repoDir.resolve(Manifest.FILE_NAME);
        if (!Files.isRegularFile(manifestFile)) {
            throw new ValidationException(List.of(Manifest.FILE_NAME + " is missing"));
        }
        SortedMap<Integer, DailyFile> daily;
        try {
            daily = RepoStateReader.readDaily(repoDir);
        } catch (IOException e) {
            throw new ValidationException(List.of(e.getMessage()));
        }
        return validateDailyPlanned(git, Files.readString(manifestFile, StandardCharsets.UTF_8), daily, config);
    }

    /**
     * Like {@link #validateDaily}, on a manifest text and daily files in memory (for daily mode's {@code --dry-run}, and
     * for {@link #validateDaily} itself). Each daily file is formatted and parsed back.
     */
    public static Result validateDailyPlanned(Git git, String manifestText, SortedMap<Integer, DailyFile> planned,
                                              Config config) throws IOException {
        List<String> problems = new ArrayList<>();
        Manifest manifest;
        try {
            manifest = Manifest.parse(manifestText, config.slotLimit());
        } catch (IllegalArgumentException e) {
            throw new ValidationException(List.of(e.getMessage()));
        }
        long total = manifestText.getBytes(StandardCharsets.UTF_8).length;
        if (total > config.maxStagedFileSize()) {
            problems.add(Manifest.FILE_NAME + " is " + total + " bytes, over the file limit of " + config.maxStagedFileSize());
        }
        int count = 1;
        SortedMap<Integer, DailyFile> daily = new TreeMap<>();
        for (DailyFile f : planned.values()) {
            byte[] bytes = f.format().getBytes(StandardCharsets.UTF_8);
            try {
                DailyFile back = DailyFile.parse(f.year(), new String(bytes, StandardCharsets.UTF_8));
                if (!back.equals(f)) problems.add(DailyFile.fileName(f.year()) + " doesn't read back as written");
                daily.put(f.year(), back);
            } catch (IllegalArgumentException e) {
                problems.add(e.getMessage());
            }
            if (bytes.length > config.maxStagedFileSize()) {
                problems.add(DailyFile.fileName(f.year()) + " is " + bytes.length
                        + " bytes, over the file limit of " + config.maxStagedFileSize());
            }
            total += bytes.length;
            count++;
        }
        checkDaily(manifest, daily, problems);
        if (!problems.isEmpty()) throw new ValidationException(problems);
        RepoState state = new RepoState(Manifest.empty(), new TreeMap<>(), new TreeSet<>(), daily);
        return finish(git, config, state, count, total);
    }

    /**
     * Checks every blob in the index (what the next commit will contain) against
     * {@link Config#maxStagedFileSize()}. Call it after {@code git add}, right before {@code git commit}.
     */
    public static void checkStaged(Git git, long maxSize) throws IOException {
        checkStaged(git, maxSize, List.of());
    }

    /**
     * Like {@link #checkStaged(Git, long)}, limited to the index entries under {@code pathspecs} (all of them if empty).
     * Daily mode uses it so a sparse or partial checkout never has to look at {@code d/}'s blobs.
     */
    public static void checkStaged(Git git, long maxSize, List<String> pathspecs) throws IOException {
        // "<mode> <object> <stage>\t<path>\0" per index entry.
        List<String> paths = new ArrayList<>();
        StringBuilder objects = new StringBuilder();
        List<String> args = new ArrayList<>(List.of("ls-files", "-s", "-z"));
        if (!pathspecs.isEmpty()) {
            args.add("--");
            args.addAll(pathspecs);
        }
        for (String entry : git.run(args.toArray(String[]::new)).split("\0")) {
            if (entry.isEmpty()) continue;
            int tab = entry.indexOf('\t');
            String[] meta = entry.substring(0, tab).split(" ");
            if (meta[0].equals("160000")) continue; // a submodule: no blob
            paths.add(entry.substring(tab + 1));
            objects.append(meta[1]).append('\n');
        }
        if (paths.isEmpty()) return;
        String out = git.run(objects.toString().getBytes(StandardCharsets.UTF_8),
                "cat-file", "--batch-check=%(objectsize)");
        String[] sizes = out.split("\n");
        if (sizes.length != paths.size()) {
            throw new IOException("git cat-file returned " + sizes.length + " sizes for " + paths.size() + " objects");
        }
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < sizes.length; i++) {
            long size;
            try {
                size = Long.parseLong(sizes[i].strip());
            } catch (NumberFormatException e) {
                throw new IOException("git cat-file: unexpected output for " + paths.get(i) + ": " + sizes[i]);
            }
            if (size > maxSize) {
                problems.add("staged " + paths.get(i) + " is " + size + " bytes, over the file limit of " + maxSize);
            }
        }
        if (!problems.isEmpty()) throw new ValidationException(problems);
    }

    /** The repo's packed size in bytes ({@code size-pack} of {@code git count-objects -v}), or -1 if not reported. */
    public static long packedSize(Git git) throws IOException {
        for (String line : git.run("count-objects", "-v").split("\n")) {
            if (line.startsWith("size-pack:")) {
                try {
                    return Long.parseLong(line.substring("size-pack:".length()).strip()) * 1024;
                } catch (NumberFormatException e) {
                    return -1;
                }
            }
        }
        return -1;
    }

    private static Result finish(Git git, Config config, RepoState state, int count, long total) throws IOException {
        List<String> warnings = new ArrayList<>();
        long packed = packedSize(git);
        if (packed > config.packedSizeWarning()) {
            warnings.add("packed git size is " + packed + " bytes, over " + config.packedSizeWarning()
                    + " (GitHub recommends repos stay under 1 GB, history included)");
        }
        int puzzles = 0;
        for (SlotFile f : state.files().values()) puzzles += f.puzzleCount();
        int dailyPuzzles = 0;
        for (DailyFile f : state.daily().values()) dailyPuzzles += f.lines().size();
        return new Result(state.files().size(), puzzles, state.daily().size(), dailyPuzzles, count, total, packed, warnings);
    }

    /** Slots listed by other manifest keys: the file must exist and start with a {@code #} format line. */
    private static void checkOtherSlots(Path repoDir, Manifest manifest, List<String> problems) throws IOException {
        for (int slot : manifest.reservedSlots()) {
            Path file = repoDir.resolve(SlotFile.fileName(slot));
            if (!Files.isRegularFile(file)) {
                problems.add(SlotFile.fileName(slot) + " is listed in m.txt but missing");
                continue;
            }
            byte[] head;
            try (var in = Files.newInputStream(file)) {
                head = in.readNBytes(1);
            }
            if (head.length == 0 || head[0] != '#') {
                problems.add(SlotFile.fileName(slot) + " doesn't start with a '#' format line");
            }
        }
    }

    /**
     * Daily files: none is empty, no id is on two days across years, and the manifest's {@code daily} line matches
     * the years present. (Each file's own checks, year, order, blank lines and ids, are done when it's parsed.)
     */
    private static void checkDaily(Manifest manifest, SortedMap<Integer, DailyFile> daily, List<String> problems) {
        Map<String, LocalDate> seen = new HashMap<>();
        for (DailyFile f : daily.values()) {
            if (f.lines().isEmpty()) problems.add(DailyFile.fileName(f.year()) + " has no puzzles");
            for (DailyPuzzle d : f.lines()) {
                LocalDate prev = seen.putIfAbsent(d.id(), d.date());
                if (prev != null) {
                    problems.add("daily puzzle " + d.id() + " appears twice: " + prev + " and " + d.date());
                }
            }
        }
        Manifest.DailyRange want = daily.isEmpty() ? null : new Manifest.DailyRange(daily.firstKey(), daily.lastKey());
        Manifest.DailyRange have = manifest.daily();
        if (want == null && have != null) {
            problems.add(Manifest.FILE_NAME + " says 'daily " + have + "' but there are no daily files");
        } else if (want != null && have == null) {
            problems.add(Manifest.FILE_NAME + " has no 'daily' line, but daily files cover " + want);
        } else if (want != null && !want.equals(have)) {
            problems.add(Manifest.FILE_NAME + " says 'daily " + have + "' but the daily files cover " + want);
        }
    }

    private static void checkDuplicateIds(Map<Integer, SlotFile> files, List<String> problems) {
        Map<String, Integer> seen = new HashMap<>();
        for (SlotFile f : files.values()) {
            for (StoredPuzzle p : f.lines()) {
                Integer prev = seen.putIfAbsent(p.id(), f.slot());
                if (prev != null) {
                    problems.add("puzzle " + p.id() + " appears twice: " + SlotFile.fileName(prev)
                            + " and " + SlotFile.fileName(f.slot()));
                }
            }
        }
    }

    private static void checkBudget(long total, Config config, List<String> problems) {
        if (total > config.publishedSizeBudget()) {
            problems.add("published size " + total + " bytes is over the budget of " + config.publishedSizeBudget());
        }
    }
}
