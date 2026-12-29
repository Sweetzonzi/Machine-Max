package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import java.util.*;

/**
 * 从当前可用的机构和连接求出独立轴系。物理线程只在拓扑、有效挡位或绑定变化时编译。
 * 输入端可有多个来源，输出端按声明保留槽位，悬空的真实轮仍是有效惯量端。
 */
public final class ShaftCircuit {
    /** 身份随部件持久化，子系统槽在子零件内寻址。 */
    public record Key(UUID part, String subPart, String slot) implements Comparable<Key> {
        @Override
        public int compareTo(Key other) {
            int c = part.compareTo(other.part);
            if (c == 0) c = subPart.compareTo(other.subPart);
            return c == 0 ? slot.compareTo(other.slot) : c;
        }
    }

    /** 输出槽的身份与当前接到哪个部件无关。 */
    public record Outlet(Key owner, String slot) {}

    public enum Kind { SOURCE, GEAR, DIFFERENTIAL, AXLE }
    public enum State { READY, OPEN, BROKEN, WAITING, INVALID, CYCLE }

    /** 空槽表示动力源离合或轮端制动。差速锁按相对于首输出的槽名寻址。 */
    public record Actuator(Key key, String slot) {}

    private final List<List<Shaft>> components;
    private final Map<Key, State> states;

    /**
     * 按下游就绪顺序求可达性，不递归遍历内容包。一个零惯量开差输出失反力时，
     * 整条输入路径空载，剩余端的独立制动与其他动力来源继续有效。
     * @param inputs 已冻结的一批装配体节点
     */
    ShaftCircuit(Collection<Shaft> inputs) {
        Map<Key, Shaft> nodes = new TreeMap<>();
        for (Shaft n : inputs) {
            if (nodes.put(n.key, n) != null) throw new IllegalArgumentException("Duplicate shaft " + n.key);
        }
        Map<Key, State> result = new HashMap<>();
        Map<Key, List<Key>> parents = new HashMap<>();
        ArrayDeque<Key> queue = new ArrayDeque<>();
        for (Shaft n : nodes.values()) {
            State state = n.conflict ? State.INVALID : n.available;
            if (state == State.READY) {
                if (n.kind != Kind.AXLE && n.outputs.isEmpty()) state = State.OPEN;
                if (n.kind != Kind.DIFFERENTIAL && n.outputs.size() > 1
                        || n.kind == Kind.AXLE && !n.outputs.isEmpty()) state = State.INVALID;
                Set<String> names = new HashSet<>();
                for (var e : n.outputs) {
                    if (!names.add(e.slot) || !Double.isFinite(e.ratio * n.ratio) || e.ratio * n.ratio == 0) {
                        state = State.INVALID;
                        break;
                    }
                    if (n.connection != State.READY) state = n.connection;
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
        Map<Key, List<Key>> adjacent = new TreeMap<>();
        for (Shaft n : nodes.values()) {
            State state = result.get(n.key);
            if (state != State.READY && n.kind != Kind.SOURCE) continue;
            if (n.kind == Kind.SOURCE && (n.available != State.READY || n.conflict)) continue;
            List<Key> links = adjacent.computeIfAbsent(n.key, k -> new ArrayList<>());
            if (state == State.READY) for (var e : n.outputs) {
                links.add(e.target);
                adjacent.computeIfAbsent(e.target, k -> new ArrayList<>()).add(n.key);
            }
        }
        List<List<Shaft>> groups = new ArrayList<>();
        Set<Key> seen = new HashSet<>();
        for (Key start : adjacent.keySet()) {
            if (!seen.add(start)) continue;
            List<Shaft> group = new ArrayList<>();
            queue.add(start);
            while (!queue.isEmpty()) {
                Key key = queue.remove();
                Shaft n = nodes.get(key);
                group.add(n);
                for (Key other : adjacent.get(key)) if (seen.add(other)) queue.add(other);
            }
            group.sort(Comparator.comparing(n -> n.key));
            groups.add(List.copyOf(group));
        }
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
    /** @return 彼此无传动关系的求解分量 */
    List<List<Shaft>> components() { return components; }
}
