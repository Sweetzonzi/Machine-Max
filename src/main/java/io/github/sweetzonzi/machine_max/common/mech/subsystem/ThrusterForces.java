package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** 物理线程按发布的安装序结算。每个连通组使用一份双精度合计，离开求解前回调即归还全部引用。 */
final class ThrusterForces {
    static final class Sum {
        private final Vec3d impulse = new Vec3d();
        private final Vec3d angular = new Vec3d();
        private AssemblyDynamics group;
        boolean delivered;

        void add(Vector3f axis, Vector3f moment, double amount) {
            impulse.x += axis.x * amount;
            impulse.y += axis.y * amount;
            impulse.z += axis.z * amount;
            angular.x += moment.x * amount;
            angular.y += moment.y * amount;
            angular.z += moment.z * amount;
        }
    }

    private final IdentityHashMap<AssemblyDynamics, Sum> byGroup = new IdentityHashMap<>();
    private final ArrayList<Sum> pool = new ArrayList<>();
    private final Vector3f linear = new Vector3f();
    private final Vector3f spin = new Vector3f();
    private List<ThrusterSubsystem> devices = List.of();

    /**
     * 物理线程在控制器执行前收取待处理事件，冻结安装序。此处不读刚体。
     *
     * @param snapshot 绑定期发布的有序不可变设备列表
     * @param step 宿主本步作用域
     */
    void begin(List<ThrusterSubsystem> snapshot, AssemblyDynamics.Step step) {
        devices = snapshot;
        for (int i = 0; i < devices.size(); i++) devices.get(i).beginStep(step);
    }

    /** 物理线程在普通控制信号发布后按安装序判定剩余点火请求，申报连续功率。 */
    void preparePower() {
        for (int i = 0; i < devices.size(); i++) devices.get(i).preparePower();
    }

    /**
     * 物理线程取得组的可复用合计。按首台设备的安装顺序交付，不依赖映射的迭代序。
     *
     * @param group 本步连通分量
     * @return 线冲量和角冲量累加器
     */
    Sum sumFor(AssemblyDynamics group) {
        Sum sum = byGroup.get(group);
        if (sum == null) {
            int index = byGroup.size();
            if (index == pool.size()) pool.add(new Sum());
            sum = pool.get(index);
            sum.group = group;
            sum.impulse.set(0, 0, 0);
            sum.angular.set(0, 0, 0);
            sum.delivered = false;
            byGroup.put(group, sum);
        }
        return sum;
    }

    /** 物理线程在电网结算后按实供积分，向 Bullet 每组交付一次，再发布设备反馈。 */
    void deliver() {
        for (int i = 0; i < devices.size(); i++) devices.get(i).submit(this);
        for (int i = 0; i < byGroup.size(); i++) {
            Sum sum = pool.get(i);
            linear.set((float) sum.impulse.x, (float) sum.impulse.y, (float) sum.impulse.z);
            spin.set((float) sum.angular.x, (float) sum.angular.y, (float) sum.angular.z);
            sum.delivered = sum.group.applyImpulse(linear, spin);
        }
        for (int i = 0; i < devices.size(); i++) devices.get(i).publishStep();
    }

    /** 物理线程在 finally 中解除所有借用，异常路径同样丢弃未消费命令。 */
    void end() {
        for (int i = 0; i < devices.size(); i++) devices.get(i).endStep();
        devices = List.of();
        for (int i = 0; i < byGroup.size(); i++) pool.get(i).group = null;
        if (!byGroup.isEmpty()) byGroup.clear();
    }
}
