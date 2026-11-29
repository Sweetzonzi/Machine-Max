package io.github.sweetzonzi.machine_max.common.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

/** 结构的单个候选车位，坐标和朝向均已换算到世界坐标系。 */
public record PendingVehicleSpawn(ResourceLocation template, BlockPos position, double yaw) {
    public static final Codec<PendingVehicleSpawn> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("template").forGetter(PendingVehicleSpawn::template),
            BlockPos.CODEC.fieldOf("position").forGetter(PendingVehicleSpawn::position),
            VehicleSpawnProcessor.FINITE_YAW.fieldOf("yaw").forGetter(PendingVehicleSpawn::yaw)
    ).apply(instance, PendingVehicleSpawn::new));
}
