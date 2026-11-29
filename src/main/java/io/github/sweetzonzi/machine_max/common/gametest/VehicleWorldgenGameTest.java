package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.jme3.math.Quaternion;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.worldgen.PendingVehicleSpawn;
import io.github.sweetzonzi.machine_max.common.worldgen.VehicleSpawnProcessor;
import io.github.sweetzonzi.machine_max.common.worldgen.VehicleSpawnQueue;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.commands.PlaceCommand;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 验证结构载具的配置、区块待办和强制放置。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VehicleWorldgenGameTest {
    @GameTest(template = "part_foundation", batch = "mmVehicleWorldgen")
    public static void spawnCodecsRoundTrip(GameTestHelper helper) {
        var input = JsonParser.parseString("""
                {"spawns":[
                  {"template":"machine_max:mini_ev","offset":[0,1,0],"yaw":0},
                  {"template":"machine_max:mini_ev","offset":[16,1,0],"yaw":45.5}
                ]}
                """);
        var processorCodec = VehicleSpawnProcessor.CODEC.codec();
        var processor = processorCodec.parse(JsonOps.INSTANCE, input).getOrThrow();
        helper.assertTrue(input.equals(processorCodec.encodeStart(JsonOps.INSTANCE, processor).getOrThrow()),
                "两个车位的 JSON 应能无损往返");
        for (var invalid : List.of("{\"spawns\":[]}", """
                {"spawns":[
                  {"template":"machine_max:mini_ev","offset":[0,1,0],"yaw":0},
                  {"template":"machine_max:mini_ev","offset":[0,1,0],"yaw":90}
                ]}
                """, """
                {"spawns":[{"template":"machine_max:mini_ev","offset":[0,1,0],"yaw":1e999}]}
                """, """
                {"spawns":[{"template":"machine_max:mini_ev","offset":[0,1.5,0],"yaw":0}]}
                """)) {
            helper.assertTrue(processorCodec.parse(JsonOps.INSTANCE, JsonParser.parseString(invalid)).error().isPresent(),
                    "应拒绝无效的生成配置：" + invalid);
        }

        var template = ResourceLocation.parse("machine_max:mini_ev");
        var entries = List.of(new PendingVehicleSpawn(template, new BlockPos(-16, 75, 18), 135.5),
                new PendingVehicleSpawn(template, new BlockPos(-15, 76, 19), 0));
        var pendingCodec = PendingVehicleSpawn.CODEC.listOf();
        var saved = pendingCodec.encodeStart(NbtOps.INSTANCE, entries).getOrThrow();
        helper.assertTrue(entries.equals(pendingCodec.parse(NbtOps.INSTANCE, saved).getOrThrow()),
                "区块待办的模板、世界坐标和朝向应能随 NBT 往返");
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmVehicleWorldgen")
    public static void occupiedSpawnIsConsumedOnce(GameTestHelper helper) {
        var level = helper.getLevel();
        var template = ResourceLocation.parse("machine_max:mini_ev");
        var anchor = helper.absolutePos(new BlockPos(2, 2, 2));
        var geometry = new VehiclePlacementService(level, MMDynamicRes.TEMPLATES.get(template));
        var bounds = geometry.boundsAtOrigin(Quaternion.IDENTITY).move(Vec3.atBottomCenterOf(anchor));
        var obstruction = BlockPos.containing(bounds.getCenter());
        var previousBlock = level.getBlockState(obstruction);
        level.setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
        helper.assertTrue(geometry.findRejection(bounds) == VehiclePlacementService.PlacementRejection.BLOCK_COLLISION,
                "样板的方块应挡住普通放置");

        var seen = new HashSet<>(ObjectManager.registeredVehicles(level).stream().map(VehicleCore::getUuid).toList());
        var chunk = level.getChunkAt(anchor);
        var attachment = MMAttachments.getCHUNK_VEHICLE_SPAWNS();
        chunk.setData(attachment, List.of(new PendingVehicleSpawn(template, anchor, 0)));
        VehicleSpawnQueue.onChunkLoad(new ChunkEvent.Load(chunk, false));

        helper.runAfterDelay(3, () -> {
            var spawned = newVehiclesNear(helper, anchor, seen);
            try {
                helper.assertTrue(spawned.size() == 1, "有方块占位也应恰好登记一辆载具");
                helper.assertTrue(!chunk.hasData(attachment), "登记成功后应清空该区块的待办");
            } finally {
                level.setBlockAndUpdate(obstruction, previousBlock);
                spawned.forEach(vehicle -> {
                    seen.add(vehicle.getUuid());
                    ObjectManager.removeVehicle(vehicle, false);
                });
            }
            VehicleSpawnQueue.onChunkLoad(new ChunkEvent.Load(chunk, false));
            helper.runAfterDelay(3, () -> {
                helper.assertTrue(newVehiclesNear(helper, anchor, seen).isEmpty(), "车位再次加载时不能补刷");
                helper.succeed();
            });
        });
    }

    /**
     * 真实原版结构命令：未加载时拒绝，同一车位每次成功放置只登记一辆且不写待办。
     * @param helper 服务端测试场地
     * @throws CommandSyntaxException 已加载区块的结构命令意外失败时抛出
     */
    @GameTest(template = "part_foundation", batch = "mmVehicleWorldgen")
    public static void commandPlacesOneVehicleWithoutChunkAttachment(GameTestHelper helper) throws CommandSyntaxException {
        var level = helper.getLevel();
        var key = ResourceKey.create(Registries.STRUCTURE, ResourceLocation.parse("mm_worldgen_test:vehicle_probe"));
        var structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE).getHolderOrThrow(key);
        var source = level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput();
        var before = new HashSet<>(ObjectManager.registeredVehicles(level).stream().map(VehicleCore::getUuid).toList());
        var unloaded = new BlockPos(29_900_000, 0, 29_900_000);
        helper.assertTrue(!level.hasChunkAt(unloaded), "测试用的远处区块应未加载");
        try {
            PlaceCommand.placeStructure(source, structure, unloaded);
            helper.fail("未加载区块不能放置结构");
        } catch (CommandSyntaxException e) {
            helper.assertTrue(e.getType() == BlockPosArgument.ERROR_NOT_LOADED, "应保留原版区块未加载错误");
        }
        helper.assertTrue(ObjectManager.registeredVehicles(level).size() == before.size(), "失败命令不能登记载具");
        helper.assertTrue(!level.hasChunkAt(unloaded), "命令不能加载远处区块");

        var chunkPos = new ChunkPos(helper.absolutePos(BlockPos.ZERO));
        var chunk = level.getChunkAt(chunkPos.getWorldPosition());
        var attachment = MMAttachments.getCHUNK_VEHICLE_SPAWNS();
        var beforeAttachment = chunk.getExistingData(attachment);
        // 单方块样板以区块西北角为原点，方块位于 WORLD_SURFACE_WG 的首个空位以下一格。
        var chunks = level.getChunkSource();
        int x = chunkPos.getMinBlockX();
        int z = chunkPos.getMinBlockZ();
        int y = chunks.getGenerator().getFirstFreeHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level, chunks.randomState());
        var anchor = new BlockPos(x, y, z);
        var floor = anchor.below();
        var previousBlock = level.getBlockState(floor);
        var spawned = new HashSet<VehicleCore>();
        try {
            for (int i = 1; i <= 2; i++) {
                int result = PlaceCommand.placeStructure(source, structure, anchor);
                var added = ObjectManager.registeredVehicles(level).stream()
                        .filter(vehicle -> !before.contains(vehicle.getUuid())).toList();
                spawned.addAll(added);
                helper.assertTrue(result == 1 && level.getBlockState(floor).is(Blocks.IRON_BLOCK), "命令应放好样板方块");
                helper.assertTrue(added.size() == i, "每次命令返回前应恰好新增一辆载具");
                helper.assertTrue(chunk.getExistingData(attachment).equals(beforeAttachment), "命令不得写入区块待办");
            }
        } finally {
            level.setBlockAndUpdate(floor, previousBlock);
        }
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(spawned.stream().allMatch(ObjectManager::canInteractWithVehicle), "等待挂入完成"))
                .thenExecute(() -> spawned.forEach(vehicle -> ObjectManager.removeVehicle(vehicle, false)))
                .thenSucceed();
    }

    private static List<VehicleCore> newVehiclesNear(GameTestHelper helper, BlockPos anchor, Set<UUID> seen) {
        return ObjectManager.registeredVehicles(helper.getLevel()).stream()
                .filter(vehicle -> !seen.contains(vehicle.getUuid())
                        && vehicle.getPosition().distanceToSqr(Vec3.atBottomCenterOf(anchor)) < 100)
                .toList();
    }
}
