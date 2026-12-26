package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import io.github.sweetzonzi.machine_max.client.render.gui.hud.SubsystemDurabilityColors;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.locale.Language;
import org.joml.Vector3f;

/**
 * 客户端单线程的子系统显色轨道。一组命中箱可共用同一轨道。
 * 保存已确认的损伤颜色和瘫痪标注所需的名称键、刚体轨道与局部中心，不持有游戏对象。
 */
final class ReplayDamage implements ReplayLabels.Subject {
    static final int HEALTHY = SubsystemDurabilityColors.withAlpha(SubsystemDurabilityColors.colorFor(1, 1), 0x99);
    static final int DESTROYED = SubsystemDurabilityColors.withAlpha(SubsystemDurabilityColors.colorFor(0, 1), 0xe6);
    private int[] colors;
    private int first = Integer.MAX_VALUE;
    private int last = Integer.MIN_VALUE;
    int damaged = Integer.MAX_VALUE;
    int disabled = Integer.MAX_VALUE;
    final String nameKey;
    final Vector3f center = new Vector3f();
    ReplayTrack pose;

    /**
     * 客户端主线程在目标解体前保存模块的本地化键。
     *
     * @param nameKey 与战果横幅一致的子系统名称键
     */
    ReplayDamage(String nameKey) {
        this.nameKey = nameKey;
    }

    @Override public int tick() { return disabled; }
    @Override public ReplayLabels.Kind kind() { return ReplayLabels.Kind.DISABLE; }

    @Override
    public String name() {
        return Language.getInstance().getOrDefault(nameKey, MMLanguageRegistry.GUI_REWARD_SCOPE_SUBSYSTEM.translated().getString());
    }

    /**
     * 客户端主线程取命中箱在宿主刚体上的包围盒中心。多命中箱的模块优先使用导致瘫痪的那一个。
     *
     * @param pose 承载几何的刚体轨道
     * @param vertices 已烘焙的局部坐标
     */
    void locate(ReplayTrack pose, float[] vertices) {
        this.pose = pose;
        var max = new Vector3f(Float.NEGATIVE_INFINITY);
        center.set(Float.POSITIVE_INFINITY);
        for (int i = 0; i < vertices.length; i += 3) {
            center.x = Math.min(center.x, vertices[i]);
            center.y = Math.min(center.y, vertices[i + 1]);
            center.z = Math.min(center.z, vertices[i + 2]);
            max.x = Math.max(max.x, vertices[i]);
            max.y = Math.max(max.y, vertices[i + 1]);
            max.z = Math.max(max.z, vertices[i + 2]);
        }
        center.add(max).mul(.5f);
    }

    /**
     * 客户端 tick 末采样有受损标记的子系统。同步缺帧时保持末次色值。
     *
     * @param tick 当前采样时刻
     * @param durability 当前同步耐久
     * @param max 耐久上限
     */
    void sample(int tick, float durability, float max) {
        if (tick < damaged || tick >= disabled || max <= 0 || !Float.isFinite(durability)) return;
        if (colors == null) colors = new int[ReplayTrack.SIZE];
        if (last == Integer.MIN_VALUE) first = tick;
        int mask = ReplayTrack.SIZE - 1;
        for (int t = Math.max(first, Math.max(last + 1, tick - mask)); t < tick; t++) {
            colors[t & mask] = colors[last & mask];
        }
        colors[tick & mask] = SubsystemDurabilityColors.withAlpha(
                SubsystemDurabilityColors.colorFor(durability, max), 0xe6);
        first = Math.max(first, tick - mask);
        last = tick;
    }

    /**
     * 渲染线程按播放时间读取损伤色，首击片头保持健康轮廓。
     *
     * @param time 播放时刻
     * @return ARGB 色值
     */
    int color(float time) {
        if (time >= disabled) return DESTROYED;
        if (colors == null || time < first) return HEALTHY;
        return colors[Math.min((int) time, last) & (ReplayTrack.SIZE - 1)];
    }
}
