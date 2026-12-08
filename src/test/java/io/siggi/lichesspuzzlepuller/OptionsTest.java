package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class OptionsTest {
    @Test
    void repositoryOnly() {
        Options o = Options.parse("repository");
        assertEquals(Path.of("repository"), o.repositoryDir());
        assertFalse(o.offline());
        assertFalse(o.noPush());
        assertFalse(o.dryRun());
        assertFalse(o.daily());
    }

    @Test
    void daily() {
        Options o = Options.parse("repo", "--daily", "--no-push");
        assertTrue(o.daily());
        assertTrue(o.noPush());
        assertThrows(IllegalArgumentException.class, () -> Options.parse("repo", "--daily", "--offline"));
    }

    @Test
    void keepWorkflow() {
        assertFalse(Options.parse("repo").keepWorkflow());
        assertTrue(Options.parse("repo", "--keep-workflow").keepWorkflow());
        assertThrows(IllegalArgumentException.class, () -> Options.parse("repo", "--daily", "--keep-workflow"));
    }

    @Test
    void allFlagsInAnyOrder() {
        Options o = Options.parse("--dry-run", "repo", "--no-push", "--offline");
        assertEquals(Path.of("repo"), o.repositoryDir());
        assertTrue(o.offline());
        assertTrue(o.noPush());
        assertTrue(o.dryRun());
    }

    @Test
    void missingRepository() {
        assertThrows(IllegalArgumentException.class, () -> Options.parse("--offline"));
        assertThrows(IllegalArgumentException.class, Options::parse);
    }

    @Test
    void unknownOption() {
        assertThrows(IllegalArgumentException.class, () -> Options.parse("repo", "--force"));
    }

    @Test
    void twoRepositories() {
        assertThrows(IllegalArgumentException.class, () -> Options.parse("a", "b"));
    }
}
