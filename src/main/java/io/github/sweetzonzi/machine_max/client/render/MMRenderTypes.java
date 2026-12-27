package io.github.sweetzonzi.machine_max.client.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.Util;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;

import java.util.OptionalDouble;
import java.util.function.Function;

import static net.minecraft.client.renderer.RenderStateShard.*;

public class MMRenderTypes {
    // Spark 贴花使用 (-1, -10) 且只写颜色。做旧层保持相同斜率，实色处多偏移六个深度单位。
    private static final LayeringStateShard WEAR_LAYER = new LayeringStateShard("machine_max_wear", () -> {
        RenderSystem.polygonOffset(-1f, -16f);
        RenderSystem.enablePolygonOffset();
    }, () -> {
        RenderSystem.polygonOffset(0f, 0f);
        RenderSystem.disablePolygonOffset();
    });

    public static final Function<ResourceLocation, RenderType> WEAR_OVER_DECALS = Util.memoize(texture -> RenderType.create(
            "machine_max_wear", DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.QUADS, 1536,
            RenderType.CompositeState.builder()
                    .setShaderState(RENDERTYPE_ENTITY_CUTOUT_SHADER)
                    .setTextureState(new TextureStateShard(texture, false, false))
                    .setLightmapState(LIGHTMAP).setOverlayState(OVERLAY)
                    .setLayeringState(WEAR_LAYER)
                    .setDepthTestState(LEQUAL_DEPTH_TEST).setWriteMaskState(COLOR_DEPTH_WRITE)
                    .createCompositeState(true)));

    /** 涂装视口的部件标识。原版轮廓着色器按贴图透明度裁剪，写入当前离屏目标的深度和标识色。 */
    public static final Function<ResourceLocation, RenderType> PAINT_MASK = Util.memoize(texture -> RenderType.create(
            "machine_max_paint_mask", DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS, 1536,
            RenderType.CompositeState.builder()
                    .setShaderState(RENDERTYPE_OUTLINE_SHADER)
                    .setTextureState(new TextureStateShard(texture, false, false))
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setWriteMaskState(COLOR_DEPTH_WRITE)
                    .createCompositeState(false)));

    /**
     * 永远显示在最前的彩色线框（无深度测试）
     */
    public static final RenderType LINES_ALWAYS_VISIBLE = RenderType.create(
            "machine_max_lines_always_visible",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.LINES,
            1536,
            RenderType.CompositeState.builder()
                    .setShaderState(RENDERTYPE_LINES_SHADER)
                    .setLineState(new LineStateShard(OptionalDouble.empty()))
                    .setLayeringState(NO_LAYERING)
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setOutputState(ITEM_ENTITY_TARGET)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(NO_DEPTH_TEST)
                    .createCompositeState(false)
    );

    /**
     * 永远显示在最前的纯色几何体（无深度测试）
     * <p>
     * 适用于：
     * - 3D HUD 面板
     * - Debug Mesh
     * - 高亮模型覆盖层
     * - 半透明信息层
     */
    public static final RenderType SOLID_ALWAYS_VISIBLE = RenderType.create(
            "machine_max_solid_always_visible",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            1536,
            false,
            true,
            RenderType.CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setLayeringState(NO_LAYERING)
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setOutputState(ITEM_ENTITY_TARGET)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(NO_DEPTH_TEST)
                    .createCompositeState(false)
    );

    /**
     * 半透明纯色几何体（双面、不测也不写深度、输出到主目标）。
     * <p>
     * 与 {@link #SOLID_ALWAYS_VISIBLE} 的状态只差输出目标：那条走 {@code ITEM_ENTITY_TARGET}，
     * 是给世界渲染通道里的 3D HUD 用的；GUI 图层不在那条通道里，输出到主目标才不会依赖
     * 世界渲染器的重定向。几何本身一样：所有面都参与混合，累积出“看穿外壳”的透视感。
     * <p>
     * 叠加次序由提交顺序决定，所以调用方必须先提交外壳、再提交内构，内构颜色才压得住外壳。
     * <p>
     * 适用于：
     * - 透视剪影（座位图）
     * - GUI 里的半透明全息层
     */
    public static final RenderType SOLID_XRAY = RenderType.create(
            "machine_max_solid_xray",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            1536,
            false,
            true,
            RenderType.CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setLayeringState(NO_LAYERING)
                    .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
                    .setOutputState(MAIN_TARGET)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(NO_DEPTH_TEST)
                    .createCompositeState(false)
    );

