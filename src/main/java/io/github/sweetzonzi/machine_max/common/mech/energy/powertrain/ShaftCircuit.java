package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.objects.PhysicsRigidBody;

import java.util.*;

/**
 * 从当前可用的机构和连接求出独立轴系。物理线程只在拓扑、有效挡位或绑定变化时编译。
 * 输入端可有多个来源，输出端按声明保留槽位，悬空的真实轮仍是有效惯量端。
 */
public final class ShaftCircuit {
    /** 身份随部件持久化，子系统槽在子零件内寻址。 */
    public record Key(UUID part, String subPart, String slot, boolean steering) {
        public Key(UUID part, String subPart, String slot) { this(part, subPart, slot, false); }
    }

    /** 输出槽的身份与当前接到哪个部件无关。 */
    public record Outlet(Key owner, String slot) {}

    public enum Kind { SOURCE, GEAR, DIFFERENTIAL, RIGID, DRIVE, STEERING, AXLE }
    public enum State { READY, OPEN, BROKEN, WAITING, INVALID, CYCLE }

    /** 空槽表示动力源传力行或轮端制动。差速锁按相对于首输出的槽名寻址。 */
    public record Actuator(Key key, String slot) {}

    private final List<List<Shaft>> components;
    private final Map<Key, State> states;

