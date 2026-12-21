package io.github.sweetzonzi.machine_max.common.mech.projectile.type;

import com.jme3.math.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 校验椭圆散布采样覆盖椭圆内部，而不是沿椭圆周分布。 */
class BallisticProjectileSpreadTest {

    /**
     * 以单位圆盘内的半径统计样本密度：面积均匀分布的半径均值为 2/3，
     * 半径落在 [0, 0.5) 的比例为 1/4。若样本固定在椭圆周上，这两个读数分别是 1 与 0。
     */
    @Test
    void samplesUniformlyInsideEllipseInsteadOfOnRim() {
        Vector3f direction = new Vector3f(0f, 0f, -1f);
        float hRad = 0.1f;
        float vRad = 0.05f;
        int samples = 50_000;
        double radiusSum = 0d;
        int inner = 0;
        for (int i = 0; i < samples; i++) {
            Vector3f sample = EllipticalSpread.sample(direction, hRad, vRad);
            assertEquals(1f, sample.length(), 1e-4f, "散布结果必须是单位方向");
            // 小角度下，右/上分量分别近似等于 hOffset、vOffset；归一化到单位椭圆后应落在圆盘内。
            double u = sample.x / hRad;
            double v = sample.y / vRad;
            double radius = Math.sqrt(u * u + v * v);
            assertTrue(radius <= 1.0001d, "样本不得越出椭圆边界，实测半径 " + radius);
            radiusSum += radius;
            if (radius < 0.5d) inner++;
        }

        double meanRadius = radiusSum / samples;
        double innerFraction = inner / (double) samples;
        assertEquals(2d / 3d, meanRadius, 0.015d, "半径均值应接近面积均匀分布的 2/3");
        assertEquals(0.25d, innerFraction, 0.02d, "内半圆样本占比应接近面积占比 1/4");
    }
}
