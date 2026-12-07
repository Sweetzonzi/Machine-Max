package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.visual_effect.VisualEffectRenderer;
import com.mojang.blaze3d.vertex.*;
import io.github.sweetzonzi.machine_max.client.render.MMRenderTypes;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.NotNull;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * 投射物曳光渲染器（仅客户端）。
 * <p>
 * 在 {@link RenderLevelStageEvent.Stage#AFTER_TRANSLUCENT_BLOCKS} 阶段绘制射弹运动方向线段。
 * 起点位置与拖尾方向都取自 {@link DestroyableObject#getWorldPositionMatrix}（平移 lerp + 旋转
 * slerp）。曳光线沿插值后的朝向向后延伸，以已呈现的飞行距离限制长度，直至达到 {@code tracer_length} 米。
 * 颜色和透明度取自 JSON 配置的 {@code tracer_color / tracer_alpha}。
 */
public class ClientProjectileRenderer extends VisualEffectRenderer {

    @Override
    public void tick() {
    }

    @Override
    public void physTick(@NotNull PhysicsLevel physicsLevel) {
    }

    @Override
    public RenderLevelStageEvent.Stage getRenderStage() {
        return RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS;
    }

    @Override
    public void render(@NotNull RenderLevelStageEvent event, @NotNull MultiBufferSource bufferSource, float partialTick) {
        Level level = Minecraft.getInstance().level;
        if (level == null) return;

        ProjectileManager pm = ObjectManager.levelProjectileManagers.get(level);
        if (pm == null) return;

        // 通过 poseStack 处理相机偏移
        Vec3 cameraPos = event.getCamera().getPosition();
        PoseStack poseStack = event.getPoseStack();
        poseStack.pushPose();
        poseStack.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);

        // 复用 Vector3f 避免热路径重复分配
        Vector3f tmpPos = new Vector3f();
        Vector3f tmpDir = new Vector3f();

        for (int i = 0; i < pm.count; i++) {
            // 保留 tick 的死条目也参与插值，最后一个右端样本是命中点。
            ProjectileType type = pm.getProjectileTypeByIndex(i);
            Vec3i tracerColor = type.getTracerColor();
            int tracerAlpha = type.getTracerAlpha();
            float length = (float) type.getTracerLength();
            if (tracerAlpha <= 0 || length <= 0f) continue;

            // 通过 ProjectileManager 便捷方法获取投射物对象并使用插值位姿
            DestroyableObject obj = pm.getProjectile(pm.objId[i]);
            if (obj == null) continue;

            Matrix4f worldMatrix = obj.getWorldPositionMatrix(partialTick);
            worldMatrix.getTranslation(tmpPos);

            // 活跃样对在右端计时；终止样对没有做外推，飞行计时停在左端。
            float priorSeconds = pm.deadRetained[i] ? pm.burnTime[i]
                    : Math.max(0f, pm.burnTime[i] - ProjectileManager.CLIENT_TICK_SECONDS);
            var left = obj.oldTransform.getTranslation();
            length = visibleLength(length, priorSeconds,
                    pm.velX[i], pm.velY[i], pm.velZ[i], tmpPos.x - left.x, tmpPos.y - left.y, tmpPos.z - left.z);
            if (length <= 0f) continue;

            // 颜色/透明度：加法混合下 alpha 控制发光强度
            float r = tracerColor.getX() / 255f;
            float g = tracerColor.getY() / 255f;
            float b = tracerColor.getZ() / 255f;
            float a = tracerAlpha / 255f;

            // 即将超时时减弱发光强度
            if (pm.lifetime[i] < 20) {
                a *= pm.lifetime[i] / 20f;
            }

            var buffer = bufferSource.getBuffer(MMRenderTypes.tracerLine(type.getTracerWidth()));

            // 局部前向是 -Z，故沿 +Z 取拖尾端点；位移只乘本帧的旋转，不叠加平移。
            worldMatrix.transformDirection(tmpDir.set(0f, 0f, length));
            float endX = tmpPos.x + tmpDir.x;
            float endY = tmpPos.y + tmpDir.y;
            float endZ = tmpPos.z + tmpDir.z;

            buffer.addVertex(poseStack.last().pose(), tmpPos.x, tmpPos.y, tmpPos.z)
                    .setColor(r, g, b, a);
            buffer.addVertex(poseStack.last().pose(), endX, endY, endZ)
                    .setColor(r, g, b, a);
        }

        poseStack.popPose();
    }

    /**
     * 用当前样对已播过的位移加上更早的估算距离，限制本帧的曳光长度。
     * 首对样本的左端就是出膛点，没有更早的距离；即使用尚未积分过的命中样本作为右端也成立。
     *
     * <p><b>调用线程：</b>客户端渲染线程；纯计算。</p>
     * @param maxLength 配置的最大线长（米，非负）
     * @param priorSeconds 左端样本之前的飞行时长（秒，非负）
     * @param vx 当前速度 X（米/秒）
     * @param vy 当前速度 Y（米/秒）
     * @param vz 当前速度 Z（米/秒）
     * @param dx 本帧相对左端样本的位移 X（米）
     * @param dy 本帧相对左端样本的位移 Y（米）
     * @param dz 本帧相对左端样本的位移 Z（米）
     * @return 非负线长（米），至多为配置值
     */
    static float visibleLength(float maxLength, float priorSeconds, float vx, float vy, float vz,
                               float dx, float dy, float dz) {
        float priorDistance = priorSeconds > 0f
                ? priorSeconds * (float) Math.sqrt(vx * vx + vy * vy + vz * vz) : 0f;
        if (priorDistance >= maxLength) return maxLength;
        return Math.min(maxLength, priorDistance + (float) Math.sqrt(dx * dx + dy * dy + dz * dz));
    }
}
