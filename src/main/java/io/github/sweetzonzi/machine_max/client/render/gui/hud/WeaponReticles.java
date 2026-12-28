package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.common.control.aim.AimMath;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection.Slot;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 客户端主线程为一个 HUD 保存受控发射管的逐刻测距结果，按最终相机逐帧投影。
 * 座椅和外部机位各持有自己的实例，切换宿主时不借用其他机位的测距。
 *
 * @param <H> 同时提供武器选择和本地锁定点的操控宿主
 */
@OnlyIn(Dist.CLIENT)
public final class WeaponReticles<H extends IWeaponControlHost & ITargetLockHost> {
    static final ResourceLocation AIM_RING = ResourceLocation.fromNamespaceAndPath(
            MachineMax.MOD_ID, "textures/gui/aim_ring.png");
    /** 含透明边缘的观察环和发射管指向环边长，单位为 GUI 像素。 */
    public static final int TARGET_SIZE = 16;
    public static final int TUBE_SIZE = 8;

    /** 每刻每管冻结一次测距和对准判定，槽位低四位按 1 至 4 槽排列。 */
    private record TubeSight(WeaponControllerSubsystem station, int slots, double distance,
                             boolean aimed) {}

    private Map<LauncherSubsystem, TubeSight> tubes = Map.of();
    private final WeaponRingLayer layer = new WeaponRingLayer();
    private @Nullable H sampledHost;

    /**
     * 客户端主线程每刻末采样两级仲裁均胜出的发射管。跨槽的同一站汇总槽位后只遍历一次。
     * 跟踪锁定点的管直接使用目标深度，其余管测量直射首撞距离。无弹与停火不影响跟瞄。
     *
     * @param host 本地操作者当前使用的宿主，传空释放上一个宿主及其发射管
     */
    public void sample(@Nullable H host) {
        Minecraft mc = Minecraft.getInstance();
        if (host == null || mc.player == null || mc.level == null || !host.isWeaponControlAuthorized(mc.player)) {
            tubes = Map.of();
            sampledHost = null;
            layer.release();
            return;
        }
        Map<LauncherSubsystem, TubeSight> measured = new IdentityHashMap<>();
        boolean locked = host.isWeaponTrackingEnabled() && host.targetLock().point(1f) != null;
        var source = host.asSubsystem();
        Map<WeaponControllerSubsystem, Integer> stations = new IdentityHashMap<>();
        for (Slot slot : Slot.values()) {
            for (var station : host.getActiveWeaponControllers(slot)) {
                stations.merge(station, 1 << slot.index(), (a, b) -> a | b);
            }
        }
        stations.forEach((station, slots) -> {
            if (!station.controlledBy(source)) return;
            Vec3 command = station.getTargetPosition();
            float tolerance = station.attr.staticAttribute.getAimToleranceDeg();
            boolean tracks = locked && station.attr.staticAttribute.isTrackLockedTarget();
            for (var launcher : station.getLaunchers().keySet()) {
                if (measured.containsKey(launcher) || !launcher.isActive() || launcher.isDestroyed()
                        || launcher.getSubPart().isRemoved) continue;
                if (command == null || launcher.fireCommandSource() != station) continue;
                var hit = tracks ? null : launcher.findAimHit(AimMath.AIM_DISTANCE_METERS);
                double distance = hit == null ? AimMath.AIM_DISTANCE_METERS : hit.fraction() * AimMath.AIM_DISTANCE_METERS;
                measured.put(launcher, new TubeSight(station, slots, distance,
                        launcher.isAimedAt(command, tolerance)));
            }
        });
        sampledHost = host;
        tubes = measured;
    }

    /**
     * 客户端主线程按主相机同一插值时刻重建各管的散布中心线。短刻依据裁剪前的有效槽位，
     * 目标转到相机背面或屏幕外不会改变其余指向环的标记。
     *
     * @param gui 本帧 GUI 绘制上下文
     * @param host 本帧使用的宿主，与采样来源不一致时跳过武器指向环
     */
    public void render(GuiGraphics gui, H host) {
        layer.clear();
        if (sampledHost != host || tubes.isEmpty()) return;
        var camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        float partialTick = camera.getPartialTickTime();
        Vec3 target = host.isWeaponTrackingEnabled() ? host.targetLock().point(partialTick) : null;
        int width = gui.guiWidth();
        int height = gui.guiHeight();
        float fov = CameraController.getCurrentFov();
        for (var entry : tubes.entrySet()) {
            var launcher = entry.getKey();
            TubeSight tube = entry.getValue();
            var part = launcher.getSubPart();
            if (part.isRemoved || !launcher.isActive() || launcher.isDestroyed()
                    || !tube.station.controlledBy(host.asSubsystem())) continue;
            if (launcher.fireCommandSource() != tube.station || tube.station.getTargetPosition() == null) continue;
            var muzzle = part.getAnimatedLocatorWorldTransform(launcher.attr.locator, partialTick);
            if (muzzle == null) muzzle = part.getLerpedLocatorWorldTransform(launcher.attr.locator, partialTick);
            Vec3 from = SparkMathKt.toVec3(muzzle.getTranslation());
            double distance = target != null && tube.station.attr.staticAttribute.isTrackLockedTarget()
                    ? from.distanceTo(target) : tube.distance;
            Vec3 point = from.add(launcher.getInterpolatedEffectiveFireDirection(partialTick).scale(distance));
            float[] offset = ScreenProjectionUtil.worldToScreenOffset(point, camera, fov, width, height);
            layer.add(tube.slots, tube.aimed, offset, width, height);
        }
        layer.draw(gui);
    }

    /**
     * 客户端主线程绘制发射管指向环和固定在画面中心的瞄准点。两侧横线为本帧可见的环和短刻留白。
     * 没有受控发射管时也显示完整的中心标记。
     *
     * @param gui 本帧 GUI 绘制上下文
     * @param host 本帧使用的操控宿主
     */
    public void renderWithCenterMark(GuiGraphics gui, H host) {
        render(gui, host);
        WeaponCenterMark.draw(gui, layer);
    }

    /**
     * 客户端主线程按浮点圆心绘制观察环或一般模式的交互环，不附带武器槽短刻。
     *
     * @param gui 本帧 GUI 绘制上下文
     * @param x 圆心距画面左侧的 GUI 像素数
     * @param y 圆心距画面上侧的 GUI 像素数
     * @param size 含透明边缘的贴图边长，取 {@link #TARGET_SIZE} 或 {@link #TUBE_SIZE}
     */
    public static void drawRing(GuiGraphics gui, float x, float y, int size) {
        float radius = size * .375f;
        if (x < radius || y < radius || x > gui.guiWidth() - radius || y > gui.guiHeight() - radius) return;
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        gui.pose().pushPose();
        gui.pose().translate(x - size * .5f, y - size * .5f, 0);
        gui.blit(AIM_RING, 0, 0, 0, 0, size, size, size, size);
        gui.pose().popPose();
        RenderSystem.disableBlend();
    }
}
