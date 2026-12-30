package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

import java.util.List;
import java.util.TreeMap;

@Getter
public class MotorbikeControllerSubsystemStaticAttr extends CarControllerSubsystemStaticAttr {
    public final float maxAngle; // 倾斜角超过此角度视作失去平衡，不再修正姿态
    public final float parkingAngle; // 停车时的目标倾斜角度
    public final float correctionForceMultiplier; // 修正力倍率，用于整体缩放摩托车控制系统的平衡调节力

    public static final MapCodec<MotorbikeControllerSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            Codec.FLOAT.optionalFieldOf("min_steering_radius", 5.0f).forGetter(MotorbikeControllerSubsystemStaticAttr::getMinSteeringRadius),
            CarControllerSubsystemStaticAttr.STEERING_RADIUS_CODEC.optionalFieldOf("lateral_acceleration", CarControllerSubsystemStaticAttr.createDefaultLateralAccelerationMap()).forGetter(MotorbikeControllerSubsystemStaticAttr::getLateralAccelerationMap),
            CarControllerSubsystemStaticAttr.STEERING_RADIUS_CODEC.optionalFieldOf("max_drift_angular_velocity", CarControllerSubsystemStaticAttr.createDefaultMaxDriftAngularVelocityMap()).forGetter(MotorbikeControllerSubsystemStaticAttr::getMaxDriftAngularVelocityMap),
            Codec.BOOL.optionalFieldOf("manual_gear_shift", false).forGetter(MotorbikeControllerSubsystemStaticAttr::isManualGearShift),
            Codec.BOOL.optionalFieldOf("auto_hand_brake", true).forGetter(MotorbikeControllerSubsystemStaticAttr::isAutoHandBrake),
            Codec.STRING.listOf().optionalFieldOf("control_inputs", List.of("crew_driver_move", "crew_driver_regular", "crew_commander_move", "crew_commander_regular")).forGetter(MotorbikeControllerSubsystemStaticAttr::getControlInputKeys),
            Codec.FLOAT.optionalFieldOf("max_angle", 30f).forGetter(MotorbikeControllerSubsystemStaticAttr::getMaxAngle),
            Codec.FLOAT.optionalFieldOf("parking_angle", 5f).forGetter(MotorbikeControllerSubsystemStaticAttr::getParkingAngle),
            Codec.FLOAT.optionalFieldOf("correction_force_multiplier", 1.0f).forGetter(MotorbikeControllerSubsystemStaticAttr::getCorrectionForceMultiplier),
            HandBrakeSoundAttr.CODEC.optionalFieldOf("sounds", HandBrakeSoundAttr.DEFAULT).forGetter(MotorbikeControllerSubsystemStaticAttr::getSounds)
    ).apply(instance, MotorbikeControllerSubsystemStaticAttr::new));

    /**
     * 构造摩托车控制器静态属性。
     * <p>继承车辆的基本转向及驾驶配置，但不启用汽车漂移辅助和转向辅助力；摩托车使用独立的平衡调节参数。</p>
     * <p>本方法仅保存静态配置，不访问物理世界。</p>
     *
     * @param basicAttr 子系统的通用静态属性
     * @param particleAttr 通用粒子配置
     * @param minSteeringRadius 最小转向半径（m）
     * @param lateralAccelerationMap 车速（km/h）到期望侧向加速度（m/s²）的映射
     * @param maxDriftAngularVelocityMap 车速（km/h）到最大漂移角速度（°/s）的映射
     * @param manualGearShift 是否默认采用手动换挡
     * @param autoHandBrake 是否默认启用自动手刹
     * @param controlInputKeys 支持接收的驾驶控制输入键列表
     * @param maxAngle 允许平衡调节的最大倾斜角（度）
     * @param parkingAngle 停车时的目标倾斜角（度）
     * @param correctionForceMultiplier 摩托车平衡调节力的无量纲倍率
     * @param sounds 子系统通用音效与手刹音效配置
     */
    public MotorbikeControllerSubsystemStaticAttr(
            BasicSubsystemStaticAttr.BasicAttr basicAttr,
            BasicParticleAttr particleAttr,
            float minSteeringRadius,
            TreeMap<Float, Float> lateralAccelerationMap,
            TreeMap<Float, Float> maxDriftAngularVelocityMap,
            boolean manualGearShift,
            boolean autoHandBrake,
            List<String> controlInputKeys,
            float maxAngle,
            float parkingAngle,
            float correctionForceMultiplier,
            HandBrakeSoundAttr sounds
    ) {
        super(basicAttr, particleAttr,
                minSteeringRadius,
                lateralAccelerationMap,
                maxDriftAngularVelocityMap,
                manualGearShift,
                autoHandBrake,
                false,   // 摩托车不启用汽车漂移辅助
                0f,      // 前外轮额外制动增益
                0f,      // 后内轮额外制动增益
                0f,      // 汽车转向辅助倍率
                0f,      // 防倾杆刚度倍率
                0f,      // 防倾杆阻尼倍率
                controlInputKeys,
                sounds);
        this.maxAngle = maxAngle;
        this.parkingAngle = parkingAngle;
        this.correctionForceMultiplier = correctionForceMultiplier;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

}
