package io.github.sweetzonzi.machine_max.common.entity;

import io.github.sweetzonzi.machine_max.util.mechanic.MassUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * 实体物理属性与冲量响应的公开契约接口。
 *
 * <p>自定义实体可直接实现本接口；原版实体（如 {@code Player}）可由下游模组通过 Mixin 实现。
 * 未实现本接口的实体统一由 {@link MassUtil} 按包围盒体积估算质量，并沿用原版击退语义。</p>
 */
public interface IPhysicalEntity {
    /**
     * 返回实体参与碰撞与冲量计算的有效质量（kg）。
     *
     * <p><b>线程契约</b>：物理线程（如 {@code CollisionHandler}）与主线程（如 {@code KnockbackUtil}）
     * 均可并发读取本方法，实现必须线程安全、无副作用且不阻塞。返回值经 {@link MassUtil#getEntityMass(Entity)}
     * 兜底校验为有限正数（下界 {@link MassUtil#MIN_ENTITY_MASS}）。</p>
     *
     * @return 实体质量（kg）
     */
    default double getPhysicalMass() {
        return this instanceof Entity entity ? MassUtil.estimateMassFromBounds(entity) : 0.0;
    }

    /**
     * 返回实体乘坐载具座椅时附加到座椅宿主上的额外质量（kg）。
     *
     * <p>允许显式返回 {@code 0.0}：当乘员自身作为独立刚体通过约束耦合到座椅并由物理求解器
     * 承担反作用力时，可返回 {@code 0.0} 以避免质量双计，同时保持 {@link #getPhysicalMass()}
     * 返回真实质量供碰撞与冲量结算使用。返回值经 {@link MassUtil#getSeatExtraMass(Entity)}
     * 校验为有限非负数；若返回负数或非有限值则回退到 {@link MassUtil#getEntityMass(Entity)}。</p>
     *
     * @return 座椅额外质量（kg）
     */
    default double getSeatExtraMass() {
        return getPhysicalMass();
    }

    /**
     * 在主线程拦截一次外部物理冲量请求。
     *
     * <p>由 {@code KnockbackUtil#applyImpulse} 在校验 {@code impulse} 为有限正数且将方向归一化后调用。
     * 返回 {@code true} 表示实体已自行接管冲量处理（或刻意忽略），跳过原版 {@code deltaMovement}
     * 改写；返回 {@code false} 则继续走默认质量与抗性折算。</p>
     *
     * @param impulse   冲量大小（N·s），保证有限且 {@code > 0}
     * @param direction 施加方向，已归一化为单位向量
     * @return 是否已接管并跳过默认 {@code deltaMovement} 修改
     */
    default boolean handlePhysicalImpulse(double impulse, Vec3 direction) {
        return false;
    }
}
