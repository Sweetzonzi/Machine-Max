package io.github.sweetzonzi.machine_max.common.mech.vehicle;

import com.jme3.math.Vector3f;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.Set;
import java.util.function.ToDoubleFunction;

/**
 * 描述可爬方块列与超出可爬高度的相邻方块列之间生成的临时轮面接触。
 * <p>虚拟立面使用水平法线，并交由现有地形接触流求解；预测接触的侵入深度为零。</p>
 *
 * @param obstacle 虚拟立面对应的障碍方块位置
 * @param normal 从障碍指向轮面的水平单位法线
 * @param penetration 当前几何侵入深度，单位为米
 * @param rise 障碍顶面高出零件当前底部的高度，单位为米
 * @param speculative 当前尚未侵入、但本步预测将接触时为 {@code true}
 */
public record ClimbWall(BlockPos obstacle, Vector3f normal, float penetration, float rise, boolean speculative) {
    @FunctionalInterface
    interface SideFace {
        /**
         * 判断指定方块侧面是否与轮面球心的投影范围相交。
         *
         * @param block 待检查方块的世界位置
         * @param face 待检查的方块侧面朝向
         * @param center 轮面球心的世界坐标，单位为米
         * @return 方块碰撞形状覆盖轮心投影时返回 {@code true}
         */
        boolean intersectsWheel(BlockPos block, Direction face, Vector3f center);
    }

    /**
     * 在当前接触附近搜索最可能阻挡轮面前进的临时虚拟立面。
     * <p>先按本物理步的速度外推轮心，再比较当前与预测侵入量；候选障碍必须紧邻连续可爬方块列，且
     * 碰撞形状侧面确实覆盖轮心高度。返回结果只描述接触几何，实际改写由调用方完成。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param contactBlock 当前 Bullet 接触对应的方块位置
     * @param center 当前轮面球心的世界坐标，单位为米
     * @param velocity 轮心的世界速度，单位为米每秒
     * @param radius 轮面球半径，单位为米
     * @param bottomY 零件当前最低点的世界高度，单位为米
     * @param stepHeight 允许攀爬的最大高度，单位为米
     * @param stepSeconds 一个物理步的时长，单位为秒
     * @param maxPenetration 写入实际接触的最大侵入深度，单位为米
     * @param climbableBlocks 当前物理步判定为可爬的方块集合
     * @param topAt 同步查询方块顶面世界高度的函数，不得持有传入的坐标。没有有效地表时返回非有限数
     * @param sideFace 检查方块碰撞形状是否覆盖候选侧面的函数
     * @return 预测侵入量最大的合格立面；没有合格候选时返回 {@code null}
     */
    static ClimbWall find(BlockPos contactBlock, Vector3f center, Vector3f velocity,
                          float radius, float bottomY, float stepHeight, float stepSeconds,
                          float maxPenetration, Set<BlockPos> climbableBlocks,
                          ToDoubleFunction<BlockPos> topAt, SideFace sideFace) {
        if (radius <= 0f || stepHeight < 0f || stepSeconds <= 0f || climbableBlocks.isEmpty()) return null;

        int firstY = ClimbRange.firstBlockY(bottomY);
        Vector3f nextCenter = new Vector3f(velocity).multLocal(stepSeconds).addLocal(center);
        // 仅供本次查表使用。返回的障碍坐标仍然是独立的不可变 BlockPos。
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        ClimbWall best = null;
        float bestPredictedPenetration = 0f;
        float bestApproachSpeed = 0f;

        for (int axis = 0; axis < 2; axis++) {
            boolean xAxis = axis == 0;
            float axisVelocity = xAxis ? velocity.x : velocity.z;

            int centerCell = floor(xAxis ? center.x : center.z);
            int contactCell = xAxis ? contactBlock.getX() : contactBlock.getZ();
            int minBoundary = Math.min(centerCell, contactCell) - 1;
            int maxBoundary = Math.max(centerCell, contactCell) + 2;
            float currentAxis = xAxis ? center.x : center.z;
            float nextAxis = xAxis ? nextCenter.x : nextCenter.z;
            for (int direction = 0; direction < 2; direction++) {
                boolean towardNegative = direction == 0;
                float normalAxis = towardNegative ? 1f : -1f;
                float approachSpeed = -axisVelocity * normalAxis;
                Direction face = xAxis
                        ? towardNegative ? Direction.EAST : Direction.WEST
                        : towardNegative ? Direction.SOUTH : Direction.NORTH;

                for (int boundary = minBoundary; boundary <= maxBoundary; boundary++) {
                    int sourceAxis = towardNegative ? boundary : boundary - 1;
                    int obstacleAxis = towardNegative ? boundary - 1 : boundary;
                    float signedDistance = (currentAxis - boundary) * normalAxis;
                    float predictedDistance = (nextAxis - boundary) * normalAxis;
                    float currentPenetration = radius - signedDistance;
                    float predictedPenetration = radius - predictedDistance;
                    if (currentPenetration <= 0f
                            && (approachSpeed <= 0f || predictedPenetration <= 0f)) continue;

                    int centerLateral = floor(xAxis ? center.z : center.x);
                    int contactLateral = xAxis ? contactBlock.getZ() : contactBlock.getX();
                    int lateralMin = Math.min(centerLateral, contactLateral) - 1;
                    int lateralMax = Math.max(centerLateral, contactLateral) + 1;
                    for (int lateral = lateralMin; lateral <= lateralMax; lateral++) {
                        int sourceX = xAxis ? sourceAxis : lateral;
                        int sourceZ = xAxis ? lateral : sourceAxis;
                        if (!climbableBlocks.contains(cursor.set(sourceX, firstY, sourceZ))) continue;

                        int obstacleX = xAxis ? obstacleAxis : lateral;
                        int obstacleZ = xAxis ? lateral : obstacleAxis;
                        double top = contiguousColumnTop(obstacleX, obstacleZ, firstY, bottomY, stepHeight, topAt, cursor);
                        float rise = (float) (top - bottomY);
                        if (!Double.isFinite(top) || rise <= stepHeight) continue;

                        int minFaceY = floor(Math.min(center.y, nextCenter.y)) - 1;
                        int maxFaceY = floor(Math.max(center.y, nextCenter.y)) + 1;
                        BlockPos faceBlock = null;
                        for (int y = minFaceY; y <= maxFaceY; y++) {
                            BlockPos candidate = new BlockPos(obstacleX, y, obstacleZ);
                            if (sideFace.intersectsWheel(candidate, face, center)
                                    || sideFace.intersectsWheel(candidate, face, nextCenter)) {
                                faceBlock = candidate;
                                break;
                            }
                        }
                        if (faceBlock == null) continue;

                        boolean speculative = currentPenetration <= 0f;
                        float penetration = speculative ? 0f
                                : Math.min(currentPenetration, maxPenetration);
                        if (best == null || predictedPenetration > bestPredictedPenetration
                                || (predictedPenetration == bestPredictedPenetration
                                && approachSpeed > bestApproachSpeed)) {
                            Vector3f normal = xAxis
                                    ? new Vector3f(normalAxis, 0f, 0f)
                                    : new Vector3f(0f, 0f, normalAxis);
                            best = new ClimbWall(faceBlock, normal, penetration, rise, speculative);
                            bestPredictedPenetration = predictedPenetration;
                            bestApproachSpeed = approachSpeed;
                        }
                    }
                }
            }
        }
        return best;
    }

