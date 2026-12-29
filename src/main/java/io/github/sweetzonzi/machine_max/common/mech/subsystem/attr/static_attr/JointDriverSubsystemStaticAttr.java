package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.JointDriverAxisAttr.Fields;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import lombok.Getter;

import java.util.EnumMap;
import java.util.Map;

/** 动画关节执行器型号参数，包含旋转顺序和各轴的伺服、弹簧配置。 */
@Getter
public class JointDriverSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    public final String rotationOrder;
    public final Map<Axis, JointDriverAxisAttr> axes;

    /** 资源包里的默认组不声明自由度，只有 axes 中点名的轴参与接管。 */
    private record AxisSettings(Fields linear, Fields angular, Map<Axis, Fields> axes) {
        static final MapCodec<AxisSettings> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
                Fields.CODEC.optionalFieldOf("linear", Fields.EMPTY).forGetter(AxisSettings::linear),
                Fields.CODEC.optionalFieldOf("angular", Fields.EMPTY).forGetter(AxisSettings::angular),
                Codec.unboundedMap(Axis.CODEC, Fields.CODEC).fieldOf("axes").forGetter(AxisSettings::axes)
        ).apply(instance, AxisSettings::new));

        /**
         * 资源加载线程只展开声明的六自由度轴，非法配置的诊断带轴名。
         *
         * @return 按轴索引的执行参数，空表、装配方向或无效参数返回错误
         */
        DataResult<Map<Axis, JointDriverAxisAttr>> resolve() {
            if (axes.isEmpty()) return DataResult.error(() -> "axes must not be empty");
            var result = new EnumMap<Axis, JointDriverAxisAttr>(Axis.class);
            for (var entry : axes.entrySet()) {
                Axis axis = entry.getKey();
                if (axis.isDirectional()) return DataResult.error(() -> "Invalid joint axis: " + axis);
                var config = entry.getValue().resolve(axis.isRotational() ? angular : linear);
                if (config.isError()) {
                    return DataResult.error(() -> "axes." + axis + ": " + config.error().orElseThrow().message());
                }
                result.put(axis, config.getOrThrow());
            }
            return DataResult.success(result);
        }

        /**
         * 资源保存线程按生效值展开轴配置，运行时无需保存默认组或原始声明。
         *
         * @param axes 已完成继承的轴
         * @return 可独立解码的完整声明
         */
        static DataResult<AxisSettings> expanded(Map<Axis, JointDriverAxisAttr> axes) {
            var fields = new EnumMap<Axis, Fields>(Axis.class);
            axes.forEach((axis, config) -> fields.put(axis, config.fields()));
            return DataResult.success(new AxisSettings(Fields.EMPTY, Fields.EMPTY, fields));
        }
    }

    public static final MapCodec<JointDriverSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            Codec.STRING.optionalFieldOf("rotation_order", "XYZ").forGetter(JointDriverSubsystemStaticAttr::getRotationOrder),
            AxisSettings.CODEC.flatXmap(AxisSettings::resolve, AxisSettings::expanded)
                    .forGetter(JointDriverSubsystemStaticAttr::getAxes),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, JointDriverSubsystemStaticAttr::new));

    public JointDriverSubsystemStaticAttr(
            BasicAttr basicAttr,
            BasicParticleAttr particleAttr,
            String rotationOrder,
            Map<Axis, JointDriverAxisAttr> axes,
            BasicSoundAttr sounds) {
        super(basicAttr, sounds, particleAttr);
        if (axes.isEmpty()) throw new IllegalArgumentException("axes must not be empty");
        if (axes.keySet().stream().anyMatch(axis -> axis.getValue() < 0 || axis.getValue() > 5)) {
            throw new IllegalArgumentException("axes must be one of X, Y, Z, XR, YR or ZR");
        }
        com.jme3.bullet.RotationOrder.valueOf(rotationOrder);
        this.rotationOrder = rotationOrder;
        this.axes = Map.copyOf(axes);
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }
}
