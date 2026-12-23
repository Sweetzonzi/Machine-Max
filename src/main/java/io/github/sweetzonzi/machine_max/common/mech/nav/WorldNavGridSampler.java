package io.github.sweetzonzi.machine_max.common.mech.nav;

import io.github.sweetzonzi.machine_max.common.control.nav.NavGrid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Arrays;

/**
 * 服务端主线程的局部地形采样器：将 Minecraft 体素世界投影为不可变 2D {@link NavGrid} 快照。
 *
 * <p>投影分两遍完成：</p>
 * <ol>
 *   <li><b>逐列垂直扫描</b>：围绕车辆当前接地高度 {@code refGroundY} 寻找带足够车顶净空的可支撑地表，
 *       过滤未加载区块、液体（水/岩浆）与树叶顶面；低垂树叶记为高软代价而非硬墙；</li>
 *   <li><b>连续地表洪泛</b>：从车辆所在格起按 4 连通扩展，相邻格地表高差超过 {@value #MAX_STEP_HEIGHT} m
 *       （允许半砖与缓坡，拦截 1 格垂直台阶、矮墙与深坑/悬崖）即截断。未连通格全部标为障碍。</li>
 * </ol>
 *
 * <p>当目标距离超过最大窗口（{@value #MAX_WINDOW_SIZE} 格）时自动启用滚动窗口，把子目标截在窗口内侧边界，
 * 避免一次采样覆盖过大战区导致主线程抖动。</p>
 *
 * <p>线程：仅在服务端主线程调用，产出的 {@link NavGrid} 完全不可变，可安全交给后台规划线程。</p>
 */
public final class WorldNavGridSampler {

    /** 窗口围绕起终点额外留出的绕障边距（格）。 */
    public static final int WINDOW_MARGIN = 18;

    /** 单次采样窗口最大边长（格）：96×96 的 EDT 与采样耗时在亚毫秒到 1~2 ms 量级。 */
    public static final int MAX_WINDOW_SIZE = 96;

    /** 相邻格允许的最大可通行高差（m）：放行 0.5 m 半砖与缓坡，挡住 1.0 m 垂直墙与深坑。 */
    public static final double MAX_STEP_HEIGHT = 0.55;

    /** 相对当前接地高度的垂直搜索范围（格）。 */
    private static final int SCAN_UP_BLOCKS = 4;
    private static final int SCAN_DOWN_BLOCKS = 5;

    /** 树叶等可碾碎弱障碍落在车身净空内时的软代价倍率（优先绕行，窄路必要时可穿行）。 */
    private static final float LEAVES_SOFT_COST = 2.5f;

    /** 滚动窗口截断子目标时离窗口边缘留出的内缩边距（格）。 */
    private static final double CLIP_EDGE_INSET = 4.0;

    /**
     * 一次局部世界采样的不可变结果。
     *
     * @param grid 不可变 2D 可行驶栅格快照（含精确 EDT）
     * @param goalX 规划器实际使用的目标 X（若目标超窗则已截断到窗口内侧）
     * @param goalZ 规划器实际使用的目标 Z（若目标超窗则已截断到窗口内侧）
     * @param goalClipped 原始目标是否超出窗口而被截断为中间滚动子目标
     * @param startGrounded 车辆起点附近是否找到有效支撑地面（用于区分真实地面与浮空测试场）
     */
    public record Sample(
            NavGrid grid,
            double goalX,
            double goalZ,
            boolean goalClipped,
            boolean startGrounded) {
    }

    private WorldNavGridSampler() {
    }

