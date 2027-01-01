package io.github.sweetzonzi.machine_max.client.render;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AssemblyEffectsTest {
    @Test
    void relativeMotionTriggersAtClosestApproachOnly() {
        Vec3 before = new Vec3(-3, 5, 0);
        Vec3 at = new Vec3(0, 5, 0);
        Vec3 after = new Vec3(3, 5, 0);
        assertTrue(AssemblyEffects.crossesListener(before, at, 60));
        assertFalse(AssemblyEffects.crossesListener(at, after, 60));
        assertTrue(AssemblyEffects.crossesListener(before, after, 120));
        assertFalse(AssemblyEffects.crossesListener(before, before, 60));
        assertFalse(AssemblyEffects.crossesListener(before.scale(3), after.scale(3), 180));
        assertFalse(AssemblyEffects.crossesListener(new Vec3(-60, 0, 0), after, 60));
    }

    @Test
    void windDependsOnSpeedAndShapeVolumeWithAnUpperBound() {
        assertEquals(0, AssemblyEffects.windGain(16, 10));
        assertEquals(0, AssemblyEffects.windGain(80, 0));
        assertTrue(AssemblyEffects.windGain(50, .1) < AssemblyEffects.windGain(50, 30));
        assertTrue(AssemblyEffects.windGain(50, 30) < AssemblyEffects.windGain(80, 30));
        assertEquals(.45f, AssemblyEffects.windGain(200, 1e6));
    }
}
