package io.github.sweetzonzi.machine_max.client.render.gui.panel;

import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.mojang.logging.LogUtils;
import io.github.sweetzonzi.machine_max.common.mech.control.*;
import io.github.sweetzonzi.machine_max.common.mech.control.AbstractGuiAction;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Tab 02 设备控制面板。<br>
 * 显示控制组切换条、ACTIONS 按钮区、TOGGLES 开关区和 AXES 纵向滑条区。
 * 滑条使用纵向布局，从底部向上填充。
 */
@OnlyIn(Dist.CLIENT)
public class PanelDeviceControl {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 滑条拖拽状态（静态字段，同一时间只能拖一个滑条） */
    private static GuiSliderAction dragSlider;
    private static Element dragFill;
    private static Element dragValue;
    private static double dragStartY;
    private static float dragStartValue;
    private static float dragTarget;
    /** 当前拖拽的滑条对应的 GUI 操作索引，用于发送网络包 */
    private static int dragActionIndex = -1;

    /** 竖向滑条参考高度（px），用于将像素偏移转换为百分比 */
    private static final double VSLIDER_TRACK_HEIGHT = 100.0;

    /** 全局已注册的事件守卫，避免重复绑定 body 级监听器 */
    private static boolean bodyListenersRegistered = false;

    private static final List<Runnable> valueViews = new ArrayList<>();
    private static float[] displayedValues;

    /**
     * 客户端主线程将面板绑定到当前席位的控制组集合。
     *
     * @param doc 面板文档
     * @param data 当前控制配置与设备状态
     */
    public static void render(Document doc, ControlGroupSet data) {
        valueViews.clear();
        dragSlider = null;
        displayedValues = new float[data.getGuiActions().size()];
        Arrays.fill(displayedValues, Float.NaN);
        GroupStripRenderer.render(doc, data, "group-strip-1", "#2E5A90");
        buildDeviceSections(doc, data);
        refreshValues();

        // body 级拖拽事件只注册一次
        if (!bodyListenersRegistered && doc.body != null) {
            doc.body.addEventListener("mousemove", PanelDeviceControl::onVSliderMouseMove);
            doc.body.addEventListener("mouseup", PanelDeviceControl::onVSliderMouseUp);
            bodyListenersRegistered = true;
        }
    }

    /** 客户端主线程在面板打开期间只重绘发生变化的开关和滑条，拖动中的滑条显示本地预览。 */
    public static void refreshValues() {
        for (int i = 0; i < valueViews.size(); i++) valueViews.get(i).run();
    }

    private static void buildDeviceSections(Document doc, ControlGroupSet data) {
        List<AbstractGuiAction> actions = data.getGuiActions();
        if (actions == null) return;

        Element pulseSection = doc.getElementById("pulse-section");
        Element pulseSectionContent = doc.getElementById("pulse-section-content");
        Element toggleSection = doc.getElementById("toggle-section");
        Element toggleSectionContent = doc.getElementById("toggle-section-content");
        Element sliderSection = doc.getElementById("slider-section");
        Element sliderSectionContent = doc.getElementById("slider-section-content");

        Element sliderAxesRow = null;
        if (sliderSectionContent != null) {
            sliderAxesRow = doc.createElement("div");
            sliderAxesRow.setAttribute("class", "slider-axes-row");
            sliderSectionContent.append(sliderAxesRow);
        }

        for (int i = 0; i < actions.size(); i++) {
            AbstractGuiAction action = actions.get(i);
            String type = action.type().name().toLowerCase();
            switch (type) {
                case "pulse" -> {
                    if (pulseSectionContent != null) {
                        GuiPulseAction pulse = (GuiPulseAction) action;
                        buildPulseButton(doc, pulseSectionContent, pulse, i);
                    }
                }
                case "toggle" -> {
                    if (toggleSectionContent != null) {
                        GuiToggleAction toggle = (GuiToggleAction) action;
                        buildToggleSwitch(doc, toggleSectionContent, toggle, i);
                    }
                }
                case "slider" -> {
                    if (sliderAxesRow != null) {
                        GuiSliderAction slider = (GuiSliderAction) action;
                        buildVerticalSlider(doc, sliderAxesRow, slider, i);
                    }
                }
            }
        }

        // 标题 prepend 到外层容器，不入 col-content
        if (pulseSection != null) {
            Element title = doc.createElement("div");
            title.setAttribute("class", "device-section-title");
            title.innerText = "ACTIONS";
            pulseSection.prepend(title);
        }
        if (toggleSection != null) {
            Element title = doc.createElement("div");
            title.setAttribute("class", "device-section-title");
            title.innerText = "TOGGLES";
            toggleSection.prepend(title);
        }
        if (sliderSection != null) {
            Element title = doc.createElement("div");
            title.setAttribute("class", "device-section-title");
            title.innerText = "AXES";
            sliderSection.prepend(title);
        }
    }

