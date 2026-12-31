package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotaryGraph;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import org.jetbrains.annotations.Nullable;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

/**
 * 一个物理世界的动力图。物理线程在关节增删后 prepare，写入命令，推进一个 Bullet 子步后 finish。
 * 调用方须先移交滚动驱动权。接线在主线程发布，轴和图由物理线程持有。
 */
public final class PowertrainWorld implements AutoCloseable {
    private final PhysicsSpace space;
    private final Vector3f angularFactor = new Vector3f();
    private SubsystemController[] controllers = {};
    private PowertrainWiring[] snapshots = {};
    private Map<Key, Shaft> index = Map.of();
    private Shaft[] shafts = {};
    private PowertrainGraph[] active = {};
    private Map<Key, State> states = Map.of();
    private final Set<Key> duplicates = new HashSet<>();
    private long generation;
    private long worldStep;
    private boolean previewEnabled;

    /** 为没有驾驶输入的车辆也开启试算。此开关不影响驾驶权限。 */
    public void setShiftPreviewEnabled(boolean enabled) { previewEnabled = enabled; }

    private final IdentityHashMap<SubsystemController, PowertrainFrame> byOwner = new IdentityHashMap<>();
    private PowertrainFrame[] frames = {};
    private boolean prepared;
    private boolean wiringChanged;
    private boolean vehicles;
    private double dt;

    /**
     * 物理线程在 Spark 完成本步关节任务后采样指令。电池先按全车需求分配，再由各连通分量提交约束。
     * @param owners 本步完成了控制器更新的载具
     * @param stepSeconds Bullet 传入的子步时长，秒
     */
    public void submitVehicles(List<SubsystemController> owners, double stepSeconds) {
        if (prepared) throw new IllegalStateException("Previous substep unfinished");
        if (!(stepSeconds > 0) || !Double.isFinite(stepSeconds)) throw new IllegalArgumentException("Invalid substep");
        vehicles = true;
        dt = stepSeconds;
        for (int i = 0; i < owners.size(); ++i) {
            var mounts = owners.get(i).powertrain().mounts();
            for (int j = 0; j < mounts.size(); ++j) {
                if (mounts.get(j).system instanceof TrackDriverSubsystem track) track.sampleDriveControl();
            }
        }
        prepare(owners, Set.of());
        for (var shaft : shafts) {
            if (shaft.graph != null && shaft.system() instanceof MotorSubsystem motor)
                motor.requestTraction(shaft.grid(), shaft.cut);
        }
        for (var owner : controllers) owner.energyGrid.reserveTraction(dt);
        for (var shaft : shafts) {
            switch (shaft.system()) {
                case TransmissionSubsystem diff -> diff.sampleLock();
                case EngineSubsystem engine when shaft.graph != null -> engine.driveShaft(shaft, dt, shaft.cut);
                case MotorSubsystem motor when shaft.graph != null -> motor.driveShaft(shaft, shaft.grid(), dt);
                // 转向伺服独立于滚动轴。轮驱停用时也要清掉目标速度，未绑定的制动行由 brake 忽略。
                case WheelDriverSubsystem wheel when shaft.current() -> shaft.brake(wheel.updateSteeringAndBrakes());
                case TrackDriverSubsystem track when shaft.graph != null -> shaft.brake(track.brakeDemand());
                default -> { }
            }
        }
        for (var graph : active) graph.engage(dt);
    }

    /** @param space 本物理线程拥有的双精度顺序冲量世界 */
    public PowertrainWorld(PhysicsSpace space) {
        if (!RotaryGraph.isSupported(space)) throw new UnsupportedOperationException("Rotary ABI 2 required");
        this.space = space;
    }

    /**
     * 物理线程登记本步齐全的控制器。后续集合不变时可以直接调用无参 prepare。
     * @param owners 已交出滚动驱动权的控制器，建议复用列表或集合
     * @param broken 按部件和输出槽寻址的断轴集合，每步重新检查
     */
    public void prepare(Collection<SubsystemController> owners, Set<Outlet> broken) {
        if (prepared) throw new IllegalStateException("Previous substep unfinished");
        if (!sameOwners(owners)) {
            controllers = new LinkedHashSet<>(owners).toArray(SubsystemController[]::new);
            snapshots = new PowertrainWiring[controllers.length];
            wiringChanged = true;
        }
        prepare(broken);
    }

    /** 物理线程，沿用已登记控制器，本步没有断轴。 */
    public void prepare() { prepare(Set.of()); }

