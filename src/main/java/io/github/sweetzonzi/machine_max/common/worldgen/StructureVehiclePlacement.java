package io.github.sweetzonzi.machine_max.common.worldgen;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntSupplier;

/** 服务端主线程：处理结构车位，以及一次原版结构命令的临时车位集合。 */
public final class StructureVehiclePlacement {
    private record CommandSpawns(ServerLevel level, Map<BlockPos, PendingVehicleSpawn> spawns) {}

    private static final ThreadLocal<CommandSpawns> COMMAND_SPAWNS = new ThreadLocal<>();

    private StructureVehiclePlacement() {}

    /**
     * 执行原版放置并收集车位；正常返回成功后直接放车，不在区块附件中留下请求。
     * @param level 执行命令的服务端维度
     * @param placeStructure 原版结构放置操作，失败时沿用原版结果或异常
     * @return 原版命令结果，不等待载具挂入物理世界
     */
    public static int placeWithCommand(ServerLevel level, IntSupplier placeStructure) {
        var previous = COMMAND_SPAWNS.get();
        var current = new CommandSpawns(level, new LinkedHashMap<>());
        COMMAND_SPAWNS.set(current);
        int result;
        try {
            result = placeStructure.getAsInt();
        } finally {
            if (previous == null) COMMAND_SPAWNS.remove();
            else COMMAND_SPAWNS.set(previous);
        }
        if (result <= 0 || current.spawns().isEmpty()) return result;
        if (!ObjectManager.hasLoadedVehicles(level)) {
            MachineMax.LOGGER.warn("跳过命令放置的 {} 个结构车位：维度 {} 尚不可登记载具",
                    current.spawns().size(), level.dimension().location());
            return result;
        }
        current.spawns().values().forEach(spawn -> place(level, spawn));
        return result;
    }

    /**
     * 查询当前放置命令的车位集合；重复处理同一世界坐标只保留第一条。
     * @param level processor 当前放置的服务端维度
     * @return 同维度的命令车位集合；不在结构命令内时返回 {@code null}
     */
    static @Nullable Map<BlockPos, PendingVehicleSpawn> commandSpawns(ServerLevel level) {
        var current = COMMAND_SPAWNS.get();
        return current != null && current.level() == level ? current.spawns() : null;
    }

    /**
     * 按世界车位和朝向强制放置载具，并沿用载具自身的地形等待机制。
     * @param level 可登记载具的服务端维度
     * @param spawn 模板、世界方块坐标和世界 yaw
     * @return 已登记或模板不存在时为 {@code true}；可重试的放置失败为 {@code false}
     */
    static boolean place(ServerLevel level, PendingVehicleSpawn spawn) {
        var template = MMDynamicRes.TEMPLATES.get(spawn.template());
        if (template == null) {
            MachineMax.LOGGER.warn("跳过结构载具车位 {} {}：找不到模板 {}",
                    level.dimension().location(), spawn.position(), spawn.template());
            return true;
        }
        try {
            var placement = new VehiclePlacementService(level, template);
            var rotation = new Quaternion().fromAngleNormalAxis((float) Math.toRadians(-spawn.yaw()), Vector3f.UNIT_Y);
            if (placement.instantiateAndAdd(PartRestoreMode.FULL_STATE,
                    Vec3.atBottomCenterOf(spawn.position()), rotation, true) != null) return true;
            MachineMax.LOGGER.warn("结构载具登记失败：{} {}，模板 {}",
                    level.dimension().location(), spawn.position(), spawn.template());
        } catch (Exception e) {
            MachineMax.LOGGER.error("结构载具生成失败：{} {}，模板 {}",
                    level.dimension().location(), spawn.position(), spawn.template(), e);
        }
        return false;
    }
}