    /**
     * 按下游就绪顺序求可达性，不递归遍历内容包。一个零惯量开差输出失反力时，
     * 整条输入路径空载，剩余端的独立制动与其他动力来源继续有效。
     * @param inputs 已冻结的一批装配体节点
     */
    ShaftCircuit(Collection<Shaft> inputs) {
        Map<Key, Shaft> nodes = LinkedHashMap.newLinkedHashMap(inputs.size());
        for (Shaft n : inputs) {
            if (nodes.put(n.key, n) != null) throw new IllegalArgumentException("Duplicate shaft " + n.key);
        }
        // 限滑箱的一个自由出口可由平均关系确定，前提是输入轴有独立、刚接的速度边界。
        for (Shaft n : nodes.values()) if (n.limited && n.installed.size() >= 2) {
            int missing = -1;
            boolean eligible = true;
            for (int j = 0; j < n.installed.size(); j++) {
                if (n.released(j)) { eligible = false; break; }
                var child = nodes.get(n.installed.get(j).target);
                if (n.edges[j] == State.INVALID || n.edges[j] == State.WAITING) { eligible = false; break; }
                if (child == null || n.edges[j] == State.BROKEN || n.edges[j] == State.OPEN
                        || child.available == State.BROKEN || child.available == State.OPEN) {
                    if (missing >= 0) { eligible = false; break; }
                    missing = j;
                }
            }
            Shaft root = null;
            if (eligible && missing >= 0) for (Shaft source : nodes.values()) {
                if (source.kind == Kind.SOURCE && source.available == State.READY && !source.conflict
                        && source.connection == State.READY && source.inputClutch == null
                        && !source.outputs.isEmpty() && n.key.equals(source.outputs.getFirst().target)) {
                    root = source;
                    break;
                }
            }
            if (root != n.freeRoot || root != null && n.freeEnd != missing) {
                n.freeRoot = root;
                n.freeEnd = root == null ? -1 : missing;
                if (root != null) {
                    var active = new ArrayList<>(n.installed);
                    active.remove(missing);
                    n.outputs = List.copyOf(active);
                } else {
                    var active = new ArrayList<PowertrainWiring.Output>();
                    for (int i = 0; i < n.installed.size(); i++) if (!n.released(i)) active.add(n.installed.get(i));
                    n.outputs = List.copyOf(active);
                }
                n.dirty = true;
            }
        }
        // 从有效末端反推可用支路。刚性分动的断支不参与其余支路的约束。
        if (nodes.values().stream().anyMatch(n -> n.kind == Kind.RIGID)) {
            Set<Key> live = new HashSet<>();
            boolean changed;
            do {
                changed = false;
                for (Shaft n : nodes.values()) {
                    if (live.contains(n.key) || n.available != State.READY || n.conflict) continue;
                    if (n.kind == Kind.RIGID) {
                        for (int j = 0; j < n.installed.size(); j++)
                            if ((n.edges[j] == null || n.edges[j] == State.READY)
                                    && live.contains(n.installed.get(j).target)) changed |= live.add(n.key);
                    } else if (n.connection == State.READY && (n.kind == Kind.AXLE
                            || !n.outputs.isEmpty() && n.outputs.stream().allMatch(e -> live.contains(e.target)))) {
                        changed |= live.add(n.key);
                    }
                }
            } while (changed);
            for (Shaft n : nodes.values()) if (n.kind == Kind.RIGID) {
                List<PowertrainWiring.Output> usable = new ArrayList<>();
                for (int i = 0; i < n.installed.size(); i++) {
                    var out = n.installed.get(i);
                    if ((n.edges[i] == null || n.edges[i] == State.READY) && live.contains(out.target)) usable.add(out);
                }
                if (!usable.equals(n.outputs)) {
                    n.outputs = List.copyOf(usable);
                    n.dirty = true;
                }
            }
        }
        Map<Key, State> result = new HashMap<>();
        Map<Key, List<Key>> parents = new HashMap<>();
        ArrayDeque<Key> queue = new ArrayDeque<>();
        for (Shaft n : nodes.values()) {
            State state = n.conflict ? State.INVALID : n.available;
            if (state == State.READY) {
                if (n.kind != Kind.AXLE && n.outputs.isEmpty()) state = State.OPEN;
                if ((n.kind == Kind.SOURCE || n.kind == Kind.GEAR) && n.outputs.size() > 1
                        || n.kind == Kind.AXLE && !n.outputs.isEmpty()) state = State.INVALID;
                Set<String> names = new HashSet<>();
                for (var e : n.outputs) {
                    if (!names.add(e.slot) || !Double.isFinite(e.ratio * n.ratio) || e.ratio * n.ratio == 0) {
                        state = State.INVALID;
                        break;
                    }
                    if (n.connection != State.READY && n.freeRoot == null) state = n.connection;
                    else if (state == State.READY && (e.target == null || !nodes.containsKey(e.target)))
                        state = State.OPEN;
                    else if (e.target != null && nodes.containsKey(e.target) && nodes.get(e.target).kind == Kind.SOURCE)
                        state = State.INVALID;
                }
            }
            if (state != State.READY) {
                result.put(n.key, state);
                queue.add(n.key);
            } else {
                for (var e : n.outputs)
                    parents.computeIfAbsent(e.target, k -> new ArrayList<>()).add(n.key);
            }
        }
        // 先传播断路，再从可用轮轴反向标记。带物理出口的回路交给消元判秩，
        // 只有无出口的理想轴环及依赖它的支路直接隔离。
        propagate(queue, parents, result);
        for (Shaft n : nodes.values()) {
            if (n.kind == Kind.AXLE && result.putIfAbsent(n.key, State.READY) == null) queue.add(n.key);
        }
        propagate(queue, parents, result);
        for (Key key : nodes.keySet()) {
            if (result.putIfAbsent(key, State.CYCLE) == null) queue.add(key);
        }
        while (!queue.isEmpty()) {
            for (Key owner : parents.getOrDefault(queue.remove(), List.of())) {
                if (result.replace(owner, State.READY, State.CYCLE)) queue.add(owner);
            }
        }
        Map<Key, List<Key>> adjacent = new HashMap<>();
        Map<PhysicsRigidBody, Key> hubs = new IdentityHashMap<>();
        Map<Key, Key> freeInputs = new HashMap<>();
        for (Shaft n : nodes.values()) {
            State state = result.get(n.key);
            if (state != State.READY && n.kind != Kind.SOURCE) continue;
            if (n.kind == Kind.SOURCE && (n.available != State.READY || n.conflict)) continue;
            List<Key> links = adjacent.computeIfAbsent(n.key, k -> new ArrayList<>());
            // 同一轮毂刚体上的制动反矩会改变所有轮轴的相对转速。把这些行放进同一求解块，
            // 防止最后一次迭代中随动轮制动破坏驱动轮的刚接关系。传动系数仍只由输出槽决定。
            if (n.kind == Kind.AXLE && n.body != null) {
                Key first = hubs.putIfAbsent(n.body, n.key);
                if (first != null) {
                    links.add(first);
                    adjacent.get(first).add(n.key);
                }
            }
            // 换挡只分离箱内离合。同接该输入轴的转子在断流期间保持共轴。
            if (n.kind == Kind.SOURCE && state != State.READY && n.connection == State.READY
                    && n.outputs.size() == 1) {
                Shaft next = nodes.get(n.outputs.getFirst().target);
                if (next != null && (next.kind == Kind.GEAR && next.gearReady || next.kind == Kind.RIGID || next.kind == Kind.DIFFERENTIAL)) {
                    Key first = freeInputs.putIfAbsent(next.key, n.key);
                    if (first != null) {
                        links.add(first);
                        adjacent.get(first).add(n.key);
                    }
                }
            }
            if (state == State.READY) for (var e : n.outputs) {
                links.add(e.target);
                adjacent.computeIfAbsent(e.target, k -> new ArrayList<>()).add(n.key);
            }
        }
        List<List<Shaft>> groups = new ArrayList<>();
        // 搜索只标记分量。组件及组件内的轴都按已发布的安装序展开，避免邻接表顺序影响消元。
        Map<Key, Integer> labels = new HashMap<>();
        for (Key start : nodes.keySet()) {
            if (!adjacent.containsKey(start) || labels.containsKey(start)) continue;
            int id = groups.size();
            groups.add(new ArrayList<>());
            labels.put(start, id);
            queue.add(start);
            while (!queue.isEmpty()) {
                for (Key other : adjacent.get(queue.remove())) {
                    if (labels.putIfAbsent(other, id) == null) queue.add(other);
                }
            }
        }
        for (Shaft shaft : nodes.values()) {
            Integer id = labels.get(shaft.key);
            if (id != null) groups.get(id).add(shaft);
        }
        groups.replaceAll(List::copyOf);
        states = Map.copyOf(result);
        components = List.copyOf(groups);
    }

    private static void propagate(ArrayDeque<Key> queue, Map<Key, List<Key>> parents, Map<Key, State> result) {
        while (!queue.isEmpty()) {
            Key child = queue.remove();
            for (Key owner : parents.getOrDefault(child, List.of())) {
                if (result.putIfAbsent(owner, result.get(child)) == null) queue.add(owner);
            }
        }
    }

    /** @return 各节点到物理末端的状态，READY 不保证离合已施加扭矩 */
    public Map<Key, State> states() { return states; }
    /** @return 按传动接线与轮毂刚体耦合划分的求解分量 */
    List<List<Shaft>> components() { return components; }
}
