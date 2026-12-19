package io.github.sweetzonzi.machine_max.common.mech.vehicle.roi;

/** 每个观察者独立申请远处载具。距离按格计，时间按游戏 tick 计。 */
public final class VehicleInterest {
    public static final int NEAR = 128;
    public static final int RANGE = 4096;
    public static final int MAX_REQUESTS = 96;
    public static final int RENEW_TICKS = 20;
    public static final int LEASE_TICKS = 60;
    public static final int HOLD_TICKS = 40;
    public static final int POSITION_INTERVAL = 10;
    public static final int ACTIVATIONS_PER_TICK = 4;

    private VehicleInterest() {}

    /**
     * 客户端主线程以相机局部坐标测试包围球。四个侧平面向外留出移动和转镜余量。
     * 角尺寸使用几何半径，移动余量只影响预取，避免把很小的物体放大成主要目标。
     *
     * @param depth 前向投影，格
     * @param horizontal 横向投影，格
     * @param vertical 纵向投影，格
     * @param radius 几何包围半径，格
     * @param tanHalfFov 垂直半视角的正切
     * @param aspect 视口宽高比
     * @param height 视口物理像素高度
     * @return 候选的优先级，越大越靠前，零表示视锥外、过小或参数无效
     */
    public static double priority(double depth, double horizontal, double vertical, double radius,
                                  double tanHalfFov, double aspect, int height) {
        if (!(radius > 0 && tanHalfFov > 0 && aspect > 0 && height > 0)) return 0;
        double distance = Math.sqrt(depth * depth + horizontal * horizontal + vertical * vertical);
        if (!Double.isFinite(distance) || !Double.isFinite(radius)) return 0;
        if (distance <= radius + 32) return Double.MAX_VALUE;
        double pad = radius + 20;
        double tanX = tanHalfFov * aspect;
        if (depth < -pad || Math.abs(horizontal) > depth * tanX + pad * Math.hypot(1, tanX)
                || Math.abs(vertical) > depth * tanHalfFov + pad * Math.hypot(1, tanHalfFov)) return 0;
        double pixels = radius * height / (distance * tanHalfFov);
        if (pixels < 2) return 0;
        double offset = Math.hypot(horizontal / tanX, vertical / tanHalfFov);
        return pixels / (1 + offset / distance);
    }
}
