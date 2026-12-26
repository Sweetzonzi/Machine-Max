package io.github.sweetzonzi.machine_max.common.mech.projectile;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PenetrationTest {
    @Test
    void exactExhaustionStopsAtTheFarFaceEvenAfterVelocityRoundTrip() {
        for (float k : new float[]{0.8f, 1, 1.2f, 2}) {
            float speed = Penetration.exitSpeed(800, 200, Penetration.remaining(200, 100), k);
            float second = Penetration.atSpeed(speed, 800, 200, k);
            assertEquals(100, second, 1e-4);
            assertEquals(0, Penetration.exitSpeed(speed, second, Penetration.remaining(second, 100), k));
        }
    }

    @Test
    void differentLayerSplitsLeaveTheSameSpeed() {
        for (float k : new float[]{0.8f, 1, 1.2f, 2}) {
            float speed = 975;
            for (float armor : new float[]{10, 45, 60, 35}) {
                float pen = Penetration.atSpeed(speed, 975, 200, k);
                speed = Penetration.exitSpeed(speed, pen, Penetration.remaining(pen, armor), k);
            }
            assertEquals(975 * Math.pow(0.25, 1 / (double) k), speed, 0.001);
            assertEquals(50, Penetration.atSpeed(speed, 975, 200, k), 0.001);
        }
    }

    @Test
    void constantPenetrationKeepsSpeedUntilExhaustion() {
        double left = Penetration.remaining(120, 90);
        assertEquals(30, left);
        assertEquals(675, Penetration.exitSpeed(675, 120, left, 0));
        assertEquals(0, Penetration.exitSpeed(675, left, Penetration.remaining(left, 30), 0));
    }

    @Test
    void invalidInputsAndIndestructibleSurfacesStopWithoutNonFiniteVelocity() {
        assertEquals(0, Penetration.remaining(200, Float.MAX_VALUE));
        assertEquals(0, Penetration.remaining(200, Double.NaN));
        assertEquals(0, Penetration.atSpeed(Float.POSITIVE_INFINITY, 500, 100, 1));
        assertEquals(0, Penetration.exitSpeed(870, 200, 50, -1));
        assertEquals(0, Penetration.exitSpeed(870, 200, Double.NaN, 1));
    }
}
