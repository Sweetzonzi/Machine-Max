package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.ui.Tooltip;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

import static io.github.sweetzonzi.machine_max.client.render.gui.screen.BasicAiRelationsScreen.text;

/** Shared row controls and drag preview. Move the entire entry, including its open editor. */
final class AiRuleList {
    private static final double DRAG_THRESHOLD = 4;
    private static final String UP = "m5 12 7-7 7 7 M12 19V5";
    private static final String DOWN = "m5 12 7 7 7-7 M12 5v14";
    private static final String REMOVE = "M3 6h18 M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6 M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2 M10 11v6 M14 11v6";

    record Entry(Element card, Element header, Element summary, boolean selected) {}

    private final Runnable redraw;
    private final BiConsumer<Integer, Integer> move;
    private final List<Entry> entries = new ArrayList<>();
    private Document document;
    private Element ruleList;
    private Element scrollPanel;
    private Element reveal;
    private RuleDrag ruleDrag;

    AiRuleList(Runnable redraw, BiConsumer<Integer, Integer> move) {
        this.redraw = redraw;
        this.move = move;
    }

    void begin(Document document, Element ruleList) {
        this.document = document;
        this.ruleList = ruleList;
        scrollPanel = document.getElementById("configuration");
        entries.clear();
        reveal = null;
        ruleDrag = null;
        ruleList.setInnerHTML("");
    }

    Entry add(int index, int count, boolean selected, boolean waiting, String rowClass, Runnable toggle, IntConsumer remove) {
        var card = child(ruleList, "div", "rule-entry");
        var header = child(card, "div", selected ? "rule-row selected" : "rule-row");
        boolean movable = !waiting && count > 1;
        var summary = child(header, "button", "rule-summary " + rowClass + (movable ? " movable" : ""));
        var entry = new Entry(card, header, summary, selected);
        entries.add(entry);
        summary.setAttribute("aria-expanded", Boolean.toString(selected));
        summary.setDisabled(waiting);
        summary.addEventListener("mousedown", event -> {
            if (event instanceof MouseEvent mouse && mouse.button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                    && movable && !isDragging() && isCurrent(index, entry)) {
                ruleDrag = new RuleDrag(index, mouse, ruleList.getBoundingClientRect().top);
            }
        });
        // AUI continues sending move/release to the pressed summary outside its hitbox.
        summary.addEventListener("mousemove", event -> {
            if (event instanceof MouseEvent mouse) dragRule(index, mouse);
        });
        summary.addEventListener("mouseup", event -> {
            if (event instanceof MouseEvent mouse && mouse.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) releaseRule(index, mouse);
        });
        summary.addEventListener("click", event -> {
            if (!waiting && !isDragging() && isCurrent(index, entry)) toggle.run();
        });
        var actions = child(header, "div", "rule-actions");
        tool(actions, "up", UP, waiting || index == 0, () -> {
            if (isCurrent(index, entry)) { move.accept(index, index - 1); redraw.run(); reveal(index - 1); }
        });
        tool(actions, "down", DOWN, waiting || index == count - 1, () -> {
            if (isCurrent(index, entry)) { move.accept(index, index + 1); redraw.run(); reveal(index + 1); }
        });
        tool(actions, "remove", REMOVE, waiting, () -> { if (isCurrent(index, entry)) remove.accept(index); });
        return entry;
    }

    private boolean isCurrent(int index, Entry entry) {
        return index < entries.size() && entries.get(index) == entry;
    }

    static int selectionAfterMove(int selected, int from, int to) {
        if (selected == from) return to;
        if (from < selected && selected <= to) return selected - 1;
        if (to <= selected && selected < from) return selected + 1;
        return selected;
    }

    private Element child(Element parent, String tag, String classes) {
        var element = document.createElement(tag);
        element.setAttribute("class", classes);
        return parent.appendChild(element);
    }

