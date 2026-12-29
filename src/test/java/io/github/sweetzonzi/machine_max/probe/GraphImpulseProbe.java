package io.github.sweetzonzi.machine_max.probe;

import io.github.sweetzonzi.machine_max.probe.ShaftGraphReference.Row;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static io.github.sweetzonzi.machine_max.probe.GraphImpulseSettlement.solve;
import static io.github.sweetzonzi.machine_max.probe.ShaftGraphReference.Row.clutch;
import static java.lang.Double.POSITIVE_INFINITY;
import static java.util.Arrays.copyOf;
import static java.util.Arrays.copyOfRange;
import static org.junit.jupiter.api.Assertions.*;

class GraphImpulseProbe {
    private static final double H = .01, EPS = 1e-7;
    private static final double[] I = {.3}, FREE = {100};

    @Test
    void leftUnloadedIsNotAnOpenDifferentialImpulse() {
        Row open = clutch(380, 1, -5, -5);
        assertTrue(solve(H, I, FREE, new double[]{0, 8}, open).isEmpty());
        var paired = solve(H, I, FREE, new double[]{4, 4}, open).orElseThrow();
        assertEquals(.8, paired.impulses()[0], EPS);
        assertEquals(0, paired.slipDefect(H, new double[]{19, paired.omega()[0] / 5 - 19}, open), EPS);
        assertTrue(paired.slipDefect(H, new double[]{19, 4}, open) > 10);
        assertTrue(solve(H, I, FREE, new double[]{0, 8}, open, clutch(399, 0, 1, -1)).isEmpty());
        var diff = clutch(400, 0, 1, -1);
        var lsd = solve(H, I, FREE, new double[]{0, 8}, open, diff).orElseThrow();
        assertArrayEquals(new double[]{.8, 4}, lsd.impulses(), EPS);
        // 反向差速需要相反的摩擦力矩，单看容量无法检出。
        double sum = lsd.omega()[0] / 5;
        assertEquals(0, lsd.slipDefect(H, new double[]{sum - 2, 2}, open, diff), EPS);
        assertTrue(lsd.slipDefect(H, new double[]{2, sum - 2}, open, diff) > 10);
        assertEquals(100 + .8 / .3, solve(H, I, FREE, new double[]{-4, -4}, open)
                .orElseThrow().omega()[0], EPS);
        assertEquals(.8, solve(H, I, FREE, new double[]{-4, -4}, clutch(380, 1, 5, 5))
                .orElseThrow().impulses()[0], EPS);
    }

    @Test
    void dualFlowUsesSourceBoundsAndPowerSigns() {
        // 顺序为主源、转向源、两个无惯量输入轴、左、右。限幅施加在两个源上。
        Row[] rows = {
                clutch(200, 1, 0, -1, 0, 0, 0), clutch(300, 0, 1, 0, -1, 0, 0),
                clutch(POSITIVE_INFINITY, 0, 0, .1, -.25, -1, 0),
                clutch(POSITIVE_INFINITY, 0, 0, .1, .25, 0, -1)
        };
        double[] inertia = {.3, .1}, free = {100, 20};
        assertArrayEquals(new double[]{0, 3, -6, 6},
                solve(H, inertia, free, new double[]{0, 0, -6, 6}, rows).orElseThrow().impulses(), EPS);
        assertTrue(solve(H, inertia, free, new double[]{0, 0, -7, 7}, rows).isEmpty());
        assertTrue(solve(H, inertia, free, new double[]{0, 0, 11, 11}, rows).isEmpty());
        var r = solve(H, inertia, free, new double[]{0, 0, 8, -2}, rows).orElseThrow();
        assertArrayEquals(new double[]{.6, -2.5, 8, -2}, r.impulses(), EPS);
        // 取瞬时相容端速核对虚功，转向源在回收。
        assertEquals(8 * 5 - 2 * 15, r.impulses()[0] * 100 + r.impulses()[1] * 20, EPS);
    }

