package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 轮胎接触使用的切向坐标、椭圆半径和相邻子步反馈。 */
class WheelGripTest {
    private static final float EPS = 1e-5f;

    @Test
    void rollingUsesBothAxesAndFollowsLastImpulseOnlyForOneStep() {
        var wheel = new WheelGrip();
        var first = wheel.resolve(1, 0, 0, 0, 1, 1, 1);
        assertEquals(1, first.x(), EPS);
        assertEquals(1, first.secondary(), EPS);
        first.collect(1, 10, 3, 4);
        var loaded = wheel.resolve(2, 0, 0, 0, 1, 1, 1);
        assertEquals(.6, loaded.x(), EPS);
        assertEquals(.8, loaded.y(), EPS);
        assertEquals(1, loaded.secondary(), EPS);
        loaded.collect(2, 0, 2, 3);
        loaded.collect(2, 1, Float.NaN, 3);
        var landing = wheel.resolve(3, 0, 0, 0, 1, 1, 1);
        assertEquals(1, landing.x(), EPS);
        assertEquals(0, landing.y(), EPS);
        assertEquals(1, landing.secondary(), EPS);
    }

    @Test
    void diagonalDemandExhaustsSharedGripAtRest() {
        var wheel = new WheelGrip();
        var first = wheel.resolve(5, 0, 0, 0, 2, 1, .5f);
        // 有效纵横上限为 10 和 5 N·s。第二行长度 0.5，行冲量 8 实际贡献 4。
        assertEquals(.5, first.secondary(), EPS);
        first.collect(5, 10, 8, 8);
        var saturated = wheel.resolve(6, 0, 0, 0, 2, 1, .5f);
        assertEquals(0, saturated.secondary(), EPS);
        assertEquals(.5, saturated.y() / saturated.x(), EPS);
        assertEquals(Math.sqrt(2.5), saturated.mu(), EPS);
    }

    @Test
    void previousDirectionIsAppliedToBothRowsIncludingShortenedSecondAxis() {
        var wheel = new WheelGrip();
        wheel.resolve(1, 0, 0, 0, 1, 1, 1).collect(1, 10, 0, 9);
        var edge = wheel.resolve(2, 0, 0, 0, 1, 1, 1);
        assertTrue(edge.secondary() > 0 && edge.secondary() < 1);
        edge.collect(2, 10, 3, 2 / edge.secondary());
        var next = wheel.resolve(3, 0, 0, 0, 1, 1, 1);
        assertEquals(-2.0 / 3, next.x() / next.y(), EPS);
        assertEquals(1, next.secondary(), EPS);
    }

    @Test
    void smallPatchDoesNotOverrideHeavilyLoadedTread() {
        var wheel = new WheelGrip();
        var first = wheel.resolve(2, 0, 0, 0, 1, 1, 1);
        var second = wheel.resolve(2, 0, 0, 0, 1, 1, .5f);
        first.collect(2, 100, 45, 0);
        second.collect(2, 1, .5f, .5f);
        var next = wheel.resolve(3, 0, 0, 0, 1, 1, 1);
        assertEquals(1, next.secondary(), EPS);
        assertEquals(.5 / 45.5, next.y() / next.x(), EPS);
    }

    @Test
    void sustainedSlidingUsesSlipAxisAndItsEllipticalLimit() {
        var wheel = new WheelGrip();
        var slip = wheel.resolve(1, -3, 4, 0, 2, 1, .6f);
        assertEquals(0, slip.secondary(), EPS);
        assertEquals(-4.0 / 3, slip.y() / slip.x(), EPS);
        assertEquals(1 / Math.sqrt(.36 / 4 + .64), slip.mu(), EPS);
        slip.collect(1, 10, 1, 0);
        // 滑动态即便卸载也沿滑移方向，制动反向时轴长保持为一。
        var reverse = wheel.resolve(2, 3, -4, 0, 2, 1, 1);
        assertEquals(0, reverse.secondary(), EPS);
        assertEquals(1, Math.hypot(reverse.x(), reverse.y()), EPS);
        for (float speed = 0; speed < 1; speed += .01f) {
            var transition = wheel.resolve(2, -.6f * speed, .8f * speed, 0, 2, 1, 1);
            assertEquals(1, Math.hypot(transition.x(), transition.y()), EPS);
        }
    }

    @Test
    void recoveryKeepsAnOrthogonalCorrectionAtSmallRelativeSlip() {
        var wheel = new WheelGrip();
        // 同样的横向分速对低速起步和高速出弯意义不同。主轴都应及时跟上滑移方向。
        var fast = wheel.resolve(10, 0, .6f, 30, 1, 1, 1);
        var slow = wheel.resolve(10, 0, .6f, 1, 1, 1, 1);
        assertEquals(1, fast.y(), EPS);
        assertEquals(1, slow.y(), EPS);
        assertTrue(fast.secondary() > slow.secondary());
        assertEquals(0, slow.secondary(), EPS);
        assertEquals(fast.secondary(), wheel.resolve(10, 0, .6f, -30, 1, 1, 1).secondary(), EPS);
    }

    @Test
    void degenerateGripHasNoUndefinedRadius() {
        var wheel = new WheelGrip();
        assertEquals(0, wheel.resolve(1, 0, 0, 0, 0, 1, 1).mu());
        assertEquals(0, wheel.resolve(1, 3, 4, 0, 0, 0, 0).mu());
        assertEquals(2, wheel.resolve(1, 0, 4, 0, 0, 2, 1).mu());
    }
}
