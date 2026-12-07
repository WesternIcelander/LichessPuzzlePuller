package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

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
                + (options.offline() ? " [offline]" : "")
                + (options.noPush() ? " [no-push]" : "")
                + (options.dryRun() ? " [dry-run]" : ""));
        System.out.println("Slot limit: " + config.slotLimit());
        try {
            run(options, config);
        } catch (IOException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }

    static void run(Options options, Config config) throws IOException {
        Git git = new Git(options.repositoryDir());
        // §4.2 step 5: before any download or commit.
        GitignoreGuard.Result ignore = GitignoreGuard.ensure(git, options.dryRun());
        if (!ignore.addedLines().isEmpty()) {
            System.out.println((options.dryRun() ? "Would add to .gitignore: " : "Added to .gitignore: ")
                    + String.join(" ", ignore.addedLines())
                    + (ignore.committed() ? " (committed)" : ""));
        }
        // §4.2: the repo itself is the state. Read it first so a broken repo fails before any download.
        RepoState state = RepoStateReader.read(options.repositoryDir(), config.slotLimit());
        System.out.println(state.isEmpty() ? "Published: nothing yet (first build)"
                : "Published: " + state.bands().size() + " bands, " + state.files().size() + " slot files, "
                + state.index().size() + " puzzles"
                + (state.orphanSlots().isEmpty() ? "" : ", " + state.orphanSlots().size() + " orphan slot files"));
        // §4.2 step 1: fetch the source unless it's up to date (or --offline).
        SourceDownloader.Result source = new SourceDownloader().fetch(options.repositoryDir(), options.offline());
        System.out.println("Source: " + source.file().getFileName() + ", " + source.size() + " bytes, "
                + source.lastModified() + (source.downloaded() ? " (downloaded)"
                : options.offline() ? " (offline, local file)" : " (up to date)"));
        // §4.2 step 1: decompress unless the CSV already matches the .zst.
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
        PuzzleCsvReader.Counts counts = PuzzleCsvReader.forEach(csv.file(), planner::add);
        if (!state.bands().isEmpty()) {
            System.out.println("Read " + counts.puzzles() + " puzzles (" + counts.skipped() + " skipped)");
            for (String s : counts.skipSamples()) System.out.println("  skipped " + s);
        }
        Planner.Plan plan = planner.finish();
        System.out.println("Plan: " + plan.summary().totals());
        System.out.println("Plan: " + plan.changedSlots().size() + " slot files change"
                + (plan.manifestChanged() ? ", bands/slots change" : "")
                + (plan.summary().outsideBands() == 0 ? "" : ", " + plan.summary().outsideBands() + " puzzles rated outside every band"));
        // §4.2 step 6: write only what changed, delete retired slot files. --dry-run writes nothing.
        Writer.Result written = Writer.write(options.repositoryDir(), plan.state(),
                Writer.sourceValue(source.lastModified()), LocalDate.now(ZoneOffset.UTC), options.dryRun());
        System.out.println("Output: " + written.describe());
        // §4.2 step 7: validate before committing; any failure aborts. --dry-run checks the plan in memory.
        Validator.Result valid = options.dryRun()
                ? Validator.validatePlanned(git, plan.state(), written.manifest(), config)
                : Validator.validateRepo(git, config);
        for (String w : valid.warnings()) System.out.println("Warning: " + w);
        System.out.println("Validated" + (options.dryRun() ? " (planned)" : "") + ": " + valid.describe());
        // Remaining pipeline steps (PLAN.md §9) are added here as they are implemented.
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
