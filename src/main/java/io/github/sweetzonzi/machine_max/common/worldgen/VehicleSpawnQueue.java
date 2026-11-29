package io.github.sweetzonzi.machine_max.common.worldgen;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 服务端主线程：只跟踪有待办的已加载区块，待办本体由区块保存。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class VehicleSpawnQueue {
    private static final Map<ServerLevel, Set<ChunkPos>> LOADED = new HashMap<>();

    private VehicleSpawnQueue() {}

    /**
     * 记录有待办的服务端区块，等服务端 tick 再创建载具。
     * @param event 区块加载事件
     */
    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level
                && event.getChunk().hasData(MMAttachments.getCHUNK_VEHICLE_SPAWNS())) {
            LOADED.computeIfAbsent(level, ignored -> new HashSet<>()).add(event.getChunk().getPos());
        }
    }

    /**
     * 取消本轮处理资格，区块附件中的请求照常保存。
     * @param event 区块卸载事件
     */
    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            var positions = LOADED.get(level);
            if (positions != null) positions.remove(event.getChunk().getPos());
        }
    }

    /**
     * 清除卸载维度的内存索引。
     * @param event 维度卸载事件
     */
    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        LOADED.remove(event.getLevel());
    }

    /**
     * 在维度载具读档完成后处理可访问区块的待办，不请求加载区块。
     * @param event 维度 tick 的结束事件
     */
    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !ObjectManager.hasLoadedVehicles(level)) return;
        var positions = LOADED.get(level);
        if (positions == null || positions.isEmpty()) return;
        for (ChunkPos pos : List.copyOf(positions)) {
            // 加载事件可能先于 FULL；此处只查已加载区块，不请求加载。
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null) continue;
            positions.remove(pos);
            spawnInChunk(level, chunk);
        }
    }

    /**
     * 消费已登记或找不到模板的请求，保留登记失败的请求供下次加载重试。
     * @param level 车位所属的服务端维度
     * @param chunk 保存车位待办的正式区块
     */
    private static void spawnInChunk(ServerLevel level, LevelChunk chunk) {
        var attachment = MMAttachments.getCHUNK_VEHICLE_SPAWNS();
        var pending = chunk.getExistingData(attachment).orElse(List.of());
        if (pending.isEmpty()) return;
        var remaining = new ArrayList<PendingVehicleSpawn>();
        for (PendingVehicleSpawn spawn : pending) {
            if (!StructureVehiclePlacement.place(level, spawn)) remaining.add(spawn);
        }
        if (remaining.isEmpty()) chunk.removeData(attachment);
        else if (remaining.size() != pending.size()) chunk.setData(attachment, List.copyOf(remaining));
    }
}
