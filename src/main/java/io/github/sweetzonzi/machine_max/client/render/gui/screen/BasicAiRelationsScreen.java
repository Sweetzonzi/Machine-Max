package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import com.sighs.apricityui.ui.Tooltip;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr.AiOrient;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TargetRelationRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TargetRelationRule.*;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.common.menu.BasicAiRelationsMenu;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.network.payload.AiRelationsEditPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** AUI 绘制现场配置，原版容器仍持有会话与关闭生命周期。 */
public final class BasicAiRelationsScreen extends ApricityScreen implements MenuAccess<BasicAiRelationsMenu> {
    private static final double DRAG_THRESHOLD = 4;
    private static final Tooltip.Options TOOL_HINT = new Tooltip.Options("mm-ai-tool-hint",
            "background:rgba(0,0,0,0.84);color:#ffffff;box-shadow:none;"
                    + "border:0;border-left:2px solid #ec3e40;padding:2px 5px;"
                    + "font-family:unset;font-size:9px;font-weight:400;line-height:12px;"
                    + "white-space:nowrap;overflow-wrap:normal;",
            6, 8, 220);

    private final BasicAiRelationsMenu menu;
    private Document document;
    private Element ruleList;
    private Optional<List<TargetRelationRule>> defaults;
    private final List<Row> rows = new ArrayList<>();
    private final List<Element> ruleButtons = new ArrayList<>();
    private RuleDrag ruleDrag;
    private List<Choice> choices = List.of();
    private int selected = -1;
    private boolean inherit;
    private boolean picking;
    private boolean waiting;
    private String query = "";
    private String error = "";

    private record Row(Selector.Type type, TargetRelation relation, Selector selector) {
        Row(TargetRelationRule rule) { this(rule.selector().type(), rule.relation(), rule.selector()); }
    }
    private record Choice(Selector selector, String label, String tagId) {}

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

