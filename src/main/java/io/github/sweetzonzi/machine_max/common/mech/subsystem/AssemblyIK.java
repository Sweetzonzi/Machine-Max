package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.skeleton.JointDefinition;
import cn.solarmoon.spark_core.animation.skeleton.Skeleton;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonAnchor;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonNode;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKChain;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKTarget;
import com.jme3.bullet.joints.New6Dof;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * 每个装配体在物理线程按需使用一份骨架。只构建提交过的路径，独立分支共用只读根。
 * 宿主在部件动画混合前提交目标，控制器在混合后统一求解，驱动器消费本步结果。
 */
public final class AssemblyIK {
    private final SubsystemController controller;
    private final List<Chain> pending = new ArrayList<>();
    private final List<Chain> bound = new ArrayList<>();
    private final List<JointPose> joints = new ArrayList<>();
    private final List<AbstractPart<?>> fullPose = new ArrayList<>();
    private final IdentityHashMap<JointDriverSubsystem, JointPose> outputs = new IdentityHashMap<>();
    private SkeletonInstance rig;
    private boolean ready;

    AssemblyIK(SubsystemController controller) {
        this.controller = controller;
    }

    /**
     * 从最高驱动连接点到末端刚体寻找唯一的 A → B 路径。末端点以末端刚体质心为原点，单位为米。
     * 在连接尚未挂入、路径有歧义或驱动端冲突时返回空。绑定可复用至装配结构或模型变化。
     */
    @Nullable
    public Chain bindPosition(AdvancedConnector root, SubPart end, Vector3fc tip) {
        var assembly = root.subPart.part.assembly;
        if (assembly == null || assembly.getSubsystemController() != controller || end.part.assembly != assembly
                || !tip.isFinite() || root.subPart == end) return null;
        var path = path(root.subPart, end, null);
        if (path.isEmpty() || path.getFirst() != root) return null;
        var edges = new JointPose[path.size()];
        for (int i = 0; i < edges.length; i++) {
            var link = path.get(i);
            // 去掉路径上的任一边后若能到达末端，说明存在闭环。
            if (!(link instanceof AdvancedConnector socket) || !path(root.subPart, end, link.joint).isEmpty()) return null;
            JointDriverSubsystem driver = null;
            for (var member : controller.getAllSubsystems()) {
                if (member instanceof JointDriverSubsystem candidate && candidate.connector == socket) {
                    if (driver != null) return null;
                    driver = candidate;
                }
            }
            if (i == 0 && driver == null) return null;
            edges[i] = new JointPose(socket, driver);
        }
        var chain = new Chain(edges, end, tip);
        return chain.isValid() ? chain : null;
    }

    private static List<AbstractConnector> path(SubPart start, SubPart end, @Nullable New6Dof exclude) {
        var from = new IdentityHashMap<SubPart, AbstractConnector>();
        var queue = new ArrayDeque<SubPart>();
        queue.add(start);
        from.put(start, null);
        while (!queue.isEmpty()) {
            var part = queue.remove();
            for (var link : part.connectors.values()) {
                var peer = link.attachedConnector;
                var joint = link.joint;
                if (peer == null || joint == null || joint == exclude || peer.joint != joint
                        || peer.attachedConnector != link || peer.subPart.part.assembly != start.part.assembly
                        || joint.getPhysicsSpace() == null || from.containsKey(peer.subPart)) continue;
                from.put(peer.subPart, link);
                if (peer.subPart == end) {
                    var result = new ArrayList<AbstractConnector>();
                    for (var node = end; node != start; node = from.get(node).subPart) result.add(from.get(node));
                    Collections.reverse(result);
                    return result;
                }
                queue.add(peer.subPart);
            }
        }
        return List.of();
    }

    /** 宿主持有的定位任务。目标和首个关节的枢轴都在驱动端父刚体质心系内。 */
    public final class Chain {
        private final long revision = controller.ikRevision;
        private final JointPose[] path;
        private final SubPart end;
        private final ModelInstance[] models;
        private final Vector3f tip;
        private final Vector3f origin;
        private final float length;
        private IKChain binding;
        private IKTarget target;

        private Chain(JointPose[] path, SubPart end, Vector3fc tip) {
            this.path = path;
            this.end = end;
            this.tip = new Vector3f(tip);
            origin = path[0].frameA.getTranslation(new Vector3f());
            models = new ModelInstance[path.length + 1];
            float sum = 0;
            for (int i = 0; i < path.length; i++) {
                models[i] = path[i].socket.subPart.part.modelController.getModel();
                var next = i + 1 < path.length ? path[i + 1].frameA.getTranslation(new Vector3f()) : tip;
                sum += path[i].frameB.getTranslation(new Vector3f()).distance(next);
            }
            models[path.length] = end.part.modelController.getModel();
            length = sum;
        }

