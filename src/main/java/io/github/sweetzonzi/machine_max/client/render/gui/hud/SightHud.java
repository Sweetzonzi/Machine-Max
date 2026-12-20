package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.common.control.aim.AimMath;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractViewpointSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SightSubsystem;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** 实体视点与第三人称座椅观察共用的 HUD，显示操作者意图和当前主武器的逐管指向。 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public class SightHud implements LayeredDraw.Layer {
    /** 可由资源包覆盖的圆环贴图，透明度与线宽由素材定义。 */
    private static final ResourceLocation AIM_RING = ResourceLocation.fromNamespaceAndPath(
            MachineMax.MOD_ID, "textures/gui/aim_ring.png");
    /** 贴图的显示边长（GUI 像素），包括透明留边。 */
    private static final int RING_SIZE = 16;
    /** 管轴指向使用半尺寸圆环，每根有效发射管独立投影。 */
    private static final int WEAPON_RING_SIZE = 8;
    /** 可见圆环外半径，用于屏幕边界判断（GUI 像素）。 */
    private static final float CENTER_RING_OUTER_RADIUS = 6f;

    /** 客户端主线程每刻同时发布直射距离（格）和该管的瞄准门判定。 */
    private record TubeSight(double distance, boolean aimed) {}
    private static Map<LauncherSubsystem, TubeSight> tubes = Map.of();

    @Override
    public void render(@NotNull GuiGraphics guiGraphics, @NotNull DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui) {
            return;
        }

        SeatSubsystem seat = CameraController.getControllingSeat();
        if (seat == null || !seat.isActive() || seat.getSubPart().isRemoved) {
            return;
        }
        AbstractViewpointSubsystem camera = CameraController.getActiveCamera();
        // 普通座椅只在第三人称显示，实体镜头使用设备第一人称。
        if (camera == null && mc.options.getCameraType().isFirstPerson()) {
            return;
        }

        int screenW = guiGraphics.guiWidth();
        int screenH = guiGraphics.guiHeight();
        renderTargetRing(guiGraphics, camera, screenW, screenH);
        renderWeaponRings(guiGraphics, seat, screenW, screenH);
    }

    /**
     * 客户端主线程绘制大圈。镜头跟踪时沿插值后的火控解叠加玩家微调，自由观察时显示观察意图。
     *
     * @param guiGraphics 当前帧 GUI
     * @param camera 实体视点，普通座椅观察时为空
     * @param screenW GUI 宽度，单位为像素
     * @param screenH GUI 高度，单位为像素
     */
    private void renderTargetRing(GuiGraphics guiGraphics, @Nullable AbstractViewpointSubsystem camera,
                                  int screenW, int screenH) {
        Minecraft mc = Minecraft.getInstance();
        float partialTick = mc.gameRenderer.getMainCamera().getPartialTickTime();
        Vec3 target = CameraController.getRenderedSightPointWorld(FireControlHudData.solutionPoint(partialTick));
        if (target == null) {
            return;
        }
        float[] offset = ScreenProjectionUtil.worldToScreenOffset(target, mc.gameRenderer.getMainCamera(),
                CameraController.getCurrentFov(), screenW, screenH);
        // 只有跟踪目标的固定炮镜统一解算两轴。手瞄时保留无稳轴的累计值。
        if (!CameraController.isTargetModeActive() && camera instanceof SightSubsystem sight
                && (!sight.sightAttr.staticAttribute.horizontalStabilized || !sight.sightAttr.staticAttribute.verticalStabilized)) {
            var settings = sight.sightAttr.staticAttribute;
            Vec3 relative = CameraController.getRelativeAimPointWorld();
            float[] relativeOffset = relative == null ? null : ScreenProjectionUtil.worldToScreenOffset(relative,
                    mc.gameRenderer.getMainCamera(), CameraController.getCurrentFov(), screenW, screenH);
            if (relativeOffset == null || (offset == null && (settings.horizontalStabilized || settings.verticalStabilized))) {
                return;
            }
            // 无稳轴显示累计后尚未被机构追上的偏差；稳定轴显示保持世界点的投影。
            offset = new float[]{settings.horizontalStabilized ? offset[0] : relativeOffset[0],
                    settings.verticalStabilized ? offset[1] : relativeOffset[1]};
        }
        renderRing(guiGraphics, offset, RING_SIZE, screenW, screenH, false);
    }

    /**
     * 客户端主线程按相机的插值时刻绘制各炮管的实际轴向。锁定期间以目标距离投影，
     * 避免炮口射线扫过近处障碍时视差突变。真实弹道首撞由火控绿点独立表示。
     *
     * @param guiGraphics 当前帧 GUI
     * @param seat 本地操作者座椅
     * @param screenW GUI 宽度，单位为像素
     * @param screenH GUI 高度，单位为像素
     */
    private void renderWeaponRings(GuiGraphics guiGraphics, SeatSubsystem seat, int screenW, int screenH) {
        Minecraft mc = Minecraft.getInstance();
        var renderCamera = mc.gameRenderer.getMainCamera();
        float partialTick = renderCamera.getPartialTickTime();
        var lock = seat.getTargetLock();
        Vec3 target = lock == null ? null : lock.point(partialTick);
        Set<LauncherSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var controller : seat.getActiveMainWeaponControllers()) {
            for (var launcher : controller.getLaunchers().keySet()) {
                var subPart = launcher.getSubPart();
                if (!seen.add(launcher) || !launcher.isActive() || launcher.isDestroyed() || subPart.isRemoved) continue;
                // 挂点与相机使用同一插值时刻；只读已发布状态，管轴不合入 FireCommand 的修正量。
                Transform mount = subPart.getLerpedLocatorWorldTransform(launcher.attr.locator, partialTick);
                Vec3 from = SparkMathKt.toVec3(mount.getTranslation());
                Vector3f forward = SparkMathKt.toQuaternionf(mount.getRotation()).transform(new Vector3f(0, 0, -1));
                TubeSight tube = tubes.get(launcher);
                double distance = target != null && controller.attr.staticAttribute.isTrackLockedTarget() ? from.distanceTo(target)
                        : tube != null ? tube.distance : AimMath.AIM_DISTANCE_METERS;
                Vec3 point = from.add(forward.x * distance, forward.y * distance, forward.z * distance);
                float[] offset = ScreenProjectionUtil.worldToScreenOffset(point, renderCamera,
                        CameraController.getCurrentFov(), screenW, screenH);
                renderRing(guiGraphics, offset, WEAPON_RING_SIZE, screenW, screenH, tube != null && tube.aimed);
            }
        }
    }

    /**
     * 客户端主线程每刻按控制器的实际执行点和型号容差检查逐管对准状态，与装填状态无关。
     * 无锁时以直射命中距离确定投影深度，有锁时在绘制阶段读取插值锁定点。
     *
     * @param event 客户端逻辑刻结束事件
     */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        SeatSubsystem seat = CameraController.getControllingSeat();
        if (seat == null || !seat.isActive() || seat.getSubPart().isRemoved
                || mc.player == null || mc.level == null) {
            tubes = Map.of();
            return;
        }
        boolean locked = seat.getTargetLock() != null;
        Map<LauncherSubsystem, TubeSight> measured = new IdentityHashMap<>();
        for (var controller : seat.getActiveMainWeaponControllers()) {
            Vec3 command = controller.getTargetPosition();
            float tolerance = controller.attr.staticAttribute.getAimToleranceDeg();
            for (var launcher : controller.getLaunchers().keySet()) {
                if (measured.containsKey(launcher) || !launcher.isActive() || launcher.isDestroyed()
                        || launcher.getSubPart().isRemoved) continue;
                RayHit hit = locked && controller.attr.staticAttribute.isTrackLockedTarget()
                        ? null : launcher.findAimHit(AimMath.AIM_DISTANCE_METERS);
                double distance = hit == null ? AimMath.AIM_DISTANCE_METERS : hit.fraction() * AimMath.AIM_DISTANCE_METERS;
                measured.put(launcher, new TubeSight(distance, command != null && launcher.isAimedAt(command, tolerance)));
            }
        }
        tubes = measured;
    }

    /**
     * 客户端主线程以亚像素精度绘制圆环。对准时叠绘同一半透明贴图，保持资源包定义的颜色和轮廓。
     *
     * @param guiGraphics 当前帧 GUI
     * @param offset 相对画面中心的 GUI 像素偏移，投影无效时为空
     * @param size 圆环贴图边长，单位为 GUI 像素
     * @param screenW GUI 宽度，单位为像素
     * @param screenH GUI 高度，单位为像素
     * @param highlight 是否提亮满足瞄准门限的炮管小圈
     */
    private void renderRing(GuiGraphics guiGraphics, float @Nullable [] offset, int size, int screenW, int screenH,
                            boolean highlight) {
        if (offset == null) return;
        // 贴图中心保留浮点投影，亚像素误差不会在半像素边界放大成整像素往返。
        float x = screenW * .5f + offset[0];
        float y = screenH * .5f + offset[1];
        float radius = CENTER_RING_OUTER_RADIUS * size / RING_SIZE;
        if (x < radius || y < radius || x > screenW - radius || y > screenH - radius) {
            return;
        }
        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(x - size * .5f, y - size * .5f, 0);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        guiGraphics.blit(AIM_RING, 0, 0, 0, 0, size, size, size, size);
        if (highlight) guiGraphics.blit(AIM_RING, 0, 0, 0, 0, size, size, size, size);
        RenderSystem.disableBlend();
        guiGraphics.pose().popPose();
    }
}
