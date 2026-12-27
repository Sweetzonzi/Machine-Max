package io.github.sweetzonzi.machine_max.common.mech;

import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;

/** 缺少弹道上下文时，按单次外部伤害估算入射穿深。 */
public final class ExternalPenetration {
    private ExternalPenetration() {}

    /**
     * 主线程或物理线程从伤害类型标签选择穿甲比例。绕甲伤害取全穿甲，其他伤害取普通值。
     *
     * @param source 本次命中的伤害来源
     * @param damage 分配给当前目标的基础伤害，单位为生命值
     * @return 入射穿深（mm RHA），非正或非有限伤害返回零
     */
    public static float fromSource(DamageSource source, float damage) {
        return estimate(damage, source.is(DamageTypeTags.BYPASSES_ARMOR) ? 1f : 0f);
    }

    /**
     * 任意线程用完整伤害分别求普通与穿甲穿深，再按穿甲比例线性插值。
     * 两端均无硬上限，纯普通或纯穿甲命中只需求一项。
     *
     * @param damage 本次单颗或单次命中的完整基础伤害，单位为生命值
     * @param armorIgnore 穿甲比例，限制在 [0, 1]，非有限值按零处理
     * @return 入射穿深（mm RHA），非正或非有限伤害返回零
     */
    public static float estimate(float damage, float armorIgnore) {
        if (!(damage > 0f) || !Float.isFinite(damage)) return 0f;
        double ratio = Float.isFinite(armorIgnore) ? Math.clamp(armorIgnore, 0f, 1f) : 0.0;
        double normal = ratio < 1.0 ? 30.0 * Math.log1p(damage / 50.0) : 0.0;
        double piercing = ratio > 0.0 ? 2.5 * Math.pow(damage, 0.72) : 0.0;
        return (float) ((1.0 - ratio) * normal + ratio * piercing);
    }
}
