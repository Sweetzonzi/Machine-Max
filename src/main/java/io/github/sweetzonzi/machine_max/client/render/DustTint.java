package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleMolangEnvironment;
import cn.solarmoon.spark_core.particle.common.data.EmitterPreset;
import cn.solarmoon.spark_core.particle.common.data.IEmitterComponent;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 客户端主线程从当前资源包的方块碎屑图取色。以图集精灵为弱键，资源重载时跟随精灵失效。
 * 同一份颜色可以被多台车使用，变量只写入各自的发射器环境。
 *
 * @param red 红分量，0 到 1
 * @param green 绿分量，0 到 1
 * @param blue 蓝分量，0 到 1
 */
record DustTint(float red, float green, float blue) implements IEmitterComponent {
    private static final Map<TextureAtlasSprite, DustTint> COLORS = new WeakHashMap<>();
    private static final DustTint FALLBACK = new DustTint(0, 0, 0);

    /**
     * 客户端主线程在新发射器创建时附加取色组件。资源包缺图或全透明时保留粒子定义的配色。
     *
     * @param base 内容包粒子定义
     * @param state 接触方块
     * @param impact 法向撞速，米每秒，减少粒子档传零
     * @return 带有独立取色组件的定义，其他预编译组件与资源定义共享
     */
    static ParticleEffectDefinition apply(ParticleEffectDefinition base, BlockState state, float impact) {
        var color = fromBlock(state);
        if (color == FALLBACK) return base;
        // 单帧撞击在原发射器的首步额外扬起少量浮尘，持续接触由稳态出生率控制。
        int burst = Math.clamp((int) (impact * 0.55f), 1, 6);
        return withParameters(base, color, impact >= 2
                ? (buffer, dt, env) -> env.setVariable("ground_burst", burst) : null);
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
     * 客户端主线程给本次地表效果附加独立参数。
     *
     * @param base 已编译的粒子定义
     * @param color 取样颜色，水花与火星等固定色效果传 null
     * @param parameters 本次发射所需的 MoLang 参数，无额外参数时传 null
     * @return 共享预编译表达式的粒子定义
     */
    static ParticleEffectDefinition withParameters(ParticleEffectDefinition base, @Nullable DustTint color,
                                                   @Nullable IEmitterComponent parameters) {
        var preset = base.getEmitterPreset();
        // 形状组件在 onSpawn 中读取本次出生的参数，参数组件必须先执行。
        var components = new ArrayList<IEmitterComponent>(preset.getAllComponents().length + 2);
        if (parameters != null) components.add(parameters);
        if (color != null && color != FALLBACK) components.add(color);
        components.addAll(Arrays.asList(preset.getAllComponents()));
        var colored = new EmitterPreset(components, preset.getDefinitions(), preset.hasLocalPosition(),
                preset.hasLocalRotation(), preset.hasLocalVelocity(), preset.getSpawnRateExpr(),
                preset.getMaxParticlesExpr(), preset.getExpirationExpr(), preset.getActiveTimeExpr(),
                preset.getNumParticlesExpr());
        return new ParticleEffectDefinition(base.getIdentifier(), base.getDescription(), colored,
                base.getParticlePreset(), base.getCurves(), base.getEvents());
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
     * @param r 原图红分量，0 到 1
     * @param g 原图绿分量，0 到 1
     * @param b 原图蓝分量，0 到 1
     * @return 保持色相顺序的浅色
     */
    static DustTint lighten(float r, float g, float b) {
        float neutral = 0.32f + 0.12f * (0.30f * r + 0.59f * g + 0.11f * b);
        return new DustTint(neutral + 0.56f * r, neutral + 0.56f * g, neutral + 0.56f * b);
    }

    /**
     * 客户端主线程在首个粒子出生前固定颜色，跨入另一种方块时旧尘团保持出生时的色调。
     *
     * @param env 当前发射器私有的 MoLang 环境
     */
    @Override
    public void onCreate(ParticleMolangEnvironment env) {
        env.setVariable("ground_red", red);
        env.setVariable("ground_green", green);
        env.setVariable("ground_blue", blue);
    }

    /**
     * 客户端主线程的颜色初始化只执行一次，逐帧阶段无需写入。
     *
     * @param particles 当前粒子缓冲区
     * @param delta 本次逻辑步长，秒
     * @param env 当前发射器私有的 MoLang 环境
     */
    @Override
    public void tick(ParticleArray particles, float delta, ParticleMolangEnvironment env) {}
}
