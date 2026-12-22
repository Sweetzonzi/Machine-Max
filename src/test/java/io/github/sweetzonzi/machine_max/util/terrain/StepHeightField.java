package io.github.sweetzonzi.machine_max.util.terrain;

import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField;

/**
 * 使用合成硬质台阶为高度场测试提供输入数据。
 * <p>测试仍经过生产实现中的平滑、插值与法线计算，不依赖区块快照。</p>
 */
public final class StepHeightField {
    /**
     * 构造沿世界 X 方向从零高度升至指定高度的合成台阶高度场。
     *
     * @param height 台阶上表面的高度，单位为方块
     * @return 已完成三轮平滑处理、可直接用于接触求解的高度场
     */
    public static LocalHeightField atX3(float height) {
        var field = new LocalHeightField(3);
        for (int x = 0; x < 7; x++) {
            for (int z = 0; z < 7; z++) {
                field.setColumn(x, z, LocalHeightField.SurfaceType.HARD, x < 3 ? 0f : height);
            }
        }
        field.smooth();
        return field;
    }
}
