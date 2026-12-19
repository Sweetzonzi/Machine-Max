package io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy;

import com.jme3.math.Matrix3f;
import com.jme3.math.Vector3f;

/** 单刚体、单物理步复用的排水质量、一阶矩和阻尼累加器。所有力臂均相对质心，按世界轴表示。 */
final class BuoyancyForces {
    final Vector3f linear = new Vector3f(), angular = new Vector3f();
    final Vector3f force = new Vector3f(), torque = new Vector3f();
    private final Vector3f tmp = new Vector3f();
    double mass, mx, my, mz;
    private double fx, fy, fz, tx, ty, tz;

    void clear() {
        mass = mx = my = mz = fx = fy = fz = tx = ty = tz = 0;
    }

    // Spark 给出同种液体在区段内的段顶。只给部分填充的顶层加偏置，避免满层之间出现缝隙。
    static double wetLength(double bottom, double top, int layer, double surface, double bias) {
        double end = layer + 1d;
        double h = surface >= end ? end : Math.min(end, surface + bias);
        return Math.max(0, Math.min(top, h) - Math.max(bottom, layer));
    }

    void add(double x, double y, double z, double displacedMass, double damping) {
        mass += displacedMass;
        mx += displacedMass * x;
        my += displacedMass * y;
        mz += displacedMass * z;
        if (damping == 0) return;
        // 点速度 = 质心速度 + 角速度叉乘力臂。按排水质量加权，采样加密不放大阻尼。
        double k = -damping * displacedMass;
        double dx = k * (linear.x + angular.y * z - angular.z * y);
        double dy = k * (linear.y + angular.z * x - angular.x * z);
        double dz = k * (linear.z + angular.x * y - angular.y * x);
        fx += dx;
        fy += dy;
        fz += dz;
        tx += y * dz - z * dy;
        ty += z * dx - x * dz;
        tz += x * dy - y * dx;
    }

    /** 仅缩放阻尼，使独立阻尼冲量不越过动能最小点。静浮力按牛顿输出。 */
    boolean resolve(Vector3f gravity, double bodyMass, Matrix3f inverseInertia, double dt) {
        double power = fx * linear.x + fy * linear.y + fz * linear.z
                + tx * angular.x + ty * angular.y + tz * angular.z;
        double scale = 0;
        if (power < 0) {
            tmp.set((float) tx, (float) ty, (float) tz);
            inverseInertia.mult(tmp, torque);
            double curvature = (fx * fx + fy * fy + fz * fz) / bodyMass
                    + tx * torque.x + ty * torque.y + tz * torque.z;
            if (curvature > 0) scale = Math.min(1, -power / (dt * curvature));
        }
        force.set((float) (fx * scale - mass * gravity.x), (float) (fy * scale - mass * gravity.y),
                (float) (fz * scale - mass * gravity.z));
        torque.set((float) (tx * scale + mz * gravity.y - my * gravity.z),
                (float) (ty * scale + mx * gravity.z - mz * gravity.x),
                (float) (tz * scale + my * gravity.x - mx * gravity.y));
        return Vector3f.isValidVector(force) && Vector3f.isValidVector(torque);
    }
}
