package io.github.sweetzonzi.machine_max.common.worldgen;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.WearSpec;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/** 结构放置时仅记录车位，不在区块生成线程创建载具。 */
public final class VehicleSpawnProcessor extends StructureProcessor {
    static final Codec<Double> FINITE_YAW = Codec.DOUBLE.validate(yaw -> Double.isFinite(yaw)
            ? DataResult.success(yaw) : DataResult.error(() -> "yaw 必须为有限角度"));
    private static final Codec<BlockPos> OFFSET_CODEC = Codec.DOUBLE.listOf().comapFlatMap(values -> {
        if (values.size() != 3 || values.stream().anyMatch(value -> value < Integer.MIN_VALUE
                || value > Integer.MAX_VALUE || value.doubleValue() != value.intValue())) {
            return DataResult.error(() -> "offset 必须包含三个整数坐标");
        }
        return DataResult.success(new BlockPos(values.get(0).intValue(), values.get(1).intValue(), values.get(2).intValue()));
    }, offset -> List.of((double) offset.getX(), (double) offset.getY(), (double) offset.getZ()));

    /**
     * 单个车位项。
     *
     * @param template 载具模板 id
     * @param offset   车位相对模板原点的方块偏移
     * @param yaw      相对模板朝向的水平旋转，单位度
     * @param wear     磨损抽样区间；空表示按模板原样生成
     */
    private record Spawn(ResourceLocation template, BlockPos offset, double yaw, Optional<WearSpec> wear) {
        private static final Codec<Spawn> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.fieldOf("template").forGetter(Spawn::template),
                OFFSET_CODEC.fieldOf("offset").forGetter(Spawn::offset),
                FINITE_YAW.fieldOf("yaw").forGetter(Spawn::yaw),
                WearSpec.CODEC.optionalFieldOf("wear").forGetter(Spawn::wear)
        ).apply(instance, Spawn::new));
    }

    public static final MapCodec<VehicleSpawnProcessor> CODEC = Spawn.CODEC.listOf().validate(spawns -> {
        if (spawns.isEmpty()) return DataResult.error(() -> "spawns 不能为空");
        if (spawns.stream().map(Spawn::offset).distinct().count() != spawns.size()) {
            return DataResult.error(() -> "spawns 中有重复的 offset");
        }
        return DataResult.success(spawns);
    }).fieldOf("spawns").xmap(VehicleSpawnProcessor::new, processor -> processor.spawns);

    private static final class Registration {
        private static final DeferredRegister<StructureProcessorType<?>> TYPES =
                DeferredRegister.create(Registries.STRUCTURE_PROCESSOR, MachineMax.MOD_ID);
        private static final Supplier<StructureProcessorType<VehicleSpawnProcessor>> TYPE =
                TYPES.register("spawn_vehicle", () -> () -> CODEC);
    }

    private final List<Spawn> spawns;

    private VehicleSpawnProcessor(List<Spawn> spawns) {
        this.spawns = List.copyOf(spawns);
    }

    /**
     * 在模组事件总线上注册结构生成 processor。
     * @param bus Machine-Max 的模组事件总线
     */
    public static void register(IEventBus bus) {
        Registration.TYPES.register(bus);
    }

    @Override
    protected StructureProcessorType<?> getType() {
        return Registration.TYPE.get();
    }

    /**
     * 收集世界车位：自然生成写入中心区块，命令放置写入命令内存。
     * @param level 本次模板放置使用的世界访问器
     * @param origin 模板局部原点对应的世界方块坐标
     * @param pivot 模板放置传入的参考位置；车位旋转支点取自 {@code settings}
     * @param original 处理前的模板方块列表
     * @param processed 已处理的方块列表
     * @param settings 本次模板放置的旋转、支点和裁剪范围
     * @return 原样返回已处理的方块列表
     */
    @Override
    public List<StructureTemplate.StructureBlockInfo> finalizeProcessing(
            ServerLevelAccessor level, BlockPos origin, BlockPos pivot,
            List<StructureTemplate.StructureBlockInfo> original, List<StructureTemplate.StructureBlockInfo> processed,
            StructurePlaceSettings settings) {
        if (settings.getMirror() != Mirror.NONE) return processed;
        if (level instanceof WorldGenRegion region) {
            ChunkPos center = region.getCenter();
            var chunk = region.getChunk(center.x, center.z);
            var attachment = MMAttachments.getCHUNK_VEHICLE_SPAWNS();
            var pending = new LinkedHashMap<BlockPos, PendingVehicleSpawn>();
            chunk.getExistingData(attachment).ifPresent(list -> list.forEach(spawn -> pending.putIfAbsent(spawn.position(), spawn)));
            int previousCount = pending.size();
            collectSpawns(origin, settings, center, pending);
            if (pending.size() != previousCount) chunk.setData(attachment, List.copyOf(pending.values()));
        } else if (level instanceof ServerLevel serverLevel) {
            var pending = StructureVehiclePlacement.commandSpawns(serverLevel);
            if (pending != null) collectSpawns(origin, settings, null, pending);
        }
        return processed;
    }

    /**
     * 转换世界坐标和朝向，按放置范围筛选，每个世界坐标只保留第一条请求。
     * @param origin 模板局部原点对应的世界方块坐标
     * @param settings 本次放置的旋转和裁剪范围
     * @param center 自然生成的中心区块；命令放置时仅使用 {@code settings} 的裁剪范围
     * @param pending 本次放置的车位集合
     */
    private void collectSpawns(BlockPos origin, StructurePlaceSettings settings, @Nullable ChunkPos center,
                               Map<BlockPos, PendingVehicleSpawn> pending) {
        double rotationYaw = settings.getRotation().rotate(Direction.SOUTH).toYRot();
        for (Spawn spawn : spawns) {
            BlockPos position = StructureTemplate.calculateRelativePosition(settings, spawn.offset()).offset(origin);
            if (center != null && !new ChunkPos(position).equals(center)) continue;
            if (settings.getBoundingBox() != null && !settings.getBoundingBox().isInside(position)) continue;
            double yaw = (spawn.yaw() % 360 + rotationYaw + 360) % 360;
            pending.putIfAbsent(position, new PendingVehicleSpawn(spawn.template(), position, yaw, spawn.wear()));
        }
    }
}
