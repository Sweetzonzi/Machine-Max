package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.skeleton.JointDefinition;
import cn.solarmoon.spark_core.animation.skeleton.Skeleton;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonAnchor;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonNode;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKChain;
import com.jme3.bullet.joints.New6Dof;
import io.github.sweetzonzi.machine_max.common.mech.assembly.JointGraph;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.BiFunction;

/**
 * 每个装配体在物理线程按需复用一份 Spark 骨架。动画混合前声明需要采样的链，
 * 混合后由宿主调用 {@link #sample()}，在 Spark 上提交目标、求解并读取结果，
 * 最后调用 {@link SubsystemController#applyAnimationTargets()}，在 finally 中调用 {@link #finish()}。
 */
public final class AssemblyIK {
    private final SubsystemController controller;
    private final List<Chain> pending = new ArrayList<>();
    private final List<Chain> bound = new ArrayList<>();
    private final List<JointPose> joints = new ArrayList<>();
    private final List<AbstractPart<?>> fullPose = new ArrayList<>();
    private final IdentityHashMap<JointDriverSubsystem, JointPose> outputs = new IdentityHashMap<>();
    private SkeletonInstance rig;
    private enum Phase { REQUEST, SAMPLED, APPLIED }
    private Phase phase = Phase.REQUEST;

    AssemblyIK(SubsystemController controller) {
        this.controller = controller;
    }

    /**
     * 物理线程绑定仅追踪位置的任务。绑定可复用至装配结构或模型变化。
     *
     * @param root 最高驱动连接点
     * @param end 末端刚体
     * @param tip 末端刚体质心系内的挂点位置（米）
     * @return 唯一可用的 A → B 路径，挂点或路径无效时返回空
     */
    @Nullable
    public Chain bindPosition(AdvancedConnector root, SubPart end, Vector3fc tip) {
        return bindPath(root, end, tip, null, true);
    }

    /**
     * 物理线程绑定可追踪位置和朝向的挂点。绑定时复制局部位姿，目标四元数表示
     * 挂点在首关节父刚体质心系内的朝向。可单独提交旋转目标。
     *
     * @param root 最高驱动连接点
     * @param end 末端刚体
     * @param tip 末端刚体质心系内的挂点位置（米），空值取末关节的子侧枢轴，使该关节旋转只影响朝向
     * @param orientation 挂点在末端刚体质心系内的旋转，须为有限非零四元数
     * @return 唯一可用的 A → B 路径，位姿或路径无效时返回空
     */
    @Nullable
    public Chain bindPose(AdvancedConnector root, SubPart end, @Nullable Vector3fc tip, Quaternionfc orientation) {
        float norm = orientation.lengthSquared();
        if (!Float.isFinite(norm) || norm <= 0f) return null;
        return bindPath(root, end, tip, new Quaternionf(orientation).normalize(), true);
    }

    /**
     * 装配加载期间独占身体时，可在关节入场前绑定路径供 {@link Chain#composeAnimation} 采样。
     * 运行期在物理线程通过 {@link #bindPosition} 或 {@link #bindPose} 验证物理空间与驱动器状态。
     *
     * @param root 最高驱动连接点
     * @param end 末端刚体
     * @param tip 末端刚体质心系内的挂点位置（米）
     * @return 唯一的 A → B 采样路径，挂点或路径无效时返回空
     */
    @Nullable
    public Chain bindAnimation(AdvancedConnector root, SubPart end, Vector3fc tip) {
        return bindPath(root, end, tip, null, false);
    }

    /**
     * 物理线程或装配独占加载期校验唯一驱动路径，记录绑定时的装配版本。
     *
     * @param root 最高驱动连接点
     * @param end 末端刚体
     * @param tip 末端局部挂点（米），空值取末关节的子侧枢轴
     * @param orientation 局部单位四元数，空值使用单位旋转
     * @param live 是否要求关节已入场且驱动器有效
     * @return 可用的路径，校验失败时返回空
     */
    @Nullable
    private Chain bindPath(AdvancedConnector root, SubPart end, @Nullable Vector3fc tip,
                           @Nullable Quaternionfc orientation, boolean live) {
        var assembly = root.subPart.part.assembly;
        if (assembly == null || assembly.getSubsystemController() != controller || end.part.assembly != assembly
                || (tip != null && !tip.isFinite()) || root.subPart == end) return null;
        long revision = controller.bindingRevision;
        var graph = assembly.getTopology().joints();
        if (graph.incidentEdges(root.subPart).isEmpty()) return null;
        var path = graph.rootedAt(root.subPart).uniquePath(end);
        if (path.isEmpty() || path.getFirst().incoming.a() != root) return null;
        var edges = new JointPose[path.size()];
        for (int i = 0; i < edges.length; i++) {
            var node = path.get(i);
            var link = node.incoming;
            var joint = link.joint();
            var socket = link.drive();
            if (!node.fromA() || socket == null || joint == null || (live && joint.getPhysicsSpace() == null)) return null;
            var drivers = controller.jointDrivers(socket);
            if (drivers.size() > 1) return null;
            var driver = drivers.isEmpty() ? null : drivers.getFirst();
            if (i == 0 && driver == null) return null;
            edges[i] = new JointPose(socket, driver, joint);
        }
        if (tip == null) tip = edges[edges.length - 1].frames.b.getTranslation(new Vector3f());
        var chain = new Chain(revision, graph, edges, end, tip, orientation);
        return chain.isValid(live) ? chain : null;
    }

