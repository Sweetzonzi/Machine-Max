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
    public static final PowertrainWiring EMPTY = new PowertrainWiring(List.of(), List.of());

    /** 一个输出槽。target 是最终消费者，route 按跨接顺序成对保存插座及其对端。 */
    public static final class Output {
        public final String slot;
        public final @Nullable Key target;
        public final double ratio;
        public final State state;
        private boolean conflict;

        /** 主线程或物理线程读取冻结的端口占用。
         * @return 同一插口有冲突接线时为真
         */
        public boolean conflict() { return conflict; }
        Mount destination;
        private final AbstractConnector[] route;

        Output(String slot, @Nullable Key target, double ratio, State state, List<AbstractConnector> route) {
            this.slot = slot;
            this.target = target;
            this.ratio = ratio;
            this.state = state;
            this.route = route.toArray(AbstractConnector[]::new);
        }

        State check(PhysicsSpace space) {
            if (conflict) return State.INVALID;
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

        // 仅在构建快照时写入。下标不跨接线代次，子系统上不保存图节点。
        final int index;
        boolean branched;
        GearboxSubsystem inputClutch;
        double inputRatio = 1;
        private List<ITorqueProvider> sources = List.of();
        private List<GearboxSubsystem> gearboxes = List.of();
        private List<IDriveAxle> axles = List.of();
        List<ITorqueProvider> affected = List.of();

        private Mount(int index, AbstractSubsystem system, Kind kind, List<Output> outputs, @Nullable AbstractConnector hub) {
            this.index = index;
            this.key = kind == Kind.STEERING ? steeringKey(system) : key(system);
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

    private final IdentityHashMap<AbstractSubsystem, Mount> bySystem = new IdentityHashMap<>();
    private final IdentityHashMap<AbstractConnector, IDriveAxle> hubs = new IdentityHashMap<>();
    final List<List<Mount>> groups = new ArrayList<>();
    final AbstractGroundControllerSubsystem[] drivers;

    private PowertrainWiring(List<Mount> mounts, List<AbstractGroundControllerSubsystem> drivers) {
        this.drivers = drivers.toArray(AbstractGroundControllerSubsystem[]::new);
        this.mounts = List.copyOf(mounts);
        Map<Key, Mount> keys = new HashMap<>();
        List<List<Mount>> parents = new ArrayList<>(mounts.size());
        for (Mount m : mounts) {
            if (m.kind != Kind.STEERING) bySystem.put(m.system, m);
            keys.put(m.key, m);
            parents.add(new ArrayList<>());
            if (m.system instanceof IDriveAxle axle) {
                indexHub(m.hub, axle);
                indexHub(m.peer, axle);
            }
        }
        Map<Key, List<Mount>> occupants = new HashMap<>();
        for (var m : mounts) if (m.kind != Kind.STEERING) {
            for (var out : m.outputs) if (out.target != null)
                occupants.computeIfAbsent(out.target, k -> new ArrayList<>()).add(m);
        }
        for (Mount m : mounts) for (Output output : m.outputs) {
            Mount child = keys.get(output.target);
            if (child != null) {
                var upstream = occupants.get(child.key);
                boolean merge = child.system instanceof TransmissionSubsystem;
                if (upstream.size() > 1 && (!merge || new HashSet<>(upstream).size() != upstream.size())) {
                    output.conflict = true;
                    if (m.kind != Kind.STEERING) io.github.sweetzonzi.machine_max.MachineMax.LOGGER.error(
                            "Duplicate power input {} from {} via {} ({}).{}", child.key, m.key, output.slot,
                            Arrays.stream(output.route).map(socket -> socket.name).toList(),
                            child.kind == Kind.DRIVE ? " Check #steering." : " Merge sources through a transmission.");
                    continue;
                }
            }
            output.destination = child;
            if (child != null) parents.get(child.index).add(m);
        }

        // 结构可达性忽略暂时的换挡断流。每次只沿一个方向走，合流处不串到另一台源。
        BitSet seen = new BitSet(mounts.size()), grouped = new BitSet(mounts.size());
        ArrayDeque<Mount> queue = new ArrayDeque<>();
        for (Mount m : mounts) {
            if (m.kind != Kind.SOURCE) {
                collect(m, parents, true, false, seen, queue);
                m.sources = ordered(seen, ITorqueProvider.class);
                m.gearboxes = ordered(seen, GearboxSubsystem.class);
            }
            if (m.kind != Kind.AXLE) {
                collect(m, parents, false, true, seen, queue);
                m.axles = ordered(seen, IDriveAxle.class);
            }
            if (grouped.get(m.index)) continue;
            collect(m, parents, true, true, seen, queue);
            grouped.or(seen);
            var sources = ordered(seen, ITorqueProvider.class);
            List<Mount> group = new ArrayList<>();
            for (int i = seen.nextSetBit(0); i >= 0; i = seen.nextSetBit(i + 1)) {
                Mount member = mounts.get(i);
                member.affected = sources;
                group.add(member);
            }
            groups.add(List.copyOf(group));
        }
        // 同一箱前的动力源共用一根输入轴。只沿唯一输出穿过固定减速级，空挡不改接线。
        Set<GearboxSubsystem> engineInputs = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Mount source : mounts) {
            if (source.kind != Kind.SOURCE) continue;
            Mount input = source;
            double ratio = 1;
            for (int i = 0; i < mounts.size() && input.outputs.size() == 1; i++) {
                var out = input.outputs.getFirst();
                ratio *= out.ratio;
                input = out.destination;
                if (input == null || input.kind == Kind.AXLE) break;
                if (input.kind == Kind.RIGID && input.outputs.size() > 1) source.branched = true;
                if (input.system instanceof GearboxSubsystem box) {
                    source.inputClutch = box;
                    source.inputRatio = ratio;
                    if (source.system instanceof EngineSubsystem) engineInputs.add(box);
                    break;
                }
            }
        }
        for (Mount source : mounts) {
            if (source.inputClutch != null && !engineInputs.contains(source.inputClutch))
                source.inputClutch = null;
        }
    }

    private void indexHub(AbstractConnector connector, IDriveAxle axle) {
        if (connector != null) hubs.put(connector, hubs.containsKey(connector) ? null : axle);
    }

    private static void collect(Mount root, List<List<Mount>> parents, boolean up, boolean down,
                                BitSet seen, ArrayDeque<Mount> queue) {
        seen.clear();
        queue.add(root);
        while (!queue.isEmpty()) {
            Mount m = queue.remove();
            if (seen.get(m.index)) continue;
            seen.set(m.index);
            if (up) queue.addAll(parents.get(m.index));
            if (down) for (Output out : m.outputs) if (out.destination != null) queue.add(out.destination);
        }
        if (up != down) seen.clear(root.index);
    }

    private <T> List<T> ordered(BitSet seen, Class<T> type) {
        List<T> result = new ArrayList<>();
        for (int i = seen.nextSetBit(0); i >= 0; i = seen.nextSetBit(i + 1)) {
            var system = mounts.get(i).system;
            if (type.isInstance(system)) result.add(type.cast(system));
        }
        return List.copyOf(result);
    }

    @Nullable Mount mount(Object system) { return bySystem.get(system); }

    /** 连接器或其对端对应的唯一轮轴。未安装或重复占用返回空。 */
    public @Nullable IDriveAxle axleAt(AbstractConnector connector) { return hubs.get(connector); }

    /** 结构上游，按安装序去重，含临时分离的支路。 */
    public List<ITorqueProvider> sourcesOf(IDriveAxle axle) { return sources(mount(axle)); }
    public List<ITorqueProvider> sourcesOf(GearboxSubsystem box) { return sources(mount(box)); }
    public List<ITorqueProvider> sourcesOf(TransmissionSubsystem box) { return sources(mount(box)); }
    private static List<ITorqueProvider> sources(Mount m) { return m == null ? List.of() : m.sources; }

    public List<GearboxSubsystem> gearboxesUpstreamOf(IDriveAxle axle) {
        Mount m = mount(axle);
        return m == null ? List.of() : m.gearboxes;
    }

    public List<IDriveAxle> axlesOf(ITorqueProvider source) { return axles(mount(source)); }
    public List<IDriveAxle> axlesOf(GearboxSubsystem box) { return axles(mount(box)); }
    public List<IDriveAxle> axlesOf(TransmissionSubsystem box) { return axles(mount(box)); }
    private static List<IDriveAxle> axles(Mount m) { return m == null ? List.of() : m.axles; }

    /** 整个机械分量内需要复核的源，包含共轴限矩的并联支路。 */
    public List<ITorqueProvider> affectedSources(GearboxSubsystem box) {
        Mount m = mount(box);
        return m == null ? List.of() : m.affected;
    }

    /** @return 按部件安装序和子系统声明序展开的只读安装列表 */
    public List<Mount> mounts() { return mounts; }

    /** 主线程构造同一设备的独立转向轴身份。
     * @param system 双流箱
     * @return 转向轴键
     */
    private static Key steeringKey(AbstractSubsystem system) {
        var host = system.getSubPart();
        return new Key(host.part.uuid, host.name, system.name, true);
    }

    /** 主线程或物理线程查询轴。
     * @param box 双流箱
     * @param input 输入轴
     * @return 安装点，未安装返回 null
     */
    Mount mount(CrossDriveSubsystem box, CrossDriveSubsystem.Input input) {
        var drive = mount(box);
        return drive == null || input == CrossDriveSubsystem.Input.DRIVE ? drive : mounts.get(drive.index + 1);
    }

    /** 主线程或物理线程按输入轴查询结构来源。
     * @param box 双流箱
     * @param input 输入轴
     * @return 安装序排列的动力源，未接入返回空表
     */
    public List<ITorqueProvider> sourcesOf(CrossDriveSubsystem box, CrossDriveSubsystem.Input input) {
        return sources(mount(box, input));
    }

    /**
     * @param system 已安装的子系统
     * @return 随部件实例迁移的安装键
     */
    public static Key key(AbstractSubsystem system) {
        SubPart host = system.getSubPart();
        return new Key(host.part.uuid, host.name, system.name);
    }

    /**
     * 主线程，锁定在一次结构握手的成员范围内。多个上游可共用分动箱输入。
     * @param members 当前装配体的全部成员
     * @return 新代次的可发布快照
     */
    public static PowertrainWiring capture(Set<AbstractSubsystem> members) {
        List<Mount> mounts = new ArrayList<>();
        List<AbstractGroundControllerSubsystem> drivers = new ArrayList<>();
        for (AbstractSubsystem s : members) {
            if (s instanceof AbstractGroundControllerSubsystem driver) {
                drivers.add(driver);
                continue;
            }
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
                    kind = box.rigid() ? Kind.RIGID : Kind.DIFFERENTIAL;
                    new TreeMap<>(box.attr.powerOutputs).forEach((slot, ratio) ->
                            outputs.add(resolve(host, slot, ratio, members)));
                }
                case CrossDriveSubsystem cross -> {
                    var a = cross.attr;
                    var spec = a.staticAttribute;
                    for (Kind axis : List.of(Kind.DRIVE, Kind.STEERING)) {
                        double g = axis == Kind.DRIVE ? spec.driveRatio : spec.steeringRatio;
                        var left = resolve(host, "left", a.leftOutput, axis == Kind.DRIVE ? g : -g, members);
                        var right = resolve(host, "right", a.rightOutput, g, members);
                        mounts.add(new Mount(mounts.size(), s, axis, List.of(left, right), null));
                    }
                    continue;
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
            mounts.add(new Mount(mounts.size(), s, kind, outputs, hub));
        }
        return new PowertrainWiring(mounts, drivers);
    }

    private static Output resolve(SubPart host, String slot, double ratio, Set<AbstractSubsystem> members) {
        return resolve(host, slot, slot, ratio, members);
    }

    /**
     * 主线程冻结每条接线。终端轴名和输出槽分别保留。
     * @param host 发端所在子零件
     * @param slot 输出槽
     * @param name 本地目标或跨件连接点
     * @param ratio 有符号速比
     * @param members 本次装配快照
     * @return 含终端及路径状态的接线
     */
    private static Output resolve(SubPart host, String slot, String name, double ratio, Set<AbstractSubsystem> members) {
        List<AbstractConnector> hops = new ArrayList<>();
        Set<AbstractConnector> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        State reason = State.OPEN;
        while (name != null && !name.isEmpty()) {
            int mark = name.indexOf('#');
            AbstractSubsystem local = host.findOwnSubsystem(mark < 0 ? name : name.substring(0, mark));
            if (local instanceof CrossDriveSubsystem) {
                String pin = mark < 0 ? "drive" : name.substring(mark + 1);
                if (!members.contains(local) || !(pin.equals("drive") || pin.equals("steering")))
                    return new Output(slot, null, ratio, State.INVALID, hops);
                return new Output(slot, pin.equals("drive") ? key(local) : steeringKey(local), ratio, State.READY, hops);
            }
            if (mark >= 0) return new Output(slot, null, ratio, State.INVALID, hops);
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
