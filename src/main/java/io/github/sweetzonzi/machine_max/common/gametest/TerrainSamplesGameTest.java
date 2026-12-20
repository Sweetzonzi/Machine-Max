package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.util.PPhase;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.util.terrain.LocalHeightField;
import io.github.sweetzonzi.machine_max.util.terrain.TerrainSamples;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;

/** 用真实地形快照验证高度场与可爬方块查询的顶高和破坏可见性。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TerrainSamplesGameTest {
    /**
     * 主线程铺设等高半砖，物理线程验证平滑高度、方块顶高及破坏后的实时查询。
     *
     * @param helper 提供测试世界、测试结构和异步断言
     */
    @GameTest(template = "part_foundation", batch = "mmTerrainSamples", timeoutTicks = 240)
    public static void heightFieldAndClimbQueriesReadLiveSurfaces(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 1, 2));
        helper.setBlock(2, 0, 2, Blocks.STONE_BRICKS);
        // 铺满高度场，使边缘的低处不会拉低中心高度。
        for (int x = 1; x <= 3; x++) {
            for (int z = 1; z <= 3; z++) helper.setBlock(x, 1, z, Blocks.STONE_SLAB);
        }
        ChunkPos.rangeClosed(new ChunkPos(pos.offset(-1, 0, -1)), new ChunkPos(pos.offset(1, 0, 1)))
                .forEach(chunk -> SparkLevel.scheduleChunkLoad(level, chunk, pos.getY() - 1, pos.getY(), 0, 600));
        var result = new CompletableFuture<Void>();
        helper.runAtTickTime(240, () -> result.cancel(false));
        checkSlab(SparkLevel.getPhysicsLevel(level), pos, result);
        helper.succeedWhen(() -> {
            helper.assertTrue(result.isDone(), "等待石砖和半砖进入物理快照并跨过一个物理子步");
            result.join();
        });
    }

    /**
     * 物理线程等到石砖和半砖都可见后，先让高度场取样，再模拟碰撞回调对快照的即时破坏。
     *
     * @param physics 测试世界的物理上下文
     * @param pos 半砖的世界方块位置
     * @param result 将验证结果交回主线程
     */
    private static void checkSlab(PhysicsLevel physics, BlockPos pos, CompletableFuture<Void> result) {
        physics.submitDelayedTask(PPhase.PRE, 1, () -> {
            if (result.isDone()) return null;
            var manager = physics.getTerrainManager();
            var floor = manager.getBlockSnapshotAt(pos.below());
            if (floor == null || !floor.getState().is(Blocks.STONE_BRICKS)) {
                checkSlab(physics, pos, result);
                return null;
            }
            for (var cell : BlockPos.betweenClosed(pos.offset(-1, 0, -1), pos.offset(1, 0, 1))) {
                var block = manager.getBlockSnapshotAt(cell);
                if (block == null || !block.getState().is(Blocks.STONE_SLAB)) {
                    checkSlab(physics, pos, result);
                    return null;
                }
            }
            var samples = new TerrainSamples(physics);
            var field = new LocalHeightField(1);
            field.rebuild(samples, pos.getX(), pos.getZ(), pos.getY());
            if (field.getHeight(pos.getX() + 0.5f, pos.getZ() + 0.5f) != pos.getY() + 0.5) {
                result.completeExceptionally(new AssertionError("平坦半砖的高度场应保留半格顶高"));
                return null;
            }
            var high = pos.above(1 << BlockPos.PACKED_Y_LENGTH);
            if (!Double.isNaN(samples.applyAsDouble(high))) {
                result.completeExceptionally(new AssertionError("切换到高空区段应读到空格"));
                return null;
            }
            if (samples.applyAsDouble(pos) != pos.getY() + 0.5) {
                result.completeExceptionally(new AssertionError("回到地面区段应读到半砖顶高"));
                return null;
            }
            manager.getSectionForBlockPos(pos).markRemoved(pos);
            if (!Double.isNaN(samples.applyAsDouble(pos))) {
                result.completeExceptionally(new AssertionError("同一读取器应立即反映半砖破坏"));
            } else if (samples.applyAsDouble(pos.below()) != pos.getY()) {
                result.completeExceptionally(new AssertionError("半砖下的石砖应保留整格顶高"));
            } else {
                physics.submitDelayedTask(PPhase.PRE, 1, () -> {
                    if (!Double.isNaN(new TerrainSamples(physics).applyAsDouble(pos))) {
                        result.completeExceptionally(new AssertionError("下一物理子步应读到空格"));
                    } else {
                        result.complete(null);
                    }
                    return null;
                });
            }
            return null;
        });
    }
}
