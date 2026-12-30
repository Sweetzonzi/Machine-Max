package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import io.github.sweetzonzi.machine_max.common.mech.energy.IEnergyStorage;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterCodecTest.model;
import static org.junit.jupiter.api.Assertions.*;

/** 时间以秒计，积分与瞬时推力分别断言。物理装配和网络生命周期另由 GameTest 覆盖。 */
class ThrusterCycleTest {
    private static final String MIXED = """
            "max_thrust":1000,"response_time":0.1,"max_power":2000,
            "ignition":{"impulse":600,"energy":1200,
                        "stages":[{"thrust":1600,"duration":0.1},{"thrust":800,"duration":0.1}]}
            """;
    private static ThrusterSubsystemStaticAttr mixed;

    @BeforeAll
    static void register() {
        ThrusterCodecTest.registerBus();
        mixed = model(MIXED);
    }

    private static final class Cell implements IEnergyStorage {
        float charge;

        Cell(float charge) { this.charge = charge; }
        public float getStoredEnergy() { return charge; }
        public float getMaxStoredEnergy() { return 5000; }
        public float getMaxChargeRate() { return 0; }
        public float getMaxDischargeRate() { return 2000; }
        public void onEnergyStored(float delta) { charge += delta; }
        public float getPowerDemand() { return 0; }
        public void onPowerSupplied(float watts) {}
        public float getProductionCapacity() { return 0; }
        public void onPowerProduced(float watts) {}
    }

    @Test
    void continuousSupplyAndLimitsGiveExpectedVelocityIncrements() {
        var cycle = new ThrusterCycle(model("'max_thrust':1000,'max_power':2000"));
        for (float target : new float[]{1, .8f, 0}) {
            for (float q : new float[]{1, .5f, 0}) {
                cycle.begin(.2);
                assertFalse(cycle.tryIgnite(null));
                assertEquals(1000, cycle.availableThrust());
                float demand = cycle.requestPower(target);
                assertEquals(2000 * target, demand, 1e-4);
                assertEquals(2 * q * target, cycle.commit(demand * q) / 100, 1e-6);
                assertEquals(1000 * target * q, cycle.thrust(), 1e-4);
                assertEquals(0, cycle.sequence());
                cycle.end();
            }
        }
    }

    @Test
    void ignitionCrossesSegmentsThenResumesFromSavedProgressWithoutSecondPayment() {
        var grid = new EnergyGrid();
        var cell = new Cell(1200);
        grid.registerConsumer(cell);
        var cycle = new ThrusterCycle(mixed);
        cycle.begin(.15);
        assertTrue(cycle.tryIgnite(grid));
        assertFalse(cycle.tryIgnite(grid));
        assertEquals(0, cell.charge);
        assertEquals(800, cycle.knownImpulse(), 1e-9);
        assertEquals(800, cycle.knownImpulse(), 1e-9);
        assertEquals(0, cycle.availableThrust());
        assertEquals(0, cycle.requestPower(1));
        assertEquals(800, cycle.commit(0), 1e-9);
        assertEquals(800, cycle.thrust());
        assertEquals(1, cycle.stage());
        assertEquals(0, cycle.opening());
        cycle.end();
        var tag = cycle.save();
        assertEquals(.05, tag.getDouble("remaining"), 1e-12);
        var restored = new ThrusterCycle(mixed);
        assertTrue(restored.load(tag));
        restored.begin(.05);
        assertFalse(restored.tryIgnite(grid));
        assertEquals(40, restored.knownImpulse(), 1e-9);
        assertEquals(0, restored.requestPower(0));
        assertEquals(40, restored.commit(0), 1e-9);
        assertEquals(0, restored.thrust());
        assertEquals(-1, restored.stage());
        assertEquals(1, restored.sequence());
        assertEquals(0, cell.charge);
        restored.end();
        restored.begin(.02);
        assertFalse(restored.tryIgnite(grid));
        assertEquals(0, restored.knownImpulse());
    }

