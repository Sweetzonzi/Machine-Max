package io.github.sweetzonzi.machine_max.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.sweetzonzi.machine_max.common.worldgen.StructureVehiclePlacement;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.commands.PlaceCommand;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;

/** 为原版 {@code /place structure} 划出收集和放置载具的范围。 */
@Mixin(PlaceCommand.class)
public abstract class PlaceCommandMixin {
    /**
     * 保留原版校验和放置顺序，只在结构放置成功后执行本次收集的车位。
     * @param source 原版命令来源及执行维度
     * @param structure 待放置的原版结构注册项
     * @param pos 命令指定的世界方块坐标
     * @param original 原版结构放置操作
     * @return 原版命令结果
     */
    @WrapMethod(method = "placeStructure")
    private static int machine_max$placeStructureVehicles(CommandSourceStack source, Holder.Reference<Structure> structure,
                                                          BlockPos pos, Operation<Integer> original) {
        return StructureVehiclePlacement.placeWithCommand(source.getLevel(), () -> original.call(source, structure, pos));
    }
}
