package io.github.sweetzonzi.machine_max.common.mech.assembly;

import com.jme3.bounding.BoundingBox;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 纯逻辑测试在单线程中用八角点与已知的刚体盒交叉核验两路聚合结果。 */
class AssemblyGeometryTest {
    private static final double EPSILON = 1e-5;
    private final AssemblyGeometry.Accumulator batch = new AssemblyGeometry.Accumulator();

    @Test
    void offsetShapeInMovingReferenceMatchesAllEightCorners() {
        Vec3 origin = new Vec3(29_000_000.125, 40, -28_000_000.25);
        var root = new Quaternionf().rotateXYZ(.42f, -.73f, .17f);
        var orientation = new Quaternionf().rotateZYX(.33f, -.91f, .7f);
        var child = origin.add(4.125, 0.25, -1.375);
        var box = new AABB(-.4, -1, -.5, 3, 2, 1.75);
        batch.start(origin, new Quaternionf(root));
        batch.add(box, child, new Quaternionf(orientation), null, 0);
        var result = assertResult(7);
        AABB world = null, local = null;
        for (int i = 0; i < 8; i++) {
            var corner = orientation.transform(new Vector3f((float) ((i & 1) == 0 ? box.minX : box.maxX),
                    (float) ((i & 2) == 0 ? box.minY : box.maxY), (float) ((i & 4) == 0 ? box.minZ : box.maxZ)));
            var p = child.add(new Vec3(corner));
            var q = new Vec3(root.transformInverse(p.subtract(origin).toVector3f()));
            world = world == null ? new AABB(p, p) : world.minmax(new AABB(p, p));
            local = local == null ? new AABB(q, q) : local.minmax(new AABB(q, q));
        }
        assertBox(world, result.worldBounds());
        assertBox(local, result.localBounds());
        assertSame(result.worldBounds(), result.terrainBounds());
        result.referenceRotation().identity();
        assertEquals(root.x, result.referenceRotation().x, EPSILON);
    }

    @Test
    void turretRotatesAboutItsOwnCenterAndArmRetracts() {
        var hull = new AABB(-1, -1, -1, 1, 1, 1);
        var turret = new AABB(-2, -.5, -.5, 2, .5, .5);
        for (int distance : new int[]{4, 1}) {
            batch.start(Vec3.ZERO, new Quaternionf());
            batch.add(turret, new Vec3(distance, 0, 0), new Quaternionf().rotationY((float) Math.PI / 2), null, 0);
            batch.add(hull, Vec3.ZERO, new Quaternionf(), null, 0);
            var sample = assertResult(12);
            assertBox(new AABB(-1, -1, -2, distance + .5, 1, 2), sample.localBounds());
            assertBox(sample.localBounds(), sample.worldBounds());
        }
    }

    @Test
    void sampledWorldBoundsAndBuoyancyStaySeparateFromLocalShape() {
        var p = new Vec3(12.25, 3, 4);
        var box = new AABB(-1, -2, -3, 1, 2, 3);
        batch.start(p, new Quaternionf());
        batch.add(box, p, new Quaternionf(), new BoundingBox(new com.jme3.math.Vector3f(12, 3, 4), 2, 1, 1), 5);
        var sample = assertResult(48);
        assertBox(box, sample.localBounds());
        assertBox(new AABB(10, 2, 3, 14, 4, 5), sample.worldBounds());
        assertBox(AABB.ofSize(p, 10, 10, 10), sample.terrainBounds());
    }

    @Test
    void yawPreservesProjectionAndUniformScalingChangesSpanLinearly() {
        for (float yaw : new float[]{0, (float) Math.PI / 4}) {
            for (int scale : new int[]{1, 2}) {
                var rotation = new Quaternionf().rotationY(yaw);
                var box = AABB.ofSize(Vec3.ZERO, 12 * scale, 2 * scale, 2 * scale);
                batch.start(Vec3.ZERO, new Quaternionf(rotation));
                batch.add(box, Vec3.ZERO, rotation, null, 0);
                var sample = assertResult(48 * scale * scale * scale);
                var local = sample.localBounds();
                assertBox(box, local);
                assertEquals(Math.sqrt(24) * scale, TargetAcquisition.orientedBoxExtent(local.getXsize(),
                        local.getYsize(), local.getZsize(), new Vec3(0, 1, 0), sample.referenceRotation()), EPSILON);
            }
        }
    }

    @Test
    void emptyAndNonFiniteBatchesDoNotPublish() {
        batch.start(Vec3.ZERO, new Quaternionf());
        assertNull(batch.finish(1));
        batch.add(new AABB(0, 0, 0, 1, 1, 1), new Vec3(Double.NaN, 0, 0), new Quaternionf(), null, 0);
        assertNull(batch.finish(1));
    }

    private AssemblyGeometry.Sample assertResult(double volume) {
        var result = batch.finish(volume);
        assertNotNull(result);
        assertEquals(volume, result.shapeVolume());
        return result;
    }

    private static void assertBox(AABB expected, AABB actual) {
        assertEquals(expected.minX, actual.minX, EPSILON);
        assertEquals(expected.minY, actual.minY, EPSILON);
        assertEquals(expected.minZ, actual.minZ, EPSILON);
        assertEquals(expected.maxX, actual.maxX, EPSILON);
        assertEquals(expected.maxY, actual.maxY, EPSILON);
        assertEquals(expected.maxZ, actual.maxZ, EPSILON);
    }
}
