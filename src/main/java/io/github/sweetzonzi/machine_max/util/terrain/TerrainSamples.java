package io.github.sweetzonzi.machine_max.util.terrain;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkManager;
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection;
import io.github.sweetzonzi.machine_max.util.terrain.LocalHeightField.SurfaceType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import org.jetbrains.annotations.Nullable;

import java.util.function.ToDoubleFunction;

/**
 * 服务端物理线程在一次地形扫描内复用最近的区段引用。
 * <p>每次查询都读取方块快照，碰撞造成的方块破坏在同一物理步内立即可见。</p>
 */
public final class TerrainSamples implements ToDoubleFunction<BlockPos> {
    /** 局部顶高以方块底面为零，空格与非地表方块用 NaN 表示。 */
    record Surface(SurfaceType type, double height) {}

    private static final Surface EMPTY = new Surface(SurfaceType.NONE, Double.NaN);
    private static final Surface HARD_BLOCK = new Surface(SurfaceType.HARD, 1.0);
    private static final Surface SOFT_BLOCK = new Surface(SurfaceType.SOFT, 1.0);

    private final PhysicsChunkManager manager;
    @Nullable
    private PhysicsChunkSection section;
    private int cx = Integer.MIN_VALUE, cy, cz;

    /**
     * 物理线程为一次零件地形扫描或虚拟立面搜索创建读取器。
     *
     * @param physics 当前服务端物理世界
     */
    public TerrainSamples(PhysicsLevel physics) {
        manager = physics.terrainManager;
    }

    /**
     * 物理线程读取碰撞快照。整块与空格共享固定样本，异形方块保留双精度顶高。
     *
     * @param pos 世界方块位置，调用结束后可复用此坐标
     * @return 所在方块的地表样本，无碰撞面或不参与高度场时返回空样本
     */
    Surface sample(BlockPos pos) {
        int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
        if (x != cx || y != cy || z != cz) {
            cx = x;
            cy = y;
            cz = z;
            section = manager.getSectionForBlockPos(pos);
        }
        if (section == null) return EMPTY;
        var block = section.getBlockSnapshot(pos);
        if (block == null) return EMPTY;
        var state = block.getState();
        SurfaceType type = LocalHeightField.surfaceOf(state);
        if (type == null) return EMPTY;
        if (state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
            return type == SurfaceType.HARD ? HARD_BLOCK : SOFT_BLOCK;
        }
        var shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        return shape.isEmpty() ? EMPTY : new Surface(type, shape.max(Direction.Axis.Y));
    }

    /**
     * 物理线程为可爬方块收集提供世界顶高。
     *
     * @param pos 世界方块位置
     * @return 顶面世界高度，单位为米，无有效地表时返回 NaN
     */
    @Override
    public double applyAsDouble(BlockPos pos) {
        return pos.getY() + sample(pos).height();
    }
}
