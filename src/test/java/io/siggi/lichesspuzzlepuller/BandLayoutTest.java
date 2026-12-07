package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

class BandLayoutTest {
    /** Defaults, except a band needs only {@code min} puzzles (fileTarget 1). */
    private static Config config(int min) {
        Config d = Config.defaults();
        return new Config(d.slotLimit(), d.publishedSizeBudget(), d.packedSizeWarning(), d.maxStagedFileSize(),
                50, 1, Math.max(min, 250), Math.max(min, 250), min, d.floor(), d.relaxedFloors(),
                d.bandDriftMargin(), d.ratingRewriteMargin(), d.rankingSeed());
    }

    private static int seq;

    private static Puzzle good(int rating) {
        return new Puzzle("p" + (seq++), "8/8/8/8/8/8/8/K6k w - - 0 1", "a1a2 h1h2", rating, 80, 90, 1000, "x");
    }

    /** Passes only the loosest relaxed floor (RD 110, plays 150). */
    private static Puzzle relaxedOnly(int rating) {
        return new Puzzle("p" + (seq++), "8/8/8/8/8/8/8/K6k w - - 0 1", "a1a2 h1h2", rating, 110, 90, 150, "x");
    }

    private static Puzzle junk(int rating) {
        return new Puzzle("p" + (seq++), "8/8/8/8/8/8/8/K6k w - - 0 1", "a1a2 h1h2", rating, 300, 10, 5, "x");
    }

    private static BandLayout.Histogram hist(Config c, List<Puzzle> ps) {
        BandLayout.Histogram h = new BandLayout.Histogram(c);
        ps.forEach(h::add);
        return h;
    }

    private static void add(List<Puzzle> ps, int rating, int n) {
        for (int i = 0; i < n; i++) ps.add(good(rating));
    }

    private static void assertContiguous(List<BandLayout.Range> r) {
        for (int i = 1; i < r.size(); i++) assertEquals(r.get(i - 1).hi() + 1, r.get(i).lo(), r.toString());
    }

    @Test
    void denseDataGivesAligned50PointBands() {
        Config c = config(10);
        List<Puzzle> ps = new ArrayList<>();
        for (int lo = 1000; lo < 1200; lo += 50) add(ps, lo + 7, 10);
        List<BandLayout.Range> r = BandLayout.compute(c, hist(c, ps));
        assertEquals(List.of(new BandLayout.Range(1000, 1049), new BandLayout.Range(1050, 1099),
                new BandLayout.Range(1100, 1149), new BandLayout.Range(1150, 1199)), r);
    }

    @Test
    void thinEdgesAreWidenedUntilTheyMeetTheMinimum() {
        Config c = config(10);
        List<Puzzle> ps = new ArrayList<>();
        // bottom edge: 300..449 has 3+3+4 = 10 → one band; 450..499 is dense
        add(ps, 310, 3);
        add(ps, 360, 3);
        add(ps, 449, 4);
        add(ps, 450, 12);
        add(ps, 500, 40); // peak
        add(ps, 550, 12);
        // top edge: 600..649 has 6, 650..699 has 0, 700..749 has 2, 3100..3149 has 3 → widened from the top
        add(ps, 600, 6);
        add(ps, 700, 2);
        add(ps, 3149, 3);
        List<BandLayout.Range> r = BandLayout.compute(c, hist(c, ps));
        assertContiguous(r);
        assertEquals(new BandLayout.Range(300, 449), r.getFirst());
        assertEquals(new BandLayout.Range(450, 499), r.get(1));
        assertEquals(new BandLayout.Range(500, 549), r.get(2));
        // 600..3149 has only 11: the top is grouped from 3149 down until ≥ 10, i.e. 600..3149
        assertEquals(new BandLayout.Range(550, 599), r.get(3));
        assertEquals(new BandLayout.Range(600, 3149), r.get(4));
        assertEquals(5, r.size());
    }

    @Test
    void leftoverNextToThePeakJoinsTheCoreBand() {
        Config c = config(10);
        List<Puzzle> ps = new ArrayList<>();
        add(ps, 400, 10);
        add(ps, 450, 4); // can't close a band before the peak → joins the peak band
        add(ps, 500, 30); // peak
        add(ps, 550, 5); // likewise above
        add(ps, 600, 10);
        List<BandLayout.Range> r = BandLayout.compute(c, hist(c, ps));
        assertEquals(List.of(new BandLayout.Range(400, 449), new BandLayout.Range(450, 599),
                new BandLayout.Range(600, 649)), r);
    }

