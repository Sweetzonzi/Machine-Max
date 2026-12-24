package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.client.CursorReleaseController;
import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.Color;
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
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlMode;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.network.payload.ControlGroupSetEditPayload;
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
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 无边框单色 AUI 武器快切叠层控制器（纯 Java DOM API 驱动，零 JS / 零 Rhino）。
 *
 * <p>文档常驻复用，显隐仅在根元素切换 {@code mm-ws-hidden} 类；打开时释放原生鼠标指针并保持
 * {@code WASD} 机动不中断，松开 {@code Tab} 时按草稿差异一次性提交 {@link WeaponSelectionPayload}
 * 并协同 AUI 的 {@link CursorReleaseController} 恢复指针锁定。</p>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class WeaponSelectorOverlay {
    private static final String AUI_DOC_PATH = "machine_max/weapon_selector/weapon_selector.html";
    private static final String HIDDEN_CLASS = "mm-ws-hidden";
    private static final String ACCENT_RGB_VAR = "--mm-accent-rgb";

    @Nullable private static Document overlayDocument;
    @Nullable private static AbstractControllableSubsystem activeSource;
    private static boolean open;
    private static boolean restoreMouseGrab;

    // 打开期间的本地编辑草稿（松开 Tab 时一次性提交）
    private static final Set<WeaponControllerSubsystem> draftMain = new LinkedHashSet<>();
    private static final Set<WeaponControllerSubsystem> draftSecondary = new LinkedHashSet<>();
    private static boolean draftMainExplicitEmpty;
    private static boolean draftSecondaryExplicitEmpty;
    private static final Map<WeaponControllerSubsystem, Integer> draftBelts = new IdentityHashMap<>();
    private static boolean dirty;

    private static final WeaponSelectorPreviewState previewState = new WeaponSelectorPreviewState();
    @Nullable private static WeaponControllerSubsystem hoveredWeapon;
    @Nullable private static ActiveWeaponSelection.Slot hoveredSlot;

    private WeaponSelectorOverlay() {
    }

    public static boolean isOpen() {
        return open;
    }

    @Nullable
    public static AbstractControllableSubsystem activeSource() {
        return activeSource;
    }

    /** 打开快切叠层：初始化草稿、释放鼠标指针并绑定 3D 载体预览与折线元素。 */
    public static boolean open(AbstractControllableSubsystem source) {
        if (source == null || !source.isActive() || source.isDestroyed()) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null || !mc.isWindowActive()) return false;

        Document doc = ensureDocument();
        if (doc == null || doc.isDisposed() || doc.body == null) return false;

        activeSource = source;
        open = true;
        dirty = false;
        hoveredWeapon = null;
        hoveredSlot = null;
        loadDraftFrom(source);

        if (mc.mouseHandler.isMouseGrabbed()) {
            restoreMouseGrab = true;
            mc.mouseHandler.releaseMouse();
        } else {
            restoreMouseGrab = false;
        }

        setHidden(doc, false);
        bindAndRender(doc);
        return true;
    }

    /** 关闭快切叠层；{@code commit} 为真且草稿有变动时发送轻量同步载荷。 */
    public static void close(boolean commit) {
        if (!open) return;
        AbstractControllableSubsystem source = activeSource;
        if (commit && dirty && source != null && source.isActive() && !source.isDestroyed()) {
            commitDraft(source);
        }
        open = false;
        activeSource = null;
        dirty = false;
        hoveredWeapon = null;
        hoveredSlot = null;
        draftMain.clear();
        draftSecondary.clear();
        draftBelts.clear();
        previewState.clear();

        if (overlayDocument != null && !overlayDocument.isDisposed()) {
            detachPreviewElements(overlayDocument);
            setHidden(overlayDocument, true);
        }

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
    }

    /** 每客户端 tick 维护打开态：若主题色或视角标签变更则轻刷视图提示。 */
    public static void tickOpen() {
        if (!open) return;
        Document doc = overlayDocument;
        AbstractControllableSubsystem source = activeSource;
        if (doc == null || doc.isDisposed() || source == null || !source.isActive() || source.isDestroyed()) {
            close(false);
            return;
        }
        applyAccentColor(doc);
        updateViewHint(doc);
    }

    /** 移除常驻文档（登出世界时调用）。 */
    public static void dispose() {
        close(false);
        if (overlayDocument != null) {
            if (!overlayDocument.isDisposed()) {
                Element modelEl = overlayDocument.getElementById("ws-model");
                if (modelEl instanceof VehicleModelElement vehicleModel) {
                    vehicleModel.releaseWeaponSurface();
                }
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
        created.body.addEventListener("load", event -> {
            if (open && overlayDocument != null && !overlayDocument.isDisposed()) {
                setHidden(overlayDocument, false);
                bindAndRender(overlayDocument);
            } else if (overlayDocument != null && !overlayDocument.isDisposed()) {
                setHidden(overlayDocument, true);
            }
        });
        setHidden(created, true);
        return created;
    }

    private static void loadDraftFrom(AbstractControllableSubsystem source) {
        draftMain.clear();
        draftSecondary.clear();
        draftBelts.clear();
        draftMain.addAll(source.getActiveMainWeaponControllers());
        draftSecondary.addAll(source.getActiveSecondaryWeaponControllers());
        draftMainExplicitEmpty = source.isWeaponSlotExplicitEmpty(ActiveWeaponSelection.Slot.MAIN);
        draftSecondaryExplicitEmpty = source.isWeaponSlotExplicitEmpty(ActiveWeaponSelection.Slot.SECONDARY);
    }

    private static void commitDraft(AbstractControllableSubsystem source) {
        List<ActiveWeaponSelection.TargetRef> mainRefs = draftMain.stream()
                .filter(wc -> wc.isActive() && !wc.isDestroyed() && !wc.getSubPart().isRemoved)
                .map(ActiveWeaponSelection.TargetRef::of).toList();
        List<ActiveWeaponSelection.TargetRef> secRefs = draftSecondary.stream()
                .filter(wc -> wc.isActive() && !wc.isDestroyed() && !wc.getSubPart().isRemoved)
                .map(ActiveWeaponSelection.TargetRef::of).toList();
        List<ActiveWeaponSelection.BeltSelection> belts = new ArrayList<>(draftBelts.size());
        for (Map.Entry<WeaponControllerSubsystem, Integer> entry : draftBelts.entrySet()) {
            WeaponControllerSubsystem wc = entry.getKey();
            if (wc.isActive() && !wc.isDestroyed() && !wc.getSubPart().isRemoved) {
                belts.add(new ActiveWeaponSelection.BeltSelection(ActiveWeaponSelection.TargetRef.of(wc), entry.getValue()));
            }
        }
        ActiveWeaponSelection.WireSnapshot snapshot = new ActiveWeaponSelection.WireSnapshot(
                mainRefs, draftMainExplicitEmpty && mainRefs.isEmpty(),
                secRefs, draftSecondaryExplicitEmpty && secRefs.isEmpty(),
                belts
        );
        // 本地即时应用以零延迟刷新 HUD，同时上行由服务端权威校验并回发确认
        source.applyWeaponSelection(snapshot, false);
        PacketDistributor.sendToServer(new WeaponSelectionPayload(
                source.getSubPart().getId(),
                source.getSubPart().subsystemIndex(source),
                snapshot
        ));
    }

    private static void bindAndRender(Document doc) {
        AbstractControllableSubsystem source = activeSource;
        if (source == null || doc.body == null) return;
        try (Document.ContextScope ignored = Document.withContext(doc)) {
            int accentRgb = applyAccentColor(doc);
            renderHeader(doc, source);
            renderSlots(doc, source);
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

    private static void renderHeader(Document doc, AbstractControllableSubsystem source) {
        Element titleEl = doc.getElementById("ws-title");
        if (titleEl != null) {
            titleEl.setTextContent(Component.translatable(source.getName()).getString());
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

    private static void appendGroupTab(Document doc, Element container, AbstractControllableSubsystem source,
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

    private static void switchControlGroup(AbstractControllableSubsystem source, int targetIndex) {
        ControlGroupSet current = source.getControlGroupSet();
        if (current == null || current == ControlGroupSet.EMPTY || current.getActiveIndex() == targetIndex) return;
        ControlGroupSet modified = new ControlGroupSet(current.baseGroup, current.groups, current.getGuiActions(), targetIndex);
        source.setControlGroupSet(modified);
        PacketDistributor.sendToServer(new ControlGroupSetEditPayload(
                source.getSubPart().getId(),
                source.getSubPart().subsystemIndex(source),
                modified
        ));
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
            bindAndRender(overlayDocument);
        }
    }

    private static void renderSlots(Document doc, AbstractControllableSubsystem source) {
        Element slotsRoot = doc.getElementById("ws-slots");
        if (slotsRoot == null) return;
        clearChildren(slotsRoot);

        List<WeaponControllerSubsystem> mainCandidates = source.getCandidateMainWeaponControllers();
        List<WeaponControllerSubsystem> secondaryCandidates = source.getCandidateSecondaryWeaponControllers();

        renderSlotSection(doc, slotsRoot, ActiveWeaponSelection.Slot.MAIN, "1", "LMB", "主武器", mainCandidates, draftMain);
        renderSlotSection(doc, slotsRoot, ActiveWeaponSelection.Slot.SECONDARY, "2", "RMB", "副武器", secondaryCandidates, draftSecondary);
    }

    private static void renderSlotSection(Document doc, Element root, ActiveWeaponSelection.Slot slot,
                                          String slotNumber, String keyLabel, String title,
                                          List<WeaponControllerSubsystem> candidates,
                                          Set<WeaponControllerSubsystem> activeSet) {
        // 先自顶向下 appendChild 再持有已入树元素，避免监听闭包捕获离树副本导致 isConnected() 恒为假
        Element block = root.appendChild(doc.createElement("div"));
        block.getClassList().add("ws-slot");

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
        } else if (activeSet.isEmpty() && !candidates.isEmpty()) {
            Element tag = head.appendChild(doc.createElement("span"));
            tag.getClassList().add("ws-slot-tag");
            tag.getClassList().add("is-empty");
            tag.setTextContent("[停用]");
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
        else if (severity == WeaponSelectorPreviewState.HealthSeverity.DAMAGED) item.getClassList().add("is-damaged");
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
            hoveredWeapon = wc;
            hoveredSlot = slot;
            item.getClassList().add("is-hovered");
            previewState.setHovered(wc, item);
        });
        item.addEventListener("mouseleave", event -> {
            item.getClassList().remove("is-hovered");
            if (hoveredWeapon == wc && hoveredSlot == slot) {
                hoveredWeapon = null;
                hoveredSlot = null;
                previewState.setHovered(null, null);
            }
        });
    }

    private static void onWeaponClicked(ActiveWeaponSelection.Slot slot, WeaponControllerSubsystem wc, boolean rightClick) {
        Set<WeaponControllerSubsystem> set = slot == ActiveWeaponSelection.Slot.MAIN ? draftMain : draftSecondary;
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
            bindAndRender(overlayDocument);
        }
    }

    private static void onBeltClicked(ActiveWeaponSelection.Slot slot, WeaponControllerSubsystem wc,
                                      int beltIndex, boolean rightClick) {
        draftBelts.put(wc, beltIndex);
        Set<WeaponControllerSubsystem> set = slot == ActiveWeaponSelection.Slot.MAIN ? draftMain : draftSecondary;
        if (!set.contains(wc)) {
            if (!rightClick) set.clear();
            set.add(wc);
            setExplicitEmpty(slot, false);
        }
        dirty = true;
        if (overlayDocument != null && !overlayDocument.isDisposed()) {
            bindAndRender(overlayDocument);
        }
    }

    private static void setExplicitEmpty(ActiveWeaponSelection.Slot slot, boolean value) {
        if (slot == ActiveWeaponSelection.Slot.MAIN) draftMainExplicitEmpty = value;
        else draftSecondaryExplicitEmpty = value;
    }

    private static int resolveSelectedBeltIndex(WeaponControllerSubsystem wc, List<AmmoBelt> belts) {
        Integer drafted = draftBelts.get(wc);
        if (drafted != null && drafted >= 0 && drafted < belts.size()) return drafted;
        AmmoBelt selected = wc.getSelectedBelt();
        if (selected != null) {
            int idx = belts.indexOf(selected);
            if (idx >= 0) return idx;
        }
        return belts.isEmpty() ? -1 : 0;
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

    private static void syncPreviewState(Document doc, AbstractControllableSubsystem source, int accentRgb) {
        List<WeaponControllerSubsystem> candidates = new ArrayList<>();
        Set<WeaponControllerSubsystem> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (WeaponControllerSubsystem wc : source.getCandidateMainWeaponControllers()) {
            if (seen.add(wc)) candidates.add(wc);
        }
        for (WeaponControllerSubsystem wc : source.getCandidateSecondaryWeaponControllers()) {
            if (seen.add(wc)) candidates.add(wc);
        }

        Map<WeaponControllerSubsystem, String> badges = WeaponSelectorPreviewState.identityMap();
        Map<WeaponControllerSubsystem, AmmoBelt> selectedBelts = new IdentityHashMap<>();
        for (WeaponControllerSubsystem wc : candidates) {
            boolean inMain = draftMain.contains(wc);
            boolean inSec = draftSecondary.contains(wc);
            if (inMain && inSec) badges.put(wc, "1/2");
            else if (inMain) badges.put(wc, "1");
            else if (inSec) badges.put(wc, "2");

            List<AmmoBelt> belts = wc.getAvailableBelts();
            int selIdx = resolveSelectedBeltIndex(wc, belts);
            if (selIdx >= 0 && selIdx < belts.size()) {
                selectedBelts.put(wc, belts.get(selIdx));
            }
        }

        boolean humanoid = source.getControlGroupSet().getEffectiveControlMode() == ControlMode.MECH;
        var assembly = source.getSubPart().part.assembly;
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
