package io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import jme3utilities.math.MyQuaternion;

/**
 * 每个显式声明排水体积的服务端刚体各持有一个实例。
 * 构造期编译条件，入世后所有可变状态由物理线程独占。流体 ID 只在当前批次有效。
 */
public final class BuoyancyHandler {
    private final SubPart owner;
    private final BuoyancyGeometry geometry;
    private final FluidLayerBatch fluid;
    private final BuoyancyConditions boxes;
    private final Vec3d position = new Vec3d();
    private final Quaternion rotation = new Quaternion();
    private final Vector3f arm = new Vector3f(), gravity = new Vector3f();
    private final Matrix3f inverseInertia = new Matrix3f();
    private final BuoyancyForces forces = new BuoyancyForces();

    private boolean checked;
    private double lastMass, lastX, lastY, lastZ;
    private Object lastAssembly;

    public BuoyancyHandler(SubPart owner) {
        this.owner = owner;
        boxes = new BuoyancyConditions(owner);
        geometry = boxes.geometry;
        fluid = new FluidLayerBatch(owner.level.getMinBuildHeight(), owner.level.getMaxBuildHeight(), geometry.pointCount());
    }

    /** 服务端物理线程，在 Bullet 积分和子零件休眠短路前调用。 */
    public void prePhysicsTick() {
        var body = owner.body;
        var assembly = owner.part.assembly;
        if (!body.isInWorld() || !body.isDynamic() || owner.part.usesReducedGravity()
                || assembly instanceof VehicleCore vehicle && (vehicle.isWaitingForTerrain() || vehicle.isPhysicsFrozen())) {
            checked = false;
            return;
        }
        PhysicsLevel level = owner.getPhysicsLevel();
        boolean active = body.isActive();
        if (!active && checked && assembly == lastAssembly
                && (owner.physicsTickCount + owner.getId()) % Math.max(1, level.getTps() / 5) != 0) return;
        forces.clear();
        if (boxes.update()) {
            body.getPhysicsLocationDp(position);
            if (!Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z)) return;
            if (fluid.mayContainFluid(level, position, geometry.reach())) {
                body.getPhysicsRotation(rotation);
                double norm = MyQuaternion.lengthSquared(rotation);
                if (!(norm > 0 && Double.isFinite(norm))) return;
                body.getLinearVelocity(forces.linear);
                body.getAngularVelocity(forces.angular);
                if (!Vector3f.isValidVector(forces.linear) || !Vector3f.isValidVector(forces.angular)) return;
                MyQuaternion.rotateInverse(rotation, forces.linear, forces.linear);
                MyQuaternion.rotateInverse(rotation, forces.angular, forces.angular);
                sample(level);
            }
        }
        // 水退或空腔关闭时，即使本步的合力为零也要唤醒刚体。
        boolean changed = lastMass != forces.mass || lastX != forces.mx || lastY != forces.my || lastZ != forces.mz;
        lastMass = forces.mass;
        lastX = forces.mx;
        lastY = forces.my;
        lastZ = forces.mz;
        checked = true;
        lastAssembly = assembly;
        if (!active) {
            if (!changed) return;
            body.activate();
        }
        if (!(forces.mass > 0)) return;
        level.getWorld().getGravity(gravity);
        body.getInverseInertiaWorld(inverseInertia);
        if (!forces.resolve(rotation, gravity, body.getMass(), inverseInertia, 1d / level.getTps())) return;
        if (forces.force.lengthSquared() > 0) body.applyCentralForce(forces.force);
        if (forces.torque.lengthSquared() > 0) body.applyTorque(forces.torque);
    }

    /**
     * 物理线程先采集世界坐标的湿长，再按同一顺序在局部坐标中累计力和力矩。
     * @param level 子零件所在物理世界
     */
    private void sample(PhysicsLevel level) {
        fluid.begin();
        int slot = 0;
        for (int b = 0; b < boxes.enabled.length; b++) {
            if (!boxes.enabled[b]) continue;
            var points = geometry.boxes.get(b).points();
            for (int i = 0; i < points.size(); i++) {
                var p = points.get(i);
                arm.set(p.x(), p.y(), p.z());
                MyQuaternion.rotate(rotation, arm, arm);
                double y = position.y + arm.y, radius = p.diameter() * 0.5;
                fluid.sample(level, slot++, position.x + arm.x, position.z + arm.z, y - radius, y + radius);
            }
        }
        fluid.finish(level);
        slot = 0;
        for (int b = 0; b < boxes.enabled.length; b++) {
            if (!boxes.enabled[b]) continue;
            var box = geometry.boxes.get(b);
            var damping = box.attr().linearDamping();
            for (int i = 0; i < box.points().size(); i++) {
                double density = fluid.density(slot++);
                if (density <= 0) continue;
                var p = box.points().get(i);
                forces.add(p.x(), p.y(), p.z(), p.volume() * density, damping);
            }
        }
    }
}
