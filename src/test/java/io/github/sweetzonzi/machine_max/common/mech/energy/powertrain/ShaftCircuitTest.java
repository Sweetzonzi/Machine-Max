package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import org.junit.jupiter.api.Test;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring.Output;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.Kind.*;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.State.*;
import static org.junit.jupiter.api.Assertions.*;

class ShaftCircuitTest {
    private static Key key(int part) { return new Key(new UUID(0, part), "root", "drive"); }
    private static final Key a = key(1), b = key(2), gear = key(3), diff = key(4), l = key(5), r = key(6);

    private static Output out(String slot, Key target, double ratio) {
        return new Output(slot, target, ratio, READY, List.of());
    }

    private static List<Key> keys(Shaft[] shafts) {
        return Arrays.stream(shafts).map(s -> s.key).toList();
    }

    private static ShaftCircuit circuit(List<Shaft> shafts, Set<Outlet> cuts) {
        for (var shaft : shafts) shaft.connection = shaft.isCut(cuts) ? BROKEN : READY;
        return new ShaftCircuit(shafts);
    }

    private static Shaft node(Key k, Kind kind, Output... outputs) {
        return new Shaft(k, kind, List.of(outputs));
    }

    private static Shaft source(Key k, Key target) { return node(k, SOURCE, out("out", target, 1)); }

    private static Shaft split() {
        return node(diff, DIFFERENTIAL, out("left", l, 2), out("right", r, 2));
    }

    @Test
    void crossDrivePreservesBothPowersAndHoldCapacities() {
        var parts = List.of(source(a, gear), source(b, diff),
                node(gear, DRIVE, out("left", l, 4), out("right", r, 4)),
                node(diff, STEERING, out("left", l, -2), out("right", r, 2)),
                node(l, AXLE), node(r, AXLE));
        var eq = new Transmission(circuit(parts, Set.of()).components().getFirst());
        var m = eq.reduced;
        double[] omega = {40, 4, 8, 12};
        assertEquals(40, m.speed(0, omega));
        assertEquals(4, m.speed(1, omega));
        for (double steer : new double[]{30, -30}) {
            double left = -100 * m.coefficient(0, 2) - steer * m.coefficient(1, 2);
            double right = -100 * m.coefficient(0, 3) - steer * m.coefficient(1, 3);
            assertEquals(200 - steer, left);
            assertEquals(200 + steer, right);
            assertEquals(4000 + 4 * steer, 8 * left + 12 * right);
        }
        assertEquals(40, m.capacity(2, 20));
        assertEquals(20, m.capacity(3, 20));
        assertEquals(-1, m.coefficient(3, 3));
        var broken = circuit(parts, Set.of(new Outlet(gear, "left")));
        assertEquals(BROKEN, broken.states().get(a));
        parts.get(4).available = OPEN;
        var missing = circuit(parts, Set.of());
        assertEquals(OPEN, missing.states().get(a));
        assertEquals(OPEN, missing.states().get(b));
    }

    @Test
    void limitedSlipKeepsFreeOutputAndNeverGroundsIt() {
        for (int end : new int[]{0, 1}) {
            var box = split();
            box.limited = true;
            box.edges[end] = BROKEN;
            var eq = new Transmission(circuit(List.of(source(a, diff), box, node(l, AXLE), node(r, AXLE)),
                    Set.of()).components().getFirst());
            assertEquals(2, eq.ports.length);
            assertEquals(12, eq.reduced.speed(0, new double[]{12, 5}));
            assertEquals(20, eq.reduced.capacity(0, 10));
            assertEquals(-2, eq.reduced.coefficient(0, 1));
        }
    }

    @Test
    void rigidSplitEnforcesEveryRatioAndSurvivesBranchLoss() {
        var branch = node(diff, RIGID, out("left", l, 2), out("right", r, -4));
        var wheel = node(r, AXLE);
        var parts = List.of(source(a, diff), branch, node(l, AXLE), wheel);
        var eq = new Transmission(circuit(parts, Set.of()).components().getFirst());
        assertEquals(1, eq.reduced.rigidCount());
        assertEquals(2, eq.reduced.coefficient(0, 2));
        wheel.available = OPEN;
        assertEquals(READY, circuit(parts, Set.of()).states().get(a));
        assertEquals(1, branch.outputs.size());
        wheel.available = READY;
        assertEquals(READY, circuit(parts, Set.of()).states().get(a));
        assertEquals(2, branch.outputs.size());
    }

