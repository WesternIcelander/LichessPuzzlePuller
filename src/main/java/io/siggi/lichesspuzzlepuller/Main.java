package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/**
 * Builds the static Lichess puzzle repository (see PLAN.md) read by the VRChat chess prefab
 * <a href="https://github.com/WesternIcelander/UdonChessBoard">UdonChessBoard</a>.
 */
public class Main {
    public static void main(String[] args) {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println(Options.USAGE);
            System.exit(2);
            return;
        }
        if (!Files.isDirectory(options.repositoryDir())) {
            System.err.println("Not a directory: " + options.repositoryDir());
            System.exit(2);
            return;
        }
        Config config = Config.defaults();
        System.out.println("Repository: " + options.repositoryDir().toAbsolutePath().normalize()
                + (options.daily() ? " [daily]" : "")
                + (options.offline() ? " [offline]" : "")
                + (options.noPush() ? " [no-push]" : "")
                + (options.dryRun() ? " [dry-run]" : ""));
        System.out.println("Slot limit: " + config.slotLimit());
        try {
            if (options.daily()) runDaily(options, config, new DailyMode());
            else run(options, config);
        } catch (IOException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    /** Daily mode (PLAN.md §3 Daily puzzles): touches only {@code m.txt}'s {@code daily} line and {@code daily/}. */
    static DailyMode.Result runDaily(Options options, Config config, DailyMode mode) throws IOException {
        DailyMode.Result r = mode.run(new Git(options.repositoryDir()), config, options.dryRun(), options.noPush());
        if (!r.ignore().addedLines().isEmpty()) {
            System.out.println((options.dryRun() ? "Would add to .gitignore: " : "Added to .gitignore: ")
                    + String.join(" ", r.ignore().addedLines()) + (r.ignore().committed() ? " (committed)" : ""));
        }
        System.out.println("Daily " + r.today() + ": " + (options.dryRun() && r.added() != null ? "would be " : "")
                + r.describe());
        if (r.added() != null) System.out.println("  " + r.added().toLine());
        for (String w : r.validated().warnings()) System.out.println("Warning: " + w);
        System.out.println("Validated" + (options.dryRun() ? " (planned)" : "") + ": " + r.validated().describe());
        if (r.published() != null) System.out.println("Commit: " + r.published().describe());
        else if (r.added() != null) System.out.println("Commit: dry run, would commit \""
                + DailyMode.commitMessage(r.today()) + "\"" + (options.noPush() ? "" : " and push"));
        return r;
    }

    static void run(Options options, Config config) throws IOException {
        run(options, config, new SourceDownloader());
    }

    /**
     * Monthly mode. Returns {@code false} if it stopped early because {@code HEAD}'s {@code Last-Modified} equals
     * {@code m.txt}'s {@code source} timestamp (§9 step A23): then nothing is downloaded or read, only the static
     * files are refreshed ({@link Writer#writeStatic}) and committed if they changed (§9 step B3), and the push runs
     * (unless {@code --no-push} or {@code --dry-run}), like any other no-op.
     */
    static boolean run(Options options, Config config, SourceDownloader downloader) throws IOException {
        Git git = new Git(options.repositoryDir());
        // §4.2 step 5: before any download or commit.
        GitignoreGuard.Result ignore = GitignoreGuard.ensure(git, options.dryRun());
        if (!ignore.addedLines().isEmpty()) {
            System.out.println((options.dryRun() ? "Would add to .gitignore: " : "Added to .gitignore: ")
                    + String.join(" ", ignore.addedLines())
                    + (ignore.committed() ? " (committed)" : ""));
        }
        // §9 step A23: if m.txt was built from the DB that HEAD reports, there's nothing to do. Only m.txt is read,
        // so a daily check costs one HEAD request, even without a local .zst.
        SourceDownloader.Remote remote = null;
        if (!options.offline()) {
            Optional<Instant> built = Writer.sourceInstant(
                    RepoStateReader.readManifest(options.repositoryDir(), config.slotLimit()).source());
            remote = downloader.head();
            if (built.isPresent() && built.get().equals(remote.lastModified().truncatedTo(ChronoUnit.SECONDS))) {
                System.out.println("Source: " + remote.lastModified() + ", same as " + Manifest.FILE_NAME
                        + "'s source; nothing to do but the static files");
                // §9 step B3: the static files (index.html, README.md, .nojekyll, the workflow) are still refreshed,
                // so a change to them goes out without waiting for a new DB. They don't need d/ or the CSV.
                List<String> statics = Writer.writeStatic(options.repositoryDir(), !options.keepWorkflow(),
                        options.dryRun());
                System.out.println("Output: " + (options.dryRun() ? "would write " : "wrote ")
                        + (statics.isEmpty() ? "no static files" : String.join(", ", statics)));
                if (options.dryRun()) {
                    System.out.println("Commit: dry run, " + (statics.isEmpty() ? "nothing to commit"
                            : "would commit \"" + Publisher.STATIC_COMMIT_MESSAGE + "\""
                            + (options.noPush() ? "" : " and push")));
                } else {
                    Publisher.Result published = Publisher.publish(git, Publisher.STATIC_COMMIT_MESSAGE,
                            config.maxStagedFileSize(), options.noPush(), statics);
                    System.out.println("Commit: " + published.describe());
                }
                return false;
            }
        }
        // §4.2: the repo itself is the state. Read it first so a broken repo fails before any download.
        RepoState state = RepoStateReader.read(options.repositoryDir(), config.slotLimit());
        System.out.println(state.isEmpty() ? "Published: nothing yet (first build)"
                : "Published: " + state.bands().size() + " bands, " + state.files().size() + " slot files, "
                + state.index().size() + " puzzles"
                + (state.daily().isEmpty() ? "" : ", " + state.dailyIndex().size() + " daily puzzles in "
                + state.daily().size() + " years")
                + (state.orphanSlots().isEmpty() ? "" : ", " + state.orphanSlots().size() + " orphan slot files"));
        // §4.2 step 1: fetch the source unless it's up to date (or --offline).
        SourceDownloader.Result source = options.offline()
                ? downloader.fetch(options.repositoryDir(), true)
                : downloader.fetch(options.repositoryDir(), remote);
        System.out.println("Source: " + source.file().getFileName() + ", " + source.size() + " bytes, "
                + source.lastModified() + (source.downloaded() ? " (downloaded)"
                : options.offline() ? " (offline, local file)" : " (up to date)"));
        // §4.2 step 1: decompress unless the CSV is at least as new as the .zst.
        if (!Decompressor.isUpToDate(options.repositoryDir().resolve(Decompressor.FILE_NAME),
                Files.getLastModifiedTime(source.file()).toInstant())) {
            System.out.println("Decompressing " + source.file().getFileName() + "...");
        }
        Decompressor.Result csv = Decompressor.ensure(options.repositoryDir(), source.file());
        System.out.println("CSV: " + csv.file().getFileName() + ", " + csv.size() + " bytes"
                + (csv.decompressed() ? " (decompressed)" : " (up to date)"));
        // §9 step 8: bands are computed on the first build, and read from m.txt (frozen) after that.
        List<BandLayout.Range> bands;
        if (state.bands().isEmpty()) {
            BandLayout.Histogram histogram = new BandLayout.Histogram(config);
            PuzzleCsvReader.Counts counts = PuzzleCsvReader.forEach(csv.file(), histogram::add);
            System.out.println("Read " + counts.puzzles() + " puzzles (" + counts.skipped() + " skipped)");
            for (String s : counts.skipSamples()) System.out.println("  skipped " + s);
            bands = BandLayout.forState(state, config, histogram);
            System.out.println("Band layout (new): " + bands.size() + " bands, " + describe(bands, config.bandWidth()));
        } else {
            bands = BandLayout.forState(state, config, null);
            System.out.println("Band layout (published, frozen): " + bands.size() + " bands, " + describe(bands, config.bandWidth()));
        }
        // §4.2 steps 3–4: keep, remove, move and fill, in one more pass over the CSV.
        Planner planner = new Planner(state, bands, config);
        // §3 Daily puzzles: the daily history comes from the same pass.
        DailyHistory history = new DailyHistory(state, Puzzle.utcDay(source.lastModified()), config);
        PuzzleCsvReader.Counts counts = PuzzleCsvReader.forEach(csv.file(), p -> {
            planner.add(p);
            history.add(p);
        });
        if (!state.bands().isEmpty()) {
            System.out.println("Read " + counts.puzzles() + " puzzles (" + counts.skipped() + " skipped)");
            for (String s : counts.skipSamples()) System.out.println("  skipped " + s);
        }
        Planner.Plan plan = planner.finish();
        DailyHistory.Result daily = history.finish();
        RepoState newState = plan.state().withDaily(daily.daily());
        System.out.println("Plan: " + plan.summary().totals());
        System.out.println("Plan: " + plan.changedSlots().size() + " slot files change"
                + (plan.manifestChanged() ? ", bands/slots change" : "")
                + (plan.summary().outsideBands() == 0 ? "" : ", " + plan.summary().outsideBands() + " puzzles rated outside every band"));
        System.out.println("Daily: " + daily.summary().describe() + "; now " + newState.dailyIndex().size()
                + " daily puzzles" + (daily.changed() ? "" : " (unchanged)"));
        // §4.2 step 6: write only what changed, delete retired slot files. --dry-run writes nothing.
        Writer.Result written = Writer.write(options.repositoryDir(), newState,
                Writer.sourceValue(source.lastModified()), LocalDate.now(ZoneOffset.UTC), options.dryRun(),
                !options.keepWorkflow());
        System.out.println("Output: " + written.describe());
        // §4.2 step 7: validate before committing; any failure aborts. --dry-run checks the plan in memory.
        Validator.Result valid = options.dryRun()
                ? Validator.validatePlanned(git, newState, written.manifest(), config)
                : Validator.validateRepo(git, config);
        for (String w : valid.warnings()) System.out.println("Warning: " + w);
        System.out.println("Validated" + (options.dryRun() ? " (planned)" : "") + ": " + valid.describe());
        // §4.2 step 8: one normal commit on top, then push (unless --no-push). Never force-push.
        String message = Publisher.commitMessage(source.lastModified());
        System.out.println("Summary per band:");
        for (String line : bandTable(plan.summary())) System.out.println("  " + line);
        System.out.println("  total: " + plan.summary().totals());
        if (options.dryRun()) {
            System.out.println("Commit: dry run, would commit \"" + message + "\"" + (options.noPush() ? "" : " and push"));
            return true;
        }
        Publisher.Result published = Publisher.publish(git, message, config.maxStagedFileSize(), options.noPush());
        System.out.println("Commit: " + published.describe());
        return true;
    }

    /** One line per band, with the header first. Zero counts are shown as {@code .} so changes stand out. */
    static List<String> bandTable(Planner.Summary summary) {
        String format = "%-9s %-5s %-3s %8s %8s %8s %8s %8s %8s %8s %6s %8s %6s %6s";
        List<String> lines = new java.util.ArrayList<>();
        lines.add(String.format(format, "band", "floor", "", "kept", "rating", "content", "removed",
                "movedIn", "movedOut", "added", "slots+", "puzzles", "files", "budget"));
        for (Planner.BandSummary b : summary.bands()) {
            lines.add(String.format(format, b.lo() + "-" + b.hi(), "L" + b.floorLevel(), b.isNew() ? "new" : "",
                    n(b.kept()), n(b.ratingUpdated()), n(b.contentUpdated()), n(b.removed()), n(b.movedIn()),
                    n(b.movedOut()), n(b.added()), n(b.newSlots()), n(b.puzzles()), n(b.files()), n(b.budgetFiles())));
        }
        return lines;
    }

    private static String n(int v) {
        return v == 0 ? "." : Integer.toString(v);
    }

    /** E.g. {@code 300-649, 650-699, …, 2800-3349}: the edges and the widened bands. */
    private static String describe(List<BandLayout.Range> bands, int width) {
        if (bands.isEmpty()) return "none";
        StringBuilder sb = new StringBuilder();
        BandLayout.Range first = bands.getFirst(), last = bands.getLast();
        sb.append("ratings ").append(first.lo()).append('-').append(last.hi());
        List<String> wide = bands.stream().filter(b -> b.hi() - b.lo() + 1 != width)
                .map(b -> b.lo() + "-" + b.hi()).toList();
        if (!wide.isEmpty()) sb.append(", not ").append(width).append(" wide: ").append(String.join(" ", wide));
        return sb.toString();
    }
}
