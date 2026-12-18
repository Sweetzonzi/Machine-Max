package io.github.sweetzonzi.machine_max.common.mech.vehicle;

import net.minecraft.core.BlockPos;

import java.util.Set;
import java.util.function.ToDoubleFunction;

/**
 * 表示一个物理步内的可爬高度范围。
 * <p>向下搜索留量只用于确认脚下支撑面；允许攀爬的高度始终从零件实际底部计算。</p>
 *
 * @param bottomY 零件当前最低点的世界高度，单位为米
 * @param stepHeight 允许攀爬的最大高度，单位为米；负值表示禁用攀爬
 */
record ClimbRange(float bottomY, float stepHeight) {
    private static final float SEARCH_BELOW = 0.1f;

    /**
     * 计算脚下支撑面搜索所从属的首个方块 Y 坐标。
     *
     * @param bottomY 零件当前最低点的世界高度，单位为米
     * @return 向下保留 {@link #SEARCH_BELOW} 搜索距离后所在方块的整数 Y 坐标
     */
    static int firstBlockY(float bottomY) {
        return (int) Math.floor(bottomY - SEARCH_BELOW);
    }

    /**
     * 从支撑面开始检查连续方块列，并在整列均可攀爬时写入结果集合。
     * <p>{@code topAt} 返回方块顶面的世界高度；遇到空格或非地表方块时应返回 {@link Double#NaN}。</p>
     *
     * @param x 方块列的世界 X 坐标
     * @param z 方块列的世界 Z 坐标
     * @param topAt 查询方块列中每个方块顶高的函数
     * @param result 接收符合高度范围的连续方块位置的可变集合
     */
    void collect(int x, int z, ToDoubleFunction<BlockPos> topAt, Set<BlockPos> result) {
        if (stepHeight < 0f) return;
        float searchY = bottomY - SEARCH_BELOW;
        BlockPos first = new BlockPos(x, firstBlockY(bottomY), z);
        BlockPos pos = first;
        while (true) {
            double top = topAt.applyAsDouble(pos);
            if (!Double.isFinite(top)) break;
            if (top <= searchY || top - bottomY > stepHeight) return;
            pos = pos.above();
        }
        // 整列通过后再加入，避免超高墙的下半部分单独触发抬升。
        for (BlockPos block = first; block.getY() < pos.getY(); block = block.above()) {
            result.add(block);
        }
    }
}
