package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Keeps the Lichess source data out of the output repository's git history (PLAN.md §4.2 step 5).
 * <p>
 * Ensures {@code .gitignore} in the repository root contains the exact lines {@link #REQUIRED_LINES}.
 * Missing lines are appended (the file is created if absent); existing content is kept as is.
 * If anything was appended, {@code .gitignore} alone is committed as {@link #COMMIT_MESSAGE},
 * before anything else is committed.
 */
public final class GitignoreGuard {
    public static final List<String> REQUIRED_LINES = List.of("/*.csv", "/*.zst", "/*.part");
    public static final String COMMIT_MESSAGE = "Ignore Lichess source data";
    static final String FILE_NAME = ".gitignore";

    private GitignoreGuard() {
    }

    /**
     * Outcome of the guard.
     *
     * @param addedLines lines that were missing (and, unless dry-run, appended)
     * @param committed  whether a commit of {@code .gitignore} was made
     */
    public record Result(List<String> addedLines, boolean committed) {
        public Result {
            addedLines = List.copyOf(addedLines);
        }
    }

    /** Lines from {@link #REQUIRED_LINES} that {@code content} lacks, in order. */
    static List<String> missingLines(String content) {
        Set<String> present = new HashSet<>();
        for (String line : content.split("\n", -1)) {
            present.add(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
        }
        List<String> missing = new ArrayList<>();
        for (String required : REQUIRED_LINES) {
            if (!present.contains(required)) missing.add(required);
        }
        return missing;
    }

    /**
     * Runs the guard on the repository checkout at {@code git.workTree()}.
     *
     * @param dryRun if true, only report the missing lines; write and commit nothing
     */
    public static Result ensure(Git git, boolean dryRun) throws IOException {
        Path file = git.workTree().resolve(FILE_NAME);
        String content = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        List<String> missing = missingLines(content);
        if (missing.isEmpty() || dryRun) {
            return new Result(missing, false);
        }

        StringBuilder sb = new StringBuilder(content);
        if (!content.isEmpty() && !content.endsWith("\n")) sb.append('\n');
        for (String line : missing) sb.append(line).append('\n');
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);

        git.run("add", "--", FILE_NAME);
        // --only commits just .gitignore, even if other changes happen to be staged.
        git.run("commit", "--quiet", "--only", "-m", COMMIT_MESSAGE, "--", FILE_NAME);
        return new Result(missing, true);
    }
}
