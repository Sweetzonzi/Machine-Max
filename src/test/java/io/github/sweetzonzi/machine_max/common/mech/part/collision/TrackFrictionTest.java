package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.math.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 履带的两条摩擦约束应沿接触平面中的纵横轴，分别保留材质上限。 */
class TrackFrictionTest {
    private static final float EPS = 1e-6f;

    @Test
    void bankedGroundPreservesBothTractionLimits() {
        var normal = new Vector3f(1, 2, 3).normalize();
        var axle = Vector3f.UNIT_X;
        var first = new Vector3f();
        var second = new Vector3f();
        float peak = CollisionHandler.trackFrictionAxes(normal, axle, 1.2f, .48f, first, second);

        assertEquals(0, first.dot(normal), EPS);
        assertEquals(0, first.dot(axle), EPS);
        assertEquals(0, second.dot(normal), EPS);
        assertEquals(0, second.dot(first), EPS);
        assertEquals(1.2f, first.length() * peak, EPS);
        assertEquals(.48f, second.length() * peak, EPS);
    }

    @Test
    void reusedOutputsFollowEachContactAndAllowZeroLongitudinalGrip() {
        var first = new Vector3f();
        var second = new Vector3f();
        float peak = CollisionHandler.trackFrictionAxes(Vector3f.UNIT_Y, Vector3f.UNIT_X, .8f, .4f, first, second);
        assertEquals(.8f, Math.abs(first.z) * peak, EPS);
        assertEquals(.4f, Math.abs(second.x) * peak, EPS);

        peak = CollisionHandler.trackFrictionAxes(Vector3f.UNIT_Y, Vector3f.UNIT_Z, 0, .9f, first, second);
        assertEquals(.9f, Math.abs(first.z) * peak, EPS);
        assertEquals(0, second.length(), EPS);
    }

    @Test
    void parallelAxleLeavesDirectionSelectionToSolver() {
        assertEquals(0f, CollisionHandler.trackFrictionAxes(Vector3f.UNIT_Y, Vector3f.UNIT_Y,
                1f, .5f, new Vector3f(), new Vector3f()));
    }
}
