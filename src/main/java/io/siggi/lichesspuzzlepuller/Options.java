package io.siggi.lichesspuzzlepuller;

import java.nio.file.Path;

/**
 * Parsed command line: {@code <repositoryDir> [--offline] [--no-push] [--dry-run]}.
 *
 * @param repositoryDir the output repository checkout
 * @param offline       use the local source files without contacting Lichess
 * @param noPush        commit, but don't push
 * @param dryRun        print the summary and write nothing
 */
public record Options(Path repositoryDir, boolean offline, boolean noPush, boolean dryRun) {

    public static final String USAGE = "Usage: java -jar LichessPuzzlePuller.jar <repositoryDir> [--offline] [--no-push] [--dry-run]";

    public static Options parse(String... args) {
        Path repositoryDir = null;
        boolean offline = false;
        boolean noPush = false;
        boolean dryRun = false;
        for (String arg : args) {
            switch (arg) {
                case "--offline" -> offline = true;
                case "--no-push" -> noPush = true;
                case "--dry-run" -> dryRun = true;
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
        return new Options(repositoryDir, offline, noPush, dryRun);
    }
}