    /**
     * 客户端主线程构建一次性事件按钮。
     *
     * @param doc 面板文档
     * @param container 按钮容器
     * @param action 事件动作
     * @param index 集合内索引
     */
    private static void buildPulseButton(Document doc, Element container, GuiPulseAction action, int index) {
        Element btn = doc.createElement("div");
        btn.setAttribute("class", "btn-pulse");
        btn.innerText = Component.translatable(action.label).getString();

        btn.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            btn.setAttribute("class", "btn-pulse active");
            LOGGER.debug("[DeviceControl] PULSE #{} '{}'", index, action.label);
            // 发送 PULSE 信号到服务端
            ControlDataAccessor.sendGuiAction(Minecraft.getInstance(), index, action);
        });
        btn.addEventListener("mouseup", e -> {
            btn.setAttribute("class", "btn-pulse");
        });
        // 鼠标移出按钮时也清除高亮
        btn.addEventListener("mousemove", e -> {
            // AUI 中 mousemove 持续触发，不做复杂判断
        });

        container.append(btn);
    }

    /**
     * 客户端主线程构建设备开关。<br>
     * 点击在 ON/OFF 间切换，通过内联 style 直接控制 knob 位置。
     * <p>
     * AUI 中修改父元素 class 不会自动触发子元素的 CSS 选择器重匹配，
     * 因此 knob 的 left/background 必须用内联 style 直接写入，不可依赖 CSS。
     * </p>
     *
     * @param doc 面板文档
     * @param container 开关容器
     * @param action 开关状态与投递目标
     * @param index 集合内索引
     */
    private static void buildToggleSwitch(Document doc, Element container, GuiToggleAction action, int index) {
        Element wrapper = doc.createElement("div");
        wrapper.setAttribute("class", "toggle-row");

        Element label = doc.createElement("span");
        label.setAttribute("class", "toggle-label");
        label.innerText = Component.translatable(action.label).getString();

        Element toggle = doc.createElement("div");
        toggle.setAttribute("class", "toggle-switch");
        Element knob = doc.createElement("div");
        knob.setAttribute("class", "knob");
        toggle.append(knob);
        Runnable refresh = () -> {
            boolean enabled = action.isActive();
            float value = enabled ? 1f : 0f;
            if (displayedValues[index] == value) return;
            displayedValues[index] = value;
            toggle.setAttribute("style", "background-color:" + (enabled ? "#4A8FD0" : "#0A1424") + ";");
            knob.setAttribute("style", enabled
                    ? "left:17px;background:#fff;"
                    : "left:3px;background:#ddd;");
        };
        valueViews.add(refresh);
        wrapper.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            action.flip();
            refresh.run();
            ControlDataAccessor.sendGuiAction(Minecraft.getInstance(), index, action);
        });

        wrapper.append(label);
        wrapper.append(toggle);
        container.append(wrapper);
    }

    /**
     * 客户端主线程构建纵向滑条。填充高度使用百分比，读数与网络包使用滑条实际单位。
     *
     * @param doc 面板文档
     * @param container 滑条容器
     * @param action 滑条量程与投递目标
     * @param index 集合内索引
     */
    private static void buildVerticalSlider(Document doc, Element container, GuiSliderAction action, int index) {
        Element axis = doc.createElement("div");
        axis.setAttribute("class", "slider-axis");

        Element labelEl = doc.createElement("div");
        labelEl.setAttribute("class", "slider-axis-label");
        labelEl.innerText = Component.translatable(action.label).getString();

        Element track = doc.createElement("div");
        track.setAttribute("class", "slider-track-v");

        Element fill = doc.createElement("div");
        fill.setAttribute("class", "slider-fill-v");
        track.append(fill);

        Element valEl = doc.createElement("div");
        valEl.setAttribute("class", "slider-value-v");
        valueViews.add(() -> {
            float value = action.getValue();
            if (dragSlider == action || displayedValues[index] == value) return;
            displayedValues[index] = value;
            showSliderValue(action, value, fill, valEl);
        });

        track.addEventListener("mousedown", e -> {
            if (!(e instanceof MouseEvent me) || me.button != 0) return;
            dragSlider = action;
            dragFill = fill;
            dragValue = valEl;
            dragStartY = me.clientY;
            dragStartValue = dragTarget = action.getValue();
            dragActionIndex = index;
        });

        axis.append(labelEl);
        axis.append(track);
        axis.append(valEl);
        container.append(axis);
    }

    /**
     * 客户端主线程更新滑条刻度及读数。
     *
     * @param slider 滑条量程
     * @param value 实际单位的显示值
     * @param fill 填充元素
     * @param label 读数元素
     */
    private static void showSliderValue(GuiSliderAction slider, float value, Element fill, Element label) {
        int percent = slider.max == slider.min ? 0 : Math.round((value - slider.min) / (slider.max - slider.min) * 100);
        fill.setAttribute("style", "height:" + percent + "%");
        label.innerText = String.valueOf(value);
    }

    /**
     * 客户端主线程将拖拽距离换算成实际单位，在松手前只预览。
     *
     * @param e 文档鼠标移动事件
     */
    private static void onVSliderMouseMove(com.sighs.apricityui.event.Event e) {
        if (dragSlider == null || !(e instanceof MouseEvent me)) return;
        double fraction = (dragStartY - me.clientY) / VSLIDER_TRACK_HEIGHT;
        dragTarget = dragSlider.clampValue((float) (dragStartValue + fraction * (dragSlider.max - dragSlider.min)));
        showSliderValue(dragSlider, dragTarget, dragFill, dragValue);
    }

    /**
     * 客户端主线程在左键松开时提交滑条实际目标。
     *
     * @param e 文档鼠标释放事件
     */
    private static void onVSliderMouseUp(com.sighs.apricityui.event.Event e) {
        if (dragSlider == null || !(e instanceof MouseEvent me) || me.button != 0) return;
        dragSlider.setValue(dragTarget);
        displayedValues[dragActionIndex] = dragSlider.getValue();
        ControlDataAccessor.sendGuiAction(Minecraft.getInstance(), dragActionIndex, dragSlider);
        dragSlider = null;
        dragFill = null;
        dragValue = null;
        dragActionIndex = -1;
    }

    /**
     * 客户端主线程在 Screen 关闭时重置状态。<br>
     * 清空拖拽状态和 body 事件注册标志，
     * 避免旧 Document 残留导致新 Document 中事件不触发或拖拽引用悬挂。
     */
    public static void reset() {
        bodyListenersRegistered = false;
        valueViews.clear();
        displayedValues = null;
        dragSlider = null;
        dragFill = null;
        dragValue = null;
        dragActionIndex = -1;
    }
}
