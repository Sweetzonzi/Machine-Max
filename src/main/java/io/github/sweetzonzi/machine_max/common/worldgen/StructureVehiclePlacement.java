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
import net.minecraft.util.RandomSource;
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
     *
     * <p>车位声明了 {@code wear} 时先抽样出本车位的载具数据副本，再交给放置服务；没有声明时
     * 直接用模板实例。抽样只发生在这里——放置服务同时服务玩家蓝图、装配体物品与
     * {@code /mm vehicle summon}，把策略放进去等于给所有路径加磨损。</p>
     *
     * @param level 可登记载具的服务端维度
     * @param spawn 模板、世界方块坐标、世界 yaw 与可选磨损区间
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
            var data = spawn.wear()
                    .map(spec -> template.withWear(level, spec, wearRandom(level, spawn)))
                    .orElse(template);
            var placement = new VehiclePlacementService(level, data);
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

    /**
     * 按车位派生抽样源：世界种子、车位坐标与模板 id 三者异或。
     *
     * <p>只用这三个值，不引入进程级随机数，也不读配置。放置失败时请求留在待办里等下次加载
     * 再试，同一个车位必须每次都抽到同一辆车，否则重试次数会改变遗迹的样子。三个来源各有
     * 分工：世界种子区分存档，坐标区分同一世界的不同遗迹，模板 id 让同一坐标的两种车互不
     * 干扰；{@code String#hashCode} 只依赖字符内容，跨 JVM 稳定。</p>
     *
     * @param level 车位所在的服务端维度
     * @param spawn 车位
     * @return 该车位专用的确定性随机源
     */
    private static RandomSource wearRandom(ServerLevel level, PendingVehicleSpawn spawn) {
        return RandomSource.create(level.getSeed()
                ^ spawn.position().asLong()
                ^ spawn.template().toString().hashCode());
    }
}
