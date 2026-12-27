package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractViewpointSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SightSubsystem;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 实体视点与第三人称座椅观察共用的 HUD，显示操作者意图和各受控发射管的实际出射方向。 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public class SightHud implements LayeredDraw.Layer {
    private static final WeaponReticles<SeatSubsystem> WEAPONS = new WeaponReticles<>();

    /**
     * 客户端主线程在实体视点或座椅第三人称下绘制观察意图和受控武器指向。
     *
     * @param guiGraphics 本帧 GUI 绘制上下文
     * @param deltaTracker 游戏帧时钟，枪口插值以主相机的时刻为准
     */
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
        WEAPONS.render(guiGraphics, seat);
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
        if (offset != null) {
            WeaponReticles.drawRing(guiGraphics, screenW * .5f + offset[0], screenH * .5f + offset[1],
                    WeaponReticles.TARGET_SIZE);
        }
    }

    /**
     * 客户端主线程每刻末按本地座椅采样，离座时释放本座椅的指向数据。
     *
     * @param event 客户端逻辑刻结束事件
     */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        WEAPONS.sample(CameraController.getControllingSeat());
    }
}
