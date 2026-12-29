package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import cn.solarmoon.spark_core.physics.terrain.climb.ClimbRange;
import cn.solarmoon.spark_core.physics.terrain.climb.ClimbWall;
import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig;
import io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.WheelAssembly;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.HashSet;
import java.util.Set;

import static io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.CLIMB_LIFT_CONTACT_BLEND;
import static io.github.sweetzonzi.machine_max.probe.FourWheelTorqueRig.CLIMB_LIFT_PENETRATION;
import static java.lang.Math.*;

/**
 * 单级硬质地形。Z≥0 的地面为 y=0，Z<0 为连续高台。用解析方块列代替区段快照。
 * 轮面按 SubPart 的扫描时序取样，交给 Spark 的爬升算法和 MM 的接触分派。
 * 球心即轮体质心，车身不参与地形碰撞，摩擦与滚阻使用四轮台架的固定值。
 */
public final class SteppedTerrainFixture implements FourWheelTorqueRig.TerrainContact {
    private static final int RADIUS = 3;
    private final FourWheelTorqueRig rig;
    private final float height, limit, dt, erpRate;
    private final Scan[] scans = {new Scan(), new Scan(), new Scan(), new Scan()};
    public int fields, supports, pads, walls, lowEdges, raw;
    public boolean touchedRiser;

    private static final class Scan {
        final LocalHeightField field = new LocalHeightField(RADIUS);
        final Set<BlockPos> blocks = new HashSet<>();
        int prevX = Integer.MIN_VALUE, prevZ = Integer.MIN_VALUE;
        float bottom;
    }

    public SteppedTerrainFixture(FourWheelTorqueRig rig, float height, float limit) {
        this.rig = rig;
        this.height = height;
        this.limit = limit;
        dt = rig.config.dt();
        erpRate = rig.space.getSolverInfo().contactErp() / dt;
    }

    private double topAt(BlockPos p) {
        double top = p.getZ() < 0 ? height : 0;
        return p.getY() < top ? min(p.getY() + 1.0, top) : Double.NaN;
    }

    private boolean hasSide(BlockPos p, Direction face, Vector3f c) {
        double top = topAt(p);
        if (!Double.isFinite(top) || c.y < p.getY() || c.y > top) return false;
        float across = face.getAxis() == Direction.Axis.X ? c.z - p.getZ() : c.x - p.getX();
        return across >= 0 && across <= 1;
    }

