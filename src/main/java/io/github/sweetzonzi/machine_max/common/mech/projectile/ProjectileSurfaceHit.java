package io.github.sweetzonzi.machine_max.common.mech.projectile;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * 服务端确认的一次表面扰动。保留雕刻前的方块状态，独立于弹道校正。
 *
 * @param point 表面世界坐标，格
 * @param normal 表面朝空气一侧的单位法线，六轴之一
 * @param direction 飞行单位向量
 * @param state 接触时材质
 * @param kind 介质及进出方向
 * @param tier 预设档位，0 小、1 中、2 大
 * @param scale 档内尺寸，0.75 至 1.30
 * @param projectileId 弹种音效查询用的投射物对象编号
 */
public record ProjectileSurfaceHit(Vec3 point, Vec3 normal, Vec3 direction, BlockState state,
                                   Kind kind, int tier, float scale, int projectileId) {
    public enum Kind { BLOCK_ENTRY, BLOCK_EXIT, WATER_ENTRY, WATER_EXIT }

    /**
     * 在物理线程将扰动强度换为离散粒子量和有限的档内尺度。
     * 水花由法向动能主导，水平擦水保留少量喷溅。固体同时考虑局部做功和入射动能，
     * 让高速穿过松土的弹体也能扬起尘土。爆炸只配小型接触碎屑。
     *
     * @param energy 当前动能，焦耳
     * @param fraction 固体表层局部耗能比例，水面传法向速度占比的平方
     * @param water 是否为水面
     * @param detonate 是否同时起爆
     * @return 供预设选档的非负强度
     */
    static double intensity(double energy, double fraction, boolean water, boolean detonate) {
        double floor = water ? 0.055 : 0.14;
        double value = energy * (floor + (1 - floor) * Math.clamp(fraction, 0, 1));
        if (!Double.isFinite(value) || value <= 0) return 0;
        return detonate ? Math.min(value, 8_000) : value;
    }

    /** @return 按接触强度选择的粒子量预设 */
    static int tier(double intensity) {
        return intensity < 15_000 ? 0 : intensity < 280_000 ? 1 : 2;
    }

    /** @return 随档内强度缓慢增加的尺寸，限制相邻档位边界的跳变 */
    static float scale(double intensity, int tier) {
        double reference = switch (tier) {
            case 0 -> 3_000;
            case 1 -> 65_000;
            default -> 1_200_000;
        };
        return (float) Math.clamp(Math.pow(intensity / reference, 0.10), 0.75, 1.30);
    }
}
