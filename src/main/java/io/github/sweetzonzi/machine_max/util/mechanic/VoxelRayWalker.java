package io.github.sweetzonzi.machine_max.util.mechanic;

import com.simsilica.mathd.Vec3d;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.List;

/**
 * 跨 section 的全局 3D DDA 体素遍历（Amanatides–Woo）。
 *
 * <p>与 {@code ProjectileManager.walkBlocksAlongRay} 的三点关键差异：</p>
 * <ol>
 *   <li>直接读 Minecraft 区块数据（{@code LevelChunk.getSection(...).getBlockState(...)}），
 *       不要求已构建的物理地形 section；</li>
 *   <li>跨 section 连续遍历，不裁剪到单个 16&sup3;；</li>
 *   <li>游标由调用方持有，可跨 tick 复用。</li>
 * </ol>
 *
 * <p><b>线程</b>：主线程。区块数据由主线程独占。</p>
 */
public final class VoxelRayWalker {

    private VoxelRayWalker() {
    }

    /**
     * 主线程：沿双精度线段遍历体素，按 {@code hitFraction} 升序收集途经的实体方块命中。
     *
     * <p>起点所在体素只在**首次**遍历时判定一次（由游标的 {@code started} 标志控制），
     * 因此起点埋在实心方块内部时也会参与判定。跨段命中的去重由调用方负责。</p>
     *
     * @param level    世界（主线程）
     * @param from     段起点（世界坐标，单位为方块）
     * @param to       段终点（世界坐标，单位为方块）
     * @param cursor   调用方持有的游标，原地推进
     * @param out      结果列表，命中按参数升序追加（不清空）
     */
    public static void walk(Level level, Vec3d from, Vec3d to, VoxelCursor cursor, List<VoxelHit> out) {
        final double ox = from.x, oy = from.y, oz = from.z;
        final double dx = to.x - ox, dy = to.y - oy, dz = to.z - oz;
        if (dx == 0.0 && dy == 0.0 && dz == 0.0) return;
        int ix = (int) Math.floor(ox);
        int iy = (int) Math.floor(oy);
        int iz = (int) Math.floor(oz);

        if (!cursor.started) {
            cursor.started = true;
            cursor.voxelX = ix;
            cursor.voxelY = iy;
            cursor.voxelZ = iz;
            // 起点体素参与判定（起点在实心方块内部时若跳过会导致爆炸从介质里"凭空穿出"）
            addIfSolid(level, ix, iy, iz, 0.0, out);
        }

        // 用两端的差值直接计算过界参数，t=0 是段起点，t=1 是段终点，无需归一化方向。
        int stepX = dx > 0.0 ? 1 : dx < 0.0 ? -1 : 0;
        int stepY = dy > 0.0 ? 1 : dy < 0.0 ? -1 : 0;
        int stepZ = dz > 0.0 ? 1 : dz < 0.0 ? -1 : 0;
        double tMaxX = crossingFraction(ox, dx, ix, stepX);
        double tMaxY = crossingFraction(oy, dy, iy, stepY);
        double tMaxZ = crossingFraction(oz, dz, iz, stepZ);

        while (true) {
            double t;
            int axis;
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                axis = 0;
                t = tMaxX;
            } else if (tMaxY <= tMaxZ) {
                axis = 1;
                t = tMaxY;
            } else {
                axis = 2;
                t = tMaxZ;
            }
            // t 为 +Inf（三轴均无跨越）或超过段终点时结束。
            if (!(t <= 1.0)) break;

            switch (axis) {
                case 0 -> {
                    ix += stepX;
                    tMaxX = crossingFraction(ox, dx, ix, stepX);
                }
                case 1 -> {
                    iy += stepY;
                    tMaxY = crossingFraction(oy, dy, iy, stepY);
                }
                default -> {
                    iz += stepZ;
                    tMaxZ = crossingFraction(oz, dz, iz, stepZ);
                }
            }
            cursor.voxelX = ix;
            cursor.voxelY = iy;
            cursor.voxelZ = iz;
            cursor.lastNormalAxis = axis;
            addIfSolid(level, ix, iy, iz, t, out);
        }
    }

    /**
     * 主线程：由体素边界直接计算下一次跨越，避免逐格累加把恰在段终点的边界推到 1 之外。
     *
     * @param origin 该轴在段起点的世界坐标（方块）
     * @param delta 本段沿该轴的位移（方块）
     * @param voxel 当前体素在该轴的坐标（方块）
     * @param step 沿该轴的步进符号（-1、0、1）
     * @return 跨越在线段上的相对位置；该轴无跨越时为正无穷
     */
    private static double crossingFraction(double origin, double delta, int voxel, int step) {
        if (step == 0) return Double.POSITIVE_INFINITY;
        return ((step > 0 ? voxel + 1.0 : voxel) - origin) / delta;
    }

    /** 判定单个体素是否为"会挡住射线的实体方块"，是则追加一条命中。 */
    private static void addIfSolid(Level level, int x, int y, int z, double fraction, List<VoxelHit> out) {
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) return;
        // 只读已加载区块；未加载的区块视作空气，避免遍历触发区块加载
        LevelChunk chunk;
        if (level.getChunkSource().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false) instanceof LevelChunk loaded) {
            chunk = loaded;
        } else {
            return;
        }
        int sectionIndex = chunk.getSectionIndex(y);
        if (sectionIndex < 0 || sectionIndex >= chunk.getSectionsCount()) return;
        LevelChunkSection section = chunk.getSection(sectionIndex);
        if (section == null || section.hasOnlyAir()) return;

        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = section.getBlockState(x & 15, y & 15, z & 15);
        if (state.isAir()) return;
        if (state.getCollisionShape(level, pos).isEmpty()) return;
        out.add(new VoxelHit(pos, fraction, state));
    }
}
