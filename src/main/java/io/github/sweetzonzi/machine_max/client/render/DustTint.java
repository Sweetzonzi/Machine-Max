package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * 客户端主线程从当前资源包的方块碎屑图取色。以图集精灵为弱键，资源重载时跟随精灵失效。
 * 同一份颜色可以被多台车使用，变量只写入各自的发射器实例。
 *
 * @param red 红分量，0 到 1
 * @param green 绿分量，0 到 1
 * @param blue 蓝分量，0 到 1
 */
record DustTint(float red, float green, float blue) {
    private static final Map<TextureAtlasSprite, DustTint> COLORS = new WeakHashMap<>();
    private static final DustTint FALLBACK = new DustTint(0, 0, 0);

    /**
     * 客户端主线程在新发射器创建时写入方块取色，强撞击时再写入首步额外浮尘量。
     * 资源包缺图或全透明时保留粒子定义的默认配色。
     *
     * @param emitter 待加入管理器的发射器
     * @param state 接触方块
     * @param impact 法向撞速，米每秒，减少粒子档传零
     */
    static void apply(ParticleEmitterInstance emitter, BlockState state, float impact) {
        var color = fromBlock(state);
        if (color == FALLBACK) return;
        color.applyTo(emitter);
        if (impact >= 2) {
            emitter.setVariable("ground_burst", Math.clamp((int) (impact * 0.55f), 1, 6));
        }
    }

    /**
     * 客户端主线程把本份取色写入发射器实例的 MoLang 变量。
     *
     * @param emitter 目标发射器
     */
    void applyTo(ParticleEmitterInstance emitter) {
        emitter.setVariables(Map.of(
                "ground_red", red,
                "ground_green", green,
                "ground_blue", blue));
    }

    /**
     * 客户端主线程按方块模型取色。车辆与投射物共用精灵缓存。
     *
     * @param state 接触发生时的方块状态
     * @return 浅化后的颜色，精灵缺失或透明时返回使用粒子默认色的标记
     */
    static DustTint fromBlock(BlockState state) {
        var sprite = Minecraft.getInstance().getBlockRenderer().getBlockModelShaper().getParticleIcon(state);
        return COLORS.computeIfAbsent(sprite, DustTint::sample);
    }

    /**
     * 客户端主线程从首帧最多采样 16 × 16 个像素，按不透明度加权，忽略透明区域。
     *
     * @param sprite 方块模型指定的碎屑图
     * @return 归一化扬尘色，缺图与全透明图返回默认标记
     */
    private static DustTint sample(TextureAtlasSprite sprite) {
        var image = sprite.contents();
        if (image.name().equals(MissingTextureAtlasSprite.getLocation())) return FALLBACK;
        int dx = Math.ceilDiv(image.width(), 16), dy = Math.ceilDiv(image.height(), 16);
        int r = 0, g = 0, b = 0, weight = 0;
        for (int y = dy / 2; y < image.height(); y += dy) {
            for (int x = dx / 2; x < image.width(); x += dx) {
                int abgr = sprite.getPixelRGBA(0, x, y);
                int a = abgr >>> 24;
                weight += a;
                r += (abgr & 255) * a;
                g += ((abgr >>> 8) & 255) * a;
                b += ((abgr >>> 16) & 255) * a;
            }
        }
        if (weight == 0) return FALLBACK;
        float divisor = 255f * weight;
        return lighten(r / divisor, g / divisor, b / divisor);
    }

    /**
     * 客户端主线程将碎屑颜色向浅灰和白色混合，降低悬浮粉尘的饱和度。
     *
     * @param r 红分量，0 到 1
     * @param g 绿分量，0 到 1
     * @param b 蓝分量，0 到 1
     * @return 保持色相顺序的浅色
     */
    static DustTint lighten(float r, float g, float b) {
        float neutral = 0.32f + 0.12f * (0.30f * r + 0.59f * g + 0.11f * b);
        return new DustTint(neutral + 0.56f * r, neutral + 0.56f * g, neutral + 0.56f * b);
    }
}