    @Test
    void relaxedFloorsCountTowardTheMinimumButJunkDoesNot() {
        Config c = config(10);
        List<Puzzle> ps = new ArrayList<>();
        for (int i = 0; i < 10; i++) ps.add(relaxedOnly(700));
        for (int i = 0; i < 100; i++) ps.add(junk(750));
        add(ps, 800, 50);
        List<BandLayout.Range> r = BandLayout.compute(c, hist(c, ps));
        // 700..749 meets the minimum via the relaxed floor; 750..799 (junk only) joins the peak band
        assertEquals(List.of(new BandLayout.Range(700, 749), new BandLayout.Range(750, 849)), r);
    }

    @Test
    void mixingLevelsDoesNotCountTwice() {
        Config c = config(10);
        List<Puzzle> ps = new ArrayList<>();
        // 5 normal + 4 relaxed-only = 9 at the loosest level: not enough on its own
        add(ps, 700, 5);
        for (int i = 0; i < 4; i++) ps.add(relaxedOnly(700));
        add(ps, 800, 50);
        List<BandLayout.Range> r = BandLayout.compute(c, hist(c, ps));
        assertEquals(List.of(new BandLayout.Range(700, 849)), r);
    }

    @Test
    void tooLittleDataGivesOneBandAndNoDataGivesNone() {
        Config c = config(100);
        List<Puzzle> ps = new ArrayList<>();
        add(ps, 900, 5);
        add(ps, 1234, 5);
        assertEquals(List.of(new BandLayout.Range(900, 1249)), BandLayout.compute(c, hist(c, ps)));
        assertEquals(List.of(), BandLayout.compute(c, hist(c, List.of(junk(1500)))));
    }

    @Test
    void everyBandMeetsTheMinimumOnRealisticShape() {
        Config c = config(50);
        List<Puzzle> ps = new ArrayList<>();
        // bell-ish: sparse edges, dense middle, with a hole
        for (int rating = 339; rating < 3300; rating += 7) {
            double x = (rating - 1600) / 500.0;
            int n = (int) Math.round(30 * Math.exp(-x * x));
            if (rating >= 2000 && rating < 2050) n = 0;
            add(ps, rating, n);
        }
        BandLayout.Histogram h = hist(c, ps);
        List<BandLayout.Range> r = BandLayout.compute(c, h);
        assertContiguous(r);
        int minRating = ps.stream().mapToInt(Puzzle::rating).min().orElseThrow();
        int maxRating = ps.stream().mapToInt(Puzzle::rating).max().orElseThrow();
        assertEquals(minRating / 50 * 50, r.getFirst().lo());
        assertEquals(maxRating / 50 * 50 + 49, r.getLast().hi());
        assertTrue(r.getFirst().hi() - r.getFirst().lo() > 50, "bottom edge is widened: " + r);
        assertTrue(r.getLast().hi() - r.getLast().lo() > 50, "top edge is widened: " + r);
        for (BandLayout.Range band : r) {
            long n = ps.stream().filter(p -> band.contains(p.rating())).count();
            assertTrue(n >= 50, band + " has " + n);
            assertEquals(0, band.lo() % 50);
            assertEquals(49, band.hi() % 50);
        }
        // the middle stays 50 wide
        assertTrue(r.stream().anyMatch(b -> b.equals(new BandLayout.Range(1600, 1649))));
        // deterministic
        assertEquals(r, BandLayout.compute(c, hist(c, ps.reversed())));
    }

    @Test
    void publishedBandsAreNeverRedrawn() {
        Config c = config(10);
        Manifest m = new Manifest("2026-12-07", "lichess_db_puzzle 2026-12", List.of(
                new Band(1500, 1549, List.of(1)), new Band(500, 899, List.of(0))), List.of());
        TreeMap<Integer, SlotFile> files = new TreeMap<>();
        files.put(0, new SlotFile(0, List.of()));
        files.put(1, new SlotFile(1, List.of()));
        RepoState state = new RepoState(m, files, new TreeSet<>());
        List<Puzzle> ps = new ArrayList<>();
        add(ps, 1000, 500);
        List<BandLayout.Range> r = BandLayout.forState(state, c, hist(c, ps));
        assertEquals(List.of(new BandLayout.Range(500, 899), new BandLayout.Range(1500, 1549)), r);
        // nothing published → computed
        assertEquals(List.of(new BandLayout.Range(1000, 1049)), BandLayout.forState(RepoState.empty(), c, hist(c, ps)));
    }
}
