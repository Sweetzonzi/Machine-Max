package io.github.sweetzonzi.machine_max.client.render.gui.panel;

import com.mojang.blaze3d.platform.InputConstants;
import com.sighs.apricityui.ui.ToastManager;
import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.mojang.logging.LogUtils;
import io.github.sweetzonzi.machine_max.common.mech.control.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Tab 03 编辑配置面板。<br>
 * 三栏布局：左栏控制组列表（CRUD）、中栏组详情+绑定列表+GUI列表、右栏详情编辑表单。<br>
 * 所有编辑操作使用内部可变副本，在保存时构造不可变的 ControlGroupSet 发送到服务端。
 */
@OnlyIn(Dist.CLIENT)
public class PanelConfigEditor {

    private static final Logger LOGGER = LogUtils.getLogger();

    // ============================================================
    //  可变工作副本（由于 ControlGroup/ControlBinding 的不可变性，
    //  用内部数据类存储编辑器中的变更）
    // ============================================================

    /** 当前选中的控制组索引，0 = baseGroup，1+ = subGroups */
    private static int selGroup = 0;
    /** 当前选中的按键绑定索引，-1 = 无 */
    private static int selBinding = -1;
    /** 当前选中的 GUI 交互元素索引，-1 = 无 */
    private static int selAction = -1;

    /** 编辑器级别的工作数据副本 */
    private static List<GroupEditData> groupList;
    private static List<ActionEditData> actionList;
    private static int editActiveIndex;

    /** 是否已初始化（从 ControlGroupSet 加载了一次数据） */
    private static boolean initialized = false;

    // ============================================================
    //  按键捕获模式状态
    //  当用户点击 TRIGGER 字段时进入此模式，等待用户按下实际按键
    // ============================================================

    /** 是否正在等待用户按下按键 */
    private static volatile boolean keyCapturing = false;
    /** 按键捕获模式下，正在被编辑的绑定数据 */
    @Nullable
    private static BindingEditData capturingBinding;
    /** 按键捕获模式下，显示"按下按键..."的元素引用（用于更新显示文本） */
    @Nullable
    private static Element capturingElement;
    /** 按键捕获模式下，当前 Document 引用（用于重新渲染） */
    @Nullable
    private static Document capturingDoc;
    /** 进入捕获模式前的原始 trigger 值（ESC 取消时恢复） */
    private static String preCaptureTrigger = "";

    /**
     * 数据变更回调，由 {@code VehicleControlScreen} 在 {@code init()} 中设置。<br>
     * 编辑器保存配置后调用此回调，通知 Screen 刷新其 {@code controlSet} 引用，
     * 避免客户端数据引用陈旧。
     */
    private static java.util.function.Consumer<ControlGroupSet> onDataChange;

    // ============================================================
    //  内部可变数据类
    // ============================================================

    /** 控制组可变副本 */
    private static class GroupEditData {
        String name;
        String controlMode;         // "INHERIT"/"GROUND"/"FLIGHT"/"SPACE"/"NAUTICAL"
        Map<String, List<String>> moveTargets;
        Map<String, List<String>> viewTargets;
        Map<String, List<String>> regularTargets;
        Map<String, List<String>> mainWeaponTargets;
        Map<String, List<String>> secondaryWeaponTargets;
        /** 越级量表只随组往返，编辑器不提供逐项编辑 */
        Map<String, Integer> priorities;
        List<BindingEditData> bindings = new ArrayList<>();

        GroupEditData(String name, String controlMode,
                      Map<String, List<String>> moveTargets,
                      Map<String, List<String>> viewTargets,
                      Map<String, List<String>> regularTargets,
                      Map<String, List<String>> mainWeaponTargets,
                      Map<String, List<String>> secondaryWeaponTargets,
                      Map<String, Integer> priorities) {
            this.name = name;
            this.controlMode = controlMode;
            this.moveTargets = moveTargets;
            this.viewTargets = viewTargets;
            this.regularTargets = regularTargets;
            this.mainWeaponTargets = mainWeaponTargets;
            this.secondaryWeaponTargets = secondaryWeaponTargets;
            this.priorities = priorities;
        }
    }

    /** 按键绑定可变副本 */
    private static class BindingEditData {
        String trigger;
        String action;              // "PRESS"/"HOLD"/"TOGGLE"
        String channel;
        String pin;
        List<String> targets;
        boolean toggleState;

        BindingEditData(String trigger, String action, String channel, List<String> targets) {
            this(trigger, action, channel, "", targets);
        }

        BindingEditData(String trigger, String action, String channel, String pin, List<String> targets) {
            this.trigger = trigger;
            this.action = action;
            this.channel = channel;
            this.pin = pin != null ? pin : "";
            this.targets = new ArrayList<>(targets);
        }
    }

    /** GUI 交互元素可变副本 */
    private static class ActionEditData {
        String type;                // "PULSE"/"TOGGLE"/"SLIDER"
        String label;
        String channel;
        String pin;
        List<String> targets;
        boolean active;             // TOGGLE 专用
        float value;                // SLIDER 专用
        float min;
        float max;
        float step;

        ActionEditData(String type, String label, String channel, List<String> targets) {
            this(type, label, channel, "", targets);
        }

        ActionEditData(String type, String label, String channel, String pin, List<String> targets) {
            this.type = type;
            this.label = label;
            this.channel = channel;
            this.pin = pin != null ? pin : "";
            this.targets = new ArrayList<>(targets);
        }
    }

    // ============================================================
    //  初始化：从 ControlGroupSet 构建可变副本
    // ============================================================

