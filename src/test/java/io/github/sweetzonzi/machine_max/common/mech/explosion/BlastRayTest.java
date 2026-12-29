package io.github.sweetzonzi.machine_max.common.mech.explosion;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlastRayTest {
    @Test
    void reusedSliceCoordinatesAreRememberedForTheWholeRay() {
        var ray = new BlastRay(1, 0, 0);
        var cursor = new BlockPos.MutableBlockPos();
        assertTrue(ray.markStruck(cursor));
        assertTrue(ray.markStruck(cursor.set(-1, -64, 1)));
        assertTrue(ray.markStruck(cursor.set(29_999_984, 319, -29_999_984)));
        assertFalse(ray.markStruck(BlockPos.ZERO));
        assertFalse(ray.markStruck(new BlockPos(-1, -64, 1)));
        assertTrue(new BlastRay(0, 1, 0).markStruck(BlockPos.ZERO));
    }

    @Test
    void ignoredTargetsAndRegularHitsShareTheSameHistory() {
        var ray = new BlastRay(0, 0, 1);
        var target = new Object();
        ray.ignoreKey(target);
        ray.ignoreKey(BlockPos.ZERO);
        assertFalse(ray.markStruck(target));
        assertFalse(ray.markStruck(BlockPos.ZERO));
        assertTrue(ray.markStruck(BlockPos.ZERO.above()));
        assertTrue(ray.markStruck(new Object()));
    }
}
