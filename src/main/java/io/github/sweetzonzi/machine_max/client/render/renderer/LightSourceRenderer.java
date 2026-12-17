package io.github.sweetzonzi.machine_max.client.render.renderer;

import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.VehicleLightSampling;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LightingSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightingSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.visual.VisualEffectHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import java.awt.Color;

/**
 * 车辆灯光的锥形光柱渲染器。
 *
 * <p>只承担 {@code beam} 的空气中可见光形：从灯源向远端圆环铺一组三角形。{@code point} 的光晕由
 * 屏幕空间光照链的空气散射项绘制，本类只为 {@code beam} 画锥形几何。光柱亮度由统一的
 * {@code intensity} 折算（{@link #BEAM_ALPHA_PER_IRRADIANCE}），颜色与屏幕空间光共用
 * {@code color}；体积 alpha 不是内容字段。</p>
 *
 * <p>事件接线：本类只订阅客户端 tick，作为 {@code VisualEffectHelper.lightingSubsystems} 的
 * 生命周期清理者；{@code PostProcessingManager} 在屏幕空间光照 pass 之前显式调用
 * {@link #renderVolumeLights}，保证光柱先进入主目标颜色、再被光照链合成。</p>
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public class LightSourceRenderer {
    private static final int BEAM_SEGMENTS = 24;

    /**
     * 光柱 alpha 的折算系数：{@code alpha = clamp(intensity * 1/120, 0, 1)}。
     *
     * <p>标定点：{@code intensity = 60} 乘 1/120 得 0.5，再乘几何的 0.28 顶点系数得 0.14；
     * {@code intensity = 400} 时封顶 1，顶点 alpha 为 0.28。也就是说 60 落在半亮、400 落在满亮，
     * 中间按线性折算。</p>
     */
    public static final float BEAM_ALPHA_PER_IRRADIANCE = 1f / 120f;

    @SubscribeEvent
    public static void tick(ClientTickEvent.Pre event) {
        Minecraft minecraft = Minecraft.getInstance();
        VisualEffectHelper.lightingSubsystems.removeIf(subsystem -> VehicleLightSampling.shouldRemove(subsystem, minecraft.level));
    }

    /**
     * 绘制本帧全部 {@code beam} 灯的光柱。
     *
     * <p>必须在屏幕空间光照 pass 之前调用。方法内部会提交并结束 {@code dragonRays} 批次，
     * 因此调用方随后再运行光照 pass 时，主目标颜色已经包含光柱。</p>
     *
     * @param event 世界渲染阶段事件；不是 {@code AFTER_LEVEL} 时直接返回
     */
    public static void renderVolumeLights(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        MultiBufferSource.BufferSource bufferSource = minecraft.renderBuffers().bufferSource();
        PoseStack poseStack = event.getPoseStack();
        poseStack.pushPose();
        // AFTER_LEVEL 事件传入的是空 PoseStack；相机旋转在 modelViewMatrix 中，需要手动乘回去。
        // 顶点坐标在下方按 worldPos - camPos 生成，因此这里补上“相机相对坐标 -> 视图空间”的变换。
        poseStack.mulPose(event.getModelViewMatrix());
        try {
            render(
                    minecraft,
                    event.getCamera().getPosition(),
                    poseStack,
                    bufferSource,
                    event.getPartialTick().getGameTimeDeltaPartialTick(true)
            );
            // 只提交本类写入的 dragonRays，避免把同一个 BufferSource 中其他阶段的批次一并冲掉。
            bufferSource.endBatch(RenderType.dragonRays());
        } finally {
            poseStack.popPose();
        }
    }

    /**
     * 遍历当前有正亮度输出的灯光系统并写入锥形光柱三角形。
     */
    private static void render(Minecraft minecraft, Vec3 camPos, PoseStack poseStack,
                               MultiBufferSource bufferSource, float partialTick) {
        VertexConsumer buffer = bufferSource.getBuffer(RenderType.dragonRays());
        for (LightingSubsystem subsystem : VisualEffectHelper.lightingSubsystems) {
            float brightness = VehicleLightSampling.sampleBrightness(subsystem, minecraft.level, partialTick);
            if (!(brightness > 0f)) continue;
            LightingSubsystemStaticAttr attr = subsystem.attr.getStaticAttribute();
            if (attr.getLightType() != LightingSubsystemStaticAttr.LightType.BEAM) continue;
            if (attr.getRange() <= 0f || attr.getIntensity() <= 0f) continue;
            Transform transform = VehicleLightSampling.resolveWorldTransform(subsystem, partialTick);
            if (transform == null) continue;
            Vector3f toCamera = transform.getTranslation().subtract(
                    new Vector3f((float) camPos.x, (float) camPos.y, (float) camPos.z));
            if (toCamera.lengthSquared() > getMaxRenderDistanceSqr(minecraft, attr.getRange())) {
                continue;
            }
            renderBeamLight(buffer, poseStack, camPos, transform, attr, brightness);
        }
    }

    private static double getMaxRenderDistanceSqr(Minecraft minecraft, float range) {
        float renderDistance = minecraft.gameRenderer.getRenderDistance() + range;
        return renderDistance * renderDistance;
    }

    /**
     * 聚光灯使用一组从灯源到远端圆环的三角形模拟光锥，顶点透明度按动画亮度系数缩放。
     *
     * @param buffer     光柱顶点缓冲
     * @param poseStack  当前空间变换栈
     * @param camPos     相机世界坐标
     * @param transform  灯头世界位姿
     * @param attr       灯的静态属性
     * @param brightness 本帧动画亮度倍率，{@code [0, 1]}
     */
    private static void renderBeamLight(VertexConsumer buffer, PoseStack poseStack, Vec3 camPos,
                                        Transform transform, LightingSubsystemStaticAttr attr, float brightness) {
        Vector3f origin = transform.getTranslation();
        Vector3f forward = transform.getRotation().toRotationMatrix().mult(new Vector3f(0f, 0f, -1f), new Vector3f()).normalize();
        Vector3f right = transform.getRotation().toRotationMatrix().mult(new Vector3f(1f, 0f, 0f), new Vector3f()).normalize();
        Vector3f up = transform.getRotation().toRotationMatrix().mult(new Vector3f(0f, 1f, 0f), new Vector3f()).normalize();
        float radius = (float) Math.tan(Math.toRadians(attr.getBeamAngle() * 0.5f)) * attr.getRange();
        Vector3f endCenter = origin.add(forward.mult(attr.getRange()));
        float volumeAlpha = Math.clamp(attr.getIntensity() * brightness * BEAM_ALPHA_PER_IRRADIANCE, 0f, 1f);

        for (int i = 0; i < BEAM_SEGMENTS; i++) {
            double angleA = Math.TAU * i / BEAM_SEGMENTS;
            double angleB = Math.TAU * (i + 1) / BEAM_SEGMENTS;
            Vector3f pointA = ringPoint(endCenter, right, up, radius, angleA);
            Vector3f pointB = ringPoint(endCenter, right, up, radius, angleB);
            addTriangle(buffer, poseStack, camPos, attr.getColor(), volumeAlpha, origin, 0.28f, pointA, 0f, pointB, 0f);
        }
    }

    private static Vector3f ringPoint(Vector3f center, Vector3f right, Vector3f up, float radius, double angle) {
        return center
                .add(right.mult((float) Math.cos(angle) * radius))
                .add(up.mult((float) Math.sin(angle) * radius));
    }

    private static void addTriangle(
            VertexConsumer buffer,
            PoseStack poseStack,
            Vec3 camPos,
            Color color,
            float volumeAlpha,
            Vector3f a,
            float alphaA,
            Vector3f b,
            float alphaB,
            Vector3f c,
            float alphaC
    ) {
        addVertex(buffer, poseStack, a, camPos, color, volumeAlpha, alphaA);
        addVertex(buffer, poseStack, b, camPos, color, volumeAlpha, alphaB);
        addVertex(buffer, poseStack, c, camPos, color, volumeAlpha, alphaC);
        addVertex(buffer, poseStack, c, camPos, color, volumeAlpha, alphaC);
        addVertex(buffer, poseStack, b, camPos, color, volumeAlpha, alphaB);
        addVertex(buffer, poseStack, a, camPos, color, volumeAlpha, alphaA);
    }

    private static void addVertex(VertexConsumer buffer, PoseStack poseStack, Vector3f worldPos,
                                  Vec3 camPos, Color color, float volumeAlpha, float alphaFactor) {
        int alpha = Math.clamp((int) (255f * volumeAlpha * alphaFactor), 0, 255);
        buffer.addVertex(
                        poseStack.last().pose(),
                        worldPos.x - (float) camPos.x,
                        worldPos.y - (float) camPos.y,
                        worldPos.z - (float) camPos.z
                )
                .setColor(color.getRed(), color.getGreen(), color.getBlue(), alpha);
    }
}
