package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.visual_effect.VisualEffectRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.NotNull;
import org.joml.Matrix4f;

/** 在 AFTER_LEVEL 阶段绘制载具代理渲染范围之外的零件。 */
public class DistantVehicleRenderer extends VisualEffectRenderer {

    @Override
    public void tick() {
        // 无需 tick 逻辑
    }

    @Override
    public void physTick(@NotNull PhysicsLevel physicsLevel) {
        // 无需物理 tick 逻辑
    }

    @Override
    public @NotNull RenderLevelStageEvent.Stage getRenderStage() {
        return RenderLevelStageEvent.Stage.AFTER_LEVEL;
    }

    @Override
    public void render(@NotNull RenderLevelStageEvent event, @NotNull MultiBufferSource bufferSource, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        Level level = minecraft.level;
        if (level == null) return;

        Camera camera = event.getCamera();

        Vec3 camPos = camera.getPosition();
        PoseStack poseStack = event.getPoseStack();
        // AFTER_LEVEL 的 PoseStack 为空，相机旋转在此矩阵中，需传入渲染方法
        Matrix4f modelViewMatrix = event.getModelViewMatrix();

        for (VehicleCore vehicle : ObjectManager.clientAllVehicles.values()) {
            if (vehicle.level != level) continue;
            MMVehicleEntity actor = vehicle.getActorEntity();
            boolean hasActorProxy = actor != null && !actor.isRemoved() && actor.level() == level;

            for (RegularPart part : vehicle.partMap.values()) {
                for (SubPart subPart : part.subParts.values()) {
                    try {
                        Matrix4f worldMatrix = subPart.getRenderWorldPositionMatrix(partialTick);
                        Vec3 renderPosition = subPart.getPresentationPosition();
                        double dx = renderPosition.x - camPos.x;
                        double dy = renderPosition.y - camPos.y;
                        double dz = renderPosition.z - camPos.z;

                        if (hasActorProxy && VehicleRenderDistance.isEntityRenderOwner(dx, dy, dz)) {
                            continue;
                        }
                        renderSubPart(subPart, worldMatrix, camPos, modelViewMatrix, poseStack, bufferSource, partialTick);
                    } catch (Exception e) {
                        MachineMax.LOGGER.warn("远程载具渲染失败: subPart={}", subPart.name, e);
                    }
                }
            }
        }
    }

    private void renderSubPart(SubPart subPart, Matrix4f worldMatrix, Vec3 camPos,
                               Matrix4f modelViewMatrix, PoseStack poseStack,
                               MultiBufferSource bufferSource, float partialTick) {
        var modelController = subPart.part.getModelController();
        var modelInstance = modelController.getModel();
        if (modelInstance == null) return;

        // 远距零件不依赖所在区块的光照数据，只保留天空光，不叠加方块光。
        int light = LightTexture.FULL_SKY;

        poseStack.pushPose();
        // AFTER_LEVEL 的 PoseStack 为空，需手动乘入相机旋转矩阵，
        // 否则渲染位置不随视角转动。
        poseStack.mulPose(modelViewMatrix);
        // 抵消摄像机位置，使 worldMatrix 中的世界坐标正确映射到屏幕
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);
        // 履带同理：主动轮实体一并绘制，姿态栈此时已把世界原点映射到相机相对原点
        TrackRenderer.renderTrack(subPart, poseStack, bufferSource, partialTick, light,
                TrackRenderer.TrackRenderMode.PROCEDURAL);
        // 应用 SubPart 的世界位姿（含平移和旋转）
        poseStack.mulPose(worldMatrix);

        int color = PartModelRenderer.color(subPart, false, partialTick);
        PartModelRenderer.renderTextured(subPart, modelInstance.getPose(), false, light, OverlayTexture.NO_OVERLAY,
                color, poseStack, bufferSource, partialTick);
        poseStack.popPose();
    }
}
