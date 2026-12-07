package io.siggi.lichesspuzzlepuller;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class QualityTest {
    private static Puzzle p(String id, int rd, int pop, int plays) {
        return new Puzzle(id, "8/8/8/8/8/8/8/K6k w - - 0 1", "a1a2 h1h2", 1500, rd, pop, plays, "endgame");
    }

    @Test
    void floorBoundariesAreInclusive() {
        Config.Floor f = new Config.Floor(50, 200, 100);
        assertTrue(Quality.passes(p("a", 100, 50, 200), f));
        assertFalse(Quality.passes(p("a", 101, 50, 200), f));
        assertFalse(Quality.passes(p("a", 100, 49, 200), f));
        assertFalse(Quality.passes(p("a", 100, 50, 199), f));
        assertFalse(Quality.passes(p("a", 75, -10, 5000), f));
    }

    @Test
    void levelsStartWithNormalFloor() {
        Config c = Config.defaults();
        List<Config.Floor> levels = Quality.levels(c);
        assertEquals(c.floor(), levels.getFirst());
        assertEquals(1 + c.relaxedFloors().size(), levels.size());
        assertEquals(c.relaxedFloors(), levels.subList(1, levels.size()));
    }

    @Test
    void rankingOrder() {
        Comparator<Puzzle> r = Quality.ranking(1);
        // popularity first
        assertTrue(r.compare(p("a", 120, 95, 300), p("b", 50, 90, 90000)) < 0);
        // then plays
        assertTrue(r.compare(p("a", 120, 90, 5000), p("b", 50, 90, 4000)) < 0);
        // then lower RD
        assertTrue(r.compare(p("a", 70, 90, 5000), p("b", 80, 90, 5000)) < 0);
        // a full tie on quality is broken by the id hash, consistently in both directions
        Puzzle x = p("x1", 80, 90, 5000), y = p("y2", 80, 90, 5000);
        int c = r.compare(x, y);
        assertNotEquals(0, c);
        assertEquals(-Integer.signum(c), Integer.signum(r.compare(y, x)));
        assertEquals(0, r.compare(x, p("x1", 80, 90, 5000)));
    }

    @Test
    void rankingIsDeterministicRegardlessOfInputOrder() {
        List<Puzzle> puzzles = new ArrayList<>();
        Random rnd = new Random(42);
        for (int i = 0; i < 500; i++) {
            puzzles.add(p(String.format("%05x", i), 70 + rnd.nextInt(3), 90 + rnd.nextInt(2), 1000 + rnd.nextInt(3)));
        }
        List<Puzzle> a = new ArrayList<>(puzzles);
        List<Puzzle> b = new ArrayList<>(puzzles);
        Collections.shuffle(b, new Random(7));
        a.sort(Quality.ranking(99));
        b.sort(Quality.ranking(99));
        assertEquals(a, b);
    }

    @Test
    void tieBreakIsNotIdOrderAndDependsOnSeed() {
        List<Puzzle> puzzles = new ArrayList<>();
        for (int i = 0; i < 100; i++) puzzles.add(p(String.format("%05d", i), 80, 90, 1000));
        List<Puzzle> s1 = new ArrayList<>(puzzles);
        s1.sort(Quality.ranking(1));
        List<Puzzle> s2 = new ArrayList<>(puzzles);
        s2.sort(Quality.ranking(2));
        assertNotEquals(puzzles, s1, "tie-break should not just be id order");
        assertNotEquals(s1, s2, "different seeds should shuffle differently");
    }

    @Test
    void idHashIsStable() {
        // Pinned values: changing the hash would reshuffle which new puzzles get in.
        assertEquals(Quality.idHash("00008", 0x4C69636865737350L), Quality.idHash("00008", 0x4C69636865737350L));
        assertNotEquals(Quality.idHash("00008", 1), Quality.idHash("00009", 1));
        assertNotEquals(Quality.idHash("00008", 1), Quality.idHash("00008", 2));
        assertEquals(0x882dbc51db3ebcc0L, Quality.idHash("00008", 0));
    }

    @Test
    void floorChoiceUsesNormalFloorWhenEnough() {
        Config c = Config.defaults();
        List<Puzzle> band = new ArrayList<>();
        for (int i = 0; i < c.minPuzzlesPerBand(); i++) band.add(p("n" + i, 90, 80, 500));
        Quality.FloorChoice choice = Quality.chooseFloor(c, band);
        assertEquals(0, choice.level());
        assertEquals(c.floor(), choice.floor());
        assertEquals(c.minPuzzlesPerBand(), choice.passing());
        assertTrue(choice.reachedMinimum());
    }

    @Test
    void floorRelaxesOneStepAtATime() {
        Config c = Config.defaults(); // RD<=100/plays>=200, then RD<=120, then RD<=120/plays>=100
        int min = c.minPuzzlesPerBand();
        List<Puzzle> band = new ArrayList<>();
        for (int i = 0; i < min / 2; i++) band.add(p("a" + i, 90, 80, 500));   // pass all levels
        for (int i = 0; i < min / 2; i++) band.add(p("b" + i, 110, 80, 500));  // pass level 1+
        Quality.FloorChoice choice = Quality.chooseFloor(c, band);
        assertEquals(1, choice.level());
        assertEquals(c.relaxedFloors().get(0), choice.floor());
        assertEquals(min, choice.passing());
        assertTrue(choice.reachedMinimum());

        band.remove(band.size() - 1);
        band.add(p("c", 110, 80, 150)); // passes only level 2
        choice = Quality.chooseFloor(c, band);
        assertEquals(2, choice.level());
        assertEquals(min, choice.passing());
        assertTrue(choice.reachedMinimum());
    }

    @Test
    void thinBandGetsLoosestFloorAndIsFlagged() {
        Config c = Config.defaults();
        List<Puzzle> band = List.of(p("a", 90, 80, 500), p("b", 115, 80, 150), p("junk", 300, 80, 500));
        Quality.FloorChoice choice = Quality.chooseFloor(c, band);
        assertEquals(c.relaxedFloors().size(), choice.level());
        assertEquals(c.relaxedFloors().getLast(), choice.floor());
        assertEquals(2, choice.passing());
        assertFalse(choice.reachedMinimum());
    }

    @Test
    void emptyBand() {
        Quality.FloorChoice choice = Quality.chooseFloor(Config.defaults(), List.of());
        assertEquals(0, choice.passing());
        assertFalse(choice.reachedMinimum());
    }
}
