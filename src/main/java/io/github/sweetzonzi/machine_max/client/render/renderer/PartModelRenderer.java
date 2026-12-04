package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Brightness;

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

    private static RenderType renderType(ResourceLocation texture, boolean glow, boolean translucent) {
        if (translucent) return RenderType.entityTranslucent(texture);
        return glow ? RenderType.eyes(texture) : RenderType.entityCutout(texture);
    }

    static void renderTextured(SubPart subPart, ModelPose pose, boolean inspecting, int light, int overlay,
                               int color, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick) {
        if ((color >>> 24) == 0) return;
        var texture = subPart.part.getModelController().getTextureLocation();
        var bones = subPart.getBones();
        boolean translucent = translucent(color);
        for (var bone : bones.values()) {
            boolean glow = bone.getShouldGlow();
            ModelRenderHelperKt.render(bone, pose, poseStack, bufferSource.getBuffer(renderType(texture, glow, translucent)),
                    glow && !inspecting ? Brightness.FULL_BRIGHT.pack() : light, overlay, color, partialTick, false);
        }
        PartWearRenderer.render(subPart.part, bones, pose, partialTick, poseStack, bufferSource,
                light, overlay, color, translucent);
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
