package io.github.sweetzonzi.machine_max.client.render.post;

/** 逐灯决定 S3 软遮挡的采样数。内容包与回放工具共用同一套规则。 */
final class LightShadowBudget {
    private LightShadowBudget() {}

    /**
     * 半径控制最长采样段，5 m 的小灯取 8 点，16 m 的头灯取 32 点，中间线性插值。
     * 辐照度按距离平方衰减，故用强度平方根估计亮区尺度，强度 4 对应 8 点。
     * 两者取大后一次取整。使用标称值，避免镜头移动、全局倍率或时间包络改变采样位置。
     */
    static int samples(float radius, float baseIntensity) {
        float byRange = 8f + (radius - 5f) * (24f / 11f);
        float byBrightness = 4f * (float) Math.sqrt(baseIntensity);
        return Math.clamp(Math.round(Math.max(byRange, byBrightness)), 8, 32);
    }
}
