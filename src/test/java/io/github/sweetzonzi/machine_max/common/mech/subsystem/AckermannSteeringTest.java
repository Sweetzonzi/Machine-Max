package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.machine_max.common.mech.subsystem.AckermannSteering.wheelAngle;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AckermannSteeringTest {
    @Test
    void reversingAnEqualSteeringInputSwapsTheInnerAndOuterWheelAngles() {
        double halfTrack = 0.95;
        double frontAxleOffset = -2.56;
        for (double radius : new double[]{3, 30}) {
            float leftTurnLeft = wheelAngle(radius, -halfTrack, frontAxleOffset);
            float leftTurnRight = wheelAngle(radius, halfTrack, frontAxleOffset);
            float rightTurnLeft = wheelAngle(-radius, -halfTrack, frontAxleOffset);
            float rightTurnRight = wheelAngle(-radius, halfTrack, frontAxleOffset);

            assertTrue(leftTurnLeft < leftTurnRight && leftTurnRight < 0);
            assertTrue(rightTurnRight > rightTurnLeft && rightTurnLeft > 0);
            assertEquals(-leftTurnLeft, rightTurnRight, 1e-6f);
            assertEquals(-leftTurnRight, rightTurnLeft, 1e-6f);
        }
    }
}