    /**
     * 从 ControlGroupSet 加载数据到内部可变副本。<br>
     * 只在首次渲染时执行一次，后续编辑在副本上操作。
     */
    private static void ensureInitialized(ControlGroupSet data) {
        if (initialized) return;
        groupList = new ArrayList<>();
        actionList = new ArrayList<>();

        // baseGroup
        GroupEditData base = new GroupEditData(
                data.getBaseGroup().name,
                data.getBaseGroup().controlMode.name(),
                data.getBaseGroup().moveTargets,
                data.getBaseGroup().viewTargets,
                data.getBaseGroup().regularTargets,
                data.getBaseGroup().mainWeaponTargets,
                data.getBaseGroup().secondaryWeaponTargets,
                data.getBaseGroup().priorities
        );
        for (ControlBinding b : data.getBaseGroup().bindings) {
            BindingEditData bed = new BindingEditData(
                    b.trigger, b.action.name(), b.channel, b.pin, b.targets
            );
            bed.toggleState = b.getToggleState();
            base.bindings.add(bed);
        }
        groupList.add(base);

        // sub groups
        for (ControlGroup g : data.getGroups()) {
            GroupEditData ged = new GroupEditData(
                    g.name, g.controlMode.name(),
                    g.moveTargets, g.viewTargets, g.regularTargets,
                    g.mainWeaponTargets, g.secondaryWeaponTargets, g.priorities
            );
            for (ControlBinding b : g.bindings) {
                BindingEditData bed = new BindingEditData(
                        b.trigger, b.action.name(), b.channel, b.pin, b.targets
                );
                bed.toggleState = b.getToggleState();
                ged.bindings.add(bed);
            }
            groupList.add(ged);
        }

        // GUI actions
        for (AbstractGuiAction a : data.getGuiActions()) {
            ActionEditData aed = new ActionEditData(
                    a.type().name(), a.label, a.channel, a.pin, a.targets
            );
            if (a instanceof GuiToggleAction ta) {
                aed.active = ta.isActive();
            } else if (a instanceof GuiSliderAction sa) {
                aed.min = sa.min;
                aed.max = sa.max;
                aed.step = sa.step;
                aed.value = sa.getValue();
            }
            actionList.add(aed);
        }

        editActiveIndex = data.getActiveIndex();
        initialized = true;
    }

    // ============================================================
    //  主入口
    // ============================================================

    public static void render(Document doc, ControlGroupSet data) {
        ensureInitialized(data);
        buildLeftColumn(doc);
        buildMiddleColumn(doc);
        buildRightColumn(doc);
    }

    // ============================================================
    //  左栏：控制组列表（CRUD）
    // ============================================================

