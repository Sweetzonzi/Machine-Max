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
 * 载具灯光来源：把正在发光（点亮或淡出尾段）的载具灯提交为屏幕空间表面光。
 *
 * <p>{@code point} 的表面光按 {@code range} 作径向照射半径提交为球光；{@code beam} 提交为锥光：
 * 影响半径同样取 {@code range}（轴向长度，也即锥尖到远端圆环的距离），照射方向取定位器局部
 * {@code -Z}，内锥角固定为外锥角的 {@link #INNER_CONE_RATIO}。锥光被同半径球截断，所以轴向末端与
 * 径向边界都是有限支撑，不需要额外的长度窗。空气中的可见光形仍由
 * {@link io.github.sweetzonzi.machine_max.client.render.renderer.LightSourceRenderer} 承担，两者
 * 共用 {@link VehicleLightSampling} 的同一个位姿与同一条轴线。</p>
 *
 * <p>光晕由 {@link ScreenSpaceLight#setGlow} 的空气散射项绘制，按逐像素深度截断；星芒按光源级
 * 遮挡门禁。两者都与形状无关：锥光只改变表面项的角窗。</p>
 *
 * <p>门禁、定位器存在性与位姿采样统一走 {@link VehicleLightSampling}，与锥形几何看到同一个位姿。
 * 采集只读共享集合，失效清理仍由 {@code LightSourceRenderer#tick} 负责。优先级取
 * {@link ScreenSpaceLightPriority#VEHICLE_LIGHT}；容量吃紧时按既定的严格优先级规则处理，
 * 本来源不额外保留名额。</p>
 *
 * <p>每帧动画亮度倍率来自 {@link VehicleLightSampling#sampleBrightness}，只乘进提交强度；
 * 光晕半径仍由静态基础强度派生，因此呼吸与闪烁改变的是亮度而不是光源尺寸。</p>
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
     * 内锥角与外锥角的比例：角窗在这两个角之间从 1 收到 0。
     *
     * <p>取 0.8 与内容侧对 {@code beam_angle} 的口径一致（外锥角由 {@code beam_angle} 给出），
     * 于是柔和收尾整段落在空气中的光柱内部，画面上的锥面边界与光柱边界重合。</p>
     */
    private static final float INNER_CONE_RATIO = 0.8f;

    /**
     * 外锥角的下限（度，完整锥角）：{@code beam_angle} 取 0 时内外两个余弦相等，
     * {@code smoothstep} 的两端重合会退化出未定义行为。
     */
    private static final float MIN_BEAM_ANGLE_DEG = 1.0f;

    private final ScreenSpaceLight light = new ScreenSpaceLight();
    private final Vector3f viewPos = new Vector3f();
    private final Vector3f viewAxis = new Vector3f();
    private final Vector3f viewEnd = new Vector3f();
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
     * 提交本帧全部可见的车灯：{@code point} 按球光、{@code beam} 按锥光。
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
            float brightness = VehicleLightSampling.sampleBrightness(subsystem, level, frame.partialTick());
            if (!(brightness > 0f)) continue;
            LightingSubsystemStaticAttr attr = subsystem.attr.getStaticAttribute();
            if (attr.getRange() <= 0f || attr.getIntensity() <= 0f) continue;
            if (!VehicleLightSampling.resolveViewPosition(
                    subsystem, frame.partialTick(), camera, frame.modelViewMatrix(), viewPos)) {
                continue;
            }

            Color rgb = attr.getColor();
            color.set(rgb.getRed() / 255f, rgb.getGreen() / 255f, rgb.getBlue() / 255f);
            float intensity = attr.getIntensity() * brightness * category;
            if (attr.getLightType() == LightingSubsystemStaticAttr.LightType.BEAM) {
                if (!VehicleLightSampling.resolveViewAxis(
                        subsystem, frame.partialTick(), frame.modelViewMatrix(), viewAxis)) {
                    continue;
                }
                float outerHalfAngle = (float) Math.toRadians(
                        Math.max(attr.getBeamAngle(), MIN_BEAM_ANGLE_DEG) * 0.5f);
                float cosOuter = (float) Math.cos(outerHalfAngle);
                float cosInner = (float) Math.cos(outerHalfAngle * INNER_CONE_RATIO);
                // 延续车灯 range 的轴向长度语义，将原光心和方向转换成锥轴两个端点。
                viewEnd.set(viewAxis).mul(attr.getRange()).add(viewPos);
                light.setSpot(viewPos, viewEnd, attr.getRange(), color, intensity, cosInner, cosOuter,
                        ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH, SOURCE_DEPTH_TOLERANCE_M);
            } else {
                light.setPoint(viewPos, attr.getRange(), color, intensity,
                        ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH, SOURCE_DEPTH_TOLERANCE_M);
            }
            // 近场半径按内容走：灯头自身占据的那一段按 I/r² 取平，灯罩周围的引擎盖、侧板因此不会被
            // 自己的灯按 I/d² 打成亮面。它同时是该盏灯在 S3 光心一端的排除长度。
            light.setNearRadius(attr.getNearRadius());
            // 光晕半径用静态基础强度（不含动画包络与类别倍率）派生；glow 同时缩放半径与亮度。
            light.setGlow(attr.getIntensity(), attr.getGlow());
            light.setGlare(attr.getGlare());
            out.submit(light);
        }
    }
}
