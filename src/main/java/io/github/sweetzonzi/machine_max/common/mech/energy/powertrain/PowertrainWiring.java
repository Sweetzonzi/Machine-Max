package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.New6Dof;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import org.jetbrains.annotations.Nullable;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

/**
 * 主线程在装配体握手后冻结寻址结果。物理线程只读槽位、连接器对和已捕获的子系统，
 * 不遍历会被拆装改写的子零件表。接线本身不持有关节，重建关节后可原地恢复。
 */
public final class PowertrainWiring {
    public static final PowertrainWiring EMPTY = new PowertrainWiring(List.of());

    /** 一个输出槽。target 是最终消费者，route 按跨接顺序成对保存插座及其对端。 */
    public static final class Output {
        public final String slot;
        public final @Nullable Key target;
        public final double ratio;
        public final State state;
        private final AbstractConnector[] route;

        Output(String slot, @Nullable Key target, double ratio, State state, List<AbstractConnector> route) {
            this.slot = slot;
            this.target = target;
            this.ratio = ratio;
            this.state = state;
            this.route = route.toArray(AbstractConnector[]::new);
        }

        State check(PhysicsSpace space) {
            if (state != State.READY) return state;
            for (int i = 0; i < route.length; i += 2)
                if (joint(space, route[i], route[i + 1]) == null) return State.WAITING;
            return State.READY;
        }
    }

    /** 只读安装声明。缺少对端时保留输出槽和轮毂。 */
    public static final class Mount {
        public final Key key;
        public final AbstractSubsystem system;
        public final Kind kind;
        public final List<Output> outputs;
        public final @Nullable AbstractConnector hub;
        final @Nullable AbstractConnector peer;

        private Mount(AbstractSubsystem system, Kind kind, List<Output> outputs, @Nullable AbstractConnector hub) {
            this.key = key(system);
            this.system = system;
            this.kind = kind;
            this.outputs = List.copyOf(outputs);
            this.hub = hub;
            this.peer = hub == null ? null : hub.attachedConnector;
        }
    }

    // 校验当前关节与捕获的连接器对。按物理空间身份比较，避免每步装箱 nativeId。
    static @Nullable New6Dof joint(PhysicsSpace space, AbstractConnector socket, AbstractConnector peer) {
        if (socket.attachedConnector != peer || peer.attachedConnector != socket
                || socket.subPart.part.assembly != peer.subPart.part.assembly) return null;
        New6Dof j = socket.joint;
        if (j == null || peer.joint != j || !j.hasAssignedNativeObject() || j.getPhysicsSpace() != space
                || !j.isEnabled()) return null;
        var a = socket.subPart.body;
        var b = peer.subPart.body;
        if (!a.hasAssignedNativeObject() || !b.hasAssignedNativeObject()
                || a.spaceId() != space.nativeId() || b.spaceId() != space.nativeId()) return null;
        return j.getBodyA() == a && j.getBodyB() == b || j.getBodyB() == a && j.getBodyA() == b ? j : null;
    }

    private final List<Mount> mounts;

    private PowertrainWiring(List<Mount> mounts) { this.mounts = List.copyOf(mounts); }

    /** @return 按稳定键排序的只读安装列表 */
    public List<Mount> mounts() { return mounts; }

    /**
     * @param system 已安装的子系统
     * @return 随部件实例迁移的安装键
     */
    public static Key key(AbstractSubsystem system) {
        SubPart host = system.getSubPart();
        return new Key(host.part.uuid, host.name, system.name);
    }

    /**
     * 主线程，锁定在一次结构握手的成员范围内。支持多个源指向同一消费者。
     * @param members 当前装配体的全部成员
     * @return 新代次的可发布快照
     */
    public static PowertrainWiring capture(Set<AbstractSubsystem> members) {
        List<Mount> mounts = new ArrayList<>();
        for (AbstractSubsystem s : members) {
            List<Output> outputs = new ArrayList<>();
            Kind kind;
            AbstractConnector hub = null;
            SubPart host = s.getSubPart();
            switch (s) {
                case EngineSubsystem engine -> {
                    kind = Kind.SOURCE;
                    outputs.add(resolve(host, engine.attr.powerOutputTarget, 1, members));
                }
                case MotorSubsystem motor -> {
                    kind = Kind.SOURCE;
                    outputs.add(resolve(host, motor.attr.powerOutputTarget, 1, members));
                }
                case GearboxSubsystem gear -> {
                    kind = Kind.GEAR;
                    outputs.add(resolve(host, gear.attr.powerOutputTarget, 1, members));
                }
                case TransmissionSubsystem box -> {
                    kind = Kind.DIFFERENTIAL;
                    new TreeMap<>(box.attr.powerOutputs).forEach((slot, ratio) ->
                            outputs.add(resolve(host, slot, ratio, members)));
                }
                case WheelDriverSubsystem wheel -> {
                    kind = Kind.AXLE;
                    hub = wheel.connector;
                }
                case TrackDriverSubsystem track -> {
                    kind = Kind.AXLE;
                    hub = track.connector;
                }
                default -> { continue; }
            }
            mounts.add(new Mount(s, kind, outputs, hub));
        }
        mounts.sort(Comparator.comparing(m -> m.key));
        return new PowertrainWiring(mounts);
    }

    private static Output resolve(SubPart host, String slot, double ratio, Set<AbstractSubsystem> members) {
        String name = slot;
        List<AbstractConnector> hops = new ArrayList<>();
        Set<AbstractConnector> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        State reason = State.OPEN;
        while (name != null && !name.isEmpty()) {
            AbstractSubsystem local = host.findOwnSubsystem(name);
            if (local instanceof GearboxSubsystem || local instanceof TransmissionSubsystem
                    || local instanceof WheelDriverSubsystem || local instanceof TrackDriverSubsystem) {
                if (members.contains(local)) return new Output(slot, key(local), ratio, State.READY, hops);
                reason = State.INVALID;
                break;
            }
            AbstractConnector socket = host.connectors.get(name);
            if (socket == null || !visited.add(socket)) {
                reason = socket == null ? State.INVALID : State.CYCLE;
                break;
            }
            AbstractConnector peer = socket.attachedConnector;
            if (peer == null) break;
            hops.add(socket);
            hops.add(peer);
            if (peer.attachedConnector != socket || host.part.assembly != peer.subPart.part.assembly) {
                reason = State.WAITING;
                break;
            }
            host = peer.subPart;
            name = peer.attr.powerTarget;
        }
        return new Output(slot, null, ratio, reason, hops);
    }
}
