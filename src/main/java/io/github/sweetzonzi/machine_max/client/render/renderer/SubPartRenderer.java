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
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ItemDisplaySubsystem;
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
import net.minecraft.world.item.ItemDisplayContext;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.awt.Color;
import java.util.List;
import java.util.Map;

/** 从世界空间姿态栈提交 SubPart 模型与履带。 */
final class SubPartRenderer {
    private static final Matrix4f REUSABLE_TRANSFORM = new Matrix4f();

    private SubPartRenderer() {
    }

    /**
     * 客户端渲染线程提交零件和主动轮履带。阴影只提交可投影几何。
     *
     * @param subPart 通过视锥检查的子零件
     * @param light 打包光照值
     * @param partialTick 当前帧的刻间插值系数，范围为 0 到 1
     * @param poseStack 世界空间姿态栈
     * @param bufferSource 当前阶段的缓冲源
     * @param detailed 是否绘制近景细节
     * @param shadow 是否为阴影阶段
     * @param glowPass 当前主画面的发光绘制队列，阴影阶段传入空表
     * @param previewDisplay 本帧本地玩家瞄准的空展示位，无预览或阴影阶段为 {@code null}
     */
    static void render(SubPart subPart, int light, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, boolean detailed, boolean shadow, List<Runnable> glowPass,
                       @Nullable ItemDisplaySubsystem previewDisplay) {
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
            Matrix4f modelToWorld = subPart.getRenderWorldPositionMatrix(partialTick);
            poseStack.mulPose(modelToWorld);
            int overlay = detailed && !shadow && MMClientConfig.getRenderHitWhitening() && subPart.hurtTime > 0
                    ? OverlayTexture.pack(Math.min(subPart.hurtTime, 15), 10) : OverlayTexture.NO_OVERLAY;
            if (fadingIn) {
                renderFadeIn(subPart, modelInstance, useWireframe, assemblingProgress,
                        LightTexture.block(light), LightTexture.sky(light), overlay, poseStack, bufferSource, partialTick);
            } else {
                renderNormal(subPart, modelInstance, useWireframe, assemblingProgress,
                        light, overlay, poseStack, bufferSource, partialTick, detailed, shadow, modelToWorld, glowPass,
                        previewDisplay);
            }
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * 客户端渲染线程选择线框、投影或贴图绘制路径。只有实体贴图路径会登记发光层。
     *
     * @param subPart 当前子零件
     * @param modelInstance 当前部件的模型实例
     * @param useWireframe 是否绘制装配线框
     * @param assemblingProgress 装配进度，范围为 0 到 1
     * @param light 打包光照值
     * @param overlay 打包叠层坐标
     * @param poseStack 已应用子零件世界变换的姿态栈
     * @param bufferSource 当前阶段的缓冲源
     * @param partialTick 当前帧的刻间插值系数，范围为 0 到 1
     * @param detailed 是否绘制近景细节
     * @param shadow 是否为阴影阶段
     * @param modelToWorld 本帧子零件的模型到世界矩阵
     * @param glowPass 本次主画面的发光绘制队列
     * @param previewDisplay 本帧空展示位预览目标，可为 {@code null}
     */
    private static void renderNormal(SubPart subPart, ModelInstance modelInstance,
                                     boolean useWireframe, float assemblingProgress,
                                     int light, int overlay, PoseStack poseStack, MultiBufferSource bufferSource,
                                     float partialTick, boolean detailed, boolean shadow,
                                     Matrix4f modelToWorld, List<Runnable> glowPass,
                                     @Nullable ItemDisplaySubsystem previewDisplay) {
        boolean inspecting = !shadow && detailed && VehicleInspectorRenderer.inspecting && isPlayerRidingSubPart(subPart);
        int color = PartModelRenderer.color(subPart, inspecting, partialTick);
        if ((color >>> 24) == 0 || (shadow && PartModelRenderer.translucent(color))) return;

        if (useWireframe) {
            renderWireframe(subPart.getBones(), modelInstance, assemblingProgress, light, overlay, color,
                    poseStack, bufferSource, partialTick, subPart.part.getModelController().getTextureLocation(), shadow);
        } else if (shadow) {
            PartModelRenderer.renderShadow(subPart, modelInstance.getPose(), light, poseStack, bufferSource, partialTick);
        } else {
            // 世界渲染只读取模型控制器上已确认的底图，编辑器的本地草稿仅在离屏预览中生效。
            PartModelRenderer.renderTextured(subPart, modelInstance.getPose(), inspecting, light, overlay,
                    color, poseStack, bufferSource, partialTick, modelToWorld, glowPass,
                    subPart.part.getModelController().getTextureLocation(), false);
            renderDisplayedItems(subPart, modelInstance.getPose(), partialTick, light, poseStack, bufferSource,
                    modelToWorld, previewDisplay);
        }
    }

    /**
     * 客户端渲染线程在宿主的模型空间绘制展示物品，并在命中空展示位预览时写入本帧待绘预览槽。
     * 定位器矩阵包含父骨骼动画，姿态栈已经应用子零件到世界的变换。
     *
     * @param subPart 当前子零件，只绘制它自己持有的槽位
     * @param pose 当前模型姿态
     * @param partialTick 帧插值系数，范围为 0 到 1
     * @param light 宿主的打包光照值
     * @param poseStack 当前子零件的模型空间姿态栈
     * @param bufferSource 主画面的缓冲源
     * @param modelToWorld 本帧该子零件的模型到世界矩阵，供延迟预览复用
     * @param previewDisplay 本帧选中的空展示位预览目标，可为 {@code null}
     */
    private static void renderDisplayedItems(SubPart subPart, ModelPose pose, float partialTick, int light,
                                             PoseStack poseStack, MultiBufferSource bufferSource,
                                             Matrix4f modelToWorld, @Nullable ItemDisplaySubsystem previewDisplay) {
        for (var subsystem : subPart.ownSubsystems()) {
            if (!(subsystem instanceof ItemDisplaySubsystem display)) continue;
            var stack = display.getDisplayedItem();
            int itemLight = ItemDisplayPreview.effectiveLight(display.attr.glowing, light);
            if (!stack.isEmpty()) {
                poseStack.pushPose();
                try {
                    poseStack.mulPose(pose.getSpaceBoneLocatorMatrix(display.attr.locator, partialTick));
                    float scale = display.attr.scale;
                    poseStack.scale(scale, scale, scale);
                    Minecraft.getInstance().getItemRenderer().renderStatic(stack, ItemDisplayContext.FIXED, itemLight,
                            OverlayTexture.NO_OVERLAY, poseStack, bufferSource, subPart.getLevel(), subPart.getId());
                } finally {
                    poseStack.popPose();
                }
            } else if (display == previewDisplay) {
                ItemDisplayPreview.queue(subPart, modelToWorld,
                        pose.getSpaceBoneLocatorMatrix(display.attr.locator, partialTick),
                        display.attr.scale, itemLight);
            }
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
