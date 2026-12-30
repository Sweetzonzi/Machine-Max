package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr.IgnitionLight;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr.LightType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr.WorkingLight;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.awt.Color;

import static org.junit.jupiter.api.Assertions.*;

class ThrusterLightSourceTest {

    private static LightFrameContext frame() {
        LightFrameContext frame = new LightFrameContext();
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 1000f);
        frame.update(null, Vec3.ZERO, new Matrix4f(), projection, 1920, 1080, 770f, 128f, 0.5f);
        return frame;
    }

    @Test
    void workingPointScalesIntensityRangeAndGlowWithLoad() {
        WorkingLight config = new WorkingLight(
                LightType.POINT, new Color(80, 190, 255), 20f, 12f, 120f, 0.35f, 0f, 1.2f, 0.5f);
        LightFrameContext frame = frame();
        ThrusterLightSource source = ThrusterLightSource.working();

        ScreenSpaceLightBuffer full = new ScreenSpaceLightBuffer(4);
        full.beginFrame(frame, 1.0f);
        full.beginSource(source);
        source.submitWorking(frame, full, new Vec3(0, 0, -10), new Vector3f(0, 0, -1), config, 1.0f, 1.0f);
        full.endFrame();

        ScreenSpaceLightBuffer quarter = new ScreenSpaceLightBuffer(4);
        quarter.beginFrame(frame, 1.0f);
        quarter.beginSource(source);
        source.submitWorking(frame, quarter, new Vec3(0, 0, -10), new Vector3f(0, 0, -1), config, 0.25f, 1.0f);
        quarter.endFrame();

        assertEquals(1, full.count());
        assertEquals(1, quarter.count());
        assertEquals(0f, full.view()[7], 1e-6f, "POINT 形状位应为 0");
        assertEquals(12f, full.view()[3], 1e-5f, "满负载有效范围应等于配置最大范围");
        assertEquals(6f, quarter.view()[3], 1e-5f, "25% 负载有效范围应按 sqrt(load) 缩至一半");
        assertEquals(20f, full.colorIntensity()[3], 1e-5f, "满负载 1 m 处辐照度");
        assertEquals(5f, quarter.colorIntensity()[3], 1e-5f, "25% 负载 1 m 处辐照度按 load 缩放");
        assertEquals(full.aux()[2] * 0.5f, quarter.aux()[2], 1e-4f, "持续尾焰光晕半径随 sqrt(load) 缩放");

        // 低负载近场半径下限保护与极小阈值跳过
        WorkingLight smallRange = new WorkingLight(
                LightType.POINT, Color.WHITE, 10f, 1.0f, 120f, 0.4f, 0f, 1.0f, 0.5f);
        assertEquals(0.4f, ThrusterLightSource.effectiveWorkingRange(smallRange, 0.04f), 1e-6f);

        ScreenSpaceLightBuffer skipped = new ScreenSpaceLightBuffer(4);
        skipped.beginFrame(frame, 1.0f);
        skipped.beginSource(source);
        source.submitWorking(frame, skipped, new Vec3(0, 0, -10), new Vector3f(0, 0, -1),
                config, ThrusterLightSource.MIN_ACTIVE_LOAD * 0.5f, 1.0f);
        skipped.endFrame();
        assertEquals(0, skipped.count(), "低于最小持续负载门槛应跳过提交");
    }

    @Test
    void workingSpotAppliesExhaustOffsetAndConeAngles() {
        WorkingLight config = new WorkingLight(
                LightType.SPOT, new Color(255, 160, 80), 30f, 16f, 120f, 0.3f, 0.5f, 1.0f, 0.4f);
        LightFrameContext frame = frame();
        ThrusterLightSource source = ThrusterLightSource.working();
        ScreenSpaceLightBuffer buffer = new ScreenSpaceLightBuffer(4);

        buffer.beginFrame(frame, 1.0f);
        buffer.beginSource(source);
        source.submitWorking(frame, buffer, new Vec3(1.0, 2.0, -10.0), new Vector3f(0f, -2f, 0f), config, 1.0f, 1.0f);
        buffer.endFrame();

        assertEquals(1, buffer.count());
        float[] view = buffer.view();
        assertEquals(1.0f, view[0], 1e-5f);
        assertEquals(1.5f, view[1], 1e-5f, "沿归一化排气轴 (0,-1,0) 偏移 0.5 m");
        assertEquals(-10.0f, view[2], 1e-5f);
        assertEquals(16f, view[3], 1e-5f);
        assertEquals(0f, view[4], 1e-5f);
        assertEquals(-1f, view[5], 1e-5f, "锥光照射方向为归一化排气轴");
        assertEquals(0f, view[6], 1e-5f);
        assertEquals(1f, view[7], 1e-6f, "SPOT 形状位应为 1");

        float expectedCosOuter = (float) Math.cos(Math.toRadians(60.0));
        float expectedCosInner = (float) Math.cos(Math.toRadians(48.0));
        assertEquals(expectedCosOuter, buffer.aux()[4], 1e-5f, "外半角余弦");
        assertEquals(expectedCosInner, buffer.aux()[5], 1e-5f, "内半角余弦（外角 0.8 倍）");
    }

    @Test
    void ignitionFlashDecaysQuadraticallyWithStableGlowRadius() {
        IgnitionLight config = new IgnitionLight(
                LightType.POINT, new Color(255, 175, 70), 40f, 16f, 120f, 0.2f, 0.4f, 0.1f, 1.4f, 1.0f);
        LightFrameContext frame = frame();
        ThrusterLightSource source = ThrusterLightSource.ignition();

        ScreenSpaceLightBuffer start = new ScreenSpaceLightBuffer(4);
        start.beginFrame(frame, 1.0f);
        start.beginSource(source);
        source.submitIgnition(frame, start, new Vec3(0, 0, -10), new Vector3f(0, 0, -1), config, 0.0f, 1.0f);
        start.endFrame();

        ScreenSpaceLightBuffer half = new ScreenSpaceLightBuffer(4);
        half.beginFrame(frame, 1.0f);
        half.beginSource(source);
        source.submitIgnition(frame, half, new Vec3(0, 0, -10), new Vector3f(0, 0, -1), config, 0.5f, 1.0f);
        half.endFrame();

        ScreenSpaceLightBuffer expired = new ScreenSpaceLightBuffer(4);
        expired.beginFrame(frame, 1.0f);
        expired.beginSource(source);
        source.submitIgnition(frame, expired, new Vec3(0, 0, -10), new Vector3f(0, 0, -1), config, 1.0f, 1.0f);
        expired.endFrame();

        assertEquals(1, start.count());
        assertEquals(1, half.count());
        assertEquals(0, expired.count(), "归一化年龄 >= 1 的点火闪光不得提交");
        assertEquals(40f, start.colorIntensity()[3], 1e-5f);
        assertEquals(10f, half.colorIntensity()[3], 1e-5f, "半程年龄按 (1 - 0.5)² = 0.25 衰减");
        assertEquals(16f, half.view()[3], 1e-5f, "点火闪光范围保持配置值");
        assertEquals(start.aux()[2], half.aux()[2], 1e-5f, "点火闪光光晕半径由静态峰值派生，衰减期间不回缩");
    }

    @Test
    void multiLocatorOutletsSubmitEachPositionIndependently() {
        WorkingLight working = new WorkingLight(
                LightType.POINT, new Color(80, 190, 255), 18f, 10f, 120f, 0.35f, 0.1f, 1.0f, 0.5f);
        LightFrameContext frame = frame();
        ThrusterLightSource source = ThrusterLightSource.working();
        ScreenSpaceLightBuffer buffer = new ScreenSpaceLightBuffer(4);

        buffer.beginFrame(frame, 1.0f);
        buffer.beginSource(source);
        source.submitWorking(frame, buffer, new Vec3(-1.5, 0.0, -8.0), new Vector3f(0, 0, 1), working, 1.0f, 1.0f);
        source.submitWorking(frame, buffer, new Vec3(1.5, 0.0, -8.0), new Vector3f(0, 0, 1), working, 1.0f, 1.0f);
        buffer.endFrame();

        assertEquals(2, buffer.count(), "主挂点与附加挂点应各自提交一条独立光源");
        float x0 = buffer.view()[0];
        float x1 = buffer.view()[8];
        assertEquals(-1.5f, Math.min(x0, x1), 1e-5f);
        assertEquals(1.5f, Math.max(x0, x1), 1e-5f);
        assertEquals(-7.9f, buffer.view()[2], 1e-5f, "每个挂点各自应用排气偏移");
        assertEquals(-7.9f, buffer.view()[10], 1e-5f);
    }

    @Test
    void farWeakNozzleIsCulledByProjectedScreenRadius() {
        WorkingLight config = new WorkingLight(
                LightType.POINT, Color.WHITE, 4f, 0.4f, 120f, 0.2f, 0f, 0f, 0f);
        LightFrameContext frame = frame();
        ThrusterLightSource source = ThrusterLightSource.working();

        ScreenSpaceLightBuffer far = new ScreenSpaceLightBuffer(4);
        far.beginFrame(frame, 1.0f);
        far.beginSource(source);
        // 770 * 0.4 / 100 = 3.08 px < 4 px
        source.submitWorking(frame, far, new Vec3(0, 0, -100), new Vector3f(0, 0, -1), config, 1.0f, 1.0f);
        far.endFrame();
        assertEquals(0, far.count(), "远处极小投影喷口应被提前剔除");

        ScreenSpaceLightBuffer near = new ScreenSpaceLightBuffer(4);
        near.beginFrame(frame, 1.0f);
        near.beginSource(source);
        // 770 * 0.4 / 10 = 30.8 px >= 4 px
        source.submitWorking(frame, near, new Vec3(0, 0, -10), new Vector3f(0, 0, -1), config, 1.0f, 1.0f);
        near.endFrame();
        assertEquals(1, near.count(), "近处可见喷口应正常提交");
    }

    @Test
    void prioritiesOrderIgnitionAboveImpactAndWorkingAboveTracer() {
        assertTrue(ScreenSpaceLightPriority.MUZZLE_FLASH < ScreenSpaceLightPriority.THRUSTER_IGNITION);
        assertTrue(ScreenSpaceLightPriority.THRUSTER_IGNITION < ScreenSpaceLightPriority.IMPACT_LIGHT);
        assertTrue(ScreenSpaceLightPriority.IMPACT_LIGHT < ScreenSpaceLightPriority.THRUSTER_WORKING);
        assertTrue(ScreenSpaceLightPriority.THRUSTER_WORKING < ScreenSpaceLightPriority.PROJECTILE_TRACER);

        LightFrameContext frame = frame();
        ScreenSpaceLightBuffer buffer = new ScreenSpaceLightBuffer(2);
        WorkingLight working = new WorkingLight(
                LightType.POINT, Color.CYAN, 15f, 10f, 120f, 0.35f, 0f, 1f, 0.5f);
        IgnitionLight ignition = new IgnitionLight(
                LightType.POINT, Color.ORANGE, 40f, 12f, 120f, 0.2f, 0.4f, 0f, 1f, 1f);

        ThrusterLightSource workingSource = ThrusterLightSource.working();
        ThrusterLightSource ignitionSource = ThrusterLightSource.ignition();
        ScreenSpaceLightSource tracerStub = new ScreenSpaceLightSource() {
            public ResourceLocation id() { return ResourceLocation.parse("machine_max:test_tracer"); }
            public int priority() { return ScreenSpaceLightPriority.PROJECTILE_TRACER; }
            public void collect(LightFrameContext f, ScreenSpaceLightBuffer o) { }
        };

        buffer.beginFrame(frame, 1.0f);
        buffer.beginSource(tracerStub);
        ScreenSpaceLight tracer = new ScreenSpaceLight();
        tracer.setPoint(new Vector3f(0, 0, -10), 20f, new Vector3f(1, 1, 1), 10f,
                ScreenSpaceLight.OcclusionMode.NONE, 0f);
        buffer.submit(tracer);

        buffer.beginSource(workingSource);
        workingSource.submitWorking(frame, buffer, new Vec3(0, 0, -10), new Vector3f(0, 0, -1), working, 1.0f, 1.0f);

        buffer.beginSource(ignitionSource);
        ignitionSource.submitIgnition(frame, buffer, new Vec3(0, 0, -10), new Vector3f(0, 0, -1), ignition, 0.0f, 1.0f);
        buffer.endFrame();

        assertEquals(2, buffer.count(), "容量为 2 时应保留推进器点火与持续光，淘汰优先级更低的曳光");
        assertEquals(40f, buffer.colorIntensity()[3], 1e-5f, "槽位 0 应为更高优先级的推进器点火闪光");
        assertEquals(15f, buffer.colorIntensity()[7], 1e-5f, "槽位 1 应为推进器持续尾焰光");
    }
}