    @Test
    void bothInputsReachSameOpenDiffWithOriginalSignsAndIndependentLimits() {
        var parts = List.of(source(a, gear), source(b, diff), node(gear, GEAR, out("out", diff, -3)),
                split(), node(l, AXLE), node(r, AXLE));
        var circuit = circuit(parts, Set.of());
        assertEquals(parts, circuit.components().getFirst());
        var reverse = circuit(parts.reversed(), Set.of());
        assertEquals(parts.reversed(), reverse.components().getFirst());
        assertEquals(1, circuit.components().size());
        var eq = new Transmission(circuit.components().getFirst());
        assertEquals(List.of(a, b, l, r), keys(eq.ports));
        assertEquals(List.of(gear, diff), keys(eq.shafts));
        assertEquals(List.of(new Actuator(a, ""), new Actuator(b, ""), new Actuator(diff, "right"),
                new Actuator(l, ""), new Actuator(r, "")), List.of(eq.limits));
        var m = eq.reduced;
        assertEquals(3, m.coefficient(0, 2));
        assertEquals(3, m.coefficient(0, 3));
        assertEquals(-1, m.coefficient(1, 2));
        assertEquals(-1, m.coefficient(1, 3));
        assertEquals(20, m.capacity(2, 10));
        assertEquals(-1, m.coefficient(2, 3));
        assertEquals(-12, m.speed(0, new double[]{0, 0, 5, -1}));
        assertEquals(4, m.speed(1, new double[]{0, 0, 5, -1}));
        double[] lambda = {2, 1, 8, 0, 0};
        assertEquals(2, m.impulse(0, lambda));
        assertEquals(-5, m.impulse(1, lambda));
        assertEquals(4, m.impulse(4, lambda));

        // 改变安装序会改变行列顺序。按物理端和执行器身份对应后，两套方程应一致。
        var reversed = new Transmission(reverse.components().getFirst());
        for (int i = 0; i < eq.limits.length; i++) {
            int row = List.of(reversed.limits).indexOf(eq.limits[i]);
            for (int j = 0; j < eq.ports.length; j++) {
                int column = List.of(reversed.ports).indexOf(eq.ports[j]);
                assertEquals(portImpulse(eq, i, j), portImpulse(reversed, row, column), 1e-12);
            }
        }
    }

    // 行按首个非零系数归一化。用机构正向 1 N·m·s 的实交冲量比较端口反力，保留行的符号与倍率。
    private static double portImpulse(Transmission eq, int row, int column) {
        double[] solved = new double[eq.limits.length];
        solved[row] = eq.reduced.capacity(row, 1);
        double recovered = eq.reduced.impulse(eq.shafts.length + row, solved);
        assertEquals(1, Math.abs(recovered), 1e-12);
        return eq.reduced.coefficient(row, column) * Math.copySign(solved[row], recovered);
    }

    @Test
    void insertionOfIdealOneToOneChangesNoPhysicalRowEvenWithAxleSortedFirst() {
        var direct = circuit(List.of(node(l, AXLE), source(r, l)), Set.of());
        var extended = circuit(List.of(node(l, AXLE), node(gear, GEAR,
                out("out", l, 1)), source(r, gear)), Set.of());
        var x = new Transmission(direct.components().getFirst());
        var y = new Transmission(extended.components().getFirst());
        assertEquals(keys(x.ports), keys(y.ports));
        assertEquals(List.of(x.limits), List.of(y.limits));
        for (int i = 0; i < 2; ++i) for (int j = 0; j < 2; ++j)
            assertEquals(x.reduced.coefficient(i, j), y.reduced.coefficient(i, j), 0);
        assertEquals(-3, y.reduced.impulse(2, new double[]{0, 3}));
    }

