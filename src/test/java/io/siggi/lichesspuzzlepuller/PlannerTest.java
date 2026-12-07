package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

class PlannerTest {
    /** 4 puzzles per file, at most 3 files (12 puzzles) per band, minimum 1 file (4 puzzles). */
    private static final Config CONFIG = new Config(100, 500_000_000L, 700_000_000L, 1_000_000L, 50, 4, 3, 1,
            new Config.Floor(50, 200, 100), List.of(new Config.Floor(50, 100, 120)), 25, 25, 7);

    private static final List<BandLayout.Range> TWO_BANDS = List.of(new BandLayout.Range(1500, 1549), new BandLayout.Range(1600, 1649));

    private static Puzzle p(String id, int rating, int popularity) {
        return new Puzzle(id, "8/8/8/8/8/8/8/K6k w - - 0 1", "a1a2 h1h2", rating, 80, popularity, 1000, "endgame");
    }

    private static Puzzle withRating(Puzzle p, int rating) {
        return new Puzzle(p.id(), p.fen(), p.moves(), rating, p.ratingDeviation(), p.popularity(), p.plays(), p.themes());
    }

    /** {@code n} puzzles with ids {@code prefix00…}, ratings spread over {@code lo..lo+49}, popularity descending. */
    private static List<Puzzle> band(String prefix, int lo, int n) {
        List<Puzzle> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(p(String.format("%s%02d", prefix, i), lo + (i * 7) % 50, 99 - i));
        return out;
    }

    private static List<Puzzle> concat(List<Puzzle> a, List<Puzzle> b) {
        List<Puzzle> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    private static List<String> ids(SlotFile f) {
        return f.lines().stream().map(StoredPuzzle::id).toList();
    }

    @Test
    void firstBuildFillsBandsInRankOrderWithContiguousSlots() {
        List<Puzzle> in = concat(band("a", 1500, 6), band("b", 1600, 3));
        Planner.Plan plan = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG);
        RepoState s = plan.state();
        assertEquals(List.of(new Band(1500, 1549, List.of(0, 1)), new Band(1600, 1649, List.of(2))), s.bands());
        assertEquals(List.of("a00", "a01", "a02", "a03"), ids(s.files().get(0)));
        assertEquals(List.of("a04", "a05"), ids(s.files().get(1)));
        assertEquals(List.of("b00", "b01", "b02"), ids(s.files().get(2)));
        assertEquals(Set.of(0, 1, 2), plan.changedSlots());
        assertTrue(plan.manifestChanged());
        assertEquals(6, plan.summary().bands().get(0).added());
        assertEquals(2, plan.summary().bands().get(0).newSlots());
        assertEquals(9, plan.summary().total(Planner.BandSummary::puzzles));
    }

