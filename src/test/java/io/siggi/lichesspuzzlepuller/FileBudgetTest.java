package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class FileBudgetTest {
    /** 200 puzzles per file, average 150, cap 300, minimum 20 (the defaults). */
    private static final Config C = Config.defaults();

    private static int[] none(int n) {
        return new int[n];
    }

    private static long files(int f) {
        return f * 200L;
    }

    @Test
    void defaultsAreAverage150Cap300Min20() {
        assertEquals(150, C.avgFilesPerBand());
        assertEquals(300, C.maxFilesPerBand());
        assertEquals(20, C.minFilesPerBand());
        assertEquals(200, C.fileTarget());
    }

    @Test
    void proportionalWhenNothingIsClamped() {
        long[] supply = {files(1000), files(2000), files(3000)};
        int[] b = FileBudget.allocate(supply, none(3), C);
        assertArrayEquals(new int[]{75, 150, 225}, b);
    }

    @Test
    void equalSupplyGivesTheAverage() {
        long[] supply = new long[10];
        Arrays.fill(supply, files(5000));
        int[] b = FileBudget.allocate(supply, none(10), C);
        for (int v : b) assertEquals(150, v);
    }

    @Test
    void clampedToCapAndMinimumAndRenormalized() {
        // One huge band, one tiny one, and two ordinary ones.
        long[] supply = {files(100_000), files(1000), files(30), files(1000)};
        int[] b = FileBudget.allocate(supply, none(4), C);
        assertEquals(300, b[0]); // hard cap
        assertEquals(20, b[2]);  // minimum (its supply can fill 30)
        assertEquals(b[1], b[3]);
        // What the capped band couldn't take goes to the others: total 600.
        assertEquals(600, Arrays.stream(b).sum());
        assertEquals(140, b[1]);
    }

    @Test
    void neverMoreFilesThanTheSupplyCanFill() {
        long[] supply = {files(5) + 1, files(100_000), files(100_000)};
        int[] b = FileBudget.allocate(supply, none(3), C);
        assertEquals(6, b[0]);   // below the minimum, but that's all it can fill
        assertEquals(222, b[1]); // the rest is shared out: 450 - 6 = 444
        assertEquals(222, b[2]);
        assertEquals(0, FileBudget.allocate(new long[]{0}, none(1), C)[0]);
    }

    @Test
    void aboutTheRightTotalOnARealisticShape() {
        // A bell-shaped supply over 52 bands, thin at both edges.
        int n = 52;
        long[] supply = new long[n];
        for (int i = 0; i < n; i++) {
            double x = (i - 26) / 10.0;
            supply[i] = (long) (150_000 * Math.exp(-x * x / 2)) + 3000;
        }
        int[] b = FileBudget.allocate(supply, none(n), C);
        int total = Arrays.stream(b).sum();
        assertEquals(n * 150, total);
        for (int i = 0; i < n; i++) {
            assertTrue(b[i] >= 15 && b[i] <= 300, "band " + i + ": " + b[i]); // 3000 puzzles fill only 15
            if (i > 0 && supply[i] > supply[i - 1]) assertTrue(b[i] >= b[i - 1]); // monotone in supply
        }
        assertTrue(b[26] > 150, "dense bands get more: " + b[26]);
        assertTrue(b[0] < 150, "edge bands get less: " + b[0]);
    }

    @Test
    void publishedBudgetOnlyGrows() {
        // Band 0 already has 250 files although its supply now merits far fewer; band 2 has more than the cap.
        long[] supply = {files(100), files(10_000), files(10_000)};
        int[] published = {250, 0, 320};
        int[] b = FileBudget.allocate(supply, published, C);
        assertEquals(250, b[0]);
        assertEquals(320, b[2]);
        assertTrue(b[1] >= 20 && b[1] <= 300);
        // A band whose budget would grow anyway is not held back by its file count.
        int[] grow = FileBudget.allocate(new long[]{files(10_000), files(10_000)}, new int[]{10, 0}, C);
        assertArrayEquals(new int[]{150, 150}, grow);
    }

    @Test
    void lowerBoundsAboveTheTotalWin() {
        int[] b = FileBudget.allocate(new long[]{files(1000), files(1000)}, new int[]{290, 280}, C);
        assertArrayEquals(new int[]{290, 280}, b);
    }

    @Test
    void deterministicAndEmpty() {
        long[] supply = {12345, 678901, 23456, 999999, 4321, 55555};
        assertArrayEquals(FileBudget.allocate(supply, none(6), C), FileBudget.allocate(supply.clone(), none(6), C));
        assertEquals(0, FileBudget.allocate(new long[0], new int[0], C).length);
    }

    @Test
    void configRejectsAverageOutsideMinAndMax() {
        Config d = Config.defaults();
        assertThrows(IllegalArgumentException.class, () -> new Config(d.slotLimit(), d.publishedSizeBudget(),
                d.packedSizeWarning(), d.maxStagedFileSize(), 50, 200, 301, 300, 20, d.floor(), d.relaxedFloors(),
                25, 25, 1));
        assertThrows(IllegalArgumentException.class, () -> new Config(d.slotLimit(), d.publishedSizeBudget(),
                d.packedSizeWarning(), d.maxStagedFileSize(), 50, 200, 19, 300, 20, d.floor(), d.relaxedFloors(),
                25, 25, 1));
    }
}