    /**
     * 维护预览的不透明模型层。离屏同时写入颜色和深度，使车壳按前后关系遮挡；标注由界面单独绘制。
     */
    public static final RenderType MAINTENANCE_SOLID = RenderType.create(
            "machine_max_maintenance_solid",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            1536,
            false,
            false,
            RenderType.CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setTransparencyState(NO_TRANSPARENCY)
                    .setWriteMaskState(COLOR_DEPTH_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .createCompositeState(false)
    );

    /**
     * 加法混合的纯色几何体（有深度测试）
     * 适用于：
     * - 世界中的能量体
     * - 发光覆盖层
     * - 需要被遮挡的高亮模型
     */
    public static final RenderType ADD_SOLID_DEPTH = RenderType.create(
            "machine_max_additive_solid_depth",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            1536,
            false,
            true,
            RenderType.CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setLayeringState(NO_LAYERING)
                    .setTransparencyState(ADDITIVE_TRANSPARENCY)
                    .setOutputState(ITEM_ENTITY_TARGET)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .createCompositeState(false)
    );

    public static final RenderType ADD_SOLID_ALWAYS_VISIBLE = RenderType.create(
            "machine_max_additive_solid_always_visible",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            1536,
            false,
            true,
            RenderType.CompositeState.builder()
                    .setShaderState(POSITION_COLOR_SHADER)
                    .setLayeringState(NO_LAYERING)
                    .setTransparencyState(ADDITIVE_TRANSPARENCY)
                    .setOutputState(ITEM_ENTITY_TARGET)
                    .setWriteMaskState(COLOR_WRITE)
                    .setCullState(NO_CULL)
                    .setDepthTestState(NO_DEPTH_TEST)
                    .createCompositeState(false)
    );

    /**
     * 自发光曳光线（加法混合 + LINES 模式 + 深度测试），按线宽缓存。
     * <p>
     * 使用 {@link Util#memoize} 按 {@code width} 参数缓存 RenderType 实例，
     * 相同宽度返回同一实例，与 vanilla {@code RenderType.outline(ResourceLocation)} 同模式。
     * <p>
     * 适用于投射物曳光效果，自发光但会被障碍物遮挡。
     * 线宽通过 {@link LineStateShard} 传递给 OpenGL glLineWidth。
     *
     * @param width 线宽（像素），默认 2.0
     */
    private static final Function<Double, RenderType> TRACER_LINE = Util.memoize(width ->
            RenderType.create(
                    "machine_max_tracer_line",
                    DefaultVertexFormat.POSITION_COLOR,
                    VertexFormat.Mode.LINES,
                    1536,
                    RenderType.CompositeState.builder()
                            .setShaderState(RENDERTYPE_LINES_SHADER)
                            .setLineState(new LineStateShard(OptionalDouble.of(width)))
                            .setLayeringState(NO_LAYERING)
                            .setTransparencyState(ADDITIVE_TRANSPARENCY)
                            .setOutputState(ITEM_ENTITY_TARGET)
                            .setWriteMaskState(COLOR_WRITE)
                            .setCullState(NO_CULL)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .createCompositeState(false)
            )
    );

    public static RenderType tracerLine(double width) {
        return TRACER_LINE.apply(width);
    }

    /**
     * 内构查看剪影 RenderType — 带 UV 采样做 alpha 遮罩，输出不透明耐久样式色。
     * 使用 {@link DefaultVertexFormat#NEW_ENTITY}（含 UV0），片段着色器丢弃透明像素。
     * 关闭混合与上传排序，使用最近邻过滤，避免区域边界颜色插值产生伪边缘。
     */
    private static final Function<ResourceLocation, RenderType> INSPECTOR_SILHOUETTE = Util.memoize(texture ->
            RenderType.create(
                    "machine_max_inspector_silhouette",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    1536,
                    false, false,
                    RenderType.CompositeState.builder()
                            .setShaderState(new ShaderStateShard(() -> MMRenderTypes.inspectorShader))
                            .setTextureState(new TextureStateShard(texture, false, false))
                            .setTransparencyState(NO_TRANSPARENCY)
                            .setDepthTestState(LEQUAL_DEPTH_TEST)
                            .setWriteMaskState(COLOR_DEPTH_WRITE)
                            .setCullState(NO_CULL)
                            .createCompositeState(false)
            )
    );

    /** 内构查看核心着色器实例，在 {@link RegisterShadersEvent} 中赋值 */
    public static volatile ShaderInstance inspectorShader;

    /** 按纹理获取内构查看剪影 RenderType */
    public static RenderType inspectorSilhouette(ResourceLocation texture) {
        return INSPECTOR_SILHOUETTE.apply(texture);
    }

    public static RenderType alwaysVisibleLines() {
        return LINES_ALWAYS_VISIBLE;
    }

    public static RenderType alwaysVisibleSolid() {
        return SOLID_ALWAYS_VISIBLE;
    }

    /** 半透明纯色透视几何体，见 {@link #SOLID_XRAY} */
    public static RenderType solidXray() {
        return SOLID_XRAY;
    }

    public static RenderType additiveSolidDepth() {
        return ADD_SOLID_DEPTH;
    }

    public static RenderType additiveSolidAlwaysVisible() {
        return ADD_SOLID_ALWAYS_VISIBLE;
    }

    /**
     * 锚点公告板 RenderType — 使用自定义核心 shader {@link #anchorShader}。
     * <p>
     * 关闭深度测试与混合，片段着色器丢弃透明像素并输出不透明图标色：
     * 锚点始终满亮度、不因半透明混合变淡，且可穿过方块显示。
     */
    private static final Function<ResourceLocation, RenderType> ANCHOR_POINT = Util.memoize(texture ->
            RenderType.create(
                    "machine_max_anchor_point",
                    DefaultVertexFormat.NEW_ENTITY,
                    VertexFormat.Mode.QUADS,
                    256,
                    false,
                    false,
                    RenderType.CompositeState.builder()
                            .setShaderState(new ShaderStateShard(() -> MMRenderTypes.anchorShader))
                            .setTextureState(new TextureStateShard(texture, false, false))
                            .setTransparencyState(NO_TRANSPARENCY)
                            .setCullState(NO_CULL)
                            .setWriteMaskState(COLOR_WRITE)
                            .setDepthTestState(NO_DEPTH_TEST)
                            .createCompositeState(false)
            )
    );

    /** 锚点公告板核心着色器实例，在 {@link RegisterShadersEvent} 中赋值 */
    public static volatile ShaderInstance anchorShader;

    /** 武器快切和命中回放共用的部件与乘员描边着色器，在 {@link RegisterShadersEvent} 中赋值。 */
    public static volatile ShaderInstance xrayOutlineShader;

    /**
     * 武器光束渲染类型（自发光加法混合、不写深度）。
     * <p>
     * 必须使用 {@link #LIGHTNING_TRANSPARENCY}（{@code SRC_ALPHA, ONE}）而不是
     * {@link #ADDITIVE_TRANSPARENCY}（{@code ONE, ONE}）：后者忽略源 alpha，外层辉光边缘
     * {@code alpha → 0} 会变成硬边亮块。不写深度（只读深度），避免外层辉光遮掉内层亮芯。
     */
    public static final RenderType BEAM_GLOW = RenderType.create(
            "machine_max_beam_glow",
            DefaultVertexFormat.POSITION_COLOR,
            VertexFormat.Mode.QUADS,
            1536,
            false,
            true,
            RenderType.CompositeState.builder()
                    .setShaderState(RENDERTYPE_LIGHTNING_SHADER)
                    .setTransparencyState(LIGHTNING_TRANSPARENCY)
                    .setCullState(NO_CULL)
                    .setDepthTestState(LEQUAL_DEPTH_TEST)
                    .setWriteMaskState(COLOR_WRITE)
                    .createCompositeState(false)
    );

    public static RenderType beamGlow() {
        return BEAM_GLOW;
    }

    public static RenderType anchorPoint(ResourceLocation texture) {
        return ANCHOR_POINT.apply(texture);
    }

}