    @Test
    void finalSegmentSharesTheStepWithARampAndOnlyTheRampDrawsPower() {
        var grid = new EnergyGrid();
        grid.registerConsumer(new Cell(1200));
        var cycle = new ThrusterCycle(mixed);
        cycle.begin(.15);
        assertTrue(cycle.tryIgnite(grid));
        cycle.requestPower(0);
        assertEquals(800, cycle.commit(0), 1e-9);
        cycle.end();
        cycle.begin(.10);
        assertEquals(40, cycle.knownImpulse(), 1e-9);
        assertEquals(500, cycle.availableThrust(), 1e-4);
        float demand = cycle.requestPower(1);
        assertEquals(25, demand * .10, 1e-5);
        assertEquals(52.5, cycle.commit(demand), 1e-9);
        assertEquals(500, cycle.thrust(), 1e-4);
        cycle.end();
        cycle.begin(.10);
        assertEquals(25, cycle.requestPower(0) * .1, 1e-5);
        assertEquals(12.5, cycle.commit(250), 1e-9);
        assertEquals(0, cycle.thrust());
    }

    @Test
    void oneShotAndSustainedChannelShareOneStepWithoutRepeatedStarts() {
        var cycle = new ThrusterCycle(model("'max_thrust':1000,'ignition':{'impulse':600}"));
        for (int i = 1; i <= 2; i++) {
            cycle.begin(.02);
            assertTrue(cycle.tryIgnite(null));
            assertFalse(cycle.tryIgnite(null));
            assertEquals(600, cycle.knownImpulse());
            assertEquals(1000, cycle.availableThrust());
            assertEquals(0, cycle.requestPower(.5f));
            assertEquals(610, cycle.commit(0));
            assertEquals(i, cycle.sequence());
            assertEquals(500, cycle.thrust());
            assertEquals(-1, cycle.stage());
            cycle.end();
        }
    }

    @Test
    void prepaidCurveIsInvariantUnderStepSubdivisionAndHasNoSustainedOutputAfterEnd() {
        for (int n : new int[]{1, 2, 3, 5, 7, 20, 25, 40, 60, 120, 240, 2400, 20000}) {
            var grid = new EnergyGrid();
            grid.registerConsumer(new Cell(1200));
            var cycle = new ThrusterCycle(mixed);
            double total = 0;
            for (int i = 0; i < n; i++) {
                cycle.begin(.2 / n);
                if (i == 0) assertTrue(cycle.tryIgnite(grid));
                assertEquals(0, cycle.requestPower(0));
                total += cycle.commit(0);
                cycle.end();
            }
            assertEquals(840, total, 1e-8, "steps=" + n);
            assertEquals(-1, cycle.stage(), "steps=" + n);
            assertEquals(0, cycle.thrust());
        }
    }

    @Test
    void floatPhysicsIntervalEndsBothStagesOnTheirExactTicks() {
        var grid = new EnergyGrid();
        grid.registerConsumer(new Cell(2400));
        var cycle = new ThrusterCycle(mixed);
        double impulse = 0;
        for (int i = 1; i <= 20; i++) {
            cycle.begin(1f / 100);
            if (i == 1) assertTrue(cycle.tryIgnite(grid));
            impulse += cycle.commit(0);
            if (i == 10) assertEquals(800, cycle.thrust());
            cycle.end();
        }
        assertEquals(840, impulse, 1e-8);
        assertEquals(-1, cycle.stage());
        cycle.begin(1f / 100);
        assertTrue(cycle.tryIgnite(grid));
        cycle.end();
    }

    @Test
    void rejectionRefundsOriginalCellsAndPreservesCommittedState() {
        var grid = new EnergyGrid();
        var a = new Cell(500);
        var b = new Cell(700);
        grid.registerConsumer(a);
        grid.registerConsumer(b);
        var cycle = new ThrusterCycle(mixed);
        cycle.begin(.02);
        assertTrue(cycle.tryIgnite(grid));
        assertEquals(0, cycle.save().getLong("sequence"));
        assertEquals(632, cycle.impulse(0));
        grid.unregisterConsumer(a);
        cycle.reject();
        cycle.end();
        assertEquals(500, a.charge);
        assertEquals(700, b.charge);
        assertEquals(-1, cycle.stage());
        assertEquals(0, cycle.sequence());
        grid.registerConsumer(a);
        cycle.begin(.02);
        assertTrue(cycle.tryIgnite(grid));
        cycle.commit(0);
        cycle.end();
        var paid = cycle.save();
        cycle.begin(.02);
        assertEquals(32, cycle.impulse(0));
        cycle.reject();
        cycle.end();
        assertEquals(paid, cycle.save());
        cycle.begin(.02);
        assertEquals(32, cycle.commit(0));
        cycle.end();
        assertEquals(0, a.charge + b.charge);
    }

