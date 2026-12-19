package io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy;

import cn.solarmoon.spark_core.molang.MolangContextRegistry;
import cn.solarmoon.spark_core.molang.runtime.MolangExpression;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.physics.terrain.SectionFluidIndex;
import cn.solarmoon.spark_core.util.FluidCollisionUtil;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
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
    private final int minHeight, maxHeight;
    private final MechMolangContext context;
    private final MolangExpression[] conditions;
    private final boolean[] enabled, logged;
    private final Vec3d position = new Vec3d();
    private final Quaternion rotation = new Quaternion();
    private final Vector3f arm = new Vector3f(), gravity = new Vector3f();
    private final Matrix3f inverseInertia = new Matrix3f();
    private final BuoyancyForces forces = new BuoyancyForces();

    // Spark 按输入数组长度遍历。满批至多 64 项，尾批取能容纳它的最小二次幂。
    private final double[][] batches;
    private final int[] ids;
    private final float[] surfaces;
    private final double[] bottom, top, area, damping;
    private final float[] rx, ry, rz;
    private int pending;
    private int cx, sy, cz;
    private SectionFluidIndex index;
    private boolean checked;
    private double lastMass, lastX, lastY, lastZ;
    private Object lastAssembly;

    public BuoyancyHandler(SubPart owner) {
        this.owner = owner;
        minHeight = owner.level.getMinBuildHeight();
        maxHeight = owner.level.getMaxBuildHeight();
        geometry = owner.attr.getBuoyancyGeometry();
        int size = geometry.boxes.size();
        enabled = new boolean[size];
        logged = new boolean[size];
        conditions = new MolangExpression[size];
        MechMolangContext evaluator = null;
        for (int i = 0; i < size; i++) {
            var box = geometry.boxes.get(i);
            String source = box.attr().condition().trim();
            if (source.isEmpty() || source.equalsIgnoreCase("true")) {
                enabled[i] = true;
            } else {
                try {
                    if (evaluator == null) evaluator = new MechMolangContext(owner.part);
                    conditions[i] = MolangContextRegistry.compile(source, evaluator);
                } catch (Exception ex) {
                    logCondition(i, ex);
                }
            }
        }
        context = evaluator;
        int capacity = Math.min(64, Integer.highestOneBit(geometry.maxQueries - 1) << 1);
        batches = new double[Integer.numberOfTrailingZeros(capacity) + 1][];
        for (int i = 0; i < batches.length; i++) batches[i] = new double[3 << i];
        ids = new int[capacity];
        surfaces = new float[capacity];
        bottom = new double[capacity];
        top = new double[capacity];
        area = new double[capacity];
        damping = new double[capacity];
        rx = new float[capacity];
        ry = new float[capacity];
        rz = new float[capacity];
    }

    private void logCondition(int i, Exception ex) {
        if (logged[i]) return;
        logged[i] = true;
        var box = geometry.boxes.get(i);
        MachineMax.LOGGER.error("浮力盒 {} / {} / {} 条件 {} 执行失败，关闭该盒。{}",
                owner.part.name, owner.name, box.name(), box.attr().condition(), ex.getMessage());
    }

    private boolean updateConditions() {
        boolean any = false;
        for (int i = 0; i < enabled.length; i++) {
            if (conditions[i] != null) {
                try {
                    context.reset(owner.part, 0);
                    double result = conditions[i].evaluate(context);
                    enabled[i] = Double.isFinite(result) && result > 0;
                } catch (Exception ex) {
                    enabled[i] = false;
                    logCondition(i, ex);
                }
            }
            any |= enabled[i];
        }
        return any;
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
        if (updateConditions()) {
            body.getPhysicsLocationDp(position);
            if (!Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z)) return;
            if (mayContainFluid(level)) {
                body.getPhysicsRotation(rotation);
                double norm = MyQuaternion.lengthSquared(rotation);
                if (!(norm > 0 && Double.isFinite(norm))) return;
                body.getLinearVelocity(forces.linear);
                body.getAngularVelocity(forces.angular);
                if (!Vector3f.isValidVector(forces.linear) || !Vector3f.isValidVector(forces.angular)) return;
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
        if (!forces.resolve(gravity, body.getMass(), inverseInertia, 1d / level.getTps())) return;
        if (forces.force.lengthSquared() > 0) body.applyCentralForce(forces.force);
        if (forces.torque.lengthSquared() > 0) body.applyTorque(forces.torque);
    }

    /** 保守包围盒完全干燥时省去逐点变换。跨度大的盒直接走按点查询，限制空区段扫描。 */
    private boolean mayContainFluid(PhysicsLevel level) {
        double r = geometry.reach();
        if (position.y + r < minHeight || position.y - r >= maxHeight) return false;
        int x0 = (int) Math.floor(position.x - r) >> 4, x1 = (int) Math.floor(position.x + r) >> 4;
        int y0 = (int) Math.floor(position.y - r) >> 4, y1 = (int) Math.floor(position.y + r) >> 4;
        int z0 = (int) Math.floor(position.z - r) >> 4, z1 = (int) Math.floor(position.z + r) >> 4;
        if ((x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 8) return true;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    var section = level.getTerrainManager().getSectionByCoords(x, z, y);
                    if (section != null && section.getFluidIndex() != null) return true;
                }
            }
        }
        return false;
    }

    private void sample(PhysicsLevel level) {
        cx = Integer.MIN_VALUE;
        pending = 0;
        for (int b = 0; b < enabled.length; b++) {
            if (!enabled[b]) continue;
            var box = geometry.boxes.get(b);
            for (int i = 0; i < box.points().size(); i++) {
                var p = box.points().get(i);
                arm.set(p.x(), p.y(), p.z());
                MyQuaternion.rotate(rotation, arm, arm);
                double x = position.x + arm.x, y = position.y + arm.y, z = position.z + arm.z;
                int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
                double low = y - p.diameter() * 0.5, high = y + p.diameter() * 0.5;
                int start = Math.max(minHeight, (int) Math.floor(low));
                int end = Math.min(maxHeight, (int) Math.ceil(high));
                for (int layer = start; layer < end; layer++) {
                    if (cx != (bx >> 4) || sy != (layer >> 4) || cz != (bz >> 4)) {
                        cx = bx >> 4;
                        sy = layer >> 4;
                        cz = bz >> 4;
                        var section = level.getTerrainManager().getSectionByCoords(cx, cz, sy);
                        // 缺失区段本步无贡献。纯水区段无需碰撞形状或激活状态。
                        index = section == null ? null : section.getFluidIndex();
                    }
                    if (index == null || !index.hasColumn((bx & 15) + ((bz & 15) << 4))) continue;
                    int n = pending++;
                    double[] xyz = batches[batches.length - 1];
                    xyz[3*n] = x;
                    xyz[3*n + 1] = layer;
                    xyz[3*n + 2] = z;
                    bottom[n] = low;
                    top[n] = high;
                    area[n] = p.volume() / p.diameter();
                    damping[n] = box.attr().linearDamping();
                    rx[n] = arm.x;
                    ry[n] = arm.y;
                    rz[n] = arm.z;
                    if (pending == ids.length) flush(level);
                }
            }
        }
        if (pending > 0) flush(level);
        index = null;
    }

    private void flush(PhysicsLevel level) {
        int count = pending;
        pending = 0;
        double[] xyz = batches[Integer.SIZE - Integer.numberOfLeadingZeros(count - 1)];
        if (xyz.length < ids.length * 3) {
            System.arraycopy(batches[batches.length - 1], 0, xyz, 0, 3 * count);
        }
        for (int slot = count * 3; slot < xyz.length; slot += 3) {
            System.arraycopy(xyz, slot - 3, xyz, slot, 3);
        }
        if (level.sampleFluidBatch(xyz, ids, surfaces) == 0) return;
        // 命中数与有效下标无关，负 ID 查属性会得到默认水，必须先过滤。
        for (int i = 0; i < count; i++) {
            if (ids[i] < 0 || !Float.isFinite(surfaces[i])) continue;
            var fluid = FluidCollisionUtil.INSTANCE.getFluidPhysicsData(ids[i]);
            if (!fluid.getBuoyancyEnabled() || !(fluid.getDensity() > 0)
                    || !Float.isFinite(fluid.getDensity()) || !Float.isFinite(fluid.getSurfaceBias())) continue;
            double length = BuoyancyForces.wetLength(bottom[i], top[i], (int)xyz[3*i+1], surfaces[i], fluid.getSurfaceBias());
            if (length > 0) forces.add(rx[i], ry[i], rz[i], area[i] * length * fluid.getDensity(), damping[i]);
        }
    }
}
