package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CrossDriveSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CrossDriveSubsystem;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/**
 * 双流箱按左右身份连接两个独立输出。
 */
@Getter
public class CrossDriveSubsystemAttr extends BasicSubsystemDynamicAttr {
    public final CrossDriveSubsystemStaticAttr staticAttribute;
    public final String leftOutput, rightOutput;

    public static final MapCodec<CrossDriveSubsystemAttr> CODEC =
            RecordCodecBuilder.<CrossDriveSubsystemAttr>mapCodec(i -> i.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            Codec.STRING.fieldOf("left_output").forGetter(a -> a.leftOutput),
            Codec.STRING.fieldOf("right_output").forGetter(a -> a.rightOutput)
    ).apply(i, CrossDriveSubsystemAttr::new)).validate(a ->
            a.leftOutput.isBlank() || a.rightOutput.isBlank() || a.leftOutput.equals(a.rightOutput)
                    ? com.mojang.serialization.DataResult.error(() -> "Expected distinct left_output and right_output")
                    : com.mojang.serialization.DataResult.success(a));

    public CrossDriveSubsystemAttr(ResourceLocation modelName, String left, String right) {
        super(modelName);
        staticAttribute = (CrossDriveSubsystemStaticAttr) getStaticAttr();
        leftOutput = left;
        rightOutput = right;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemAttr> codec() {
        return CODEC;
    }

    @Override
    public AbstractSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new CrossDriveSubsystem(owner, name, this);
    }
}
