package io.github.sweetzonzi.machine_max.common.mech.assembly;

import com.jme3.bullet.joints.New6Dof;
import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * 子零件连接快照。邻接关系和顺序只在构造期写入；刚体、连接点及其物理关节仍归宿主管理。
 * 图中包含永久内部连接和登记的动态边，同件锁扣在这里可以和内部铰链构成平行边。
 */
public final class JointGraph {
    private final long revision;
    private final Map<SubPart, List<Edge>> adjacency = new IdentityHashMap<>();
    private final List<Edge> edges;

    JointGraph(long revision, Collection<? extends AbstractPart<?>> parts,
               Collection<Pair<AbstractConnector, SimpleConnector>> connections) {
        this.revision = revision;
        var links = new ArrayList<Edge>();
        for (var part : parts) {
            for (var sub : part.subParts.values()) adjacency.put(sub, new ArrayList<>());
        }
        // 内部配对在部件构造时完成，两端都能枚举到同一条边。
        var seen = Collections.newSetFromMap(new IdentityHashMap<AbstractConnector, Boolean>());
        for (var part : parts) {
            for (var sub : part.subParts.values()) {
                for (var end : sub.orderedConnectors()) {
                    if (!end.internal || seen.contains(end)) continue;
                    var other = end.attachedConnector;
                    if (other == null || other.attachedConnector != end || other.subPart.part != part) continue;
                    seen.add(other);
                    if (other instanceof SimpleConnector simple) links.add(new Edge(end, simple));
                    else if (end instanceof SimpleConnector simple) links.add(new Edge(other, simple));
                }
            }
        }
        for (var pair : connections) links.add(new Edge(pair.getFirst(), pair.getSecond()));
        for (var edge : links) {
            adjacency.get(edge.a.subPart).add(edge);
            if (edge.a.subPart != edge.b.subPart) adjacency.get(edge.b.subPart).add(edge);
        }
        adjacency.replaceAll((part, list) -> List.copyOf(list));
        edges = List.copyOf(links);
    }

    /** 只在同一份 AssemblyTopology 内递增。跨宿主或宿主换图时应比较快照对象本身。 */
    public long revision() { return revision; }
    public List<Edge> edges() { return edges; }
    public List<Edge> incidentEdges(SubPart part) { return adjacency.getOrDefault(part, List.of()); }

    /** 两端顺序是接合方向，与遍历方向无关。临时离开物理世界不改变这条结构边。 */
    public record Edge(AbstractConnector a, SimpleConnector b) {
        @Nullable
        public AdvancedConnector drive() {
            return a instanceof AdvancedConnector drive ? drive : null;
        }

        /** 旧快照仍保留已解扣的边，使用当前状态之前检查双端配对。 */
        public boolean isPaired() { return a.attachedConnector == b && b.attachedConnector == a; }

        /** 物理线程读取当前共享关节。调用方按用途检查是否已入世，以及缓存的关节身份。 */
        @Nullable
        public New6Dof joint() {
            var joint = a.joint;
            return isPaired() && b.joint == joint ? joint : null;
        }
    }

    /** 有根树的一个节点。index 为父先子后的遍历下标；根没有父边。 */
    public static final class Node {
        public final SubPart part;
        public final int index;
        @Nullable public final Node parent;
        @Nullable public final Edge incoming;
        private int low;
        private int nextEdge;

        private Node(SubPart part, int index, @Nullable Node parent, @Nullable Edge incoming) {
            this.part = part;
            this.index = low = index;
            this.parent = parent;
            this.incoming = incoming;
        }

        /** 断开父边能否隔离整棵子树。只有桥边可以独立归算下游载荷。 */
        public boolean isBridge() { return parent != null && low == index; }

        public boolean fromA() { return parent != null && incoming.a.subPart == parent.part; }
    }

    /** 按需构造单个连通分量的遍历顺序。调用方可持有到结构快照切换。 */
    public Tree rootedAt(SubPart root) {
        if (!adjacency.containsKey(root)) throw new IllegalArgumentException("Root outside assembly");
        return new Tree(root);
    }

    /**
     * 非递归深度优先搜索，沿回边维护可达的最早祖先。仅跳过同一条父边，平行边必须计为回边。
     * 构造成本 O(V+E)，正序可做 FK，逆序可汇总负载。没有进入树的边单独保留。
     */
    public final class Tree {
        private final Map<SubPart, Node> lookup = new IdentityHashMap<>();
        private final List<Node> order;
        private final List<Edge> extraEdges;

        private Tree(SubPart root) {
            var nodes = new ArrayList<Node>();
            var extra = new ArrayList<Edge>();
            var current = new Node(root, 0, null, null);
            nodes.add(current);
            lookup.put(root, current);
            while (current != null) {
                var links = adjacency.get(current.part);
                if (current.nextEdge == links.size()) {
                    var parent = current.parent;
                    if (parent != null) parent.low = Math.min(parent.low, current.low);
                    current = parent;
                    continue;
                }
                Edge edge = links.get(current.nextEdge++);
                if (edge == current.incoming) continue;
                SubPart other = edge.a.subPart == current.part ? edge.b.subPart : edge.a.subPart;
                Node visited = lookup.get(other);
                if (visited == null) {
                    current = new Node(other, nodes.size(), current, edge);
                    nodes.add(current);
                    lookup.put(other, current);
                } else if (visited.index <= current.index) {
                    current.low = Math.min(current.low, visited.index);
                    extra.add(edge);
                }
            }
            order = List.copyOf(nodes);
            extraEdges = List.copyOf(extra);
        }

        public List<Node> order() { return order; }
        public List<Edge> extraEdges() { return extraEdges; }

        /** 只返回从根出发的唯一非空路径。旁支上的环不影响该路径。 */
        public List<Node> uniquePath(SubPart end) {
            var path = new ArrayList<Node>();
            for (Node node = lookup.get(end); node != null && node.parent != null; node = node.parent) {
                if (!node.isBridge()) return List.of();
                path.add(node);
            }
            Collections.reverse(path);
            return path;
        }
    }
}
