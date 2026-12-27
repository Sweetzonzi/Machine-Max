package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.renderer.decal.ModelDecalRenderer;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.PaintDraft;
import io.github.sweetzonzi.machine_max.client.render.gui.seat.SeatMapLayout;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Brightness;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * 世界主画面、阴影和涂装预览共用的部件绘制逻辑。
 * 调用方按批次提供底图，试涂时保留实车模型控制器中的贴图。
 */
public final class PartModelRenderer {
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
     * 渲染线程绘制彩色整车或静态候选缩略图。与世界共用骨骼、履带和发光流程，底图只在本批次覆盖。
     * @param layout 同一帧的可见部件
     * @param projection 世界到局部视口的变换
     * @param partialTick 帧插值，范围 0 到 1
     * @param draft 客户端试涂状态
     * @param sample 候选键，主视口传空
     */
    public static void renderPaint(SeatMapLayout.Snapshot layout, Matrix4f projection, float partialTick,
                                   PaintDraft draft, @Nullable String sample) {
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        var glow = new ArrayList<Runnable>();
        var stack = new PoseStack();
        stack.mulPose(projection);
        int light = Brightness.FULL_BRIGHT.pack();
        try {
            for (var sub : layout.subParts()) {
                var part = sub.part;
                var model = part.getModelController().getModel();
                var transform = sub.getRenderWorldPositionMatrix(partialTick);
                if (model == null || !transform.isFinite()) continue;
                TrackRenderer.renderTrack(sub, stack, buffers, partialTick, light, TrackRenderer.TrackRenderMode.MODEL, false);
                // 单件缩略图只替换所选实例。其余件以及不支持候选键的件都按草稿绘制。
                String key = sample != null && (draft.selected() == null || draft.selected().equals(part.uuid))
                        && part.variant.textures.containsKey(sample) ? sample : draft.preview(part.uuid);
                var texture = part.variant.getTexture(key == null ? part.textureName : key);
                stack.pushPose();
                try {
                    stack.mulPose(transform);
                    renderTextured(sub, model.getPose(), false, light, OverlayTexture.NO_OVERLAY, -1,
                            stack, buffers, partialTick, transform, glow, texture, true);
                } finally {
                    stack.popPose();
                }
            }
            buffers.endBatch();
            glow.forEach(Runnable::run);
        } finally {
            buffers.endBatch();
        }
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
     * @param texture 本批次的底图，做旧与发光层共用
     * @param immediate 离屏目标须在恢复帧缓冲前提交几何
     */
    static void renderTextured(SubPart subPart, ModelPose pose, boolean inspecting, int light, int overlay,
                               int color, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick,
                               Matrix4f modelToWorld, List<Runnable> glowPass, ResourceLocation texture, boolean immediate) {
        if ((color >>> 24) == 0) return;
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
                    glow && !inspecting ? Brightness.FULL_BRIGHT.pack() : light, overlay, color, partialTick, false, immediate);
        }
        // 只有世界纹理分支有与底模一致的根矩阵。离屏试涂、阴影和线框均不提交世界贴花。
        if (!immediate && base != null && subPart.part instanceof RegularPart part
                && !(part.isAssembling() && part.getAssemblingProgress() < part.type.functionalThreshold)) {
            var model = pose.getModel();
            VehicleHitDecals.prepare(part, model, partialTick);
            if (translucent) {
                ModelDecalRenderer.renderInWorld(model, poseStack, light, overlay, color, partialTick, bones.values());
            } else {
                ModelDecalRenderer.renderInWorld(model, poseStack, base, light, overlay, color, partialTick, bones.values());
            }
        }
        PartWearRenderer.render(subPart.part, bones, pose, partialTick, poseStack, bufferSource,
                light, overlay, color, translucent, texture, immediate);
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
                            overlay, color, partialTick, false, immediate);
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
