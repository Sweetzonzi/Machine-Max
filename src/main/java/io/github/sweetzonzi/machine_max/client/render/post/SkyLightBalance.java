package io.github.sweetzonzi.machine_max.client.render.post;

import com.mojang.blaze3d.platform.NativeImage;

/** 露天天光的白平衡系数，乘在原版纹理与 Lightmap 相乘的编码空间中。 */
record SkyLightBalance(float red, float green, float blue) {
    static final SkyLightBalance NEUTRAL = new SkyLightBalance(1f, 1f, 1f);

    /** AFTER_LEVEL 时原版已更新 CPU 副本。只借用三个像素，不持有图像或读取 GPU。 */
    static SkyLightBalance sample(NativeImage pixels) {
        if (pixels == null || pixels.getWidth() != 16 || pixels.getHeight() != 16
                || pixels.format() != NativeImage.Format.RGBA) return NEUTRAL;
        return fromPixels(pixels.getPixelRGBA(0, 15), pixels.getPixelRGBA(0, 0), pixels.getPixelRGBA(15, 15));
    }

    /** NativeImage 1.21.1 返回 ABGR。暗端与满亮只估计可信度，扣除暗端会扭曲实际的通道比例。 */
    static SkyLightBalance fromPixels(int sky, int dark, int full) {
        float floor = luma(dark);
        float range = luma(full) - floor;
        float y = luma(sky);
        if (range <= 0f || y <= floor) return NEUTRAL;
        // 露天与全暗相差不足动态范围的 10% 时淡出校正，避免放大极暗环境中的量化误差。
        float weight = Math.min(1f, (y - floor) / (0.1f * range));
        return new SkyLightBalance(scale(sky & 255, y, weight), scale(sky >> 8 & 255, y, weight),
                scale(sky >> 16 & 255, y, weight));
    }

    private static float scale(int channel, float y, float weight) {
        float ratio = Math.clamp(y / Math.max(channel, 1), 0.5f, 2f);
        return 1f + (ratio - 1f) * weight;
    }

    private static float luma(int color) {
        return (color & 255) * 0.2126f + (color >> 8 & 255) * 0.7152f + (color >> 16 & 255) * 0.0722f;
    }
}
