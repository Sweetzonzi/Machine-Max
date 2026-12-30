package io.github.sweetzonzi.machine_max.common.mech.part.data;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensionKey;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import net.minecraft.resources.ResourceLocation;

/**
 * 注册 Machine-Max 在 BallisticsFramework 协议管线中使用的自定义扩展 key。
 */
public final class MMDamageExtensions {
    /** 弹丸物理步冻结的直接命中几何。穿甲判定与履带吸收由伤害结算提供。 */
    public static final BFDamageExtensionKey<HitDecal.Contact> DECAL_CONTACT =
            BFDamageExtensions.register(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "decal_contact"),
                    HitDecal.Contact.class, () -> null);

    /** 命中的碰撞箱引用，SubPart 管线内据此获取 HitBox 属性。默认 null 表示无有效命中 */
    public static final BFDamageExtensionKey<HitBox> HIT_BOX =
            BFDamageExtensions.register(
                    ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "hit_box"),
                    HitBox.class, () -> null);

    /** 入射时按速度或常穿深余额得到的穿深（mm RHA），与稳定性折减分开保存 */
    public static final BFDamageExtensionKey<Float> ORIGINAL_PENETRATION =
            BFDamageExtensions.register(
                    ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "original_penetration"),
                    Float.class, () -> 0f);

    /** 伤害回调前冻结的出射穿深（mm RHA）。同一次命中的冲量、动能和续飞共享。 */
    public static final BFDamageExtensionKey<Float> RESIDUAL_PENETRATION =
            BFDamageExtensions.register(
                    ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "residual_penetration"),
                    Float.class, () -> 0f);

    /** 当前命中的物理厚度（mm），供稳定性判定中计算视厚度（LOS）使用 */
    public static final BFDamageExtensionKey<Float> HIT_PHYSICAL_THICKNESS =
            BFDamageExtensions.register(
                    ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "hit_physical_thickness"),
                    Float.class, () -> 0f);

    /** 单次接触损失的动能（J）；显式 0 表示无损失，缺省才允许按伤害量估算。 */
    public static final BFDamageExtensionKey<Double> IMPACT_ENERGY_LOSS =
            BFDamageExtensions.register(
                    ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "impact_energy_loss"),
                    Double.class, () -> 0.0);

    /**
     * 标记这是一次普通碰撞（撞地/撞块）伤害，而非弹道命中。
     *
     * <p>为 true 时穿甲管线跳过跳弹与穿深判定，直接按已分配的 baseDamage 走材料伤害修正；
     * 弹丸上下文不写该标记，继续执行弹道规则。默认 false。</p>
     */
    public static final BFDamageExtensionKey<Boolean> COLLISION_IMPACT =
            BFDamageExtensions.register(
                    ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "collision_impact"),
                    Boolean.class, () -> false);

    /**
     * 本次命中的板后崩落倍率 {@code k}（无量纲），缺省 1.0。
     *
     * <p>只有爆炸会写它：{@code warheads.spall_penetration_multiplier} 经聚合投递的上下文传到
     * 防御侧，参与产片资格与数量的相对穿深 {@code r = k × P_eff / A_eff}。它不影响正常穿甲、
     * 母弹续飞、传播、耐久伤害与冲量——非爆炸来源不写该键，读到缺省 1.0。</p>
     */
    public static final BFDamageExtensionKey<Float> SPALL_PENETRATION_MULTIPLIER =
            BFDamageExtensions.register(
                    ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "spall_penetration_multiplier"),
                    Float.class, () -> 1f);

}
