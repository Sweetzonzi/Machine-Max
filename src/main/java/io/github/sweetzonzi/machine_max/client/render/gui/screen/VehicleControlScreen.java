package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import com.mojang.blaze3d.platform.InputConstants;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import io.github.sweetzonzi.machine_max.client.render.gui.panel.*;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

/**
 * 载具控制面板主 Screen。<br>
 * 采用 Minecraft Screen + AUI Document 混合架构：
 * <ul>
 *   <li>Screen 负责：生命周期管理、3D 预览渲染、3D 视角拖拽输入</li>
 *   <li>AUI Document 负责：UI 渲染（由 Client.java 全局事件自动处理）、UI 元素输入</li>
 * </ul>
 * <p>
 * 热重载方案：利用 AUI body 的 "load" 事件。<br>
 * AUI Document.refresh() 在重建 DOM 后保留 body 的 EventListener 列表并触发 "load" 事件,
 * 因此只需在 init() 中注册一次监听器，后续热重载后自动重新渲染面板内容。
 * </p>
 */
@OnlyIn(Dist.CLIENT)
public class VehicleControlScreen extends Screen {

    private static final String AUI_DOC_PATH = "machine_max/vehicle_control/vehicle_control.html";

    /** 所有会被 Java 动态填充子元素的容器 ID，用于热重载时的显式清理 */
    private static final String[] PANEL_CONTAINER_IDS = {
            "group-strip-0", "group-strip-1",
            "status-col", "warning-col", "extra-col",
            "pulse-section", "toggle-section", "slider-section",
            "config-left", "config-middle", "config-right"
    };

    private Document auiDocument;

    private int activeTab = -1; // 从 HTML 读取初始值
    private ControlGroupSet controlSet;

    private float previewRotX = 25f;
    private float previewRotY = -45f;
    private float previewZoom = 1.0f;
    private boolean isDragging3d;

    /** 防止 Screen 缩放/重建时重复注册 load 监听器 */
    private boolean loadListenerRegistered = false;

    public VehicleControlScreen() {
        super(Component.literal("Vehicle Control"));
    }

    /** 客户端主线程加载受控座位配置，绑定面板及配置编辑回调。 */
    @Override
    protected void init() {
        controlSet = ControlDataAccessor.getCurrentControlSet(Minecraft.getInstance());
        if (controlSet == null || controlSet == ControlGroupSet.EMPTY) {
            onClose();
            return;
        }
        if (auiDocument == null) { // 可能由于窗口尺寸变化导致init再次被触发，此时无需重新创建 Document
            auiDocument = Document.create(AUI_DOC_PATH);
            if (auiDocument == null) {
                onClose();
            } else {
                PanelConfigEditor.setOnDataChange(this::refreshControls);
                initPanels();
                // 注册 body "load" 事件：热重载后 Document.refresh() 末尾会触发此事件。
                // body 的 EventListener 列表会在 refresh() 中被保留并转移到新 body，
                // 因此只需注册一次，后续每次热重载都会自动调用 initPanels() 重建面板内容。
                if (!loadListenerRegistered && auiDocument.body != null) {
                    auiDocument.body.addEventListener("load", e -> initPanels());
                    loadListenerRegistered = true;
                }
            }
        }
    }

    /**
     * 初始化所有面板到当前 Document 中。<br>
     * 先清理所有容器的旧内容，再注入新数据，确保热重载后不留残留元素。
     */
    private void initPanels() {
        clearPanels(true);
        recreateColContentWrappers();
        resolveActiveTabFromDom();
        PanelTabBar.init(auiDocument, this::switchTab);
        PanelTabBar.setActive(auiDocument, activeTab);
        PanelOverview.render(auiDocument, controlSet);
        PanelDeviceControl.render(auiDocument, controlSet);
        PanelConfigEditor.render(auiDocument, controlSet);
    }

    /**
     * 从 HTML 模板的 active 类解析默认激活的 Tab 索引。<br>
     * 遍历 tab-btn-N 查找带有 "active" 类的元素，未找到则默认 0。
     */
    private void resolveActiveTabFromDom() {
        if (auiDocument == null) return;
        for (int i = 0; i < 4; i++) {
            Element btn = auiDocument.getElementById("tab-btn-" + i);
            if (btn == null) continue;
            String cls = btn.getAttribute("class");
            if (cls != null && cls.contains("active")) {
                activeTab = i;
                return;
            }
        }
        activeTab = 0; // 兜底：如果 HTML 中没有 active 则默认 01 概览
    }

    /**
     * 客户端主线程清空动态容器，保存配置时保留编辑中的表单。
     *
     * @param includeEditor 是否同时清空编辑区
     */
    private void clearPanels(boolean includeEditor) {
        if (auiDocument == null) return;
        for (String id : PANEL_CONTAINER_IDS) {
            if (!includeEditor && id.startsWith("config-")) continue;
            Element el = auiDocument.getElementById(id);
            if (el == null || el.children == null) continue;
            while (!el.children.isEmpty()) {
                el.children.getFirst().remove();
            }
        }
    }

