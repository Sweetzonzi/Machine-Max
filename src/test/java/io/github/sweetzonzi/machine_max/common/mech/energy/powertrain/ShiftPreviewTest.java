package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring.Output;
import org.junit.jupiter.api.Test;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class ShiftPreviewTest {
    private static Key key(int i) { return new Key(new UUID(0, i), "root", "drive"); }

    @Test
    void rigidBranchesAgreeOrRejectAndCrossDriveKeepsBothSigns() {
        var p = new GearProjection(new int[][]{{2, 3}, {2, 3}, {}, {}},
                new double[][]{{4, 4}, {-2, 2}, {}, {}}, new int[]{2, 3});
        assertTrue(p.solve(new double[]{8, 12}));
        assertEquals(40, p.speed[0]);
        assertEquals(4, p.speed[1]);
        p.rigid[0] = true;
        assertFalse(p.solve(new double[]{8, 12}));
        assertTrue(p.solve(new double[]{8, 8}));
        assertEquals(32, p.speed[0]);
        p.gear[2] = 0;
        assertTrue(p.solve(new double[]{8, 12}));
        assertEquals(48, p.speed[0]);
        assertFalse(p.connected[1]);
    }

    @Test
    void twoSourcesWithSeparateBoxesAndOneSharedBoxReproduceProduction() {
        int[][] targets = {{2}, {3}, {4}, {4}, {5}, {6, 7}, {}, {}};
        double[][] ratios = {{1}, {1}, {1}, {1}, {1}, {2, -3}, {}, {}};
        var model = new GearProjection(targets, ratios, new int[]{6, 7});
        var kinds = new Kind[]{SOURCE, SOURCE, GEAR, GEAR, GEAR, DIFFERENTIAL, AXLE, AXLE};
        var random = new Random(606);
        for (int test = 0; test < 100; test++) {
            var parts = new ArrayList<Shaft>();
            for (int i = 0; i < kinds.length; i++) {
                var edges = new ArrayList<Output>();
                for (int j = 0; j < targets[i].length; j++)
                    edges.add(new Output("slot" + j, key(targets[i][j]), ratios[i][j], State.READY, List.of()));
                var shaft = new Shaft(key(i), kinds[i], edges);
                if (kinds[i] == GEAR)
                    model.gear[i] = shaft.ratio = random.nextDouble(.3, 6) * (random.nextBoolean() ? 1 : -1);
                parts.add(shaft);
            }
            var m = new Transmission(parts).reduced;
            double[] wheels = {random.nextDouble(-20, 20), random.nextDouble(-20, 20)};
            assertTrue(model.solve(wheels));
            for (int i = 0; i < 2; i++) {
                double sync = 0;
                for (int w = 0; w < 2; w++) {
                    double expected = -m.coefficient(i, w + 2) / m.coefficient(i, i);
                    assertEquals(expected, model.gains[i][w], 1e-10);
                    sync += expected * wheels[w];
                }
                assertEquals(sync, model.speed[i], 1e-9);
            }
        }
        model.gear[2] = 0;
        assertTrue(model.solve(new double[]{1, 2}));
        assertFalse(model.connected[0]);
        assertTrue(model.connected[1]);
        assertArrayEquals(new double[2], model.gains[0]);
        model.gear[4] = 0;
        assertTrue(model.solve(new double[]{1, 2}));
        assertFalse(model.connected[1]);
    }

    @Test
    void brokenOpenDiffIsNotSteeringReleaseAndOppositePathsCanCancel() {
        var p = new GearProjection(new int[][]{{1}, {2, 3}, {4}, {4}, {}},
                new double[][]{{1}, {1, 1}, {1}, {1}, {}}, new int[]{4});
        double[] wheel = {12};
        p.gear[2] = -2;
        p.gear[3] = 2;
        assertTrue(p.solve(wheel));
        assertTrue(p.connected[0]);
        assertEquals(0, p.gains[0][0]);
        p.gear[3] = 0;
        assertTrue(p.solve(wheel));
        assertFalse(p.connected[0]);
        p.released[1][1] = true;
        assertTrue(p.solve(wheel));
        assertTrue(p.connected[0]);
        assertEquals(-24, p.speed[0]);
        p.released[1][0] = true;
        assertTrue(p.solve(wheel));
        assertFalse(p.connected[0]);
    }

    @Test
    void cyclesRequireAnExitAndUniqueSolution() {
        var p = new GearProjection(new int[][]{{1}, {1, 2}, {}},
                new double[][]{{1}, {1, 1}, {}}, new int[]{2});
        assertTrue(p.solve(new double[]{17}));
        assertEquals(17, p.speed[0], 1e-10);
        p.ratios[1][0] = 2;
        assertFalse(p.solve(new double[]{17}));
        p.released[1][1] = true;
        assertTrue(p.solve(new double[]{17}));
        assertFalse(p.connected[0]);
    }

    @Test
    void rigidSourcesTransmitFullTorqueAndAccountForSynchronizationInBothDirections() {
        var score = new ShiftScore();
        score.addRigid(3, 100, 100, .2, 120, 1);
        score.addRigid(-2, 0, 0, .3, 100, 1);
        assertEquals(160, score.impulse, 1e-10);
        score.addRigid(-2, 0, -100, .3, -100, 1);
        assertEquals(300, score.impulse, 1e-10);
        assertEquals(0, score.heat);
        assertFalse(score.diverging);
    }

    @Test
    void slipHeatAndBackdriveAreSignedAndSpinDownCannotBuyShift() {
        var s = new ShiftScore();
        s.addSource(2, 160, 100, .2, 100, 160, 100, 160, .3);
        assertEquals(960, s.heat, 1e-8);
        assertEquals(60, s.impulse, 1e-8);
        assertFalse(s.diverging);
        s.reset();
        s.addSource(2, 160, 100, .2, 100, 80, 100, 80, .2);
        assertTrue(s.diverging);
        assertEquals(32, s.impulse, 1e-8);
        assertEquals(1120, s.heat, 1e-8);
        s.reset();
        s.addSource(2, 100, 160, .2, 100, 160, 100, 160, .02);
        assertEquals(-6.4, s.impulse, 1e-8);
        assertFalse(s.diverging);
    }

    /** 测试线程验证反拖需求只用于向更高的同步轴速接合，并满足转子角冲量关系。 */
    @Test
    void downshiftCanPickUpIdleWithoutPullingTheRotorBelowIdle() {
        double idle = 110, speed = 200, target = 320, inertia = .2, window = .25;
        assertEquals(0, ShiftScore.spinUp(idle, 0, idle, inertia, window));
        assertEquals(0, ShiftScore.spinUp(idle - 40, idle - 10, idle, inertia, window));
        assertEquals(0, ShiftScore.spinUp(speed, speed - 20, idle, inertia, window));
        assertEquals(0, ShiftScore.spinUp(speed, speed, idle, inertia, window));
        assertEquals(inertia * (target - idle),
                ShiftScore.spinUp(idle, target, idle, inertia, window) * window, 1e-10);
        double torque = ShiftScore.spinUp(speed, target, idle, inertia, window);
        assertEquals(inertia * (target - speed), torque * window, 1e-10);
        assertEquals(torque, ShiftScore.spinUp((speed + target) / 2, target, idle, inertia, window / 2), 1e-10);
        assertTrue(Double.isFinite(ShiftScore.spinUp(speed, target, idle, inertia, 0)));
    }

    @Test
    void redLineTapersInDriveDirectionButPreservesOpposingTorque() {
        assertEquals(1, ShiftScore.limitOpening(1, 960, 1000));
        assertEquals(.4, ShiftScore.limitOpening(.8, 985, 1000), 1e-12);
        assertEquals(-.4, ShiftScore.limitOpening(-.8, -985, 1000), 1e-12);
        assertEquals(0, ShiftScore.limitOpening(1, 1030, 1000));
        assertEquals(-.8, ShiftScore.limitOpening(-.8, 1030, 1000));
        assertEquals(.8, ShiftScore.limitOpening(.8, -1030, 1000));
        assertEquals(0, ShiftScore.limitOpening(Double.NaN, 0, 1000));
    }

    @Test
    void reverseCommandUsesNetPathSignExactlyOnce() {
        double[] forward = {2, 2}, reverse = {-2, -2}, wheel = {3, 3};
        assertEquals(-.75, ShiftScore.driveOpening(forward, wheel, -1, true, .75));
        assertEquals(.75, ShiftScore.driveOpening(reverse, wheel, -1, true, -.75));
        assertEquals(.75, ShiftScore.driveOpening(reverse, wheel, -1, false, .75));
        assertTrue(Double.isNaN(ShiftScore.driveOpening(forward, wheel, -1, false, .75)));
        assertTrue(Double.isNaN(ShiftScore.driveOpening(new double[]{1, -2}, wheel, 1, true, .75)));
        assertEquals(.75, ShiftScore.driveOpening(new double[]{1, -2}, new double[]{3, -3}, 1, true, .75));
        assertTrue(Double.isNaN(ShiftScore.driveOpening(new double[2], wheel, 1, true, .75)));
    }

    @Test
    void tradeRequiresConservativeGainBeyondBothErrorBands() {
        var held = new ShiftScore();
        held.impulse = 100;
        held.uncertainty = 4;
        var trial = new ShiftScore();
        trial.impulse = 112;
        trial.uncertainty = 3;
        assertFalse(trial.beats(held, 1));
        trial.impulse += .1;
        assertTrue(trial.beats(held, 1));
        assertFalse(trial.beats(held, 200));
    }
}
