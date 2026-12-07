package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import com.sighs.apricityui.ui.Tooltip;
import io.github.sweetzonzi.machine_max.client.render.gui.element.VehicleModelElement;
import io.github.sweetzonzi.machine_max.client.render.gui.seat.SeatMapLayout;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem.Settings;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.AiOrient;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.DecideAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.FireAllocationAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.*;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetRelation;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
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
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * AI 子系统的现场维护页。AUI 持有可编辑的草稿和预览，原版容器持有服务端维护会话。
 */
public final class BasicAiRelationsScreen extends ApricityScreen implements MenuAccess<BasicAiRelationsMenu> {
    static final Tooltip.Options TOOL_HINT = new Tooltip.Options("mm-ai-tool-hint",
            "background:rgba(0,0,0,0.84);color:#ffffff;box-shadow:none;"
                    + "border:0;border-left:2px solid #ec3e40;padding:2px 5px;"
                    + "font-family:unset;font-size:9px;font-weight:400;line-height:12px;"
                    + "white-space:nowrap;overflow-wrap:normal;",
            6, 8, 220);

    private final BasicAiRelationsMenu menu;
    private final BasicAiScoreEditor scores = new BasicAiScoreEditor(this::scoresEdited, this::choicesFor, this::choice);
    private Document document;
    private Element ruleList;
    @Nullable private VehicleModelElement locatorModel;
    private Optional<List<TargetRelationRule>> defaults;
    private final List<Row> rows = new ArrayList<>();
    private final AiRuleList relationRows = new AiRuleList(this::renderDraft, this::move);
    private String inspectorMarkup;
    private List<Choice> choices = List.of();
    private int selected = -1;
    private boolean inherit;
    private boolean picking;
    private boolean waiting;
    private boolean switching;
    private boolean locatorExpanded;
    private float scanRange;
    private float defaultDistance;
    private FireAllocationAttr defaultFire = FireAllocationAttr.DEFAULT;
    @Nullable private FireMode fireOverride;
    private int defaultRetarget = DecideAttr.NO_RETARGET;
    private String distance = "";
    private String burst = "";
    private String pause = "";
    private String retargetTicks = "";
    private String query = "";
    private String error = "";

    private enum FireMode {
        CONTINUOUS, CYCLIC;

        static FireMode of(FireAllocationAttr fire) { return fire.isCyclic() ? CYCLIC : CONTINUOUS; }
    }

    private record Row(Selector.Type type, TargetRelation relation, Selector selector) {
        Row(TargetRelationRule rule) { this(rule.selector().type(), rule.relation(), rule.selector()); }
    }
    record Choice(Selector selector, String label, String tagId) {
        boolean matches(String filter) {
            return label.toLowerCase(Locale.ROOT).contains(filter)
                    || tagId.toLowerCase(Locale.ROOT).contains(filter)
                    || io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule
                    .selectorValue(selector).toLowerCase(Locale.ROOT).contains(filter);
        }
    }

