package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import java.util.List;

/** Untransformed row slots, including the spacing needed to move differently sized rows. */
record AiRuleDragLayout(List<Slot> slots, int source) {
    record Slot(double top, double bottom) {
        double center() { return (top + bottom) / 2; }
    }

    record OffsetMotion(double from, double to, long start) {
        static final long DURATION_NANOS = 140_000_000;

        double at(long now) {
            double remaining = 1 - Math.clamp((double) (now - start) / DURATION_NANOS, 0, 1);
            return to + (from - to) * remaining * remaining;
        }

        boolean finished(long now) { return now - start >= DURATION_NANOS; }
    }

    int destination(double offset) {
        double center = slots.get(source).center() + offset;
        int index = source;
        while (index > 0 && center < slots.get(index - 1).center()) index--;
        while (index + 1 < slots.size() && center > slots.get(index + 1).center()) index++;
        return index;
    }

    double offsetFor(int index, int destination) {
        if (destination == source) return 0;
        Slot slot = slots.get(source);
        Slot target = slots.get(destination);
        if (destination < source) {
            if (index == source) return target.top - slot.top;
            if (index >= destination && index < source) return slot.bottom - slots.get(source - 1).bottom;
        } else {
            if (index == source) return target.bottom - slot.bottom;
            if (index > source && index <= destination) return slot.top - slots.get(source + 1).top;
        }
        return 0;
    }
}