    @Test
    void mergeRespectsInertiaClutchStateAndCirculation() {
        double[] inertia = {.3, .1}, free = {100, 104}, y = {2};
        var a = clutch(300, 1, 0, -1);
        var b = clutch(300, 0, 1, -1);
        var locked = solve(H, inertia, free, y, a, b).orElseThrow();
        assertArrayEquals(new double[]{1.2, .8}, locked.impulses(), EPS);
        assertArrayEquals(new double[]{96, 96}, locked.omega(), EPS);
        assertArrayEquals(new double[]{96}, locked.impliedPortSpeed(), EPS);
        var limit = clutch(40, 0, 1, -1);
        var limited = solve(H, inertia, free, y, a, limit).orElseThrow();
        assertArrayEquals(new double[]{1.6, .4}, limited.impulses(), EPS);
        assertEquals(0, limited.slipDefect(H, new double[]{limited.omega()[0]}, a, limit), EPS);
        assertArrayEquals(new double[]{2, 0}, solve(H, inertia, free, y, a, clutch(0, 0, 1, -1))
                .orElseThrow().impulses(), EPS);
        assertArrayEquals(new double[]{-.3, .3}, solve(H, inertia, free, new double[]{0}, a, b)
                .orElseThrow().impulses(), EPS);
        assertTrue(solve(H, inertia, free, new double[]{3.41}, a, limit).isEmpty());
        var parallel = clutch(300, 1, -1);
        var unresolved = solve(H, I, FREE, y, parallel, parallel).orElseThrow();
        assertFalse(unresolved.pathsIdentifiable());
        assertEquals(100 - 2 / .3, unresolved.omega()[0], EPS);
        assertThrows(IllegalArgumentException.class, () -> solve(H, I, FREE, new double[]{Double.NaN}, parallel));
    }

    @Test
    void elasticInputAndRigidOutputUseTheSameMomentumBalance() {
        // 源与中间轴之间有弹簧和阻尼，下游经 3:1 减速。只返回下游的实交冲量。
        Row spring = new Row(new double[]{1, -1, 0}, 800, 12, .04, 200);
        Row output = clutch(POSITIVE_INFINITY, 0, 1, -3);
        double[] mass = {.3, .08, 1.2}, speed = {100, 95, 31};
        var forward = ShaftGraphReference.solve(H, mass, speed, spring, output);
        var back = solve(H, copyOf(mass, 2), copyOf(speed, 2), new double[]{forward.nodeImpulse()[2]},
                spring, output).orElseThrow();
        assertArrayEquals(forward.rowImpulse(), back.impulses(), EPS);
        assertArrayEquals(copyOf(forward.predicted(), 2), back.omega(), EPS);
        assertEquals(0, back.slipDefect(H, new double[]{forward.predicted()[2]}, spring, output), EPS);
        assertEquals(spring.twist() + H * (back.omega()[0] - back.omega()[1]),
                spring.nextTwist(H, back.impulses()[0]), EPS);
    }

    @Test
    void recoverHiddenImpulsesFromFourPorts() {
        // 两个有界动力源、带惯量的汇合轴、转向源、左右各两个开式差速输出。
        double[] mass = {.3, .11, .07, .13, 2, 3, 1, 2};
        var random = new Random(5894);
        for (int t = 0; t < 1000; t++) {
            double s = t % 2 == 0 ? 1 : -1;
            Row[] rows = {
                    clutch(380, 1, 0, -2, 0, 0, 0, 0, 0),
                    clutch(t % 5 == 0 ? 0 : 160, 0, 1, -1.5, 0, 0, 0, 0, 0),
                    clutch(POSITIVE_INFINITY, 0, 0, s / 4, -.5, -.5, -.5, 0, 0),
                    clutch(POSITIVE_INFINITY, 0, 0, s / 4, .5, 0, 0, -.5, -.5)
            };
            double[] v = random.doubles(8, -12, 12).toArray();
            double base = random.nextDouble(-80, 80);
            v[0] += 2 * base;
            v[1] += 1.5 * base;
            v[2] += base;
            for (int k = 4; k < 8; k++) v[k] += s * base / 4;
            var forward = ShaftGraphReference.solve(H, mass, v, rows);
            var post = solve(H, copyOf(mass, 4), copyOf(v, 4),
                    copyOfRange(forward.nodeImpulse(), 4, 8), rows).orElseThrow();
            assertTrue(post.pathsIdentifiable());
            assertArrayEquals(forward.rowImpulse(), post.impulses(), EPS);
            assertArrayEquals(copyOf(forward.predicted(), 4), post.omega(), EPS);
            assertEquals(0, post.slipDefect(H, copyOfRange(forward.predicted(), 4, 8), rows), EPS);
        }
    }
}
