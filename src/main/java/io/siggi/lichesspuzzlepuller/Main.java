package io.siggi.lichesspuzzlepuller;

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
        // Pipeline steps (PLAN.md §9) are added here as they are implemented.
    }
}
