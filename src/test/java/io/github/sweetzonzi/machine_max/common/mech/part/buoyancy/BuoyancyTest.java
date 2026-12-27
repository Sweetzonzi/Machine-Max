package io.github.sweetzonzi.machine_max.common.mech.part.buoyancy;

import com.google.gson.JsonParser;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.BuoyancyBoxAttr;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BuoyancyTest {
    private static final Vector3f GRAVITY = new Vector3f(0, -9.81f, 0);

    @Test
    void defaultsRoundTripAndInvalidCountsFail() {
        var codec = BuoyancyBoxAttr.CODEC;
        var empty = codec.parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();
        assertEquals(new BuoyancyBoxAttr("true", 1, 4, 1, new Vec3(3, 3, 3)), empty);
        var custom = new BuoyancyBoxAttr("local.get('sealed')", 2.5, 7, 0.45, Vec3.ZERO);
        var json = codec.encodeStart(JsonOps.INSTANCE, custom).getOrThrow();
        assertEquals(custom, codec.parse(JsonOps.INSTANCE, json).getOrThrow());
        for (String invalid : List.of("\"min_samples\":0", "\"min_samples\":1.5", "\"min_samples\":1025",
                "\"sample_density\":0", "\"sample_density\":1e999", "\"volume_ratio\":-1",
                "\"volume_ratio\":1.1", "\"linear_damping\":-1", "\"condition\":[]")) {
            assertTrue(codec.parse(JsonOps.INSTANCE, JsonParser.parseString("{" + invalid + "}")).error().isPresent(), invalid);
        }
    }

    @Test
    void localDampingIsFiniteNonNegativeAndRoundTrips() {
        var codec = BuoyancyBoxAttr.CODEC;
        var attr = codec.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"linear_damping":[0, 3, 0.5]}
                """)).getOrThrow();
        assertEquals(new Vec3(0, 3, 0.5), attr.linearDamping());
        assertEquals(attr, codec.parse(JsonOps.INSTANCE, codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow()).getOrThrow());
        for (String invalid : List.of("[1,2]", "[1,2,3,4]", "[1,-1,0]", "[1,1e999,1]", "1e999")) {
            assertTrue(codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"linear_damping\":" + invalid + "}")).error().isPresent(), invalid);
        }
    }

    @Test
    void localAxesRotateWithTheBodyWhileWeightStaysVertical() {
        var f = new BuoyancyForces();
        f.linear.set(1, 2, 3);
        f.angular.set(0, 1, 0);
        f.add(1, 0, 0, 10, new Vec3(0, 2, 0.5));
        Quaternion yaw = new Quaternion().fromAngles(0, (float) Math.PI / 2, 0);
        assertTrue(f.resolve(yaw, new Vector3f(0, -10, 0), 200, new Matrix3f(), 0.01));
        assertEquals(-10, f.force.x, 1e-4);
        assertEquals(60, f.force.y, 1e-4);
        assertEquals(0, f.force.z, 1e-4);
        assertEquals(60, f.torque.x, 1e-4);
        assertEquals(10, f.torque.y, 1e-4);
        assertEquals(0, f.torque.z, 1e-4);
    }

    private static List<BuoyancyGeometry.Point> grid(double x, double y, double z, double density, int min) {
        var result = new ArrayList<BuoyancyGeometry.Point>();
        BuoyancyGeometry.appendCube(result, new BuoyancyBoxAttr("true", density, min, 1, Vec3.ZERO),
                x, y, z, Quaternion.IDENTITY, Vector3f.ZERO, Quaternion.IDENTITY, new Transform(), 0, 0);
        return result;
    }

    @Test
    void minimumGridKeepsWeightAndDiameter() {
        for (int min : new int[]{1, 2, 3, 4, 5, 9, 16, 1024}) {
            var points = grid(1, 0.5, 1, 1, min);
            assertTrue(points.size() >= min);
            assertEquals(0.5, points.stream().mapToDouble(BuoyancyGeometry.Point::volume).sum(), 1e-12);
            for (var p : points) assertEquals(0.5, p.diameter());
        }
        assertEquals(1, grid(1, 0.5, 1, 1, 1).size());
        var pair = grid(0.25, 0.5, 1, 1, 2);
        assertEquals(2, pair.size());
        assertEquals(0.25, Math.abs(pair.getFirst().z()));
        assertEquals(4, grid(1, 0.5, 1, 1, 4).size());
        assertEquals(8, grid(4, 0.5, 0.5, 1, 4).size());
        assertThrows(IllegalArgumentException.class, () -> grid(100, 1, 100, 1, 4));
        assertThrows(IllegalArgumentException.class, () -> grid(1, 1, 1, Double.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class, () -> grid(1, 0, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> grid(1, 5000, 1, 0.0001, 1));
    }

    @Test
    void authoredRotationAndInverseCenterAreAppliedOnce() {
        var points = new ArrayList<BuoyancyGeometry.Point>();
        var q = new Quaternion(0.70710677f, 0, 0, 0.70710677f);
        var inv = new Transform(new Vector3f(1, 0, 0), new Quaternion(-q.getX(), 0, 0, q.getW()));
        var attr = new BuoyancyBoxAttr("true", 1, 4, 0.5, Vec3.ZERO);
        BuoyancyGeometry.appendCube(points, attr, 1, 1, 0.5, q, new Vector3f(0, 2, 0), q, inv, 0, 0);
        assertEquals(4, points.size());
        for (var p : points) {
            assertEquals(0.25, Math.abs(p.x() - 1), 1e-5);
            assertEquals(0.25, Math.abs(p.y()), 1e-5);
            assertEquals(-2, p.z(), 1e-5);
            assertEquals(0.5, p.diameter());
            assertEquals(0.0625, p.volume());
        }
    }

    @Test
    void uprightDraftIsIndependentOfGrid() {
        for (double d : new double[]{1, 2, 4}) {
            var points = grid(4, 1.2, 2, d, 4);
            var f = new BuoyancyForces();
            for (double draft : new double[]{-1, 0, 0.05, 0.5, 1, 1.2, 2}) {
                f.clear();
                double surface = draft - 0.6;
                for (var p : points) {
                    double low = p.y() - p.diameter() / 2, high = p.y() + p.diameter() / 2;
                    for (int k = (int)Math.floor(low); k < high; k++) {
                        if (k >= surface) continue;
                        double wet = FluidLayerBatch.wetLength(low, high, k, surface, 0);
                        f.add(p.x(), p.y(), p.z(), 1000 * p.volume() * wet / p.diameter(), Vec3.ZERO);
                    }
                }
                assertTrue(f.resolve(Quaternion.IDENTITY, GRAVITY, 4000, new Matrix3f(), 0.01));
                assertEquals(8 * Math.clamp(draft, 0, 1.2) * 9810, f.force.y, 0.02);
                assertEquals(0, f.torque.lengthSquared(), 1e-9);
            }
        }
    }

    @Test
    void boundedLayersNeverCountAnAirGapOrBiasInternalSeams() {
        assertEquals(0.125, FluidLayerBatch.wetLength(0.9, 1.3, 1, 1.125, 0));
        assertEquals(0, FluidLayerBatch.wetLength(1.2, 1.6, 1, 1.125, 0));
        assertEquals(0.05, FluidLayerBatch.wetLength(1.2, 1.6, 1, 1.125, 0.125), 1e-10);
        assertEquals(1, FluidLayerBatch.wetLength(14, 17, 15, 16, -0.125));
        double a = FluidLayerBatch.wetLength(-0.5, 0.5, -1, 0, 0);
        double b = FluidLayerBatch.wetLength(-0.5, 0.5, 0, 0.875, 0);
        assertEquals(800, a * 1000 + b * 600);
    }

    @Test
    void staticTorqueAndDampingAreSeparate() {
        var f = new BuoyancyForces();
        f.add(1, 0, 0, 10, Vec3.ZERO);
        assertTrue(f.resolve(Quaternion.IDENTITY, new Vector3f(0, -10, 0), 1, new Matrix3f(), 0.01));
        assertEquals(100, f.force.y);
        assertEquals(100, f.torque.z);
        f.clear();
        f.linear.set(1, 0, 0);
        f.angular.set(0, 0, 2);
        f.add(-1, 0, 0, 500, new Vec3(100, 100, 100));
        f.add(1, 0, 0, 500, new Vec3(100, 100, 100));
        assertTrue(f.resolve(Quaternion.IDENTITY, GRAVITY, 1, new Matrix3f(), 0.01));
        assertEquals(9810, f.force.y, 0.01);
        assertEquals(-100, f.force.x, 0.01);
        assertEquals(-200, f.torque.z, 0.01);
    }
}
