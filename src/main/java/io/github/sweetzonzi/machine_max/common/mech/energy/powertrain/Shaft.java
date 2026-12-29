package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotaryGraph;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;

import java.util.List;
import java.util.Set;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring.*;

/**
 * 物理线程独占的轴。持有当前绑定、有效速比及最近一步的读数。
 * 控制器完成结构握手后按安装键重新寻址。保存跨步历史时应复制数值。
 */
public final class Shaft {
    final Key key;
    final Kind kind;
    List<Output> outputs;
    private final Outlet[] outlets;
    final Actuator control;

    // 几何安装与当前输出路径分别判断。断路的源仍能保留独立转子。
    State available = State.READY, connection = State.READY;
    double ratio = 1;
    boolean conflict, dirty;
    private Mount mount;
    private SubsystemController owner;
    private PowertrainWiring snapshot;
    PhysicsRigidBody body;
    New6Dof joint;
    SourceShaft source;
    RotaryGraph.Rotor rotor;

    PowertrainGraph graph;
    RotaryGraph.Port port;
    int controlRow = -1;
    private double omega, impulse;
    private long generation, step;
    private boolean valid;

    Shaft(Key key, Kind kind, List<Output> outputs) {
        this.key = key;
        this.kind = kind;
        this.outputs = List.copyOf(outputs);
        this.control = new Actuator(key, "");
        outlets = new Outlet[outputs.size()];
        for (int i = 0; i < outlets.length; ++i) outlets[i] = new Outlet(key, outputs.get(i).slot);
    }

    // 重新发布相同声明时保留轴对象及其求解器。跨接路径按最新快照验证。
    boolean matches(Mount next) {
        if (mount.system != next.system || kind != next.kind || outputs.size() != next.outputs.size()) return false;
        for (int i = 0; i < outputs.size(); ++i) {
            var a = outputs.get(i);
            var b = next.outputs.get(i);
            if (!a.slot.equals(b.slot) || a.ratio != b.ratio || !java.util.Objects.equals(a.target, b.target))
                return false;
        }
        return true;
    }

    void attach(SubsystemController owner, PowertrainWiring snapshot, Mount mount) {
        this.owner = owner;
        this.snapshot = snapshot;
        this.mount = mount;
        outputs = mount.outputs;
        body = mount.system.getSubPart().body;
    }

    boolean current() { return owner.powertrain() == snapshot; }

    // 等待地形时 VehicleCore 把转动系数归零，刚体仍然在世界里。原生图要求完整角响应。
    private static boolean ready(PhysicsRigidBody body, PhysicsSpace space, Vector3f factor) {
        if (!body.hasAssignedNativeObject() || body.spaceId() != space.nativeId() || !body.isDynamic()) return false;
        body.getAngularFactor(factor);
        return factor.x == 1 && factor.y == 1 && factor.z == 1;
    }

    boolean refresh(PhysicsSpace space, Set<Outlet> cuts, Vector3f factor) {
        valid = false;
        var oldJoint = joint;
        double oldRatio = ratio;
        State oldAvailability = available, oldConnection = connection;
        available = sample(space, factor);
        connection = isCut(cuts) ? State.BROKEN : State.READY;
        for (int i = 0; i < outlets.length && available == State.READY && connection == State.READY; ++i)
            connection = outputs.get(i).check(space);
        dirty = oldAvailability != available || oldConnection != connection || oldJoint != joint
                || Double.compare(oldRatio, ratio) != 0;
        return dirty;
    }

    boolean isCut(Set<Outlet> cuts) {
        if (!cuts.isEmpty()) for (Outlet outlet : outlets) if (cuts.contains(outlet)) return true;
        return false;
    }

    private State sample(PhysicsSpace space, Vector3f factor) {
        AbstractSubsystem s = mount.system;
        joint = null;
        if (s.isDestroyed() || s.getSubPart().isDestroyed()) return State.BROKEN;
        if (!ready(body, space, factor)) return State.WAITING;
        switch (kind) {
            case AXLE -> {
                if (mount.hub == null) return State.INVALID;
                if (mount.peer == null) return State.OPEN;
                New6Dof j = PowertrainWiring.joint(space, mount.hub, mount.peer);
                if (j == null || !ready(j.getBodyB(), space, factor)) return State.WAITING;
                if (j.getBodyA() != body || j.getBodyB() != mount.peer.subPart.body) return State.INVALID;
                var motor = j.getRotationMotor(0);
                if (motor.isMotorEnabled() || motor.isSpringEnabled()
                        || motor.get(MotorParam.LowerLimit) <= motor.get(MotorParam.UpperLimit))
                    return State.INVALID;
                joint = j;
            }
            case SOURCE -> {
                if (rotor != null) return State.READY;
                try {
                    if (s instanceof EngineSubsystem engine) {
                        source = engine.shaft;
                        rotor = source.bind(body, engine.attr.staticAttribute.inertia, engine.getRotSpeed());
                    } else {
                        var motor = (MotorSubsystem) s;
                        source = motor.shaft;
                        rotor = source.bind(body, motor.attr.staticAttribute.inertia, motor.getRotSpeed());
                    }
                } catch (IllegalArgumentException invalidRotor) {
                    return State.INVALID;
                }
            }
            case GEAR -> {
                var gear = (GearboxSubsystem) s;
                int i = gear.getCurrentGear();
                if (i < 0 || i >= gear.gearRatios.length) return State.INVALID;
                ratio = gear.gearRatios[i];
                if (!gear.isClutched() || gear.isShifting() || ratio == 0) return State.OPEN;
            }
        }
        return State.READY;
    }

    void unbind() {
        valid = false;
        graph = null;
        port = null;
        controlRow = -1;
    }

    void publish(double speed, double delivered) {
        generation = graph.generation;
        step = graph.solver.step();
        omega = speed;
        impulse = delivered;
        valid = true;
    }

    /** @return 当前物理步是否已完成且结果仍属于该安装 */
    public boolean valid() { return valid; }
    /** @return 有效的图安装代次 */
    public long generation() { requireReading(); return generation; }
    /** @return 有效的 Bullet 子步号 */
    public long step() { requireReading(); return step; }
    /** @return 相对安装体的端速，单位 rad/s */
    public double omega() { requireReading(); return omega; }
    /** @return 实际端的净约束冲量或中间轴的机构行冲量，单位 N·m·s */
    public double impulse() { requireReading(); return impulse; }

    private void requireReading() {
        if (!valid) throw new IllegalStateException("No current shaft reading");
    }

    /**
     * 物理线程在 prepare 后施加本步源矩，脱开时只驱动自由转子。
     * @param torque 净源矩，N·m
     * @param capacity 源端离合限矩，N·m
     */
    public void drive(double torque, double capacity) {
        if (kind != Kind.SOURCE) throw new IllegalArgumentException("Expected source");
        if (graph == null) return;
        if (!graph.accepting) throw new IllegalStateException("No prepared substep");
        if (controlRow >= 0) graph.limit(controlRow, capacity);
        graph.solver.torque(port, torque);
    }

    /**
     * 物理线程在 prepare 后施加本步机械制动。
     * @param capacity 制动限矩，N·m
     */
    public void brake(double capacity) {
        if (kind != Kind.AXLE) throw new IllegalArgumentException("Expected axle");
        if (graph != null) graph.limit(controlRow, capacity);
    }

    @Override
    public String toString() {
        return key + (valid ? " step=" + step + " omega=" + omega + " impulse=" + impulse : " unavailable");
    }
}
