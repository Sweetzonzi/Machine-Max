package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.client.render.beam.ClientBeamManager;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamPreset;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * 光束屏幕空间线光源来源：把活跃光束以有限线段光源（{@code LINE}）提交进通用光源表，
 * 并在命中端点叠加一盏落点点光。
 *
 * <p>严格遵守线光契约：不向线光写入光晕或星芒参数（否则会被 {@link ScreenSpaceLightBuffer} 拒绝）。</p>
 */
public final class BeamLightSource implements ScreenSpaceLightSource {

    private static final ResourceLocation SOURCE_ID = ResourceLocation.parse("machine_max:beam");
    private static final float MIN_NEAR_RADIUS_M = 0.35f;
    private static final float IMPACT_OCCLUSION_TOLERANCE_M = 0.35f;
    private static final float IMPACT_GLOW_MULTIPLIER = 0.6f;
    private static final float IMPACT_GLARE_MULTIPLIER = 0.35f;

    private final ScreenSpaceLight light = new ScreenSpaceLight();
    private final Vector3f startView = new Vector3f();
    private final Vector3f endView = new Vector3f();
    private final Vector3f colorScratch = new Vector3f();

    @Override
    public ResourceLocation id() {
        return SOURCE_ID;
    }

    @Override
    public int priority() {
        return ScreenSpaceLightPriority.BEAM_LIGHT;
    }

    @Override
    public void collect(LightFrameContext frame, ScreenSpaceLightBuffer out) {
        Level level = frame.level();
        if (level == null || frame.cameraPos() == null) {
            return;
        }
        ClientBeamManager.INSTANCE.forEachActiveBeam(level, frame.partialTick(),
                (preset, startWorld, endWorld, impacted, alpha) ->
                        submitBeam(frame, out, preset, startWorld, endWorld, impacted, alpha));
    }

    /**
     * 提交单条光束对应的线光（以及可选的落点点光）。
     */
    void submitBeam(LightFrameContext frame, ScreenSpaceLightBuffer out,
                    BeamPreset preset, Vec3 startWorld, Vec3 endWorld,
                    boolean impacted, float alpha) {
        Vec3 camPos = frame.cameraPos();
        if (camPos == null || alpha <= 0f) {
            return;
        }

        // 先在 double 精度做相机平移，避免大坐标下 float32 截断。
        startView.set(
                (float) (startWorld.x - camPos.x),
                (float) (startWorld.y - camPos.y),
                (float) (startWorld.z - camPos.z)
        );
        frame.modelViewMatrix().transformPosition(startView);

        endView.set(
                (float) (endWorld.x - camPos.x),
                (float) (endWorld.y - camPos.y),
                (float) (endWorld.z - camPos.z)
        );
        frame.modelViewMatrix().transformPosition(endView);

        int rgb = preset.colorRgb();
        colorScratch.set(
                ((rgb >>> 16) & 0xFF) / 255f,
                ((rgb >>> 8) & 0xFF) / 255f,
                (rgb & 0xFF) / 255f
        );

        float halfWidth = Math.max(preset.width(), preset.height()) * 0.5f;
        float nearRadius = Math.max(MIN_NEAR_RADIUS_M, halfWidth);

        light.setLine(
                startView,
                endView,
                preset.lightRadius(),
                colorScratch,
                preset.lightIntensity() * alpha,
                ScreenSpaceLight.OcclusionMode.NONE,
                0f
        );
        light.setNearRadius(nearRadius);
        out.submit(light);

        if (impacted && preset.impactPointIntensity() > 0f && preset.impactPointRadius() > 0f) {
            float impactIntensity = preset.impactPointIntensity() * alpha;
            light.setPoint(
                    endView,
                    preset.impactPointRadius(),
                    colorScratch,
                    impactIntensity,
                    ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH,
                    IMPACT_OCCLUSION_TOLERANCE_M
            );
            light.setNearRadius(MIN_NEAR_RADIUS_M);
            light.setGlow(preset.impactPointIntensity(), IMPACT_GLOW_MULTIPLIER);
            light.setGlare(IMPACT_GLARE_MULTIPLIER);
            out.submit(light);
        }
    }
}
