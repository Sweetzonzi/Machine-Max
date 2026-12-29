package io.github.sweetzonzi.machine_max.common.mech.projectile;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.AuthorityLimits;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.GuidanceContext;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.PurePursuitGuidance;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PurePursuitGuidanceTest {
    @BeforeAll
    static void registerBus() {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
    }

    @Test
    void onlyPermittedRoundsChooseATurnPlaneForOppositeTargets() {
        var law = new PurePursuitGuidance(3, AuthorityLimits.DEFAULT);
        var out = new Vector3f();
        for (var v : new Vector3f[]{new Vector3f(0, 0, 10), new Vector3f(0, -10, 0), new Vector3f(6, 8, 0)}) {
            var ideal = new GuidanceContext(0, 0, 0, v.x, v.y, v.z, -v.x, -v.y, -v.z, 1, .01f, 1, true);
            assertTrue(law.computeCommandAcceleration(ideal, out));
            assertEquals(0, out.dot(v), .001);
            assertEquals(law.turnGain() * Math.PI * v.length(), out.length(), .01);
            var command = new GuidanceContext(0, 0, 0, v.x, v.y, v.z, -v.x, -v.y, -v.z, 1, .01f, 1);
            assertFalse(law.computeCommandAcceleration(command, out));
            assertEquals(Vector3f.ZERO, out);
        }
    }

    @Test
    void alignedOrCoincidentTargetsDoNotStartATurn() {
        var law = new PurePursuitGuidance(3, AuthorityLimits.DEFAULT);
        for (float x : new float[]{0, 10}) {
            var out = new Vector3f(1, 1, 1);
            var ctx = new GuidanceContext(0, 0, 0, 10, 0, 0, x, 0, 0, 1, .01f, 1, true);
            assertFalse(law.computeCommandAcceleration(ctx, out));
            assertEquals(Vector3f.ZERO, out);
        }
    }
}
