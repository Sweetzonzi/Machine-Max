package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.client.render.beam.ClientBeamManager;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamPreset;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BeamLightSourceTest {

    @Test
    void beamLightSourceSubmitsLineAndOptionalImpactPoint() {
        ScreenSpaceLightBuffer buffer = new ScreenSpaceLightBuffer(4);
        BeamLightSource source = new BeamLightSource();
        LightFrameContext frame = new LightFrameContext();
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 1000f);
        frame.update(null, Vec3.ZERO, new Matrix4f(), projection, 1920, 1080, 770f, 128f, 0.5f);

        buffer.beginFrame(frame, 1.0f);
        buffer.beginSource(source);
        source.submitBeam(
                frame,
                buffer,
                BeamPreset.PULSE,
                new Vec3(-2.0, 0.0, -10.0),
                new Vec3(6.0, 4.0, -10.0),
                true,
                1.0f
        );
        buffer.endFrame();

        assertEquals(2, buffer.count(), "应提交 1 条线光 + 1 盏落点点光");
        assertEquals(0f, buffer.aux()[2], 1e-6f, "线光不产生点状光晕");
        assertEquals(0f, buffer.screen()[2], 1e-6f, "线光不产生点状星芒");

        float[] view = buffer.view();
        // 先提交的线光位于槽位 0
        assertEquals(2f, view[0], 1e-5f, "线光中点 x");
        assertEquals(2f, view[1], 1e-5f, "线光中点 y");
        assertEquals(-10f, view[2], 1e-5f, "线光中点 z");
        assertEquals(4f, view[4], 1e-5f, "半段向量 x");
        assertEquals(2f, view[5], 1e-5f, "半段向量 y");
        assertEquals(0f, view[6], 1e-5f, "半段向量 z");
        assertEquals(2f, view[7], 1e-5f, "槽位 0 形状位应为 LINE(2)");

        // 槽位 1 为落点点光
        assertEquals(6f, view[8], 1e-5f, "落点点光 x");
        assertEquals(4f, view[9], 1e-5f, "落点点光 y");
        assertEquals(-10f, view[10], 1e-5f, "落点点光 z");
        assertEquals(0f, view[15], 1e-5f, "槽位 1 形状位应为 POINT(0)");
    }

    @Test
    void beamLightSourceWithoutImpactSubmitsOnlyLine() {
        ScreenSpaceLightBuffer buffer = new ScreenSpaceLightBuffer(4);
        BeamLightSource source = new BeamLightSource();
        LightFrameContext frame = new LightFrameContext();
        Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 1000f);
        frame.update(null, Vec3.ZERO, new Matrix4f(), projection, 1920, 1080, 770f, 128f, 0.5f);

        buffer.beginFrame(frame, 1.0f);
        buffer.beginSource(source);
        source.submitBeam(
                frame,
                buffer,
                BeamPreset.CONTINUOUS,
                new Vec3(0.0, 0.0, -5.0),
                new Vec3(0.0, 0.0, -25.0),
                false,
                0.8f
        );
        buffer.endFrame();

        assertEquals(1, buffer.count());
        assertEquals(2f, buffer.view()[7], 1e-5f);
        assertEquals(0f, buffer.aux()[2], 1e-6f);
        assertEquals(0f, buffer.screen()[2], 1e-6f);
    }

    @Test
    void activeBeamInterpolatesBothEndpointsIndependently() {
        Vec3 s0 = new Vec3(0.0, 1.0, 0.0);
        Vec3 e0 = new Vec3(10.0, 1.0, 0.0);
        Vec3 up = new Vec3(0.0, 1.0, 0.0);

        ClientBeamManager.ActiveBeam beam = new ClientBeamManager.ActiveBeam(
                42, BeamPreset.CONTINUOUS, s0, e0, up, true, 10.0, 10L
        );
        // 首帧前后端点一致，不产生拖线
        assertEquals(s0, beam.sampleStart(0.0f));
        assertEquals(e0, beam.sampleEnd(0.0f));
        assertEquals(s0, beam.sampleStart(0.5f));
        assertEquals(e0, beam.sampleEnd(0.5f));

        // 下一 tick：起点不动，终点上移 4m
        Vec3 e1 = new Vec3(10.0, 5.0, 0.0);
        beam.refresh(s0, e1, up, true, 11.0, 11L);
        assertEquals(s0, beam.sampleStart(0.0f));
        assertEquals(e0, beam.sampleEnd(0.0f));
        assertEquals(s0, beam.sampleStart(1.0f));
        assertEquals(e1, beam.sampleEnd(1.0f));
        assertEquals(s0, beam.sampleStart(0.5f), "静止端不得随移动端漂移");
        assertEquals(new Vec3(10.0, 3.0, 0.0), beam.sampleEnd(0.5f));

        // 同 tick 重复刷新不得覆盖 prev
        Vec3 e2 = new Vec3(10.0, 9.0, 0.0);
        beam.refresh(s0, e2, up, true, 11.5, 11L);
        assertEquals(e0, beam.sampleEnd(0.0f));
        assertEquals(e2, beam.sampleEnd(1.0f));
    }

    @Test
    void activeBeamTracksScatterStateAndNormal() {
        Vec3 s0 = new Vec3(0.0, 1.0, 0.0);
        Vec3 e0 = new Vec3(10.0, 1.0, 0.0);
        Vec3 up = new Vec3(0.0, 1.0, 0.0);
        Vec3 n1 = new Vec3(-1.0, 0.0, 0.0);
        Vec3 n2 = new Vec3(0.0, 1.0, 0.0);

        ClientBeamManager.ActiveBeam beam = new ClientBeamManager.ActiveBeam(
                7, BeamPreset.CONTINUOUS, s0, e0, up, true, true, n1, 5.0, 5L
        );
        assertTrue(beam.isScattered());
        assertEquals(n1, beam.impactNormal());

        beam.refresh(s0, e0, up, true, false, Vec3.ZERO, 6.0, 6L);
        assertFalse(beam.isScattered());
        assertEquals(Vec3.ZERO, beam.impactNormal());

        beam.refresh(s0, e0, up, true, true, n2, 7.0, 7L);
        assertTrue(beam.isScattered());
        assertEquals(n2, beam.impactNormal());
    }
}
