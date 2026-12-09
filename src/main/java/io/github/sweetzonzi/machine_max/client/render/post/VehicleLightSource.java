package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.render.VehicleLightSampling;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LightingSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightingSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.visual.VisualEffectHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.awt.Color;

/**
 * 载具灯光来源：把已激活的载具灯提交为屏幕空间表面光。
 *
 * <p>{@code point} 的表面光按 {@code range} 提交。{@code beam} 的表面锥光需要方向与内外角数组，
 * 留到 P5；在 P5 之前，本来源为它提交一个半径 {@link #BEAM_LAMP_RADIUS_M} 的灯头球，只承担
 * 灯头光晕与星芒（表面项因此限制在灯头附近），锥形几何仍由
 * {@link io.github.sweetzonzi.machine_max.client.render.renderer.LightSourceRenderer} 承担空气中
 * 可见光形。{@code point} 的光晕同样由本来源的 {@link ScreenSpaceLight#setGlow} 空气散射项绘制，
 * 因此按逐像素深度截断。</p>
 *
 * <p>门禁、定位器存在性与位姿采样统一走 {@link VehicleLightSampling}，与锥形几何看到同一个位姿。
 * 采集只读共享集合，失效清理仍由 {@code LightSourceRenderer#tick} 负责。优先级取
 * {@link ScreenSpaceLightPriority#VEHICLE_LIGHT}；容量吃紧时按既定的严格优先级规则处理，
 * 本来源不额外保留名额。</p>
 */
public final class VehicleLightSource implements ScreenSpaceLightSource {
    private static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "vehicle");
    /**
     * S2 的绝对容差（m）：允许灯心与车体/灯具表面之间的小深度差，避免自己的外壳把星芒整条判掉。
     * 与命中光取同一个量级。
     */
    private static final float SOURCE_DEPTH_TOLERANCE_M = 0.25f;
    /**
     * P5 之前 {@code beam} 的灯头球半径（m）。
     *
     * <p>只用于让大灯在锥形表面光落地前也有灯头光晕与星芒；它不是光束的照射半径，锥形几何的
     * 轴向长度仍取内容字段 {@code range}。P5 接入锥光后改为 {@link ScreenSpaceLight#setSpot}，
     * 这个球不再提交。</p>
     */
    private static final float BEAM_LAMP_RADIUS_M = 1.0f;

    private final ScreenSpaceLight light = new ScreenSpaceLight();
    private final Vector3f viewPos = new Vector3f();
    private final Vector3f color = new Vector3f();

    @Override
    public ResourceLocation id() {
        return ID;
    }

    @Override
    public int priority() {
        return ScreenSpaceLightPriority.VEHICLE_LIGHT;
    }

    /**
     * 提交本帧全部可见的 {@code point} 车灯。
     *
     * @param frame 本次主视图的只读上下文
     * @param out   本帧的光源表
     */
    @Override
    public void collect(LightFrameContext frame, ScreenSpaceLightBuffer out) {
        Level level = frame.level();
        Vec3 camera = frame.cameraPos();
        if (level == null || camera == null || !MMClientConfig.isVehicleLightEnabled()) return;
        float category = MMClientConfig.getVehicleLightIntensity();
        if (category <= 0f) return;

        for (LightingSubsystem subsystem : VisualEffectHelper.lightingSubsystems) {
            if (!VehicleLightSampling.isRenderable(subsystem, level)) continue;
            LightingSubsystemStaticAttr attr = subsystem.attr.getStaticAttribute();
            if (attr.getRange() <= 0f || attr.getIntensity() <= 0f) continue;
            boolean beam = attr.getLightType() == LightingSubsystemStaticAttr.LightType.BEAM;
            // P5 之前 beam 的灯头球只服务光晕与星芒；两者都关掉时不再提交，避免多出一小块灯头地面光。
            if (beam && attr.getGlow() <= 0f && attr.getGlare() <= 0f) continue;
            if (!VehicleLightSampling.resolveViewPosition(
                    subsystem, frame.partialTick(), camera, frame.modelViewMatrix(), viewPos)) {
                continue;
            }

            Color rgb = attr.getColor();
            color.set(rgb.getRed() / 255f, rgb.getGreen() / 255f, rgb.getBlue() / 255f);

            float radius = beam ? BEAM_LAMP_RADIUS_M : attr.getRange();
            light.setPoint(viewPos, radius, color, attr.getIntensity() * category,
                    ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH, SOURCE_DEPTH_TOLERANCE_M, 0f);
            // 近场半径按内容走：灯头自身占据的那一段按 I/r² 取平，灯罩周围的引擎盖、侧板因此不会被
            // 自己的灯按 I/d² 打成亮面。它同时是该盏灯在 S3 光心一端的排除长度。
            light.setNearRadius(attr.getNearRadius());
            // 光晕半径用内容强度（不含类别倍率）派生；glow 同时缩放半径与亮度，不改变表面光的物理强度。
            light.setGlow(attr.getIntensity(), attr.getGlow());
            light.setGlare(attr.getGlare());
            out.submit(light);
        }
    }
}