    /**
     * 查询从首个支撑方块向上的连续地表列顶高。
     * <p>遇到空格或非地表方块时结束搜索；若整列均未发现有效地表，返回 {@link Double#NaN}。</p>
     *
     * @param x 方块列的世界 X 坐标
     * @param z 方块列的世界 Z 坐标
     * @param firstY 支撑面搜索的首个方块 Y 坐标
     * @param bottomY 零件当前最低点的世界高度，单位为米
     * @param stepHeight 允许攀爬的最大高度，单位为米
     * @param topAt 查询方块顶面世界高度的函数
     * @param cursor 本次查表使用的临时坐标，只在查询期间有效
     * @return 连续地表列的顶面世界高度；未找到有效列时返回 {@link Double#NaN}
     */
    private static double contiguousColumnTop(int x, int z, int firstY, float bottomY, float stepHeight,
                                              ToDoubleFunction<BlockPos> topAt, BlockPos.MutableBlockPos cursor) {
        float searchY = bottomY - 0.1f;
        double top = Double.NaN;
        for (int y = firstY; ; y++) {
            double nextTop = topAt.applyAsDouble(cursor.set(x, y, z));
            if (!Double.isFinite(nextTop) || nextTop <= searchY) return top;
            top = nextTop;
            if (top - bottomY > stepHeight) return top;
        }
    }

    /**
     * 对方块坐标使用向负无穷取整，保证负坐标落在正确的方块格内。
     *
     * @param value 世界坐标值
     * @return 不大于输入值的最大整数
     */
    private static int floor(float value) {
        return (int) Math.floor(value);
    }
}