    @Test
    void brokenHalfShaftOpensWholeDifferentialButIndependentSourceAndBrakesSurvive() {
        var parts = List.of(source(a, diff), split(), node(l, AXLE), node(r, AXLE), source(b, r));
        var cut = circuit(parts, Set.of(new Outlet(diff, "left")));
        assertEquals(BROKEN, cut.states().get(a));
        assertEquals(READY, cut.states().get(b));
        assertEquals(3, cut.components().size());
        assertEquals(List.of(), List.of(new Transmission(cut.components().get(0)).limits));
        assertEquals(List.of(r, b), keys(new Transmission(cut.components().get(2)).ports));
        assertEquals(List.of(new Actuator(l, "")), List.of(new Transmission(cut.components().get(1)).limits));
        assertEquals(1, circuit(parts, Set.of()).components().size());
    }

    @Test
    void missingWheelPendingJointAndOpenClutchHaveDistinctReasons() {
        for (State reason : List.of(OPEN, WAITING, BROKEN, INVALID)) {
            var wheel = node(r, AXLE);
            wheel.available = reason;
            var c = circuit(List.of(source(a, diff), split(), node(l, AXLE), wheel), Set.of());
            assertEquals(reason, c.states().get(a));
            assertEquals(2, c.components().size());
            assertEquals(List.of(a), keys(new Transmission(c.components().getFirst()).ports));
            assertEquals(READY, c.states().get(l));
        }
        var c = circuit(List.of(source(a, diff), split(), node(l, AXLE)), Set.of());
        assertEquals(OPEN, c.states().get(diff));
        assertEquals(OPEN, c.states().get(a));
    }

    @Test
    void anchoredLoopUsesRankWhileUnanchoredLoopCannotSupplyReaction() {
        // d = (g + l)/2, g = 1.5 d → d = 2l。改为 2 时不能由任意轮速确定中间轴速。
        Shaft box = node(diff, DIFFERENTIAL, out("loop", gear, 1), out("left", l, 1));
        for (double ratio : new double[]{1.5, 2}) {
            var graph = circuit(List.of(source(a, diff), box, node(l, AXLE),
                    node(gear, GEAR, out("out", diff, ratio))), Set.of());
            var c = graph.components().getFirst();
            if (ratio == 2) assertThrows(IllegalArgumentException.class, () -> new Transmission(c));
            else {
                var eq = new Transmission(c);
                assertEquals(-2, eq.reduced.coefficient(0, 1), 1e-12);
                assertEquals(10, eq.reduced.speed(keys(eq.shafts).indexOf(diff), new double[]{0, 5}), 1e-12);
            }
        }
        var isolated = circuit(List.of(source(a, diff), box, node(l, AXLE),
                node(gear, GEAR, out("self", gear, 1))), Set.of());
        assertEquals(CYCLE, isolated.states().get(a));
        assertEquals(READY, isolated.states().get(l));
    }

    /** 零传动比是变速箱的空挡语义。分动输出为零时，故障只能影响相连的通路。 */
    @Test
    void zeroRatioInvalidatesOnlyItsDifferential() {
        var c = circuit(List.of(source(a, diff), node(diff, DIFFERENTIAL, out("left", l, 0)),
                node(l, AXLE), source(b, r), node(r, AXLE)), Set.of());
        assertEquals(INVALID, c.states().get(diff));
        assertEquals(INVALID, c.states().get(a));
        assertEquals(READY, c.states().get(b));
    }

    @Test
    void badWiringNeverRecursesOrDisablesAnUnrelatedIsland() {
        var c = circuit(List.of(source(a, gear), node(gear, GEAR, out("out", diff, 1)),
                node(diff, DIFFERENTIAL, out("out", gear, 1)),
                source(b, l), node(l, AXLE), node(r, GEAR, out("out", l, Double.NaN))), Set.of());
        assertEquals(CYCLE, c.states().get(a));
        assertEquals(INVALID, c.states().get(r));
        assertEquals(READY, c.states().get(b));
        assertEquals(List.of(b, l), keys(new Transmission(c.components().getLast()).ports));
        assertThrows(IllegalArgumentException.class,
                () -> circuit(List.of(node(l, AXLE), node(l, AXLE)), Set.of()));
    }
}
