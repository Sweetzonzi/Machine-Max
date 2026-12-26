package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.client.gui.Font;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** 每段回放独立占用四个角。标注保持在选中的角落，引线端点跟随回放姿态。 */
final class ReplayLabels {
    static final int DURATION = 24;
    final Slot[] slots = {new Slot(true, true), new Slot(false, true),
            new Slot(true, false), new Slot(false, false)};
    private final Vector3f point = new Vector3f();
    /** 同帧位置不足时，优先保留击杀，其次为子系统瘫痪。 */
    enum Kind { HIT, DISABLE, KILL }

    /** 拥有独立寿命和显示名称的结果轨道。 */
    sealed interface Subject permits ReplayDamage, ReplayCrew {
        int tick();
        Kind kind();
        String name();
    }

    /** 一条战果提示的投影与排版，按帧复用。 */
    static final class Slot {
        final boolean left, top;
        Subject subject;
        Kind kind;
        boolean fresh;
        float x, y, age;
        String name, prefix, suffix, status;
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

        /** @return 锚点到本角落引线出口的估计距离 */
        private float distance(float x, float y) {
            float dx = x - ReplayRenderer.W * (left ? .25f : .75f);
            float dy = y - ReplayRenderer.H * (top ? .16f : .81f);
            return (float) Math.sqrt(dx * dx + dy * dy);
        }

        /** 渲染线程更新锚点。已显示的标注在目标移动或伤情变化时保持角落。 */
        private void assign(Subject subject, float x, float y, float age) {
            if (this.subject != subject) fresh = true;
            if (this.subject != subject || kind != subject.kind()) name = null;
            this.subject = subject;
            kind = subject.kind();
            this.x = x;
            this.y = y;
            this.age = age;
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
            if (slot.subject == null) continue;
            float age = scene.elapsed(time, slot.subject.tick());
            if (age < 0 || age >= DURATION || slot.subject instanceof ReplayCrew member && !member.visible(time)) {
                slot.subject = null;
                slot.fresh = false;
            }
        }
        for (var target : scene.targets.values()) {
            if (time <= target.revealTick) continue;
            for (var member : target.crew) {
                if (!member.visible(time)) continue;
                float age = scene.elapsed(time, member.tick());
                if (age < 0 || age >= DURATION) continue;
                member.pose.rotation.transform(member.model.center, point).add(member.pose.position).mulPosition(view);
                place(member, point.x, point.y, age);
            }
            for (var module : target.disabledModules) {
                float age = scene.elapsed(time, module.disabled);
                if (age < 0 || age >= DURATION) continue;
                module.pose.rotation.transform(module.center, point).add(module.pose.position).mulPosition(view);
                place(module, point.x, point.y, age);
            }
        }
        arrange();
    }

    /**
     * 渲染线程只对本帧首次出现的引线交换角落。两条线交叉时交换端点会缩短总长，
     * 四个位置最多 24 种排列，每次交换都严格缩短，已显示的标注保持原位。
     */
    void arrange() {
        boolean changed;
        do {
            changed = false;
            for (int i = 0; i < slots.length; i++) {
                Slot a = slots[i];
                if (!a.fresh) continue;
                for (int j = i + 1; j < slots.length; j++) {
                    Slot b = slots[j];
                    if (!b.fresh) continue;
                    if (a.distance(b.x, b.y) + b.distance(a.x, a.y) >= a.distance(a.x, a.y) + b.distance(b.x, b.y)) continue;
                    Subject first = a.subject;
                    float x = a.x, y = a.y, age = a.age;
                    a.assign(b.subject, b.x, b.y, b.age);
                    b.assign(first, x, y, age);
                    changed = true;
                }
            }
        } while (changed);
        for (var slot : slots) slot.fresh = false;
    }

    /**
     * 渲染线程保留同一目标已占用的角落，首次出现时选择靠近锚点的空位。
     * 满员时由较新的事件接替最早一条，同一时刻按结果优先级稳定取舍。
     *
     * @param subject 受击乘员或瘫痪子系统
     * @param x 画布横坐标
     * @param y 画布纵坐标
     * @param age 从结果生效时刻起实际播放的 tick 数
     */
    void place(Subject subject, float x, float y, float age) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) return;
        Slot best = null, oldest = null;
        float score = Float.POSITIVE_INFINITY;
        for (var slot : slots) {
            if (slot.subject == subject) {
                best = slot;
                break;
            }
            if (slot.subject != null) {
                if (oldest == null || priority(slot.subject, oldest.subject) < 0) oldest = slot;
                continue;
            }
            float distance = slot.distance(x, y);
            if (best == null || distance < score) {
                best = slot;
                score = distance;
            }
        }
        if (best == null) {
            if (priority(subject, oldest.subject) <= 0) return;
            best = oldest;
        }
        best.assign(subject, x, y, age);
    }

    /** 同一时刻、同级别的结果保持采集顺序。 */
    private static int priority(Subject a, Subject b) {
        int order = Integer.compare(a.tick(), b.tick());
        return order == 0 ? a.kind().compareTo(b.kind()) : order;
    }

    /**
     * 渲染线程按同一行的两个标注分配宽度，短名称让出空白，左右底板间隔至少四个单位。
     *
     * @param font 游戏字体
     * @return 本帧是否有可见标注
     */
    boolean layout(Font font) {
        boolean visible = false;
        for (Slot slot : slots) {
            slot.desired = 0;
            if (slot.subject == null) continue;
            visible = true;
            if (slot.name == null) {
                slot.name = slot.subject.name();
                slot.status = (switch (slot.kind) {
                    case HIT -> MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_HIT;
                    case DISABLE -> MMLanguageRegistry.GUI_REWARD_DISABLE;
                    case KILL -> MMLanguageRegistry.GUI_REWARD_KILL;
                }).translated().getString();
            }
            slot.desired = font.width(slot.name) + 11 + font.width(slot.status);
        }
        int rowWidth = ReplayRenderer.W - 14;
        for (int i = 0; i < slots.length; i++) {
            if (slots[i].subject == null) continue;
            int other = slots[i ^ 1].desired;
            slots[i].layout(font, rowWidth - Math.min(rowWidth / 2, other), font.width(slots[i].status));
        }
        return visible;
    }
}