    /**
     * 在主线程采样局部地形窗口并构建不可变 {@link NavGrid}。
     *
     * @param level 服务端世界
     * @param startX 车辆控制点 X（格）
     * @param startZ 车辆控制点 Z（格）
     * @param refGroundY 车辆参考接地高度 Y（格）
     * @param goalX 期望目标 X（格）
     * @param goalZ 期望目标 Z（格）
     * @param vehicleHeight 车体所需净空高度（m）
     * @return 局部世界快照与有效子目标
     */
    public static Sample sample(Level level, double startX, double startZ, double refGroundY,
                                double goalX, double goalZ, double vehicleHeight) {
        double clearanceHeight = Math.max(1.0, vehicleHeight);
        int startBx = (int) Math.floor(startX);
        int startBz = (int) Math.floor(startZ);
        int goalBx = (int) Math.floor(goalX);
        int goalBz = (int) Math.floor(goalZ);

        int rawMinX = Math.min(startBx, goalBx) - WINDOW_MARGIN;
        int rawMaxX = Math.max(startBx, goalBx) + WINDOW_MARGIN;
        int rawMinZ = Math.min(startBz, goalBz) - WINDOW_MARGIN;
        int rawMaxZ = Math.max(startBz, goalBz) + WINDOW_MARGIN;

        int minX;
        int width;
        if (rawMaxX - rawMinX + 1 <= MAX_WINDOW_SIZE) {
            minX = rawMinX;
            width = rawMaxX - rawMinX + 1;
        } else {
            width = MAX_WINDOW_SIZE;
            minX = goalBx >= startBx ? startBx - WINDOW_MARGIN : startBx - (MAX_WINDOW_SIZE - 1 - WINDOW_MARGIN);
        }

        int minZ;
        int height;
        if (rawMaxZ - rawMinZ + 1 <= MAX_WINDOW_SIZE) {
            minZ = rawMinZ;
            height = rawMaxZ - rawMinZ + 1;
        } else {
            height = MAX_WINDOW_SIZE;
            minZ = goalBz >= startBz ? startBz - WINDOW_MARGIN : startBz - (MAX_WINDOW_SIZE - 1 - WINDOW_MARGIN);
        }

        // 若目标落在窗口外，沿起点→目标方向把子目标截到窗口内侧，形成滚动窗口导航
        double effGoalX = goalX;
        double effGoalZ = goalZ;
        boolean clipped = false;
        double innerMinX = minX + CLIP_EDGE_INSET;
        double innerMaxX = minX + width - CLIP_EDGE_INSET;
        double innerMinZ = minZ + CLIP_EDGE_INSET;
        double innerMaxZ = minZ + height - CLIP_EDGE_INSET;
        if (effGoalX < innerMinX || effGoalX > innerMaxX || effGoalZ < innerMinZ || effGoalZ > innerMaxZ) {
            double dx = effGoalX - startX;
            double dz = effGoalZ - startZ;
            double t = 1.0;
            if (dx > 1.0e-6) t = Math.min(t, (innerMaxX - startX) / dx);
            else if (dx < -1.0e-6) t = Math.min(t, (innerMinX - startX) / dx);
            if (dz > 1.0e-6) t = Math.min(t, (innerMaxZ - startZ) / dz);
            else if (dz < -1.0e-6) t = Math.min(t, (innerMinZ - startZ) / dz);
            t = Math.max(0.0, Math.min(1.0, t));
            effGoalX = startX + dx * t;
            effGoalZ = startZ + dz * t;
            clipped = true;
        }

        int total = width * height;
        double[] groundY = new double[total];
        Arrays.fill(groundY, Double.NaN);
        float[] softCosts = new float[total];

        int refBlockY = (int) Math.floor(refGroundY);
        int worldMinY = level.getMinBuildHeight();
        int worldMaxY = level.getMaxBuildHeight() - 1;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        // 第一遍：逐列查找带车顶净空的支撑地表
        for (int gz = 0; gz < height; gz++) {
            int bz = minZ + gz;
            int rowOffset = gz * width;
            for (int gx = 0; gx < width; gx++) {
                int bx = minX + gx;
                cursor.set(bx, refBlockY, bz);
                if (!level.hasChunkAt(cursor)) {
                    continue;
                }
                ColumnResult col = sampleColumn(level, cursor, bx, bz, refGroundY, refBlockY,
                        worldMinY, worldMaxY, clearanceHeight);
                if (Double.isFinite(col.groundY)) {
                    groundY[rowOffset + gx] = col.groundY;
                    softCosts[rowOffset + gx] = col.softCost;
                }
            }
        }

        // 第二遍：从起点附近起沿连续地表（相邻高差 <= MAX_STEP_HEIGHT）做 4 连通洪泛
        int startGx = Math.max(0, Math.min(width - 1, startBx - minX));
        int startGz = Math.max(0, Math.min(height - 1, startBz - minZ));
        int seedIdx = findSeedCell(groundY, width, height, startGx, startGz);
        boolean startGrounded = seedIdx >= 0;

        boolean[] reachable = new boolean[total];
        if (startGrounded) {
            int[] queue = new int[total];
            int head = 0;
            int tail = 0;
            reachable[seedIdx] = true;
            queue[tail++] = seedIdx;
            final int[] dx4 = {1, -1, 0, 0};
            final int[] dz4 = {0, 0, 1, -1};
            while (head < tail) {
                int curr = queue[head++];
                double currY = groundY[curr];
                int cx = curr % width;
                int cz = curr / width;
                for (int d = 0; d < 4; d++) {
                    int nx = cx + dx4[d];
                    int nz = cz + dz4[d];
                    if (nx < 0 || nx >= width || nz < 0 || nz >= height) {
                        continue;
                    }
                    int next = nz * width + nx;
                    if (reachable[next]) {
                        continue;
                    }
                    double nextY = groundY[next];
                    if (Double.isFinite(nextY) && Math.abs(nextY - currY) <= MAX_STEP_HEIGHT) {
                        reachable[next] = true;
                        queue[tail++] = next;
                    }
                }
            }
        }

        NavGrid.Builder builder = NavGrid.builder(minX, minZ, 1.0, width, height);
        for (int gz = 0; gz < height; gz++) {
            int rowOffset = gz * width;
            for (int gx = 0; gx < width; gx++) {
                int idx = rowOffset + gx;
                if (!reachable[idx]) {
                    builder.setBlocked(gx, gz, true);
                } else if (softCosts[idx] > 0.0f) {
                    builder.setSoftCost(gx, gz, softCosts[idx]);
                }
            }
        }

        return new Sample(builder.build(), effGoalX, effGoalZ, clipped, startGrounded);
    }