    public BasicAiRelationsScreen(BasicAiRelationsMenu menu, Inventory inventory, Component title) {
        super("machine_max/maintenance/ai_relations.html");
        this.menu = menu;
        setPauseGame(false);
        setShowDefaultBackground(true);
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
            switching = false;
            switch (result) {
                case APPLIED, CLOSED -> { onClose(); return; }
                case ACTIVATION_CHANGED -> renderFooter();
                case INVALID_RULES, INVALID_ENGAGEMENT -> {
                    error = result == BasicAiRelationsMenu.Result.INVALID_RULES ? "invalid" : "invalid_engagement";
                    renderDraft();
                }
                case INVALID_TARGETING -> {
                    error = "invalid_targeting";
                    renderDraft();
                }
            }
        }
        var target = menu.clientTarget();
        if (target != null && defaults == null) {
            defaults = target.getDefaultTargetRelations();
            scanRange = target.getScanRange();
            defaultDistance = target.getDefaultEngageRange();
            defaultFire = target.getDefaultFireAllocation();
            defaultRetarget = target.getDefaultRetargetIntervalTicks();
            var snapshot = menu.initialOverride().rules().targetRelations();
            load(snapshot.or(() -> defaults), snapshot.isEmpty());
            loadEngagement(menu.initialOverride());
            scores.load(target.getDefaultTargetScores(), menu.initialOverride().targetScores());
            renderDraft();
        }
        renderDevice(target);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (scores.closePicker()) return true;
            if (relationRows.cancelDrag() || scores.cancelDrag()) return true;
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
        relationRows.resetDrag();
        scores.resetDrag();
        super.resize(minecraft, width, height);
        if (ruleList != null) renderDevice(menu.clientTarget());
    }

    /**
     * 在客户端渲染线程先推进规则拖动动画，再绘制 AUI 文档。
     *
     * @param graphics 界面绘制上下文
     * @param mouseX 鼠标横坐标，单位为 GUI 像素
     * @param mouseY 鼠标纵坐标，单位为 GUI 像素
     * @param partialTick 当前帧在相邻客户端 tick 间的插值比例
     */
    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        long window = minecraft.getWindow().getWindow();
        relationRows.update(window);
        scores.updateDrag(window);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    /**
     * 在客户端渲染线程应用原版菜单模糊，绘制时机早于 AUI 文档，不叠加原版背景底色。
     *
     * @param graphics 界面绘制上下文
     * @param mouseX 鼠标横坐标，单位为 GUI 像素；全屏模糊不依赖此坐标
     * @param mouseY 鼠标纵坐标，单位为 GUI 像素；全屏模糊不依赖此坐标
     * @param partialTick 当前帧在相邻客户端 tick 间的插值比例
     */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 模糊读取当前帧缓冲，先提交已经排队的图元。
        graphics.flush();
        renderBlurredBackground(partialTick);
    }

    /**
     * 在客户端主线程清理拖动、预览缓冲和提示，并在本页仍持有容器时关闭维护会话。
     */
    @Override
    public void removed() {
        if (locatorModel != null) locatorModel.releaseMaintenanceSurface();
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

    /**
     * 在客户端主线程为当前 AUI 文档绑定控件和事件。
     * 每套 DOM 节点只绑定一次；文档重载换掉节点时释放旧预览的缓冲。
     */
    private void bind() {
        var list = element("rows");
        if (ruleList == list) return;
        ruleList = list;
        var template = element("inspector_template");
        inspectorMarkup = template.getInnerHTML();
        template.remove();
        element("relation_actions_col").setTextContent(text("actions"));
        scores.bind(document);
        if (locatorModel != null) locatorModel.releaseMaintenanceSurface();
        locatorModel = element("locator") instanceof VehicleModelElement model ? model : null;
        for (String key : List.of("title", "order", "condition", "relation", "apply", "cancel", "restore_all", "clear", "first_match",
                "rules_heading", "strategy", "distance_label", "fire_label", "burst_label", "pause_label", "device", "locate",
                "activate", "deactivate", "retarget_label", "retarget_off", "continuous", "cyclic")) {
            element(key).setTextContent(text(key));
        }
        action("add", () -> {
            rows.add(new Row(Selector.Type.ENTITY_TYPE, TargetRelation.NEUTRAL, null));
            selected = rows.size() - 1;
            edited();
            relationRows.reveal(selected);
        });
        action("cancel", this::onClose);
        // 清空创建显式空规则表；恢复默认移除对应实例覆盖。
        action("clear", () -> { load(Optional.of(List.of()), false); edited(); });
        resetButton("rules_reset", "rules_heading", () -> { load(defaults, true); error = ""; renderDraft(); });
        action("restore_all", () -> { load(defaults, true); loadEngagement(Settings.INHERIT); scores.restore(); error = ""; renderDraft(); });
        action("apply", this::submit);
        action("activate", () -> requestActivation(true));
        action("deactivate", () -> requestActivation(false));
        action("locate", () -> { locatorExpanded = !locatorExpanded; renderDevice(menu.clientTarget()); });
        resetButton("distance_reset", "distance_label", () -> { distance = ""; engagementEdited(); });
        resetButton("retarget_reset", "retarget_label", () -> { retargetTicks = ""; engagementEdited(); });
        resetButton("fire_reset", "fire_label", () -> { loadFire(Optional.empty()); engagementEdited(); });
        action("continuous", () -> { fireOverride = FireMode.CONTINUOUS; engagementEdited(); });
        action("cyclic", () -> { fireOverride = FireMode.CYCLIC; engagementEdited(); });
        action("retarget_off", () -> { retargetTicks = Integer.toString(DecideAttr.NO_RETARGET); engagementEdited(); });
        element("distance_input").addEventListener("input", event -> { distance = element("distance_input").getValue(); engagementEdited(); });
        element("burst_input").addEventListener("input", event -> {
            burst = element("burst_input").getValue();
            fireOverride = FireMode.CYCLIC;
            engagementEdited();
        });
        element("pause_input").addEventListener("input", event -> {
            pause = element("pause_input").getValue();
            fireOverride = FireMode.CYCLIC;
            engagementEdited();
        });
        element("retarget_input").addEventListener("input", event -> {
            retargetTicks = element("retarget_input").getValue();
            engagementEdited();
        });
        renderDraft();
        renderDevice(menu.clientTarget());
    }

    private void load(Optional<List<TargetRelationRule>> table, boolean inherited) {
        rows.clear();
        table.ifPresent(list -> list.forEach(rule -> rows.add(new Row(rule))));
        selected = -1;
        inherit = inherited;
        picking = false;
    }

    private void move(int from, int to) {
        if (from < 0 || to < 0 || from >= rows.size() || to >= rows.size() || from == to) return;
        rows.add(to, rows.remove(from));
        selected = AiRuleList.selectionAfterMove(selected, from, to);
        inherit = false;
        error = "";
    }

    private void removeRule(int index) {
        rows.remove(index);
        if (selected == index) { selected = -1; picking = false; }
        else if (selected > index) selected--;
        inherit = false;
        error = "";
        renderDraft();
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

    private void loadEngagement(Settings snapshot) {
        distance = snapshot.engageRange().map(value -> Float.toString(value)).orElse("");
        retargetTicks = snapshot.retargetIntervalTicks().map(Object::toString).orElse("");
        loadFire(snapshot.fireAllocation());
    }

    private void loadFire(Optional<FireAllocationAttr> override) {
        var fire = override.filter(FireAllocationAttr::isCyclic).orElse(defaultFire);
        fireOverride = override.map(FireMode::of).orElse(null);
        burst = Integer.toString(fire.isCyclic() ? fire.burstTicks() : 20);
        pause = Integer.toString(fire.isCyclic() ? fire.burstPauseTicks() : 20);
    }

    private void resetButton(String id, String label, Runnable reset) {
        var button = element(id);
        button.setTextContent(text("restore"));
        button.setAttribute("aria-label", text(label) + " · " + text("restore"));
        onAction(button, reset);
    }

    private void scoresEdited() {
        error = "";
        renderFooter();
    }

    private void engagementEdited() {
        error = "";
        renderStrategy();
        renderFooter();
    }

    private float readDistance() {
        try { return Float.parseFloat(distance.strip()); }
        catch (NumberFormatException ignored) { return Float.NaN; }
    }

    private static int readTicks(String value) {
        try { return Integer.parseInt(value.strip()); }
        catch (NumberFormatException ignored) { return 0; }
    }

    private String engagementError() {
        if (!distance.isBlank() && !Settings.validDistance(readDistance(), scanRange)) {
            return text("distance_error", scanRange);
        }
        if (fireOverride == FireMode.CYCLIC && (!validTicks(readTicks(burst)) || !validTicks(readTicks(pause)))) {
            return text("time_error", FireAllocationAttr.MAX_TICKS);
        }
        if (!retargetTicks.isBlank() && !Settings.validRetarget(readTicks(retargetTicks))) {
            return text("time_error", DecideAttr.MAX_RETARGET_INTERVAL_TICKS);
        }
        return "";
    }

    private static boolean validTicks(int ticks) { return ticks > 0 && ticks <= FireAllocationAttr.MAX_TICKS; }

    /**
     * 在客户端主线程将交战策略草稿写入 AUI，显示当前模式需要的字段及探测上限。
     * 在会话的初始值到达前隐藏编辑项，等待应用回执时禁用编辑。
     */
    private void renderStrategy() {
        boolean ready = defaults != null;
        show("strategy_fields", ready);
        if (!ready) return;
        var fire = fireOverride == null ? FireMode.of(defaultFire) : fireOverride;
        int retarget = retargetTicks.isBlank() ? defaultRetarget : readTicks(retargetTicks);
        attribute("distance_input", "placeholder", Float.toString(defaultDistance));
        attribute("retarget_input", "placeholder", Integer.toString(defaultRetarget));
        value("distance_input", distance);
        value("burst_input", burst);
        value("pause_input", pause);
        value("retarget_input", retargetTicks);
        show("burst_fields", fire == FireMode.CYCLIC);
        attribute("continuous", "aria-pressed", Boolean.toString(fire == FireMode.CONTINUOUS));
        attribute("cyclic", "aria-pressed", Boolean.toString(fire == FireMode.CYCLIC));
        attribute("retarget_off", "aria-pressed", Boolean.toString(retarget == DecideAttr.NO_RETARGET));
        write("scan_range", text("scan_range", scanRange));
        write("strategy_error", engagementError());
        disabled("distance_reset", waiting || distance.isBlank());
        disabled("retarget_reset", waiting || retargetTicks.isBlank());
        disabled("fire_reset", waiting || fireOverride == null);
        for (String id : List.of("continuous", "cyclic", "distance_input", "burst_input", "pause_input",
                "retarget_off", "retarget_input")) disabled(id, waiting);
    }

    /**
     * 在客户端主线程更新启停按钮、异常提示及载具预览的可见性，不修改设备配置。
     *
     * @param target 会话绑定的客户端子系统；为 {@code null} 时禁用启停并隐藏预览
     */
    private void renderDevice(@Nullable BasicAiSubsystem target) {
        // 高亮反映启停请求，不代表设备一定在工作；设备不可工作时另外提示。
        boolean requested = target != null && target.isActivationRequested();
        boolean unavailable = target != null && (target.isDestroyed() || (requested && !target.isActive()));
        write("activation_notice", switching ? text("switching") : unavailable ? text("unavailable_state") : "");
        show("activation_notice", switching || unavailable);
        attribute("activate", "aria-pressed", Boolean.toString(requested));
        attribute("deactivate", "aria-pressed", Boolean.toString(target != null && !requested));
        boolean activationLocked = target == null || !target.isInteractable() || switching || waiting;
        disabled("activate", activationLocked);
        disabled("deactivate", activationLocked);
        boolean canLocate = target != null && target.getSubPart().part.assembly instanceof VehicleCore vehicle
                && SeatMapLayout.snapshot(vehicle).bounds() != null;
        // 小窗口按需展开预览，给主要编辑区保留空间。
        boolean compact = width < 360 || height < 205;
        show("locate", compact && canLocate);
        show("locator", canLocate && (!compact || locatorExpanded));
        attribute("locate", "aria-expanded", Boolean.toString(locatorExpanded));
        if (locatorModel != null) locatorModel.setMaintenanceTarget(target);
    }

    /**
     * 在客户端主线程发送独立的启停请求，不提交也不丢弃配置草稿。
     * 等待服务端回执期间锁定启停，忽略与当前请求状态相同的点击。
     *
     * @param enabled 为真时请求启用，否则请求停用
     */
    private void requestActivation(boolean enabled) {
        var target = menu.clientTarget();
        if (target == null || !target.isInteractable() || waiting || switching || target.isActivationRequested() == enabled) return;
        switching = true;
        renderDevice(target);
        renderFooter();
        PacketDistributor.sendToServer(new AiRelationsEditPayload(menu.containerId, menu.session(), Optional.empty(), Optional.of(enabled)));
    }

    /**
     * 在客户端主线程校验并提交规则与交战策略草稿，不包含启停请求。
     * 草稿不完整、超出编辑限制或已有请求在途时不发送。
     */
    private void submit() {
        if (waiting || switching || defaults == null || rows.stream().anyMatch(row -> row.selector == null)
                || !engagementError().isEmpty() || !scores.valid()) return;
        Settings snapshot = draft();
        if (!snapshot.rules().fitsEditLimits()) { error = "invalid"; renderDraft(); return; }
        waiting = true;
        renderDraft();
        renderDevice(menu.clientTarget());
        PacketDistributor.sendToServer(new AiRelationsEditPayload(menu.containerId, menu.session(), Optional.of(snapshot), Optional.empty()));
    }

    private Settings draft() {
        var rules = inherit ? AiOrient.EMPTY : new AiOrient(Optional.of(rows.stream()
                .map(row -> new TargetRelationRule(row.relation, row.selector)).toList()));
        var fire = switch (fireOverride) {
            case null -> Optional.<FireAllocationAttr>empty();
            case CONTINUOUS -> Optional.of(FireAllocationAttr.DEFAULT);
            case CYCLIC -> Optional.of(new FireAllocationAttr(readTicks(burst), readTicks(pause)));
        };
        return new Settings(rules, distance.isBlank() ? Optional.empty() : Optional.of(readDistance()),
                fire, scores.override(), retargetTicks.isBlank() ? Optional.empty() : Optional.of(readTicks(retargetTicks)));
    }

    private void renderDraft() {
        scores.setWaiting(waiting);
        relationRows.begin(document, ruleList);
        for (int i = 0; i < rows.size(); i++) {
            int index = i;
            var row = rows.get(i);
            var entry = relationRows.add(index, rows.size(), selected == index, waiting, "relation-summary", () -> {
                selected = selected == index ? -1 : index;
                picking = false;
                renderDraft();
            }, this::removeRule);
            var button = entry.summary();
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
            if (selected == index) renderInspector(entry.card(), row);
        }
        renderStrategy();
        renderFooter();
    }

    private void renderFooter() {
        boolean ready = defaults != null;
        boolean missing = rows.stream().anyMatch(row -> row.selector == null);
        boolean validEngagement = ready && engagementError().isEmpty() && scores.valid();
        boolean changed = ready && (missing || !validEngagement || !draft().equals(menu.initialOverride()));
        boolean noTable = ready && inherit && defaults.isEmpty();
        element("empty").setTextContent(text(!ready ? "loading" : noTable ? "legacy" : "empty"));
        show("empty", rows.isEmpty());
        show("first_match", ready && !noTable);
        element("status").setTextContent(waiting ? text("waiting") : !error.isEmpty() ? text(error)
                : missing ? text("missing") : changed ? text("pending") : "");
        disabled("add", !ready || waiting || rows.size() >= AiOrient.MAX_EDIT_ROWS);
        disabled("clear", !ready || waiting || (!inherit && rows.isEmpty()));
        disabled("rules_reset", !ready || waiting || inherit);
        disabled("restore_all", !ready || waiting || inherit && distance.isBlank() && fireOverride == null
                && retargetTicks.isBlank() && scores.inherited());
        disabled("apply", !changed || waiting || switching || missing || !validEngagement || (!inherit && rows.size() > AiOrient.MAX_EDIT_ROWS));
    }

    private boolean isDraggingRule() {
        return relationRows.isDragging() || scores.isDragging();
    }

    private void renderInspector(Element parent, Row row) {
        node(parent, "div", "inspector", "").setInnerHTML(inspectorMarkup);
        bindInspector();
        element("inspector_title").setTextContent(picking ? text("choose", type(row.type)) : text("row", number(selected)));
        show("back", picking);
        show("editor", !picking);
        show("picker", picking);
        if (picking) {
            element("search").setPlaceholder(text(row.type == Selector.Type.ENTITY_TYPE_TAG ? "tag_search" : "search"));
            renderChoices();
            return;
        }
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

    private void bindInspector() {
        action("choose", this::openPicker);
        action("back", () -> { picking = false; renderDraft(); });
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
    }

    private <T extends Enum<T>> void fillSelect(Element field, T[] values, java.util.function.Function<T, String> label) {
        field.setInnerHTML("");
        for (T value : values) node(field, "option", "", label.apply(value)).setAttribute("value", value.name());
    }

    private void openPicker() {
        var row = rows.get(selected);
        choices = choicesFor(row.type);
        query = "";
        picking = true;
        renderDraft();
    }

    private List<Choice> choicesFor(Selector.Type type) {
        List<Choice> options = switch (type) {
            case ENTITY_TYPE -> BuiltInRegistries.ENTITY_TYPE.entrySet().stream().map(entry -> new Choice(
                    new EntityTypeSelector(entry.getKey().location()), entry.getValue().getDescription().getString(), "")).toList();
            case ENTITY_TYPE_TAG -> minecraft.level.registryAccess().registryOrThrow(Registries.ENTITY_TYPE).getTagNames()
                    .map(tag -> choice(new EntityTypeTagSelector(tag))).toList();
            case TEAM -> minecraft.level.getScoreboard().getPlayerTeams().stream().map(team -> new Choice(
                    new TeamSelector(team.getName()), team.getDisplayName().getString(), "")).toList();
            case HOSTILITY -> java.util.Arrays.stream(Hostility.values()).map(value -> choice(new HostilitySelector(value))).toList();
            case ANY -> List.of();
        };
        return options.stream().sorted(Comparator.comparing(Choice::label).thenComparing(Choice::tagId)).toList();
    }

    private void renderChoices() {
        if (!picking) return;
        var list = element("choices");
        list.setInnerHTML("");
        String term = query.strip().toLowerCase(Locale.ROOT);
        int count = 0;
        for (var choice : choices) {
            if (!choice.matches(term)) continue;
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
        onAction(button, run);
    }

    private void onAction(Element button, Runnable run) {
        button.addEventListener("click", event -> { if (!button.isDisabled() && !isDraggingRule()) run.run(); });
    }
    private Element element(String id) { return document.getElementById(id); }
    private void disabled(String id, boolean disabled) {
        var element = element(id);
        if (element.isDisabled() != disabled) element.setDisabled(disabled);
    }
    private void show(String id, boolean visible) { attribute(id, "style", visible ? "" : "display:none"); }
    private void attribute(String id, String name, String value) {
        var element = element(id);
        if (!value.equals(element.getAttribute(name))) element.setAttribute(name, value);
    }
    private void value(String id, String value) {
        var element = element(id);
        if (!value.equals(element.getValue())) element.setValue(value);
    }
    private void write(String id, String value) {
        var element = element(id);
        if (!value.equals(element.getTextContent())) element.setTextContent(value);
    }
    private Element node(Element parent, String tag, String classes, String content) {
        var node = document.createElement(tag);
        if (!classes.isEmpty()) node.setAttribute("class", classes);
        if (!content.isEmpty()) node.setTextContent(content);
        // Keep the registered element that AUI actually attaches to the document.
        return parent.appendChild(node);
    }
    static String text(String key, Object... args) {
        var entry = MMLanguageRegistry.valueOf("GUI_AI_RELATIONS_" + key.replace('.', '_').toUpperCase(Locale.ROOT));
        if (!entry.content.containsKey(MMLanguageRegistry.Locale.en_us)) {
            return Component.translatableWithFallback(entry.tag, entry.content.get(MMLanguageRegistry.Locale.zh_cn), args).getString();
        }
        return entry.component(args).getString();
    }
    static String number(int index) { return String.format(Locale.ROOT, "%02d", index + 1); }
    static String type(Selector.Type type) { return text("type." + type.name().toLowerCase(Locale.ROOT)); }
    private static String relationId(TargetRelation relation) { return relation.name().toLowerCase(Locale.ROOT); }
    private static String relation(TargetRelation relation) { return text("relation." + relationId(relation)); }
}
