package io.siggi.lichesspuzzlepuller;

import java.nio.file.Path;

/**
 * Parsed command line: {@code <repositoryDir> [--daily] [--offline] [--no-push] [--dry-run] [--keep-workflow]}.
 *
 * @param repositoryDir the output repository checkout
 * @param offline       use the local source files without contacting Lichess
 * @param noPush        commit, but don't push
 * @param dryRun        print the summary and write nothing
 * @param daily         daily mode: record today's Lichess daily puzzle only (PLAN.md §3 Daily puzzles)
 * @param keepWorkflow  monthly mode: don't write {@link Writer#WORKFLOW}, even if it differs. The GitHub Action
 *                      passes it, because a push with its {@code GITHUB_TOKEN} that changes a workflow file is
 *                      rejected; the workflow file is only updated by a local run.
 */
public record Options(Path repositoryDir, boolean offline, boolean noPush, boolean dryRun, boolean daily,
                      boolean keepWorkflow) {

    public static final String USAGE = "Usage: java -jar LichessPuzzlePuller.jar <repositoryDir> [--daily] [--offline] [--no-push] [--dry-run] [--keep-workflow]";

    /** Monthly mode. */
    public Options(Path repositoryDir, boolean offline, boolean noPush, boolean dryRun) {
        this(repositoryDir, offline, noPush, dryRun, false, false);
    }

    public static Options parse(String... args) {
        Path repositoryDir = null;
        boolean offline = false;
        boolean noPush = false;
        boolean dryRun = false;
        boolean daily = false;
        boolean keepWorkflow = false;
        for (String arg : args) {
            switch (arg) {
                case "--offline" -> offline = true;
                case "--no-push" -> noPush = true;
                case "--dry-run" -> dryRun = true;
                case "--daily" -> daily = true;
                case "--keep-workflow" -> keepWorkflow = true;
                default -> {
                    if (arg.startsWith("-")) {
                        throw new IllegalArgumentException("Unknown option: " + arg);
                    }
                    if (repositoryDir != null) {
                        throw new IllegalArgumentException("Only one repository directory may be given");
                    }
                    if (arg.isEmpty()) {
                        throw new IllegalArgumentException("Repository directory must not be empty");
                    }
                    repositoryDir = Path.of(arg);
                }
            }
        }
        if (repositoryDir == null) {
            throw new IllegalArgumentException("Missing repository directory");
        }
        if (daily && offline) {
            throw new IllegalArgumentException("--daily needs the Lichess API, so it can't be used with --offline");
        }
        if (daily && keepWorkflow) {
            throw new IllegalArgumentException("--keep-workflow is for monthly mode; --daily never writes the workflow file");
        }
        return new Options(repositoryDir, offline, noPush, dryRun, daily, keepWorkflow);
    }
}