    /**
     * 物理线程，沿用已登记控制器。每步检查握手代次、挡位、损坏和真实关节。
     * @param broken 本步断轴集合，支持原地更新
     */
    public void prepare(Set<Outlet> broken) {
        if (prepared) throw new IllegalStateException("Previous substep unfinished");
        if (wiringChanged || !current()) refreshWiring();
        boolean changed = wiringChanged;
        for (Shaft shaft : shafts) {
            boolean selection = vehicles && shaft.selectOutputs(index);
            shaft.refresh(space, broken, angularFactor);
            shaft.dirty |= selection;
            changed |= shaft.dirty;
        }
        // 主线程可能在读取两个控制器之间移交同一部件。此时只隔离发生变化的安装。
        if (changed) checkConflicts();
        if (vehicles && current()) {
            for (var shaft : shafts)
                if (shaft.system() instanceof GearboxSubsystem gear) gear.beginDriveStep();
            for (var frame : frames) frame.control(dt);
            for (var shaft : shafts) {
                if (shaft.system() instanceof GearboxSubsystem gear && shaft.current()) {
                    shaft.commitGear(gear, dt);
                    changed |= shaft.dirty;
                }
            }
        }
        if (!current()) {
            for (Shaft shaft : shafts) if (!shaft.current()) {
                shaft.available = State.WAITING;
                shaft.dirty = changed = true;
            }
        }
        if (changed) replace();
        for (PowertrainGraph graph : active) graph.begin();
        prepared = true;
    }

    private boolean sameOwners(Collection<SubsystemController> owners) {
        if (owners.size() != controllers.length) return false;
        if (owners instanceof List<?> list) {
            for (int i = 0; i < controllers.length; ++i) if (list.get(i) != controllers[i]) return false;
        } else {
            for (var controller : controllers) if (!owners.contains(controller)) return false;
        }
        return true;
    }

    private boolean current() {
        for (int i = 0; i < controllers.length; ++i)
            if (controllers[i].powertrain() != snapshots[i]) return false;
        return true;
    }

    private void refreshWiring() {
        Map<Key, Shaft> next = new LinkedHashMap<>();
        duplicates.clear();
        for (int i = 0; i < controllers.length; ++i) {
            SubsystemController owner = controllers[i];
            PowertrainWiring wiring = snapshots[i] = owner.powertrain();
            for (var mount : wiring.mounts()) {
                if (next.containsKey(mount.key)) {
                    duplicates.add(mount.key);
                    continue;
                }
                Shaft shaft = index.get(mount.key);
                if (shaft == null || !shaft.matches(mount))
                    shaft = new Shaft(mount.key, mount.kind, mount.outputs);
                shaft.attach(owner, wiring, mount);
                next.put(mount.key, shaft);
            }
        }
        index = next;
        frames = new PowertrainFrame[controllers.length];
        for (int i = 0; i < controllers.length; i++) {
            var previous = byOwner.get(controllers[i]);
            if (previous != null && previous.matches(snapshots[i], index)) {
                frames[i] = previous;
                byOwner.remove(controllers[i]);
            } else frames[i] = new PowertrainFrame(controllers[i], snapshots[i], index);
        }
        for (var stale : byOwner.values()) stale.invalidate();
        byOwner.clear();
        for (int i = 0; i < controllers.length; i++) byOwner.put(controllers[i], frames[i]);
        shafts = next.values().toArray(Shaft[]::new);
        wiringChanged = true;
    }

    private void checkConflicts() {
        Map<PhysicsRigidBody, Shaft> wheels = new IdentityHashMap<>();
        for (Shaft shaft : shafts) {
            shaft.conflict = duplicates.contains(shaft.key);
            if (shaft.joint == null || shaft.available != State.READY) continue;
            var other = wheels.put(shaft.joint.getBodyB(), shaft);
            if (other != null) other.conflict = shaft.conflict = true;
        }
    }

    private void replace() {
        var circuit = new ShaftCircuit(index.values());
        Map<Key, State> status = new HashMap<>(circuit.states());
        List<PowertrainGraph> create = new ArrayList<>();
        List<PowertrainGraph> next = new ArrayList<>();
        Set<PowertrainGraph> retire = new LinkedHashSet<>(Arrays.asList(active));
        for (var group : circuit.components()) {
            var old = group.getFirst().graph;
            if (old != null && old.matches(group)) {
                next.add(old);
                retire.remove(old);
                continue;
            }
            try {
                create.add(new PowertrainGraph(group));
            } catch (IllegalArgumentException malformed) {
                io.github.sweetzonzi.machine_max.MachineMax.LOGGER.error(
                        "Invalid rotary component {}: {}", group, malformed.getMessage());
                // 退化或超限的传动关系不接入。真实转子和独立制动仍各自有效。
                for (var shaft : group) {
                    status.put(shaft.key, State.INVALID);
                    if (shaft.kind == Kind.AXLE || shaft.kind == Kind.SOURCE)
                        create.add(new PowertrainGraph(List.of(shaft)));
                }
            }
        }
        if (!create.isEmpty() || !retire.isEmpty()) {
            var installed = RotaryGraph.replace(space, retire.stream().map(g -> g.solver).toArray(RotaryGraph[]::new),
                    create.stream().map(g -> g.builder).toArray(RotaryGraph.Builder[]::new));
            for (var graph : retire) graph.detach();
            ++generation;
            for (int i = 0; i < installed.length; ++i) create.get(i).attach(installed[i], generation);
            next.addAll(create);
            active = next.toArray(PowertrainGraph[]::new);
        }
        states = Map.copyOf(status);
        wiringChanged = false;
    }

