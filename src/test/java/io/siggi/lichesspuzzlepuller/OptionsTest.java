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
