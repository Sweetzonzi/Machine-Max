package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.RotaryGraph;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.simsilica.mathd.Vec3d;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/** 动力源的绝对自旋角动量随安装实例迁移。主线程只接触最近一次完整读回的标量。 */
public final class SourceShaft {
    private static final String MOMENTUM = "shaft_momentum";
    private volatile double saved = Double.NaN;
    private RotaryGraph.Rotor rotor;

    /** 主线程，构造后、首次装图前从该子系统的存档恢复。@param data 子系统数据 */
    public void load(CompoundTag data) {
        double value = data.contains(MOMENTUM, Tag.TAG_DOUBLE) ? data.getDouble(MOMENTUM) : Double.NaN;
        saved = Double.isFinite(value) ? value : Double.NaN;
    }

    /** 主线程，未使用联合求解的旧车辆不写额外状态。@param data 子系统数据 */
    public void save(CompoundTag data) {
        double value = saved;
        if (Double.isFinite(value)) data.putDouble(MOMENTUM, value);
    }

    /** @return 最近一次完成物理步的角动量，尚无状态时为 NaN */
    public double momentum() { return saved; }

    // 只有首次接管旧路径时才从相对转速和安装体角速度初始化。默认自旋轴为安装体局部 +X。
    RotaryGraph.Rotor bind(PhysicsRigidBody host, double inertia, double relativeSpeed) {
        if (rotor == null) {
            double initial = saved;
            if (!Double.isFinite(initial)) {
                Vec3d axis = host.getPhysicsRotationDp(null).mult(new Vec3d(1, 0, 0));
                initial = inertia * (relativeSpeed + axis.dot(host.getAngularVelocityDp(null)));
            }
            rotor = new RotaryGraph.Rotor(inertia, initial);
        }
        return rotor;
    }

    void capture() {
        saved = rotor.momentum();
    }
}
