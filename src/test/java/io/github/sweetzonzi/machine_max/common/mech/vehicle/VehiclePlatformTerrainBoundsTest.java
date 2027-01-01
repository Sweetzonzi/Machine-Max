package io.github.sweetzonzi.machine_max.common.mech.vehicle;

import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyGeometry;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 校验载具入场移动平台预约范围的下扩与 256 格单边钳制。
 */
class VehiclePlatformTerrainBoundsTest {

    @Test
    void expandsDownwardByOneBlockForWheelSupport() {
        AABB raw = new AABB(-2.0, 64.0, -3.0, 2.0, 67.0, 3.0);
        AABB clamped = AssemblyGeometry.Sample.clampPlatformTerrainBounds(raw);
        assertNotNull(clamped);
        assertEquals(-2.0, clamped.minX, 1e-9);
        assertEquals(63.0, clamped.minY, 1e-9);
        assertEquals(-3.0, clamped.minZ, 1e-9);
        assertEquals(2.0, clamped.maxX, 1e-9);
        assertEquals(67.0, clamped.maxY, 1e-9);
        assertEquals(3.0, clamped.maxZ, 1e-9);
    }

    @Test
    void clampsOversizedAxesSymmetricallyWithinSparkLimit() {
        AABB oversized = new AABB(-200.0, 0.0, 100.0, 200.0, 300.0, 420.0);
        AABB clamped = AssemblyGeometry.Sample.clampPlatformTerrainBounds(oversized);
        assertNotNull(clamped);
        assertEquals(256.0, clamped.getXsize(), 1e-9);
        assertEquals(256.0, clamped.getYsize(), 1e-9);
        assertEquals(256.0, clamped.getZsize(), 1e-9);
        assertEquals(0.0, clamped.getCenter().x, 1e-9);
        assertEquals(149.5, clamped.getCenter().y, 1e-9);
        assertEquals(260.0, clamped.getCenter().z, 1e-9);
    }

    @Test
    void rejectsNullDegenerateAndNonFiniteBounds() {
        assertNull(AssemblyGeometry.Sample.clampPlatformTerrainBounds(null));
        assertNull(AssemblyGeometry.Sample.clampPlatformTerrainBounds(new AABB(1.0, 2.0, 3.0, 1.0, 5.0, 6.0)));
        assertNull(AssemblyGeometry.Sample.clampPlatformTerrainBounds(new AABB(0.0, 0.0, Double.NaN, 2.0, 2.0, 2.0)));
        assertNull(AssemblyGeometry.Sample.clampPlatformTerrainBounds(new AABB(0.0, 0.0, 0.0, Double.POSITIVE_INFINITY, 2.0, 2.0)));
    }
}