    /** 宿主持有的定位任务。目标和首个关节的枢轴都在驱动端父刚体质心系内。 */
    public final class Chain {
        private final long revision;
        private final JointGraph graph;
        private final JointPose[] path;
        private final SubPart end;
        private final ModelInstance[] models;
        private final Matrix4f anchor;
        private final Vector3f origin;
        private final float length;
        private final float[] sampleAxes = new float[6];
        private IKChain binding;
        private final Vector3f target = new Vector3f();
        private boolean hasTarget;
        private boolean requested;

        /**
         * 物理线程或独占加载期保存路径快照，预计算挂点变换和各段长度之和。
         *
         * @param revision 装配绑定版本
         * @param graph 路径所属的关节图
         * @param path 从根到末端的非空驱动路径
         * @param end 末端刚体
         * @param tip 末端局部挂点（米）
         * @param orientation 局部单位四元数，空值使用单位旋转
         */
        private Chain(long revision, JointGraph graph, JointPose[] path, SubPart end, Vector3fc tip,
                      @Nullable Quaternionfc orientation) {
            this.revision = revision;
            this.graph = graph;
            this.path = path;
            this.end = end;
            anchor = new Matrix4f().translation(tip);
            if (orientation != null) anchor.rotate(orientation);
            origin = path[0].frames.a.getTranslation(new Vector3f());
            models = new ModelInstance[path.length + 1];
            float sum = 0;
            for (int i = 0; i < path.length; i++) {
                models[i] = path[i].socket.subPart.part.modelController.getModel();
                var next = i + 1 < path.length ? path[i + 1].frames.a.getTranslation(new Vector3f()) : tip;
                sum += path[i].frames.b.getTranslation(new Vector3f()).distance(next);
            }
            models[path.length] = end.part.modelController.getModel();
            length = sum;
        }

        public Vector3fc origin() { return origin; }
        public float length() { return length; }

        /**
         * 对已校验的链采样独立动画，原地将父刚体质心变换推进到末端刚体质心。入场后仅限物理线程。
         * pose 按驱动端子零件与骨骼名提供局部动画，缺失骨骼返回 null。被动轴取中性值。
         * 可在登记 IK 前使用，不改变播放层、关节目标或求解历史。
         */
        public void composeAnimation(Matrix4f transform, BiFunction<SubPart, String, KeyAnimData> pose) {
            for (var edge : path) {
                edge.composeAnimation(transform, name -> pose.apply(edge.socket.subPart, name), sampleAxes);
            }
        }

        /** 物理线程检查实际关节和成员归属。重装后由宿主重新选取末端点。 */
        public boolean isValid() {
            return isValid(true);
        }

        private boolean isValid(boolean live) {
            var assembly = end.part.assembly;
            if (controller.bindingRevision != revision || assembly == null || assembly.getSubsystemController() != controller
                    || assembly.getTopology().joints() != graph
                    || end.isDestroyed() || end.part.modelController.getModel() != models[path.length]) return false;
            for (int i = 0; i < path.length; i++) {
                var edge = path[i];
                var link = edge.socket;
                var peer = link.attachedConnector;
                var child = i + 1 == path.length ? end : path[i + 1].socket.subPart;
                if (link.subPart.part.assembly != assembly || link.subPart.isDestroyed()
                        || link.joint != edge.joint || peer == null || peer.subPart != child
                        || peer.joint != edge.joint || peer.attachedConnector != link || (live && edge.joint.getPhysicsSpace() == null)
                        || link.subPart.part.modelController.getModel() != models[i]) return false;
                if (edge.driver != null && ((live && !edge.driver.isActive()) || models[i] == null
                        || !models[i].getOrigin().getLocators().containsKey(link.attr.locatorName))) return false;
            }
            return true;
        }

        /** 混合前登记骨架空间点目标，立即复制。采样后仍可覆盖。 */
        public void submitPosition(Vector3fc goal) {
            requestPose();
            target.set(goal);
            hasTarget = true;
        }