        public Vector3fc origin() { return origin; }
        public float length() { return length; }

        /** 物理线程检查实际关节和成员归属。重装后由宿主重新选取末端点。 */
        public boolean isValid() {
            var assembly = end.part.assembly;
            if (controller.ikRevision != revision || assembly == null || assembly.getSubsystemController() != controller
                    || end.isDestroyed() || end.part.modelController.getModel() != models[path.length]) return false;
            for (int i = 0; i < path.length; i++) {
                var edge = path[i];
                var link = edge.socket;
                var peer = link.attachedConnector;
                var child = i + 1 == path.length ? end : path[i + 1].socket.subPart;
                if (link.subPart.part.assembly != assembly || link.subPart.isDestroyed()
                        || link.joint != edge.joint || peer == null || peer.subPart != child
                        || peer.joint != edge.joint || peer.attachedConnector != link || edge.joint.getPhysicsSpace() == null
                        || link.subPart.part.modelController.getModel() != models[i]) return false;
                if (edge.driver != null && (!edge.driver.isActive() || models[i] == null
                        || !models[i].getOrigin().getLocators().containsKey(link.attr.locatorName))) return false;
            }
            return true;
        }

        /** 在本步部件混合前提交，按调用次序确定优先级。调用方保持目标向量不变至本步求解结束。 */
        public void submit(IKTarget goal) {
            if (target == null) {
                pending.add(this);
                for (var edge : path) {
                    var part = edge.socket.subPart.part;
                    if (edge.driver != null && !part.animController.getRequireFullPose()) {
                        fullPose.add(part);
                        part.animController.setRequireFullPose(true);
                    }
                }
            }
            target = goal;
        }

        public void clearHistory() {
            if (binding != null) binding.clearHistory();
        }
    }

    /** 每条路径的父刚体是只读参照。禁止另一条路径同时移动该参照。 */
    private boolean compatible(Chain candidate, int before) {
        var base = candidate.path[0].socket.subPart;
        for (int i = 0; i < before; i++) {
            var other = pending.get(i);
            for (var edge : other.path) if (edge.socket.attachedConnector.subPart == base) return false;
            for (var edge : candidate.path) if (edge.socket.attachedConnector.subPart == other.path[0].socket.subPart) return false;
        }
        return true;
    }

    private void rebuild() {
        for (var chain : bound) {
            chain.binding = null;
            if (!pending.contains(chain)) {
                for (var edge : chain.path) edge.release();
            }
        }
        bound.clear();
        outputs.clear();
        joints.clear();
        rig = null;
        if (pending.isEmpty()) return;
        var nodes = new ArrayList<SkeletonNode>();
        var indices = new IdentityHashMap<SubPart, Integer>();
        for (var chain : pending) {
            var base = chain.path[0].socket.subPart;
            if (!indices.containsKey(base)) {
                indices.put(base, nodes.size());
                nodes.add(new SkeletonNode("base" + nodes.size(), -1, JointDefinition.FIXED));
            }
            for (var edge : chain.path) {
                var child = edge.socket.attachedConnector.subPart;
                if (indices.containsKey(child)) continue;
                nodes.add(edge.bind(nodes.size(), indices.get(edge.socket.subPart)));
                indices.put(child, edge.node);
                joints.add(edge);
                if (edge.driver != null) outputs.put(edge.driver, edge);
            }
        }
        rig = new SkeletonInstance(new Skeleton(nodes));
        for (var chain : pending) {
            var anchor = new SkeletonAnchor(indices.get(chain.end), new Matrix4f().translation(chain.tip));
            chain.binding = rig.bind(anchor, indices.get(chain.path[0].socket.attachedConnector.subPart), true);
            bound.add(chain);
        }
    }

    void solve() {
        for (int i = 0; i < pending.size();) {
            var chain = pending.get(i);
            if (!chain.isValid() || !compatible(chain, i)) {
                pending.remove(i);
                chain.target = null;
                chain.clearHistory();
            } else i++;
        }
        if (!pending.equals(bound)) rebuild();
        if (rig == null) return;
        rig.beginStep();
        for (var joint : joints) joint.sample(rig);
        for (var chain : pending) rig.submit(chain.binding, chain.target);
        rig.solve();
        for (var joint : joints) if (joint.driver != null) joint.solveTarget(rig);
        ready = true;
    }

    @Nullable
    JointPose target(JointDriverSubsystem driver, New6Dof joint) {
        var edge = ready ? outputs.get(driver) : null;
        return edge != null && edge.joint == joint ? edge : null;
    }

    void finish() {
        ready = false;
        if (pending.isEmpty() && fullPose.isEmpty()) return;
        for (var chain : pending) chain.target = null;
        pending.clear();
        for (var part : fullPose) part.animController.setRequireFullPose(false);
        fullPose.clear();
    }
}
