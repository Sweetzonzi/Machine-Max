package io.github.sweetzonzi.machine_max.common.mech.part.damage;

import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.util.NonFiniteDiagnostics;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.phys.Vec3;

/** 服务端命中光的强度标定，不改变伤害与弹道。 */
final class ImpactFlash {
    private static final double HALF_BRIGHTNESS_JOULES = 2000.0;
    private static final double HALF_BRIGHTNESS_DAMAGE = 20.0;
    private static final double DAMAGE_ONLY_LIMIT = 0.35;

    /**
     * 用本次接触耗能或原始伤害估算无量纲亮度，取值 [0, 1]。
     *
     * @param ctx 已落到命中箱的伤害上下文；缺少几何或属于范围爆炸时不发光
     * @return 命中亮度，0 表示没有命中光
     */
    static float strength(BFDamageContext ctx) {
        var extensions = ctx.extensions();
        if (ctx.source().is(DamageTypeTags.IS_EXPLOSION)
                || extensions.contains(MMDamageExtensions.SPALL_PENETRATION_MULTIPLIER)
                || Boolean.TRUE.equals(extensions.get(MMDamageExtensions.COLLISION_IMPACT))
                || !NonFiniteDiagnostics.finite(ctx.hitPoint())
                || (Vec3.ZERO.equals(ctx.hitPoint()) && Vec3.ZERO.equals(ctx.hitVelocity()))) {
            return 0f;
        }
        return strength(extensions.contains(MMDamageExtensions.IMPACT_ENERGY_LOSS)
                ? extensions.get(MMDamageExtensions.IMPACT_ENERGY_LOSS) : null, ctx.baseDamage());
    }

    /**
     * 将两种不同量纲的命中输入映射到同一个表现区间。
     *
     * @param energyLoss 单次接触耗能（J）；null 才允许使用伤害回退
     * @param baseDamage 装甲减伤前的伤害值（游戏单位）
     * @return 归一化亮度；不合规的输入不发光
     */
    static float strength(Double energyLoss, float baseDamage) {
        double amount = energyLoss == null ? baseDamage : energyLoss;
        if (!Double.isFinite(amount) || amount <= 0.0) return 0f;
        double half = energyLoss == null ? HALF_BRIGHTNESS_DAMAGE : HALF_BRIGHTNESS_JOULES;
        double limit = energyLoss == null ? DAMAGE_ONLY_LIMIT : 1.0;
        return (float) (limit * (amount / (amount + half)));
    }
}
