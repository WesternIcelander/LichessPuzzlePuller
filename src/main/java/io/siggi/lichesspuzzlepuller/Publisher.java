package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * §4.2 step 8: stages the output, makes one normal commit on top, and pushes it. Never force-pushes.
 * <p>
 * The tool knows no remote URL: it pushes to the current branch's upstream, or, if there is none yet, to
 * {@code origin} (or the only remote) and sets that as the upstream.
 */
public final class Publisher {
    /** Prefix of the puzzle commit's message; the source month follows. */
    public static final String COMMIT_PREFIX = "Update puzzles from Lichess DB ";
    /** Message of a commit that only refreshes the static files (monthly mode's early exit, §9 step B3). */
    public static final String STATIC_COMMIT_MESSAGE = "Update static files";

    private Publisher() {
    }

    /**
     * What happened.
     *
     * @param staged    paths whose staged state differs from {@code HEAD} (what the commit contains)
     * @param commit    the new commit's hash, or {@code null} if nothing was committed
     * @param message   the commit message (also set when nothing was committed)
     * @param pushedTo  {@code remote/branch} pushed to, or {@code null} if nothing was pushed
     * @param pushNote  why nothing was pushed, or {@code null}
     */
    public record Result(List<String> staged, String commit, String message, String pushedTo, String pushNote) {
        public Result {
            staged = List.copyOf(staged);
        }

        public boolean committed() {
            return commit != null;
        }

        /** One line, e.g. {@code committed 1a2b3c4 (12 files): Update puzzles … ; pushed to origin/main}. */
        public String describe() {
            StringBuilder sb = new StringBuilder();
            if (commit == null) sb.append("nothing to commit");
            else sb.append("committed ").append(commit, 0, Math.min(7, commit.length())).append(" (")
                    .append(staged.size()).append(staged.size() == 1 ? " file): " : " files): ").append(message);
            sb.append("; ").append(pushedTo != null ? "pushed to " + pushedTo : pushNote);
            return sb.toString();
        }
    }

    /** {@code Update puzzles from Lichess DB 2026-12}: the UTC month of the source's {@code Last-Modified}. */
    public static String commitMessage(Instant sourceLastModified) {
        return COMMIT_PREFIX + YearMonth.from(sourceLastModified.atZone(ZoneOffset.UTC));
    }

    /**
     * Stages everything not ignored ({@code git add -A}), checks the staged blobs against
     * {@code maxStagedFileSize}, commits if anything is staged, and pushes unless {@code noPush}.
     * <p>
     * If the staged check fails, the index is reset (the working tree is kept) and nothing is committed.
     * A push is attempted even when there was nothing new to commit, so an earlier {@code --no-push} run's
     * commits go out; it's skipped when the branch has no commits at all.
     *
     * @throws Validator.ValidationException if a staged file is too large
     * @throws IOException                   if git fails, including a rejected push
     */
    public static Result publish(Git git, String message, long maxStagedFileSize, boolean noPush) throws IOException {
        return publish(git, message, maxStagedFileSize, noPush, null);
    }

    /**
     * Like {@link #publish(Git, String, long, boolean)}, but if {@code paths} isn't {@code null}, only those paths are
     * staged, checked and committed ({@code git add -A -- paths}, {@code git commit -- paths}); nothing else in the index
     * or the work tree is looked at. An empty list commits nothing (the push still runs). Daily mode uses this, so it
     * works in a sparse checkout without {@code d/}.
     */
    public static Result publish(Git git, String message, long maxStagedFileSize, boolean noPush, List<String> paths)
            throws IOException {
        List<String> staged;
        String commit = null;
        if (paths == null) {
            git.run("add", "-A");
            try {
                Validator.checkStaged(git, maxStagedFileSize);
            } catch (Validator.ValidationException e) {
                unstage(git);
                throw e;
            }
            staged = stagedPaths(git, List.of());
            if (!staged.isEmpty()) {
                git.run("commit", "--quiet", "-m", message);
                commit = git.run("rev-parse", "HEAD").strip();
            }
        } else if (paths.isEmpty()) {
            staged = List.of();
        } else {
            git.run(withPaths(List.of("add", "-A"), paths));
            try {
                Validator.checkStaged(git, maxStagedFileSize, paths);
            } catch (Validator.ValidationException e) {
                if (hasHead(git)) git.run(withPaths(List.of("reset", "--quiet"), paths));
                else git.run(withPaths(List.of("rm", "-r", "--cached", "--quiet", "--ignore-unmatch"), paths));
                throw e;
            }
            staged = stagedPaths(git, paths);
            if (!staged.isEmpty()) {
                git.run(withPaths(List.of("commit", "--quiet", "-m", message), staged));
                commit = git.run("rev-parse", "HEAD").strip();
            }
        }
        if (noPush) return new Result(staged, commit, message, null, "not pushed (--no-push)");
        if (!hasHead(git)) return new Result(staged, commit, message, null, "nothing to push (no commits)");
        String pushedTo = push(git);
        return new Result(staged, commit, message, pushedTo, null);
    }

    /** Paths staged relative to {@code HEAD} (or all staged paths if there's no commit yet). */
    static List<String> stagedPaths(Git git) throws IOException {
        return stagedPaths(git, List.of());
    }

    /** {@link #stagedPaths(Git)} limited to {@code pathspecs} (all if empty). */
    static List<String> stagedPaths(Git git, List<String> pathspecs) throws IOException {
        List<String> base = hasHead(git)
                ? List.of("diff", "--cached", "--name-only", "-z", "--no-renames")
                : List.of("ls-files", "--cached", "-z");
        String out = git.run(pathspecs.isEmpty() ? base.toArray(String[]::new) : withPaths(base, pathspecs));
        List<String> paths = new ArrayList<>();
        for (String p : out.split("\0")) if (!p.isEmpty()) paths.add(p);
        return paths;
    }

    private static String[] withPaths(List<String> args, List<String> paths) {
        List<String> all = new ArrayList<>(args);
        all.add("--");
        all.addAll(paths);
        return all.toArray(String[]::new);
    }

    static boolean hasHead(Git git) throws IOException {
        return git.runUnchecked("rev-parse", "--verify", "--quiet", "HEAD").ok();
    }

    private static void unstage(Git git) throws IOException {
        if (hasHead(git)) git.run("reset", "--quiet");
        else git.run("rm", "-r", "--cached", "--quiet", "--ignore-unmatch", ".");
    }

    /** Pushes the current branch without force and returns {@code remote/branch}. */
    private static String push(Git git) throws IOException {
        Git.Result branchResult = git.runUnchecked("symbolic-ref", "--quiet", "--short", "HEAD");
        if (!branchResult.ok()) throw new IOException("not on a branch (detached HEAD); refusing to push");
        String branch = branchResult.stdout().strip();
        Git.Result upstream = git.runUnchecked("rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{u}");
        if (upstream.ok()) {
            git.run("push", "--quiet");
            return upstream.stdout().strip();
        }
        String remote = chooseRemote(git);
        git.run("push", "--quiet", "--set-upstream", remote, "refs/heads/" + branch + ":refs/heads/" + branch);
        return remote + "/" + branch;
    }

    private static String chooseRemote(Git git) throws IOException {
        List<String> remotes = git.run("remote").lines().map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (remotes.contains("origin")) return "origin";
        if (remotes.size() == 1) return remotes.getFirst();
        throw new IOException(remotes.isEmpty() ? "no git remote to push to (use --no-push)"
                : "the branch has no upstream and there is no 'origin' among the remotes " + remotes
                + "; set an upstream or use --no-push");
    }
}
