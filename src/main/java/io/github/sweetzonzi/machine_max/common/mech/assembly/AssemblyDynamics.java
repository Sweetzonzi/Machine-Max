package io.github.sweetzonzi.machine_max.common.mech.assembly;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Quatd;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * 一个实际连通分量在本次 Bullet 求解前的质量、质心、惯量与外载交付。
 * 只在权威物理线程借用，离开宿主的求解前回调即失效。所有输入均为世界系，调用者保留其所有权。
 */
public final class AssemblyDynamics {
    private static final class Member {
        PhysicsRigidBody body;
        double mass;
        final Vec3d offset = new Vec3d();
        final AssemblyInertia inertia = new AssemblyInertia();
        final Vector3f linear = new Vector3f();
        final Vector3f spin = new Vector3f();
    }

    private final ArrayList<Member> members = new ArrayList<>();
    private final Vec3d reference = new Vec3d();
    private final Vec3d center = new Vec3d();
    private final Vec3d omega = new Vec3d();
    private final Vec3d angular = new Vec3d();
    private final Vector3f scratch = new Vector3f();
    private final Quatd rotation = new Quatd();
    private final AssemblyInertia inverse = new AssemblyInertia();
    private Thread thread;
    private long spaceId;
    private double dt;
    private int count;
    private double mass;
    private boolean checkedRotation;
    private boolean rotational;

    AssemblyDynamics() {}

    /**
     * 物理线程以第一成员为参考点建立双精度质心，保留相对坐标。列表由连通分量遍历保证唯一。
     *
     * @param space 成员所属的同一物理空间
     * @param seconds 本步时长，s
     * @param bodies 当前实际连通的动态刚体
     * @return 任一成员无效或平动受限时整组拒绝，未对刚体写入
     */
    boolean prepare(PhysicsSpace space, double seconds, List<PhysicsRigidBody> bodies) {
        close();
        if (space == null || bodies.isEmpty() || !(seconds > 0) || !Double.isFinite(seconds)) return false;
        dt = seconds;
        spaceId = space.nativeId();
        center.set(0, 0, 0);
        for (int i = 0; i < bodies.size(); i++) {
            PhysicsRigidBody body = bodies.get(i);
            if (!dynamic(body, spaceId) || !free(body.getLinearFactor(scratch))) return false;
            double m = body.getMass();
            if (!(m > 0) || !Double.isFinite(m)) return false;
            if (count == members.size()) members.add(new Member());
            Member member = members.get(count++);
            member.body = body;
            member.mass = m;
            Vec3d r = body.getPhysicsLocationDp(member.offset);
            if (!Double.isFinite(r.x) || !Double.isFinite(r.y) || !Double.isFinite(r.z)) return false;
            if (i == 0) reference.set(r);
            r.set(r.x - reference.x, r.y - reference.y, r.z - reference.z);
            center.x += r.x * m;
            center.y += r.y * m;
            center.z += r.z * m;
            mass += m;
        }
        center.set(center.x / mass, center.y / mass, center.z / mass);
        if (!Double.isFinite(center.x) || !Double.isFinite(center.y) || !Double.isFinite(center.z)) return false;
        for (int i = 0; i < count; i++) {
            Vec3d r = members.get(i).offset;
            r.set(r.x - center.x, r.y - center.y, r.z - center.z);
        }
        thread = Thread.currentThread();
        return true;
    }

    /** 物理线程归还成员引用，保留工作区容量供后续物理步使用。 */
    void close() {
        thread = null;
        for (int i = 0; i < count; i++) members.get(i).body = null;
        count = 0;
        mass = 0;
        checkedRotation = rotational = false;
    }

    /**
     * 物理线程查询本步参与分配的质量。
     *
     * @return 动态成员总质量，kg。无有效作用域时为零
     */
    public double mass() {
        return thread == Thread.currentThread() ? mass : 0;
    }

    /**
     * 物理线程计算组质心与指定参考点之差，先消去世界坐标的大数部分。
     *
     * @param origin 世界系参考位置，m
     * @param out 写入 C − origin，m。允许与 origin 相同，步外写零
     */
    public void centerOffset(Vec3d origin, Vec3d out) {
        if (thread != Thread.currentThread()) out.set(0, 0, 0);
        else out.set((reference.x - origin.x) + center.x, (reference.y - origin.y) + center.y,
                (reference.z - origin.z) + center.z);
    }