    public void prepare(int tick) {
        for (WheelAssembly w : rig.wheels) {
            Scan scan = scans[w.id.ordinal()];
            var center = w.body.getPhysicsLocation(null);
            var v = w.body.getLinearVelocity(null);
            float r = w.radius;
            scan.bottom = center.y - r;
            int cx = (int) floor(center.x), cz = (int) floor(center.z);
            if (cx != scan.prevX || cz != scan.prevZ || tick % 100 == 0) {
                int by = (int) floor(scan.bottom);
                scan.field.setOrigin(cx - RADIUS, cz - RADIUS);
                for (int x = 0; x <= 2 * RADIUS; x++) {
                    for (int z = 0; z <= 2 * RADIUS; z++) {
                        // LocalHeightField.sampleColumn 的七层窗口，硬质实心柱的最高可见面。
                        float top = cz + z - RADIUS < 0 ? height : 0;
                        if (top <= by - 2)
                            scan.field.setColumn(x, z, LocalHeightField.SurfaceType.NONE, Float.NEGATIVE_INFINITY);
                        else
                            scan.field.setColumn(x, z, LocalHeightField.SurfaceType.HARD, min(top, by + 5));
                    }
                }
                scan.field.smooth();
                scan.prevX = cx;
                scan.prevZ = cz;
            }
            scan.blocks.clear();
            var range = new ClimbRange(scan.bottom, limit);
            int x0 = (int) floor(center.x - r + min(0, v.x * .1f));
            int z0 = (int) floor(center.z - r + min(0, v.z * .1f));
            int x1 = (int) ceil(center.x + r + max(0, v.x * .1f));
            int z1 = (int) ceil(center.z + r + max(0, v.z * .1f));
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) range.collect(x, z, this::topAt, scan.blocks);
            }
        }
    }

    @Override
    public boolean apply(WheelAssembly wheel, boolean wheelIsA, PhysicsCollisionObject terrain, long id) {
        var scan = scans[wheel.id.ordinal()];
        var center = wheel.body.getPhysicsLocation(null);
        float radius = wheel.radius;
        var n = new Vector3f();
        ManifoldPoints.getNormalWorldOnB(id, n);
        if (!wheelIsA) n.negateLocal();
        Vector3f a = new Vector3f(), b = new Vector3f();
        ManifoldPoints.getPositionWorldOnA(id, a);
        ManifoldPoints.getPositionWorldOnB(id, b);
        var wheelPoint = wheelIsA ? a : b;
        var groundPoint = wheelIsA ? b : a;
        boolean raised = terrain.nativeId() != rig.ground.nativeId();
        if (raised) touchedRiser = true;
        // 本试具的唯一非等高棱在 z=0，支撑面两侧的高差即台阶高度。
        boolean low = raised && n.y >= .7f && abs(n.x) + abs(n.z) >= .02f
                && abs(n.z) > abs(n.x) && abs(groundPoint.z) <= .05f && height <= 1f / 16f;
        if (low) lowEdges++;
        // 合并箱体的竖面和顶面一律取实体内侧的格子，地板固定为 -1 层。
        int y = raised ? Math.clamp((int) floor(wheelPoint.y), 0, (int) ceil(height) - 1) : -1;
        int z = (int) floor(wheelPoint.z);
        if (raised) z = min(z, -1);
        var pos = new BlockPos((int) floor(wheelPoint.x), y, z);
        var wall = ClimbWall.find(pos, center, wheel.body.getLinearVelocity(null), radius,
                scan.bottom, limit, dt, CLIMB_LIFT_PENETRATION, scan.blocks, this::topAt, this::hasSide);
        if (wall != null) {
            walls++;
            var point = center.subtract(wall.normal().mult(radius));
            ManifoldPoints.setAppliedImpulse(id, 0);
            ManifoldPoints.setAppliedImpulseLateral1(id, 0);
            ManifoldPoints.setAppliedImpulseLateral2(id, 0);
            ManifoldPoints.setNormalWorldOnB(id, wheelIsA ? wall.normal() : wall.normal().negate());
            ManifoldPoints.setDistance1(id, -wall.penetration());
            ManifoldPoints.setPositionWorldOnA(id, point);
            ManifoldPoints.setPositionWorldOnB(id, point);
            ManifoldPoints.setCombinedRestitution(id, 0);
            return false;
        }
        if (!scan.blocks.contains(pos)) {
            raw++;
            return false;
        }
        var field = scan.field.solveContact(center, radius, wheelPoint);
        var response = CollisionHandler.applyGroundContact(id, wheelIsA, n, field,
                true, low, center, radius, wheel.body, erpRate);
        switch (response) {
            case HEIGHT_FIELD -> fields++;
            case SUPPORT -> supports++;
            case PAD -> {
                // 与 handleTerrainCollision 中的球形轮面作用点一致。
                pads++;
                center.y -= radius;
                center.x += (wheelPoint.x - center.x) * CLIMB_LIFT_CONTACT_BLEND;
                center.y += (wheelPoint.y - center.y) * CLIMB_LIFT_CONTACT_BLEND;
                center.z += (wheelPoint.z - center.z) * CLIMB_LIFT_CONTACT_BLEND;
                ManifoldPoints.setPositionWorldOnA(id, center);
                ManifoldPoints.setPositionWorldOnB(id, center);
                return true;
            }
            default -> raw++;
        }
        return false;
    }
}
