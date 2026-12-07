package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PublisherTest {
    private static final String MSG = "Update puzzles from Lichess DB 2026-12";
    private static final long MAX = 1_000_000;

    @TempDir
    Path tmp;
    Path work;
    Path remote;
    Git git;

    @BeforeEach
    void initRepos() throws IOException {
        remote = tmp.resolve("remote.git");
        work = tmp.resolve("work");
        Files.createDirectories(work);
        new Git(tmp).run("init", "--quiet", "--bare", "--initial-branch=main", remote.toString());
        git = init(work);
        git.run("remote", "add", "origin", remote.toString());
    }

    private static Git init(Path dir) throws IOException {
        Git g = new Git(dir);
        g.run("init", "--quiet", "--initial-branch=main");
        g.run("config", "user.name", "Test");
        g.run("config", "user.email", "test@example.invalid");
        g.run("config", "commit.gpgsign", "false");
        g.run("config", "core.hooksPath", "/dev/null");
        return g;
    }

    private int commitCount(Git g, String rev) throws IOException {
        Git.Result r = g.runUnchecked("rev-list", "--count", rev);
        return r.ok() ? Integer.parseInt(r.stdout().strip()) : 0;
    }

    private String remoteHead() throws IOException {
        Git.Result r = new Git(remote).runUnchecked("rev-parse", "--verify", "--quiet", "refs/heads/main");
        return r.ok() ? r.stdout().strip() : null;
    }

    private void write(String path, String content) throws IOException {
        Path p = work.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    @Test
    void commitMessageUsesUtcMonthOfSource() {
        assertEquals(MSG, Publisher.commitMessage(Instant.parse("2026-12-01T00:00:00Z")));
        assertEquals("Update puzzles from Lichess DB 2026-11", Publisher.commitMessage(Instant.parse("2026-11-30T23:59:59Z")));
    }

    @Test
    void firstRunCommitsEverythingAndPushesWithUpstream() throws IOException {
        write(".gitignore", "/*.csv\n");
        write("lichess_db_puzzle.csv", "ignored");
        write("m.txt", "#m1\n");
        write("d/00000.txt", "#v1\n");
        Publisher.Result r = Publisher.publish(git, MSG, MAX, false);
        assertTrue(r.committed());
        assertEquals(List.of(".gitignore", "d/00000.txt", "m.txt"), r.staged());
        assertEquals(MSG, git.run("log", "-1", "--format=%s").strip());
        assertEquals("origin/main", r.pushedTo());
        assertEquals(r.commit(), remoteHead());
        assertEquals("origin/main", git.run("rev-parse", "--abbrev-ref", "@{u}").strip());
        assertEquals("", git.run("ls-files", "lichess_db_puzzle.csv").strip());
        assertEquals("", git.run("status", "--porcelain").strip());
    }

    @Test
    void secondRunCommitsOnTopWithOnlyTheChanges() throws IOException {
        write("m.txt", "#m1\n");
        write("d/00000.txt", "#v1\na\n");
        write("d/00001.txt", "#v1\nb\n");
        Publisher.publish(git, "first", MAX, false);
        write("d/00000.txt", "#v1\nA\n");
        Files.delete(work.resolve("d/00001.txt"));
        write("d/00002.txt", "#v1\nc\n");
        Publisher.Result r = Publisher.publish(git, MSG, MAX, false);
        assertEquals(List.of("d/00000.txt", "d/00001.txt", "d/00002.txt"), r.staged());
        assertEquals(2, commitCount(git, "HEAD"));
        assertEquals(r.commit(), remoteHead());
        assertEquals(MSG, git.run("log", "-1", "--format=%s").strip());
    }

    @Test
    void nothingChangedMeansNoCommit() throws IOException {
        write("m.txt", "#m1\n");
        Publisher.publish(git, "first", MAX, false);
        Publisher.Result r = Publisher.publish(git, MSG, MAX, false);
        assertFalse(r.committed());
        assertEquals(List.of(), r.staged());
        assertEquals(1, commitCount(git, "HEAD"));
        assertEquals(git.run("rev-parse", "HEAD").strip(), remoteHead());
        assertTrue(r.describe().startsWith("nothing to commit"));
    }

    @Test
    void noPushCommitsButLeavesTheRemoteAlone() throws IOException {
        write("m.txt", "#m1\n");
        Publisher.Result r = Publisher.publish(git, MSG, MAX, true);
        assertTrue(r.committed());
        assertNull(r.pushedTo());
        assertNull(remoteHead());
        // A later run with nothing new still pushes the earlier commit.
        Publisher.Result later = Publisher.publish(git, MSG, MAX, false);
        assertFalse(later.committed());
        assertEquals(r.commit(), remoteHead());
    }

    @Test
    void emptyRepoWithNothingToCommitDoesNotPush() throws IOException {
        Publisher.Result r = Publisher.publish(git, MSG, MAX, false);
        assertFalse(r.committed());
        assertNull(r.pushedTo());
        assertNull(remoteHead());
    }

    @Test
    void oversizedFileAbortsBeforeCommitAndUnstages() throws IOException {
        write("m.txt", "#m1\n");
        write("d/00000.txt", "x".repeat(200));
        assertThrows(Validator.ValidationException.class, () -> Publisher.publish(git, MSG, 100, false));
        assertEquals(0, commitCount(git, "HEAD"));
        assertEquals("", git.run("ls-files", "--cached").strip());
        assertNull(remoteHead());

        // Same with an existing commit: HEAD stays, the index goes back to HEAD, the working tree is kept.
        Files.delete(work.resolve("d/00000.txt"));
        Publisher.publish(git, "first", 100, false);
        write("d/00001.txt", "x".repeat(200));
        assertThrows(Validator.ValidationException.class, () -> Publisher.publish(git, MSG, 100, false));
        assertEquals(1, commitCount(git, "HEAD"));
        assertEquals("", git.run("diff", "--cached", "--name-only").strip());
        assertTrue(Files.exists(work.resolve("d/00001.txt")));
    }

    @Test
    void rejectedPushFailsAndNeverForces() throws IOException {
        write("m.txt", "#m1\n");
        Publisher.publish(git, "first", MAX, false);
        // Someone else pushes a different commit on top.
        Path other = tmp.resolve("other");
        new Git(tmp).run("clone", "--quiet", remote.toString(), other.toString());
        Git otherGit = new Git(other);
        otherGit.run("config", "user.name", "Other");
        otherGit.run("config", "user.email", "other@example.invalid");
        otherGit.run("config", "commit.gpgsign", "false");
        otherGit.run("config", "core.hooksPath", "/dev/null");
        Files.writeString(other.resolve("x.txt"), "x");
        otherGit.run("add", "-A");
        otherGit.run("commit", "--quiet", "-m", "other");
        otherGit.run("push", "--quiet");
        String theirs = remoteHead();

        write("m.txt", "#m1\nchanged\n");
        IOException e = assertThrows(IOException.class, () -> Publisher.publish(git, MSG, MAX, false));
        assertTrue(e.getMessage().contains("push"), e.getMessage());
        assertEquals(theirs, remoteHead());
        assertEquals(2, commitCount(git, "HEAD")); // the local commit is kept
    }

    @Test
    void withoutOriginTheOnlyRemoteIsUsed() throws IOException {
        git.run("remote", "rename", "origin", "pages");
        write("m.txt", "#m1\n");
        Publisher.Result r = Publisher.publish(git, MSG, MAX, false);
        assertEquals("pages/main", r.pushedTo());
        assertEquals(r.commit(), remoteHead());
    }

    @Test
    void noRemoteIsAnErrorUnlessNoPush() throws IOException {
        git.run("remote", "remove", "origin");
        write("m.txt", "#m1\n");
        assertThrows(IOException.class, () -> Publisher.publish(git, MSG, MAX, false));
        assertEquals(1, commitCount(git, "HEAD")); // committed, then the push failed
        write("m.txt", "#m1\nmore\n");
        assertTrue(Publisher.publish(git, MSG, MAX, true).committed());
    }

    @Test
    void bandTableHasHeaderAndOneLinePerBand() {
        Planner.Summary s = new Planner.Summary(List.of(
                new Planner.BandSummary(500, 549, true, 0, 0, 0, 0, 0, 0, 0, 0, 400, 2, 400, 2, 3),
                new Planner.BandSummary(550, 599, false, 1, 390, 3, 0, 10, 0, 0, 5, 5, 0, 395, 2, 2)), 0);
        List<String> lines = Main.bandTable(s);
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).startsWith("band"));
        assertTrue(lines.get(1).startsWith("500-549   L0    new"), lines.get(1));
        assertTrue(lines.get(2).contains("390"), lines.get(2));
        assertFalse(lines.get(0).contains("holes"), lines.get(0));
    }
}
