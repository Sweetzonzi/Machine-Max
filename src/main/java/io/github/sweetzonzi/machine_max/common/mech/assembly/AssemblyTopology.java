package io.github.sweetzonzi.machine_max.common.mech.assembly;

import com.google.common.graph.MutableNetwork;
import com.google.common.graph.NetworkBuilder;
import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 主线程维护的装配关系。节点序为安装序，边是可持久化的连接点配对，允许平行边和同件动态自环。
 * 永久内部连接由部件自行建立，只在子零件图中展开。装配体负责实际接合、事件、成员归属和同步。
 * 物理线程只取 {@link #installedParts()} 或 {@link #joints()} 的快照，不能遍历 Guava 的实时视图。
 */
public final class AssemblyTopology<P extends AbstractPart<?>> {
    private final MutableNetwork<P, Pair<AbstractConnector, SimpleConnector>> partNet =
            NetworkBuilder.undirected().allowsParallelEdges(true).allowsSelfLoops(true).build();
    private final Map<UUID, P> index = new ConcurrentHashMap<>();
    private final Map<UUID, P> parts = Collections.unmodifiableMap(index);
    private volatile List<P> installed = List.of();
    private volatile JointGraph joints;
    private long revision;
    private final AssemblyDynamics dynamics = new AssemblyDynamics();
    @Nullable private final AssemblyGeometry geometry;

    /** 自管成员的宿主可在物理线程单独构造关节拓扑。 */
    public AssemblyTopology() {
        geometry = null;
    }

    /**
     * 主线程为长期持有拓扑的宿主建立几何缓存。选根延迟到结构装配完成后。
     * @param owner 所属装配体
     * @param reference 主线程选取局部坐标系的参考子件，缺件时可返回空
     */
    public AssemblyTopology(IPartAssembly owner, Supplier<SubPart> reference) {
        geometry = new AssemblyGeometry(owner, this, reference);
    }

    /** 主线程读取宿主的几何缓存。仅关节拓扑返回空。 */
    public @Nullable AssemblyGeometry geometry() {
        return geometry;
    }

    /**
     * 权威物理线程绑定本步使用的拓扑实例，供宿主和各设备共享。质量与几何量按需读取。
     *
     * @param owner 持有本拓扑的装配体
     * @param seconds 本步时长，s
     * @return 本步动力学工作区，未挂入或步长无效时返回 null
     */
    @Nullable
    public AssemblyDynamics beginPhysicsStep(IPartAssembly owner, double seconds) {
        return dynamics.open(this, owner, seconds) ? dynamics : null;
    }

    /** 为自管成员表的宿主一次性收录已配对的动态连接，忽略跨装配过渡态和未闭合配对。 */
    public static AssemblyTopology<AbstractPart<?>> fromParts(Collection<? extends AbstractPart<?>> parts) {
        var topology = new AssemblyTopology<AbstractPart<?>>();
        for (var part : parts) topology.addPart(part);
        for (var part : topology.nodes()) {
            for (var sub : part.subParts.values()) {
                for (var connector : sub.orderedConnectors()) {
                    if (connector.internal || !(connector instanceof SimpleConnector simple)) continue;
                    var first = simple.attachedConnector;
                    if (first == null || first.attachedConnector != simple
                            || topology.index.get(first.subPart.part.uuid) != first.subPart.part) continue;
                    topology.addConnection(first, simple);
                }
            }
        }
        return topology;
    }

    /** 并发只读索引。需要安装序时用 {@link #nodes()}。 */
    public Map<UUID, P> parts() { return parts; }

    /** 主线程只读，按安装序迭代。 */
    public Set<P> nodes() { return partNet.nodes(); }

    /** 按安装序发布的只读成员快照。物理线程与客户端枚举无需读取实时图。 */
    public List<P> installedParts() {
        var current = installed;
        if (current != null) return current;
        synchronized (partNet) {
            if (installed == null) installed = List.copyOf(nodes());
            return installed;
        }
    }

    /** 主线程只读，按接合序迭代，包含同件动态配对。 */
    public Set<Pair<AbstractConnector, SimpleConnector>> edges() { return partNet.edges(); }

    public Set<Pair<AbstractConnector, SimpleConnector>> edgesConnecting(P a, P b) {
        return partNet.edgesConnecting(a, b);
    }

    /** 主线程登记部件，禁止同一 UUID 在索引和图中指向两个实例。 */
    public void addPart(P part) {
        synchronized (partNet) {
            P existing = index.putIfAbsent(part.uuid, part);
            if (existing == part) return;
            if (existing != null) throw new IllegalArgumentException("Duplicate part UUID: " + part.uuid);
            partNet.addNode(part);
            installed = null;
            invalidate();
        }
    }

    /** 主线程移除部件及全部关联边。 */
    public void removePart(P part) {
        synchronized (partNet) {
            if (!partNet.removeNode(part)) return;
            index.remove(part.uuid, part);
            installed = null;
            invalidate();
        }
    }

    /** 主线程记录已接合的动态边。禁止 Guava 隐式插入端点，避免破坏成员身份和安装序。 */
    public boolean addConnection(AbstractConnector first, SimpleConnector second) {
        synchronized (partNet) {
            if (first.internal || second.internal) return false;
            P a = index.get(first.subPart.part.uuid);
            P b = index.get(second.subPart.part.uuid);
            if (a != first.subPart.part || b != second.subPart.part) {
                throw new IllegalArgumentException("Connector outside assembly");
            }
            // 两端都是 simple 时，从任一端重放同一次接合仍只有一条边。
            if (first instanceof SimpleConnector simple && partNet.edges().contains(Pair.of(second, simple))) return false;
            if (!partNet.addEdge(a, b, Pair.of(first, second))) return false;
            invalidate();
            return true;
        }
    }

    /** 主线程按配对精确删除一条边，保留同端点间的其他连接。 */
    public boolean removeConnection(Pair<AbstractConnector, SimpleConnector> edge) {
        synchronized (partNet) {
            if (!partNet.removeEdge(edge) && !(edge.getFirst() instanceof SimpleConnector simple
                    && partNet.removeEdge(Pair.of(edge.getSecond(), simple)))) return false;
            invalidate();
            return true;
        }
    }

    public void clear() {
        synchronized (partNet) {
            if (index.isEmpty()) return;
            for (P node : index.values()) partNet.removeNode(node);
            index.clear();
            installed = List.of();
            invalidate();
        }
    }

    private void invalidate() {
        revision++;
        joints = null;
        if (geometry != null) geometry.invalidate();
    }

    /** 结构变更后首次查询构造。旧快照可供本步遍历，使用关节时另行核对配对和物理空间。 */
    public JointGraph joints() {
        var current = joints;
        if (current != null) return current;
        synchronized (partNet) {
            if (joints == null) joints = new JointGraph(revision, nodes(), edges());
            return joints;
        }
    }

    /** 分裂、合并会逐个移走原图的成员，因此冻结两种迭代顺序。 */
    public record Component<P extends AbstractPart<?>>(List<P> nodes,
            List<Pair<AbstractConnector, SimpleConnector>> edges) {
        public Component {
            nodes = List.copyOf(nodes);
            edges = List.copyOf(edges);
        }
    }

    /** 主线程在合并前捕获供体，保留所有分量。 */
    public Component<P> snapshot() {
        return new Component<>(installedParts(), List.copyOf(edges()));
    }

    /** 主线程查找连通分量。分量间按首个安装成员排序，分量内保留原图的节点和边顺序。 */
    public List<Component<P>> partComponents() {
        Map<P, Integer> labels = new IdentityHashMap<>();
        List<List<P>> members = new ArrayList<>();
        List<List<Pair<AbstractConnector, SimpleConnector>>> links = new ArrayList<>();
        var queue = new ArrayDeque<P>();
        for (P node : nodes()) {
            if (labels.containsKey(node)) continue;
            int id = members.size();
            members.add(new ArrayList<>());
            links.add(new ArrayList<>());
            labels.put(node, id);
            queue.add(node);
            while (!queue.isEmpty()) {
                for (P next : partNet.adjacentNodes(queue.remove())) {
                    if (labels.putIfAbsent(next, id) == null) queue.add(next);
                }
            }
        }
        for (P node : nodes()) members.get(labels.get(node)).add(node);
        for (var edge : edges()) links.get(labels.get(edge.getFirst().subPart.part)).add(edge);
        var result = new ArrayList<Component<P>>(members.size());
        for (int i = 0; i < members.size(); i++) result.add(new Component<>(members.get(i), links.get(i)));
        return result;
    }
}