    private record ColumnResult(double groundY, float softCost) {
        static final ColumnResult BLOCKED = new ColumnResult(Double.NaN, 0.0f);
    }

    private static ColumnResult sampleColumn(
            Level level, BlockPos.MutableBlockPos cursor, int bx, int bz,
            double refGroundY, int refBlockY, int worldMinY, int worldMaxY, double clearanceHeight) {
        int loY = Math.max(worldMinY, refBlockY - SCAN_DOWN_BLOCKS);
        int hiY = Math.min(worldMaxY, refBlockY + SCAN_UP_BLOCKS);

        double bestY = Double.NaN;
        double bestDelta = Double.POSITIVE_INFINITY;
        float bestSoft = 0.0f;

        for (int by = hiY; by >= loY; by--) {
            cursor.set(bx, by, bz);
            BlockState state = level.getBlockState(cursor);
            if (!state.getFluidState().isEmpty() || state.is(BlockTags.LEAVES)) {
                continue;
            }
            VoxelShape shape = state.getCollisionShape(level, cursor);
            if (shape.isEmpty()) {
                continue;
            }
            double topY = by + shape.max(Direction.Axis.Y);
            double delta = Math.abs(topY - refGroundY);
            if (delta >= bestDelta) {
                continue;
            }
            float headroomSoft = checkHeadroom(level, cursor, bx, bz, topY, clearanceHeight, worldMaxY);
            if (headroomSoft >= 0.0f) {
                bestY = topY;
                bestDelta = delta;
                bestSoft = headroomSoft;
            }
        }
        return Double.isFinite(bestY) ? new ColumnResult(bestY, bestSoft) : ColumnResult.BLOCKED;
    }

    /**
     * 检查 {@code [groundY, groundY + clearanceHeight]} 的垂直净空。
     *
     * @return 遇到刚性阻挡返回 {@code -1f}；畅通返回 {@code 0f}；仅含树叶类弱阻挡返回正软代价
     */
    private static float checkHeadroom(Level level, BlockPos.MutableBlockPos cursor, int bx, int bz,
                                       double groundY, double clearanceHeight, int worldMaxY) {
        int startY = (int) Math.floor(groundY + 0.05);
        int endY = Math.min(worldMaxY, (int) Math.ceil(groundY + clearanceHeight) - 1);
        float soft = 0.0f;
        for (int by = startY; by <= endY; by++) {
            cursor.set(bx, by, bz);
            BlockState state = level.getBlockState(cursor);
            if (!state.getFluidState().isEmpty()) {
                return -1.0f;
            }
            VoxelShape shape = state.getCollisionShape(level, cursor);
            if (shape.isEmpty()) {
                continue;
            }
            double blockMinY = by + shape.min(Direction.Axis.Y);
            double blockMaxY = by + shape.max(Direction.Axis.Y);
            if (blockMaxY <= groundY + 0.05 || blockMinY >= groundY + clearanceHeight) {
                continue;
            }
            if (state.is(BlockTags.LEAVES)) {
                soft = Math.max(soft, LEAVES_SOFT_COST);
                continue;
            }
            return -1.0f;
        }
        return soft;
    }

    private static int findSeedCell(double[] groundY, int width, int height, int startGx, int startGz) {
        int center = startGz * width + startGx;
        if (Double.isFinite(groundY[center])) {
            return center;
        }
        for (int r = 1; r <= 2; r++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dx = -r; dx <= r; dx++) {
                    int nx = startGx + dx;
                    int nz = startGz + dz;
                    if (nx >= 0 && nx < width && nz >= 0 && nz < height) {
                        int idx = nz * width + nx;
                        if (Double.isFinite(groundY[idx])) {
                            return idx;
                        }
                    }
                }
            }
        }
        return -1;
    }
}
