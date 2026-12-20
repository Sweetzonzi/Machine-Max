package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.client.gui.Font;
import net.minecraft.locale.Language;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** 每段回放独立占用四个角。标注保持在选中的角落，引线端点跟随回放姿态。 */
final class ReplayLabels {
    static final int DURATION = 24;
    final Slot[] slots = {new Slot(true, true), new Slot(false, true),
            new Slot(true, false), new Slot(false, false)};
    private final Vector3f point = new Vector3f();
    String status;

    /** 一条瘫痪提示的投影与排版，按帧复用。 */
    static final class Slot {
        final boolean left, top;
        ReplayDamage module;
        float x, y, age;
        String name, prefix, suffix;
        int desired, leftX, topY, width, height, statusX;

        /**
         * 客户端主线程创建角落对应的文字位置。
         *
         * @param left 靠左边缘
         * @param top 靠上边缘
         */
        Slot(boolean left, boolean top) {
            this.left = left;
            this.top = top;
        }

        /**
         * 渲染线程给状态预留位置。单行放不下时把名称前半段放在首行，
         * 「弹药架」「自动装弹机」等后缀与状态放在一起。
         *
         * @param font 当前语言使用的字体
         * @param available 当前标签的最大宽度
         * @param statusWidth 状态文字宽度
         */
        void layout(Font font, int available, int statusWidth) {
            prefix = "";
            suffix = name;
            if (desired > available) {
                int tailWidth = Math.min(available - 11 - statusWidth, (font.width(name) + 1) / 2);
                String tail = font.plainSubstrByWidth(name, Math.max(0, tailWidth), true);
                prefix = name.substring(0, name.length() - tail.length()).stripTrailing();
                suffix = tail.stripLeading();
                if (font.width(prefix) > available - 8) {
                    prefix = font.plainSubstrByWidth(prefix, available - 8 - font.width("…")) + "…";
                }
            }
            width = Math.max(font.width(prefix) + 8, font.width(suffix) + statusWidth + 11);
            height = prefix.isEmpty() ? 13 : 23;
            leftX = left ? 5 : ReplayRenderer.W - 5 - width;
            topY = top ? 5 : ReplayRenderer.H - 8 - height;
            statusX = leftX + width - 4 - statusWidth;
        }

        /** @return 渲染时使用的透明度，末五个实际 tick 淡出 */
        float opacity() {
            return Math.clamp((DURATION - age) / 5f, 0f, 1f);
        }
    }

    /**
     * 渲染线程在相机和全部刚体姿态采样后投影。仅已展开的目标能提供标注。
     *
     * @param scene 前景组
     * @param time 当前播放游标
     * @param view 场景到离屏画布的投影
     */
    void update(ReplayScene scene, float time, Matrix4f view) {
        for (var slot : slots) {
            if (slot.module == null) continue;
            float age = scene.elapsed(time, slot.module.disabled);
            if (age < 0 || age >= DURATION) slot.module = null;
        }
        for (var target : scene.targets.values()) {
            if (time <= target.revealTick) continue;
            for (var module : target.disabledModules) {
                float age = scene.elapsed(time, module.disabled);
                if (age < 0 || age >= DURATION) continue;
                module.pose.rotation.transform(module.center, point).add(module.pose.position).mulPosition(view);
                place(module, point.x, point.y, age);
            }
        }
    }

    /**
     * 渲染线程保留同一模块已占用的角落，首次出现时选择靠近锚点的空位。
     * 满员时由较新的事件接替最早一条，同一时刻按采集顺序稳定取舍。
     *
     * @param module 独立子系统轨道
     * @param x 画布横坐标
     * @param y 画布纵坐标
     * @param age 从瘫痪时刻起实际播放的 tick 数
     */
    void place(ReplayDamage module, float x, float y, float age) {
        Slot best = null, oldest = null;
        float score = Float.POSITIVE_INFINITY;
        for (var slot : slots) {
            if (slot.module == module) {
                best = slot;
                break;
            }
            if (slot.module != null) {
                if (oldest == null || slot.module.disabled < oldest.module.disabled) oldest = slot;
                continue;
            }
            float dx = x - ReplayRenderer.W * (slot.left ? .25f : .75f);
            float dy = y - ReplayRenderer.H * (slot.top ? .1f : .9f);
            float distance = dx * dx + dy * dy;
            if (distance < score) {
                best = slot;
                score = distance;
            }
        }
        if (best == null) {
            if (module.disabled <= oldest.module.disabled) return;
            best = oldest;
        }
        if (best.module != module) best.name = null;
        best.module = module;
        best.x = x;
        best.y = y;
        best.age = age;
    }

    /**
     * 渲染线程按同一行的两个模块分配宽度，短名称让出空白，左右底板间隔至少四个单位。
     *
     * @param font 游戏字体
     */
    void layout(Font font) {
        int statusWidth = 0;
        status = null;
        for (Slot slot : slots) {
            slot.desired = 0;
            if (slot.module == null) continue;
            if (status == null) {
                status = MMLanguageRegistry.GUI_REWARD_DISABLE.translated().getString();
                statusWidth = font.width(status);
            }
            if (slot.name == null) {
                slot.name = Language.getInstance().getOrDefault(slot.module.nameKey,
                        MMLanguageRegistry.GUI_REWARD_SCOPE_SUBSYSTEM.translated().getString());
            }
            slot.desired = font.width(slot.name) + 11 + statusWidth;
        }
        int rowWidth = ReplayRenderer.W - 14;
        for (int i = 0; i < slots.length; i++) {
            if (slots[i].module == null) continue;
            int other = slots[i ^ 1].desired;
            slots[i].layout(font, rowWidth - Math.min(rowWidth / 2, other), statusWidth);
        }
    }
}