    /**
     * 物理线程首次申请转动时合成完整惯量。锁轴或退化只影响含角冲量的请求。
     *
     * @return 本步所有成员都能按同一角速度增量转动时为真
     */
    public boolean canRotate() {
        if (thread != Thread.currentThread()) return false;
        if (checkedRotation) return rotational;
        checkedRotation = true;
        inverse.clear();
        for (int i = 0; i < count; i++) {
            Member member = members.get(i);
            if (!free(member.body.getAngularFactor(scratch))) return false;
            member.body.getInverseInertiaLocal(scratch);
            member.body.getPhysicsRotationDp(rotation);
            if (!member.inertia.setPrincipal(rotation, 1d / scratch.x, 1d / scratch.y, 1d / scratch.z)) return false;
            inverse.addShifted(member.inertia, member.mass, member.offset);
        }
        rotational = inverse.invert();
        return rotational;
    }

    /**
     * 物理线程交付作用一整步的合力和合力矩。只有这个入口会乘步长。
     *
     * @param force 世界系合力，N
     * @param torqueAtCenter 绕组质心的合力矩，N·m
     * @return 整组交付成功时为真，无效输入或当前组不能承担该载荷时为假
     */
    public boolean applyWrench(Vector3f force, Vector3f torqueAtCenter) {
        return apply(force, torqueAtCenter, dt);
    }

    /**
     * 物理线程交付已积分的线冲量与角冲量，保留关节相对运动。
     *
     * @param impulse 世界系线冲量，N·s
     * @param angularImpulseAtCenter 绕组质心的角冲量，N·m·s
     * @return 有效零输入成功且不唤醒。拒绝时所有成员保持原状
     */
    public boolean applyImpulse(Vector3f impulse, Vector3f angularImpulseAtCenter) {
        return apply(impulse, angularImpulseAtCenter, 1);
    }

    /**
     * 物理线程分两遍交付，只有全部成员的单精度输入都可表示才进入写入阶段。
     *
     * @param linear 平动输入
     * @param spin 转动输入
     * @param scale 力的积分时长或冲量的单位倍率
     * @return 本次交付是否有效
     */
    private boolean apply(Vector3f linear, Vector3f spin, double scale) {
        if (thread != Thread.currentThread() || !Vector3f.isValidVector(linear) || !Vector3f.isValidVector(spin)) return false;
        boolean rotate = nonzero(spin);
        if (rotate && !canRotate()) return false;
        double vx = linear.x * scale / mass, vy = linear.y * scale / mass, vz = linear.z * scale / mass;
        if (rotate) inverse.multiply(spin.x * scale, spin.y * scale, spin.z * scale, omega);
        for (int i = 0; i < count; i++) {
            Member m = members.get(i);
            if (!dynamic(m.body, spaceId) || !free(m.body.getLinearFactor(scratch))) return false;
            if (rotate) {
                if (!free(m.body.getAngularFactor(scratch))) return false;
                Vec3d r = m.offset;
                m.linear.set((float) (m.mass * (vx + omega.y * r.z - omega.z * r.y)),
                        (float) (m.mass * (vy + omega.z * r.x - omega.x * r.z)),
                        (float) (m.mass * (vz + omega.x * r.y - omega.y * r.x)));
                m.inertia.multiply(omega.x, omega.y, omega.z, angular);
                m.spin.set((float) angular.x, (float) angular.y, (float) angular.z);
                if (!Vector3f.isValidVector(m.spin)) return false;
            } else {
                m.linear.set((float) (m.mass * vx), (float) (m.mass * vy), (float) (m.mass * vz));
            }
            if (!Vector3f.isValidVector(m.linear)) return false;
        }
        for (int i = 0; i < count; i++) {
            Member m = members.get(i);
            boolean move = nonzero(m.linear);
            boolean turn = rotate && nonzero(m.spin);
            if (!move && !turn) continue;
            if (!m.body.isActive()) m.body.activate();
            if (move) m.body.applyCentralImpulse(m.linear);
            if (turn) m.body.applyTorqueImpulse(m.spin);
        }
        return true;
    }

    /** @return 物理线程仅允许空间匹配、在世且由动力学驱动的刚体参与。 */
    private static boolean dynamic(PhysicsRigidBody body, long spaceId) {
        return body != null && body.isInWorld() && body.isDynamic() && body.spaceId() == spaceId;
    }

    /** @return 物理线程检查三个方向都能完整响应载荷。 */
    private static boolean free(Vector3f factor) {
        return factor.x == 1 && factor.y == 1 && factor.z == 1;
    }

    /** @return 至少有一个非零分量时为真，避免平方时溢出或下溢。 */
    private static boolean nonzero(Vector3f v) {
        return v.x != 0 || v.y != 0 || v.z != 0;
    }

