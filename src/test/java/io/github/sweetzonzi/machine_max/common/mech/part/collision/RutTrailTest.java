package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.math.Vector3f;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RutTrailTest {
    /** 同一接缝上的两个支点各取本侧的快照。真正越界的坐标不能吸附回本节。 */
    @Test
    void supportAtSharedEdgeBelongsToTheContactSection() {
        for (int edge : new int[]{-12_000_000, 0, 4_508_848}) {
            var lower = new BlockPos(edge - 1, -59, edge - 1);
            var upper = new BlockPos(edge, -59, edge);
            assertEquals(lower, CollisionHandler.supportBlock(SectionPos.of(lower), edge, -58.001, edge));
            assertEquals(upper, CollisionHandler.supportBlock(SectionPos.of(upper), edge, -58.001, edge));
            assertEquals(upper, CollisionHandler.supportBlock(SectionPos.of(lower), edge + .001, -58.001, edge + .001));
        }
    }

    @Test
    void rearRollersCannotRestartThePatternAtAPavedBoundary() {
        assertTrue(RutTrail.behindFront(.02, .94, 0, -1, .4));
        assertTrue(RutTrail.behindFront(-.8, -.6, .8, .6, .4));
        assertFalse(RutTrail.behindFront(0, .94, 0, 1, .4));
        assertFalse(RutTrail.behindFront(.25, .94, 0, -1, .4));
        assertFalse(RutTrail.behindFront(0, 10, 0, -1, .4));
    }

    @Test
    void normalTrackPressureScalesWithTimeAndWidth() {
        for (int hz : new int[]{50, 100, 200}) {
            float dt = 1f / hz;
            assertFalse(RutTrail.loadedTrack(0, dt, .5f, true));
            assertFalse(RutTrail.loadedTrack(Double.NaN, dt, .5f, true));
            assertTrue(RutTrail.loadedTrack(900 * dt, dt, .5f, true));
            assertFalse(RutTrail.loadedTrack(900 * dt, dt, .5f, false));
            assertTrue(RutTrail.loadedTrack(2_000 * dt, dt, .5f, false));
            assertFalse(RutTrail.loadedTrack(2_000 * dt, dt, 1f, false));
        }
    }

    @Test
    void trackPressureAndSlipHaveIndependentTravelAndDepthRules() {
        var soft = new RutTrail(.5f, true);
        var firm = new RutTrail(.5f, true);
        soft.committed(20);
        for (int i = 0; i < 4; i++) assertEquals(0, soft.advanceTrack(.125, 0, 0, 0.0625, 0, true));
        assertTrue(soft.ready(21));
        soft.committed(21);
        assertFalse(soft.ready(22));
        assertEquals(2, soft.advanceTrack(0, 2200, 1.84, 0, 5, true));
        assertEquals(1, firm.advanceTrack(0, 2200, 1.84, 0, 5, false));
        for (int i = 0; i < 4; i++) {
            soft.advanceTrack(0, 25_000, 1.84, 0, 5, true);
            firm.advanceTrack(0, 25_000, 1.84, 0, 5, false);
        }
        assertEquals(4, soft.advanceTrack(0, 25_000, 1.84, 0, 5, true));
        assertEquals(2, firm.advanceTrack(0, 25_000, 1.84, 0, 5, false));
        assertEquals(0, soft.advanceTrack(.25, 0, 0, 0.125, .1f, true));
        assertEquals(0, new RutTrail(.5f, true).advanceTrack(0, 2200, 4, 0, 5, true));
    }

    /**
     * 横移时按承载带长度分摊新扫过的面积。两端反向移动时各贡献一侧的三角形。
     */
    @Test
    void lateralSlideAndPivotRefreshTheWholeBelt() {
        double w = .44, length = 4.68;
        double sweep = RutTrail.sweptArea(w, length, 0, .2, .2);
        assertEquals((length + RutTrail.FOOTPRINT) * .2, sweep, 1e-9);
        assertEquals(sweep * .5, RutTrail.sweptArea(w, length, 0, .2, -.2), 1e-9);
        assertEquals(w * .2, RutTrail.sweptArea(w, length, -.2, 0, 0), 1e-9);
        var soft = new RutTrail((float) w, true);
        var firm = new RutTrail((float) w, true);
        for (int i = 0; i < 6; i++) {
            soft.advanceTrack(.2, 2800, length, sweep, 20, true);
            firm.advanceTrack(.2, 2800, length, sweep, 20, false);
        }
        assertEquals(2, soft.advanceTrack(.2, 2800, length, sweep, 20, true));
        assertEquals(1, firm.advanceTrack(.2, 2800, length, sweep, 20, false));
        assertEquals(0, new RutTrail((float) w, true).advanceTrack(.2, 0, length, sweep, 20, true));
    }

    @Test
    void measuresSlidingNotRotationOrApproach() {
        var forward = new Vector3f(0, 0, -10);
        var rolling = new Vector3f(0, 0, 10);
        assertEquals(0, RutTrail.slipSpeed(forward.add(rolling), Vector3f.UNIT_Y));
        assertEquals(10, RutTrail.slipSpeed(forward, Vector3f.UNIT_Y));
        assertEquals(4, RutTrail.slipSpeed(new Vector3f(4, -30, 0), Vector3f.UNIT_Y));
        assertEquals(0, RutTrail.slipSpeed(new Vector3f(0, -30, 0), Vector3f.UNIT_Y));
        assertEquals(0, RutTrail.work(.7f, 0, 12));
        assertEquals(0, RutTrail.work(.7f, Float.POSITIVE_INFINITY, 12));
        assertEquals(0, RutTrail.work(0, 200, 12));
        assertEquals(0, RutTrail.work(.7f, 200, .8f));
        assertEquals(120, RutTrail.work(.5f, 20, 12));
    }

    @Test
    void briefLockupUsesWorkAndReleaseHasHysteresis() {
        var t = new RutTrail(.35f, true);
        assertEquals(0, t.advance(0, 2_000, 1.5f));
        assertEquals(0, t.advance(0, .1, 12));
        assertTrue(t.advance(.1, 200, 12) > 0);
        assertTrue(t.advance(.05, 100, 1.5f) > 0);
        assertEquals(0, t.advance(0, 100, .9f));
        assertEquals(0, t.advance(0, 100, 1.5f));
        assertEquals(0, t.advance(0, 1, 3));
    }

    @Test
    void stationarySpinDeepensLocallyButNeverDragsThePit() {
        RutTrail pit = new RutTrail(.35f, true);
        int first = pit.advance(0, 120, 6);
        assertEquals(1, first);
        assertEquals(2, pit.advance(0, 800, 6));
        assertEquals(3, pit.advance(0, 1500, 6));
        assertEquals(4, pit.advance(0, 5000, 6));
        assertEquals(4, pit.advance(0, 5000, 6));
        assertTrue(pit.advance(.3, 3000, 6) <= 2);
        assertTrue(new RutTrail(.15f, true).advance(0, 160, 6) > new RutTrail(.9f, true).advance(0, 160, 6));
    }

    @Test
    void sharedLoadLeavesOnlyAShallowScrape() {
        var steel = new RutTrail(.15f, false);
        double work = RutTrail.work(.49f, 3.4f, 7.5f);
        for (int i = 0; i < 25; i++) steel.advance(.075, work, 7.5f);
        assertEquals(1, steel.advance(.075, work, 7.5f));
        for (int i = 0; i < 5; i++) assertEquals(2, steel.advance(0, 5_000, 7.5f));
        assertEquals(2, new RutTrail(.35f, true).advance(0, 10_000, 9));
    }

    @Test
    void physicalSubstepsPreserveImpulseAndWorkDensity() {
        for (int speed : new int[]{0, 5, 25}) {
            var coarse = new RutTrail(.35f, true);
            var fine = new RutTrail(.35f, true);
            for (int i = 0; i < 30; i++) {
                int depth = coarse.advance(speed / 60.0, RutTrail.work(.5f, 24, 8), 8);
                fine.advance(speed / 120.0, RutTrail.work(.5f, 12, 8), 8);
                assertEquals(depth, fine.advance(speed / 120.0, RutTrail.work(.5f, 12, 8), 8));
            }
        }
    }

    @Test
    void timeOrTravelFlushesAndTurnsRemainSeparate() {
        RutTrail trail = new RutTrail(.35f, true);
        assertTrue(trail.ready(0));
        trail.committed(0);
        trail.advance(.1, 100, 10);
        assertFalse(trail.ready(3));
        assertTrue(trail.ready(4));
        trail.committed(4);
        trail.advance(.51, 200, 15);
        assertTrue(trail.ready(5));
        assertTrue(RutTrail.canMerge(0, 0, 1, 0, 2, 0));
        assertFalse(RutTrail.canMerge(0, 0, 1, 0, 1, 1));
        assertFalse(RutTrail.canMerge(0, 0, 1, 0, 0, 0));
        assertFalse(RutTrail.canMerge(0, 0, 1, 0, 9, 0));
    }
}
