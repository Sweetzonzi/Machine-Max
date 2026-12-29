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

/** 一台推进器的物理步工作区。绑定姿态只读，分配器与交付阶段共用同一次旋转和质心采样。 */
final class ThrusterMount {
    final Vector3f axis = new Vector3f();
    final Vector3f lever = new Vector3f();
    private final Vector3f offset = new Vector3f();
    private final Vector3f moment = new Vector3f();
    private final Vector3f scratch = new Vector3f();
    private final Vec3d center = new Vec3d();
    private final Quaternion rotation = new Quaternion();
    @Nullable private PhysicsRigidBody body;
    @Nullable private AssemblyDynamics group;
    @Nullable private ThrusterForces.Sum sum;
    private boolean atLocator;

    /**
     * 物理线程只在请求出力或控制器查询时准备。单体的实际交付偏移是 P−B，分配器始终使用相对 C 的力臂。
     *
     * @param source 当前安装的子零件
     * @param install 安装属性
     * @param step 本步有效装配体
     * @return 施力范围与力矩均可实现时为真
     */
    boolean prepare(SubPart source, ThrusterSubsystemAttr install, AssemblyDynamics.Step step) {
        if (body != null) return true;
        if (!source.hasLocator(install.getLocator())) return false;
        AssemblyDynamics dynamics = step.dynamics(source);
        if (dynamics == null) return false;
        var local = source.getLocatorLocalTransform(install.getLocator());
        PhysicsRigidBody target = source.body;
        target.getPhysicsRotation(rotation);
        if (!valid(rotation) || !valid(local.getRotation()) || !Vector3f.isValidVector(local.getTranslation())) return false;
        MyQuaternion.rotate(local.getRotation(), install.getDirection().copyTo(scratch), axis);
        MyQuaternion.rotate(rotation, axis, scratch);
        float length = scratch.length();
        if (!(length > 0) || !Float.isFinite(length)) return false;
        axis.set(scratch).multLocal(1f / length);
        boolean assembly = install.getApplyTo() == ThrusterSubsystemAttr.ApplyTo.ASSEMBLY;
        atLocator = install.getForceAt() == ThrusterSubsystemAttr.ForceAt.LOCATOR;
        if (atLocator) MyQuaternion.rotate(rotation, local.getTranslation(), offset);
        else offset.zero();
        if (assembly && !atLocator) lever.zero();
        else {
            dynamics.centerOffset(target.getPhysicsLocationDp(center), center);
            lever.set((float) (offset.x - center.x), (float) (offset.y - center.y), (float) (offset.z - center.z));
        }
        (assembly ? lever : offset).cross(axis, moment);
        if (!Vector3f.isValidVector(offset) || !Vector3f.isValidVector(lever) || !Vector3f.isValidVector(moment)) return false;
        if (moment.x != 0 || moment.y != 0 || moment.z != 0) {
            if (assembly) {
                if (!dynamics.canRotate()) return false;
            } else {
                target.getAngularFactor(scratch);
                if (scratch.x != 1 || scratch.y != 1 || scratch.z != 1) return false;
                target.getInverseInertiaLocal(scratch);
                if (!Vector3f.isValidVector(scratch) || !(scratch.x > 0 && scratch.y > 0 && scratch.z > 0)) return false;
            }
        }
        group = assembly ? dynamics : null;
        body = target;
        return true;
    }

    /** @return 物理线程只使用可归一化的刚体与定位器旋转，异常姿态不能进入支付。 */
    private static boolean valid(Quaternion rotation) {
        float norm = rotation.norm();
        return norm > 0 && Float.isFinite(norm);
    }

    /**
     * 物理线程交付单体偏心冲量或计入对应分量。附加挂点不进入计算。
     *
     * @param forces 本步所有设备的合计工作区
     * @param magnitude 沿单位轴的实际冲量，N·s
     * @return 输入有效且已计入本步时为真，整组的交付结果随后由 delivered 查询
     */
    boolean submit(ThrusterForces forces, double magnitude) {
        if (body == null || !(magnitude >= 0 && magnitude <= Float.MAX_VALUE)) return false;
        if (magnitude == 0) return true;
        if (group != null) {
            sum = forces.sumFor(group);
            sum.add(axis, moment, magnitude);
        } else {
            scratch.set(axis).multLocal((float) magnitude);
            if (!body.isInWorld() || !body.isDynamic()) return false;
            if (!body.isActive()) body.activate();
            if (atLocator) body.applyImpulse(scratch, offset);
            else body.applyCentralImpulse(scratch);
        }
        return true;
    }

    /** @return 物理线程在各组合并交付后读取本设备的最终结果。 */
    boolean delivered() {
        return sum == null || sum.delivered;
    }

    /** 物理线程归还本步引用。 */
    void clear() {
        body = null;
        group = null;
        sum = null;
    }
}