    /** 物理线程借用最近完成的子步，换宿主或接线失效时返回空。 */
    public @Nullable PowertrainFrame lastSolved(SubsystemController owner) {
        var frame = byOwner.get(owner);
        return frame != null && frame.current() ? frame : null;
    }

    /** @return 包含断路和等待原因的当前接线状态 */
    public Map<Key, State> states() { return states; }

    /**
     * @param key 稳定安装键
     * @return 物理线程的轴对象，安装不存在时为空。结构握手后按键重新取得
     */
    public @Nullable Shaft shaft(Key key) { return index.get(key); }

    /** @return 本步求解器状态，包括休眠和跨岛失败。未提交或未完成时为空 */
    public @Nullable RotaryGraph.Status status(Key key) {
        Shaft shaft = index.get(key);
        return shaft == null || shaft.graph == null ? null : shaft.graph.status();
    }

    /**
     * 物理线程施加本步源矩和折到源端的变速箱离合容量。
     * @param key 动力源
     * @param torque 净源矩，N·m
     * @param capacity 离合限矩，N·m
     */
    public void drive(Key key, double torque, double capacity) {
        if (!prepared) throw new IllegalStateException("No prepared substep");
        Shaft shaft = index.get(key);
        if (shaft != null) shaft.drive(torque, capacity);
    }

    /**
     * @param actuator 制动、离合或差速锁，后者的槽名在对应分动箱内寻址
     * @param nm 本步折算到原机构的限矩，N·m。断开行忽略命令
     */
    public void limit(Actuator actuator, double nm) {
        if (!prepared) throw new IllegalStateException("No prepared substep");
        Shaft shaft = index.get(actuator.key());
        if (shaft != null && shaft.graph != null) shaft.graph.limit(actuator, nm);
    }

    /** 物理线程只发布本步有效结果。结构变化时保留求解后的转子角速度，丢弃过期反馈。 */
    public void finish() {
        if (!prepared) throw new IllegalStateException("No prepared substep");
        prepared = false;
        for (var graph : active) graph.finish();
        worldStep++;
        for (var frame : frames) frame.capture(worldStep, vehicles ? dt : Double.NaN, states);
        if (!vehicles) {
            for (var frame : frames) frame.observe(false);
            return;
        }
        vehicles = false;
        for (var shaft : shafts) {
            // 已求解但途中换车的转子也要向预留它的电网结算，业务读数只发布给有效代次。
            if (shaft.system() instanceof MotorSubsystem motor && shaft.graph != null
                    && shaft.graph.status() == RotaryGraph.Status.SOLVED)
                motor.settleTraction(shaft.grid(), dt);
            if (!shaft.valid()) continue;
            if (shaft.system() instanceof TrackDriverSubsystem track)
                track.reportDrive((shaft.impulse() + shaft.graph.impulse(shaft.control)) / dt);
            if (PowertrainTrace.isEnabled()) {
                var system = shaft.system();
                PowertrainTrace.log(system.getLevel(), system.physicsTickCount, 1, "shaft",
                        "{} kind={} omega={} impulse={} torque={} clutch={}",
                        shaft.key, shaft.kind, shaft.omega(), shaft.impulse(), shaft.appliedTorque(), shaft.clutchLimit());
            }
        }
        for (var owner : controllers) owner.energyGrid.settleTraction(dt);
        boolean observe = previewEnabled || PowertrainTrace.isEnabled();
        for (var frame : frames) frame.observe(observe);
    }

    /** @return 物理线程可读的轴，读数只在本步有效，未求解或失效时返回空 */
    public @Nullable Shaft reading(Key key) {
        Shaft shaft = index.get(key);
        return shaft != null && shaft.valid() ? shaft : null;
    }

    /** @return 原机构有符号冲量，单位 N·m·s。无有效行时为 NaN */
    public double impulse(Actuator actuator) {
        Shaft shaft = index.get(actuator.key());
        return shaft == null || shaft.graph == null ? Double.NaN : shaft.graph.impulse(actuator);
    }

    @Override
    public void close() {
        if (active.length != 0) RotaryGraph.replace(space,
                Arrays.stream(active).map(g -> g.solver).toArray(RotaryGraph[]::new));
        for (var graph : active) graph.detach();
        active = new PowertrainGraph[0];
        controllers = new SubsystemController[0];
        for (var frame : frames) frame.invalidate();
        frames = new PowertrainFrame[0];
        byOwner.clear();
        snapshots = new PowertrainWiring[0];
        shafts = new Shaft[0];
        index = Map.of();
        states = Map.of();
        duplicates.clear();
        prepared = vehicles = wiringChanged = false;
    }
}
