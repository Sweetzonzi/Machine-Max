package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.ThrusterSubsystemAttr;
import jme3utilities.math.MyQuaternion;
import org.jetbrains.annotations.Nullable;

/** 一台推进器的物理步工作区。分配器和交付阶段共享同一次挂点、刚体旋转和质心采样。 */
final class ThrusterMount {
    private final PhysicsLocatorSampler sampler = new PhysicsLocatorSampler();
    final Vector3f axis = new Vector3f();
    private final Vector3f lever = new Vector3f();
    private final Vector3f offset = new Vector3f();
    private final Vector3f moment = new Vector3f();
    private final Vector3f scratch = new Vector3f();
    private final Vec3d center = new Vec3d();
    private final Quaternion rotation = new Quaternion();
    @Nullable private PhysicsRigidBody body;
    private boolean assembly;
    private boolean atLocator;

    /**
     * 物理线程只在请求出力或控制器查询时准备。此时本步动画尚未混合，按最近完成的物理姿态取局部挂点，
     * 再叠加本步刚体旋转。单体的实际交付偏移是 P−B，分配器始终使用相对 C 的力臂。
     *
     * @param source 当前安装的子零件
     * @param install 安装属性
     * @param step 本步有效装配体
     * @return 施力范围与力矩均可实现时为真
     */
    boolean prepare(SubPart source, ThrusterSubsystemAttr install, AssemblyDynamics step) {
        if (!step.accepts(source)) return false;
        if (body != null) return body == source.body && (assembly || canApplyLocalMoment(body));
        if (!source.hasLocator(install.getLocator())) return false;
        assembly = install.getApplyTo() == ThrusterSubsystemAttr.ApplyTo.ASSEMBLY;
        if (assembly && !step.canTranslate()) return false;
        var local = sampler.sample(source, install.getLocator());
        if (local == null) local = source.getLocatorLocalTransform(install.getLocator());
        PhysicsRigidBody target = source.body;
        target.getPhysicsRotation(rotation);
        if (!valid(rotation) || !valid(local.getRotation()) || !Vector3f.isValidVector(local.getTranslation())) return false;
        MyQuaternion.rotate(local.getRotation(), install.getDirection().copyTo(scratch), axis);
        MyQuaternion.rotate(rotation, axis, scratch);
        float length = scratch.length();
        if (!(length > 0) || !Float.isFinite(length)) return false;
        axis.set(scratch).multLocal(1f / length);
        atLocator = install.getForceAt() == ThrusterSubsystemAttr.ForceAt.LOCATOR;
        if (atLocator) MyQuaternion.rotate(rotation, local.getTranslation(), offset);
        else offset.zero();
        lever.zero();
        if (assembly && atLocator && !computeLever(step, target)) return false;
        (assembly ? lever : offset).cross(axis, moment);
        if (!Vector3f.isValidVector(offset) || !Vector3f.isValidVector(lever) || !Vector3f.isValidVector(moment)) return false;
        if (assembly ? hasMoment() && !step.canRotate() : !canApplyLocalMoment(target)) return false;
        body = target;
        return true;
    }

    /** @return 物理线程判断本挂点是否向目标传递角冲量。 */
    private boolean hasMoment() {
        return moment.x != 0 || moment.y != 0 || moment.z != 0;
    }

    /**
     * 物理线程在预检和实际交付时分别核对单体的转动资格。
     *
     * @param target 宿主动态刚体
     * @return 无力矩或三个转轴均可响应时为真
     */
    private boolean canApplyLocalMoment(PhysicsRigidBody target) {
        if (!hasMoment()) return true;
        target.getAngularFactor(scratch);
        if (scratch.x != 1 || scratch.y != 1 || scratch.z != 1) return false;
        target.getInverseInertiaLocal(scratch);
        return Vector3f.isValidVector(scratch) && scratch.x > 0 && scratch.y > 0 && scratch.z > 0;
    }

    /**
     * 物理线程按需查询控制分配使用的整机力臂。单体施力只需要自身偏移。
     *
     * @param step 本步整机动力学
     * @param out 有效作用点相对整机质心的世界系偏移，m，姿态失效时写零
     */
    void leverArm(AssemblyDynamics step, Vector3f out) {
        if (assembly || computeLever(step, body)) out.set(lever);
        else out.zero();
    }

    /** 物理线程按双精度位置差求施力点相对整机质心的力臂。 */
    private boolean computeLever(AssemblyDynamics step, PhysicsRigidBody target) {
        if (!step.centerOffset(target.getPhysicsLocationDp(center), center)) return false;
        lever.set((float) (offset.x - center.x), (float) (offset.y - center.y), (float) (offset.z - center.z));
        return Vector3f.isValidVector(lever);
    }

    /** @return 物理线程只使用可归一化的刚体与定位器旋转，异常姿态不能进入支付。 */
    private static boolean valid(Quaternion rotation) {
        float norm = rotation.norm();
        return norm > 0 && Float.isFinite(norm);
    }

    /**
     * 物理线程交付单体偏心冲量或计入整机合计。附加挂点不进入计算。
     *
     * @param forces 本步所有设备的合计工作区
     * @param magnitude 沿单位轴的实际冲量，N·s
     * @return 输入有效且已计入本步时为真，整机交付结果在合计后确认
     */
    boolean submit(ThrusterForces forces, double magnitude) {
        if (body == null || !(magnitude >= 0 && magnitude <= Float.MAX_VALUE)) return false;
        if (magnitude == 0) return true;
        if (assembly) {
            forces.add(axis, moment, magnitude);
        } else {
            if (!canApplyLocalMoment(body)) return false;
            scratch.set(axis).multLocal((float) magnitude);
            if (!body.isActive()) body.activate();
            if (atLocator) body.applyImpulse(scratch, offset);
            else body.applyCentralImpulse(scratch);
        }
        return true;
    }

    /** @return 物理线程判断本台是否等待整机合计的交付结果。 */
    boolean usesAssembly() {
        return assembly;
    }

    /** 物理线程归还本步引用。 */
    void clear() {
        body = null;
        assembly = false;
    }
}
