package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.util.PPhase;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileWaterCrossings;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

/** 用 Spark 实际发布的流体索引检查弹道穿越水面的时间顺序和区间边界。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProjectileWaterCrossingsGameTest {
    /**
     * 主线程准备一格水源。物理线程检查端点去重、水下、贴面和两端均在空气中的高速掠射。
     *
     * @param helper 服务端测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileWater", timeoutTicks = 240)
    public static void projectileWaterEntryAndExit(GameTestHelper helper) {
        withLiquid(helper, Blocks.WATER, (physics, top) -> {
            var points = new ArrayList<Vec3>();
            var directions = new ArrayList<Boolean>();
            ProjectileWaterCrossings.Visitor collect = (point, entering) -> {
                points.add(point);
                directions.add(entering);
            };
            Vec3 below = top.add(0, -0.25, 0);
            ProjectileWaterCrossings.trace(physics, top.add(0, 17, 0), top, collect);
            ProjectileWaterCrossings.trace(physics, top, below, collect);
            ProjectileWaterCrossings.trace(physics, below, below.add(0, -0.25, 0), collect);
            ProjectileWaterCrossings.trace(physics, below, top.add(0, 1, 0), collect);
            if (!points.equals(List.of(top, top)) || !directions.equals(List.of(true, false))) {
                throw new AssertionError("物理步公共端点重复或水下误报 " + points + directions);
            }

            points.clear();
            directions.clear();
            ProjectileWaterCrossings.trace(physics, top.add(-0.25, 0, 0), top.add(0.25, 0, 0), collect);
            ProjectileWaterCrossings.trace(physics, top.add(-0.25, 0.001, 0), top.add(0.25, -0.001, 0), collect);
            if (!points.equals(List.of(top)) || !directions.equals(List.of(true))) {
                throw new AssertionError("应只报告微斜向下的入水点 " + points + directions);
            }

            points.clear();
            directions.clear();
            // 相邻格即使已有向两侧铺开的流水，水位也低于源头 1/16 格处的弹道。
            ProjectileWaterCrossings.trace(physics, top.add(1, -0.0625, 0), top.add(-1, -0.0625, 0), collect);
            if (!points.equals(List.of(top.add(0.5, 0, 0), top.add(-0.5, 0, 0)))
                    || !directions.equals(List.of(true, false))) {
                throw new AssertionError("横穿水柱应依方向先入后出且对齐液面 " + points + directions);
            }
        });
    }

    /**
     * 主线程准备熔岩源，物理线程验证非水流体过滤。
     *
     * @param helper 服务端测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileWater", timeoutTicks = 240)
    public static void projectileLavaIsNotWater(GameTestHelper helper) {
        withLiquid(helper, Blocks.LAVA, (physics, top) ->
                ProjectileWaterCrossings.trace(physics, top.add(0, 1, 0), top.add(0, -0.25, 0),
                        (point, entering) -> { throw new AssertionError("熔岩不应溅水 " + point); }));
    }

    /**
     * 主线程装填沿 X 延伸的水槽并预约区段，等流体快照发布后在物理线程 PRE 执行检查。
     *
     * @param helper 服务端测试环境
     * @param liquid 水槽中心的流体源方块
     * @param check 物理线程断言，参数为物理世界和中心列顶面中心
     */
    private static void withLiquid(GameTestHelper helper, Block liquid, BiConsumer<PhysicsLevel, Vec3> check) {
        for (int x = 1; x <= 3; x++) {
            helper.setBlock(x, 1, 2, Blocks.STONE);
            helper.setBlock(x, 2, 1, Blocks.STONE);
            helper.setBlock(x, 2, 3, Blocks.STONE);
        }
        helper.setBlock(0, 2, 2, Blocks.STONE);
        helper.setBlock(4, 2, 2, Blocks.STONE);
        helper.setBlock(2, 2, 2, liquid);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        var level = helper.getLevel();
        SparkLevel.scheduleChunkLoad(level, new ChunkPos(pos), pos.getY() - 1, pos.getY() + 1, 0, 240);
        PhysicsLevel physics = SparkLevel.getPhysicsLevel(level);
        var result = new CompletableFuture<Void>();
        helper.startSequence().thenWaitUntil(() -> {
            var section = physics.getTerrainManager().getSectionByCoords(pos.getX() >> 4, pos.getZ() >> 4, pos.getY() >> 4);
            helper.assertTrue(section != null && section.getFluidIndex() != null
                    && section.getFluidIndex().hasColumn((pos.getX() & 15) + ((pos.getZ() & 15) << 4)), "等待流体快照");
        }).thenExecute(() -> physics.submitImmediateTask(PPhase.PRE, () -> {
            try {
                Vec3 center = Vec3.atCenterOf(pos);
                var sample = physics.sampleFluid(center.x, center.y, center.z);
                if (sample == null) throw new AssertionError("流体源未就绪");
                check.accept(physics, new Vec3(center.x, sample.getSurfaceY(), center.z));
                result.complete(null);
            } catch (Throwable ex) {
                result.completeExceptionally(ex);
            }
            return null;
        })).thenWaitUntil(() -> helper.assertTrue(result.isDone(), "等待物理线程检查水面"))
                .thenExecute(result::join).thenSucceed();
    }
}