        /** 混合前声明需要完整动画的路径。本步可以只读基础姿态，不提交目标。 */
        public void requestPose() {
            if (phase != Phase.REQUEST) throw new IllegalStateException("Pose already sampled");
            if (requested) return;
            requested = true;
            pending.add(this);
            for (var edge : path) {
                var part = edge.socket.subPart.part;
                if (edge.driver != null && !part.animController.getRequireFullPose()) {
                    fullPose.add(part);
                    part.animController.setRequireFullPose(true);
                }
            }
        }

        /** 仅本步采样成功的链有绑定。重建骨架时节点序号可以变化，不得跨步缓存。 */
        @Nullable
        public IKChain binding() {
            return requested && phase != Phase.REQUEST ? binding : null;
        }

        /** 从链首按零起算的关节序号。被动关节也占一个位置。 */
        public boolean driven(int index) {
            return index >= 0 && index < path.length && path[index].driver != null;
        }

        /** 第 index 个路径关节是否有允许 IK 调整的旋转轴，加载期也可查询。 */
        public boolean canRotate(int index) {
            if (index < 0 || index >= path.length) return false;
            for (var axis : path[index].definition.getAxes()) {
                if (axis.getWritable() && axis.getRotation()) return true;
            }
            return false;
        }

        /** 将关节的 Bullet 轴号映射到 Spark 姿态的 coordinates 数组下标，旋转顺序取自绑定。 */
        public int coordinateSlot(int index, int axis) {
            for (int i = 0; i < 6; i++) {
                if (path[index].frames.axis(i) == axis) return i;
            }
            throw new IllegalArgumentException("Invalid axis " + axis);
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

    /**
     * 物理线程按本步请求重建骨架和挂点，保留每条链各自的求解模式。
     * 未参与本步的路径释放关节保持量，旧绑定随骨架失效。
     */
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
            var anchor = new SkeletonAnchor(indices.get(chain.end), chain.anchor);
            chain.binding = rig.bind(anchor, indices.get(chain.path[0].socket.attachedConnector.subPart));
            bound.add(chain);
        }
    }

    /**
     * 物理线程在动画混合后调用。返回的原生骨架及姿态只在本步内使用，宿主不得改写基础姿态、
     * 增删绑定或自行开始下一步。读取基础 FK 后按优先级提交任务，再统一调用一次
     * {@link SkeletonInstance#solve()}。只读基础姿态时可以跳过求解。没有有效路径时返回空。
     */
    @Nullable
    public SkeletonInstance sample() {
        var sampled = sampleJoints();
        if (sampled != null) sampled.getBasePose().fk();
        return sampled;
    }

    /** 直接求解时由 Spark 计算 FK，无需提前更新全局矩阵。 */
    @Nullable
    SkeletonInstance sampleJoints() {
        if (phase != Phase.REQUEST) throw new IllegalStateException("Pose already sampled");
        for (int i = 0; i < pending.size();) {
            var chain = pending.get(i);
            if (!chain.isValid() || !compatible(chain, i)) {
                pending.remove(i);
                chain.hasTarget = false;
                chain.requested = false;
                chain.clearHistory();
            } else i++;
        }
        if (!pending.equals(bound)) rebuild();
        phase = Phase.SAMPLED;
        if (rig == null) return null;
        rig.beginStep();
        for (int i = 0; i < joints.size(); i++) joints.get(i).sample(rig);
        for (int i = 0; i < pending.size(); i++) {
            var chain = pending.get(i);
            if (chain.hasTarget) rig.submitPosition(chain.binding, chain.target);
        }
        return rig;
    }

    /** 求解和业务检查结束后才将 Spark 坐标交给关节驱动。 */
    void collectTargets() {
        if (phase != Phase.SAMPLED) throw new IllegalStateException("Expected sampled pose");
        for (int i = 0; i < joints.size(); i++) {
            var joint = joints.get(i);
            if (joint.driver != null) joint.solveTarget(rig);
        }
        phase = Phase.APPLIED;
    }

    @Nullable
    JointPose target(JointDriverSubsystem driver, New6Dof joint) {
        var edge = phase == Phase.APPLIED ? outputs.get(driver) : null;
        return edge != null && edge.joint == joint ? edge : null;
    }

    /** 归还本步要求完整采样的部件。宿主中止本步时也必须执行。 */
    public void finish() {
        phase = Phase.REQUEST;
        if (pending.isEmpty() && fullPose.isEmpty()) return;
        for (int i = 0; i < pending.size(); i++) {
            var chain = pending.get(i);
            chain.hasTarget = false;
            chain.requested = false;
        }
        pending.clear();
        for (int i = 0; i < fullPose.size(); i++) fullPose.get(i).animController.setRequireFullPose(false);
        fullPose.clear();
    }
}
