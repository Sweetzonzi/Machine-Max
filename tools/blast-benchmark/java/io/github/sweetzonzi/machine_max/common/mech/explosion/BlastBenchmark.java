package io.github.sweetzonzi.machine_max.common.mech.explosion;

import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.TaskSubmitState;
import com.sun.management.ThreadMXBean;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.util.mechanic.BaselineDamageUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.DamageUtil;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import kotlin.Unit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/** 仅在独立 GameTest 世界运行。每个服务端 tick 驱动一次真实的爆炸三阶段，采样和布景在计时区间外。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BlastBenchmark {
    private static final long SEED = 20261229L;
    private static final int WARMUP = Integer.getInteger("blast.warmup", 10);
    private static final int REPEATS = Integer.getInteger("blast.repeats", 20);
    private static final ThreadMXBean MEMORY = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final Block[] MATERIALS = {
            Blocks.STONE, Blocks.BRICKS, Blocks.OAK_PLANKS, Blocks.DIRT,
            Blocks.STONE_SLAB, Blocks.STONE_STAIRS, Blocks.IRON_BLOCK, Blocks.WHITE_WOOL
    };

    private static final String HEADER =
            "scene,round,tick,advance_ns,settle_ns,execute_ns,advance_B,settle_B,execute_B,"
                    + "removed,sections,chipped,alive,digest,probe_count,durability_ns,submit_ns,threshold_sum,remove_count,remove_ns\n";

    private final GameTestHelper helper;
    private final ServerLevel level;
    private final BlockPos center;
    private final BlockPos[] positions;
    private final BlockPos[] removalProbe;
    private final StringBuilder before = new StringBuilder(HEADER);
    private final StringBuilder after = new StringBuilder(HEADER);
    private int scene;
    private int round = -WARMUP;
    private boolean second;
    private int tick;

    private final BitSet air = new BitSet();
    private long durabilityNanos;
    private long submitNanos;
    private double thresholdSum;

    /** 跨刻只保存本发爆炸的操作和读取入口，方法引用在计时区间外绑定。 */
    private record Shot(Runnable advance, Runnable settle, Runnable execute, BooleanSupplier finished,
                        IntSupplier alive, StringBuilder csv) {}

    /**
     * 主线程，使用固定世界坐标，排除随机模板位置对体素噪声的影响。
     *
     * @param helper 专用基准命名空间中的唯一用例
     */
    private BlastBenchmark(GameTestHelper helper) {
        this.helper = helper;
        level = helper.getLevel();
        helper.assertTrue(level.getServer() instanceof GameTestServer, "基准只能在独立 GameTest 世界运行");
        center = new BlockPos(0, 64, 0);
        for (int x = -1; x <= 0; x++) {
            for (int z = -1; z <= 0; z++) level.setChunkForced(x, z, true);
        }
        positions = BlockPos.betweenClosedStream(center.offset(-14, -14, -14), center.offset(13, 13, 13))
                .map(BlockPos::immutable).toArray(BlockPos[]::new);
        removalProbe = BlockPos.betweenClosedStream(center.offset(-8, -8, -8), center.offset(7, 7, 7))
                .map(BlockPos::immutable).toArray(BlockPos[]::new);
    }

    /**
     * 主线程，按相同种子轮流测整块破坏、混合材质薄壳和关闭破坏三种场景。
     *
     * @param helper GameTest 世界与逐刻调度器
     */
    @GameTest(templateNamespace = "mm_blast_bench", template = "part_foundation", timeoutTicks = 6000)
    public static void measure(GameTestHelper helper) {
        helper.assertTrue(REPEATS > 0 && WARMUP >= 0, "基准至少需要一轮测量");
        helper.assertTrue(MEMORY != null && MEMORY.isThreadAllocatedMemoryEnabled(), "需要 JVM 线程分配量统计");
        new BlastBenchmark(helper).prepare();
    }

    /** 主线程，恢复整片测试体积，给上一轮物理任务和光照更新留出排空时间。 */
    private void prepare() {
        air.clear();
        for (BlockPos pos : positions) {
            if (TerrainVoxelDamage.hasDamage(level, pos)) TerrainVoxelDamage.clearBlock(level, pos);
            Block block = scene == 0 ? Blocks.STONE
                    : MATERIALS[(pos.getX() * 3 + pos.getY() * 5 + pos.getZ()) & 7];
            level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
        }
        helper.runAfterDelay(5, this::start);
    }

    /** 主线程，独立测真实耐久判定与同键格式的去重投递。私有队列不驱动物理世界。 */
    private void start() {
        // 每轮调换先后次序，避免某个版本总在刚切换材质、缓存较冷的那一发运行。
        boolean baseline = second == ((round & 1) != 0);
        BlockState[] states = new BlockState[positions.length];
        for (int i = 0; i < positions.length; i++) states[i] = level.getBlockState(positions[i]);
        double sum = 0;
        long start = System.nanoTime();
        for (int i = 0; i < positions.length; i++) {
            sum += baseline ? BaselineDamageUtil.getMaxBlockDurability(level, states[i], positions[i])
                    : DamageUtil.getMaxBlockDurability(level, states[i], positions[i]);
        }
        durabilityNanos = System.nanoTime() - start;
        thresholdSum = sum;
        var queue = new TaskSubmitState();
        start = System.nanoTime();
        for (BlockPos pos : positions) {
            queue.submitDeduplicatedTask("terrain_update_activate_" + pos.toShortString(), PPhase.ALL,
                    () -> Unit.INSTANCE);
        }
        submitNanos = System.nanoTime() - start;
        queue.processTasks(PPhase.ALL, 0);

        var params = new ExplosionParams(6000, scene == 0 ? 480 : 22, 0, 6, 13, 40,
                scene != 2, 1, 1, false, false, List.of(), 1,
                ExplosionParams.DEFAULT_DAMAGE_TYPE, ExplosionLightParams.DEFAULT);
        var origin = Vec3.atLowerCornerOf(center);
        var damage = level.damageSources().source(params.damageType(), null, null);
        Shot shot;
        if (baseline) {
            var old = new BaselineExplosionInstance(level, origin, params, damage, SEED, null);
            shot = new Shot(old::advance, old::settle, old::execute, old::isFinished, old::aliveRayCount, before);
        } else {
            var current = new ExplosionInstance(level, origin, params, damage, SEED, null);
            shot = new Shot(current::advance, current::settle, current::execute, current::isFinished, current::aliveRayCount, after);
        }
        tick = 0;
        helper.runAfterDelay(1, () -> step(shot));
    }

    /**
     * 主线程，记录当前步的耗时和分配量。扫描坐标顺序固定，摘要覆盖每格状态与剩余实心比例。
     *
     * @param shot 本轮尚未结束的爆炸
     */
    private void step(Shot shot) {
        tick++;
        long b0 = MEMORY.getCurrentThreadAllocatedBytes();
        long start = System.nanoTime();
        shot.advance.run();
        long advance = System.nanoTime() - start;
        long b1 = MEMORY.getCurrentThreadAllocatedBytes();
        start = System.nanoTime();
        shot.settle.run();
        long settle = System.nanoTime() - start;
        long b2 = MEMORY.getCurrentThreadAllocatedBytes();
        start = System.nanoTime();
        shot.execute.run();
        long execute = System.nanoTime() - start;
        long b3 = MEMORY.getCurrentThreadAllocatedBytes();

        int removed = 0;
        int chipped = 0;
        long digest = 1;
        Set<Long> sections = new HashSet<>();
        for (int i = 0; i < positions.length; i++) {
            BlockPos pos = positions[i];
            BlockState state = level.getBlockState(pos);
            digest = 31 * digest + Block.getId(state);
            if (state.isAir()) {
                if (!air.get(i)) {
                    air.set(i);
                    removed++;
                    sections.add(SectionPos.asLong(pos));
                }
            } else if (TerrainVoxelDamage.hasDamage(level, pos)) {
                chipped++;
                digest = 31 * digest + Float.floatToRawIntBits(TerrainVoxelDamage.getRemainingSolidRatio(level, pos));
            }
        }
        boolean finished = shot.finished.getAsBoolean();
        // 关闭破坏的最后一步已经验完地形。单独测量不掉物的整块移除，包含真实的邻居、光照和地形更新入口。
        boolean probeRemoval = scene == 2 && finished;
        long removeNanos = probeRemoval ? measureRemoval() : 0;
        if (round >= 0) {
            var csv = shot.csv;
            csv.append(switch (scene) {
                case 0 -> "stone";
                case 1 -> "mixed";
                default -> "cover";
            }).append(',').append(round).append(',').append(tick).append(',')
                    .append(advance).append(',').append(settle).append(',').append(execute).append(',')
                    .append(b1 - b0).append(',').append(b2 - b1).append(',').append(b3 - b2).append(',')
                    .append(removed).append(',').append(sections.size()).append(',').append(chipped).append(',')
                    .append(shot.alive.getAsInt()).append(',').append(digest).append(',');
            if (tick == 1) {
                csv.append(positions.length).append(',').append(durabilityNanos).append(',')
                        .append(submitNanos).append(',').append(thresholdSum);
            } else {
                csv.append("0,0,0,0");
            }
            csv.append(',').append(probeRemoval ? removalProbe.length : 0).append(',').append(removeNanos).append('\n');
        }
        if (!finished) {
            helper.runAfterDelay(1, () -> step(shot));
            return;
        }
        if (scene == 0) helper.assertTrue(air.cardinality() > 5000, "大规模场景破坏量不足");
        if (scene == 1) helper.assertTrue(chipped > 0 && !air.isEmpty(), "混合场景需要同时覆盖薄壳和整块");
        if (scene == 2) helper.assertTrue(chipped == 0 && air.isEmpty(), "已关闭地形破坏");
        second = !second;
        if (!second && ++scene == 3) {
            scene = 0;
            MachineMax.LOGGER.info("Blast benchmark round {} complete", round++);
        }
        if (round < REPEATS) {
            helper.runAfterDelay(2, this::prepare);
            return;
        }

        Path path = Path.of(System.getProperty("blast.output"));
        try {
            Files.createDirectories(path);
            Files.writeString(path.resolve("before.csv"), before);
            Files.writeString(path.resolve("after.csv"), after);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (int x = -1; x <= 0; x++) {
            for (int z = -1; z <= 0; z++) level.setChunkForced(x, z, false);
        }
        helper.succeed();
    }

    /**
     * 主线程独立测量混合实心地形的整块移除。下一发会重置整个测试体积。
     *
     * @return 逐格调用 Level.removeBlock 的累计纳秒数，不包含物理线程异步重建
     */
    private long measureRemoval() {
        int removed = 0;
        long start = System.nanoTime();
        for (BlockPos pos : removalProbe) {
            if (level.removeBlock(pos, false)) removed++;
        }
        long nanos = System.nanoTime() - start;
        helper.assertTrue(removed == removalProbe.length, "整块移除对照组应全部成功");
        return nanos;
    }
}
