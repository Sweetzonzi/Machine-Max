package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import java.util.List;

/** Untransformed row slots, including the spacing needed to move differently sized rows. */
record AiRuleDragLayout(List<Slot> slots, int source) {
    record Slot(double top, double bottom, double headerTop, double headerBottom, boolean expanded) {
        double anchor() { return (headerTop + headerBottom) / 2; }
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
        Slot dragged = slots.get(source);
        double anchor = dragged.anchor() + offset;
        int index = source;
        while (index > 0 && anchor < slots.get(index - 1).anchor()) index--;
        if (index < source || source + 1 >= slots.size()) return index;

        // Put the next header just below the dragged header for hit testing; the preview still shifts whole cards.
        double gap = dragged.expanded() ? slots.get(source + 1).headerTop() - dragged.headerBottom() : 0;
        while (index + 1 < slots.size() && offset >= slots.get(index + 1).anchor() - gap - dragged.anchor()) index++;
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
