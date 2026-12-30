package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;

import java.util.List;

/** 物理线程按安装序结算。所有整机喷口共用一份双精度线冲量与角冲量。 */
final class ThrusterForces {
    private final Vec3d impulse = new Vec3d();
    private final Vec3d angular = new Vec3d();
    private AssemblyDynamics dynamics;
    private boolean pending;
    private final Vector3f linear = new Vector3f();
    private final Vector3f spin = new Vector3f();
    private List<ThrusterSubsystem> devices = List.of();

    /**
     * 物理线程在控制器执行前收取待处理事件，冻结安装序。此处不读刚体。
     *
     * @param snapshot 绑定期发布的有序不可变设备列表
     * @param step 宿主本步作用域
     */
    void begin(List<ThrusterSubsystem> snapshot, AssemblyDynamics step) {
        devices = snapshot;
        dynamics = step;
        impulse.set(0, 0, 0);
        angular.set(0, 0, 0);
        pending = false;
        for (int i = 0; i < devices.size(); i++) devices.get(i).beginStep(step);
    }

    /** 物理线程在普通控制信号发布后按安装序判定剩余点火请求，申报连续功率。 */
    void preparePower() {
        for (int i = 0; i < devices.size(); i++) devices.get(i).preparePower();
    }

    /**
     * 物理线程将一台喷口的出力计入整机合计。
     *
     * @param axis 世界系单位轴
     * @param moment 单位推力绕质心的力矩臂，m
     * @param amount 沿轴冲量，N·s
     */
    void add(Vector3f axis, Vector3f moment, double amount) {
        impulse.x += axis.x * amount;
        impulse.y += axis.y * amount;
        impulse.z += axis.z * amount;
        angular.x += moment.x * amount;
        angular.y += moment.y * amount;
        angular.z += moment.z * amount;
        pending = true;
    }

    /** 物理线程在电网结算后按实供积分，整机只交付一次，单体设备独立确认。 */
    void deliver() {
        for (int i = 0; i < devices.size(); i++) devices.get(i).submit(this);
        boolean delivered = true;
        if (pending) {
            linear.set((float) impulse.x, (float) impulse.y, (float) impulse.z);
            spin.set((float) angular.x, (float) angular.y, (float) angular.z);
            delivered = dynamics.applyImpulse(linear, spin);
        }
        for (int i = 0; i < devices.size(); i++) devices.get(i).publishStep(delivered);
    }

    /** 物理线程在 finally 中解除所有借用，异常路径同样撤销未交付的预付。 */
    void end() {
        for (int i = 0; i < devices.size(); i++) devices.get(i).endStep();
        devices = List.of();
        dynamics = null;
    }
}
