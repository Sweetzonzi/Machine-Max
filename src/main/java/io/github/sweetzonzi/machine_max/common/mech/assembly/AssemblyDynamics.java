package io.github.sweetzonzi.machine_max.common.mech.assembly;

import cn.solarmoon.spark_core.api.SparkLevel;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Quatd;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;

import java.util.ArrayList;

/**
 * 装配拓扑的动态成员在本次 Bullet 求解前的质量、质心、惯量与外载交付。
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
    private IPartAssembly owner;
    private AssemblyTopology<?> topology;
    private boolean sampled;
    private boolean translatable;
    private boolean centered;
    private long spaceId;
    private double dt;
    private int count;
    private double mass;
    private boolean checkedRotation;
    private boolean rotational;

    AssemblyDynamics() {}

    /**
     * 物理线程固定本步使用的拓扑实例，后续查询共享该宿主的质量属性。
     *
     * @param structure 宿主安装拓扑
     * @param assembly 当前装配体
     * @param seconds 单步时长，s
     * @return 进入求解前作用域时为真。地形冻结时允许设备清空读数，拒绝施力
     */
    boolean open(AssemblyTopology<?> structure, IPartAssembly assembly, double seconds) {
        if (assembly.getLevel().isClientSide() || !assembly.isPhysicsAttached()
                || !begin(SparkLevel.getPhysicsLevel(assembly.getLevel()).getWorld(), seconds)) return false;
        owner = assembly;
        topology = structure;
        return true;
    }

    /**
     * 物理线程检查挂入状态与载具的冻结门控。
     *
     * @param assembly 当前装配体
     * @return 可参与本步求解时为真
     */
    private static boolean available(IPartAssembly assembly) {
        return assembly.isPhysicsAttached() && (!(assembly instanceof VehicleCore vehicle)
                || ObjectManager.isVehicleActive(vehicle) && !vehicle.isWaitingForTerrain() && !vehicle.isPhysicsFrozen());
    }

    /**
     * 物理线程绑定刚体所在的物理空间。作用域必须成对打开和关闭。
     *
     * @param space 求解空间
     * @param seconds 单步时长，s
     * @return 空间与步长有效时为真
     */
    boolean begin(PhysicsSpace space, double seconds) {
        if (thread != null) throw new IllegalStateException("Assembly physics step already open");
        if (space == null || !(seconds > 0) || !Double.isFinite(seconds)) return false;
        thread = Thread.currentThread();
        spaceId = space.nativeId();
        dt = seconds;
        translatable = true;
        return true;
    }

    /** @return 当前物理线程的单步时长，s。步外或其他线程返回零。 */
    public double seconds() {
        return thread == Thread.currentThread() ? dt : 0;
    }

    /**
     * 物理线程核对安装位的所有权与刚体状态。单体施力只要求自身能响应平移。
     *
     * @param source 设备所在的子零件
     * @return 该安装位在本步可以施力时为真
     */
    public boolean accepts(SubPart source) {
        return thread == Thread.currentThread() && owner != null && source != null && available(owner)
                && source.part.assembly == owner && owner.getPartMap().get(source.part.uuid) == source.part
                && !source.isRemoved && dynamic(source.body, spaceId) && free(source.body.getLinearFactor(scratch));
    }

    /** 物理线程首次查询时遍历安装序。每个子零件独占一个刚体，受损但仍挂接的部件保留质量。 */
    private void sample() {
        if (sampled || topology == null) return;
        sampled = true;
        var parts = topology.installedParts();
        for (int i = 0; i < parts.size(); i++) {
            var part = parts.get(i);
            if (part.assembly != owner) continue;
            for (var sub : part.subParts.values()) {
                if (!sub.isRemoved) include(sub.body);
            }
        }
    }

    /**
     * 物理线程记录动态成员的计算槽。平移锁只影响整机交付，质量和质心查询包含锁轴成员。
     *
     * @param body 当前子零件的唯一刚体，静态代理及空间外的刚体跳过
     */
    void include(PhysicsRigidBody body) {
        if (!dynamic(body, spaceId)) return;
        double m = body.getMass();
        if (!(m > 0) || !Double.isFinite(m)) return;
        if (count == members.size()) members.add(new Member());
        Member member = members.get(count++);
        member.body = body;
        member.mass = m;
        mass += m;
        translatable &= free(body.getLinearFactor(scratch));
    }

    /** @return 物理线程判断全部成员是否可共享平移冲量，步外或空装配体返回假。 */
    public boolean canTranslate() {
        return mass() > 0 && translatable;
    }

    /**
     * 物理线程围绕首个成员累加相对位置。只有查询力臂或申请转动时才读位姿。
     *
     * @return 当前步能取得有限质心时为真
     */
    private boolean center() {
        if (mass() <= 0) return false;
        if (centered) return true;
        center.set(0, 0, 0);
        for (int i = 0; i < count; i++) {
            Member member = members.get(i);
            Vec3d r = member.body.getPhysicsLocationDp(member.offset);
            if (i == 0) reference.set(r);
            r.set(r.x - reference.x, r.y - reference.y, r.z - reference.z);
            center.x += r.x * member.mass;
            center.y += r.y * member.mass;
            center.z += r.z * member.mass;
        }
        center.set(center.x / mass, center.y / mass, center.z / mass);
        if (!Double.isFinite(center.x) || !Double.isFinite(center.y) || !Double.isFinite(center.z)) return false;
        for (int i = 0; i < count; i++) members.get(i).offset.subtractLocal(center);
        centered = true;
        return true;
    }

    /** 物理线程归还成员引用，保留工作区容量供后续物理步使用。 */
    public void close() {
        if (thread == null) return;
        if (thread != Thread.currentThread()) throw new IllegalStateException("Wrong assembly physics thread");
        thread = null;
        owner = null;
        topology = null;
        sampled = centered = false;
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
        if (thread != Thread.currentThread() || owner != null && !available(owner)) return 0;
        sample();
        return mass;
    }

    /**
     * 物理线程计算整机质心与指定参考点之差，先消去世界坐标的大数部分。
     *
     * @param origin 世界系参考位置，m
     * @param out 写入 C − origin，m。允许与 origin 相同，步外写零
     * @return 本步质心有效时为真
     */
    public boolean centerOffset(Vec3d origin, Vec3d out) {
        if (!center()) {
            out.set(0, 0, 0);
            return false;
        }
        out.set((reference.x - origin.x) + center.x, (reference.y - origin.y) + center.y,
                (reference.z - origin.z) + center.z);
        return true;
    }

    /**
     * 物理线程首次申请转动时合成完整惯量。锁轴或退化只影响含角冲量的请求。
     *
     * @return 本步所有成员都能按同一角速度增量转动时为真
     */
    public boolean canRotate() {
        if (!center()) return false;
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
     * 物理线程读取沿给定轴施加角冲量时，该轴角速度分量对应的有效惯量。
     * 取轴向逆惯量投影的倒数，与 {@link #applyImpulse} 共用本步的整机逆惯量张量。
     *
     * @param axis 非零世界系方向，长度任意
     * @return 有效惯量，kg·m²。轴无效、步外或无法整机转动时为零
     */
    public double effectiveInertia(Vector3f axis) {
        if (!Vector3f.isValidVector(axis) || !canRotate()) return 0;
        double x = axis.x, y = axis.y, z = axis.z;
        inverse.multiply(x, y, z, omega);
        double projection = x * omega.x + y * omega.y + z * omega.z;
        if (!(projection > 0)) return 0;
        double inertia = (x * x + y * y + z * z) / projection;
        return Double.isFinite(inertia) ? inertia : 0;
    }

    /**
     * 物理线程交付作用一整步的合力和合力矩。只有这个入口会乘步长。
     *
     * @param force 世界系合力，N
     * @param torqueAtCenter 绕整机质心的合力矩，N·m
     * @return 整机交付成功时为真，无效输入或装配体无法承担该载荷时为假
     */
    public boolean applyWrench(Vector3f force, Vector3f torqueAtCenter) {
        return apply(force, torqueAtCenter, dt);
    }

    /**
     * 物理线程交付已积分的线冲量与角冲量，保留关节相对运动。
     *
     * @param impulse 世界系线冲量，N·s
     * @param angularImpulseAtCenter 绕整机质心的角冲量，N·m·s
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
        if (!canTranslate() || !Vector3f.isValidVector(linear) || !Vector3f.isValidVector(spin)) return false;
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

}
