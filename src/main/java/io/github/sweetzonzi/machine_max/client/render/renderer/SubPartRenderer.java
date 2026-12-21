package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import cn.solarmoon.spark_core.util.RenderTypeUtil;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

import java.awt.Color;
import java.util.Map;

/** 从世界空间姿态栈提交 SubPart 模型与履带。 */
final class SubPartRenderer {
    private static final Matrix4f REUSABLE_TRANSFORM = new Matrix4f();

    private SubPartRenderer() {
    }

    /** 在当前阶段提交零件和主动轮履带。远景省略高开销细节，阴影只提交可投影几何。 */
    static void render(SubPart subPart, int light, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, boolean detailed, boolean shadow) {
        ModelController modelController = subPart.part.getModelController();
        ModelInstance modelInstance = modelController.getModel();
        if (modelInstance == null) return;

        float assemblingProgress = subPart.part instanceof RegularPart regular
                ? regular.getAssemblingProgress() : 1f;
        float functionalThreshold = subPart.part instanceof RegularPart regular
                ? regular.type.functionalThreshold : 0f;
        boolean useWireframe = detailed && subPart.part.isAssembling() && assemblingProgress < functionalThreshold;
        boolean fadingIn = detailed && subPart.tickCount < 15 && !subPart.isDestroyed();

        TrackRenderer.renderTrack(subPart, poseStack, bufferSource, partialTick, light,
                detailed ? TrackRenderer.TrackRenderMode.MODEL : TrackRenderer.TrackRenderMode.PROCEDURAL, shadow);
        if (shadow && fadingIn) return;
        poseStack.pushPose();
        try {
            poseStack.mulPose(subPart.getRenderWorldPositionMatrix(partialTick));
            int overlay = detailed && !shadow && MMClientConfig.getRenderHitWhitening() && subPart.hurtTime > 0
                    ? OverlayTexture.pack(Math.min(subPart.hurtTime, 15), 10) : OverlayTexture.NO_OVERLAY;
            if (fadingIn) {
                renderFadeIn(subPart, modelInstance, useWireframe, assemblingProgress,
                        LightTexture.block(light), LightTexture.sky(light), overlay, poseStack, bufferSource, partialTick);
            } else {
                renderNormal(subPart, modelInstance, useWireframe, assemblingProgress,
                        light, overlay, poseStack, bufferSource, partialTick, detailed, shadow);
            }
        } finally {
            poseStack.popPose();
        }
    }

    /** 阴影忽略检查器透明度和材质叠层，只绘制已装配且未淡出的实体部分。 */
    private static void renderNormal(SubPart subPart, ModelInstance modelInstance,
                                     boolean useWireframe, float assemblingProgress,
                                     int light, int overlay, PoseStack poseStack, MultiBufferSource bufferSource,
                                     float partialTick, boolean detailed, boolean shadow) {
        boolean inspecting = !shadow && detailed && VehicleInspectorRenderer.inspecting && isPlayerRidingSubPart(subPart);
        int color = PartModelRenderer.color(subPart, inspecting, partialTick);
        if ((color >>> 24) == 0 || (shadow && PartModelRenderer.translucent(color))) return;

        if (useWireframe) {
            renderWireframe(subPart.getBones(), modelInstance, assemblingProgress, light, overlay, color,
                    poseStack, bufferSource, partialTick, subPart.part.getModelController().getTextureLocation(), shadow);
        } else if (shadow) {
            PartModelRenderer.renderShadow(subPart, modelInstance.getPose(), light, poseStack, bufferSource, partialTick);
        } else {
            PartModelRenderer.renderTextured(subPart, modelInstance.getPose(), inspecting, light, overlay,
                    color, poseStack, bufferSource, partialTick);
        }
    }

    /** 按建造进度绘制实体立方体和未装配线框；阴影跳过线框。 */
    private static void renderWireframe(Map<String, OBone> bones, ModelInstance modelInstance,
                                        float assemblingProgress, int light, int overlay, int color,
                                        PoseStack poseStack, MultiBufferSource bufferSource,
                                        float partialTick, ResourceLocation texture, boolean shadow) {
        int cubeCount = 0;
        for (OBone bone : bones.values()) cubeCount += bone.getCubes().size();
        float index = 0f;
        for (OBone bone : bones.values()) {
            REUSABLE_TRANSFORM.identity();
            bone.applyTransformWithParents(modelInstance.getPose(), REUSABLE_TRANSFORM, partialTick);
            poseStack.pushPose();
            poseStack.mulPose(REUSABLE_TRANSFORM);
            for (OCube cube : bone.getCubes()) {
                boolean assembled = index++ / cubeCount < assemblingProgress;
                if (assembled) {
                    RenderType type = shadow ? RenderType.entityCutout(texture) : PartModelRenderer.translucent(color)
                            ? RenderType.entityTranslucent(texture) : getCutoutOrTranslucentType(texture);
                    cube.renderVertexes(poseStack, bufferSource.getBuffer(type), light, overlay, color, false);
                } else if (!shadow) {
                    cube.renderVertexes(poseStack, bufferSource.getBuffer(RenderType.lines()), light, overlay, color, false);
                }
            }
            poseStack.popPose();
        }
    }

