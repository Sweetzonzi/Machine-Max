package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import io.github.sweetzonzi.machine_max.client.render.gui.XrayOutline;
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
    /**
     * 座椅和身体各转 90°，检查非等比缩放沿座椅轴生效，且与实体自身倍率相乘。
     * 两倍大的实体，其 0.5 方块高的枢轴位于模型脚点上方 0.25 个模型单位。
     */
    @Test
    void passengerScaleUsesSeatAxesAndKeepsRenderPivot() {
        var pivot = new Vec3(3, 2, -4);
        var seat = new Quaternionf().rotationY((float) Math.PI / 2);
        var pose = ReplayCrewModel.modelPose(pivot, seat, new Vec3(.5, .75, 1.25), 90, 2).last().pose();
        var center = new Vector3f(0, 1.501f - .25f, 0);
        assertTrue(pose.transformPosition(center).equals(pivot.toVector3f(), 1e-5f));
        assertTrue(pose.transformDirection(new Vector3f(1, 0, 0)).equals(new Vector3f(2.5f, 0, 0), 1e-5f));
        assertTrue(pose.transformDirection(new Vector3f(0, 1, 0)).equals(new Vector3f(0, -1.5f, 0), 1e-5f));
        assertTrue(pose.transformDirection(new Vector3f(0, 0, 1)).equals(new Vector3f(0, 0, -1), 1e-5f));
    }

    /** 同一乘员的伤情由游标推进，同帧多次结算只保留击杀。 */
    @Test
    void crewDoesNotPreviewKills() {
        var member = new ReplayCrew(new ReplayTrack(), 0, 1, 8, null, "driver", "player");
        assertFalse(member.hasResult());
        member.strike(10, false);
        member.strike(12, false);
        member.strike(12, true);
        member.strike(12, false);
        assertTrue(member.hasResult());
        member.sample(9);
        assertTrue(member.tick() > 9);
        member.sample(11.99f);
        assertEquals(10, member.tick());
        assertEquals(ReplayLabels.Kind.HIT, member.kind());
        member.sample(12);
        assertEquals(12, member.tick());
        assertEquals(ReplayLabels.Kind.KILL, member.kind());
        member.sample(40);
        assertEquals(ReplayLabels.Kind.KILL, member.kind());
    }

    /** 连射间换座、换人都按战果时刻交接，其他刚体上相同序号的座位不受影响。 */
    @Test
    void seatChangesRetireOnlyThePreviousOccupant() {
        var turret = new ReplayTrack();
        var driver = new ReplayCrew(turret, 0, 1, 8, null, "driver", "player");
        assertTrue(driver.match(turret, 0, 1, 10));
        assertFalse(driver.match(new ReplayTrack(), 0, 2, 11));
        assertFalse(driver.match(turret, 1, 1, 12));
        assertTrue(driver.visible(11.99f));
        assertFalse(driver.visible(12));
        assertFalse(driver.match(turret, 0, 1, 14));
        var gunner = new ReplayCrew(turret, 1, 1, 12, null, "gunner", "player");
        assertFalse(gunner.visible(11));
        assertTrue(gunner.visible(12));
        assertFalse(gunner.match(turret, 1, 2, 15));
        assertFalse(gunner.visible(15));
    }

    /** 首击前固定，间隙保持末次样本，炮塔越过 ±180° 时沿短弧通过。 */
    @Test
    void frozenLeadInAndShortestArc() {
        var track = new ReplayTrack();
        var input = new Vector3f(4, 0, 0);
        var angle = new Quaternionf().rotationY((float) Math.toRadians(179));
        track.put(10, input, angle, 200);
        track.put(12, input.set(8, 0, 0), angle.rotationY((float) Math.toRadians(-179)), 0);
        track.sample(7);
        assertEquals(4f, track.position.x);
        assertEquals(255, track.healthByte);
        track.sample(11.5f);
        assertEquals(6f, track.position.x);
        assertEquals(200, track.healthByte);
        assertEquals(-1f, track.rotation.transform(new Vector3f(0, 0, 1)).z, .0001);
        track.sample(50);
        assertEquals(8f, track.position.x);
        assertEquals(0, track.healthByte);
    }

    /** 共享轮廓使用红绿两通道区分目标，蓝通道独立表示子零件耐久或乘员固定色。 */
    @Test
    void outlineIdsAndHealthOccupySeparateChannels() {
        assertEquals(0xff3412ff, XrayOutline.idColor(0x1234, 255));
        assertEquals(0xff341200, XrayOutline.idColor(0x1234, 0));
        assertEquals(0xff000180, XrayOutline.idColor(256, 128));
        assertNotEquals(XrayOutline.idColor(1, 255), XrayOutline.idColor(257, 255));
    }

    /** 连射期间反复覆盖已播数据，读端每次都取得相邻两帧。 */
    @Test
    void burstReusesPoseStorageWithoutResettingPlayback() {
        var scene = new ReplayScene(Vec3.ZERO, 0);
        var track = new ReplayTrack();
        assertEquals(-3f, scene.cursor(0));
        assertEquals(0f, scene.cursor(3));
        for (int tick = 0; tick < 4000; ++tick) {
            track.put(tick, new Vector3f(tick, 1, 5), new Quaternionf(), tick & 255);
            if (tick % 4 == 0) scene.last = tick;
            float time = scene.cursor(tick + .5f);
            track.sample(time);
            assertEquals(Math.max(0, time), track.position.x, .001);
            assertEquals(time < 0 ? 255 : (int) time & 255, track.healthByte);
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
        var contact = new Entry(1, new Vec3(1, 0, 0), new Vec3(0, 1, 0),
                false, false, 0, 0, Feedback.DAMAGED, false, false, null);
        var through = new Entry(1, new Vec3(1, 0, 0), new Vec3(0, 30, 0),
                true, false, 0, 0, Feedback.CONTACT, false, false, null);
        var track = new Entry(9, new Vec3(1, 0, 0), new Vec3(0, 30, 0),
                true, true, 7, 0, Feedback.CONTACT, false, false, null);
        var bounce = new Entry(1, new Vec3(1, 0, 0), new Vec3(0, 1, 0),
                false, false, 7, 0, Feedback.CONTACT, false, true, null);
        var exterior = new Entry(1, new Vec3(1, 0, 0), new Vec3(0, 30, 0),
                true, false, 7, 0, Feedback.EXTERIOR, false, false, null);
        assertFalse(ReplayTarget.reveals(contact, true));
        assertTrue(ReplayTarget.reveals(through, false));
        assertFalse(ReplayTarget.reveals(track, true));
        assertFalse(ReplayTarget.reveals(bounce, false));
        assertFalse(ReplayTarget.reveals(exterior, true));
        for (Feedback feedback : Feedback.values()) {
            var blast = new Entry(2, new Vec3(1, 0, 0), new Vec3(0, 1, 0),
                false, false, 0, 0, feedback, true, false, null);
            assertFalse(ReplayTarget.reveals(blast, false));
            assertEquals(feedback == Feedback.DAMAGED || feedback == Feedback.DISABLED, ReplayTarget.reveals(blast, true));
        }
    }

    /** 近战视线、未击穿法线和爆炸均不生成来弹。外部弹丸的真实速度可以回推。 */
    @Test
    void approachRequiresProjectileVelocity() {
        assertEquals(Vec3.ZERO, ReplayScene.Hit.approach(new Entry(8, new Vec3(1, 0, 0), new Vec3(.6f, .8f, 0),
                true, false, 0, 0, Feedback.NONE, false, false, null)));
        assertEquals(Vec3.ZERO, ReplayScene.Hit.approach(new Entry(8, new Vec3(1, 0, 0), new Vec3(0, 1, 0),
                false, false, 10, 0, Feedback.NONE, false, false, null)));
        assertEquals(Vec3.ZERO, ReplayScene.Hit.approach(new Entry(8, new Vec3(1, 0, 0), new Vec3(30, 0, 0),
                true, false, 0, 0, Feedback.CONTACT, true, false, null)));
        assertEquals(new Vec3(1, 0, 0), ReplayScene.Hit.approach(new Entry(8, new Vec3(1, 0, 0), new Vec3(30, 0, 0),
                true, false, 0, 0, Feedback.NONE, false, false, null)));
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
