package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Brightness;
import org.joml.Matrix4f;

import java.util.List;

/** 世界主画面与阴影共用的零件模型绘制。 */
final class PartModelRenderer {
    private static final int FADE_TICKS = 20;

    private PartModelRenderer() {}

    static int color(SubPart subPart, boolean inspecting, float partialTick) {
        boolean damaged = subPart.isDestroyed();
        int ticks = damaged ? subPart.part.getDestroyTime() : 0;
        // 单个子零件已毁时也可能读到 0；只有整件进入销毁倒计时才淡出。
        boolean countingDown = damaged && (ticks > 0 || subPart.part.isDestroyed());
        return color(damaged && MMClientConfig.getRenderDestroyBlackening(), inspecting, countingDown, ticks, partialTick);
    }

    static int color(boolean blackened, boolean inspecting, boolean countingDown, int ticks, float partialTick) {
        int alpha = inspecting ? 64 : 255;
        if (countingDown) {
            alpha = Math.round(alpha * Math.clamp((ticks - partialTick) / FADE_TICKS, 0f, 1f));
        }
        return (alpha << 24) | (blackened && !inspecting ? 0x404040 : 0xFFFFFF);
    }

    static boolean translucent(int color) {
        return (color >>> 24) < 255;
    }

    /**
     * 客户端渲染线程绘制本体和做旧层。发光层仅写颜色，须等所有可见车体写完深度再叠加。
     * 每个含发光骨骼的实体子零件只登记一次，检查器和淡出共用半透明材质。
     *
     * @param subPart 当前可见的子零件
     * @param pose 当前帧的动画姿态
     * @param inspecting 是否处于检查模式
     * @param light 打包光照值
     * @param overlay 受击等效果的打包叠层坐标
     * @param color ARGB 顶点调色值，透明度为零时跳过绘制
     * @param poseStack 已应用子零件世界变换的姿态栈
     * @param bufferSource 本次世界绘制使用的缓冲源
     * @param partialTick 当前帧的刻间插值系数，范围为 0 到 1
     * @param modelToWorld 本帧该子零件独有的模型到世界矩阵，供发光层复用
     * @param glowPass 本次主画面的发光绘制队列，执行时栈顶为世界变换
     */
    static void renderTextured(SubPart subPart, ModelPose pose, boolean inspecting, int light, int overlay,
                               int color, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick,
                               Matrix4f modelToWorld, List<Runnable> glowPass) {
        if ((color >>> 24) == 0) return;
        var texture = subPart.part.getModelController().getTextureLocation();
        var bones = subPart.getBones();
        boolean translucent = translucent(color);
        VertexConsumer base = null;
        boolean hasGlow = false;
        for (var bone : bones.values()) {
            boolean glow = bone.getShouldGlow();
            if (glow && !translucent) {
                hasGlow = true;
                continue;
            }
            if (base == null) {
                base = bufferSource.getBuffer(translucent
                        ? RenderType.entityTranslucent(texture) : RenderType.entityCutout(texture));
            }
            ModelRenderHelperKt.render(bone, pose, poseStack, base,
                    glow && !inspecting ? Brightness.FULL_BRIGHT.pack() : light, overlay, color, partialTick, false);
        }
        PartWearRenderer.render(subPart.part, bones, pose, partialTick, poseStack, bufferSource,
                light, overlay, color, translucent);
        if (!hasGlow) return;

        // 子零件出栈后复用本帧的模型变换。切换材质会刷新共享缓冲，须在绘制时取顶点消费者。
        glowPass.add(() -> {
            poseStack.pushPose();
            try {
                poseStack.mulPose(modelToWorld);
                var eyes = bufferSource.getBuffer(RenderType.eyes(texture));
                for (var bone : bones.values()) {
                    if (!bone.getShouldGlow()) continue;
                    ModelRenderHelperKt.render(bone, pose, poseStack, eyes, Brightness.FULL_BRIGHT.pack(),
                            overlay, color, partialTick, false);
                }
            } finally {
                poseStack.popPose();
            }
        });
    }

    /** 使用原模型的纹理镂空提交阴影几何，不提交发光、磨损或受击叠层。 */
    static void renderShadow(SubPart subPart, ModelPose pose, int light, PoseStack poseStack,
                             MultiBufferSource bufferSource, float partialTick) {
        var texture = subPart.part.getModelController().getTextureLocation();
        var consumer = bufferSource.getBuffer(RenderType.entityCutout(texture));
        for (var bone : subPart.getBones().values()) {
            ModelRenderHelperKt.render(bone, pose, poseStack, consumer,
                    light, OverlayTexture.NO_OVERLAY, -1, partialTick, false);
        }
    }
}
