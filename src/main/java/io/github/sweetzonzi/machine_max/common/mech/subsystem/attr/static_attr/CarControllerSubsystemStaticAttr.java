package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.FmodSoundAttr;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

@Getter
public class CarControllerSubsystemStaticAttr extends BasicSubsystemStaticAttr {

    /** 手刹拉起和释放共用的 FMOD 单次操作事件。 */
    public record HandBrakeFmodSoundAttr(ResourceLocation bank, String handbrake) {
        public static final Codec<HandBrakeFmodSoundAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.fieldOf("bank").forGetter(HandBrakeFmodSoundAttr::bank),
                FmodSoundAttr.EVENT_PATH_CODEC.fieldOf("handbrake").forGetter(HandBrakeFmodSoundAttr::handbrake)
        ).apply(instance, HandBrakeFmodSoundAttr::new));
    }
    
    public record HandBrakeSoundAttr(
            BasicSoundAttr basicSounds,
            SoundEvent handBrakeOn,
            SoundEvent handBrakeOff,
            Optional<HandBrakeFmodSoundAttr> fmod
    ) {
        public static final HandBrakeSoundAttr DEFAULT = new HandBrakeSoundAttr(
                BasicSoundAttr.DEFAULT,
                SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subsystem.car_controller.handbrake_on"), 16),
                SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subsystem.car_controller.handbrake_off"), 16),
                Optional.empty()
        );
        
        public static final Codec<HandBrakeSoundAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BasicSoundAttr.basicSounds(HandBrakeSoundAttr::basicSounds),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("handbrake_on", DEFAULT.handBrakeOn).forGetter(HandBrakeSoundAttr::handBrakeOn),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("handbrake_off", DEFAULT.handBrakeOff).forGetter(HandBrakeSoundAttr::handBrakeOff),
                HandBrakeFmodSoundAttr.CODEC.optionalFieldOf("fmod").forGetter(HandBrakeSoundAttr::fmod)
        ).apply(instance, HandBrakeSoundAttr::new));
    }
    public final float minSteeringRadius;
    public final TreeMap<Float, Float> lateralAccelerationMap;
    public final TreeMap<Float, Float> maxDriftAngularVelocityMap;
    public final boolean manualGearShift;
    public final boolean autoHandBrake;
    public final boolean driftAssist;
    /** 漂移时前外轮额外制动增益（0~1），抑制spin-out并增强前轴抓地，默认0.3 */
    public final float driftFrontOuterBrakeGain;
    /** 漂移时后内轮额外制动增益（0~1），辅助车尾甩入弯心，默认0.1 */
    public final float driftRearInnerBrakeGain;
    public static final float DEFAULT_ANTI_ROLL_STIFFNESS_RATIO = 0.2f;
    public static final float DEFAULT_ANTI_ROLL_DAMPING_RATIO = 0.0f;

    /**
     * 汽车转向辅助倍率，无量纲。
     * <p>0 表示关闭，1 表示车控附着刚体自身的理论向心力，允许大于 1 的有限值；
     * 摩托车的静态属性使用 0，不参与此辅助。</p>
     */
    public final float steeringAssistMultiplier;
    /**
     * 防倾杆刚度倍率，无量纲。
     * <p>相对于同轴左右主悬挂 Y 轴较小刚度的比例；0 表示关闭，默认 0.2。</p>
     */
    public final float antiRollStiffnessRatio;
    /**
     * 防倾杆差动阻尼倍率，无量纲。
     * <p>相对于同轴左右主悬挂 Y 轴较小阻尼的比例；0 表示关闭，默认 0。</p>
     */
    public final float antiRollDampingRatio;
    public final List<String> controlInputKeys;
    public final HandBrakeSoundAttr sounds;//音效配置

    public static final Codec<TreeMap<Float, Float>> STEERING_RADIUS_CODEC =
            Codec.either(Codec.FLOAT, Codec.unboundedMap(Codec.STRING, Codec.FLOAT))
                    .xmap(
                            either -> either.map(
                                    // 单值 -> TreeMap 包含 {0.0 -> value}
                                    value -> {
                                        TreeMap<Float, Float> map = new TreeMap<>();
                                        map.put(0.0f, value);
                                        return map;
                                    },
                                    // Map<String, Float> -> TreeMap<Float, Float>（按键转换为Float并排序）
                                    stringMap -> {
                                        TreeMap<Float, Float> floatMap = new TreeMap<>();
                                        for (Map.Entry<String, Float> entry : stringMap.entrySet()) {
                                            try {
                                                float key = Float.parseFloat(entry.getKey());
                                                floatMap.put(key, entry.getValue());
                                            } catch (NumberFormatException ignore) {
                                                // 忽略无法解析为浮点数的键
                                            }
                                        }
                                        return floatMap;
                                    }
                            ),
                            treeMap -> {
                                // 编码时：若只有键 0.0，则压缩为单值；否则编码为 Map<String, Float>
                                if (treeMap.size() == 1 && treeMap.containsKey(0.0f)) {
                                    return Either.left(treeMap.get(0.0f));
                                } else {
                                    Map<String, Float> stringMap = new java.util.HashMap<>();
                                    for (Map.Entry<Float, Float> entry : treeMap.entrySet()) {
                                        stringMap.put(entry.getKey().toString(), entry.getValue());
                                    }
                                    return Either.right(stringMap);
                                }
                            }
                    );

    private static final Codec<Float> STEERING_ASSIST_MULTIPLIER = nonNegativeFiniteFloat("steering_assist_multiplier");
    private static final Codec<Float> ANTI_ROLL_STIFFNESS_RATIO = nonNegativeFiniteFloat("anti_roll_stiffness_ratio");
    private static final Codec<Float> ANTI_ROLL_DAMPING_RATIO = nonNegativeFiniteFloat("anti_roll_damping_ratio");

    private static Codec<Float> nonNegativeFiniteFloat(String fieldName) {
        return Codec.FLOAT.validate(value ->
                Float.isFinite(value) && value >= 0f ? DataResult.success(value)
                        : DataResult.error(() -> fieldName + " must be finite and non-negative"));
    }

    public static final MapCodec<CarControllerSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            Codec.FLOAT.optionalFieldOf("min_steering_radius", 5.0f).forGetter(CarControllerSubsystemStaticAttr::getMinSteeringRadius),
            STEERING_RADIUS_CODEC.optionalFieldOf("lateral_acceleration", createDefaultLateralAccelerationMap()).forGetter(CarControllerSubsystemStaticAttr::getLateralAccelerationMap),
            STEERING_RADIUS_CODEC.optionalFieldOf("max_drift_angular_velocity", createDefaultMaxDriftAngularVelocityMap()).forGetter(CarControllerSubsystemStaticAttr::getMaxDriftAngularVelocityMap),
            Codec.BOOL.optionalFieldOf("manual_gear_shift", false).forGetter(CarControllerSubsystemStaticAttr::isManualGearShift),
            Codec.BOOL.optionalFieldOf("auto_hand_brake", true).forGetter(CarControllerSubsystemStaticAttr::isAutoHandBrake),
            Codec.BOOL.optionalFieldOf("drift_assist", true).forGetter(CarControllerSubsystemStaticAttr::isDriftAssist),
            Codec.FLOAT.optionalFieldOf("drift_front_outer_brake_gain", 0.3f).forGetter(CarControllerSubsystemStaticAttr::getDriftFrontOuterBrakeGain),
            Codec.FLOAT.optionalFieldOf("drift_rear_inner_brake_gain", 0.1f).forGetter(CarControllerSubsystemStaticAttr::getDriftRearInnerBrakeGain),
            STEERING_ASSIST_MULTIPLIER.optionalFieldOf("steering_assist_multiplier", 0.0f).forGetter(CarControllerSubsystemStaticAttr::getSteeringAssistMultiplier),
            ANTI_ROLL_STIFFNESS_RATIO.optionalFieldOf("anti_roll_stiffness_ratio", DEFAULT_ANTI_ROLL_STIFFNESS_RATIO).forGetter(CarControllerSubsystemStaticAttr::getAntiRollStiffnessRatio),
            ANTI_ROLL_DAMPING_RATIO.optionalFieldOf("anti_roll_damping_ratio", DEFAULT_ANTI_ROLL_DAMPING_RATIO).forGetter(CarControllerSubsystemStaticAttr::getAntiRollDampingRatio),
            Codec.STRING.listOf().optionalFieldOf("control_inputs", List.of(
                    "crew_driver_move", "crew_driver_regular",
                    "crew_commander_move", "crew_commander_regular"
            )).forGetter(CarControllerSubsystemStaticAttr::getControlInputKeys),
            HandBrakeSoundAttr.CODEC.optionalFieldOf("sounds", HandBrakeSoundAttr.DEFAULT).forGetter(CarControllerSubsystemStaticAttr::getSounds)
    ).apply(instance, CarControllerSubsystemStaticAttr::new));

    public static TreeMap<Float, Float> createDefaultLateralAccelerationMap() {
        TreeMap<Float, Float> map = new TreeMap<>();
        map.put(0.0f, 8.0f); // 默认侧向加速度 8 m/s²
        return map;
    }

    public static TreeMap<Float, Float> createDefaultMaxDriftAngularVelocityMap() {
        TreeMap<Float, Float> map = new TreeMap<>();
        map.put(0.0f, 57.3f); // 默认最大漂移角速度 57.3 °/s
        return map;
    }

    /**
     * 构造带有可调转向辅助倍率的车控静态属性。
     * <p>本方法直接保存配置，不访问物理世界，也不复制传入的映射与列表；调用方不应在发布后修改这些配置。</p>
     *
     * @param basicAttr 子系统的通用静态属性
     * @param particleAttr 通用粒子配置
     * @param minSteeringRadius 最小转向半径（m）
     * @param lateralAccelerationMap 车速（km/h）到期望侧向加速度（m/s²）的映射
     * @param maxDriftAngularVelocityMap 车速（km/h）到最大漂移角速度（°/s）的映射
     * @param manualGearShift 是否默认采用手动换挡
     * @param autoHandBrake 是否默认启用自动手刹
     * @param driftAssist 是否默认启用漂移辅助
     * @param driftFrontOuterBrakeGain 漂移时前外轮额外制动增益，无量纲，建议范围为 0 到 1
     * @param driftRearInnerBrakeGain 漂移时后内轮额外制动增益，无量纲，建议范围为 0 到 1
     * @param steeringAssistMultiplier 汽车转向辅助倍率，无量纲，须为非负有限数；0 关闭，1 对应宿主刚体自身的理论向心力
     * @param controlInputKeys 支持接收的驾驶控制输入键列表
     * @param sounds 子系统通用音效与手刹音效配置
     */
    public CarControllerSubsystemStaticAttr(
            BasicSubsystemStaticAttr.BasicAttr basicAttr,
            BasicParticleAttr particleAttr,
            float minSteeringRadius,
            TreeMap<Float, Float> lateralAccelerationMap,
            TreeMap<Float, Float> maxDriftAngularVelocityMap,
            boolean manualGearShift,
            boolean autoHandBrake,
            boolean driftAssist,
            float driftFrontOuterBrakeGain,
            float driftRearInnerBrakeGain,
            float steeringAssistMultiplier,
            float antiRollStiffnessRatio,
            float antiRollDampingRatio,
            List<String> controlInputKeys,
            HandBrakeSoundAttr sounds) {
        super(basicAttr, sounds.basicSounds(), particleAttr);
        this.minSteeringRadius = minSteeringRadius;
        this.lateralAccelerationMap = lateralAccelerationMap;
        this.maxDriftAngularVelocityMap = maxDriftAngularVelocityMap;
        this.manualGearShift = manualGearShift;
        this.autoHandBrake = autoHandBrake;
        this.driftAssist = driftAssist;
        this.driftFrontOuterBrakeGain = driftFrontOuterBrakeGain;
        this.driftRearInnerBrakeGain = driftRearInnerBrakeGain;
        this.steeringAssistMultiplier = steeringAssistMultiplier;
        this.antiRollStiffnessRatio = antiRollStiffnessRatio;
        this.antiRollDampingRatio = antiRollDampingRatio;
        this.controlInputKeys = controlInputKeys;
        this.sounds = sounds;
    }

    public float getSteeringRadiusAtSpeed(float currentMps) {
        // 根据侧向加速度计算转向半径: radius = v² / a
        float lateralAcceleration = getLateralAccelerationAtSpeed(currentMps);
        if (lateralAcceleration <= 0) {
            return minSteeringRadius;
        }
        float radius = (currentMps * currentMps) / lateralAcceleration;
        return Math.max(radius, minSteeringRadius);
    }

    public float getLateralAccelerationAtSpeed(float currentMps) {
        if (lateralAccelerationMap.isEmpty()) {
            return 8.0f;
        }
        float currentKmh = currentMps * 3.6f; // 转为 km/h
        Map.Entry<Float, Float> floor = lateralAccelerationMap.floorEntry(currentKmh);
        Map.Entry<Float, Float> ceiling = lateralAccelerationMap.ceilingEntry(currentKmh);
        
        if (floor == null && ceiling == null) return 8.0f;
        if (floor == null) return ceiling.getValue();
        if (ceiling == null) return floor.getValue();
        if (floor.getKey().equals(ceiling.getKey())) return floor.getValue();
        
        float ratio = (currentKmh - floor.getKey()) / (ceiling.getKey() - floor.getKey());
        return floor.getValue() + (ceiling.getValue() - floor.getValue()) * ratio;
    }

    public float getMaxDriftAngularVelocityAtSpeed(float currentMps) {
        if (maxDriftAngularVelocityMap.isEmpty()) {
            return 2.0f;
        }
        float currentKmh = currentMps * 3.6f; // 转为 km/h
        Map.Entry<Float, Float> floor = maxDriftAngularVelocityMap.floorEntry(currentKmh);
        Map.Entry<Float, Float> ceiling = maxDriftAngularVelocityMap.ceilingEntry(currentKmh);
        
        if (floor == null && ceiling == null) return 2.0f;
        if (floor == null) return ceiling.getValue();
        if (ceiling == null) return floor.getValue();
        if (floor.getKey().equals(ceiling.getKey())) return floor.getValue();
        
        float ratio = (currentKmh - floor.getKey()) / (ceiling.getKey() - floor.getKey());
        return floor.getValue() + (ceiling.getValue() - floor.getValue()) * ratio;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

    public SoundEvent getHandBrakeOnSound() {
        return sounds.handBrakeOn;
    }

    public SoundEvent getHandBrakeOffSound() {
        return sounds.handBrakeOff;
    }

}