    /** 按给定模型姿态为骨骼立方体描边。 */
    static void renderBonesAsLines(Iterable<OBone> bones, ModelPose pose, float partialTick,
                                   PoseStack poseStack, MultiBufferSource bufferSource,
                                   int packedLight, int color) {
        VertexConsumer lines = bufferSource.getBuffer(RenderType.lines());
        Matrix4f transform = new Matrix4f();
        for (OBone bone : bones) {
            if (bone.getCubes().isEmpty()) continue;
            transform.identity();
            bone.applyTransformWithParents(pose, transform, partialTick);
            poseStack.pushPose();
            poseStack.mulPose(transform);
            for (OCube cube : bone.getCubes()) {
                cube.renderVertexes(poseStack, lines, packedLight, OverlayTexture.NO_OVERLAY, color, false);
            }
            poseStack.popPose();
        }
    }

    private static void renderFadeIn(SubPart subPart, ModelInstance modelInstance,
                                     boolean useWireframe, float assemblingProgress,
                                     int blockLight, int skyLight, int overlay,
                                     PoseStack poseStack, MultiBufferSource bufferSource, float partialTick) {
        int color = Color.WHITE.getRGB();
        float progress = (subPart.tickCount + partialTick) / 15.0f;
        int alpha = (int) (progress * progress * 255);
        blockLight = (int) ((1 - progress) * 15 + progress * blockLight);
        skyLight = (int) ((1 - progress) * 15 + progress * skyLight);
        int light = LightTexture.pack(blockLight, skyLight);
        var bones = subPart.getBones();

        poseStack.pushPose();
        poseStack.scale(1.3f, 1.3f, 1.3f);
        for (OBone bone : bones.values()) {
            ModelRenderHelperKt.render(bone, modelInstance.getPose(), poseStack,
                    bufferSource.getBuffer(RenderTypeUtil.pureEffect(partialTick,
                            (float) (15f * Math.sqrt((17.0 - subPart.tickCount - partialTick) / 17)))),
                    light, overlay, color, partialTick, false);
        }
        poseStack.popPose();

        int cubeCount = 0;
        for (OBone bone : bones.values()) cubeCount += bone.getCubes().size();
        float index = 0f;
        ResourceLocation texture = subPart.part.getModelController().getTextureLocation();
        for (OBone bone : bones.values()) {
            REUSABLE_TRANSFORM.identity();
            bone.applyTransformWithParents(modelInstance.getPose(), REUSABLE_TRANSFORM, partialTick);
            poseStack.pushPose();
            poseStack.mulPose(REUSABLE_TRANSFORM);
            for (OCube cube : bone.getCubes()) {
                if (!useWireframe || index / cubeCount < assemblingProgress) {
                    Color rgb = new Color(Color.HSBtoRGB((float) Math.random(), 1 - progress * progress, 1));
                    color = new Color(rgb.getRed(), rgb.getGreen(), rgb.getBlue(), alpha).getRGB();
                    cube.renderVertexes(poseStack, bufferSource.getBuffer(RenderType.entityTranslucent(texture)),
                            light, overlay, color, false);
                } else {
                    cube.renderVertexes(poseStack, bufferSource.getBuffer(RenderType.lines()),
                            light, overlay, color, false);
                }
                index++;
            }
            poseStack.popPose();
        }
    }

    private static RenderType getCutoutOrTranslucentType(ResourceLocation texture) {
        return MMClientConfig.getRenderForceTranslucentParts()
                ? RenderType.entityTranslucent(texture)
                : RenderType.entityCutout(texture);
    }

    private static boolean isPlayerRidingSubPart(SubPart subPart) {
        var player = Minecraft.getInstance().player;
        if (!(player instanceof IEntityMixin mixin)) return false;
        if (!(mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat)) return false;
        if (!(seat.owner instanceof SubPart ownerSubPart)) return false;
        return ownerSubPart.part.assembly == subPart.part.assembly;
    }
}
