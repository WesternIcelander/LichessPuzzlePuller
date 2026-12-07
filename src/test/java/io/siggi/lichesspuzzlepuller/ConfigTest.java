package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ConfigTest {
    @Test
    void defaultsMatchPlan() {
        Config c = Config.defaults();
        assertEquals(40000, c.slotLimit());
        assertEquals(500_000_000L, c.publishedSizeBudget());
        assertEquals(700_000_000L, c.packedSizeWarning());
        assertEquals(1_000_000L, c.maxStagedFileSize());
        assertEquals(50, c.bandWidth());
        assertEquals(200, c.fileTarget());
        assertEquals(150, c.avgFilesPerBand());
        assertEquals(300, c.maxFilesPerBand());
        assertEquals(20, c.minFilesPerBand());
        assertEquals(new Config.Floor(50, 200, 100), c.floor());
        assertFalse(c.relaxedFloors().isEmpty());
        assertEquals(25, c.bandDriftMargin());
        assertEquals(25, c.ratingRewriteMargin());
        assertEquals(60_000, c.maxPuzzlesPerBand());
        assertEquals(4_000, c.minPuzzlesPerBand());
    }

    @Test
    void relaxedFloorsOnlyLoosen() {
        Config c = Config.defaults();
        Config.Floor prev = c.floor();
        for (Config.Floor f : c.relaxedFloors()) {
            assertTrue(f.minPopularity() <= prev.minPopularity());
            assertTrue(f.minPlays() <= prev.minPlays());
            assertTrue(f.maxRatingDeviation() >= prev.maxRatingDeviation());
            assertNotEquals(prev, f);
            prev = f;
        }
    }
}
