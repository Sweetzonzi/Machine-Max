package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TransmissionSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TransmissionSubsystem;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/**
 * 传动装置的输出接线。各端速比按输入转速除以输出转速定义。
 */
@Getter
public class TransmissionSubsystemAttr extends BasicSubsystemDynamicAttr {
    public final TransmissionSubsystemStaticAttr staticAttribute;
    public final Map<String, Float> powerOutputs; // 输出端名称与传动比，负值反向，传动比必须有限且非零。
    public static final Codec<Map<String, Float>> POWER_OUTPUTS_CODEC = Codec.unboundedMap(
            Codec.STRING,
            Codec.FLOAT.validate(r -> Float.isFinite(r) && r != 0
                    ? com.mojang.serialization.DataResult.success(r)
                    : com.mojang.serialization.DataResult.error(() -> "Invalid power_outputs ratio"))
    );

    public static final MapCodec<TransmissionSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            POWER_OUTPUTS_CODEC.fieldOf("power_outputs").forGetter(TransmissionSubsystemAttr::getPowerOutputs)
    ).apply(instance, TransmissionSubsystemAttr::new));

    public TransmissionSubsystemAttr(
            ResourceLocation modelName,
            Map<String, Float> powerOutputs) {
        super(modelName);
        this.staticAttribute = (TransmissionSubsystemStaticAttr) getStaticAttr();
        this.powerOutputs = powerOutputs;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemAttr> codec() {
        return CODEC;
    }

    @Override
    public AbstractSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new TransmissionSubsystem(owner, name, this);
    }
}
