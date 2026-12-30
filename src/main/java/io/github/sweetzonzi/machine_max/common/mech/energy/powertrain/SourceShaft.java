package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.RotaryGraph;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/** 随动力源实例迁移的轴速。物理线程独占转子，主线程只读最近一次发布的角速度。 */
public final class SourceShaft {
    private static final String OMEGA = "shaft_omega";
    private final double inertia;
    private volatile double speed;
    private RotaryGraph.Rotor rotor;
    private boolean pristine = true;

    /**
     * 主线程设置动力源的惯量与初速。物理线程装图时校验惯量，异常只影响所属分量。
     * @param inertia 当前型号的转动惯量，单位 kg·m²，须为有限正数
     * @param initialSpeed 有符号的绝对角速度，单位 rad/s，非有限值按静止处理
     */
    public SourceShaft(double inertia, double initialSpeed) {
        this.inertia = inertia;
        speed = Double.isFinite(initialSpeed) ? initialSpeed : 0;
    }

    /**
     * 主线程和物理线程读取动力源状态。
     * @return 带符号的绝对角速度，单位 rad/s，首次求解前为初值或存档值
     */
    public double speed() { return speed; }

    /**
     * 物理线程限制阻力矩，避免内阻在一个子步内把轴拉到反转。
     * @param drag 当前转速对应的内阻，单位 N·m
     * @param dt 正的物理步长，单位 s
     * @return 应从驱动矩中扣除的有符号阻力矩，单位 N·m
     */
    public double limitDrag(double drag, double dt) {
        return limitDrag(speed, drag, dt);
    }

    /** 指定试算轴速，阻力在一个子步内最多将该转子减至静止。 */
    public double limitDrag(double omega, double drag, double dt) {
        return Math.copySign(Math.min(Math.abs(drag), Math.abs(omega) * inertia / dt), omega);
    }

    /**
     * 物理线程推进无机械连接的散件。换装期间有图持有转子时只接受图的读回。
     * @param torque 本步净扭矩，单位 N·m
     * @param dt 正的物理步长，单位 s
     */
    public void advanceFree(double torque, double dt) {
        if (rotor != null && rotor.isAttached()) return;
        double next = speed + torque * dt / inertia;
        if (dt > 0 && inertia > 0 && Double.isFinite(next)) {
            pristine = false;
            speed = next;
            rotor = null;
        }
    }

    /**
     * 主线程在首次装图前恢复轴速。字段缺失或无效时保留构造初值。
     * @param data 动力源子系统数据
     */
    public void load(CompoundTag data) {
        if (!data.contains(OMEGA, Tag.TAG_DOUBLE) || rotor != null) return;
        double value = data.getDouble(OMEGA);
        if (Double.isFinite(value)) {
            speed = value;
            pristine = false;
        }
    }

    /**
     * 主线程保存轴速，惯量由当前子系统属性提供。
     * @param data 写入轴速的子系统数据
     */
    public void save(CompoundTag data) {
        data.putDouble(OMEGA, speed);
    }

    /** 物理线程首次创建直连轴时从静止起动。已恢复或已步进的转子保留实速。 */
    void startAtRest() {
        if (pristine && rotor == null) speed = 0;
    }

    /**
     * 物理线程在首次装图时创建转子，换图时复用。
     * @return 该动力源持有的转子，惯量无效时抛出参数异常
     */
    RotaryGraph.Rotor rotor() {
        if (rotor == null) rotor = new RotaryGraph.Rotor(inertia, speed);
        return rotor;
    }

    /** 物理线程在求解成功后发布轴速，包括本步中途拆下的动力源。 */
    void capture() {
        pristine = false;
        speed = rotor.absoluteOmega();
    }
}
