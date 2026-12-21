package io.github.sweetzonzi.machine_max.common.mech.projectile.type;

import com.jme3.math.Vector3f;

import java.util.concurrent.ThreadLocalRandom;

/**
 * 椭圆锥散布的纯数学采样，不依赖 Minecraft 注册表，可脱离游戏单测。
 * <p>
 * <b>调用线程：</b>任意线程（使用 {@link ThreadLocalRandom}）。
 */
final class EllipticalSpread {

    private EllipticalSpread() {
    }

    /**
     * 在基准方向的局部坐标系中，以水平/垂直半角为椭圆边界，在锥内按面积均匀采样。
     *
     * @param direction 基准发射方向（单位向量）
     * @param hRad      水平散布半角（弧度，非负）
     * @param vRad      垂直散布半角（弧度，非负）
     * @return 散布后的单位方向向量；两个半角都不大于零时原样返回 {@code direction}
     */
    static Vector3f sample(Vector3f direction, float hRad, float vRad) {
        if (hRad <= 0f && vRad <= 0f) return direction;

        var random = ThreadLocalRandom.current();

        // 构建局部坐标系：right = direction × up, localUp = right × direction
        Vector3f up;
        if (Math.abs(direction.y) < 0.99f) {
            up = new Vector3f(0, 1, 0);
        } else {
            up = new Vector3f(1, 0, 0);
        }
        Vector3f right = direction.cross(up).normalize();
        Vector3f localUp = right.cross(direction).normalize();

        // 椭圆锥内按面积均匀采样：半径取 sqrt(U) 才能让单位圆盘内密度均匀
        double theta = random.nextDouble() * 2 * Math.PI;
        double radius = Math.sqrt(random.nextDouble());
        double hOffset = Math.cos(theta) * hRad * radius;
        double vOffset = Math.sin(theta) * vRad * radius;
        double radialDist = Math.sqrt(hOffset * hOffset + vOffset * vOffset);

        if (radialDist < 1e-10) return direction;

        double cosRadial = Math.cos(radialDist);
        double sinRadial = Math.sin(radialDist);

        return direction.mult((float) cosRadial)
            .addLocal(right.mult((float) (sinRadial * hOffset / radialDist)))
            .addLocal(localUp.mult((float) (sinRadial * vOffset / radialDist)))
            .normalize();
    }
}
