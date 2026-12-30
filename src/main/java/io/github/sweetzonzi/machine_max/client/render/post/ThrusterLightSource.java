package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.render.ThrusterEffects;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr.IgnitionLight;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr.LightType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr.WorkingLight;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.awt.Color;

/**
 * 推进器屏幕空间光源来源：按持续尾焰与点火瞬闪两个独立优先级实例提交全部活跃喷口（含附加挂点）。
 *
 * <p>持续尾焰（{@link #working()}）的亮度与光晕基础强度按平滑推力负载 {@code load} 线性缩放，
 * 有效照射范围按 {@code range * sqrt(load)} 缩放（与 {@code 1/d²} 等照度半径一致，并以
 * {@code min(range, near_radius)} 兜底避免小油门被窗函数截黑）。</p>
 *
 * <p>点火瞬闪（{@link #ignition()}）按 {@code (1 - u)²} 二次包络衰减，光晕半径取静态峰值强度
 * {@code intensity} 派生以避免闪光期间光晕回缩，范围保持配置值。</p>
 *
 * <p>光型支持 {@code point} 与沿排气方向（对齐后局部 {@code -Z}）照射的 {@code spot}，
 * 内外锥角比例与车灯保持一致（{@code 0.8}）。</p>
 */
public final class ThrusterLightSource implements ScreenSpaceLightSource {
    private static final ResourceLocation WORKING_ID =
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "thruster_working");
    private static final ResourceLocation IGNITION_ID =
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "thruster_ignition");

    /** 锥光内锥角与外锥角之比，与车灯口径一致。 */
    private static final float INNER_CONE_RATIO = 0.8f;
    /** 低于该阈值的残余持续负载跳过提交，避免极微弱姿态喷口占槽。 */
    static final float MIN_ACTIVE_LOAD = 0.01f;
    /** 相机在影响球外部时，屏幕投影半径低于该像素数的喷口跳过提交。 */
    static final float MIN_SCREEN_RADIUS_PX = 4.0f;
    /** S2 星芒遮挡判定的最小绝对容差（m），实际取它与近场半径的较大值。 */
    private static final float MIN_SOURCE_DEPTH_TOLERANCE_M = 0.35f;

    private final ResourceLocation id;
    private final int priority;
    private final boolean ignitionMode;

    private final ScreenSpaceLight light = new ScreenSpaceLight();
    private final Vector3f viewPos = new Vector3f();
    private final Vector3f viewAxis = new Vector3f();
    private final Vector3f viewEnd = new Vector3f();
    private final Vector3f exhaustScratch = new Vector3f();
    private final Vector3f colorScratch = new Vector3f();

    private ThrusterLightSource(ResourceLocation id, int priority, boolean ignitionMode) {
        this.id = id;
        this.priority = priority;
        this.ignitionMode = ignitionMode;
    }

    /** @return 持续尾焰光源实例（优先级 {@link ScreenSpaceLightPriority#THRUSTER_WORKING}） */
    public static ThrusterLightSource working() {
        return new ThrusterLightSource(WORKING_ID, ScreenSpaceLightPriority.THRUSTER_WORKING, false);
    }

    /** @return 点火瞬闪光源实例（优先级 {@link ScreenSpaceLightPriority#THRUSTER_IGNITION}） */
    public static ThrusterLightSource ignition() {
        return new ThrusterLightSource(IGNITION_ID, ScreenSpaceLightPriority.THRUSTER_IGNITION, true);
    }

    @Override
    public ResourceLocation id() {
        return id;
    }

    @Override
    public int priority() {
        return priority;
    }

    /**
     * 渲染线程：按实例模式采集本维度全部活跃推进器喷口（含主挂点与附加挂点）的光效。
     *
     * @param frame 本次主视图的只读上下文
     * @param out   本帧的光源表
     */
    @Override
    public void collect(LightFrameContext frame, ScreenSpaceLightBuffer out) {
        Level level = frame.level();
        if (level == null || frame.cameraPos() == null || !MMClientConfig.isThrusterLightEnabled()) return;
        float categoryIntensity = MMClientConfig.getThrusterLightIntensity();
        if (!(categoryIntensity > 0f)) return;

        if (ignitionMode) {
            ThrusterEffects.INSTANCE.forEachIgnitionLight(level, frame.partialTick(),
                    (origin, exhaust, config, normalizedAge) ->
                            submitIgnition(frame, out, origin, exhaust, config, normalizedAge, categoryIntensity));
        } else {
            ThrusterEffects.INSTANCE.forEachWorkingLight(level, frame.partialTick(),
                    (origin, exhaust, config, load) ->
                            submitWorking(frame, out, origin, exhaust, config, load, categoryIntensity));
        }
    }

    /**
     * 提交单个活跃喷口的持续尾焰屏幕空间光。
     *
     * @param frame             本帧视口上下文
     * @param out               目标光源表
     * @param originWorld       挂点世界坐标
     * @param exhaustWorld      排气世界方向（对齐后的局部 {@code -Z}）
     * @param config            持续光静态配置
     * @param load              当前平滑推力负载，范围 {@code [0, 1]}
     * @param categoryIntensity 推进器光照类别倍率
     */
    void submitWorking(LightFrameContext frame, ScreenSpaceLightBuffer out,
                       Vec3 originWorld, Vector3f exhaustWorld,
                       WorkingLight config, float load, float categoryIntensity) {
        if (!Float.isFinite(load) || load < MIN_ACTIVE_LOAD || !(categoryIntensity > 0f)) return;
        float clampedLoad = Math.clamp(load, 0f, 1f);
        float effectiveRange = effectiveWorkingRange(config, clampedLoad);
        float baseIntensity = config.intensity() * clampedLoad;
        float intensity = baseIntensity * categoryIntensity;
        submitNozzleLight(frame, out, originWorld, exhaustWorld,
                config.lightType(), config.color(), effectiveRange, intensity, baseIntensity,
                config.beamAngle(), config.nearRadius(), config.offset(), config.glow(), config.glare());
    }

    /**
     * 提交单个喷口的一次点火瞬闪屏幕空间光。
     *
     * @param frame             本帧视口上下文
     * @param out               目标光源表
     * @param originWorld       挂点世界坐标
     * @param exhaustWorld      排气世界方向（对齐后的局部 {@code -Z}）
     * @param config            点火光静态配置
     * @param normalizedAge     归一化寿命 {@code age / duration}，有效范围 {@code [0, 1)}
     * @param categoryIntensity 推进器光照类别倍率
     */
    void submitIgnition(LightFrameContext frame, ScreenSpaceLightBuffer out,
                        Vec3 originWorld, Vector3f exhaustWorld,
                        IgnitionLight config, float normalizedAge, float categoryIntensity) {
        if (!Float.isFinite(normalizedAge) || normalizedAge < 0f || normalizedAge >= 1f || !(categoryIntensity > 0f)) {
            return;
        }
        float remaining = 1f - normalizedAge;
        float envelope = remaining * remaining;
        float baseIntensity = config.intensity();
        float intensity = baseIntensity * envelope * categoryIntensity;
        submitNozzleLight(frame, out, originWorld, exhaustWorld,
                config.lightType(), config.color(), config.range(), intensity, baseIntensity,
                config.beamAngle(), config.nearRadius(), config.offset(), config.glow(), config.glare());
    }

    /**
     * 计算持续尾焰在当前负载下的有效照射范围：随 {@code sqrt(load)} 缩放并与近场半径兜底取大。
     *
     * @param config 持续光配置
     * @param load   归一化负载 {@code [0, 1]}
     * @return 有效照射半径（m）
     */
    static float effectiveWorkingRange(WorkingLight config, float load) {
        float floor = Math.min(config.range(), config.nearRadius());
        return Math.max(config.range() * (float) Math.sqrt(load), floor);
    }

    private void submitNozzleLight(LightFrameContext frame, ScreenSpaceLightBuffer out,
                                   Vec3 originWorld, Vector3f exhaustWorld,
                                   LightType lightType, Color rgb, float range,
                                   float intensity, float baseIntensity,
                                   float beamAngle, float nearRadius, float offset,
                                   float glow, float glare) {
        Vec3 camera = frame.cameraPos();
        if (camera == null || !(range > 0f) || !(intensity > 0f)) return;

        exhaustScratch.set(exhaustWorld);
        float axisLenSq = exhaustScratch.lengthSquared();
        boolean hasAxis = axisLenSq > 1.0e-6f && Float.isFinite(axisLenSq);
        if (hasAxis) {
            exhaustScratch.mul((float) (1.0 / Math.sqrt(axisLenSq)));
        }

        double ox = originWorld.x;
        double oy = originWorld.y;
        double oz = originWorld.z;
        if (offset > 0f && hasAxis) {
            ox += exhaustScratch.x * (double) offset;
            oy += exhaustScratch.y * (double) offset;
            oz += exhaustScratch.z * (double) offset;
        }

        viewPos.set((float) (ox - camera.x), (float) (oy - camera.y), (float) (oz - camera.z));
        frame.modelViewMatrix().transformPosition(viewPos);

        float glowRadius = glow > 0f && baseIntensity > 0f
                ? Math.min(ScreenSpaceLight.GLOW_SCALE_M * (float) Math.sqrt(baseIntensity) * glow,
                ScreenSpaceLight.MAX_GLOW_RADIUS_M)
                : 0f;
        float boundRadius = Math.max(range, glowRadius);
        float frontDepth = -viewPos.z;
        if (frame.focalPx() > 0f && frontDepth > boundRadius
                && frame.focalPx() * boundRadius / frontDepth < MIN_SCREEN_RADIUS_PX) {
            return;
        }

        colorScratch.set(rgb.getRed() / 255f, rgb.getGreen() / 255f, rgb.getBlue() / 255f);
        float s2Tolerance = Math.max(MIN_SOURCE_DEPTH_TOLERANCE_M, nearRadius);

        if (lightType == LightType.SPOT) {
            if (!hasAxis) return;
            viewAxis.set(exhaustScratch);
            frame.modelViewMatrix().transformDirection(viewAxis);
            float viewAxisLenSq = viewAxis.lengthSquared();
            if (!(viewAxisLenSq > 1.0e-6f) || !Float.isFinite(viewAxisLenSq)) return;
            viewAxis.mul((float) (1.0 / Math.sqrt(viewAxisLenSq)));
            float outerHalfAngle = (float) Math.toRadians(beamAngle * 0.5f);
            float cosOuter = (float) Math.cos(outerHalfAngle);
            float cosInner = (float) Math.cos(outerHalfAngle * INNER_CONE_RATIO);
            viewEnd.set(viewAxis).mul(range).add(viewPos);
            light.setSpot(viewPos, viewEnd, range, colorScratch, intensity, cosInner, cosOuter,
                    ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH, s2Tolerance);
        } else {
            light.setPoint(viewPos, range, colorScratch, intensity,
                    ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH, s2Tolerance);
        }
        light.setNearRadius(nearRadius);
        light.setGlow(baseIntensity, glow);
        light.setGlare(glare);
        out.submit(light);
    }
}