    @Test
    void budgetCapsBandAndOutsidePuzzlesAreCounted() {
        List<Puzzle> in = concat(band("a", 1500, 20), List.of(p("x", 1575, 90), p("y", 2000, 90)));
        Planner.Plan plan = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG);
        assertEquals(12, plan.state().index().size());
        assertEquals(List.of(0, 1, 2), plan.state().bands().getFirst().slots());
        assertEquals(2, plan.summary().outsideBands());
        // A band with no puzzles gets no slots and no manifest line.
        assertEquals(1, plan.state().bands().size());
    }

    @Test
    void rerunOnSameInputIsNoOp() {
        List<Puzzle> in = concat(band("a", 1500, 20), band("b", 1600, 7));
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        Planner.Plan again = Planner.plan(first, TWO_BANDS, in, CONFIG);
        assertTrue(again.isNoOp());
        assertEquals(first, again.state());
        assertEquals(0, again.summary().total(Planner.BandSummary::added));
        assertEquals(19, again.summary().total(Planner.BandSummary::kept));
    }

    @Test
    void smallRatingNoiseChangesNothing() {
        List<Puzzle> in = concat(band("a", 1500, 20), band("b", 1600, 7));
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        Random rnd = new Random(1);
        List<Puzzle> noisy = new ArrayList<>();
        for (Puzzle p : in) noisy.add(withRating(p, p.rating() + rnd.nextInt(49) - 24)); // ±24
        Planner.Plan plan = Planner.plan(first, TWO_BANDS, noisy, CONFIG);
        assertTrue(plan.isNoOp(), () -> "changed " + plan.changedSlots());
        assertEquals(first, plan.state());
        assertEquals(0, plan.summary().total(Planner.BandSummary::ratingUpdated));
    }

    @Test
    void ratingIsRewrittenOnlyPastTheMargin() {
        List<Puzzle> in = band("a", 1500, 3);
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        int r0 = in.get(0).rating(), r1 = in.get(1).rating();
        List<Puzzle> next = List.of(withRating(in.get(0), r0 + 24), withRating(in.get(1), r1 - 25), in.get(2));
        Planner.Plan plan = Planner.plan(first, TWO_BANDS, next, CONFIG);
        Map<String, RepoState.Location> idx = plan.state().index();
        assertEquals(r0, idx.get("a00").storedRating());
        assertEquals(r1 - 25, idx.get("a01").storedRating());
        assertEquals(1, plan.summary().total(Planner.BandSummary::ratingUpdated));
        assertEquals(new RepoState.Location(0, 1, r1 - 25), idx.get("a01"));
    }

    @Test
    void changedContentIsRewrittenInPlace() {
        List<Puzzle> in = band("a", 1500, 3);
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        Puzzle a1 = in.get(1);
        Puzzle changed = new Puzzle(a1.id(), a1.fen(), a1.moves(), a1.rating(), a1.ratingDeviation(), a1.popularity(), a1.plays(), "endgame short");
        Planner.Plan plan = Planner.plan(first, TWO_BANDS, List.of(in.get(0), changed, in.get(2)), CONFIG);
        assertEquals("endgame short", plan.state().files().get(0).lines().get(1).themes());
        assertEquals(1, plan.summary().total(Planner.BandSummary::contentUpdated));
        assertEquals(Set.of(0), plan.changedSlots());
        assertFalse(plan.manifestChanged());
    }

    @Test
    void deletedPuzzleLineDisappearsAndTheReplacementIsAppended() {
        List<Puzzle> in = concat(band("a", 1500, 20), band("b", 1600, 7));
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        RepoState.Location gone = first.index().get("a05");
        assertEquals(new RepoState.Location(1, 1, in.get(5).rating()), gone);

        List<Puzzle> next = new ArrayList<>(in);
        next.removeIf(p -> p.id().equals("a05"));
        Planner.Plan plan = Planner.plan(first, TWO_BANDS, next, CONFIG);
        SlotFile f = plan.state().files().get(1);
        // a05's line is gone, later lines shifted up, and the best unpublished candidate tops the file up.
        List<String> expected = new ArrayList<>(ids(first.files().get(1)));
        expected.remove("a05");
        expected.add("a12");
        assertEquals(expected, ids(f));
        assertEquals(List.of("a04", "a06", "a07", "a12"), ids(f));
        assertEquals(new RepoState.Location(1, 1, in.get(6).rating()), plan.state().index().get("a06"));
        assertEquals(Set.of(1), plan.changedSlots());
        assertFalse(plan.manifestChanged());
        Planner.BandSummary s = plan.summary().bands().getFirst();
        assertEquals(1, s.removedGone());
        assertEquals(1, s.added());
        assertEquals(11, s.kept());
    }

    @Test
    void removedLinesAreDeletedAndNewPuzzlesGoAtTheEnd() {
        List<Puzzle> in = band("a", 1500, 7); // files: a00-a03, a04-a06
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        List<Puzzle> next = new ArrayList<>(in);
        next.removeIf(p -> p.id().equals("a01") || p.id().equals("a06"));
        Planner.Plan plan = Planner.plan(first, TWO_BANDS, next, CONFIG);
        assertEquals(List.of("a00", "a02", "a03"), ids(plan.state().files().get(0)));
        assertEquals(List.of("a04", "a05"), ids(plan.state().files().get(1)));
        for (SlotFile f : plan.state().files().values()) assertFalse(f.format().contains("\n\n"));
        // A new puzzle later tops up the first short file, at its end.
        List<Puzzle> later = new ArrayList<>(next);
        later.add(p("new", 1510, 50));
        Planner.Plan plan2 = Planner.plan(plan.state(), TWO_BANDS, later, CONFIG);
        assertEquals(List.of("a00", "a02", "a03", "new"), ids(plan2.state().files().get(0)));
        assertEquals(Set.of(0), plan2.changedSlots());
    }

    @Test
    void belowFloorPuzzleIsRemoved() {
        List<Puzzle> in = band("a", 1500, 5);
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        List<Puzzle> next = new ArrayList<>(in);
        Puzzle a2 = in.get(2);
        next.set(2, new Puzzle(a2.id(), a2.fen(), a2.moves(), a2.rating(), a2.ratingDeviation(), 10, a2.plays(), a2.themes()));
        Planner.Plan plan = Planner.plan(first, TWO_BANDS, next, CONFIG);
        assertEquals(List.of("a00", "a01", "a03"), ids(plan.state().files().get(0)));
        assertEquals(1, plan.summary().bands().getFirst().removedBelowFloor());
        assertFalse(plan.state().index().containsKey("a02"));
    }

    @Test
    void driftMovesExactlyThatPuzzle() {
        List<Puzzle> in = concat(band("a", 1500, 9), band("b", 1600, 6));
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        // a03 drifts into the upper band; a07 (1549) drifts too, but within the margin, so it stays.
        List<Puzzle> next = new ArrayList<>(in);
        next.set(3, withRating(in.get(3), 1620));
        assertEquals(1549, in.get(7).rating());
        next.set(7, withRating(in.get(7), 1573));
        Planner.Plan plan = Planner.plan(first, TWO_BANDS, next, CONFIG);
        RepoState s = plan.state();

        int lowerSlot = first.index().get("a03").slot();
        int upperSlot = first.index().get("b05").slot();
        List<String> lower = new ArrayList<>(ids(first.files().get(lowerSlot)));
        lower.remove("a03");
        assertEquals(lower, ids(s.files().get(lowerSlot)));
        List<String> upper = new ArrayList<>(ids(first.files().get(upperSlot)));
        upper.add("a03"); // the upper band's last file was short: topped up
        assertEquals(upper, ids(s.files().get(upperSlot)));
        assertEquals(1620, s.index().get("a03").storedRating());
        assertEquals(first.index().get("a07"), s.index().get("a07"));

        assertEquals(Set.of(lowerSlot, upperSlot), plan.changedSlots());
        assertFalse(plan.manifestChanged());
        assertEquals(1, plan.summary().bands().get(0).movedOut());
        assertEquals(1, plan.summary().bands().get(1).movedIn());
        assertEquals(0, plan.summary().total(Planner.BandSummary::added));
        // And it's stable from there.
        assertTrue(Planner.plan(s, TWO_BANDS, next, CONFIG).isNoOp());
    }

    @Test
    void driftedPuzzleIsPreferredOverNewOnes() {
        List<Puzzle> in = concat(band("a", 1500, 4), band("b", 1600, 4));
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        List<Puzzle> next = new ArrayList<>(in);
        next.set(0, new Puzzle("a00", in.get(0).fen(), in.get(0).moves(), 1610, 80, 51, 1000, "endgame"));
        next.add(p("bnew", 1610, 99));
        RepoState s = Planner.plan(first, TWO_BANDS, next, CONFIG).state();
        assertEquals(List.of("a00", "bnew"), ids(s.files().get(s.bands().get(1).slots().get(1))));
    }

    @Test
    void driftOutOfEveryBandRemovesThePuzzle() {
        List<Puzzle> in = band("a", 1500, 3);
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG).state();
        List<Puzzle> next = new ArrayList<>(in);
        next.set(0, withRating(in.get(0), 1549 + 25)); // exactly the margin: stays
        assertTrue(Planner.plan(first, TWO_BANDS, next, CONFIG).state().index().containsKey("a00"));
        next.set(0, withRating(in.get(0), 1549 + 26));
        Planner.Plan plan = Planner.plan(first, TWO_BANDS, next, CONFIG);
        assertFalse(plan.state().index().containsKey("a00"));
        assertEquals(1, plan.summary().bands().getFirst().movedOut());
        assertEquals(0, plan.summary().total(Planner.BandSummary::movedIn));
    }

    @Test
    void outputIsDeterministicForAnyInputOrder() {
        List<Puzzle> in = new ArrayList<>();
        Random rnd = new Random(3);
        for (int i = 0; i < 60; i++) {
            // Many full ties on quality, so the seeded id hash decides.
            in.add(p(String.format("p%03d", i), (rnd.nextBoolean() ? 1500 : 1600) + rnd.nextInt(50), 90 + rnd.nextInt(2)));
        }
        Planner.Plan a = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG);
        for (int k = 0; k < 5; k++) {
            List<Puzzle> shuffled = new ArrayList<>(in);
            Collections.shuffle(shuffled, new Random(k));
            Planner.Plan b = Planner.plan(RepoState.empty(), TWO_BANDS, shuffled, CONFIG);
            assertEquals(a.state(), b.state());
            assertEquals(a.summary(), b.summary());
            for (SlotFile f : a.state().files().values()) assertEquals(f.format(), b.state().files().get(f.slot()).format());
            assertEquals(a.state().manifest().format(), b.state().manifest().format());
        }
    }

    @Test
    void thinBandUsesRelaxedFloor() {
        // Only 2 puzzles pass the normal floor (RD ≤ 100); with RD ≤ 120 there are 5 ≥ the minimum of 4.
        List<Puzzle> in = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            in.add(new Puzzle("t" + i, "8/8/8/8/8/8/8/K6k w - - 0 1", "a1a2 h1h2", 1510, i < 2 ? 90 : 110, 90, 1000, "x"));
        }
        Planner.Plan plan = Planner.plan(RepoState.empty(), TWO_BANDS, in, CONFIG);
        assertEquals(5, plan.state().index().size());
        assertEquals(1, plan.summary().bands().getFirst().floorLevel());
        // With 4 passing the normal floor, the normal floor is used and the RD-110 ones stay out.
        List<Puzzle> more = new ArrayList<>(in);
        more.add(p("u1", 1520, 90));
        more.add(p("u2", 1520, 90));
        Planner.Plan plan2 = Planner.plan(RepoState.empty(), TWO_BANDS, more, CONFIG);
        assertEquals(0, plan2.summary().bands().getFirst().floorLevel());
        assertEquals(Set.of("t0", "t1", "u1", "u2"), plan2.state().index().keySet());
    }

    @Test
    void newSlotsAvoidReservedAndOrphanSlotsAndGetAppended() {
        Manifest m = new Manifest(null, null, List.of(new Band(1500, 1549, List.of(5))), List.of("theme mateIn2 slots 0 1"));
        TreeMap<Integer, SlotFile> files = new TreeMap<>();
        files.put(5, new SlotFile(5, List.of(StoredPuzzle.of(p("a00", 1500, 99)))));
        RepoState state = new RepoState(m, files, new TreeSet<>(Set.of(2)));
        Planner.Plan plan = Planner.plan(state, TWO_BANDS, band("a", 1500, 12), CONFIG);
        assertEquals(List.of(5, 3, 4), plan.state().bands().getFirst().slots());
        assertEquals(List.of("theme mateIn2 slots 0 1"), plan.state().manifest().otherLines());
        assertEquals(Set.of(2), plan.state().orphanSlots());
        assertEquals(List.of("a00", "a01", "a02", "a03"), ids(plan.state().files().get(5)));
        assertTrue(plan.manifestChanged());
    }

    @Test
    void publishedBandsMustBeIncluded() {
        RepoState first = Planner.plan(RepoState.empty(), TWO_BANDS, band("a", 1500, 3), CONFIG).state();
        assertThrows(IllegalArgumentException.class,
                () -> new Planner(first, List.of(new BandLayout.Range(1500, 1599)), CONFIG));
    }

    @Test
    void runsOutOfSlots() {
        Config tiny = new Config(2, 1, 1, 1, 50, 4, 3, 1, CONFIG.floor(), CONFIG.relaxedFloors(), 25, 25, 7);
        assertThrows(IllegalStateException.class,
                () -> Planner.plan(RepoState.empty(), TWO_BANDS, band("a", 1500, 12), tiny));
    }
}