    private void tool(Element parent, String key, String path, boolean disabled, Runnable action) {
        var button = child(parent, "button", "tool row-tool " + key);
        button.setInnerHTML("<svg class=\"icon\" viewBox=\"0 0 24 24\" width=\"12\" height=\"12\" fill=\"none\" stroke=\"currentColor\""
                + " stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"" + path + "\"/></svg>");
        String label = text(key);
        button.setAttribute("aria-label", label);
        button.setDisabled(disabled);
        Tooltip.bind(button, () -> label, BasicAiRelationsScreen.TOOL_HINT);
        button.addEventListener("click", event -> {
            if (!button.isDisabled() && !isDragging()) action.run();
        });
    }

    void reveal(int index) {
        if (index >= 0 && index < entries.size()) reveal = entries.get(index).header();
    }

    private void revealPendingRow() {
        if (reveal == null) return;
        var rect = reveal.getBoundingClientRect();
        if (rect.height <= 0) return;
        var viewport = scrollPanel.getBoundingClientRect();
        double offset = rect.top < viewport.top ? rect.top - viewport.top
                : rect.bottom > viewport.bottom ? rect.bottom - viewport.bottom : 0;
        if (offset != 0) scrollPanel.setScrollTop(scrollPanel.getScrollTop() + offset);
        reveal = null;
    }

    boolean cancelDrag() {
        if (!isDragging() || ruleDrag.released) return false;
        redraw.run();
        return true;
    }

    void resetDrag() {
        if (isDragging()) redraw.run();
        else ruleDrag = null;
    }

    private static final class RuleDrag {
        final int source;
        final double startY;
        final double startInList;
        double x;
        double y;
        int destination;
        AiRuleDragLayout layout;
        AiRuleDragLayout.OffsetMotion[] shifts;
        long lastFrame;
        boolean released;
        double offset;

        RuleDrag(int source, MouseEvent mouse, double listTop) {
            this.source = source;
            destination = source;
            startY = mouse.clientY;
            startInList = startY - listTop;
            x = mouse.clientX;
            y = mouse.clientY;
        }
    }

    boolean isDragging() {
        return ruleDrag != null && ruleDrag.layout != null;
    }

    private void dragRule(int index, MouseEvent mouse) {
        var drag = ruleDrag;
        if (drag == null || drag.source != index || drag.released) return;
        drag.x = mouse.clientX;
        drag.y = mouse.clientY;
        if (drag.layout == null) {
            if (Math.abs(drag.y - drag.startY) < DRAG_THRESHOLD) return;
            // Cache untransformed slots in scroll-content coordinates; moving rows must not move the hit thresholds.
            double origin = ruleList.getBoundingClientRect().top;
            drag.layout = new AiRuleDragLayout(entries.stream().map(entry -> {
                var rect = entry.card().getBoundingClientRect();
                var header = entry.header().getBoundingClientRect();
                return new AiRuleDragLayout.Slot(rect.top - origin, rect.bottom - origin,
                        header.top - origin, header.bottom - origin, entry.selected());
            }).toList(), index);
            drag.shifts = new AiRuleDragLayout.OffsetMotion[entries.size()];
            Tooltip.hide(document);
            setRuleClass(index, "dragging");
        }
        previewRule(drag, System.nanoTime());
        mouse.preventDefault();
    }

    private void releaseRule(int index, MouseEvent mouse) {
        var drag = ruleDrag;
        if (drag == null || drag.source != index || drag.released) return;
        if (drag.layout == null) {
            ruleDrag = null;
            return;
        }
        drag.x = mouse.clientX;
        drag.y = mouse.clientY;
        var viewport = scrollPanel.getBoundingClientRect();
        long now = System.nanoTime();
        previewRule(drag, now);
        int destination = inRuleList(drag, viewport) ? drag.destination : index;
        shiftRules(drag, destination, false, now);
        drag.shifts[index] = new AiRuleDragLayout.OffsetMotion(drag.offset, drag.layout.offsetFor(index, destination), now);
        drag.released = true;
        if (index != destination) move.accept(index, destination);
        mouse.preventDefault();
    }

