package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import io.github.sweetzonzi.machine_max.client.render.gui.hud.SubsystemDurabilityColors;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Entry;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Feedback;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 不依赖游戏世界、GPU 或客户端单例的时间线测试。 */
class ReplaySceneTest {
    /** 首击前固定，间隙保持末次样本，炮塔越过 ±180° 时沿短弧通过。 */
    @Test
    void frozenLeadInAndShortestArc() {
        var track = new ReplayTrack();
        var input = new Vector3f(4, 0, 0);
        var angle = new Quaternionf().rotationY((float) Math.toRadians(179));
        track.put(10, input, angle);
        track.put(12, input.set(8, 0, 0), angle.rotationY((float) Math.toRadians(-179)));
        track.sample(7);
        assertEquals(4f, track.position.x);
        track.sample(11.5f);
        assertEquals(6f, track.position.x);
        assertEquals(-1f, track.rotation.transform(new Vector3f(0, 0, 1)).z, .0001);
        track.sample(50);
        assertEquals(8f, track.position.x);
    }

    /** 连射期间反复覆盖已播数据，读端每次都取得相邻两帧。 */
    @Test
    void burstReusesPoseStorageWithoutResettingPlayback() {
        var scene = new ReplayScene(Vec3.ZERO, 0);
        var track = new ReplayTrack();
        assertEquals(-3f, scene.cursor(0));
        assertEquals(0f, scene.cursor(3));
        for (int tick = 0; tick < 4000; ++tick) {
            track.put(tick, new Vector3f(tick, 1, 5), new Quaternionf());
            if (tick % 4 == 0) scene.last = tick;
            float time = scene.cursor(tick + .5f);
            track.sample(time);
            assertEquals(Math.max(0, time), track.position.x, .001);
            assertTrue(tick - time <= 9);
        }
    }

    /** 同一波前可越过相邻车距，独立目标分景，录制与播放尾帧分别结束。 */
    @Test
    void sharedBlastAndTail() {
        var scene = new ReplayScene(Vec3.ZERO, 50);
        var wave = new ReplayScene.Wave(49, Vec3.ZERO, 3, 40, false);
        scene.waves.add(wave);
        UUID other = UUID.randomUUID();
        var point = new Vec3(20, 0, 0);
        assertTrue(scene.accepts(other, point, 0, wave, 56));
        assertFalse(scene.accepts(other, point, 0, null, 56));
        assertFalse(scene.accepts(other, point, 0, wave, 81));
        assertFalse(scene.advance(null, 88));
        assertTrue(scene.advance(null, 89));
    }

    /** 同段多车各按命中时刻展开，正常播放与半速播放的过渡都占两个实际 tick。 */
    @Test
    void exposureTracksPlaybackPerVehicle() {
        var scene = new ReplayScene(Vec3.ZERO, 30);
        assertEquals(0f, scene.exposure(scene.cursor(32.9f), 30));
        assertEquals(0f, scene.exposure(scene.cursor(33), 30));
        assertEquals(.5f, scene.exposure(scene.cursor(34), 30));
        assertEquals(1f, scene.exposure(scene.cursor(35), 30));
        assertEquals(0f, scene.exposure(scene.cursor(35), 39));
        assertEquals(1f, scene.exposure(scene.cursor(49), 30));
        assertEquals(.5f, scene.exposure(scene.cursor(49), 39));
        assertEquals(1f, scene.exposure(scene.cursor(50), 39));
        assertEquals(0f, scene.exposure(scene.cursor(50), Integer.MAX_VALUE));
    }

    /** 跳弹、履带截获、普通损伤和服务器仅外观都保留实心外壳，爆炸只在实际损坏模块时例外。 */
    @Test
    void penetrationOrBlastDamageRequiredForInterior() {
        var contact = new Entry("plate", 1, 0, 0, 0, 1, 0, false, false, 0, 0, Feedback.DAMAGED, false, false);
        var through = new Entry("plate", 1, 0, 0, 0, 30, 0, true, false, 0, 0, Feedback.CONTACT, false, false);
        var track = new Entry("wheel", 1, 0, 0, 0, 30, 0, true, true, 7, 0, Feedback.CONTACT, false, false);
        var bounce = new Entry("plate", 1, 0, 0, 0, 1, 0, false, false, 7, 0, Feedback.CONTACT, false, true);
        var exterior = new Entry("plate", 1, 0, 0, 0, 30, 0, true, false, 7, 0, Feedback.EXTERIOR, false, false);
        assertFalse(ReplayTarget.reveals(contact, true));
        assertTrue(ReplayTarget.reveals(through, false));
        assertFalse(ReplayTarget.reveals(track, true));
        assertFalse(ReplayTarget.reveals(bounce, false));
        assertFalse(ReplayTarget.reveals(exterior, true));
        for (Feedback feedback : Feedback.values()) {
            var blast = new Entry("engine", 1, 0, 0, 0, 1, 0, false, false, 0, 0, feedback, true, false);
            assertFalse(ReplayTarget.reveals(blast, false));
            assertEquals(feedback == Feedback.DAMAGED || feedback == Feedback.DISABLED, ReplayTarget.reveals(blast, true));
        }
    }

    /** 近战视线、未击穿法线和爆炸均不生成来弹。外部弹丸的真实速度可以回推。 */
    @Test
    void approachRequiresProjectileVelocity() {
        assertEquals(Vec3.ZERO, ReplayScene.Hit.approach(new Entry("box", 1, 0, 0, .6f, .8f, 0, true, false, 0, 0)));
        assertEquals(Vec3.ZERO, ReplayScene.Hit.approach(new Entry("box", 1, 0, 0, 0, 1, 0, false, false, 10, 0)));
        assertEquals(Vec3.ZERO, ReplayScene.Hit.approach(new Entry("box", 1, 0, 0, 30, 0, 0, true, false, 0, 0,
                Feedback.CONTACT, true, false)));
        assertEquals(new Vec3(1, 0, 0), ReplayScene.Hit.approach(new Entry("box", 1, 0, 0, 30, 0, 0, true, false, 0, 0)));
    }

    /** 健康、不同程度损伤和失效各用其所在帧的颜色，对齐载具状态图的色带。 */
    @Test
    void damageColorFollowsPlaybackWithoutLeakingFutureDamage() {
        var track = new ReplayDamage("engine");
        track.damaged = 20;
        track.sample(20, 75, 100);
        track.sample(22, 25, 100);
        track.disabled = 23;
        assertEquals(ReplayDamage.HEALTHY, track.color(19.99f));
        assertEquals(SubsystemDurabilityColors.withAlpha(SubsystemDurabilityColors.colorFor(75, 100), 0xe6),
                track.color(21.99f));
        assertEquals(SubsystemDurabilityColors.withAlpha(SubsystemDurabilityColors.colorFor(25, 100), 0xe6),
                track.color(22.75f));
        assertEquals(ReplayDamage.DESTROYED, track.color(23));
        assertEquals(ReplayDamage.DESTROYED, track.color(28));
    }
}