    /**
     * 重建 col-content 包装层。<br>
     * clearPanels() 会清空 info-col / device-section 外层的所有子元素（含 .col-content）,
     * 因此需要在重新渲染面板内容之前重建这些包装层 div。
     */
    private void recreateColContentWrappers() {
        if (auiDocument == null) return;
        String[][] wrappers = {
                {"status-col", "status-col-content"},
                {"warning-col", "warning-col-content"},
                {"extra-col", "extra-col-content"},
                {"pulse-section", "pulse-section-content"},
                {"toggle-section", "toggle-section-content"},
                {"slider-section", "slider-section-content"},
        };
        for (String[] pair : wrappers) {
            Element outer = auiDocument.getElementById(pair[0]);
            if (outer != null) {
                Element wrapper = auiDocument.createElement("div");
                wrapper.setAttribute("class", "col-content");
                wrapper.setAttribute("id", pair[1]);
                outer.append(wrapper);
            }
        }
    }

    /**
     * 客户端主线程在设备配置替换时重建概览和设备区，让操作回调绑定当前动作实例。
     *
     * @param updated 新的控制组配置
     */
    private void refreshControls(ControlGroupSet updated) {
        controlSet = updated;
        clearPanels(false);
        recreateColContentWrappers();
        PanelOverview.render(auiDocument, controlSet);
        PanelDeviceControl.render(auiDocument, controlSet);
    }

    /** 客户端主线程核对控制关系并刷新服务端确认的设备状态。 */
    @Override
    public void tick() {
        super.tick();
        if (Minecraft.getInstance().player instanceof LocalPlayer player) {
            if (!(((IEntityMixin) player).machine_Max$getControllingSubsystem() instanceof AbstractControllableSubsystem host)) {
                onClose();
                return;
            }
            var current = host.getControlGroupSet();
            if (current != ControlGroupSet.EMPTY && current != controlSet) {
                if (current.baseGroup == controlSet.baseGroup) controlSet = current;
                else refreshControls(current);
            }
            PanelDeviceControl.refreshValues();
        }
    }

    private void switchTab(int index) {
        if (index == activeTab) return;
        if (index == 3) return;
        activeTab = index;
        PanelTabBar.setActive(auiDocument, index);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(graphics, mouseX, mouseY, partialTick);
        if (activeTab == 0 || activeTab == 1) {
            render3dPreview(graphics, partialTick);
        }
    }

    @Override
    protected void renderMenuBackground(GuiGraphics partialTick) {
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void render3dPreview(GuiGraphics graphics, float partialTick) {
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // 按键捕获模式下，点击面板任意位置取消捕获
        if (PanelConfigEditor.isKeyCapturing()) {
            PanelConfigEditor.cancelKeyCapture();
            // 仍然让 AUI 处理此点击事件（用户可能想点其他元素）
        }
        if (isInPreviewArea(mouseX, mouseY) && (activeTab == 0 || activeTab == 1)) {
            isDragging3d = true;
            return true;
        }
        if (isInAuiPanelArea(mouseX, mouseY)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    /**
     * 键盘按键事件。<br>
     * 在按键捕获模式下（{@link PanelConfigEditor#isKeyCapturing()} 返回 true），<br>
     * 拦截按键事件，将 keyCode/scanCode 传递给编辑器生成标准按键名称。
     * <ul>
     *   <li>ESC → 取消捕获，恢复原始值</li>
     *   <li>其他按键 → 通过 {@link InputConstants#getKey(int, int)} 获取标准名称并写入 trigger</li>
     * </ul>
     */
    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // 按键捕获模式：拦截所有键盘事件
        if (PanelConfigEditor.isKeyCapturing()) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                PanelConfigEditor.cancelKeyCapture();
                return true;
            }
            // 将 keyCode/scanCode 传递给编辑器，由编辑器内部调用 InputConstants.getKey()
            PanelConfigEditor.onKeyCaptured(keyCode, scanCode);
            return true;
        }

        // 默认行为：E 键关闭面板
        if (keyCode == GLFW.GLFW_KEY_E || keyCode == GLFW.GLFW_KEY_ESCAPE) {
            // 检查 Minecraft 的背包键是否与 E 冲突（Minecraft 默认背包键是 E）
            if (Minecraft.getInstance().options.keyInventory.matches(keyCode, scanCode)) {
                // E 键留给原版背包功能，不在此处处理
                return super.keyPressed(keyCode, scanCode, modifiers);
            }
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (isDragging3d && button == 0) {
            previewRotY += dragX * 0.5f;
            previewRotX += dragY * 0.5f;
            previewRotX = Math.clamp(previewRotX, -90f, 90f);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0) isDragging3d = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (isInPreviewArea(mouseX, mouseY)) {
            previewZoom = (float) Math.clamp(previewZoom - scrollY * 0.1, 0.5, 3.0);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void onClose() {
        if (auiDocument != null) {
            auiDocument.remove();
            auiDocument = null;
        }
        GroupStripRenderer.reset();
        PanelDeviceControl.reset();
        PanelConfigEditor.reset();
        super.onClose();
    }

    @Override
    public void removed() {
        if (auiDocument != null) {
            auiDocument.remove();
            auiDocument = null;
        }
        GroupStripRenderer.reset();
        PanelDeviceControl.reset();
        PanelConfigEditor.reset();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private boolean isInPreviewArea(double mouseX, double mouseY) {
        int previewX = (int)(width * 0.52f);
        int previewY = (int)(height * 0.08f);
        int previewW = (int)(width * 0.46f);
        int previewH = (int)(height * 0.84f);
        return mouseX >= previewX && mouseX <= previewX + previewW
                && mouseY >= previewY && mouseY <= previewY + previewH;
    }

    private boolean isInAuiPanelArea(double mouseX, double mouseY) {
        int panelW = (int)(width * 0.50f);
        return mouseX >= 0 && mouseX <= panelW && mouseY >= 0 && mouseY <= height;
    }
}
