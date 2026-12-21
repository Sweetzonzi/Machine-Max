package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.Optional;

/**
 * 资源加载线程合并后的单轴驱动参数。平动按米、牛顿计，转动按度、牛米计。
 * 伺服、弹簧和宿主提供的前馈各自出力，两个上限分别约束伺服和前馈。
 */
public record JointDriverAxisAttr(float maxForce, float maxSpeed, boolean spring,
                                  Optional<Float> stiffness, Optional<Float> damping, float maxFeedforward) {
    /** 加载时保留缺省和显式 false、0 的区别。默认组和单轴声明都允许只填写部分参数。 */
    record Fields(Optional<Float> maxForce, Optional<Float> maxSpeed, Optional<Boolean> spring,
                  Optional<Float> stiffness, Optional<Float> damping, Optional<Float> maxFeedforward) {
        private static final Codec<Float> POSITIVE = Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE);
        private static final Codec<Float> NON_NEGATIVE = Codec.floatRange(0f, Float.MAX_VALUE);
        static final Fields EMPTY = new Fields(Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty());
        static final Codec<Fields> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                POSITIVE.optionalFieldOf("max_force").forGetter(Fields::maxForce),
                POSITIVE.optionalFieldOf("max_speed").forGetter(Fields::maxSpeed),
                Codec.BOOL.optionalFieldOf("spring").forGetter(Fields::spring),
                POSITIVE.optionalFieldOf("stiffness").forGetter(Fields::stiffness),
                NON_NEGATIVE.optionalFieldOf("damping").forGetter(Fields::damping),
                NON_NEGATIVE.optionalFieldOf("max_feedforward").forGetter(Fields::maxFeedforward)
        ).apply(instance, Fields::new));

        /**
         * 资源加载线程逐字段继承，再检查实际接管的驱动方式。单轴显式关闭弹簧时跳过组内弹簧系数。
         *
         * @param defaults 同类轴默认参数
         * @return 可直接执行的参数，或伺服缺项、没有动画驱动方式的诊断
         */
        DataResult<JointDriverAxisAttr> resolve(Fields defaults) {
            float force = maxForce.or(() -> defaults.maxForce).orElse(0f);
            float speed = maxSpeed.or(() -> defaults.maxSpeed).orElse(0f);
            if ((force == 0) != (speed == 0)) {
                return DataResult.error(() -> "max_force and max_speed must be specified together");
            }
            boolean inheritSpring = spring.orElse(true);
            var axis = new JointDriverAxisAttr(force, speed, spring.or(() -> defaults.spring).orElse(false),
                    inheritSpring ? stiffness.or(() -> defaults.stiffness) : stiffness,
                    inheritSpring ? damping.or(() -> defaults.damping) : damping,
                    maxFeedforward.or(() -> defaults.maxFeedforward).orElse(0f));
            if (!axis.spring && force == 0) return DataResult.error(() -> "Missing servo or spring drive");
            return DataResult.success(axis);
        }
    }

    public static final Codec<JointDriverAxisAttr> CODEC =
            Fields.CODEC.comapFlatMap(fields -> fields.resolve(Fields.EMPTY), JointDriverAxisAttr::fields);

    /**
     * 资源保存线程将生效参数写成独立轴，关闭的伺服和前馈省略。
     *
     * @return 无需继承即可解码的轴声明
     */
    Fields fields() {
        return new Fields(maxForce == 0 ? Optional.empty() : Optional.of(maxForce),
                maxSpeed == 0 ? Optional.empty() : Optional.of(maxSpeed),
                spring ? Optional.of(true) : Optional.empty(), stiffness, damping,
                maxFeedforward == 0 ? Optional.empty() : Optional.of(maxFeedforward));
    }

    /**
     * 资源加载线程构建未启用前馈的驱动轴。
     *
     * @param maxForce 伺服力或力矩上限（N 或 N·m），零表示关闭
     * @param maxSpeed 伺服速度上限（m/s 或 °/s），与伺服上限同时为零或同时为正
     * @param spring 弹簧平衡点是否跟随目标
     * @param stiffness 动画刚度，缺省沿用连接点预设
     * @param damping 动画阻尼，缺省沿用连接点预设
     */
    public JointDriverAxisAttr(float maxForce, float maxSpeed, boolean spring,
                               Optional<Float> stiffness, Optional<Float> damping) {
        this(maxForce, maxSpeed, spring, stiffness, damping, 0f);
    }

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

    /**
     * 资源加载线程校验前馈上限，显式弹簧系数启用动画平衡点驱动。
     *
     * @param maxForce 伺服上限（N 或 N·m），零关闭
     * @param maxSpeed 伺服速度上限（m/s 或 °/s），关闭时为零
     * @param spring 平衡点是否跟随目标
     * @param stiffness 正刚度（N/m 或 N·m/°），缺省沿用连接点
     * @param damping 非负阻尼（N·s/m 或 N·m·s/°），缺省沿用连接点
     * @param maxFeedforward 宿主可施加的前馈绝对值上限（N 或 N·m），零关闭
     */
    public JointDriverAxisAttr {
        if (!Float.isFinite(maxFeedforward) || maxFeedforward < 0f) {
            throw new IllegalArgumentException("max_feedforward must be finite and non-negative");
        }
        spring |= stiffness.isPresent() || damping.isPresent();
    }
}