    void update(long window) {
        revealPendingRow();
        var drag = ruleDrag;
        if (drag == null) return;
        long now = System.nanoTime();
        if (drag.released) {
            if (drag.shifts[drag.source].finished(now)) redraw.run();
            else animateRuleShifts(drag, now);
            return;
        }
        if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_FALSE
                || GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_RELEASE) {
            if (drag.layout == null) ruleDrag = null;
            else redraw.run();
            return;
        }
        if (drag.layout == null) return;
        var viewport = scrollPanel.getBoundingClientRect();
        if (drag.lastFrame != 0 && inRuleList(drag, viewport)) {
            double edge = Math.min(16, viewport.height / 3);
            double distance = Math.max(viewport.top + edge - drag.y, 0) - Math.max(drag.y - (viewport.bottom - edge), 0);
            if (edge > 0 && distance != 0) {
                double elapsed = Math.min(0.05, (now - drag.lastFrame) / 1e9);
                double maxScroll = Math.max(0, scrollPanel.scrollHeight - scrollPanel.getClientHeight());
                double next = scrollPanel.getTargetScrollTop() - 240 * elapsed * distance / edge;
                scrollPanel.setScrollTop(Math.clamp(next, 0, maxScroll));
            }
        }
        drag.lastFrame = now;
        previewRule(drag, now);
        animateRuleShifts(drag, now);
    }

    private boolean inRuleList(RuleDrag drag, Element.DOMRect viewport) {
        var bounds = ruleList.getBoundingClientRect();
        return drag.x >= bounds.left && drag.x < bounds.right && drag.y >= viewport.top && drag.y < viewport.bottom
                && drag.y >= bounds.top && drag.y < bounds.bottom;
    }

    private void previewRule(RuleDrag drag, long now) {
        double offset = drag.y - ruleList.getBoundingClientRect().top - drag.startInList;
        if (offset != drag.offset) {
            translateRule(drag.source, offset);
            drag.offset = offset;
        }
        int destination = drag.layout.destination(drag.offset);
        if (destination != drag.destination) shiftRules(drag, destination, true, now);
    }

    private void shiftRules(RuleDrag drag, int destination, boolean showLine, long now) {
        int previous = drag.destination;
        if (previous != drag.source) setRuleClass(previous, "");
        if (showLine && destination != drag.source) {
            setRuleClass(destination, destination < drag.source ? "drop-before" : "drop-after");
        }
        drag.destination = destination;
        if (previous == destination) return;

        int first = Math.min(drag.source, Math.min(previous, destination));
        int last = Math.max(drag.source, Math.max(previous, destination));
        for (int i = first; i <= last; i++) {
            if (i == drag.source) continue;
            double oldTarget = drag.layout.offsetFor(i, previous);
            double newTarget = drag.layout.offsetFor(i, destination);
            if (oldTarget == newTarget) continue;
            var motion = drag.shifts[i];
            drag.shifts[i] = new AiRuleDragLayout.OffsetMotion(motion == null ? oldTarget : motion.at(now), newTarget, now);
        }
    }

    private void animateRuleShifts(RuleDrag drag, long now) {
        // AUI can read a new inline transform before establishing the CSS transition's start value.
        for (int i = 0; i < drag.shifts.length; i++) {
            var motion = drag.shifts[i];
            if (motion == null) continue;
            translateRule(i, motion.at(now));
            if (motion.finished(now)) drag.shifts[i] = null;
        }
    }

    private void setRuleClass(int index, String extra) {
        var entry = entries.get(index);
        String classes = entry.selected() ? "rule-row selected" : "rule-row";
        entry.header().setAttribute("class", extra.isEmpty() ? classes : classes + " " + extra);
        entry.card().setAttribute("class", switch (extra) {
            case "dragging" -> "rule-entry dragged-entry";
            case "drop-after" -> "rule-entry drop-after";
            default -> "rule-entry";
        });
    }

    private void translateRule(int index, double offset) {
        double pixels = Math.round(offset * 100) / 100.0;
        entries.get(index).card().setInlineStyleProperty("transform", "translateY(" + pixels + "px)");
    }
}