        RuleDrag(int source, MouseEvent mouse, double listTop, double scroll) {
            this.source = source;
            destination = source;
            startY = mouse.clientY;
            startInList = startY - listTop + scroll;
            x = mouse.clientX;
            y = mouse.clientY;
        }
    }

    public BasicAiRelationsScreen(BasicAiRelationsMenu menu, Inventory inventory, Component title) {
        super("machine_max/maintenance/ai_relations.html");
        this.menu = menu;
        setPauseGame(false);
        setShowDefaultBackground(false);
    }

    @Override public BasicAiRelationsMenu getMenu() { return menu; }

    @Override
    protected void init() {
        super.init();
        var current = getLinkedDocument();
        if (current == null || current.body == null) return;
        if (document != current) {
            document = current;
            document.body.addEventListener("load", event -> bind());
            bind();
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (minecraft.player == null || minecraft.player.containerMenu != menu || document == null) { onClose(); return; }
        var result = menu.takeResult();
        if (result != null) {
            waiting = false;
            if (result != BasicAiRelationsMenu.Result.INVALID_RULES) { onClose(); return; }
            error = "invalid";
            renderDraft();
        }
        var target = defaults == null ? menu.clientTarget() : null;
        if (target != null) {
            defaults = target.getDefaultTargetRelations();
            var snapshot = menu.initialOverride().targetRelations();
            load(snapshot.or(() -> defaults), snapshot.isEmpty());
            renderDraft();
        }
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (isDraggingRule() && !ruleDrag.released) {
                renderDraft();
                return true;
            }
            if (picking) {
                picking = false;
                renderDraft();
                return true;
            }
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public void resize(Minecraft minecraft, int width, int height) {
        if (ruleDrag != null) renderDraft();
        super.resize(minecraft, width, height);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        updateRuleDrag();
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void removed() {
        ruleDrag = null;
        Tooltip.hide(document);
        // 被别的页面替换时，不能让旧页面关闭服务端可能已经打开的新容器。
        if (minecraft != null && minecraft.player != null && minecraft.player.containerMenu == menu) {
            if (minecraft.player.connection.getConnection().isConnected()) {
                PacketDistributor.sendToServer(AiRelationsEditPayload.close(menu.containerId, menu.session()));
            }
            minecraft.player.containerMenu = minecraft.player.inventoryMenu;
        }
        super.removed();
    }

    private void bind() {
        var list = element("rows");
        if (ruleList == list) return;
        ruleList = list;
        for (String key : List.of("title", "order", "condition", "relation", "apply", "cancel", "restore", "clear", "first_match")) {
            element(key).setTextContent(text(key));
        }
        action("add", () -> {
            int index = Math.min(Math.max(0, selected), rows.size());
            rows.add(index, new Row(Selector.Type.ENTITY_TYPE, TargetRelation.NEUTRAL, null));
            selected = index;
            edited();
        });
        action("up", () -> move(-1));
        action("down", () -> move(1));
        action("remove", () -> { rows.remove(selected); selected = Math.min(selected, rows.size() - 1); edited(); });
        action("choose", this::openPicker);
        action("back", () -> { picking = false; renderDraft(); });
        action("cancel", this::onClose);
        action("clear", () -> { load(Optional.of(List.of()), false); edited(); });
        action("restore", () -> { load(defaults, true); error = ""; renderDraft(); });
        action("apply", this::submit);
        var typeSelect = element("type");
        fillSelect(typeSelect, Selector.Type.values(), BasicAiRelationsScreen::type);
        typeSelect.addEventListener("change", event -> {
            if (waiting || isDraggingRule() || selected < 0) return;
            var row = rows.get(selected);
            var value = Selector.Type.valueOf(typeSelect.getValue());
            if (value != row.type) {
                rows.set(selected, new Row(value, row.relation, value == Selector.Type.ANY ? new AnySelector() : null));
                edited();
            }
        });
        var relationSelect = element("relation_select");
        fillSelect(relationSelect, TargetRelation.values(), BasicAiRelationsScreen::relation);
        relationSelect.addEventListener("change", event -> {
            if (waiting || isDraggingRule() || selected < 0) return;
            var row = rows.get(selected);
            var value = TargetRelation.valueOf(relationSelect.getValue());
            if (value != row.relation) { rows.set(selected, new Row(row.type, value, row.selector)); edited(); }
        });
        var search = element("search");
        search.setValue(query);
        search.addEventListener("input", event -> { query = search.getValue(); renderChoices(); });
        renderDraft();
    }

    private void load(Optional<List<TargetRelationRule>> table, boolean inherited) {
        rows.clear();
        table.ifPresent(list -> list.forEach(rule -> rows.add(new Row(rule))));
        selected = rows.isEmpty() ? -1 : 0;
        inherit = inherited;
        picking = false;
    }

    private void move(int direction) {
        move(selected, selected + direction);
        renderDraft();
    }

    private void move(int from, int to) {
        if (from < 0 || to < 0 || to >= rows.size() || from == to) return;
        rows.add(to, rows.remove(from));
        selected = to;
        markEdited();
    }

    private void edited() {
        markEdited();
        renderDraft();
    }

    private void markEdited() {
        inherit = false;
        picking = false;
        error = "";
    }

    private void submit() {
        if (waiting || defaults == null || rows.stream().anyMatch(row -> row.selector == null)) return;
        AiOrient snapshot = draft();
        if (!snapshot.fitsEditLimits()) { error = "invalid"; renderDraft(); return; }
        waiting = true;
        renderDraft();
        PacketDistributor.sendToServer(new AiRelationsEditPayload(menu.containerId, menu.session(), Optional.of(snapshot)));
    }

    private AiOrient draft() {
        return inherit ? AiOrient.EMPTY : new AiOrient(Optional.of(rows.stream()
                .map(row -> new TargetRelationRule(row.relation, row.selector)).toList()));
    }

    private void renderDraft() {
        var list = ruleList;
        ruleDrag = null;
        ruleButtons.clear();
        double scroll = list.getScrollTop();
        list.setInnerHTML("");
        for (int i = 0; i < rows.size(); i++) {
            int index = i;
            var row = rows.get(i);
            var button = node(list, "button", i == selected ? "rule-row selected" : "rule-row", "");
            ruleButtons.add(button);
            node(button, "span", "order", number(i));
            if (row.selector == null) {
                node(button, "span", "condition", text("choose_object"));
            } else {
                var match = choice(row.selector);
                // Keep text on leaf elements: AUI can skip raw text nodes in a rule cell.
                if (match.label.isEmpty()) {
                    node(button, "span", "condition tag-id", match.tagId);
                } else if (match.tagId.isEmpty()) {
                    node(button, "span", "condition", match.label);
                } else {
                    label(node(button, "span", "condition condition-lines", ""), match);
                }
            }
            node(button, "span", "relation rule-relation " + relationId(row.relation), relation(row.relation));
            button.addEventListener("mousedown", event -> {
                if (event instanceof MouseEvent mouse && mouse.button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                        && !waiting && !isDraggingRule() && ruleButtons.size() > 1) {
                    ruleDrag = new RuleDrag(index, mouse, ruleList.getBoundingClientRect().top, ruleList.getScrollTop());
                }
            });
            // AUI also sends moves and releases directly to the pressed row outside its hitbox.
            button.addEventListener("mousemove", event -> {
                if (event instanceof MouseEvent mouse) dragRule(index, mouse);
            });
            button.addEventListener("mouseup", event -> {
                if (event instanceof MouseEvent mouse && mouse.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) releaseRule(index, mouse);
            });
            button.addEventListener("click", event -> {
                if (waiting || isDraggingRule() || index >= ruleButtons.size() || ruleButtons.get(index) != button) return;
                selected = index;
                picking = false;
                renderDraft();
            });
        }
        list.setScrollTop(scroll);
        boolean ready = defaults != null;
        boolean missing = rows.stream().anyMatch(row -> row.selector == null);
        boolean changed = ready && (missing || !draft().equals(menu.initialOverride()));
        boolean noTable = ready && inherit && defaults.isEmpty();
        element("empty").setTextContent(text(!ready ? "loading" : noTable ? "legacy" : "empty"));
        show("empty", rows.isEmpty());
        show("first_match", ready && !noTable);
        element("status").setTextContent(waiting ? text("waiting") : !error.isEmpty() ? text(error)
                : missing ? text("missing") : changed ? text("pending") : "");
        disabled("add", !ready || waiting || rows.size() >= AiOrient.MAX_EDIT_ROWS);
        disabled("clear", !ready || waiting || (!inherit && rows.isEmpty()));
        disabled("restore", !ready || waiting || inherit);
        disabled("apply", !changed || waiting || missing || (!inherit && rows.size() > AiOrient.MAX_EDIT_ROWS));
        renderInspector();
    }

    private boolean isDraggingRule() {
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
            double origin = ruleList.getBoundingClientRect().top - ruleList.getScrollTop();
            drag.layout = new AiRuleDragLayout(ruleButtons.stream().map(button -> {
                var rect = button.getBoundingClientRect();
                return new AiRuleDragLayout.Slot(rect.top - origin, rect.bottom - origin);
            }).toList(), index);
            drag.shifts = new AiRuleDragLayout.OffsetMotion[ruleButtons.size()];
            Tooltip.hide(document);
            setRuleClass(index, "dragging");
        }
        previewRule(drag, ruleList.getBoundingClientRect(), System.nanoTime());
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
        var viewport = ruleList.getBoundingClientRect();
        long now = System.nanoTime();
        previewRule(drag, viewport, now);
        int destination = inRuleList(drag, viewport) ? drag.destination : index;
        shiftRules(drag, destination, false, now);
        drag.shifts[index] = new AiRuleDragLayout.OffsetMotion(drag.offset, drag.layout.offsetFor(index, destination), now);
        drag.released = true;
        move(index, destination);
        mouse.preventDefault();
    }

    private void updateRuleDrag() {
        var drag = ruleDrag;
        if (drag == null) return;
        long now = System.nanoTime();
        if (drag.released) {
            if (drag.shifts[drag.source].finished(now)) renderDraft();
            else animateRuleShifts(drag, now);
            return;
        }
        long window = minecraft.getWindow().getWindow();
        if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_FALSE
                || GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_RELEASE) {
            if (drag.layout == null) ruleDrag = null;
            else renderDraft();
            return;
        }
        if (drag.layout == null) return;
        var viewport = ruleList.getBoundingClientRect();
        if (drag.lastFrame != 0 && inRuleList(drag, viewport)) {
            double edge = Math.min(16, viewport.height / 3);
            double distance = Math.max(viewport.top + edge - drag.y, 0) - Math.max(drag.y - (viewport.bottom - edge), 0);
            if (edge > 0 && distance != 0) {
                double elapsed = Math.min(0.05, (now - drag.lastFrame) / 1e9);
                double maxScroll = Math.max(0, ruleList.scrollHeight - ruleList.getClientHeight());
                double next = ruleList.getTargetScrollTop() - 240 * elapsed * distance / edge;
                ruleList.setScrollTop(Math.clamp(next, 0, maxScroll));
            }
        }
        drag.lastFrame = now;
        previewRule(drag, viewport, now);
        animateRuleShifts(drag, now);
    }

    private static boolean inRuleList(RuleDrag drag, Element.DOMRect viewport) {
        return drag.x >= viewport.left && drag.x < viewport.right && drag.y >= viewport.top && drag.y < viewport.bottom;
    }

    private void previewRule(RuleDrag drag, Element.DOMRect viewport, long now) {
        double offset = drag.y - viewport.top + ruleList.getScrollTop() - drag.startInList;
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
        String classes = index == selected ? "rule-row selected" : "rule-row";
        ruleButtons.get(index).setAttribute("class", extra.isEmpty() ? classes : classes + " " + extra);
    }

    private void translateRule(int index, double offset) {
        double pixels = Math.round(offset * 100) / 100.0;
        ruleButtons.get(index).setInlineStyleProperty("transform", "translateY(" + pixels + "px)");
    }

    private void renderInspector() {
        show("inspector", selected >= 0 && selected < rows.size());
        if (selected < 0 || selected >= rows.size()) return;
        var row = rows.get(selected);
        element("inspector_title").setTextContent(picking ? text("choose", type(row.type)) : text("row", number(selected)));
        show("row_actions", !picking);
        show("back", picking);
        show("editor", !picking);
        show("picker", picking);
        if (picking) { renderChoices(); return; }
        disabled("up", waiting || selected == 0);
        disabled("down", waiting || selected == rows.size() - 1);
        disabled("remove", waiting);
        disabled("choose", waiting);
        element("type_label").setTextContent(text("type"));
        element("relation_label").setTextContent(text("relation"));
        element("object_label").setTextContent(text("object"));
        element("type").setValue(row.type.name());
        element("relation_select").setValue(row.relation.name());
        disabled("type", waiting);
        disabled("relation_select", waiting);
        show("parameter", row.type != Selector.Type.ANY);
        describe(element("value"), row.selector);
    }

    private <T extends Enum<T>> void fillSelect(Element field, T[] values, java.util.function.Function<T, String> label) {
        field.setInnerHTML("");
        for (T value : values) node(field, "option", "", label.apply(value)).setAttribute("value", value.name());
    }

    private void openPicker() {
        var row = rows.get(selected);
        choices = switch (row.type) {
            case ENTITY_TYPE -> BuiltInRegistries.ENTITY_TYPE.entrySet().stream().map(entry -> new Choice(
                    new EntityTypeSelector(entry.getKey().location()), entry.getValue().getDescription().getString(), "")).toList();
            case ENTITY_TYPE_TAG -> minecraft.level.registryAccess().registryOrThrow(Registries.ENTITY_TYPE).getTagNames()
                    .map(tag -> choice(new EntityTypeTagSelector(tag))).toList();
            case TEAM -> minecraft.level.getScoreboard().getPlayerTeams().stream().map(team -> new Choice(
                    new TeamSelector(team.getName()), team.getDisplayName().getString(), "")).toList();
            case HOSTILITY -> java.util.Arrays.stream(Hostility.values()).map(value -> choice(new HostilitySelector(value))).toList();
            case ANY -> List.of();
        };
        choices = choices.stream().sorted(Comparator.comparing(Choice::label).thenComparing(Choice::tagId)).toList();
        query = "";
        element("search").setValue(query);
        element("search").setPlaceholder(text(row.type == Selector.Type.ENTITY_TYPE_TAG ? "tag_search" : "search"));
        picking = true;
        renderDraft();
    }

    private void renderChoices() {
        if (!picking) return;
        var list = element("choices");
        list.setInnerHTML("");
        String term = query.strip().toLowerCase(Locale.ROOT);
        int count = 0;
        for (var choice : choices) {
            if (!choice.label.toLowerCase(Locale.ROOT).contains(term) && !choice.tagId.contains(term)) continue;
            var button = node(list, "button", "candidate", "");
            label(button, choice);
            button.addEventListener("click", event -> {
                if (waiting || isDraggingRule()) return;
                var row = rows.get(selected);
                if (choice.selector.equals(row.selector)) { picking = false; renderDraft(); return; }
                rows.set(selected, new Row(row.type, row.relation, choice.selector));
                edited();
            });
            count++;
        }
        list.setScrollTop(0);
        element("candidate_count").setTextContent(count == 0 ? text("no_choices") : "");
    }

    private Choice choice(Selector selector) {
        return switch (selector) {
            case AnySelector ignored -> new Choice(selector, type(Selector.Type.ANY), "");
            case HostilitySelector hostility -> new Choice(selector, text("hostility." + hostility.hostility().name().toLowerCase(Locale.ROOT)), "");
            case EntityTypeSelector entity -> new Choice(selector, BuiltInRegistries.ENTITY_TYPE.getOptional(entity.entityType())
                    .map(value -> value.getDescription().getString()).orElseGet(() -> text("unavailable")), "");
            case TeamSelector team -> {
                var actual = minecraft.level.getScoreboard().getPlayerTeam(team.name());
                yield new Choice(selector, actual == null ? text("unavailable") : actual.getDisplayName().getString(), "");
            }
            case EntityTypeTagSelector tag -> {
                ResourceLocation id = tag.tag().location();
                String key = "tag.entity_type." + id.getNamespace() + "." + id.getPath().replace('/', '.');
                boolean available = minecraft.level.registryAccess().registryOrThrow(Registries.ENTITY_TYPE).getTag(tag.tag()).isPresent();
                yield new Choice(selector, available ? Component.translatableWithFallback(key, "").getString() : text("unavailable"), "#" + id);
            }
        };
    }

    private void describe(Element parent, Selector selector) {
        parent.setInnerHTML("");
        if (selector == null) node(parent, "span", "", text("choose_object"));
        else label(parent, choice(selector));
    }

    private void label(Element parent, Choice choice) {
        if (!choice.label.isEmpty()) node(parent, "span", "name", choice.label);
        if (!choice.tagId.isEmpty()) node(parent, "span", "tag-id", choice.tagId);
    }

    private void action(String key, Runnable run) {
        var button = element(key);
        String label = text(key.equals("choose") ? "choose_object" : key);
        button.setAttribute("aria-label", label);
        if (List.of("add", "up", "down", "remove", "back").contains(key)) {
            Tooltip.bind(button, () -> label, TOOL_HINT);
        }
        button.addEventListener("click", event -> { if (!button.isDisabled() && !isDraggingRule()) run.run(); });
    }
    private Element element(String id) { return document.getElementById(id); }
    private void disabled(String id, boolean disabled) { element(id).setDisabled(disabled); }
    private void show(String id, boolean visible) { element(id).setAttribute("style", visible ? "" : "display:none"); }
    private Element node(Element parent, String tag, String classes, String content) {
        var node = document.createElement(tag);
        if (!classes.isEmpty()) node.setAttribute("class", classes);
        if (!content.isEmpty()) node.setTextContent(content);
        parent.append(node);
        return node;
    }
    private static String text(String key, Object... args) {
        return MMLanguageRegistry.valueOf("GUI_AI_RELATIONS_" + key.replace('.', '_').toUpperCase(Locale.ROOT)).component(args).getString();
    }
    private static String number(int index) { return String.format(Locale.ROOT, "%02d", index + 1); }
    private static String type(Selector.Type type) { return text("type." + type.name().toLowerCase(Locale.ROOT)); }
    private static String relationId(TargetRelation relation) { return relation.name().toLowerCase(Locale.ROOT); }
    private static String relation(TargetRelation relation) { return text("relation." + relationId(relation)); }
}
