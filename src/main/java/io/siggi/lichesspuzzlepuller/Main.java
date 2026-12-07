package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.nio.file.Files;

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
        // Remaining pipeline steps (PLAN.md §9) are added here as they are implemented.
    }
}