    /**
     * 左栏：控制组列表。<br>
     * - header: "GROUPS" + 添加按钮<br>
     * - 列表：baseGroup（蓝色左边框标志）+ 子组列表（hover 显示删除按钮）<br>
     * - footer: "RESET PRESET" 重置按钮
     */
    private static void buildLeftColumn(Document doc) {
        Element left = doc.getElementById("config-left");
        if (left == null) return;
        // 清空
        while (!left.children.isEmpty()) left.children.getFirst().remove();

        // ── 标题行 ──
        Element titleRow = doc.createElement("div");
        titleRow.setAttribute("class", "config-left-title-row");
        Element title = doc.createElement("span");
        title.setAttribute("class", "config-left-title");
        title.innerText = "GROUPS";
        Element addBtn = doc.createElement("div");
        addBtn.setAttribute("class", "config-left-btn-add");
        addBtn.innerText = "+";
        addBtn.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            onAddGroup();
            render(doc, null);
        });
        titleRow.append(title);
        titleRow.append(addBtn);
        left.append(titleRow);

        // ── 控制组列表 ──
        Element listWrap = doc.createElement("div");
        listWrap.setAttribute("class", "config-group-list");
        for (int i = 0; i < groupList.size(); i++) {
            GroupEditData g = groupList.get(i);
            boolean isBase = i == 0;
            boolean isSelected = i == selGroup;

            Element item = doc.createElement("div");
            String itemId = "config-left-item-" + i;
            item.setAttribute("id", itemId);
            String itemClass = "group-list-item";
            if (isBase) itemClass += " base-item";
            if (isSelected) itemClass += " selected";
            item.setAttribute("class", itemClass);
            int fi = i;

            // 上排行：名称 + 编号 + 删除按钮
            Element topRow = doc.createElement("div");
            topRow.setAttribute("class", "gli-top-row");

            Element nameEl = doc.createElement("span");
            nameEl.setAttribute("class", "gli-name");
            nameEl.setAttribute("id", "gli-name-" + i);
            nameEl.innerText = g.name;

            Element numEl = doc.createElement("span");
            numEl.setAttribute("class", "gli-number");
            numEl.innerText = "GROUP " + String.format("%02d", i);

            // 删除按钮（base 组没有）
            Element delBtn = doc.createElement("div");
            delBtn.setAttribute("class", "gli-del-btn");
            delBtn.innerText = "×";
            if (!isBase) {
                delBtn.addEventListener("mousedown", ev -> {
                    if (!(ev instanceof MouseEvent me) || me.button != 0) return;
                    ev.stopPropagation();
                    onDeleteGroup(fi);
                    render(doc, null);
                });
            }

            topRow.append(nameEl);
            topRow.append(numEl);
            if (!isBase) topRow.append(delBtn);
            item.append(topRow);

            // 下排元信息
            Element metaEl = doc.createElement("div");
            metaEl.setAttribute("class", "gli-meta");
            metaEl.setAttribute("id", "gli-meta-" + i);
            if (isBase) {
                Element badge = doc.createElement("span");
                badge.setAttribute("class", "gli-base-badge");
                badge.innerText = "ALWAYS ACTIVE";
                metaEl.append(badge);
            } else {
                metaEl.innerText = g.bindings.size() + " BINDINGS  ·  " + g.controlMode;
            }
            item.append(metaEl);

            // 选中回调
            item.addEventListener("mousedown", ev -> {
                if (!(ev instanceof MouseEvent me) || me.button != 0) return;
                selGroup = fi;
                selBinding = -1;
                selAction = -1;
                render(doc, null);
            });

            listWrap.append(item);
        }
        left.append(listWrap);

        // ── 底部重置按钮 ──
        Element footer = doc.createElement("div");
        footer.setAttribute("class", "config-left-footer");
        Element resetBtn = doc.createElement("div");
        resetBtn.setAttribute("class", "config-reset-btn");
        resetBtn.innerText = "\u21BA RESET TO DEFAULT";
        resetBtn.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            onResetDefaults();
            // 从子系统重新加载预设并同步到服务端
            Minecraft mc = Minecraft.getInstance();
            ControlGroupSet freshData = restoreAndFetchPreset(mc);
            if (freshData != null) {
                render(doc, freshData);
            }
        });
        footer.append(resetBtn);
        left.append(footer);
    }

    // ============================================================
    //  中栏：组详情 + 绑定列表 + GUI 交互元素列表
    // ============================================================

    /**
     * 中栏：组详情 + 两个配置项列表。<br>
     * - 上半部：组名称/控制模式/描述 表单<br>
     * - 下半部上区：KEY BINDINGS 列表 + 添加按钮<br>
     * - 下半部下区：CONFIGURATION ITEMS 列表 + 添加按钮
     */
    private static void buildMiddleColumn(Document doc) {
        Element middle = doc.getElementById("config-middle");
        if (middle == null) return;
        while (!middle.children.isEmpty()) middle.children.getFirst().remove();

        // ── 顶部保存工具栏 ──
        Element saveBar = doc.createElement("div");
        saveBar.setAttribute("class", "config-middle-savebar");
        Element saveBtn = doc.createElement("div");
        saveBtn.setAttribute("class", "config-save-btn");
        saveBtn.innerText = "SAVE TO VEHICLE";
        saveBtn.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            onSaveConfig(doc);
        });
        saveBar.append(saveBtn);
        middle.append(saveBar);

        if (selGroup < 0 || selGroup >= groupList.size()) return;
        GroupEditData g = groupList.get(selGroup);

        // ── 组详情表单 ──
        Element detailForm = doc.createElement("div");
        detailForm.setAttribute("class", "group-detail-form");
        // 名称
        Element nameRow = doc.createElement("div");
        nameRow.setAttribute("class", "form-row");
        Element nameLabel = doc.createElement("label");
        nameLabel.innerText = "NAME";
        int currentGroupIdx = selGroup;
        Element nameInput = doc.createElement("input");
        nameInput.setAttribute("type", "text");
        nameInput.setAttribute("value", g.name);
        nameInput.addEventListener("change", e -> {
            g.name = nameInput.value;
            // 直接更新左栏对应项的名称文本，避免全量重建
            Element nameEl = doc.getElementById("gli-name-" + currentGroupIdx);
            if (nameEl != null) nameEl.innerText = g.name;
        });
        nameRow.append(nameLabel);
        nameRow.append(nameInput);
        detailForm.append(nameRow);

        // 控制模式
        Element modeRow = doc.createElement("div");
        modeRow.setAttribute("class", "form-row");
        Element modeLabel = doc.createElement("label");
        modeLabel.innerText = "MODE";
        Element modeSelect = doc.createElement("select");
        String[] modes = {"INHERIT", "GROUND", "FLIGHT", "SPACE", "NAUTICAL"};
        for (String m : modes) {
            Element opt = doc.createElement("option");
            opt.setAttribute("value", m);
            opt.innerText = m;
            if (m.equals(g.controlMode)) {
                opt.setAttribute("selected", "true");
            }
            modeSelect.append(opt);
        }
        modeSelect.addEventListener("change", e -> {
            g.controlMode = modeSelect.value;
            // 直接更新左栏对应项的元信息文本
            Element metaEl = doc.getElementById("gli-meta-" + currentGroupIdx);
            if (metaEl != null) {
                metaEl.innerText = g.bindings.size() + " BINDINGS  ·  " + g.controlMode;
            }
        });
        modeRow.append(modeLabel);
        modeRow.append(modeSelect);
        detailForm.append(modeRow);
        middle.append(detailForm);

        // ── KEY BINDINGS 区块 ──
        Element kbSection = doc.createElement("div");
        kbSection.setAttribute("class", "config-items-section");
        kbSection.setAttribute("id", "config-kb-section");
        int targetGroupIdx = selGroup;

        // KB 标题行 + 添加按钮
        Element kbHeader = doc.createElement("div");
        kbHeader.setAttribute("class", "config-items-header");
        Element kbTitle = doc.createElement("span");
        kbTitle.setAttribute("class", "config-items-title");
        kbTitle.innerText = "KEY BINDINGS  (" + g.bindings.size() + ")";
        Element kbAddBtn = doc.createElement("span");
        kbAddBtn.setAttribute("class", "config-items-btn");
        kbAddBtn.innerText = "+ ADD";
        kbAddBtn.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            onAddBinding(targetGroupIdx);
            render(doc, null);
        });
        kbHeader.append(kbTitle);
        kbHeader.append(kbAddBtn);
        kbSection.append(kbHeader);

        // KB 列表
        Element kbList = doc.createElement("div");
        kbList.setAttribute("class", "config-items-list");
        if (g.bindings.isEmpty()) {
            Element empty = doc.createElement("div");
            empty.setAttribute("class", "config-items-empty");
            empty.innerText = "NO BINDINGS";
            kbList.append(empty);
        } else {
            for (int i = 0; i < g.bindings.size(); i++) {
                BindingEditData b = g.bindings.get(i);
                boolean isSel = i == selBinding && selAction < 0;
                Element row = buildItemRow(doc, b.trigger, b.action, b.channel, isSel);
                int fi = i;
                row.addEventListener("mousedown", ev -> {
                    if (!(ev instanceof MouseEvent me) || me.button != 0) return;
                    selBinding = fi;
                    selAction = -1;
                    render(doc, null);
                });
                // 删除按钮
                Element delBtn = findChild(row, "ci-del-btn");
                if (delBtn != null) {
                    delBtn.addEventListener("mousedown", ev -> {
                        if (!(ev instanceof MouseEvent me) || me.button != 0) return;
                        ev.stopPropagation();
                        onDeleteBinding(targetGroupIdx, fi);
                        render(doc, null);
                    });
                }
                kbList.append(row);
            }
        }
        kbSection.append(kbList);
        middle.append(kbSection);

        // ── CONFIGURATION ITEMS 区块 ──
        Element ciSection = doc.createElement("div");
        ciSection.setAttribute("class", "config-items-section");
        ciSection.setAttribute("id", "config-ci-section");

        // CI 标题行 + 添加按钮
        Element ciHeader = doc.createElement("div");
        ciHeader.setAttribute("class", "config-items-header");
        Element ciTitle = doc.createElement("span");
        ciTitle.setAttribute("class", "config-items-title");
        ciTitle.innerText = "GUI ACTIONS  (" + actionList.size() + ")";
        Element ciAddBtn = doc.createElement("span");
        ciAddBtn.setAttribute("class", "config-items-btn");
        ciAddBtn.innerText = "+ ADD";
        ciAddBtn.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            onAddGuiAction();
            render(doc, null);
        });
        ciHeader.append(ciTitle);
        ciHeader.append(ciAddBtn);
        ciSection.append(ciHeader);

        // CI 列表
        Element ciList = doc.createElement("div");
        ciList.setAttribute("class", "config-items-list");
        if (actionList.isEmpty()) {
            Element empty = doc.createElement("div");
            empty.setAttribute("class", "config-items-empty");
            empty.innerText = "NO GUI ACTIONS";
            ciList.append(empty);
        } else {
            for (int i = 0; i < actionList.size(); i++) {
                ActionEditData a = actionList.get(i);
                boolean isSel = i == selAction && selBinding < 0;
                Element row = buildItemRow(doc, a.label, a.type, a.channel, isSel);
                int fi = i;
                row.addEventListener("mousedown", ev -> {
                    if (!(ev instanceof MouseEvent me) || me.button != 0) return;
                    selAction = fi;
                    selBinding = -1;
                    render(doc, null);
                });
                Element delBtn = findChild(row, "ci-del-btn");
                if (delBtn != null) {
                    delBtn.addEventListener("mousedown", ev -> {
                        if (!(ev instanceof MouseEvent me) || me.button != 0) return;
                        ev.stopPropagation();
                        onDeleteGuiAction(fi);
                        render(doc, null);
                    });
                }
                ciList.append(row);
            }
        }
        ciSection.append(ciList);
        middle.append(ciSection);
    }

    // ============================================================
    //  右栏：详情编辑表单
    // ============================================================

    /**
     * 右栏：根据选中项类型展示不同的编辑表单。<br>
     * - 选中 binding → 显示 trigger/action/channel/targets 表单<br>
     * - 选中 GUI action → 根据 PULSE/TOGGLE/SLIDER 显示不同表单<br>
     * - 无选中 → 显示 "NO ITEM SELECTED"
     */
    private static void buildRightColumn(Document doc) {
        Element right = doc.getElementById("config-right");
        if (right == null) return;
        while (!right.children.isEmpty()) right.children.getFirst().remove();

        // 标题
        Element header = doc.createElement("div");
        header.setAttribute("class", "config-right-header");
        Element title = doc.createElement("span");
        title.setAttribute("class", "config-right-title");
        if (selBinding >= 0) {
            title.innerText = "EDIT BINDING";
        } else if (selAction >= 0) {
            title.innerText = "EDIT GUI ACTION";
        } else {
            title.innerText = "DETAILS";
        }
        header.append(title);
        right.append(header);

        // 表单体
        Element body = doc.createElement("div");
        body.setAttribute("class", "config-right-body");
        body.setAttribute("id", "config-right-body");

        if (selBinding >= 0) {
            // ── 按键绑定编辑表单 ──
            if (selGroup >= 0 && selGroup < groupList.size()
                    && selBinding < groupList.get(selGroup).bindings.size()) {
                buildBindingForm(doc, body, groupList.get(selGroup).bindings.get(selBinding));
            }
        } else if (selAction >= 0 && selAction < actionList.size()) {
            // ── GUI 交互元素编辑表单 ──
            buildActionForm(doc, body, actionList.get(selAction));
        } else {
            Element empty = doc.createElement("div");
            empty.setAttribute("class", "config-right-empty");
            empty.innerText = "NO ITEM SELECTED";
            body.append(empty);
        }
        right.append(body);

        // ── 底部删除按钮（有选中时显示） ──
        if (selBinding >= 0 || selAction >= 0) {
            Element footer = doc.createElement("div");
            footer.setAttribute("class", "config-right-footer");
            Element delBtn = doc.createElement("div");
            delBtn.setAttribute("class", "config-del-btn");
            if (selBinding >= 0) {
                delBtn.innerText = "DELETE BINDING";
                delBtn.addEventListener("mousedown", e -> {
                    if (!(e instanceof MouseEvent me) || me.button != 0) return;
                    onDeleteBinding(selGroup, selBinding);
                    selBinding = -1;
                    render(doc, null);
                });
            } else {
                delBtn.innerText = "DELETE GUI ACTION";
                delBtn.addEventListener("mousedown", e -> {
                    if (!(e instanceof MouseEvent me) || me.button != 0) return;
                    onDeleteGuiAction(selAction);
                    selAction = -1;
                    render(doc, null);
                });
            }
            footer.append(delBtn);
            right.append(footer);
        }
    }

    // ── 按键绑定详情表单 ──

    /**
     * 构建按键绑定编辑表单：trigger / action / channel / targets。<br>
     * TRIGGER 字段使用可点击的按键绑定按钮，点击后进入按键捕获模式。
     */
    private static void buildBindingForm(Document doc, Element body, BindingEditData b) {
        Element form = doc.createElement("div");
        form.setAttribute("class", "detail-form");

        // trigger — 按键绑定按钮（替代文本输入）
        addDetailKeyBindField(doc, form, "TRIGGER", b);
        // action (select)
        addDetailSelect(doc, form, "ACTION", b.action,
                new String[]{"PRESS", "HOLD", "TOGGLE"},
                val -> b.action = val);
        // channel
        addDetailField(doc, form, "CHANNEL", b.channel, val -> b.channel = val);
        // targets（逗号分隔的可编辑输入）
        addDetailField(doc, form, "TARGETS", String.join(", ", b.targets),
                val -> b.targets = parseCommaList(val));

        body.append(form);
    }

    // ── GUI 交互元素详情表单 ──

    /**
     * 构建 GUI 交互元素编辑表单。<br>
     * 根据 type 决定表单内容：<br>
     * - PULSE：label / channel / targets<br>
     * - TOGGLE：label / channel / targets / active<br>
     * - SLIDER：label / channel / targets / value / min / max / step
     */
    private static void buildActionForm(Document doc, Element body, ActionEditData a) {
        Element form = doc.createElement("div");
        form.setAttribute("class", "detail-form");

        String typeLabel = "TYPE: " + a.type;
        Element typeInfo = doc.createElement("div");
        typeInfo.setAttribute("class", "detail-field-label");
        typeInfo.innerText = typeLabel;
        form.append(typeInfo);

        // label
        addDetailField(doc, form, "LABEL", a.label, val -> a.label = val);
        // channel
        addDetailField(doc, form, "CHANNEL", a.channel, val -> a.channel = val);
        // targets（逗号分隔的可编辑输入）
        addDetailField(doc, form, "TARGETS", String.join(", ", a.targets),
                val -> a.targets = parseCommaList(val));

        switch (a.type) {
            case "TOGGLE" -> {
                // active toggle
                addDetailToggle(doc, form, "ACTIVE", a.active, val -> a.active = val);
            }
            case "SLIDER" -> {
                // value
                addDetailSlider(doc, form, "VALUE", a.min, a.max, a.value,
                        val -> a.value = val);
                // min
                addDetailField(doc, form, "MIN", String.valueOf((int) a.min),
                        val -> { try { a.min = Float.parseFloat(val); } catch (NumberFormatException ignored) {} });
                // max
                addDetailField(doc, form, "MAX", String.valueOf((int) a.max),
                        val -> { try { a.max = Float.parseFloat(val); } catch (NumberFormatException ignored) {} });
                // step
                addDetailField(doc, form, "STEP", String.valueOf((int) a.step),
                        val -> { try { a.step = Float.parseFloat(val); } catch (NumberFormatException ignored) {} });
            }
        }

        body.append(form);
    }

    // ============================================================
    //  表单辅助方法
    // ============================================================

    /** 添加一个文本输入字段 */
    private static void addDetailField(Document doc, Element parent,
                                        String label, String value,
                                        java.util.function.Consumer<String> onChange) {
        Element field = doc.createElement("div");
        field.setAttribute("class", "detail-field");
        Element lbl = doc.createElement("span");
        lbl.setAttribute("class", "detail-field-label");
        lbl.innerText = label;
        Element input = doc.createElement("input");
        input.setAttribute("type", "text");
        input.setAttribute("value", value);
        if (onChange != null) {
            input.addEventListener("change", e -> onChange.accept(input.value));
        }
        field.append(lbl);
        field.append(input);
        parent.append(field);
    }

    /**
     * 添加一个按键绑定按钮字段。<br>
     * 替代普通文本输入框，显示当前绑定的按键名。<br>
     * 点击后进入按键捕获模式（{@link #startKeyCapture}），等待用户按下实际按键。
     */
    private static void addDetailKeyBindField(Document doc, Element parent,
                                               String label, BindingEditData binding) {
        Element field = doc.createElement("div");
        field.setAttribute("class", "detail-field");
        Element lbl = doc.createElement("span");
        lbl.setAttribute("class", "detail-field-label");
        lbl.innerText = label;

        // 按键绑定按钮 — 点击进入捕获模式
        Element btn = doc.createElement("div");
        String displayText = binding.trigger.isEmpty() ? "\u2318 点击绑定按键" : binding.trigger;
        btn.setAttribute("class", "keybind-btn");
        btn.innerText = displayText;

        btn.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            e.stopPropagation();
            // 如果已在捕获模式，取消
            if (keyCapturing) {
                cancelKeyCapture();
                return;
            }
            // 进入按键捕获模式
            startKeyCapture(btn, binding, doc);
        });

        field.append(lbl);
        field.append(btn);
        parent.append(field);
    }

    /** 添加一个选择字段 */
    private static void addDetailSelect(Document doc, Element parent,
                                         String label, String currentValue,
                                         String[] options,
                                         java.util.function.Consumer<String> onChange) {
        Element field = doc.createElement("div");
        field.setAttribute("class", "detail-field");
        Element lbl = doc.createElement("span");
        lbl.setAttribute("class", "detail-field-label");
        lbl.innerText = label;
        Element select = doc.createElement("select");
        for (String opt : options) {
            Element o = doc.createElement("option");
            o.setAttribute("value", opt);
            o.innerText = opt;
            if (opt.equals(currentValue)) o.setAttribute("selected", "true");
            select.append(o);
        }
        if (onChange != null) {
            select.addEventListener("change", e -> onChange.accept(select.value));
        }
        field.append(lbl);
        field.append(select);
        parent.append(field);
    }

    /** 添加一个标签行（显示 targets 列表） */
    private static void addDetailTags(Document doc, Element parent,
                                       String label, List<String> targets) {
        Element field = doc.createElement("div");
        field.setAttribute("class", "detail-field");
        Element lbl = doc.createElement("span");
        lbl.setAttribute("class", "detail-field-label");
        lbl.innerText = label;
        field.append(lbl);
        Element tagsRow = doc.createElement("div");
        tagsRow.setAttribute("class", "detail-tags-row");
        for (String t : targets) {
            Element tag = doc.createElement("span");
            tag.setAttribute("class", "detail-tag");
            tag.innerText = t;
            tagsRow.append(tag);
        }
        field.append(tagsRow);
        parent.append(field);
    }

    /** 添加一个开关字段 */
    private static void addDetailToggle(Document doc, Element parent,
                                         String label, boolean isOn,
                                         java.util.function.Consumer<Boolean> onChange) {
        Element row = doc.createElement("div");
        row.setAttribute("class", "detail-toggle-row");
        Element lbl = doc.createElement("span");
        lbl.setAttribute("class", "detail-toggle-label");
        lbl.innerText = label;

        Element sw = doc.createElement("div");
        String swClass = "detail-toggle-switch" + (isOn ? " on" : "");
        sw.setAttribute("class", swClass);

        Element knob = doc.createElement("div");
        knob.setAttribute("class", "detail-toggle-knob");
        sw.append(knob);

        row.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            boolean newVal = !isOn;
            sw.setAttribute("class", "detail-toggle-switch" + (newVal ? " on" : ""));
            if (onChange != null) onChange.accept(newVal);
        });

        row.append(lbl);
        row.append(sw);
        parent.append(row);
    }

    /** 添加一个水平滑条字段 */
    private static void addDetailSlider(Document doc, Element parent,
                                         String label, float min, float max,
                                         float value,
                                         java.util.function.Consumer<Float> onChange) {
        Element field = doc.createElement("div");
        field.setAttribute("class", "detail-slider-field");

        Element header = doc.createElement("div");
        header.setAttribute("class", "detail-slider-header");
        Element lbl = doc.createElement("span");
        lbl.setAttribute("class", "detail-slider-label");
        lbl.innerText = label;
        Element valEl = doc.createElement("span");
        valEl.setAttribute("class", "detail-slider-value");
        valEl.innerText = String.valueOf(Math.round(value));
        header.append(lbl);
        header.append(valEl);

        int pct = max > min ? Math.round((value - min) / (max - min) * 100) : 50;

        Element track = doc.createElement("div");
        track.setAttribute("class", "detail-slider-track");
        Element fill = doc.createElement("div");
        fill.setAttribute("class", "detail-slider-fill");
        fill.setAttribute("style", "width:" + pct + "%");
        track.append(fill);

        // 滑条拖拽
        track.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            startSliderDrag(me, track, fill, valEl, min, max, value, onChange, doc);
        });

        field.append(header);
        field.append(track);
        parent.append(field);
    }

    // ============================================================
    //  滑条拖拽（右栏水平滑条）
    // ============================================================

    /** 拖拽状态（右栏水平滑条） */
    private static Element hDragTrack;
    private static Element hDragFill;
    private static Element hDragVal;
    private static double hDragStartX;
    private static float hDragStartVal;
    private static float hDragMin;
    private static float hDragMax;
    private static java.util.function.Consumer<Float> hDragOnChange;
    private static Document hDragDoc;
    /** 是否为右栏水平滑条拖拽 */
    private static boolean hDragActive = false;

    /** 启动水平滑条拖拽 */
    private static void startSliderDrag(MouseEvent me, Element track, Element fill,
                                         Element valEl, float min, float max,
                                         float currentVal,
                                         java.util.function.Consumer<Float> onChange,
                                         Document doc) {
        hDragTrack = track;
        hDragFill = fill;
        hDragVal = valEl;
        hDragStartX = me.clientX;
        hDragStartVal = currentVal;
        hDragMin = min;
        hDragMax = max;
        hDragOnChange = onChange;
        hDragDoc = doc;
        hDragActive = true;

        if (!hDragBodyRegistered && doc.body != null) {
            doc.body.addEventListener("mousemove", PanelConfigEditor::onHSliderMove);
            doc.body.addEventListener("mouseup", PanelConfigEditor::onHSliderUp);
            hDragBodyRegistered = true;
        }
    }

    private static boolean hDragBodyRegistered = false;

    /** 水平滑条拖拽移动 */
    private static void onHSliderMove(com.sighs.apricityui.event.Event e) {
        if (!hDragActive || hDragTrack == null) return;
        MouseEvent me = (MouseEvent) e;
        double trackWidth = 100.0; // 基准宽度，AUI 无法获取实际宽度
        double delta = me.clientX - hDragStartX;
        float range = hDragMax - hDragMin;
        if (range <= 0) return;
        float deltaVal = (float) (delta / trackWidth * range);
        float newVal = Math.clamp(hDragStartVal + deltaVal, hDragMin, hDragMax);
        int pct = Math.round((newVal - hDragMin) / range * 100);
        hDragFill.setAttribute("style", "width:" + pct + "%");
        if (hDragVal != null) {
            hDragVal.innerText = String.valueOf(Math.round(newVal));
        }
    }

    /** 水平滑条拖拽释放 */
    private static void onHSliderUp(com.sighs.apricityui.event.Event e) {
        if (!hDragActive) return;
        if (hDragFill != null) {
            String style = hDragFill.getAttribute("style");
            int finalPct = 50;
            if (style != null && style.contains("width:")) {
                try {
                    String numStr = style.replaceAll("[^0-9]", "");
                    if (!numStr.isEmpty()) finalPct = Integer.parseInt(numStr);
                } catch (NumberFormatException ignored) {}
            }
            float range = hDragMax - hDragMin;
            float finalVal = range > 0 ? hDragMin + (float) finalPct / 100f * range : hDragMin;
            if (hDragOnChange != null) hDragOnChange.accept(finalVal);
        }
        hDragActive = false;
        hDragTrack = null;
        hDragFill = null;
        hDragVal = null;
        hDragOnChange = null;
        hDragDoc = null;
    }

    // ============================================================
    //  CRUD 操作
    // ============================================================

    /** 添加新控制组 */
    private static void onAddGroup() {
        String name = "NEW_GROUP_" + (groupList.size());
        GroupEditData g = new GroupEditData(name, "INHERIT",
                java.util.Collections.emptyMap(),
                java.util.Collections.emptyMap(),
                java.util.Collections.emptyMap(),
                java.util.Collections.emptyMap(),
                java.util.Collections.emptyMap(),
                java.util.Collections.emptyMap());
        groupList.add(g);
        selGroup = groupList.size() - 1;
        selBinding = -1;
        selAction = -1;
        LOGGER.debug("[ConfigEditor] Added group '{}'", name);
    }

    /** 删除控制组（base 组不能删除） */
    private static void onDeleteGroup(int index) {
        if (index <= 0 || index >= groupList.size()) return;
        groupList.remove(index);
        if (selGroup >= groupList.size()) selGroup = groupList.size() - 1;
        selBinding = -1;
        selAction = -1;
        LOGGER.debug("[ConfigEditor] Deleted group at index {}", index);
    }

    /** 重置预设（清除所有编辑回到初始状态） */
    private static void onResetDefaults() {
        initialized = false;
        groupList = null;
        actionList = null;
        selGroup = 0;
        selBinding = -1;
        selAction = -1;
        LOGGER.debug("[ConfigEditor] Reset to defaults");
    }

    /** 添加空按键绑定到当前选中的组 */
    private static void onAddBinding(int groupIdx) {
        if (groupIdx < 0 || groupIdx >= groupList.size()) return;
        GroupEditData g = groupList.get(groupIdx);
        g.bindings.add(new BindingEditData("", "PRESS", "", List.of("")));
        selBinding = g.bindings.size() - 1;
        selAction = -1;
        LOGGER.debug("[ConfigEditor] Added binding to group '{}'", g.name);
    }

    /** 从指定组删除按键绑定 */
    private static void onDeleteBinding(int groupIdx, int bindingIdx) {
        if (groupIdx < 0 || groupIdx >= groupList.size()) return;
        GroupEditData g = groupList.get(groupIdx);
        if (bindingIdx < 0 || bindingIdx >= g.bindings.size()) return;
        g.bindings.remove(bindingIdx);
        if (selBinding >= g.bindings.size()) selBinding = g.bindings.size() - 1;
        LOGGER.debug("[ConfigEditor] Deleted binding #{} from group '{}'", bindingIdx, g.name);
    }

    /** 添加 GUI 交互元素 */
    private static void onAddGuiAction() {
        actionList.add(new ActionEditData("PULSE", "NEW ACTION", "channel", List.of("global")));
        selAction = actionList.size() - 1;
        selBinding = -1;
        LOGGER.debug("[ConfigEditor] Added GUI action");
    }

    /** 删除 GUI 交互元素 */
    private static void onDeleteGuiAction(int index) {
        if (index < 0 || index >= actionList.size()) return;
        actionList.remove(index);
        if (selAction >= actionList.size()) selAction = actionList.size() - 1;
        LOGGER.debug("[ConfigEditor] Deleted GUI action #{}", index);
    }

    // ============================================================
    //  按键捕获模式（由 VehicleControlScreen.keyPressed() 驱动）
    // ============================================================

    /**
     * 是否正处于按键捕获模式。<br>
     * 由 {@code VehicleControlScreen.keyPressed()} 在每次键盘事件时查询。
     */
    public static boolean isKeyCapturing() {
        return keyCapturing;
    }

    /**
     * 进入按键捕获模式。<br>
     * 在 TRIGGER 字段被点击时调用，将显示文本改为"按下按键..."。
     *
     * @param displayEl 显示当前 trigger 值的 AUI 元素
     * @param binding   被编辑的绑定数据
     * @param doc       当前 Document 引用
     */
    public static void startKeyCapture(Element displayEl, BindingEditData binding, Document doc) {
        preCaptureTrigger = binding.trigger;
        keyCapturing = true;
        capturingBinding = binding;
        capturingElement = displayEl;
        capturingDoc = doc;
        displayEl.innerText = "\u2318 按下按键..."; // ⌘ 按下按键...
        displayEl.setAttribute("class", "keybind-btn capturing");
        LOGGER.debug("[ConfigEditor] Key capture started for binding '{}'", binding.channel);
    }

    /**
     * 将 GLFW keyCode 转换为 ControlBinding 兼容的 trigger 名称。<br>
     * 直接使用 Minecraft 标准的 {@link InputConstants#getKey(int, int)} 获取的 Key 名称。
     *
     * @param keyCode  GLFW 键盘扫描码
     * @param scanCode GLFW 硬件扫描码
     * @return Minecraft 标准按键名称，例如 {@code "key.keyboard.w"}
     */
    public static String buildTriggerName(int keyCode, int scanCode) {
        return InputConstants.getKey(keyCode, scanCode).getName();
    }

    /**
     * 按键捕获成功回调。<br>
     * 由 {@code VehicleControlScreen.keyPressed()} 调用，将捕获到的按键名写入绑定数据。
     *
     * @param keyCode  GLFW 键盘扫描码
     * @param scanCode GLFW 硬件扫描码
     */
    public static void onKeyCaptured(int keyCode, int scanCode) {
        if (!keyCapturing || capturingBinding == null) return;
        String keyName = buildTriggerName(keyCode, scanCode);
        capturingBinding.trigger = keyName;
        LOGGER.debug("[ConfigEditor] Key captured: {}", keyName);

        // 更新显示元素
        if (capturingElement != null) {
            capturingElement.innerText = keyName;
            capturingElement.setAttribute("class", "keybind-btn");
        }

        // 退出捕获模式
        exitCaptureMode();
    }

    /**
     * 取消按键捕获模式。<br>
     * 由 {@code VehicleControlScreen.keyPressed()} 在 ESC 按下时调用，
     * 或由点击面板其他区域触发。
     */
    public static void cancelKeyCapture() {
        if (!keyCapturing) return;
        LOGGER.debug("[ConfigEditor] Key capture cancelled");

        // 恢复原始 trigger 值
        if (capturingElement != null && capturingBinding != null) {
            capturingBinding.trigger = preCaptureTrigger;
            capturingElement.innerText = preCaptureTrigger.isEmpty() ? "\u2318 点击绑定按键" : preCaptureTrigger;
            capturingElement.setAttribute("class", "keybind-btn");
        }

        exitCaptureMode();
    }

    /** 退出捕获模式，清理所有静态状态 */
    private static void exitCaptureMode() {
        keyCapturing = false;
        capturingBinding = null;
        capturingElement = null;
        capturingDoc = null;
        preCaptureTrigger = "";
    }

    /**
     * 从子系统恢复 JSON 预设的控制组配置，并同步到服务端。<br>
     * 返回恢复后的新鲜 {@link ControlGroupSet}，调用方传入 {@code render()} 以重绘编辑器。
     *
     * @return 恢复后的 ControlGroupSet，玩家未在座椅中时返回 null
     */
    @Nullable
    private static ControlGroupSet restoreAndFetchPreset(Minecraft mc) {
        if (mc.player instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof AbstractControllableSubsystem sub) {
            // 从 JSON 预设恢复控制组配置
            sub.restoreControlGroupPreset();
            ControlGroupSet fresh = sub.getControlGroupSet();
            // 同步到服务端（saveControlSet 内部会发包并更新本地副本）
            ControlDataAccessor.saveControlSet(mc, fresh);
            LOGGER.debug("[ConfigEditor] Restored control group preset from subsystem");
            return fresh;
        }
        return null;
    }

    // ============================================================
    //  保存：EditData → ControlGroupSet → 网络包
    // ============================================================

    /**
     * 保存当前编辑配置到服务端。<br>
     * 将内部 EditData 转换为 ControlGroupSet 并通过 ControlGroupSetEditPayload 发送。
     */
    private static void onSaveConfig(Document doc) {
        if (groupList == null || groupList.isEmpty()) return;
        ControlGroupSet saved = buildControlGroupSet();
        ControlDataAccessor.saveControlSet(Minecraft.getInstance(), saved);
        // 通知 VehicleControlScreen 刷新其 controlSet 引用
        if (onDataChange != null) onDataChange.accept(saved);
        LOGGER.debug("[ConfigEditor] Saved config to server, groups={}, actions={}",
                groupList.size(), actionList.size());
        ToastManager.show("SAVED");
    }

    /**
     * 从当前编辑器的 EditData 构建不可变的 ControlGroupSet。
     */
    private static ControlGroupSet buildControlGroupSet() {
        // baseGroup (groupList[0])
        GroupEditData baseEdit = groupList.get(0);
        ControlGroup baseGroup = new ControlGroup(
                baseEdit.name,
                ControlMode.valueOf(baseEdit.controlMode),
                baseEdit.moveTargets,
                baseEdit.viewTargets,
                baseEdit.regularTargets,
                baseEdit.mainWeaponTargets,
                baseEdit.secondaryWeaponTargets,
                baseEdit.priorities,
                buildBindings(baseEdit.bindings)
        );

        // sub groups
        List<ControlGroup> subGroups = new ArrayList<>();
        for (int i = 1; i < groupList.size(); i++) {
            GroupEditData g = groupList.get(i);
            subGroups.add(new ControlGroup(
                    g.name,
                    ControlMode.valueOf(g.controlMode),
                    g.moveTargets,
                    g.viewTargets,
                    g.regularTargets,
                    g.mainWeaponTargets,
                    g.secondaryWeaponTargets,
                    g.priorities,
                    buildBindings(g.bindings)
            ));
        }

        // GUI actions
        List<AbstractGuiAction> guiActions = new ArrayList<>();
        for (ActionEditData a : actionList) {
            AbstractGuiAction action = switch (a.type) {
                case "PULSE" -> new GuiPulseAction(a.label, a.channel, a.pin, List.copyOf(a.targets));
                case "TOGGLE" -> {
                    GuiToggleAction ta = new GuiToggleAction(a.label, a.channel, a.pin, List.copyOf(a.targets));
                    ta.setActive(a.active);
                    yield ta;
                }
                case "SLIDER" -> new GuiSliderAction(a.label, a.channel, a.pin, List.copyOf(a.targets),
                        a.min, a.max, a.step, a.value);
                default -> throw new IllegalArgumentException("Unknown action type: " + a.type);
            };
            guiActions.add(action);
        }

        return new ControlGroupSet(baseGroup, subGroups, guiActions, editActiveIndex);
    }

    /**
     * 从 BindingEditData 列表构建 ControlBinding 列表。
     */
    private static List<ControlBinding> buildBindings(List<BindingEditData> bindings) {
        List<ControlBinding> result = new ArrayList<>();
        for (BindingEditData b : bindings) {
            ControlBinding cb = new ControlBinding(
                    b.trigger, BindingAction.valueOf(b.action), b.channel, b.pin, List.copyOf(b.targets)
            );
            cb.setToggleState(b.toggleState);
            result.add(cb);
        }
        return result;
    }

    // ============================================================
    //  工具方法
    // ============================================================

    /**
     * 构建配置项行（通用，绑定和 GUI 列表共用）。<br>
     * 行结构：名称 / 类型标签 / 频道 / 删除按钮
     */
    private static Element buildItemRow(Document doc, String name,
                                         String typeBadge, String channel,
                                         boolean selected) {
        Element row = doc.createElement("div");
        String cls = "config-item-row" + (selected ? " selected" : "");
        row.setAttribute("class", cls);

        Element nameEl = doc.createElement("span");
        nameEl.setAttribute("class", "ci-name");
        nameEl.innerText = name;

        Element badge = doc.createElement("span");
        badge.setAttribute("class", "ci-type-badge");
        badge.innerText = typeBadge;

        Element chEl = doc.createElement("span");
        chEl.setAttribute("class", "ci-channel");
        chEl.innerText = channel;

        Element delBtn = doc.createElement("span");
        delBtn.setAttribute("class", "ci-del-btn");
        delBtn.innerText = "×";

        row.append(nameEl);
        row.append(badge);
        row.append(chEl);
        row.append(delBtn);
        return row;
    }

    /**
     * 在元素的子节点中按 class 查找第一个匹配的后代。<br>
     * AUI Element 没有 querySelector 方法，手动遍历。
     */
    private static Element findChild(Element parent, String className) {
        if (parent == null || parent.children == null) return null;
        for (Element child : parent.children) {
            String cls = child.getAttribute("class");
            if (cls != null && cls.contains(className)) return child;
            Element found = findChild(child, className);
            if (found != null) return found;
        }
        return null;
    }

    /**
     * 将逗号分隔的字符串解析为字符串列表，自动去除首尾空格并过滤空条目。<br>
     * 例如 {@code "global, weapon.primary"} → {@code ["global", "weapon.primary"]}
     */
    private static List<String> parseCommaList(String input) {
        if (input == null || input.isBlank()) return List.of();
        return java.util.Arrays.stream(input.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    // ============================================================
    //  重置（Screen 关闭时调用）
    // ============================================================

    /**
     * 设置数据变更回调，由 {@code VehicleControlScreen} 在 {@code init()} 中调用。<br>
     * 编辑器保存配置后通过此回调通知 Screen 刷新其数据引用。
     */
    public static void setOnDataChange(java.util.function.Consumer<ControlGroupSet> callback) {
        onDataChange = callback;
    }

    /**
     * 重置所有静态状态。<br>
     * Screen 关闭时由 VehicleControlScreen.onClose() 调用。
     */
    public static void reset() {
        selGroup = 0;
        selBinding = -1;
        selAction = -1;
        initialized = false;
        groupList = null;
        actionList = null;
        hDragActive = false;
        hDragBodyRegistered = false;
        hDragTrack = null;
        hDragFill = null;
        hDragVal = null;
        hDragOnChange = null;
        hDragDoc = null;
        onDataChange = null; // 清除回调，避免悬挂引用
        // 清理按键捕获状态
        exitCaptureMode();
        LOGGER.debug("[ConfigEditor] Reset static state");
    }
}