    /** 各宿主的求解前作用域。只有首次查询时才取得关节快照、遍历分量并建立质量属性。 */
    public static final class Step {
        private final IdentityHashMap<SubPart, AssemblyDynamics> components = new IdentityHashMap<>();
        private final IdentityHashMap<PhysicsRigidBody, Boolean> visited = new IdentityHashMap<>();
        private final ArrayList<SubPart> queue = new ArrayList<>();
        private final ArrayList<PhysicsRigidBody> bodies = new ArrayList<>();
        private final ArrayList<AssemblyDynamics> pool = new ArrayList<>();
        private int used;
        private IPartAssembly owner;
        private Thread thread;
        private JointGraph graph;
        private double seconds;

        /**
         * 权威物理线程打开当前宿主的作用域。没有正步长或宿主未挂入时保持关闭。
         *
         * @param assembly 本次求解的装配体
         * @param dt 物理步长，s
         */
        public void begin(IPartAssembly assembly, double dt) {
            if (thread != null) throw new IllegalStateException("Assembly physics step already open");
            if (!(dt > 0) || !Double.isFinite(dt) || assembly.getLevel().isClientSide() || !assembly.isPhysicsAttached()) return;
            owner = assembly;
            thread = Thread.currentThread();
            seconds = dt;
        }

        /** @return 当前物理线程打开的步长，s。步外或其他线程返回零。 */
        public double seconds() {
            return thread == Thread.currentThread() ? seconds : 0;
        }

        /**
         * 物理线程从来源沿本步在世关节遍历，按刚体身份去重。损坏成员保留质量，静态和运动学代理不能搭桥。
         *
         * @param source 施力设备或控制器所在的动态子零件
         * @return 同一物理步内共享的连通分量，无运行资格时返回 null
         */
        @Nullable
        public AssemblyDynamics dynamics(SubPart source) {
            if (thread != Thread.currentThread() || source == null || source.isRemoved
                    || source.part.assembly != owner || !owner.isPhysicsAttached()
                    || owner instanceof VehicleCore vehicle && (!ObjectManager.isVehicleActive(vehicle)
                    || vehicle.isWaitingForTerrain() || vehicle.isPhysicsFrozen())) return null;
            PhysicsSpace space = source.getPhysicsLevel().getWorld();
            if (space == null || !member(source, space.nativeId())) return null;
            JointGraph snapshot = owner.getTopology().joints();
            if (graph != snapshot) {
                if (used > 0) clearGroups();
                graph = snapshot;
            }
            AssemblyDynamics group = components.get(source);
            if (group != null) return group.thread == thread ? group : null;

            if (used == pool.size()) pool.add(new AssemblyDynamics());
            group = pool.get(used++);
            queue.add(source);
            components.put(source, group);
            for (int i = 0; i < queue.size(); i++) {
                SubPart node = queue.get(i);
                if (visited.put(node.body, Boolean.TRUE) == null) bodies.add(node.body);
                var edges = graph.incidentEdges(node);
                for (int k = 0; k < edges.size(); k++) {
                    JointGraph.Edge edge = edges.get(k);
                    var joint = edge.joint();
                    if (joint == null || joint.getPhysicsSpace() != space || !joint.isEnabled()) continue;
                    SubPart next = edge.a().subPart == node ? edge.b().subPart : edge.a().subPart;
                    if (components.containsKey(next) || !member(next, space.nativeId())) continue;
                    components.put(next, group);
                    queue.add(next);
                }
            }
            boolean valid = group.prepare(space, seconds, bodies);
            bodies.clear();
            queue.clear();
            visited.clear();
            return valid ? group : null;
        }

        /**
         * 物理线程核对成员的宿主和物理空间。拓扑快照中可能有已转移但未完成拆分的节点。
         *
         * @param sub 候选成员
         * @param spaceId 求解空间的 native 身份
         * @return 成员当步可用时为真
         */
        private boolean member(SubPart sub, long spaceId) {
            return !sub.isRemoved && sub.part.assembly == owner && owner.getPartMap().get(sub.part.uuid) == sub.part
                    && dynamic(sub.body, spaceId);
        }

        /** 物理线程在拓扑快照切换或离开本步时归还所有分量。 */
        private void clearGroups() {
            for (int i = 0; i < used; i++) pool.get(i).close();
            components.clear();
            used = 0;
        }

        /** 物理线程在宿主的 finally 块中关闭本步，解除对成员、关节图和宿主的引用。 */
        public void end() {
            if (thread == null) return;
            if (thread != Thread.currentThread()) throw new IllegalStateException("Wrong assembly physics thread");
            if (used > 0) clearGroups();
            if (!queue.isEmpty()) queue.clear();
            if (!bodies.isEmpty()) bodies.clear();
            if (!visited.isEmpty()) visited.clear();
            graph = null;
            owner = null;
            thread = null;
        }
    }
}
