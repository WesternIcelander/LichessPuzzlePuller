package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GitignoreGuardTest {
    @TempDir
    Path dir;
    Git git;

    @BeforeEach
    void initRepo() throws IOException {
        git = new Git(dir);
        git.run("init", "--quiet");
        git.run("config", "user.name", "Test");
        git.run("config", "user.email", "test@example.invalid");
        git.run("config", "commit.gpgsign", "false");
        git.run("config", "core.hooksPath", "/dev/null");
    }

    private int commitCount() throws IOException {
        Git.Result r = git.runUnchecked("rev-list", "--count", "HEAD");
        return r.ok() ? Integer.parseInt(r.stdout().strip()) : 0;
    }

    private String read() throws IOException {
        return Files.readString(dir.resolve(".gitignore"));
    }

    @Test
    void createsMissingFileAndCommitsIt() throws IOException {
        GitignoreGuard.Result r = GitignoreGuard.ensure(git, false);
        assertEquals(GitignoreGuard.REQUIRED_LINES, r.addedLines());
        assertTrue(r.committed());
        assertEquals("/*.csv\n/*.zst\n/*.part\n", read());
        assertEquals(1, commitCount());
        assertEquals(GitignoreGuard.COMMIT_MESSAGE, git.run("log", "-1", "--format=%s").strip());
        assertEquals(".gitignore", git.run("show", "--name-only", "--format=", "HEAD").strip());
        assertEquals("", git.run("status", "--porcelain").strip());
    }

    @Test
    void appendsOnlyMissingLinesAndKeepsExistingContent() throws IOException {
        Files.writeString(dir.resolve(".gitignore"), "# mine\n*.tmp\n/*.zst");
        GitignoreGuard.Result r = GitignoreGuard.ensure(git, false);
        assertEquals(List.of("/*.csv", "/*.part"), r.addedLines());
        assertEquals("# mine\n*.tmp\n/*.zst\n/*.csv\n/*.part\n", read());
        assertEquals(1, commitCount());
    }

    @Test
    void nothingMissingMeansNoWriteAndNoCommit() throws IOException {
        String content = "/*.part\r\n/*.csv\r\nfoo\r\n/*.zst\r\n";
        Files.writeString(dir.resolve(".gitignore"), content);
        GitignoreGuard.Result r = GitignoreGuard.ensure(git, false);
        assertEquals(List.of(), r.addedLines());
        assertFalse(r.committed());
        assertEquals(content, read());
        assertEquals(0, commitCount());
    }

    @Test
    void similarButNotExactLinesDoNotCount() {
        assertEquals(GitignoreGuard.REQUIRED_LINES,
                GitignoreGuard.missingLines("*.csv\n/*.zst \n# /*.part\n"));
    }

    @Test
    void commitsOnlyGitignoreEvenWithOtherChangesStaged() throws IOException {
        Files.writeString(dir.resolve("a.txt"), "a");
        git.run("add", "a.txt");
        git.run("commit", "--quiet", "-m", "first");
        Files.writeString(dir.resolve("a.txt"), "changed");
        Files.writeString(dir.resolve("b.txt"), "b");
        git.run("add", "a.txt", "b.txt");
        Files.writeString(dir.resolve("data.csv"), "x");

        GitignoreGuard.Result r = GitignoreGuard.ensure(git, false);
        assertTrue(r.committed());
        assertEquals(2, commitCount());
        assertEquals(".gitignore", git.run("show", "--name-only", "--format=", "HEAD").strip());
        // The other staged changes are still staged, not committed; the CSV is ignored.
        String status = git.run("status", "--porcelain");
        assertTrue(status.contains("M  a.txt"), status);
        assertTrue(status.contains("A  b.txt"), status);
        assertFalse(status.contains("data.csv"), status);
    }

    @Test
    void rerunIsNoOp() throws IOException {
        GitignoreGuard.ensure(git, false);
        GitignoreGuard.Result r = GitignoreGuard.ensure(git, false);
        assertFalse(r.committed());
        assertEquals(List.of(), r.addedLines());
        assertEquals(1, commitCount());
    }

    @Test
    void dryRunWritesAndCommitsNothing() throws IOException {
        GitignoreGuard.Result r = GitignoreGuard.ensure(git, true);
        assertEquals(GitignoreGuard.REQUIRED_LINES, r.addedLines());
        assertFalse(r.committed());
        assertFalse(Files.exists(dir.resolve(".gitignore")));
        assertEquals(0, commitCount());
    }
}
