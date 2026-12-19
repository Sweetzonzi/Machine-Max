package io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy;

import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyQuaternion;
import net.minecraft.world.phys.Vec3;

/** 单刚体、单物理步复用的排水质量、一阶矩和阻尼累加器。点速度、力臂和阻尼均在质心局部系计算。 */
final class BuoyancyForces {
    final Vector3f linear = new Vector3f(), angular = new Vector3f();
    final Vector3f force = new Vector3f(), torque = new Vector3f();
    private final Vector3f tmp = new Vector3f();
    double mass, mx, my, mz;
    private double fx, fy, fz, tx, ty, tz;

    void clear() {
        mass = mx = my = mz = fx = fy = fz = tx = ty = tz = 0;
    }

    /**
     * 物理线程累加静力的一阶矩和三轴点速度阻尼。
     * @param x 局部力臂 X，米
     * @param y 局部力臂 Y，米
     * @param z 局部力臂 Z，米
     * @param displacedMass 排水质量，千克
     * @param damping 局部三轴非负阻尼系数，单位 s⁻¹
     */
    void add(double x, double y, double z, double displacedMass, Vec3 damping) {
        mass += displacedMass;
        mx += displacedMass * x;
        my += displacedMass * y;
        mz += displacedMass * z;
        double dx = -displacedMass * damping.x * (linear.x + angular.y * z - angular.z * y);
        double dy = -displacedMass * damping.y * (linear.y + angular.z * x - angular.x * z);
        double dz = -displacedMass * damping.z * (linear.z + angular.x * y - angular.y * x);
        fx += dx;
        fy += dy;
        fz += dz;
        tx += y * dz - z * dy;
        ty += z * dx - x * dz;
        tz += x * dy - y * dx;
    }

    /**
     * 物理线程将合力和力矩转回世界系。阻尼冲量止于动能最小点，静浮力始终反向于重力。
     * @param rotation 局部到世界的刚体旋转
     * @param gravity 世界重力加速度，m/s²
     * @param bodyMass 刚体质量，千克
     * @param inverseInertia 世界逆惯量
     * @param dt 物理步长，秒
     * @return 输出的世界力和力矩均有限时为真
     */
    boolean resolve(Quaternion rotation, Vector3f gravity, double bodyMass, Matrix3f inverseInertia, double dt) {
        double power = fx * linear.x + fy * linear.y + fz * linear.z
                + tx * angular.x + ty * angular.y + tz * angular.z;
        torque.set((float) tx, (float) ty, (float) tz);
        MyQuaternion.rotate(rotation, torque, torque);
        double scale = 0;
        if (power < 0) {
            inverseInertia.mult(torque, tmp);
            double curvature = (fx * fx + fy * fy + fz * fz) / bodyMass + torque.dot(tmp);
            if (curvature > 0) scale = Math.min(1, -power / (dt * curvature));
        }
        force.set((float) (fx * scale), (float) (fy * scale), (float) (fz * scale));
        MyQuaternion.rotate(rotation, force, force);
        force.set((float) (force.x - mass * gravity.x), (float) (force.y - mass * gravity.y),
                (float) (force.z - mass * gravity.z));
        tmp.set((float) mx, (float) my, (float) mz);
        MyQuaternion.rotate(rotation, tmp, tmp);
        torque.multLocal((float) scale).addLocal(tmp.crossLocal(gravity.x, gravity.y, gravity.z).negateLocal());
        return Vector3f.isValidVector(force) && Vector3f.isValidVector(torque);
    }
}
