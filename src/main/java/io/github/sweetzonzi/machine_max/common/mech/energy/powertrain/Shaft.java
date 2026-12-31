package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotaryGraph;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring.*;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

/**
 * 物理线程独占的轴。持有当前绑定、有效速比及最近一步的读数。
 * 控制器完成结构握手后按安装键重新寻址。保存跨步历史时应复制数值。
 */
public final class Shaft {
    final Key key;
    final Kind kind;
    List<Output> outputs;
    List<Output> installed;
    boolean branched, limited;
    Shaft freeRoot;
    int freeEnd = -1;
    double hold;
    private final Outlet[] outlets;
    final State[] edges;
    int portIndex = -1;
    double startSpeed, request;
    double spinUpTorque;
    boolean creep;
    GearboxSubsystem inputClutch;
    double inputRatio;
    double opening, energy, priorSpeed;
    final Actuator control;

    // 几何安装与当前输出路径分别判断。断路的源仍能保留独立转子。
    State available = State.READY, connection = State.READY;
    double ratio = 1;
    boolean conflict, dirty, gearReady, inhibit, cut;
    float command;
    private Mount mount;
    private SubsystemController owner;
    private PowertrainWiring snapshot;
    PhysicsRigidBody body;
    New6Dof joint;
    SourceShaft source;

    PowertrainGraph graph;
    RotaryGraph.Port port;
    int controlRow = -1;
    private double omega, impulse;
    private long generation, step;
    private boolean valid;
    private boolean[] released;
    double driveTorque, clutchLimit;

    AbstractSubsystem system() { return mount.system; }
    EnergyGrid grid() { return owner.energyGrid; }
    double lastSpeed() { return omega; }

    /** @return 物理线程本步转子净输入矩，N·m，不含传动反力。 */
    public double appliedTorque() { requireReading(); return driveTorque; }
    /** @return 物理线程本步变速箱离合上限，折到源端，单位 N·m。直连或断路返回零。 */
    public double clutchLimit() { requireReading(); return clutchLimit; }

    /** 物理线程试算和提交共用同一输入离合，直连源没有摩擦容量。
     * @param speed 实际或候选转速，rad/s
     * @param net 净源矩，N·m
     * @param dt 正的物理步长，s
     * @param sync 同步加速矩，N·m
     * @return 归属于该输入的容量，N·m，刚接返回零
     */
    double clutchRequest(double speed, double net, double dt, double sync) {
        if (inputClutch == null) return 0;
        if (system() instanceof EngineSubsystem engine)
            return inputClutch.clutchCapacity(engine, speed, net, dt, sync, creep);
        // 共轴助力电机的净矩由同一副离合传递。
        return Math.abs(net);
    }

    void capDrive(double capacity) {
        clutchLimit = controlRow < 0 || inputClutch == null ? 0 : capacity;
        if (controlRow >= 0 && inputClutch != null) graph.limit(controlRow, capacity);
    }

    // 履带转向离合分离时，分动机构仅驱动接合侧。断轴和失绑保留完整接线，由拓扑判定故障。
    boolean selectOutputs(Map<Key, Shaft> index) {
        if (outlets.length == 0 || kind == Kind.RIGID || kind == Kind.DRIVE || kind == Kind.STEERING) return false;
        boolean changed = false;
        for (int i = 0; i < outlets.length; ++i) {
            Key target = mount.outputs.get(i).target;
            var next = target == null ? null : index.get(target);
            boolean open = next != null && next.system() instanceof TrackDriverSubsystem drive
                    && drive.isDriveUsable() && drive.isActive() && !drive.steeringEngaged();
            if (open && released == null) released = new boolean[outlets.length];
            if (released != null && released[i] != open) {
                released[i] = open;
                changed = true;
            }
        }
        if (changed) {
            var connected = new ArrayList<Output>();
            for (int i = 0; i < outlets.length; ++i) if (!released[i]) connected.add(mount.outputs.get(i));
            outputs = List.copyOf(connected);
        }
        return changed;
    }

    boolean released(int slot) { return released != null && released[slot]; }

    Shaft(Key key, Kind kind, List<Output> outputs) {
        this.key = key;
        this.kind = kind;
        this.outputs = installed = List.copyOf(outputs);
        this.control = new Actuator(key, "");
        outlets = new Outlet[outputs.size()];
        edges = new State[outlets.length];
        Key owner = key.steering() ? new Key(key.part(), key.subPart(), key.slot()) : key;
        for (int i = 0; i < outlets.length; ++i) outlets[i] = new Outlet(owner, outputs.get(i).slot);
    }

