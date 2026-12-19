package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.Optional;

/**
 * 资源加载线程解码单轴驱动。电机参数成对给出，弹簧参数缺省时沿用连接点预设。
 * 平动按米、牛顿计，转动按度、牛米计。电机上限仅约束伺服输出。
 */
public record JointDriverAxisAttr(float maxForce, float maxSpeed, boolean spring,
                                  Optional<Float> stiffness, Optional<Float> damping) {
    private static final Codec<Float> POSITIVE = Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE);
    public static final Codec<JointDriverAxisAttr> CODEC = RecordCodecBuilder.<JointDriverAxisAttr>create(instance -> instance.group(
            POSITIVE.optionalFieldOf("max_force", 0f).forGetter(JointDriverAxisAttr::maxForce),
            POSITIVE.optionalFieldOf("max_speed", 0f).forGetter(JointDriverAxisAttr::maxSpeed),
            Codec.BOOL.optionalFieldOf("spring", false).forGetter(JointDriverAxisAttr::spring),
            POSITIVE.optionalFieldOf("stiffness").forGetter(JointDriverAxisAttr::stiffness),
            Codec.floatRange(0f, Float.MAX_VALUE).optionalFieldOf("damping").forGetter(JointDriverAxisAttr::damping)
    ).apply(instance, JointDriverAxisAttr::new)).validate(axis -> {
        if ((axis.maxForce == 0) != (axis.maxSpeed == 0)) {
            return DataResult.error(() -> "max_force and max_speed must be specified together");
        }
        if (!axis.spring && axis.maxForce == 0) return DataResult.error(() -> "Missing servo or spring drive");
        return DataResult.success(axis);
    });

    /**
     * 资源加载线程构建纯伺服轴。
     *
     * @param maxForce 正的最大力（N）或力矩（N·m）
     * @param maxSpeed 正的最大速度（m/s 或 °/s）
     */
    public JointDriverAxisAttr(float maxForce, float maxSpeed) {
        this(maxForce, maxSpeed, false, Optional.empty(), Optional.empty());
        if (!Float.isFinite(maxForce) || !Float.isFinite(maxSpeed) || maxForce <= 0 || maxSpeed <= 0) {
            throw new IllegalArgumentException("max_force and max_speed must be finite and positive");
        }
    }

    /** 资源加载线程将显式弹簧系数归入动画平衡点驱动。 */
    public JointDriverAxisAttr {
        spring |= stiffness.isPresent() || damping.isPresent();
    }
}