    @Test
    void competitionHasAStableWinnerAndInvalidSavesAreIdle() {
        for (int i = 0; i < 32; i++) {
            var grid = new EnergyGrid();
            var cell = new Cell(i % 2 == 0 ? 1200 : 1199);
            grid.registerConsumer(cell);
            var left = new ThrusterCycle(mixed);
            var right = new ThrusterCycle(mixed);
            left.begin(.02);
            right.begin(.02);
            assertEquals(i % 2 == 0, left.tryIgnite(grid));
            assertFalse(right.tryIgnite(grid));
            assertEquals(i % 2 == 0 ? 0 : 1199, cell.charge);
            assertEquals(0, right.sequence());
            assertEquals(0, right.knownImpulse());
            left.stop();
            left.begin(.02);
            assertEquals(0, left.knownImpulse());
            assertEquals(0, left.opening());
        }
        var cycle = new ThrusterCycle(mixed);
        assertTrue(cycle.load(null));
        var tag = cycle.save();
        tag.putLong("sequence", 11);
        tag.putInt("stage", 2);
        tag.putDouble("remaining", .05);
        assertFalse(cycle.load(tag));
        assertEquals(-1, cycle.stage());
        assertEquals(11, cycle.sequence());
        tag.putInt("stage", 0);
        tag.putDouble("remaining", .2);
        assertFalse(cycle.load(tag));
        tag.putDouble("remaining", Double.NaN);
        assertFalse(cycle.load(tag));
        tag.putDouble("remaining", .01);
        tag.putDouble("opening", 2);
        assertFalse(cycle.load(tag));
        assertEquals(0, cycle.opening());
        assertEquals(-1, cycle.stage());
    }

    @Test
    void pureStagesAndPureImpulseHaveSeparateInstantaneousSamples() {
        var stage = model("'ignition':{'stages':[{'thrust':3000,'duration':0.25}]}");
        assertEquals(.5f, stage.load(1500));
        var a = new ThrusterCycle(stage);
        a.begin(.25);
        assertTrue(a.tryIgnite(null));
        assertEquals(750, a.knownImpulse());
        assertEquals(0, a.requestPower(1));
        assertEquals(750, a.commit(0));
        assertEquals(0, a.thrust());
        var pulse = model("'ignition':{'impulse':25}");
        var b = new ThrusterCycle(pulse);
        b.begin(.1);
        assertTrue(b.tryIgnite(null));
        assertEquals(25, b.commit(0));
        assertEquals(0, b.thrust());
        assertEquals(0, pulse.load(0));
        b.end();
        assertFalse(b.tryIgnite(null));
    }

    /** 物理步中撤销连续许可时没有收油尾推，已付燃烧按时间交付，恢复许可后从零升推。 */
    @Test
    void cutoffResetsTheRampWithoutCancellingPaidBurn() {
        var grid = new EnergyGrid();
        grid.registerConsumer(new Cell(1200));
        var cycle = new ThrusterCycle(mixed);
        cycle.begin(.15);
        cycle.commit(cycle.requestPower(1));
        assertEquals(1, cycle.opening());
        cycle.end();

        cycle.begin(.15);
        assertTrue(cycle.tryIgnite(grid));
        cycle.cutThrottle();
        assertEquals(800, cycle.commit(0), 1e-9);
        assertEquals(0, cycle.opening());
        assertEquals(800, cycle.thrust());
        cycle.end();

        cycle.begin(.1);
        cycle.cutThrottle();
        assertEquals(40, cycle.commit(0), 1e-9);
        assertEquals(0, cycle.thrust());
        cycle.end();

        cycle.begin(.05);
        assertEquals(12.5, cycle.commit(cycle.requestPower(1)), 1e-5);
        cycle.end();
        cycle.begin(.01);
        cycle.cutThrottle();
        assertEquals(0, cycle.commit(0));
        assertEquals(0, cycle.opening());
        cycle.end();
    }
}