    // 重新发布相同声明时保留轴对象及其求解器。跨接路径按最新快照验证。
    boolean matches(Mount next) {
        if (mount.system != next.system || kind != next.kind || mount.outputs.size() != next.outputs.size()
                || branched != next.branched || inputClutch != next.inputClutch || inputRatio != next.inputRatio) return false;
        for (int i = 0; i < mount.outputs.size(); ++i) {
            var a = mount.outputs.get(i);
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
        inputClutch = mount.inputClutch;
        inputRatio = mount.inputRatio;
        outputs = installed = mount.outputs;
        branched = mount.branched;
        limited = kind == Kind.DIFFERENTIAL && mount.system instanceof TransmissionSubsystem diff
                && (diff.attr.staticAttribute.lockable || diff.attr.staticAttribute.limitedSlipTorque > 0);
        released = null;
        body = mount.system.getSubPart().body;
    }

    boolean current() { return owner.powertrain() == snapshot; }

    // 等待地形时 VehicleCore 保留世界内的刚体并把转动系数归零。原生图要求完整角响应。
    private static boolean ready(PhysicsRigidBody body, PhysicsSpace space, Vector3f factor) {
        if (!body.hasAssignedNativeObject() || body.spaceId() != space.nativeId() || !body.isDynamic()) return false;
        body.getAngularFactor(factor);
        return factor.x == 1 && factor.y == 1 && factor.z == 1;
    }

    /**
     * 物理线程重置本步指令并采样挂载状态。
     * @param space 当前物理世界
     * @param cuts 本步断开的输出槽
     * @param factor 读取刚体角因子的工作向量
     */
    void refresh(PhysicsSpace space, Set<Outlet> cuts, Vector3f factor) {
        valid = false;
        driveTorque = clutchLimit = request = hold = 0;
        spinUpTorque = 0;
        opening = energy = 0;
        gearReady = cut = creep = false;
        command = 0;
        inhibit = mount.system instanceof GearboxSubsystem box && box.isProtectionOpen();
        priorSpeed = omega;
        var oldJoint = joint;
        double oldRatio = ratio;
        State oldAvailability = available, oldConnection = connection;
        available = sample(space, factor);
        startSpeed = kind == Kind.SOURCE && source != null ? source.speed() : Double.NaN;
        connection = isCut(cuts) ? State.BROKEN : State.READY;
        boolean edgeChanged = false;
        for (int i = 0; i < outlets.length; ++i) {
            State state = !cuts.isEmpty() && cuts.contains(outlets[i]) ? State.BROKEN
                    : mount.outputs.get(i).check(space);
            State effective = state == State.READY && released != null && released[i] ? State.OPEN : state;
            edgeChanged |= effective != edges[i];
            edges[i] = effective;
            if (available == State.READY && connection == State.READY)
                connection = state;
        }
        if (kind == Kind.RIGID) connection = State.READY;
        dirty = (kind == Kind.RIGID || limited) && edgeChanged || oldAvailability != available || oldConnection != connection || oldJoint != joint
                || Double.compare(oldRatio, ratio) != 0;
    }

    /** 接线与关节已经采样，只更新本步实际接合的比率。 */
    void commitGear(GearboxSubsystem gear, double dt) {
        gear.commitDriveStep(dt, inhibit);
        if (!gearReady) return;
        double selected = gear.engagedRatio();
        if (Double.compare(ratio, selected) == 0) return;
        dirty = true;
        ratio = selected;
        available = ratio == 0 ? State.OPEN : State.READY;
        if (edges.length == 1 && connection == State.READY && available == State.READY) connection = edges[0];
    }

    boolean isCut(Set<Outlet> cuts) {
        if (!cuts.isEmpty()) for (Outlet outlet : outlets) if (cuts.contains(outlet)) return true;
        return false;
    }

    private State sample(PhysicsSpace space, Vector3f factor) {
        AbstractSubsystem s = mount.system;
        joint = null;
        if (s.isDestroyed() || s.getSubPart().isDestroyed()) return State.BROKEN;
        if (kind != Kind.SOURCE && !s.isActive()) return State.OPEN;
        if (!ready(body, space, factor)) return State.WAITING;
        switch (kind) {
            case AXLE -> {
                if (mount.hub == null) return State.INVALID;
                if (mount.peer == null) return State.OPEN;
                if (mount.peer.subPart.isDestroyed()) return State.BROKEN;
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
                source = s instanceof EngineSubsystem engine ? engine.shaft : ((MotorSubsystem) s).shaft;
                try {
                    if (s instanceof EngineSubsystem engine && inputClutch == null && !mount.branched && !snapshot.axlesOf(engine).isEmpty())
                        source.startAtRest();
                    source.rotor();
                } catch (IllegalArgumentException invalidRotor) {
                    return State.INVALID;
                }
            }
            case GEAR -> {
                var gear = (GearboxSubsystem) s;
                int i = gear.getCurrentGear();
                if (i < 0 || i >= gear.gearRatios.length) return State.INVALID;
                gearReady = true;
                ratio = gear.engagedRatio();
                if (ratio == 0) return State.OPEN;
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
    /** @return 动力源为绝对角速度，车轮为相对轮毂的角速度，中间轴按传动比折算，单位 rad/s */
    public double omega() { requireReading(); return omega; }
    /** @return 实际端的净约束冲量或中间轴的机构行冲量，单位 N·m·s */
    public double impulse() { requireReading(); return impulse; }

    private void requireReading() {
        if (!valid) throw new IllegalStateException("No current shaft reading");
    }

    /**
     * 物理线程在 prepare 后施加本步源矩，脱开时只驱动自由转子。
     * @param torque 净源矩，N·m
     * @param opening 有符号驾驶开度，范围 [-1, 1]
     * @param energy 本步供电预算，J，内燃机为零
     */
    public void apply(double torque, double opening, double energy) {
        if (kind != Kind.SOURCE) throw new IllegalArgumentException("Expected source");
        if (graph == null) return;
        if (!graph.accepting) throw new IllegalStateException("No prepared substep");
        this.opening = opening;
        this.energy = energy;
        driveTorque = torque;
        graph.solver.torque(port, torque);
    }

    /**
     * 物理线程台架显式指定变速箱离合容量。直连轴只接受净源矩。
     * @param torque 净源矩，N·m
     * @param capacity 折到源轴的变速箱离合容量，N·m
     */
    public void drive(double torque, double capacity) {
        apply(torque, 0, 0);
        request = capacity;
        capDrive(capacity);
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
