package io.github.sweetzonzi.machine_max.common.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.WearSpec;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.Optional;

/**
 * 结构的单个候选车位，坐标和朝向均已换算到世界坐标系。
 *
 * @param template 载具模板 id
 * @param position 世界方块坐标，载具以该方块的底面中心放置
 * @param yaw      世界坐标系下的水平朝向，单位度
 * @param wear     磨损抽样区间；空表示按模板原样生成。缺该键的旧待办数据解码为空
 */
public record PendingVehicleSpawn(ResourceLocation template, BlockPos position, double yaw,
                                 Optional<WearSpec> wear) {
    /**
     * 不带磨损区间的车位，等价于 {@code wear} 为空。
     *
     * @param template 载具模板 id
     * @param position 世界方块坐标
     * @param yaw      世界坐标系下的水平朝向，单位度
     */
    public PendingVehicleSpawn(ResourceLocation template, BlockPos position, double yaw) {
        this(template, position, yaw, Optional.empty());
    }

    /**
     * 区块附件里的待办数据编解码。
     *
     * <p>{@code wear} 用 {@code optionalFieldOf}：已经写进存档区块的待办数据没有这个键，
     * 解码后得到空值并按模板原样生成，不需要数据迁移。</p>
     */
    public static final Codec<PendingVehicleSpawn> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("template").forGetter(PendingVehicleSpawn::template),
            BlockPos.CODEC.fieldOf("position").forGetter(PendingVehicleSpawn::position),
            VehicleSpawnProcessor.FINITE_YAW.fieldOf("yaw").forGetter(PendingVehicleSpawn::yaw),
            WearSpec.CODEC.optionalFieldOf("wear").forGetter(PendingVehicleSpawn::wear)
    ).apply(instance, PendingVehicleSpawn::new));
}
