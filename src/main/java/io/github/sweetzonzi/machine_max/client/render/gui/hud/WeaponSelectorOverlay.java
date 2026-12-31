package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoRef;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.client.CursorReleaseController;
import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.Color;
import com.sighs.apricityui.render.Rect;
import com.sighs.apricityui.style.Cursor;
import org.lwjgl.glfw.GLFW;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.render.gui.element.VehicleModelElement;
import io.github.sweetzonzi.machine_max.client.render.gui.element.WeaponCalloutElement;
import io.github.sweetzonzi.machine_max.client.render.gui.element.WeaponSelectorGeometry;
import io.github.sweetzonzi.machine_max.client.render.gui.element.WeaponSelectorPreviewState;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.molang.HudWeaponSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.control.AbstractGuiAction;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiSliderAction;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiToggleAction;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.client.render.gui.panel.ControlDataAccessor;
import io.github.sweetzonzi.machine_max.network.payload.WeaponSelectionPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 无边框单色 AUI 武器快切叠层控制器（纯 Java DOM API 驱动，零 JS / 零 Rhino）。
 *
 * <p>打开时创建非模态 Overlay {@link Document}、释放原生鼠标指针并保持 {@code WASD} 机动不中断；
 * 关闭时按草稿差异一次性提交 {@link WeaponSelectionPayload}，随即卸载文档并释放离屏 FBO，
 * 确保关闭后不残留任何携带 {@code aui-mouse-events="intercept"} 的常驻文档干扰原版/模组 GUI 点击，
 * 并协同 AUI 的 {@link CursorReleaseController} 恢复指针锁定。</p>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class WeaponSelectorOverlay {
    private static final String AUI_DOC_PATH = "machine_max/weapon_selector/weapon_selector.html";
    private static final String HIDDEN_CLASS = "mm-ws-hidden";
    private static final String ACCENT_RGB_VAR = "--mm-accent-rgb";

    @Nullable private static Document overlayDocument;
    @Nullable private static IWeaponControlHost activeSource;
    @Nullable private static Consumer<Boolean> closeCallback;
    private static boolean open;
    private static boolean restoreMouseGrab;

    // 打开期间的本地编辑草稿（松开 Tab 时一次性提交），覆盖全部 4 路武器槽
    private static final EnumMap<ActiveWeaponSelection.Slot, Set<WeaponControllerSubsystem>> draftSlots = createDraftMap();
    private static final EnumMap<ActiveWeaponSelection.Slot, Boolean> draftExplicitEmpty = createEmptyFlagMap();
    private static final Map<WeaponControllerSubsystem, AmmoRef> draftBelts = new IdentityHashMap<>();
    private static final Map<WeaponControllerSubsystem, Float> draftRates = new IdentityHashMap<>();
    private static final Map<WeaponControllerSubsystem, String> draftModes = new IdentityHashMap<>();
    private static final List<ModePicker> modePickers = new ArrayList<>();
    private static final List<Runnable> deviceViews = new ArrayList<>();
    @Nullable private static ModePicker expandedPicker;
    @Nullable private static ModePicker pendingPicker;
    private static long expandAfterNs;
    private static boolean dirty;

    private static EnumMap<ActiveWeaponSelection.Slot, Set<WeaponControllerSubsystem>> createDraftMap() {
        EnumMap<ActiveWeaponSelection.Slot, Set<WeaponControllerSubsystem>> map =
                new EnumMap<>(ActiveWeaponSelection.Slot.class);
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            map.put(slot, new LinkedHashSet<>());
        }
        return map;
    }

    private static EnumMap<ActiveWeaponSelection.Slot, Boolean> createEmptyFlagMap() {
        EnumMap<ActiveWeaponSelection.Slot, Boolean> map = new EnumMap<>(ActiveWeaponSelection.Slot.class);
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            map.put(slot, false);
        }
        return map;
    }

    private static final WeaponSelectorPreviewState previewState = new WeaponSelectorPreviewState();
    @Nullable private static WeaponControllerSubsystem hoveredWeapon;
    @Nullable private static ActiveWeaponSelection.Slot hoveredSlot;

    private WeaponSelectorOverlay() {
    }

    public static boolean isOpen() {
        return open;
    }

    @Nullable
    public static IWeaponControlHost activeSource() {
        return activeSource;
    }

    /** 打开快切叠层：初始化草稿、释放鼠标指针并绑定 3D 载体预览与折线元素。 */
    public static boolean open(IWeaponControlHost source) {
        return open(source, null);
    }

    /**
     * 打开快切叠层，并可选注册关闭回调（参数表示本次关闭是否实际提交了草稿变更，
     * 供 ARMS-Core 在探索态长按选枪后自动切入战斗模式等联动使用）。
     */
    public static boolean open(IWeaponControlHost source, @Nullable Consumer<Boolean> onClosed) {
        if (source == null) return false;
        AbstractSubsystem sub = source.asSubsystem();
        if (sub == null || !sub.isActive() || sub.isDestroyed()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null || !mc.isWindowActive()) return false;

        Document doc = ensureDocument();
        if (doc == null || doc.isDisposed() || doc.body == null) return false;

        activeSource = source;
        closeCallback = onClosed;
        open = true;
        dirty = false;
        hoveredWeapon = null;
        hoveredSlot = null;
        loadDraftFrom(source);
        previewState.markOpened();

        if (mc.mouseHandler.isMouseGrabbed()) {
            restoreMouseGrab = true;
            mc.mouseHandler.releaseMouse();
        } else {
            restoreMouseGrab = false;
        }

        setHidden(doc, false);
        bindAndRender(doc, true);
        return true;
    }

    /** 关闭快切叠层；{@code commit} 为真且草稿有变动时发送轻量同步载荷。 */
    public static void close(boolean commit) {
        if (!open) return;
        IWeaponControlHost source = activeSource;
        Consumer<Boolean> callback = closeCallback;
        boolean committedChanges = false;
        if (commit && (dirty || !draftRates.isEmpty() || !draftModes.isEmpty()) && source != null) {
            AbstractSubsystem sub = source.asSubsystem();
            if (sub != null && sub.isActive() && !sub.isDestroyed()) {
                committedChanges = commitDraft(source);
            }
        }
        open = false;
        activeSource = null;
        closeCallback = null;
        dirty = false;
        hoveredWeapon = null;
        hoveredSlot = null;
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            draftSlots.get(slot).clear();
            draftExplicitEmpty.put(slot, false);
        }
        draftBelts.clear();
        draftRates.clear();
        draftModes.clear();
        clearModePickers();
        deviceViews.clear();
        previewState.clear();

        releaseDocument();

        Minecraft mc = Minecraft.getInstance();
        boolean shouldRestore = restoreMouseGrab
                && !CursorReleaseController.isActive()
                && mc.screen == null
                && mc.getOverlay() == null
                && mc.isWindowActive()
                && !mc.mouseHandler.isMouseGrabbed();
        restoreMouseGrab = false;
        if (shouldRestore) {
            Cursor.resetToDefault();
            mc.mouseHandler.grabMouse();
        }
        if (callback != null) {
            callback.accept(committedChanges);
        }
    }

    /** 客户端主线程每 tick 刷新主题、视角提示、设备回执与武器选项。 */
    public static void tickOpen() {
        if (!open) return;
        Document doc = overlayDocument;
        IWeaponControlHost source = activeSource;
        AbstractSubsystem sub = source == null ? null : source.asSubsystem();
        if (doc == null || doc.isDisposed() || sub == null || !sub.isActive() || sub.isDestroyed()) {
            close(false);
            return;
        }
        applyAccentColor(doc);
        updateViewHint(doc);
        for (Runnable refresh : deviceViews) refresh.run();
        if (pendingPicker != null && System.nanoTime() >= expandAfterNs) pendingPicker.expand();
        for (ModePicker picker : modePickers) picker.refresh();
        if (expandedPicker != null) expandedPicker.position();
    }

    /** 移除叠层文档并释放离屏 FBO（关闭叠层或登出世界时调用）。 */
    public static void dispose() {
        close(false);
        releaseDocument();
    }

    private static void releaseDocument() {
        if (overlayDocument != null) {
            if (!overlayDocument.isDisposed()) {
                detachPreviewElements(overlayDocument);
                Element modelEl = overlayDocument.getElementById("ws-model");
                if (modelEl instanceof VehicleModelElement vehicleModel) {
                    vehicleModel.releaseOutlineSurface();
                }
                setHidden(overlayDocument, true);
                overlayDocument.remove();
            }
            overlayDocument = null;
        }
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        dispose();
    }

    @Nullable
    private static Document ensureDocument() {
        if (overlayDocument != null && !overlayDocument.isDisposed()) {
            return overlayDocument;
        }
        Document created = ApricityUI.createDocument(AUI_DOC_PATH);
        if (created == null || created.isDisposed() || created.body == null) {
            if (created != null && !created.isDisposed()) created.remove();
            return null;
        }
        overlayDocument = created;
        created.body.addEventListener("mousedown", event -> {
            if (expandedPicker != null && event.target instanceof Element target
                    && !expandedPicker.menu.contains(target)) collapseRates();
        });
        created.body.addEventListener("wheel", event -> {
            if (expandedPicker != null && event instanceof MouseEvent mouse
                    && event.target instanceof Element target && expandedPicker.menu.contains(target)) {
                expandedPicker.scroll(mouse);
            }
        });
        created.body.addEventListener("load", event -> {
            if (open && overlayDocument != null && !overlayDocument.isDisposed()) {
                setHidden(overlayDocument, false);
                bindAndRender(overlayDocument, true);
            } else if (overlayDocument != null && !overlayDocument.isDisposed()) {
                setHidden(overlayDocument, true);
            }
        });
        setHidden(created, true);
        return created;
    }

    private static void loadDraftFrom(IWeaponControlHost source) {
        draftBelts.clear();
        draftRates.clear();
        draftModes.clear();
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            Set<WeaponControllerSubsystem> set = draftSlots.get(slot);
            set.clear();
            set.addAll(source.getActiveWeaponControllers(slot));
            draftExplicitEmpty.put(slot, source.isWeaponSlotExplicitEmpty(slot));
        }
    }

    private static boolean commitDraft(IWeaponControlHost source) {
        List<ActiveWeaponSelection.SlotSnapshot> slotSnaps = new ArrayList<>(ActiveWeaponSelection.Slot.COUNT);
        Map<ActiveWeaponSelection.TargetRef, Float> rates = new HashMap<>();
        Map<ActiveWeaponSelection.TargetRef, String> modes = new HashMap<>();
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            List<ActiveWeaponSelection.TargetRef> refs = new ArrayList<>();
            for (var station : draftSlots.get(slot)) {
                if (!station.isActive() || station.isDestroyed() || station.getSubPart().isRemoved) continue;
                var ref = ActiveWeaponSelection.TargetRef.of(station);
                refs.add(ref);
                String mode = draftModes.getOrDefault(station, station.getSelectedFireModeId());
                if (!mode.equals(station.getSelectedFireModeId())) modes.put(ref, mode);
                Float rpm = draftRates.get(station);
                if (rpm != null && rpm != station.getSelectedFireRate()
                        && !station.attr.staticAttribute.getFireModes().get(mode).fixedRate()) rates.put(ref, rpm);
            }
            boolean explicitEmpty = Boolean.TRUE.equals(draftExplicitEmpty.get(slot)) && refs.isEmpty();
            slotSnaps.add(new ActiveWeaponSelection.SlotSnapshot(refs, explicitEmpty));
        }
        List<ActiveWeaponSelection.BeltSelection> belts = new ArrayList<>(draftBelts.size());
        for (Map.Entry<WeaponControllerSubsystem, AmmoRef> entry : draftBelts.entrySet()) {
            WeaponControllerSubsystem wc = entry.getKey();
            if (wc.isActive() && !wc.isDestroyed() && !wc.getSubPart().isRemoved) {
                belts.add(new ActiveWeaponSelection.BeltSelection(ActiveWeaponSelection.TargetRef.of(wc), entry.getValue()));
            }
        }
        if (!dirty && rates.isEmpty() && modes.isEmpty()) return false;
        ActiveWeaponSelection.WireSnapshot snapshot = new ActiveWeaponSelection.WireSnapshot(slotSnaps, belts, rates, modes);
        // 本地即时应用以零延迟刷新 HUD，同时上行由服务端权威校验并回发确认
        source.applyWeaponSelection(snapshot, false);
        PacketDistributor.sendToServer(new WeaponSelectionPayload(
                source.getWeaponHostSubPartId(),
                source.getWeaponHostSubsystemIndex(),
                snapshot
        ));
        return true;
    }

    private static void bindAndRender(Document doc, boolean animateEntrance) {
        IWeaponControlHost source = activeSource;
        if (source == null || doc.body == null) return;
        try (Document.ContextScope ignored = Document.withContext(doc)) {
            int accentRgb = applyAccentColor(doc);
            renderHeader(doc, source);
            renderSlots(doc, source, animateEntrance);
            syncPreviewState(doc, source, accentRgb);
            updateViewHint(doc);
        }
    }

    private static int applyAccentColor(Document doc) {
        int rgb = WeaponSelectorPreviewState.DEFAULT_ACCENT_RGB;
        String override = MMClientConfig.getHudAccentColor();
        if (!override.isEmpty()) {
            int argb = Color.parse(override);
            if (argb != 0) rgb = argb & 0x00FFFFFF;
        }
        Element body = doc.body;
        if (body != null) {
            String value = ((rgb >>> 16) & 255) + ", " + ((rgb >>> 8) & 255) + ", " + (rgb & 255);
            if (!value.equals(body.getInlineStylePropertyValue(ACCENT_RGB_VAR))) {
                body.setInlineStyleProperty(ACCENT_RGB_VAR, value);
            }
        }
        return rgb;
    }

    private static void renderHeader(Document doc, IWeaponControlHost source) {
        Element titleEl = doc.getElementById("ws-title");
        if (titleEl != null) {
            titleEl.setTextContent(Component.translatable(source.asSubsystem().getName()).getString());
        }
        Element hintEl = doc.getElementById("ws-hint");
        if (hintEl != null) {
            hintEl.setTextContent(source.getWeaponSelectorHint());
        }
        Element groupsEl = doc.getElementById("ws-groups");
        if (groupsEl == null) return;
        clearChildren(groupsEl);

        ControlGroupSet cgs = source.getControlGroupSet();
        if (cgs == null || cgs == ControlGroupSet.EMPTY || cgs.groups.isEmpty()) return;

        appendGroupTab(doc, groupsEl, source, cgs, -1, cgs.baseGroup.name);
        for (int i = 0; i < cgs.groups.size(); i++) {
            appendGroupTab(doc, groupsEl, source, cgs, i, cgs.groups.get(i).name);
        }
    }

    private static void appendGroupTab(Document doc, Element container, IWeaponControlHost source,
                                       ControlGroupSet cgs, int targetIndex, String groupNameKey) {
        // ApricityUI 的 appendChild 会对离树元素做重新包装并返回真正挂入文档的实例，
        // 必须先挂树再拿返回值绑定样式与事件监听。
        Element tab = container.appendChild(doc.createElement("span"));
        tab.getClassList().add("ws-group-tab");
        if (cgs.getActiveIndex() == targetIndex) {
            tab.getClassList().add("active");
        }
        tab.setTextContent(Component.translatable(groupNameKey).getString());
        tab.addEventListener("mousedown", event -> {
            if (!(event instanceof MouseEvent mouse) || mouse.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return;
            event.preventDefault();
            event.stopPropagation();
            switchControlGroup(source, targetIndex);
        });
    }

    /**
     * 客户端主线程切换控制组，按所选组刷新武器草稿。
     *
     * @param source 当前武器控制宿主
     * @param targetIndex 子组索引，-1 表示基础组
     */
    private static void switchControlGroup(IWeaponControlHost source, int targetIndex) {
        ControlGroupSet current = source.getControlGroupSet();
        if (current == null || current == ControlGroupSet.EMPTY || current.getActiveIndex() == targetIndex) return;
        if (!ControlDataAccessor.selectGroup(source, targetIndex)) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            String activeName = targetIndex >= 0 ? current.groups.get(targetIndex).name : current.baseGroup.name;
            mc.player.displayClientMessage(Component.translatable(
                    MMLanguageRegistry.MESSAGE_CONTROL_GROUP_SWITCHED.tag,
                    Component.translatable(activeName)), true);
        }
        // 切组后按新第一层候选重新载入草稿并重绘
        hoveredWeapon = null;
        hoveredSlot = null;
        loadDraftFrom(source);
        dirty = false;
        if (overlayDocument != null && !overlayDocument.isDisposed()) {
            bindAndRender(overlayDocument, true);
        }
    }

    /**
     * 客户端主线程按当前组构建武器槽，并展示整个控制组集合共用的设备。
     *
     * @param doc 快切文档
     * @param source 当前控制宿主
     * @param animateEntrance 是否播放入场动画
     */
    private static void renderSlots(Document doc, IWeaponControlHost source, boolean animateEntrance) {
        Element slotsRoot = doc.getElementById("ws-slots");
        if (slotsRoot == null) return;
        clearModePickers();
        deviceViews.clear();
        clearChildren(slotsRoot);

        ControlGroupSet groups = source.getControlGroupSet();
        List<AbstractGuiAction> actions = groups == null ? List.of() : groups.getGuiActions();
        boolean showWeapons = source.isHumanoidWeaponPreview() || source.hasAnyCandidateWeapon();
        if (!showWeapons && actions.isEmpty()) {
            Element empty = slotsRoot.appendChild(doc.createElement("div"));
            empty.getClassList().add("ws-empty");
            if (animateEntrance) empty.getClassList().add("ws-slot-enter-0");
            empty.setTextContent("— 当前席位无授权武器 —");
            return;
        }

        List<ActiveWeaponSelection.Slot> visible = showWeapons ? source.getVisibleWeaponSlots() : List.of();
        int slotOrder = 0;
        for (ActiveWeaponSelection.Slot slot : visible) {
            List<WeaponControllerSubsystem> candidates = source.getCandidateWeaponControllers(slot);
            renderSlotSection(
                    doc, slotsRoot, source, slot,
                    slot.badge(),
                    source.getWeaponSlotKeyLabel(slot),
                    source.getWeaponSlotTitle(slot),
                    candidates,
                    draftSlots.get(slot),
                    animateEntrance ? slotOrder : -1
            );
            slotOrder++;
        }
        if (actions.isEmpty()) return;

        Element devices = deviceNode(doc, slotsRoot, "div", "ws-slot");
        if (animateEntrance) devices.getClassList().add("ws-slot-enter-" + Math.min(slotOrder, 3));
        Element head = deviceNode(doc, devices, "div", "ws-slot-head");
        deviceNode(doc, head, "span", "ws-slot-label")
                .setTextContent(Component.translatable("gui.machine_max.device_controls").getString());
        deviceNode(doc, head, "span", "ws-slot-line");
        Element grid = deviceNode(doc, devices, "div", "ws-device-grid");
        for (int index = 0; index < actions.size(); index++) {
            renderDevice(doc, grid, actions.get(index), index);
        }
        for (Runnable refresh : deviceViews) refresh.run();
    }

    /**
     * 客户端主线程向快切文档挂载设备节点。
     *
     * @param doc 快切文档
     * @param parent 已挂载的父元素
     * @param tag 元素标签
     * @param style 样式类名
     * @return 文档树内可绑定监听的节点
     */
    private static Element deviceNode(Document doc, Element parent, String tag, String style) {
        Element element = parent.appendChild(doc.createElement(tag));
        element.getClassList().add(style);
        return element;
    }

    /**
     * 客户端主线程绑定设备。点击和拖动直接提交座位动作，独立于武器选择草稿。
     *
     * @param doc 快切文档
     * @param grid 设备容器
     * @param action 当前座位的动作实例
     * @param index 动作在集合中的索引
     */
    private static void renderDevice(Document doc, Element grid, AbstractGuiAction action, int index) {
        Element item = deviceNode(doc, grid, "div", "ws-item");
        item.getClassList().add("ws-device");
        Element row = deviceNode(doc, item, "div", "ws-item-top");
        Element left = deviceNode(doc, row, "div", "ws-item-left");
        if (action instanceof GuiToggleAction toggle) {
            Element pip = deviceNode(doc, left, "span", "ws-pip");
            deviceViews.add(() -> {
                if (item.getClassList().contains("is-active") == toggle.isActive()) return;
                if (toggle.isActive()) {
                    item.getClassList().add("is-active");
                    pip.getClassList().add("is-on");
                } else {
                    item.getClassList().remove("is-active");
                    pip.getClassList().remove("is-on");
                }
            });
        }
        deviceNode(doc, left, "span", "ws-name").setTextContent(Component.translatable(action.label).getString());
        if (action instanceof GuiSliderAction slider) {
            item.getClassList().add("ws-axis");
            Element input = deviceNode(doc, row, "input", "ws-range");
            input.setAttribute("type", "range");
            input.setAttribute("min", Float.toString(slider.min));
            input.setAttribute("max", Float.toString(slider.max));
            input.setAttribute("step", Float.toString(slider.step));
            Element value = deviceNode(doc, row, "span", "ws-ammo");
            value.getClassList().add("ws-reading");
            deviceViews.add(new Runnable() {
                private float shown = Float.NaN;

                /** 客户端主线程按本地目标或服务端回执刷新滑块和读数。 */
                @Override
                public void run() {
                    if (shown == slider.getValue()) return;
                    shown = slider.getValue();
                    input.setValue(Float.toString(shown));
                    value.setTextContent(slider.min == 0f && slider.max == 1f
                            ? Math.round(shown * 100) + "%" : Float.toString(shown));
                }
            });
            input.addEventListener("input", event -> {
                float target = (float) input.getValueAsNumber();
                if (!Float.isFinite(target) || slider.clampValue(target) == slider.getValue()) return;
                slider.setValue(target);
                ControlDataAccessor.sendGuiAction(Minecraft.getInstance(), index, slider);
            });
            return;
        }
        if (!(action instanceof GuiToggleAction)) {
            item.getClassList().add("ws-pulse");
            deviceNode(doc, row, "span", "ws-rate")
                    .setTextContent(Component.translatable("gui.machine_max.execute").getString());
        }
        item.addEventListener("mousedown", event -> {
            if (!(event instanceof MouseEvent mouse) || mouse.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return;
            event.preventDefault();
            event.stopPropagation();
            if (action instanceof GuiToggleAction toggle) toggle.flip();
            ControlDataAccessor.sendGuiAction(Minecraft.getInstance(), index, action);
        });
    }

    private static void renderSlotSection(Document doc, Element root, IWeaponControlHost source,
                                          ActiveWeaponSelection.Slot slot,
                                          String slotNumber, String keyLabel, String title,
                                          List<WeaponControllerSubsystem> candidates,
                                          Set<WeaponControllerSubsystem> activeSet,
                                          int entranceOrder) {
        // 先自顶向下 appendChild 再持有已入树元素，避免监听闭包捕获离树副本导致 isConnected() 恒为假
        Element block = root.appendChild(doc.createElement("div"));
        block.getClassList().add("ws-slot");
        if (entranceOrder >= 0) {
            block.getClassList().add("ws-slot-enter-" + Math.min(entranceOrder, 3));
        }

        Element head = block.appendChild(doc.createElement("div"));
        head.getClassList().add("ws-slot-head");

        Element num = head.appendChild(doc.createElement("span"));
        num.getClassList().add("ws-slot-num");
        num.setTextContent(slotNumber);

        Element key = head.appendChild(doc.createElement("span"));
        key.getClassList().add("ws-slot-key");
        key.setTextContent(keyLabel);

        Element label = head.appendChild(doc.createElement("span"));
        label.getClassList().add("ws-slot-label");
        label.setTextContent(title);

        Element line = head.appendChild(doc.createElement("span"));
        line.getClassList().add("ws-slot-line");

        if (activeSet.size() > 1) {
            Element tag = head.appendChild(doc.createElement("span"));
            tag.getClassList().add("ws-slot-tag");
            tag.setTextContent("[×" + activeSet.size() + "]");
        } else if (activeSet.isEmpty() && (!candidates.isEmpty()
                || (source.isHumanoidWeaponPreview() && slot == ActiveWeaponSelection.Slot.WEAPON_2))) {
            Element tag = head.appendChild(doc.createElement("span"));
            tag.getClassList().add("ws-slot-tag");
            tag.getClassList().add("is-empty");
            tag.setTextContent(source.getWeaponSlotEmptyTag(slot));
        }

        if (candidates.isEmpty()) {
            Element empty = block.appendChild(doc.createElement("div"));
            empty.getClassList().add("ws-empty");
            empty.setTextContent("— 无授权武器 —");
            return;
        }

        for (WeaponControllerSubsystem wc : candidates) {
            appendWeaponItem(doc, block, slot, wc, activeSet.contains(wc));
        }
    }

    private static void appendWeaponItem(Document doc, Element container, ActiveWeaponSelection.Slot slot,
                                         WeaponControllerSubsystem wc, boolean active) {
        HudWeaponSnapshot snap = HudWeaponSnapshot.capture(wc, null);
        List<AmmoBelt> belts = wc.getAvailableBelts();
        int selectedBeltIdx = resolveSelectedBeltIndex(wc, belts);
        boolean multiBelt = belts.size() > 1;
        var severity = WeaponSelectorPreviewState.weaponSeverity(wc);
        boolean dry = severity != WeaponSelectorPreviewState.HealthSeverity.DESTROYED
                && !snap.reserveInfinite()
                && snap.loadedRounds() + snap.reserveRemaining() <= 0;

        Element item = container.appendChild(doc.createElement("div"));
        item.getClassList().add("ws-item");
        if (active) item.getClassList().add("is-active");
        if (severity == WeaponSelectorPreviewState.HealthSeverity.DESTROYED) item.getClassList().add("is-destroyed");
        else if (severity == WeaponSelectorPreviewState.HealthSeverity.CRITICAL) item.getClassList().add("is-critical");
        else if (severity == WeaponSelectorPreviewState.HealthSeverity.DAMAGED) item.getClassList().add("is-damaged");
        else if (severity == WeaponSelectorPreviewState.HealthSeverity.LIGHT) item.getClassList().add("is-light-damage");
        else if (dry) item.getClassList().add("is-dry");
        if (hoveredWeapon == wc && hoveredSlot == slot) {
            item.getClassList().add("is-hovered");
            previewState.setHovered(wc, item);
        }

        Element top = item.appendChild(doc.createElement("div"));
        top.getClassList().add("ws-item-top");

        Element left = top.appendChild(doc.createElement("div"));
        left.getClassList().add("ws-item-left");
        Element pip = left.appendChild(doc.createElement("span"));
        pip.getClassList().add("ws-pip");
        Element name = left.appendChild(doc.createElement("span"));
        name.getClassList().add("ws-name");
        name.setTextContent(snap.name());

        Element ammo = top.appendChild(doc.createElement("span"));
        ammo.getClassList().add("ws-ammo");
        ammo.setTextContent(severity == WeaponSelectorPreviewState.HealthSeverity.DESTROYED
                ? "损毁"
                : formatAmmoBadge(snap, belts, selectedBeltIdx));

        if (active && (wc.attr.staticAttribute.getFireModes().size() > 1
                || wc.attr.staticAttribute.getFireRates().size() > 1 && !wc.getSelectedFireMode().fixedRate())) {
            modePickers.add(new ModePicker(doc, slot, wc, item, top));
        }

        if (multiBelt) {
            Element strip = item.appendChild(doc.createElement("div"));
            strip.getClassList().add("ws-belts");
            for (int i = 0; i < belts.size(); i++) {
                int beltIndex = i;
                AmmoBelt belt = belts.get(i);
                Element chip = strip.appendChild(doc.createElement("span"));
                chip.getClassList().add("ws-belt");
                if (i == selectedBeltIdx) chip.getClassList().add("is-selected");

                String countText = formatOptionCount(snap, i);
                String prefix = (slot == ActiveWeaponSelection.Slot.MAIN && i < 4) ? (i + 1) + " " : "";
                chip.setTextContent(prefix + belt.displayLabel() + (countText.isEmpty() ? "" : " " + countText));

                chip.addEventListener("mousedown", event -> {
                    if (!(event instanceof MouseEvent mouse)) return;
                    if (mouse.button != GLFW.GLFW_MOUSE_BUTTON_LEFT && mouse.button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return;
                    event.preventDefault();
                    event.stopPropagation();
                    onBeltClicked(slot, wc, beltIndex, mouse.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT);
                });
                // 悬停弹种芯片时实时切换 3D 预览中对应弹药架的高亮重心
                chip.addEventListener("mouseenter", event -> {
                    hoveredWeapon = wc;
                    hoveredSlot = slot;
                    item.getClassList().add("is-hovered");
                    previewState.setHovered(wc, item);
                    previewState.setHoveredBelt(belt);
                });
                chip.addEventListener("mouseleave", event -> {
                    if (previewState.hoveredBelt() == belt) {
                        previewState.setHoveredBelt(null);
                    }
                });
            }
        }

        item.addEventListener("mousedown", event -> {
            if (!(event instanceof MouseEvent mouse)) return;
            if (mouse.button != GLFW.GLFW_MOUSE_BUTTON_LEFT && mouse.button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return;
            event.preventDefault();
            onWeaponClicked(slot, wc, mouse.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        });
        item.addEventListener("mouseenter", event -> {
            preview(slot, wc, item);
        });
        item.addEventListener("mouseleave", event -> {
            if (hoveredWeapon == wc && hoveredSlot == slot) {
                if (expandedPicker != null) expandedPicker.previewRow();
                else preview(null, null, null);
            }
        });
    }

    private static void preview(@Nullable ActiveWeaponSelection.Slot slot, @Nullable WeaponControllerSubsystem wc,
                                @Nullable Element row) {
        Element previous = previewState.hoveredRowElement();
        if (previous != null && previous != row) previous.getClassList().remove("is-hovered");
        if (row != null) row.getClassList().add("is-hovered");
        hoveredSlot = slot;
        hoveredWeapon = wc;
        previewState.setHovered(wc, row);
    }

    /** 原版输入兜底收到中央空白处的点击时只收起菜单，保留草稿。 */
    public static void collapseRates() {
        pendingPicker = null;
        if (expandedPicker == null) return;
        expandedPicker.button.getClassList().remove("is-open");
        expandedPicker.menu.getClassList().remove("is-open");
        clearChildren(expandedPicker.menu);
        previewState.setRateMenu(null);
        if (previewState.hoveredRowElement() == expandedPicker.item) preview(null, null, null);
        expandedPicker = null;
    }

    private static void clearModePickers() {
        collapseRates();
        modePickers.clear();
    }

    /** 行尾入口各自定位，共用一个贴行菜单和按站保存的草稿。 */
    private static final class ModePicker {
        private final Document doc;
        private final ActiveWeaponSelection.Slot slot;
        private final WeaponControllerSubsystem station;
        private final Element item, button, menu;
        private final List<Float> rates;
        private final List<String> modes;
        private String displayedMode;
        private float displayed;
        private int left = -1, top = -1;

        ModePicker(Document doc, ActiveWeaponSelection.Slot slot, WeaponControllerSubsystem station,
                   Element item, Element header) {
            this.doc = doc;
            this.slot = slot;
            this.station = station;
            this.item = item;
            rates = station.attr.staticAttribute.getFireRates();
            modes = List.copyOf(station.attr.staticAttribute.getFireModes().keySet());
            menu = doc.getElementById("ws-rates");
            button = header.appendChild(doc.createElement("span"));
            button.getClassList().add("ws-rate");
            refresh();
            button.addEventListener("mouseenter", event -> {
                // 斜向进入已展开菜单时允许短暂掠过另一行。直接上下移到行尾立即换站。
                if (expandedPicker != null && expandedPicker != this && event instanceof MouseEvent mouse
                        && mouse.movementX > 0 && mouse.movementY != 0) {
                    pendingPicker = this;
                    expandAfterNs = System.nanoTime() + 150_000_000L;
                    expandedPicker.previewRow();
                } else expand();
            });
            button.addEventListener("mouseleave", event -> {
                if (pendingPicker == this) pendingPicker = null;
            });
            button.addEventListener("mousedown", event -> {
                event.preventDefault();
                event.stopPropagation();
                expand();
            });
            button.addEventListener("wheel", event -> {
                if (event instanceof MouseEvent mouse) scroll(mouse);
            });
        }

        private void previewRow() {
            preview(slot, station, item);
        }

        private void expand() {
            pendingPicker = null;
            if (expandedPicker == this) return;
            collapseRates();
            expandedPicker = this;
            previewRow();
            button.getClassList().add("is-open");
            renderOptions();
            left = top = -1;
            position();
            menu.getClassList().add("is-open");
            previewState.setRateMenu(menu);
        }

        private boolean adjustable() {
            return rates.size() > 1 && !station.attr.staticAttribute.getFireModes().get(displayedMode).fixedRate();
        }

        private void renderOptions() {
            clearChildren(menu);
            int columns = Math.min(4, rates.size());
            int width = Math.max(modes.size() > 1 ? 120 : 0, columns * 62 - 4);
            menu.setInlineStyleProperty("width", (width + 12) + "px");
            if (modes.size() > 1) {
                for (var id : modes) {
                    var option = option(Component.translatable(id).getString(), id.equals(displayedMode), () -> selectMode(id));
                    option.getClassList().add("ws-mode-option");
                    option.setInlineStyleProperty("width", width + "px");
                }
            }
            if (adjustable()) {
                for (float rpm : rates) option(label(rpm), rpm == displayed, () -> select(rpm));
            }
        }

        private Element option(String label, boolean selected, Runnable choose) {
            Element option = menu.appendChild(doc.createElement("span"));
            option.getClassList().add("ws-rate-option");
            option.setTextContent(label);
            if (selected) option.getClassList().add("is-selected");
            option.addEventListener("mouseenter", event -> previewRow());
            option.addEventListener("mousedown", event -> {
                event.preventDefault();
                event.stopPropagation();
                if (event instanceof MouseEvent mouse && mouse.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) choose.run();
            });
            return option;
        }

        private void position() {
            Rect rect = Rect.of(item);
            var pos = rect.getBodyRectPosition();
            int x = (int) Math.round(pos.x + rect.getBodyRectSize().width()) + 24;
            int y = (int) Math.round(pos.y);
            if (x != left) menu.setInlineStyleProperty("left", x + "px");
            if (y != top) menu.setInlineStyleProperty("top", y + "px");
            left = x;
            top = y;
        }

        private void scroll(MouseEvent mouse) {
            mouse.preventDefault();
            mouse.stopPropagation();
            if (mouse.deltaY == 0) return;
            expand();
            int step = mouse.deltaY > 0 ? 1 : -1;
            int index = menu.children.indexOf(mouse.target);
            if (modes.size() > 1 && index < modes.size()) {
                selectMode(modes.get(Math.floorMod(modes.indexOf(displayedMode) + step, modes.size())));
            } else if (adjustable()) {
                select(rates.get(Math.floorMod(rates.indexOf(displayed) + step, rates.size())));
            }
        }

        private void selectMode(String id) {
            if (id.equals(station.getSelectedFireModeId())) draftModes.remove(station);
            else draftModes.put(station, id);
            for (ModePicker picker : modePickers) if (picker.station == station) picker.refresh();
        }

        private void select(float rpm) {
            if (rpm == station.getSelectedFireRate()) draftRates.remove(station);
            else draftRates.put(station, rpm);
            for (ModePicker picker : modePickers) if (picker.station == station) picker.refresh();
        }

        private void refresh() {
            float rpm = draftRates.getOrDefault(station, station.getSelectedFireRate());
            String id = draftModes.getOrDefault(station, station.getSelectedFireModeId());
            if (rpm == displayed && id.equals(displayedMode)) return;
            displayed = rpm;
            displayedMode = id;
            String title = modes.size() > 1 ? Component.translatable(id).getString() : "";
            if (adjustable()) title = (title.isEmpty() ? "" : title + "  ") + label(rpm) + " RPM";
            button.setTextContent(title + " ›");
            if (expandedPicker == this) renderOptions();
        }

        private static String label(float rpm) {
            String value = Float.toString(rpm);
            return value.endsWith(".0") ? value.substring(0, value.length() - 2) : value;
        }
    }

    private static void onWeaponClicked(ActiveWeaponSelection.Slot slot, WeaponControllerSubsystem wc, boolean rightClick) {
        Set<WeaponControllerSubsystem> set = draftSlots.get(slot);
        if (!rightClick) {
            set.clear();
            set.add(wc);
            setExplicitEmpty(slot, false);
        } else {
            if (set.contains(wc)) {
                set.remove(wc);
                setExplicitEmpty(slot, set.isEmpty());
            } else {
                set.add(wc);
                setExplicitEmpty(slot, false);
            }
        }
        dirty = true;
        if (overlayDocument != null && !overlayDocument.isDisposed()) {
            bindAndRender(overlayDocument, false);
        }
    }

    private static void onBeltClicked(ActiveWeaponSelection.Slot slot, WeaponControllerSubsystem wc,
                                      int beltIndex, boolean rightClick) {
        draftBelts.put(wc, wc.representative(beltIndex));
        Set<WeaponControllerSubsystem> set = draftSlots.get(slot);
        if (!set.contains(wc)) {
            if (!rightClick) set.clear();
            set.add(wc);
            setExplicitEmpty(slot, false);
        }
        dirty = true;
        if (overlayDocument != null && !overlayDocument.isDisposed()) {
            bindAndRender(overlayDocument, false);
        }
    }

    private static void setExplicitEmpty(ActiveWeaponSelection.Slot slot, boolean value) {
        draftExplicitEmpty.put(slot, value);
    }

    private static int resolveSelectedBeltIndex(WeaponControllerSubsystem wc, List<AmmoBelt> belts) {
        var drafted = draftBelts.get(wc);
        if (drafted != null) for (int i = 0; i < belts.size(); i++)
            if (drafted.equals(wc.representative(i))) return i;
        AmmoBelt selected = wc.getSelectedBelt();
        if (selected != null) {
            int idx = belts.indexOf(selected);
            if (idx >= 0) return idx;
        }
        return -1;
    }

    private static String formatAmmoBadge(HudWeaponSnapshot snap, List<AmmoBelt> belts, int selectedIdx) {
        int totalLoaded = snap.loadedRounds();
        if (belts.size() > 1 && selectedIdx >= 0 && selectedIdx < belts.size()) {
            String optCount = formatOptionCount(snap, selectedIdx);
            return belts.get(selectedIdx).displayLabel() + (optCount.isEmpty() ? "" : " " + optCount);
        }
        if (snap.reserveInfinite()) return totalLoaded > 0 ? totalLoaded + "/∞" : "∞";
        int total = totalLoaded + snap.reserveRemaining();
        return Integer.toString(total);
    }

    private static String formatOptionCount(HudWeaponSnapshot snap, int index) {
        if (index < 0 || index >= snap.ammoOptions().size()) return "";
        HudWeaponSnapshot.AmmoOption opt = snap.ammoOptions().get(index);
        if (opt.reserveInfinite()) return "∞";
        return Integer.toString(opt.reserveRemaining());
    }

    private static void syncPreviewState(Document doc, IWeaponControlHost source, int accentRgb) {
        List<ActiveWeaponSelection.Slot> visibleSlots = source.getVisibleWeaponSlots();
        List<WeaponControllerSubsystem> candidates = new ArrayList<>();
        Set<WeaponControllerSubsystem> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (ActiveWeaponSelection.Slot slot : visibleSlots) {
            for (WeaponControllerSubsystem wc : source.getCandidateWeaponControllers(slot)) {
                if (seen.add(wc)) candidates.add(wc);
            }
        }

        Map<WeaponControllerSubsystem, String> badges = WeaponSelectorPreviewState.identityMap();
        Map<WeaponControllerSubsystem, AmmoBelt> selectedBelts = new IdentityHashMap<>();
        for (WeaponControllerSubsystem wc : candidates) {
            StringBuilder badgeBuilder = new StringBuilder();
            for (ActiveWeaponSelection.Slot slot : visibleSlots) {
                if (draftSlots.get(slot).contains(wc)) {
                    if (!badgeBuilder.isEmpty()) badgeBuilder.append('/');
                    badgeBuilder.append(slot.badge());
                }
            }
            if (!badgeBuilder.isEmpty()) {
                badges.put(wc, badgeBuilder.toString());
            }

            List<AmmoBelt> belts = wc.getAvailableBelts();
            int selIdx = resolveSelectedBeltIndex(wc, belts);
            if (selIdx >= 0 && selIdx < belts.size()) {
                selectedBelts.put(wc, belts.get(selIdx));
            }
        }

        boolean humanoid = source.isHumanoidWeaponPreview();
        var assembly = source.asSubsystem().getSubPart().part.assembly;
        previewState.configure(assembly, humanoid, candidates, badges, selectedBelts, accentRgb);

        Element modelEl = doc.getElementById("ws-model");
        if (modelEl instanceof VehicleModelElement vehicleModel) {
            vehicleModel.setWeaponPreview(previewState);
        }
        Element calloutEl = doc.getElementById("ws-callout");
        if (calloutEl instanceof WeaponCalloutElement callout) {
            callout.setPreviewState(previewState);
        }
    }

    private static void detachPreviewElements(Document doc) {
        Element modelEl = doc.getElementById("ws-model");
        if (modelEl instanceof VehicleModelElement vehicleModel) {
            vehicleModel.setWeaponPreview(null);
        }
        Element calloutEl = doc.getElementById("ws-callout");
        if (calloutEl instanceof WeaponCalloutElement callout) {
            callout.setPreviewState(null);
        }
    }

    private static void updateViewHint(Document doc) {
        Element hint = doc.getElementById("ws-view-hint");
        if (hint == null) return;
        String modeLabel = previewState.isCustomOrbited()
                ? "自由视角"
                : (previewState.autoPreset() == WeaponSelectorGeometry.ViewPreset.FRONT ? "正视图" : "俯视图");
        String text = modeLabel + " · 拖拽旋转 / 双击复位";
        if (!text.equals(hint.getTextContent())) {
            hint.setTextContent(text);
        }
    }

    private static void setHidden(Document doc, boolean hidden) {
        Element stage = doc.getElementById("ws-stage");
        if (stage == null) return;
        if (hidden) stage.getClassList().add(HIDDEN_CLASS);
        else stage.getClassList().remove(HIDDEN_CLASS);
    }

    private static void clearChildren(Element container) {
        List<Element> children = new ArrayList<>(container.children);
        for (Element child : children) {
            container.removeChild(child);
        }
    }
}
