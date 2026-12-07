package io.siggi.lichesspuzzlepuller;

import java.util.List;

/**
 * A rating band from the manifest: puzzles rated {@code lo..hi} (inclusive) live in {@code slots},
 * in that order. Bands are frozen once published (PLAN.md §4.2 step 2): only new slots get appended.
 */
public record Band(int lo, int hi, List<Integer> slots) {
    public Band {
        slots = List.copyOf(slots);
        if (lo > hi) throw new IllegalArgumentException("band lo > hi: " + lo + " " + hi);
        if (slots.isEmpty()) throw new IllegalArgumentException("band " + lo + "-" + hi + " has no slots");
        if (slots.stream().distinct().count() != slots.size()) {
            throw new IllegalArgumentException("band " + lo + "-" + hi + " lists a slot twice");
        }
        for (int s : slots) {
            if (s < 0) throw new IllegalArgumentException("negative slot " + s);
        }
    }

    public boolean contains(int rating) {
        return rating >= lo && rating <= hi;
    }
}
