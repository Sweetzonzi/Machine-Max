package io.github.sweetzonzi.machine_max.common.mech.part;

import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.event.NeedsCollisionEvent;
import cn.solarmoon.spark_core.event.PhysicsContactEvent;
import cn.solarmoon.spark_core.physics.body.ManifoldPoint;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyState;
import cn.solarmoon.spark_core.physics.terrain.SectionSnapshot;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.ArmorLevel;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableRigidObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IModularSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.SubPartAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.part.buoyancy.BuoyancyHandler;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionHandler;
import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.data.CustomConnectorData;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.damage.SubPartArmor;
import io.github.sweetzonzi.machine_max.common.mech.part.damage.SubPartDamageHandler;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import net.minecraft.world.phys.Vec3;
import io.github.sweetzonzi.machine_max.common.mech.part.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.InteractBox;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.InteractBoxes;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.util.ShapeHelper;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.MassUtil;
import cn.solarmoon.spark_core.physics.terrain.climb.ClimbRange;
import cn.solarmoon.spark_core.physics.terrain.climb.ClimbWall;
import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField;
import cn.solarmoon.spark_core.physics.terrain.climb.TerrainSamples;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

@EventBusSubscriber
@Getter
public class SubPart extends DestroyableRigidObject implements ISubsystemHost {
    /** 轮面支撑的运行时同步字段，默认无支撑。 */
    private static final EntityDataAccessor<Boolean> WHEEL_SUPPORTED_ID =
            SynchedEntityData.defineId(SubPart.class, EntityDataSerializers.BOOLEAN);
    /** 服务端物理线程独占的本步接触累积。 */
    @Getter(AccessLevel.NONE)
    private boolean wheelSupportThisStep;
    /** 服务端物理步末发布的支撑结果，供主线程同步。 */
    @Getter(AccessLevel.NONE)
    private volatile boolean completedWheelSupport;
    /** 物理线程独占：分别保存本步候选和上一完成步的代表支撑点，不持有原生接触点 ID。 */
    private WheelSupportContact wheelContactThisStep;
    private WheelSupportContact completedWheelContact;

    /** 轮侧保存世界力臂，对侧保存局部接触点；距离越小，接触越深。 */
    private record WheelSupportContact(PhysicsRigidBody roadBody, Vector3f wheelArmWorld,
                                       Vector3f roadLocalPoint, Vector3f normal, float distance, int hitBox) {}
    /** 摧毁时由主线程置位，物理步和网络镜像据此拒绝新的支撑结果。 */
    @Getter(AccessLevel.NONE)
    private volatile boolean wheelSupportDisabled;
    /** 客户端主线程发布的同步镜像，渲染线程直接读取。 */
    @Getter(AccessLevel.NONE)
    private volatile boolean wheelSupported;
    /** 主机摧毁时的有效停用通知不改 active 值，但需在每端各发一次。 */
    private boolean destroyedSubsystemsNotified;

    /** 服务端读物理步末结果，客户端读同步镜像。 */
    public boolean isWheelSupported() {
        return level.isClientSide() ? wheelSupported : !isRemoved && !wheelSupportDisabled && completedWheelSupport;
    }

    /**
     * 物理线程：以可用的代表支撑点比较胎面承载几何，供分件轮组选择一个胎面。
     *
     * @return 上一完成步的接触分离距离（m）；没有可用支撑点时返回正无穷
     */
    public float wheelSupportContactDistance() {
        var contact = completedWheelContact;
        return contact != null && isWheelSupported() && body.isInWorld() && contact.roadBody().isInWorld()
                && !isTrackContact(contact.hitBox())
                ? contact.distance() : Float.POSITIVE_INFINITY;
    }

    /**
     * 服务端物理线程：使用上一完成步的支撑几何与当前刚体速度，读取轮心和胎面的纵向运动。
     * 对移动或转动的路面，扣除其在接触点处的世界速度。
     *
     * @return 可供 ABS 使用的轮面运动；无支撑点或速度无效时返回 {@code null}
     */
    public @Nullable DynamicUtil.WheelContactMotion supportedWheelMotion() {
        if (!Float.isFinite(wheelSupportContactDistance())) return null;
        var contact = completedWheelContact;
        var rotation = body.getPhysicsRotation(null);
        Vector3f centerVelocity = body.getLinearVelocity(null);
        if (!contact.roadBody().isStatic() || contact.roadBody().isKinematic()) {
            centerVelocity.subtractLocal(MMMath.relPointWorldVel(contact.roadLocalPoint(), contact.roadBody()));
        }
        // 轮胎自转会更换接地的胎面材料点，不能用当前轮转角旋转上一接触的力臂。
        var wheelVelocity = body.getAngularVelocity(null).cross(contact.wheelArmWorld());
        return DynamicUtil.projectWheelContactMotion(centerVelocity, wheelVelocity, contact.normal(),
                MMMath.localVectorToWorldVector(Vector3f.UNIT_X, rotation));
    }

    /**
     * 物理线程旁路采样，取静态路面纵向滑移。
     *
     * @param axle 世界空间滚动轴
     * @param forward 调用方提供的滚动方向缓冲
     * @param scratch 调用方提供的速度缓冲
     * @return 纵向滑移率，范围 0 到 1，移动支承、无接触或方向退化时返回 NaN
     */
    public double wheelSlip(Vector3f axle, Vector3f forward, Vector3f scratch) {
        var contact = completedWheelContact;
        if (contact == null || !contact.roadBody().isStatic() || contact.roadBody().isKinematic()
                || !Float.isFinite(wheelSupportContactDistance()))
            return Double.NaN;
        contact.normal().cross(axle, forward);
        if (forward.lengthSquared() < 1e-8f) return Double.NaN;
        forward.multLocal(1f / (float) Math.sqrt(forward.lengthSquared()));
        float center = body.getLinearVelocity(scratch).dot(forward);
        float rolling = -body.getAngularVelocity(scratch).cross(contact.wheelArmWorld(), scratch).dot(forward);
        return Math.min(1, Math.abs(rolling - center) / Math.max(.1f, Math.max(Math.abs(rolling), Math.abs(center))));
    }

    /**
     * 读取物理快照中的世界空间刚体包围盒，供载具包络等物理查询使用。
     *
     * @return 当前快照的世界空间包围盒；物理快照尚未生成时返回 null
     */
    @Nullable
    public AABB getPhysicsBoundingBox() {
        var state = body.getBodyStateOrNull();
        if (state == null) return null;
        BoundingBox bounds = state.getCachedBoundingBox();
        if (bounds == null) return null;
        Vector3f center = bounds.getCenter(null);
        double x = center.x;
        double y = center.y;
        double z = center.z;
        double ex = bounds.getXExtent();
        double ey = bounds.getYExtent();
        double ez = bounds.getZExtent();
        return new AABB(x - ex, y - ey, z - ez, x + ex, y + ey, z + ez);
    }

    //渲染与交互
    /** 客户端 tick 缓存的世界剔除盒，覆盖整个帧内插值区间。 */
    @Nullable
    @Getter(AccessLevel.NONE)
    private AABB renderBoundingBox;

    /** 读取剔除盒，不重算或分配；缓存尚未就绪时返回 null。 */
    @Nullable
    public AABB getRenderBoundingBox() {
        return renderBoundingBox;
    }

    /** 呈现区间换样时废弃旧盒，等待本 tick 的物理快照采集完毕后重新发布。 */
    @Override
    protected void onPresentationPoseAdvanced() {
        renderBoundingBox = null;
        super.onPresentationPoseAdvanced();
    }

    /**
     * 客户端主线程为剔除计算整个呈现区间的保守包络，保留半格装饰余量。
     * @param state 与装配体几何共享的单件快照
     * @return 世界范围（格），未挂入或无快照时为空
     */
    @Nullable
    private AABB buildRenderBoundingBox(@Nullable PhysicsBodyState state) {
        if (state == null || !body.isInWorld()) return null;
        BoundingBox bounds = state.getCachedBoundingBox();
        if (bounds == null) return null;

        Transform sampled = state.getTransform();
        Transform start = oldTransform;
        Transform end = transform;
        Vector3f origin = sampled.getTranslation();
        Vector3f from = start.getTranslation();
        Vector3f to = end.getTranslation();
        Vector3f center = bounds.getCenter(null);
        double ex = bounds.getXExtent();
        double ey = bounds.getYExtent();
        double ez = bounds.getZExtent();

        // 快照通常对应呈现右端。若物理掉步，连同快照到右端的转动一起计入余量。
        double chord = Math.min(1.0, rotationChord(sampled.getRotation(), end.getRotation())
                + rotationChord(end.getRotation(), start.getRotation()));
        double rx = Math.abs((double) center.x - origin.x) + ex;
        double ry = Math.abs((double) center.y - origin.y) + ey;
        double rz = Math.abs((double) center.z - origin.z) + ez;
        double margin = 0.5 + 2.0 * Math.sqrt(rx * rx + ry * ry + rz * rz) * chord;

        // 平移是线性插值。逐轴取两个端点相对快照的偏移，比按全程距离等量外扩更紧。
        double minX = center.x - ex - margin + Math.min(0.0, (double) Math.min(from.x, to.x) - origin.x);
        double minY = center.y - ey - margin + Math.min(0.0, (double) Math.min(from.y, to.y) - origin.y);
        double minZ = center.z - ez - margin + Math.min(0.0, (double) Math.min(from.z, to.z) - origin.z);
        double maxX = center.x + ex + margin + Math.max(0.0, (double) Math.max(from.x, to.x) - origin.x);
        double maxY = center.y + ey + margin + Math.max(0.0, (double) Math.max(from.y, to.y) - origin.y);
        double maxZ = center.z + ez + margin + Math.max(0.0, (double) Math.max(from.z, to.z) - origin.z);
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)) return null;
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** 最短旋转的半角正弦；乘以包络半径的两倍即该旋转造成的最大弦长。 */
    private static double rotationChord(Quaternion a, Quaternion b) {
        double dot = MyQuaternion.dot(a, b);
        return Math.sqrt(Math.max(0.0, 1.0 - dot * dot));
    }

    /** 所属履带（可空）。装配接线写入；销毁 / 摩擦 / 伤害三条路径共用这一个查询入口。 */
    @Nullable
    public volatile TrackLink trackLink;
    //游戏机制
    /** 宿主按变体声明顺序逐个构造子零件，序号在运行期间固定。 */
    public final int declarationIndex;
    public final AbstractPart<?> part;
    public String name;
    public final SubPartAttr attr;
    public final ConcurrentHashMap<String, HitBox> hitBoxes = new ConcurrentHashMap<>();

    /** 主线程写入、渲染线程读取。每个子件独立发布有界的只读列表。 */
    private volatile List<HitDecal> hitDecals = List.of();

    /** 主线程为一次接触保留一个名额，同位置重复命中分别计数。
     * @param hit 已确定的位姿或等待弹种的接触
     */
    public void addHitDecal(HitDecal hit) {
        var next = new ArrayList<HitDecal>(Math.min(hitDecals.size() + 1, HitDecal.LIMIT));
        if (hitDecals.size() == HitDecal.LIMIT) next.addAll(hitDecals.subList(1, HitDecal.LIMIT));
        else next.addAll(hitDecals);
        next.add(hit);
        hitDecals = Collections.unmodifiableList(next);
    }

    /**
     * 客户端主线程在整批弹丸登记后就地回填等待项。每个子件每批至多复制一次队列。
     * @return 有尚未登记的弹丸时为真，维修、淘汰或快照覆盖的记录不会重建
     */
    public boolean resolvePendingHitDecals() {
        var hits = hitDecals;
        List<HitDecal> resolved = null;
        boolean waiting = false;
        for (int i = 0; i < hits.size(); i++) {
            if (!(hits.get(i) instanceof HitDecal.Pending p)) continue;
            if (ObjectManager.getDestroyableObject(level, p.projectileId()) instanceof BallisticProjectile projectile) {
                if (resolved == null) resolved = new ArrayList<>(hits);
                resolved.set(i, p.contact().resolve(projectile.getCaliber(), p.result(), p.style()));
            } else {
                waiting = true;
            }
        }
        if (resolved != null) hitDecals = Collections.unmodifiableList(resolved);
        return waiting;
    }

    /** 主线程按子件安装挂入或读档快照，空表清空该子件。
     * @param hits 按时间排列的完整队列
     */
    public void syncHitDecals(List<HitDecal> hits) {
        if (hits.size() > HitDecal.LIMIT) hits = hits.subList(hits.size() - HitDecal.LIMIT, hits.size());
        if (!hitDecals.equals(hits)) hitDecals = List.copyOf(hits);
    }

    /** 主线程清理队首，满修时传入队列容量。
     * @param count 清理数量，范围 1 到 64
     */
    public void removeHitDecals(int count) {
        hitDecals = count >= hitDecals.size() ? List.of() : List.copyOf(hitDecals.subList(count, hitDecals.size()));
    }

    public final InteractBoxes interactBoxes;//交互判定
    /**
     * 子系统表：迭代序 = 内容包声明序，构造期写定，此后不再增删。
     * <p>按名读取走 {@link #findOwnSubsystem(String)}；线上序号按迭代位置读写，见
     * {@link #subsystemIndex(AbstractSubsystem)} / {@link #subsystemAt(int)}。</p>
     */
    @Getter(AccessLevel.NONE)
    private final LinkedHashMap<String, AbstractSubsystem> subsystems = LinkedHashMap.newLinkedHashMap(1);
    /** 预设点仅在构造期写入，迭代顺序为内容包声明序。 */
    public final LinkedHashMap<String, AbstractConnector> connectors = LinkedHashMap.newLinkedHashMap(1);
    /** 只在主线程增删，按创建序发布不可变列表，物理子步持有的快照不受增删影响。 */
    @Getter(AccessLevel.NONE)
    private volatile List<SimpleConnector> customConnectors = List.of();

    /** 按存档名称查找预设点或自定义孔。 */
    @Nullable
    public AbstractConnector getConnector(String key) {
        var preset = connectors.get(key);
        return preset != null ? preset : findCustomConnector(key);
    }

    /** 孔位数量有限，按名称查询直接扫描当前快照。 */
    @Nullable
    private SimpleConnector findCustomConnector(String key) {
        for (var hole : customConnectors) {
            if (hole.name.equals(key)) return hole;
        }
        return null;
    }

    /** 统一遍历顺序：预设点在前，空闲和已占用的动态孔在后。无孔时不分配合并视图。 */
    public Iterable<AbstractConnector> orderedConnectors() {
        var holes = customConnectors;
        return holes.isEmpty() ? connectors.values() : com.google.common.collect.Iterables.concat(connectors.values(), holes);
    }

    /** 每个子零件最多允许打 32 个孔，已占用的孔也计入上限。 */
    public boolean atDrillLimit() {
        return customConnectors.size() >= 32;
    }

    /** 孔距要覆盖选取框，避免相邻孔难以独立选中；给 0.25 m 网格边界留出浮点换基误差。 */
    public boolean hasDrillClearance(Vector3f local) {
        for (var point : orderedConnectors()) {
            if (!point.internal && point.offsetFromMassCenter.getTranslation().distance(local) < 0.25f - 1e-5f) return false;
        }
        return true;
    }

    /** 用表内实例确认孔的归属；同名预设点和已过期的选取框均不合格。 */
    public boolean isCustomConnector(AbstractConnector connector) {
        return findCustomConnector(connector.name) == connector;
    }

    /** 主线程按创建序导出，运行态无需再为连接点维护来源字段。 */
    public List<CustomConnectorData> customConnectorData() {
        return customConnectors.stream().map(CustomConnectorData::of).toList();
    }

    /** 主线程或离线构造阶段注册孔位；由调用方决定是否挂入物理世界。 */
    public SimpleConnector addCustomConnector(CustomConnectorData data) {
        String key = data.name();
        var attr = new ConnectorAttr(key, data.definition(), null, "", Map.of(), Map.of(), false);
        if (!attr.isSimpleConnector() || part.findConnector(key) != null) {
            throw new IllegalArgumentException("无效或重复的自定义连接点：" + name + "/" + key);
        }
        var connector = new SimpleConnector(key, attr, this, data.offsetFromMassCenter().toTransform());
        var index = Pair.of(name, key);
        var next = new ArrayList<>(customConnectors);
        next.add(connector);
        part.allConnectors.put(index, connector);
        part.externalConnectors.put(index, connector);
        customConnectors = List.copyOf(next);
        return connector;
    }

    /** 主线程只从动态表填平指定的空孔，不影响预设点序号。 */
    public boolean fillCustomConnector(String key) {
        var connector = findCustomConnector(key);
        if (connector == null || connector.hasPart()) return false;
        var index = Pair.of(name, key);
        var next = new ArrayList<>(customConnectors);
        next.remove(connector);
        part.allConnectors.remove(index, connector);
        part.externalConnectors.remove(index, connector);
        customConnectors = List.copyOf(next);
        connector.destroy();
        return true;
    }
    /** 子系统额外质量映射表（子系统名称 → 额外质量值 kg），由 ISubsystemHost.updateExtraMass() 管理 */
    private final ConcurrentHashMap<String, Float> extraMassMap = new ConcurrentHashMap<>();
    @Getter(AccessLevel.NONE)
    private final SubPartDamageHandler damageHandler = new SubPartDamageHandler(this);
    @Getter(AccessLevel.NONE)
    private final SubPartArmor armor = new SubPartArmor(this);
    //物理
    public final boolean GROUND_COLLISION_ONLY;//是否仅和零件之下的地面方块碰撞
    public final float stepHeight;
    public Vec3 projectedArea = null;
    /** 服务端启用高度场的零件在本步采样的最低点。禁用攀爬时不采样。 */
    public float bodyMinY = -99999;
    public final HashSet<BlockPos> climbableBlocks = new HashSet<>();
    /** 开启 {@code climb_assist} 时的预扫高度场；非辅助地面零件走 {@link #lazyGroundCache} 懒分配。 */
    @Nullable
    public final LocalHeightField heightField;
    /** 非辅助地面零件（{@code ground && !climb_assist}）的单步列去重与按需 2 槽高度场缓存。 */
    @Nullable
    @Getter(AccessLevel.NONE)
    private final LazyGroundCache lazyGroundCache;
    public final CollisionHandler collisionHandler;
    @Nullable
    private final BuoyancyHandler buoyancyHandler;
    @Nullable
    @Getter(AccessLevel.NONE)
    private final AerodynamicsHandler aerodynamicsHandler;
    /** 物理线程采集本步世界线速度，供气动力门控和攀爬范围预测共用。 */
    private final Vector3f tmpWorldVel = new Vector3f();

    /**
     * 缓存复合碰撞形状中的地形接触子形状，用于计算真实最低点与轮面球心。
     * 碰撞形状创建后不再变化，因此该缓存随子零件生命周期复用。
     */
    @Getter(AccessLevel.NONE)
    private final TerrainGeometry terrainGeometry;

    /** 物理线程每个零件实例只报告一次非法接触索引。 */
    @Getter(AccessLevel.NONE)
    private boolean invalidContactReported;

    // === 性能优化缓存：LocalHeightField.rebuild ===
    /** 上次重建高度场时的中心方块X坐标 */
    private int lastHFBlockX = Integer.MIN_VALUE;
    /** 上次重建高度场时的中心方块Z坐标 */
    private int lastHFBlockZ = Integer.MIN_VALUE;

    /**
     * 创建子零件刚体及其碰撞、地形和交互运行时数据，按服务端配置初始化浮力和气动力处理器。
     * <p>地形几何缓存直接读取已经按变体构建的复合碰撞形状，不改变形状或质心换基结果。</p>
     * <p>调用线程：主线程。</p>
     *
     * @param name 子零件在所属部件中的声明名
     * @param part 所属部件，提供世界、变体及装配体上下文
     * @param attr 子零件属性，包含质量、碰撞形状、轮面和交互区定义
     */
    public SubPart(String name, AbstractPart<?> part, SubPartAttr attr) {
        super(part.level, attr.getCollisionShape(part.variant), attr.mass);
        this.part = part;
        this.declarationIndex = part.subParts.size();
        this.name = name;
        this.attr = attr;
        this.terrainGeometry = attr.blockCollision.collidesWithTerrain() || !attr.wheelRadius.isEmpty()
                ? new TerrainGeometry(collisionShape, attr.isWheelSurface, attr.massCenterTransform.getRotation()) : null;
        if (!attr.interactBoxes.isEmpty()) {
            this.interactBoxes = new InteractBoxes(this, attr.interactBoxes, attr.getInteractBoxShape(part.variant));
        } else this.interactBoxes = null;
        PhysicsBodyExtensionKt.setOwner(this.body, this);
        this.body.setSleepingThresholds(0.1f, 0.1f);
        this.body.setProtectGravity(true);
        if (part.getLevel().isClientSide()) {
            this.body.setKinematic(true);
        }
        Vector3f inverseInertia = new Vector3f();
        this.body.getInverseInertiaLocal(inverseInertia);
        this.body.setFriction(1.0f);
        this.body.setCollisionGroup(CollisionGroups.PHYSICS_BODY);
        this.body.setCollideWithGroups(CollisionGroups.PHYSICS_BODY);
        this.body.addCollideWithGroup(CollisionGroups.PAWN);
        if (attr.blockCollision == SubPartAttr.BlockCollisionType.TRUE) {
            GROUND_COLLISION_ONLY = false;
            this.body.addCollideWithGroup(CollisionGroups.TERRAIN);
        } else if (attr.blockCollision.collidesWithTerrain()) {
            GROUND_COLLISION_ONLY = true;
            this.body.addCollideWithGroup(CollisionGroups.TERRAIN);
        } else {
            GROUND_COLLISION_ONLY = false;
        }
        this.heightField = !level.isClientSide() && GROUND_COLLISION_ONLY && attr.climbAssist
                ? new LocalHeightField(LazyGroundCache.FIELD_RADIUS) : null;
        this.lazyGroundCache = !level.isClientSide() && GROUND_COLLISION_ONLY && !attr.climbAssist
                ? new LazyGroundCache() : null;
        this.stepHeight = attr.stepHeight;
        this.projectedArea = attr.projectedArea;
        this.collisionHandler = new CollisionHandler(this);
        this.buoyancyHandler = !level.isClientSide() && attr.getBuoyancyGeometry().pointCount() > 0
                ? new BuoyancyHandler(this) : null;
        this.aerodynamicsHandler = !level.isClientSide() && !attr.hydrodynamics.isEmpty()
                ? new AerodynamicsHandler(this) : null;
        //各类回调
        PhysicsBodyExtensionKt.onCollidePre(this.body, event -> ObjectManager.canTickObject(this)
                && this.collisionHandler.onPreContact(event.getO1(), event.getO2(),
                        event.getO1Point(), event.getO2Point(), event.getO1Point().getId()));
        PhysicsBodyExtensionKt.onCollideProcessed(this.body, event -> {
            if (ObjectManager.canTickObject(this)) this.collisionHandler.onContactProcessed(
                    event.getO1(), event.getO2(),
                    event.getO1Point(), event.getO2Point(),
                    event.getO1Point().getId());
            return null;
        });
    }

    /**
     * 本子零件直接持有的子系统，迭代序 = 内容包声明序。
     * <p>只交值、不交键：需要按名查本子零件时用 {@link #findOwnSubsystem(String)}，需要 Part 域解析时用
     * {@link #findSubsystem(String)}。返回容器视图，不要在遍历中结构修改。</p>
     */
    public Collection<AbstractSubsystem> ownSubsystems() {
        return subsystems.values();
    }

    /**
     * 只在本子零件内按名查子系统：网络包与存档按 {@code (子零件, 名字)} 定位，精度高于 Part 级唯一性。
     *
     * @param name 子系统名
     * @return 本子零件上的该子系统；不存在时返回 {@code null}
     */
    @Nullable
    public AbstractSubsystem findOwnSubsystem(String name) {
        return subsystems.get(name);
    }

    /**
     * 在本部件（Part）全域按名查子系统：信号具名目标与 MoLang {@code local.*} 走这条。
     * <p>子系统 / 交互区 / 连接点三类名字共用一套命名空间，Part 内唯一性由解码期校验保证。</p>
     *
     * @param name 子系统名
     * @return 本部件内该名字的子系统；不存在时返回 {@code null}
     */
    @Nullable
    public AbstractSubsystem findSubsystem(String name) {
        return part.findSubsystem(name);
    }

    /**
     * 子系统在本子零件声明序中的位置，供线上载荷编码序号。
     *
     * <p>线上地址是 {@code (子零件 ID, 序号)} 二元组：载荷里的子零件 ID 已限定容器，序号只需在该容器内
     * 唯一，因此不需要 Part 级编号。位置取声明序 {@code LinkedHashMap} 的迭代位置；容器只整体清空、
     * 从不部分删减，位置对存活子系统因此稳定。发送侧每包扫一次，子零件内至多几十项。</p>
     *
     * @param subsystem 子系统实例
     * @return 声明序位置（0 起）；不在本子零件内时返回 {@code -1}
     */
    public int subsystemIndex(AbstractSubsystem subsystem) {
        int index = 0;
        for (AbstractSubsystem candidate : subsystems.values()) {
            if (candidate == subsystem) return index;
            index++;
        }
        return -1;
    }

    /**
     * 按声明序位置取本子零件上的子系统：线上载荷以 {@code (子零件 ID, 序号)} 定位。
     *
     * <p>越界、或该位置已随子系统容器销毁而消失时返回 {@code null}，调用方整包丢弃，
     * 不回退按名字再查——回退会把「序号错了」变成「有时对有时错」。</p>
     *
     * @param index 声明序位置（0 起）
     * @return 该位置的子系统；不存在时为 {@code null}
     */
    @Nullable
    public AbstractSubsystem subsystemAt(int index) {
        if (index < 0) return null;
        int position = 0;
        for (AbstractSubsystem candidate : subsystems.values()) {
            if (position++ == index) return candidate;
        }
        return null;
    }

    /**
     * 连接点在本子零件当前结构中的位置，与装配体同步条目使用相同的序号。
     * <p>与子系统同形：地址是 {@code (子零件 ID, 序号)}，顺序为预设声明序接动态创建序。</p>
     *
     * @param connector 连接点实例
     * @return 声明序位置（0 起）；不在本子零件内时返回 {@code -1}
     */
    public int connectorIndex(AbstractConnector connector) {
        int index = 0;
        for (AbstractConnector candidate : orderedConnectors()) {
            if (candidate == connector) return index;
            index++;
        }
        return -1;
    }

    /**
     * 按声明序位置取本子零件上的连接点；越界时返回 {@code null}，调用方整包丢弃。
     *
     * @param index 声明序位置（0 起）
     * @return 该位置的连接点；不存在时为 {@code null}
     */
    @Nullable
    public AbstractConnector getConnector(int index) {
        if (index < 0) return null;
        int offset = index - connectors.size();
        if (offset >= 0) {
            var holes = customConnectors;
            return offset < holes.size() ? holes.get(offset) : null;
        }
        int position = 0;
        for (AbstractConnector candidate : connectors.values()) {
            if (position++ == index) return candidate;
        }
        return null;
    }

    /**
     * 安装一个子系统：以声明的名字写入本子零件的声明序表，并订阅所属部件的 local 总线。
     * <p>结构构造期由 {@link AbstractPart} 按声明序逐个调用；子系统表在构造完成后不再增删。
     * 容器键取内容定义里的声明名而不是 {@link AbstractSubsystem#getName()}——后者是虚拟分派，
     * 脚本子系统可经 Hook 覆写，存档与网络包定位用的仍是声明名。</p>
     *
     * @param name      子系统在内容定义里的声明名
     * @param subsystem 待安装的子系统
     */
    public void installSubsystem(String name, AbstractSubsystem subsystem) {
        subsystems.put(name, subsystem);
        part.subscribe(subsystem);
    }

    @Override
    protected void defineSyncedData(SynchedEntityData.Builder builder) {
        super.defineSyncedData(builder);
        builder.define(WHEEL_SUPPORTED_ID, false);
    }

    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        // 客户端主线程读同步表，再把结果发布给渲染线程。
        if (level.isClientSide() && key.equals(WHEEL_SUPPORTED_ID)) {
            wheelSupported = !wheelSupportDisabled && !isRemoved && getSyncedData().get(WHEEL_SUPPORTED_ID);
        }
    }

    /** 在消耗脏字段前核对位置与旋转，其他字段可和重复位姿一起下发。 */
    public boolean hasDirtyPose() {
        return syncedData.itemsById[DATA_POS_ID.id()].isDirty() || syncedData.itemsById[DATA_ROT_ID.id()].isDirty();
    }

    /** 服务端主线程，整组发送完整位姿时补齐每个成员的位置和旋转。 */
    public List<SynchedEntityData.DataValue<?>> packSyncValues() {
        var dirty = syncedData.packDirty();
        List<SynchedEntityData.DataValue<?>> values = dirty == null ? new ArrayList<>(2) : dirty;
        boolean position = false;
        boolean rotation = false;
        for (var value : values) {
            if (value.id() == DATA_POS_ID.id()) position = true;
            if (value.id() == DATA_ROT_ID.id()) rotation = true;
        }
        if (!position) values.add(SynchedEntityData.DataValue.create(DATA_POS_ID, syncedData.get(DATA_POS_ID)));
        if (!rotation) values.add(SynchedEntityData.DataValue.create(DATA_ROT_ID, syncedData.get(DATA_ROT_ID)));
        return values;
    }

    /**
     * 双方的碰撞处理都已执行，此处按轮面归一化 A/B 顺序并汇总最终接触几何。
     */
    @SubscribeEvent
    public static void onWheelSupportContact(PhysicsContactEvent.Process event) {
        var ownerA = PhysicsBodyExtensionKt.getOwner(event.getO1());
        var ownerB = PhysicsBodyExtensionKt.getOwner(event.getO2());
        if (ownerA instanceof SubPart a) a.collectWheelSupport(ownerB, event.getO2(), event.getO1Point(), event.getO2Point());
        if (ownerB instanceof SubPart b) b.collectWheelSupport(ownerA, event.getO1(), event.getO2Point(), event.getO1Point());
    }

    /**
     * 服务端物理线程：合并本步支撑；为轮胎制动选取最深的合格轮面接触。
     *
     * @param other 接触对方的物理宿主
     * @param otherBody 接触对方的碰撞体，用于查询移动地面的速度
     * @param wheelPoint 本轮接触点
     * @param otherPoint 对方接触点及指向轮面的法线
     */
    private void collectWheelSupport(Object other, PhysicsCollisionObject otherBody,
                                     ManifoldPoint wheelPoint, ManifoldPoint otherPoint) {
        if (level.isClientSide() || wheelSupportDisabled || attr.getWheelHalfWidths().isEmpty()
                || !ObjectManager.canTickObject(this)) return;
        float distance = wheelPoint.getDistance();
        if (wheelContactThisStep != null && distance >= wheelContactThisStep.distance()) return;
        if (!collisionHandler.isWheelSupport(other, wheelPoint, otherPoint, completedWheelSupport)) return;
        wheelSupportThisStep = true;
        int hitBox = wheelPoint.getTriangleIndex();
        if (otherBody instanceof PhysicsRigidBody road && isWheel(hitBox) && !isTrackContact(hitBox)) {
            Vector3f wheelArm = MMMath.localVectorToWorldVector(wheelPoint.getLocalPoint(new Vector3f()), body);
            wheelContactThisStep = new WheelSupportContact(road, wheelArm, otherPoint.getLocalPoint(new Vector3f()),
                    otherPoint.getNormalWorld(new Vector3f()), distance, hitBox);
        }
    }

    /**
     * 物理线程。挂入子零件刚体、交互区和当前连接点；不修改结构及 ID 索引。
     */
    @Override
    public void attachToWorld() {
        super.attachToWorld();
        if (interactBoxes != null) interactBoxes.attachToWorld();
        for (AbstractConnector connector : orderedConnectors()) {
            if (!connector.internal || connector.hasPart()) connector.attachToWorld();
        }
    }

    /**
     * 物理线程。摘除连接点和交互区，再摘除刚体；不通知子系统拆离，不清空结构。
     * 履带与装配体外部约束必须由宿主先摘除。
     */
    @Override
    public void detachFromWorld() {
        detachConnectorConstraints();
        if (interactBoxes != null) interactBoxes.detachFromWorld();
        super.detachFromWorld();
    }

    /** 物理线程：在整车任何刚体摘除前摘除本子零件的连接约束；保留连接关系。 */
    public void detachConnectorConstraints() {
        for (AbstractConnector connector : orderedConnectors()) connector.detachFromWorld();
    }

    @Override
    public void destroy() {
        destroy(true);
    }

    /**
     * 清理尚未完成构造的子零件，跳过子系统正常拆离通知。
     * <p>部件工厂或批量恢复失败时调用，避免把模板加载出的库存作为拆卸掉落。
     * 已入世实例的正常销毁应使用 {@link #destroy()}。</p>
     */
    public void abortConstruction() {
        destroy(false);
    }

    private void destroy(boolean notifySubsystems) {
        destroy(notifySubsystems, null);
    }

    /**
     * 主线程：整车路径已逐一处理连接器与履带，仅清理本子零件资源。
     * @param cleanup 在所有约束清理之后执行的物理任务列表
     */
    public void destroyAfterConstraints(List<Runnable> cleanup) {
        destroy(true, cleanup);
    }

    /**
     * 主线程释放子零件资源。独立销毁时先解除履带约束，整车销毁时把刚体清理加入整车任务。
     *
     * @param notifySubsystems 正常拆离时通知子系统，构造失败回收时跳过通知
     * @param cleanup 整车共享的物理清理任务列表，独立销毁时为 null
     */
    private void destroy(boolean notifySubsystems, @Nullable List<Runnable> cleanup) {
        collisionHandler.effectManager.stopAll();
        // 必须在刚体移出世界之前通知履带摘约束
        TrackLink track = this.trackLink;
        if (cleanup == null && track != null) track.onMemberDestroyed(this);
        // 先标记子零件已移除，防止尚在排队的连接点任务重新创建选取框。
        if (cleanup == null) super.destroy();
        else super.destroyInBatch(cleanup);
        completedWheelSupport = false;
        wheelSupported = false;
        if (cleanup == null) for (AbstractConnector connector : orderedConnectors()) connector.destroy();
        // 先退出所属部件的 local 总线，再清空容器；正常销毁与构造失败回收共用这一入口。
        for (AbstractSubsystem subsystem : ownSubsystems()) part.unsubscribe(subsystem);
        if (notifySubsystems) ownSubsystems().forEach(AbstractSubsystem::detachIfAttached);
        subsystems.clear();
        if (interactBoxes != null) {
            for (InteractBox interactBox : interactBoxes.values()) interactBox.destroy();
            if (cleanup == null) interactBoxes.destroy();
            else interactBoxes.destroyInBatch(cleanup);
        }
    }

    @SubscribeEvent
    public static void onPreCollision(NeedsCollisionEvent event) {
        var ownerA = PhysicsBodyExtensionKt.getOwner(event.getPcoA());
        var ownerB = PhysicsBodyExtensionKt.getOwner(event.getPcoB());
        if (ownerA == null || ownerB == null) return;
        if (ownerA.getPhysicsLevel().getMcLevel().isClientSide()) {
            if (ownerA instanceof SubPart subPart && !subPart.isActive()) {
                event.setShouldCollide(false);
                return;
            } else if (ownerB instanceof SubPart subPart && !subPart.isActive()) {
                event.setShouldCollide(false);
                return;
            }
        }
        //同装配体零件默认不发生碰撞；双方显式开启 collide_in_assembly 且没有直接连接时放行
        if (ownerA instanceof SubPart subPartA && ownerB instanceof SubPart subPartB) {
            if (subPartA.part.assembly != null && subPartA.part.assembly == subPartB.part.assembly) {
                if (!(subPartA.attr.collideInAssembly && subPartB.attr.collideInAssembly
                        && !isDirectlyConnected(subPartA, subPartB))) {
                    event.setShouldCollide(false);
                    return;
                }
            }
        }
        //装配体不与乘客发生碰撞
        AbstractControllableSubsystem sub;
        if (ownerA instanceof SubPart subPart && ownerB instanceof LivingEntity livingEntity) {
            sub = ((IEntityMixin) livingEntity).machine_Max$getControllingSubsystem();
            if (sub != null && sub.getOwner().getSubPart().getPart().getAssembly() == subPart.part.assembly) {
                event.setShouldCollide(false);
            }
        } else if (ownerB instanceof SubPart subPart && ownerA instanceof LivingEntity livingEntity) {
            sub = ((IEntityMixin) livingEntity).machine_Max$getControllingSubsystem();
            if (sub != null && sub.getOwner().getSubPart().getPart().getAssembly() == subPart.part.assembly) {
                event.setShouldCollide(false);
            }
        }
    }

    /**
     * 两个子零件是否通过连接点直接相连。
     * <p>两端各查一次：对接和断开由主线程依次写两端的 {@code attachedConnector}，物理线程可能读到
     * 只更新了一端的中间状态，任一端已建立连接即视为直连。预设点在构造时固定，动态孔以只读列表发布。
     * {@code attachedConnector} 声明为 volatile，供物理线程在 broadphase 回调中读取。</p>
     */
    private static boolean isDirectlyConnected(SubPart a, SubPart b) {
        return hasAttachedConnectorTo(a, b) || hasAttachedConnectorTo(b, a);
    }

    private static boolean hasAttachedConnectorTo(SubPart from, SubPart to) {
        for (AbstractConnector connector : from.orderedConnectors()) {
            AbstractConnector attached = connector.attachedConnector;
            if (attached != null && attached.subPart == to) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void preTick() {
        super.preTick();
        syncDerivedBodyPose();
        // 交互区的门控表达式在主线程求值：它的两个读点（客户端提示、服务端点击）都在主线程，
        // 没必要按物理子步重复算。
        if (interactBoxes != null) {
            for (InteractBox interactBox : interactBoxes.values()) interactBox.updateCondition();
        }
        // 入世次序兜底：关节与地形就绪后再统一写一次重力，避免部件在构造期被重力拉走。
        // 按部件去重，因此同一部件下多个子零件在第 10 tick 只产生一次重力写入。
        if (tickCount == 10) {
            part.submitGravityUpdate();
        }
    }

    /**
     * 把本零件的派生刚体摆到呈现位姿上：连接点的选取框（{@link AbstractConnector#preTickAttachPose()}）
     * 与交互判定区（{@link InteractBoxes#updatePose()}）。
     * <p>
     * {@link #preTick()} 在 Spark 的 {@code PhysicsInputEvent} 内调用本方法，早于逐刚体采样。
     * 那些派生刚体的调试框与插值读的都是那份快照，所以位姿必须在快照之前落地：
     * <ul>
     *   <li>晚于快照写（例如在物理线程的 {@code prePhysicsTick} 里写），它们会永久比模型晚一 tick；</li>
     *   <li>只在同步包到达时写（{@code onSyncedDataUpdated}），写入节奏就与包到达绑定，
     *       派生刚体随之复现「按包更新」的抖动，也与每 tick 推进一次的呈现游标脱节。</li>
     * </ul>
     */
    private void syncDerivedBodyPose() {
        for (AbstractConnector connector : this.orderedConnectors()) connector.preTickAttachPose();
        if (interactBoxes != null) interactBoxes.updatePose();
    }

    /** 主线程结算状态。客户端在同一次对象遍历中更新载具剔除盒，并按需贡献本件呈现几何。 */
    @Override
    public void postTick() {
        // 父类在本次主线程 tick 发送脏字段，先将已完成的物理步结果写入同步表。
        if (!isRemoved) {
            if (level.isClientSide()) {
                var host = part.assembly;
                var geometry = host == null ? null : host.getAssemblyGeometry();
                boolean collect = geometry != null && geometry.collecting();
                if (collect || host instanceof VehicleCore) {
                    var state = body.getBodyStateOrNull();
                    if (host instanceof VehicleCore) renderBoundingBox = buildRenderBoundingBox(state);
                    if (collect) geometry.contribute(this, state);
                }
            } else {
                getSyncedData().set(WHEEL_SUPPORTED_ID, isWheelSupported());
            }
        }
        super.postTick();
        for (AbstractConnector connector : this.orderedConnectors()) connector.mcTick();
        collisionHandler.effectManager.tick();
    }

    /**
     * 执行一个物理步前的子零件更新。
     * <p>重置轮面支撑采样并刷新命中框。浮力可唤醒休眠刚体，先于活跃性判断处理。
     * 活跃零件更新连接器，服务端再计算气动力和攀爬辅助。</p>
     * <p>调用线程：物理线程。</p>
     */
    @Override
    public void prePhysicsTick() {
        // 每个物理步独立累积，休眠零件也在可能提前返回的分支前清零。
        if (!level.isClientSide()) {
            wheelSupportThisStep = false;
            wheelContactThisStep = null;
        }
        super.prePhysicsTick();
        // 批量入世的外部装配体直接加入子刚体，由首个物理步补齐交互区。
        if (interactBoxes != null && interactBoxes.body == null) interactBoxes.attachToWorld();
        collisionHandler.effectManager.resetLatestStates();
        // 更新所有HitBox的生效状态
        if (isActive() || (physicsTickCount % getPhysicsLevel().getTps() * 10 == 0)) {
            for (HitBox hitBox : hitBoxes.values()) {
                hitBox.updateActive();
            }
        }
        if (buoyancyHandler != null) buoyancyHandler.prePhysicsTick();
        if (!isActive()) return;
        for (AbstractConnector connector : this.orderedConnectors()) connector.prePhysicsTick();
        climbableBlocks.clear();
        // 气动力和攀爬都由服务端计算，客户端只更新连接器和命中框。
        if (level.isClientSide()) return;
        this.body.getLinearVelocity(tmpWorldVel);
        if (aerodynamicsHandler != null) aerodynamicsHandler.prePhysicsTick(tmpWorldVel.lengthSquared());

        //攀爬辅助处理：仅开启 climb_assist 的地面部件需要每步预扫（供 ClimbWall 邻列查找与轮面平滑）。
        //未开启 climb_assist 的地面部件（底盘、车身、门、炮塔等）走零预扫惰性单列路径，在接触时按需判定。
        if (GROUND_COLLISION_ONLY && attr.climbAssist && heightField != null) {
            // 负高度禁用整条攀爬链路，保留原始地形接触。
            if (stepHeight < 0f) return;
            Vector3f pos = body.getPhysicsLocation(null);
            Quaternion currentRot = body.getPhysicsRotation(null);
            // 底盘俯仰、偏心轮自转和碰撞箱启停都可能改变最低点。
            bodyMinY = terrainGeometry.minY(pos, currentRot, id -> getHitBox(id).isActive());
            if (Float.isNaN(bodyMinY)) bodyMinY = ShapeHelper.getShapeMinY(body, 0.1f);
            if (!Float.isFinite(bodyMinY)) return;

            int blockX = (int) Math.floor(pos.x);
            int blockZ = (int) Math.floor(pos.z);
            // 高度场和可爬方块列在本次扫描内复用区段引用，方块快照逐格读取。
            var samples = new TerrainSamples(getPhysicsLevel());
            // 仅在中心方块发生变化时重建高度场 (定期重建以反映方块更新)。ground 模式的接触
            // 优先使用平滑面，climb_assist 允许轮面在浅侵入且抬升跟得上时提前接管。
            if (blockX != lastHFBlockX || blockZ != lastHFBlockZ || physicsTickCount % 100 == 0) {
                heightField.rebuild(samples, blockX, blockZ, bodyMinY);
                lastHFBlockX = blockX;
                lastHFBlockZ = blockZ;
            }
            //遍历范围内的方块
            AABB aabb = SparkMathKt.toAABB(PhysicsBodyExtensionKt.stateOf(this.body).getCachedBoundingBox())
                    .expandTowards(new Vec3(tmpWorldVel.x, 0, tmpWorldVel.z).scale(0.1f));
            int minX = (int) Math.floor(aabb.minX);
            int minZ = (int) Math.floor(aabb.minZ);
            int maxX = (int) Math.ceil(aabb.maxX);
            int maxZ = (int) Math.ceil(aabb.maxZ);
            ClimbRange range = new ClimbRange(bodyMinY, stepHeight);
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    range.collect(x, z, samples, climbableBlocks);
                }
            }
        }

    }

    /**
     * 物理线程查询指定地形方块是否进入本零件的可爬平滑链路，并在命中时返回覆盖该格的局部高度场。
     * <p>开启 {@code climb_assist} 的零件直接查本步预扫结果；未开启 {@code climb_assist} 的零件走
     * 惰性单列判定（基于部件自身连续倾斜底面或轮面标量底高）与 2 槽按需高度场缓存。</p>
     *
     * @param blockPos 当前接触解析出的世界方块坐标
     * @return 命中可爬方块时返回覆盖该格的高度场；不可爬、非地面模式或翻车保护触发时返回 {@code null}
     */
    @Nullable
    public LocalHeightField groundHeightFieldFor(BlockPos blockPos) {
        if (level.isClientSide() || !GROUND_COLLISION_ONLY || stepHeight < 0f) return null;
        if (attr.climbAssist) {
            return heightField != null && climbableBlocks.contains(blockPos) ? heightField : null;
        }
        if (lazyGroundCache == null) return null;
        TerrainSamples[] samplesHolder = new TerrainSamples[1];
        java.util.function.Supplier<TerrainSamples> samples = () -> {
            if (samplesHolder[0] == null) samplesHolder[0] = new TerrainSamples(getPhysicsLevel());
            return samplesHolder[0];
        };
        return lazyGroundCache.resolveForBlock(
                physicsTickCount,
                blockPos,
                stepHeight,
                this::computeGroundBottomPlane,
                samples::get,
                (field, cx, cz, baseY) -> field.rebuild(samples.get(), cx, cz, baseY));
    }

    /**
     * 物理线程惰性计算非辅助地面零件在本物理步的参考底面。
     * <p>包含轮面球体的刚体会绕轴 360° 滚动，继续沿用世界竖直方向的标量最低点；
     * 其余底盘／车身／结构件按自身倾斜底面（方案 A）计算连续参考底高，并在翻车时停用。</p>
     */
    private TerrainGeometry.BottomPlane computeGroundBottomPlane() {
        Vector3f pos = body.getPhysicsLocation(null);
        Quaternion currentRot = body.getPhysicsRotation(null);
        if (terrainGeometry == null) {
            return TerrainGeometry.BottomPlane.flat(ShapeHelper.getShapeMinY(body, 0.1f));
        }
        if (!attr.wheelRadius.isEmpty()) {
            float minY = terrainGeometry.minY(pos, currentRot, id -> getHitBox(id).isActive());
            if (Float.isNaN(minY)) minY = ShapeHelper.getShapeMinY(body, 0.1f);
            bodyMinY = minY;
            return TerrainGeometry.BottomPlane.flat(minY);
        }
        TerrainGeometry.BottomPlane plane = terrainGeometry.bottomPlane(pos, currentRot, id -> getHitBox(id).isActive());
        if (plane == null) {
            float minY = ShapeHelper.getShapeMinY(body, 0.1f);
            bodyMinY = minY;
            return TerrainGeometry.BottomPlane.flat(minY);
        }
        if (plane.enabled()) {
            bodyMinY = plane.minY();
        }
        return plane;
    }

    /**
     * 查找车轮进入当前可爬高度以上方块列时需要的临时虚拟立面。
     * <p>立面只在目标方块列尚未进入可爬范围时存在；目标列变为可爬后即由普通高度场接触接管。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param contactBlock 当前 Bullet 接触对应的地形方块
     * @param hitBoxIndex 零件侧接触子形状索引，须对应轮面
     * @param maxPenetration 实际接触时写入的最大侵入深度，单位为米
     * @return 与当前轮面相邻且高于可爬范围的临时立面；条件不满足或未找到立面时返回 {@code null}
     */
    public ClimbWall findClimbWall(BlockPos contactBlock, int hitBoxIndex, float maxPenetration) {
        if (level.isClientSide() || !GROUND_COLLISION_ONLY || !attr.climbAssist || stepHeight < 0f
                || !isWheelSurface(hitBoxIndex) || !Float.isFinite(bodyMinY) || climbableBlocks.isEmpty()) return null;

        Vector3f center = terrainContactCenter(hitBoxIndex);
        float radius = getWheelRadius(hitBoxIndex);
        Vector3f velocity = MMMath.worldPointWorldVel(center, body);
        float stepSeconds = 1f / getPhysicsLevel().getTps();
        return ClimbWall.find(contactBlock, center, velocity, radius, bodyMinY, stepHeight, stepSeconds,
                maxPenetration, climbableBlocks, new TerrainSamples(getPhysicsLevel()), this::climbWallFaceTouchesWheel);
    }

    /**
     * 检查方块指定侧面的碰撞形状是否覆盖轮心高度及其水平投影。
     * <p>该判定用于确认候选虚拟立面确实对应可接触的方块面。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param pos 候选方块的世界位置
     * @param face 候选立面的朝向，只接受东西南北方向
     * @param center 当前轮面球心的世界坐标，单位为米
     * @return 碰撞形状与轮心在该侧面上的投影相交时返回 {@code true}
     */
    private boolean climbWallFaceTouchesWheel(BlockPos pos, Direction face, Vector3f center) {
        SectionSnapshot.BlockSnapshot block = getPhysicsLevel().terrainManager.getBlockSnapshotAt(pos);
        if (block == null || !LocalHeightField.isHeightFieldSurface(block.getState())) return false;

        float localX = center.x - pos.getX();
        float localY = center.y - pos.getY();
        float localZ = center.z - pos.getZ();
        for (AABB box : block.getState().getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
            boolean touchesBoundary = switch (face) {
                case WEST -> box.minX <= 1.0e-4;
                case EAST -> box.maxX >= 1.0 - 1.0e-4;
                case NORTH -> box.minZ <= 1.0e-4;
                case SOUTH -> box.maxZ >= 1.0 - 1.0e-4;
                default -> false;
            };
            if (!touchesBoundary || localY < box.minY || localY > box.maxY) continue;
            if (face.getAxis() == Direction.Axis.X && localZ >= box.minZ && localZ <= box.maxZ) return true;
            if (face.getAxis() == Direction.Axis.Z && localX >= box.minX && localX <= box.maxX) return true;
        }
        return false;
    }

    /**
     * 查询指定子形状参与地形接触时使用的参考中心。
     * <p>轮面返回对应球形接触体的球心，其它形状返回刚体质心；结果向量可由调用方修改。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param childIndex 子形状索引，通常取自物理接触回调中的命中框索引
     * @return 轮面球心或刚体质心的世界坐标，单位为米
     */
    public Vector3f terrainContactCenter(int childIndex) {
        Vector3f pos = body.getPhysicsLocation(null);
        return terrainGeometry == null ? pos : terrainGeometry.center(childIndex, pos, body.getPhysicsRotation(null));
    }

    @Override
    public void postPhysicsTick() {
        super.postPhysicsTick();
        collisionHandler.effectManager.publishLatestStates();
        if (!level.isClientSide() && (!attr.getWheelHalfWidths().isEmpty() || completedWheelSupport)) {
            // 制动只读当步有效几何；休眠虽保留布尔支撑，却不沿用陈旧接触几何。
            completedWheelContact = wheelContactThisStep;
            if (isRemoved || wheelSupportDisabled || !body.isInWorld() || attr.getWheelHalfWidths().isEmpty()) {
                completedWheelSupport = false;
                completedWheelContact = null;
            } else if (wheelSupportThisStep || body.isActive()) {
                // 活跃刚体无接触即判离地。休眠无回调时保留上一个完成态。
                completedWheelSupport = wheelSupportThisStep;
            }
        }
        for (AbstractConnector connector : this.orderedConnectors()) connector.postPhysicsTick();
    }

    // ==================== BallisticsFramework 协议穿甲管线 ====================

    /**
     * 主线程或物理线程查询命中方向上的等效装甲。启用角度效应时由防护侧计算入射角修正。
     *
     * @param ctx 命中上下文，穿深应保留入射前的值
     * @return 计入耐久衰减和入射角的装甲厚度，单位为 mm RHA
     */
    @Override
    public float getRHA(BFDamageContext ctx) {
        return armor.getRHA(ctx);
    }

    /**
     * 主线程或物理线程查询垂直等效装甲。履带覆盖时，防护和扣减耐久取同一材料扇区。
     *
     * @param hitBox 命中的碰撞箱，缺失时仅考虑履带
     * @return 计入耐久衰减的等效厚度，单位为 mm RHA，无装甲层时为 0
     */
    public float getRHA(@Nullable HitBox hitBox) {
        return armor.getRHA(hitBox);
    }

    /**
     * 物理线程判断接触点是否使用履带摩擦。只有完好履带覆盖的轮面接触才使用履带材料。
     *
     * @param hitBoxIndex 接触点对应的碰撞箱索引
     * @return 该接触点是否由履带承载
     */
    public boolean isTrackContact(int hitBoxIndex) {
        TrackLink track = this.trackLink;
        return SubPartArmor.hasLiveTrack(track) && isWheel(hitBoxIndex) && isWheelSurface(hitBoxIndex);
    }

    /**
     * 物理线程读取接触点的摩擦材质。
     *
     * @param hitBoxIndex 接触点对应的碰撞箱索引
     * @param hitBox 命中的碰撞箱
     * @return 履带轮面取履带材料，其余取碰撞箱的有效材料
     */
    public MaterialAttr contactMaterial(int hitBoxIndex, HitBox hitBox) {
        if (isTrackContact(hitBoxIndex)) return trackLink.attr().material();
        return hitBox.attr.getEffectiveMaterial();
    }

    /**
     * 主线程或物理线程查询最先承受命中的装甲材料。
     *
     * @param hitBox 命中的碰撞箱，缺失时仅考虑履带
     * @return 履带或碰撞箱的材料，无装甲层时取默认材料
     */
    public MaterialAttr armorMaterial(@Nullable HitBox hitBox) {
        return armor.armorMaterial(hitBox);
    }

    /**
     * 主线程或物理线程查询产片模型使用的装甲层厚度。
     *
     * @param hitBox 命中的碰撞箱，缺失时仅考虑履带
     * @return 物理厚度，单位为 mm，无装甲层时为 0
     */
    public float armorThicknessMm(@Nullable HitBox hitBox) {
        return armor.armorThicknessMm(hitBox);
    }

    /**
     * 主线程或物理线程应用本层装甲的伤害修正。
     *
     * @param hitBox 命中的碰撞箱，缺失时仅考虑履带
     * @param source 伤害来源
     * @param amount 修正前的伤害量，单位为耐久点
     * @return 修正后的伤害量，单位为耐久点
     */
    public float modifyArmorDamage(@Nullable HitBox hitBox, DamageSource source, float amount) {
        return armor.modifyArmorDamage(hitBox, source, amount);
    }

    @Override
    public ArmorLevel getArmorLevel(BFDamageContext ctx) {
        return ArmorLevel.fromRha(getRHA(ctx));
    }

    /**
     * 主线程或物理线程应用命中层的穿深修正。调用方应将原始穿深写入上下文，避免重复修正。
     *
     * @param ctx 本次命中的弹道上下文
     * @return 对当前装甲层的有效穿深，单位为 mm RHA
     */
    @Override
    public float modifyPenetration(BFDamageContext ctx) {
        return armor.modifyPenetration(ctx);
    }

    @Override
    public boolean isArmorPenetrated(BFDamageContext ctx) {
        return modifyPenetration(ctx) > getRHA(ctx);
    }

    /**
     * 主线程或物理线程判定命中结果。
     *
     * @param ctx 本次命中的弹道上下文
     * @return 跳弹、击穿或阻挡，普通碰撞取阻挡
     */
    @Override
    public PenetrationResult resolvePenetration(BFDamageContext ctx) {
        return armor.resolvePenetration(ctx);
    }

    /**
     * 主线程或物理线程计算装甲处理后的伤害。
     *
     * @param ctx 本次命中的弹道上下文
     * @param result 本层装甲的穿甲结果
     * @return 入口事件接收的伤害量，单位为耐久点
     */
    @Override
    public float calculateFinalDamage(BFDamageContext ctx, PenetrationResult result) {
        return armor.calculateFinalDamage(ctx, result);
    }

    /**
     * 主线程或物理线程访问此子零件的待结算命中。
     *
     * @return 伤害处理器使用的实时队列，由服务端主线程在 postTick 消费
     */
    public ConcurrentLinkedQueue<SubPartDamageEvent.Pre> getAccumulatedHits() {
        return damageHandler.getAccumulatedHits();
    }

    /**
     * 主线程或物理线程提交命中，子零件作为弹道目标接收事件。
     *
     * @param source 伤害来源
     * @param amount 本次命中的伤害量，单位为耐久点
     * @return 入口是否接受本次命中，结构冲击由连接点事件独立决定
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        return damageHandler.hurt(source, amount);
    }

    /**
     * 主线程或物理线程为协议外伤害建立命中上下文。
     *
     * @param source 伤害来源
     * @param amount 原始伤害量，单位为耐久点
     * @return 包含入射方向的上下文，返回 null 表示拒绝该来源
     */
    @Override
    @Nullable
    public BFDamageContext createContextFromVanilla(DamageSource source, float amount) {
        return damageHandler.createContextFromVanilla(source, amount);
    }

    /**
     * 获取护甲水平最强的碰撞箱
     */
    @NotNull
    public HitBox findStrongestHitBox() {
        HitBox best = null;
        float maxThickness = -1;
        for (HitBox box : hitBoxes.values()) {
            float t = box.getRHA(this);
            if (t > maxThickness) {
                maxThickness = t;
                best = box;
            }
        }
        return best;
    }

    /**
     * 按"属于哪个子系统、绑在哪个模块上"查本子零件的一个命中箱。
     *
     * <p><b>作用域是本子零件：</b>只遍历 {@link #hitBoxes}，不跨 SubPart。命中箱的几何属于它
     * 自己的子零件，关联的子系统可以安装在同一 Part 的另一个子零件上，因此需要收集本子系统
     * 全部关联箱的调用方使用 {@link AbstractPart#findHitBoxes(AbstractSubsystem)}，遍历本零件
     * 全部几何的调用方使用 {@link AbstractPart#allHitBoxes()}。</p>
     *
     * <p>命中箱的 {@code subsystem} 与 {@code module} 是内容包里的声明，子系统在运行期靠它
     * 反查才能拿到形心、材质与穿透 id。局部形心属于本子零件的质心坐标系。</p>
     *
     * <p>同一子系统可以有多块 {@code module} 相同的命中箱（弹头的上下两个引信面就是这种形状），
     * 本方法只交<b>其中一块</b>，取哪一块由 {@link #hitBoxes} 的哈希序决定——对形心对称的多块
     * 等价，需要逐块处理时调用方自己遍历 {@link #hitBoxes}。返回的是活表里的实例，不要在调用方
     * 缓存它：结构变化会整份替换 {@code hitBoxes}。</p>
     *
     * <p><b>调用线程：</b>任意线程。只读并发表与命中箱的不可变属性。</p>
     *
     * @param subsystem 命中箱所属的子系统实例（按引用比较）
     * @param module    命中箱 {@code module} 字段的取值；{@code null} 表示不按模块筛选
     * @return 第一个匹配的命中箱；没有匹配时返回 {@code null}
     */
    @Nullable
    public HitBox findHitBox(AbstractSubsystem subsystem, @Nullable String module) {
        for (HitBox box : hitBoxes.values()) {
            if (box.getSubsystem() != subsystem) continue;
            if (module != null && !module.equals(box.getAttr().getModule())) continue;
            return box;
        }
        return null;
    }

    /**
     * 主线程在施加冲击前确定所有连接点的份额，解扣不影响本次分配。
     *
     * @param impact 本次命中的总冲击量，取正值
     * @param impactPoint 世界坐标冲击点，单位为米
     * @return 各连接点分得的冲击量，无可参与的连接点时为空表
     */
    protected Map<AbstractConnector, Float> distributeDamageImpactToConnectors(float impact, Vector3f impactPoint) {
        return damageHandler.distributeDamageImpactToConnectors(impact, impactPoint);
    }

    /**
     * <p>维修零件和子系统并加固连接点</p>
     * <p>Repairs the sub-part and subsystems and strengthen the connectors</p>
     *
     * <p>本方法只服务轮子自身：子部件耐久、子系统与连接点。履带的建造与维修由焊枪直接调用
     * {@link TrackLink#repair(net.minecraft.world.Container, float)} 与
     * {@link TrackLink#buildTrack(net.minecraft.world.Container)}，不经过这里——
     * 留着履带分支，焊枪链式分工的第一步就会把履带修掉，「轮子优先」永远轮不到。</p>
     *
     * <p>零件耐久止于两个上限的较小者：材料供给进度（{@code repairLimitRatio()}）决定能修到哪，
     * 组装进度（{@code durabilityLimitRatio()}）决定能写进哪里。已经封顶时本方法返回 {@code false}，
     * 焊枪据此把这一拍让给装配、履带与车体，而不是每拍重做一次写不进去的空维修。</p>
     *
     * @param amount          零件维修量 (>0) sub-part repair damageAmount (>0)
     * @param subSystemAmount 子系统维修量 (>0) subsystem repair damageAmount (>0)
     * @param connectorAmount 连接点结构完整性加固量 (>0) connector integrity strengthen damageAmount (>0)
     * @return 是否成功修理
     */
    public boolean repair(float amount, float subSystemAmount, float connectorAmount) {
        if (!level.isClientSide && part.permitsRepair()) {
            part.onRepairAttempt(); // 尝试维修时重置为线框模式
            // 修理零件
            float durabilityBefore = getDurability();
            float repairAmount = 0f;
            float requestedRepairAmount = Math.max(amount, 0f);
            float maxDurability = getMaxDurability();
            float currentDurability = durabilityBefore;
            if (requestedRepairAmount > 0f && maxDurability > 0f && currentDurability < maxDurability) {
                float maxRepairRatio = Math.min(part.repairLimitRatio(), part.durabilityLimitRatio());
                float currentRatio = Math.clamp(currentDurability / maxDurability, 0f, 1f);
                float repairDeltaRatio = requestedRepairAmount / maxDurability;
                float targetRatio = Math.min(currentRatio + repairDeltaRatio, maxRepairRatio);
                float targetDurability = targetRatio * maxDurability;
                repairAmount = Math.min(
                        Math.max(0f, targetDurability - currentDurability),
                        maxDurability - currentDurability
                );
            }
            float subsystemsRepairAmount = Math.max(subSystemAmount, 0);
            float connectorsRepairAmount = Math.max(connectorAmount, 0);
            if (repairAmount > 0f) {
                setDurability(currentDurability + repairAmount);
                if (part instanceof RegularPart regular) regular.onStructureRepaired(this, durabilityBefore);
            }
            // 修理子系统（若实现 IModularSubsystem 则路由到模块，否则直接设置耐久度）
            for (AbstractSubsystem subsystem : ownSubsystems()) {
                if (subsystemsRepairAmount <= 0) break;
                if (subsystem.getDurability() < subsystem.getMaxDurability()) {
                    if (subsystem instanceof IModularSubsystem modular) {
                        // 模块化子系统：通过 routeRepair 按受损比例分摊到各模块
                        modular.routeRepair(null, subsystemsRepairAmount);
                        subsystemsRepairAmount -= subsystem.getMaxDurability() - subsystem.getDurability();
                    } else {
                        float subSystemRepairAmount = Math.min(subsystemsRepairAmount, subsystem.getMaxDurability() - subsystem.getDurability());
                        subsystem.setDurability(subsystem.getDurability() + subSystemRepairAmount);
                        subsystemsRepairAmount -= subSystemRepairAmount;
                    }
                }
            }
            // 加固连接点
            for (AbstractConnector connector : orderedConnectors()) {
                if (connectorsRepairAmount <= 0) break;
                if (connector.getIntegrity() < connector.getBasicIntegrity()) {
                    float connectorRepairAmount = Math.min(connectorsRepairAmount, connector.getBasicIntegrity() - connector.getIntegrity());
                    connector.changeIntegrity(connectorRepairAmount);
                    connectorsRepairAmount -= connectorRepairAmount;
                }
                if (connector.hasPart() && connector.attachedConnector.getIntegrity() < connector.attachedConnector.getBasicIntegrity()) {
                    float connectorRepairAmount = Math.min(connectorsRepairAmount,
                            connector.attachedConnector.getBasicIntegrity() - connector.attachedConnector.getIntegrity());
                    connector.attachedConnector.changeIntegrity(connectorRepairAmount);
                    connectorsRepairAmount -= connectorRepairAmount;
                }
            }
            part.onDurabilityChanged();
            // 「有进展」按实际写入判定：目标已被上面的上限钳住，再拿请求量对比就会把
            // 「想修但修不进去」当成有进展，焊枪的链式分工会被永远占住。
            // 耐久变化随装配体本轮统一采样，维修不能额外推进一次位姿。
            return getDurability() > durabilityBefore
                    || subSystemAmount != subsystemsRepairAmount
                    || connectorAmount != connectorsRepairAmount;
        } else return false;
    }

    /**
     * 服务端主线程在 postTick 结算待处理命中。宿主确认耐久归零后提交摧毁状态，
     * 仅当所属部件随本次命中摧毁时上报整件战果。
     */
    @Override
    protected void settleAccumulatedDamage() {
        if (level.isClientSide() || damageHandler.getAccumulatedHits().isEmpty()) return;
        BFDamageContext fatalHit = damageHandler.settle(this::applyStructuralImpact);
        if (fatalHit != null && checkDestroyed()) {
            setDestroyed();
            if (part.isDestroyed()) damageHandler.reportPartDestroyed(fatalHit);
        }
    }

    /**
     * 主线程对每次命中独立判定结构冲击。连接点事件获准后，按宿主的分配规则施加冲击。
     *
     * @param entryEvent 当前命中的入口事件，包含穿甲前的原始伤害
     */
    protected void applyStructuralImpact(SubPartDamageEvent.Pre entryEvent) {
        var impact = damageHandler.prepareImpact(entryEvent);
        if (impact == null) return;
        var distribution = distributeDamageImpactToConnectors(
                impact.getImpact(), PhysicsHelperKt.toBVector3f(impact.getCtx().hitPoint()));
        damageHandler.applyImpact(impact, distribution);
    }

    /**
     * 标记本子零件摧毁：通知主动启用的子系统进入停用回调，并置摧毁标记。
     * 子系统的主动开关状态保持不变；有效状态由 {@link AbstractSubsystem#isActive()} 根据宿主摧毁状态推导。
     *
     * <p>倒计时不属于子零件——它由所属部件统一持有并写入本对象的 {@code DESTROY_TIME_ID} 作为网络镜像；
     * 摧毁音效也只由部件在进入倒计时时播放一次。刚体、关节、碰撞与代理实体全部保留，
     * 子零件随部件整体移除时才销毁。</p>
     */
    @Override
    public void setDestroyed() {
        wheelSupportDisabled = true;
        completedWheelSupport = false;
        wheelSupported = false;
        if (!level.isClientSide()) getSyncedData().set(WHEEL_SUPPORTED_ID, false);
        for (AbstractConnector connector : orderedConnectors()) {
            //TODO:随机锁定/解锁某个关节的自由度？
            if (connector.attr.getImpactMultiplier() > 0) {

            }
        }
        markDestroyed();
        if (!destroyedSubsystemsNotified) {
            destroyedSubsystemsNotified = true;
            for (AbstractSubsystem subsystem : ownSubsystems()) {
                if (subsystem.isActivationRequested()) {
                    subsystem.onDisabled();
                }
            }
        }
        // 最后一个子零件被摧毁时，部件在同一 tick 内进入倒计时；未全部摧毁时该调用无副作用
        if (!level.isClientSide()) part.startDestroyCountdown();
    }

    /**
     * 子零件不自行移除：倒计时归零后的移除由部件整体执行。
     */
    @Override
    protected boolean removesOnCountdownExpiry() {
        return false;
    }

    public float getEquivalentMass() {
        return MassUtil.getEquivalentMass(this);
    }

    /**
     * 主线程或物理线程按子形状索引查找本实例的命中框，不筛选激活状态。
     *
     * @param contactPointIndex 碰撞或射线报告的子形状序号，从 0 开始
     * @return 对应的命中框，索引越界时记录错误并返回首个命中框
     */
    @NotNull
    public HitBox getHitBox(int contactPointIndex) {
        var shape = attr.getContactShape(contactPointIndex);
        if (shape == null) {
            MachineMax.LOGGER.error("No matching child shape of sub-part {}-{} found for contact point id: {}", part.name, name, contactPointIndex);
            return hitBoxes.values().iterator().next();
        }
        return getHitBox(shape);
    }

    /**
     * 主线程或物理线程将共享的子形状属性解析到本实例的命中框。
     *
     * @param shape 已匹配的子形状
     * @return 本实例的命中框，缺少名称时按原生标识查询
     */
    private HitBox getHitBox(SubPartAttr.ContactShape shape) {
        return shape.name() == null ? getHitBox(shape.id()) : hitBoxes.get(shape.name());
    }

    @NotNull
    public HitBox getHitBox(long childShapeId) {
        try {
            return hitBoxes.get(attr.getHitBoxNames().get(childShapeId));
        } catch (NullPointerException e) {
            MachineMax.LOGGER.error("No hit box of sub-part {}-{} found for child shape id: {}", part.name, name, childShapeId);
            return hitBoxes.values().iterator().next();
        }
    }

    /**
     * 返回子形状对应的可拾取碰撞箱。
     *
     * <p>严格按索引映射，不退回首个元素：索引越界、形状未登记碰撞箱、碰撞箱未激活，
     * 或该子形状是轮胎辅助球体时返回 {@code null}。轮胎辅助球体指同一 wheel 碰撞箱
     * 附加在地形接触链上的球体，它同时登记在 {@code isWheelSurface} 与
     * {@code wheelHalfWidths} 中；一般判定用的圆柱只登记在 {@code isWheelSurface}，
     * 仍参与拾取。</p>
     *
     * @param childIndex 子形状索引（物理射线结果的 {@code triangleIndex}）
     * @return 可拾取的碰撞箱；该子形状不参与拾取时返回 null
     */
    @Nullable
    public HitBox findPickableHitBox(int childIndex) {
        var shape = attr.getContactShape(childIndex);
        if (shape == null || shape.name() == null || (shape.wheel() && shape.surface())) return null;
        HitBox hitBox = hitBoxes.get(shape.name());
        return hitBox != null && hitBox.isActive() ? hitBox : null;
    }

    /**
     * {@inheritDoc}
     * <p>
     * 将三角形索引（碰撞检测结果）映射到对应的 HitBox id。
     * 不同 HitBox 具有独立穿透判定——击穿外装甲后仍可命中内部引擎等。
     */
    @Override
    @org.jetbrains.annotations.Nullable
    public String getPenetrationZoneId(com.jme3.bullet.collision.PhysicsCollisionObject body, int triangleIndex) {
        HitBox hitBox = getHitBox(triangleIndex);
        return hitBox.getAttr().getId();
    }

    /**
     * 主线程或物理线程查询子形状是否属于轮胎，包括轮面球体和拾取圆柱。
     *
     * @param contactPointIndex 子形状序号，从 0 开始
     * @return 轮胎形状返回 true，索引越界返回 false
     */
    public boolean isWheel(int contactPointIndex) {
        var shape = attr.getContactShape(contactPointIndex);
        return shape != null && shape.wheel();
    }

    /**
     * 查询子形状是否为轮胎碰撞形状
     *
     * @param childShapeId 子形状ID
     * @return 是否为轮胎碰撞形状
     */
    public boolean isWheel(long childShapeId) {
        return attr.getIsWheelSurface().containsKey(childShapeId);
    }

    /**
     * 主线程或物理线程查询子形状是否为参与地形接触的轮面球体。
     *
     * @param contactPointIndex 子形状序号，从 0 开始
     * @return 轮面球体返回 true，索引越界返回 false
     */
    public boolean isWheelSurface(int contactPointIndex) {
        var shape = attr.getContactShape(contactPointIndex);
        return shape != null && shape.surface();
    }

    /**
     * 查询子形状是否为轮胎面
     *
     * @param childShapeId 子形状ID
     * @return 是否为轮胎面
     */
    public boolean isWheelSurface(long childShapeId) {
        return attr.getWheelHalfWidths().containsKey(childShapeId);
    }

    /**
     * 主线程或物理线程读取变体缩放后的轮面半径。
     *
     * @param contactPointIndex 子形状序号，从 0 开始
     * @return 轮面半径，单位为米，非轮面或索引越界返回 0
     */
    public float getWheelRadius(int contactPointIndex) {
        var shape = attr.getContactShape(contactPointIndex);
        return shape != null ? shape.radius() : 0f;
    }

    public float getWheelRadius(long childShapeId) {
        return attr.getWheelRadius().getOrDefault(childShapeId, 0f);
    }

    /**
     * 返回本零件所有轮面中最大的半径。
     *
     * <p>一个 SubPart 可以挂多个 wheel shape，这里统一取最大的碰撞半径 R。
     * 履带 GearJoint 与动画带速使用 R；内表面包络在此值上扣除履带厚度 t，使用 R-t。</p>
     *
     * @return 最大轮半径；没有轮面时为 0
     */
    public float getMaxWheelRadius() {
        return wheelRadius(false);
    }

    /**
     * 物理线程：本零件当前激活轮面的最大半径（m）；没有有效轮面时为 0。
     * HitBox 条件由 {@link #prePhysicsTick()} 更新；判毁本身保留碰撞，因此这里按碰撞箱激活状态筛选。
     */
    public float getMaxActiveWheelRadius() {
        return isRemoved ? 0f : wheelRadius(true);
    }

    // 接触形状与模型共享，按子形状下标读取，省去每次查轮径遍历 Map 的迭代器。
    private float wheelRadius(boolean activeOnly) {
        float max = 0f;
        for (int i = 0; ; i++) {
            var shape = attr.getContactShape(i);
            if (shape == null) return max;
            float radius = shape.radius();
            if (radius > max && Float.isFinite(radius) && (!activeOnly || getHitBox(shape).isActive()))
                max = radius;
        }
    }

    /**
     * 物理线程检查子形状对应的命中框是否允许接触。非法索引禁用接触，每个实例首次遇到时记录警告。
     *
     * @param contactPointIndex Bullet 回调中的子形状序号，从 0 开始
     * @return 索引越界或命中框未激活时返回 false
     */
    public boolean isEffectiveContact(int contactPointIndex) {
        var shape = attr.getContactShape(contactPointIndex);
        if (shape == null) {
            if (!invalidContactReported) {
                invalidContactReported = true;
                MachineMax.LOGGER.warn("Ignoring invalid contact index {} for sub-part {}-{} ({} children)",
                        contactPointIndex, part.name, name, collisionShape.countChildren());
            }
            return false;
        }
        HitBox hitBox = getHitBox(shape);
        return hitBox == null || hitBox.isActive();
    }

    /**
     * 供传入接触点的调用方使用。物理线程按子形状索引与命中框激活状态判定接触。
     *
     * @param contactPointIndex 子形状序号，从 0 开始
     * @param contactPoint 接触点坐标，不参与判定
     * @param worldContact 坐标是否位于世界空间，不参与判定
     * @return 索引越界或命中框未激活时返回 false
     */
    public boolean isEffectiveContact(int contactPointIndex, Vector3f contactPoint, boolean worldContact) {
        return isEffectiveContact(contactPointIndex);
    }

    public Transform getLerpedLocatorWorldTransform(String locatorName, float partialTick) {
        return getLerpedLocatorWorldTransform(locatorName, new Transform(), partialTick);
    }

    public Transform getLerpedLocatorWorldTransform(String locatorName, Transform offset, float partialTick) {
        try {
            if (locatorName.isEmpty()) throw new NullPointerException();
            Transform localTransform = MyMath.combine(offset, attr.getLocatorTransforms().get(locatorName), null);
            Transform pose = MyMath.combine(localTransform, PhysicsBodyExtensionKt.stateOf(body).getTransform(), null);
            Transform oldPose = MyMath.combine(localTransform, PhysicsBodyExtensionKt.stateOf(body).getLastTransform(), null);
            return SparkMathKt.lerp(oldPose, pose, partialTick);
        } catch (Exception e) {
            return SparkMathKt.lerp(PhysicsBodyExtensionKt.stateOf(body).getLastTransform(), PhysicsBodyExtensionKt.stateOf(body).getTransform(), partialTick);
        }
    }

    /**
     * 主线程或物理线程查找变体在装载时计算的定位器局部位姿。
     *
     * @param locatorName 定位器名称，空名称表示刚体原点
     * @return 变体共享的只读位姿，名称为空或不存在时返回 {@code null}
     */
    @Nullable
    Transform findLocatorLocalTransform(String locatorName) {
        return locatorName == null || locatorName.isEmpty() ? null : attr.getLocatorTransforms().get(locatorName);
    }

    /**
     * 主线程或物理线程按刚体实时位姿计算定位器的世界位姿。
     *
     * @param locatorName 定位器名称
     * @return 定位器的世界位姿，名称为空或不存在时返回刚体位姿
     */
    public Transform getLocatorWorldTransform(String locatorName) {
        Transform local = findLocatorLocalTransform(locatorName);
        Transform world = body.getTransform(null);
        return local == null ? world : MyMath.combine(local, world, null);
    }

    /**
     * 主线程或物理线程读取定位器在刚体局部坐标系中的位姿。
     *
     * @param locatorName 定位器名称
     * @return 共享的只读位姿，名称为空或不存在时返回独立的单位变换
     */
    public Transform getLocatorLocalTransform(String locatorName) {
        Transform local = findLocatorLocalTransform(locatorName);
        return local == null ? new Transform() : local;
    }

    /**
     * 主线程或物理线程读取定位器的实时世界坐标。刚体原点只需读取位置。
     *
     * @param locatorName 定位器名称
     * @return 世界坐标，单位为米，名称为空或不存在时返回刚体原点
     */
    public Vector3f getLocatorWorldPos(String locatorName) {
        if (locatorName == null || locatorName.isEmpty()) return body.getPhysicsLocation(null);
        return getLocatorWorldTransform(locatorName).getTranslation();
    }

    /**
     * 主线程或物理线程读取定位器的刚体局部坐标。
     *
     * @param locatorName 定位器名称
     * @return 共享的只读局部坐标，单位为米，名称为空或不存在时返回独立的零向量
     */
    public Vector3f getLocatorLocalPos(String locatorName) {
        Transform local = findLocatorLocalTransform(locatorName);
        return local == null ? new Vector3f() : local.getTranslation();
    }

    /**
     * 渲染线程：定位器<b>画出来的那一帧</b>的世界位姿，即 {@code W · Mr(t) · L(render)}。
     *
     * <p>与 {@link #getLerpedLocatorWorldTransform} 的区别只在换基里的动画父链：那个读绑定姿态、
     * 只叠加刚体插值，这个按同一个 {@code partialTick} 采样当前骨骼动画，因此随骨骼摆动的
     * sub-part 内的定位器会贴住画出来的几何。它只适用于「纯观察」的消费者（体积光、特效锚点）；
     * 需要给物理或准星提供同一份落点时，不能只换其中一侧，否则同一个动作会叠加两次。</p>
     *
     * <p>模型还没发布时退回绑定姿态（{@link #getLerpedLocatorWorldTransform}），画面因此稳定、
     * 不会跳到原点。名字不存在时返回 {@code null}：那是内容包的配置错误，由装载期诊断负责，
     * 这里不摆到原点把它掩盖掉。</p>
     *
     * @param locatorName 定位器名称
     * @param partialTick 与实体绘制相同的插值系数，0–1
     * @return 世界位姿；定位器不存在或名字为空时返回 {@code null}
     */
    @Nullable
    public Transform getAnimatedLocatorWorldTransform(String locatorName, float partialTick) {
        if (locatorName == null || locatorName.isEmpty() || !attr.getLocatorTransforms().containsKey(locatorName)) {
            return null;
        }
        var model = part.getModelController().getModel();
        if (model == null || model.getOrigin().getLocators().get(locatorName) == null) {
            return getLerpedLocatorWorldTransform(locatorName, partialTick);
        }
        Matrix4f world = getRenderWorldPositionMatrix(partialTick)
                .mul(model.getPose().getSpaceBoneLocatorMatrix(locatorName, partialTick));
        org.joml.Vector3f translation = world.getTranslation(new org.joml.Vector3f());
        // 渲染矩阵含变体倍率与骨骼缩放，先按列归一化再提取单位旋转，缩放塌缩为奇异矩阵时退回绑定旋转。
        Quaternionf rotation = world.getUnnormalizedRotation(new Quaternionf());
        Quaternion worldRotation = rotation.isFinite() && rotation.lengthSquared() > 1e-12f
                ? SparkMathKt.toBQuaternion(rotation.normalize())
                : getLerpedLocatorWorldTransform(locatorName, partialTick).getRotation();
        return new Transform(
                PhysicsHelperKt.toBVector3f(translation),
                worldRotation
        );
    }

    /**
     * 判断本零件是否声明了指定名称的 locator。
     * <p>{@link #getLocatorWorldTransform(String)} 与 {@link #getLocatorLocalTransform(String)}
     * 在名字不存在时会静默返回单位变换或质心位置，调用方无法察觉；需要显式区分「名字拼错」
     * 与「变换真的在原点」时，先用本方法判定。</p>
     *
     * @param locatorName locator 名称
     * @return 模型中存在该 locator 时返回 true
     */
    public boolean hasLocator(String locatorName) {
        return locatorName != null && !locatorName.isEmpty() && attr.getLocatorTransforms().containsKey(locatorName);
    }

    /**
     * <p>获取零件的耐久度，如果部件内零件共享耐久度，则返回共享耐久度；否则返回自身耐久度。</p>
     * <p>This method returns the durability of the sub-part, taking into account whether the part shares durability with its sub-parts.</p>
     *
     * @return 耐久度 The durability of the sub-part.
     */
    @Override
    public float getDurability() {
        return (part.type.shareDurability ? part.getSharedDurability() : super.getDurability());
    }

    @Override
    public void setDurability(float durability) {
        // 共享耐久：写入 AbstractPart<?> 持有的单一值并广播到本部件所有 SubPart
        if (part.type.shareDurability) {
            part.setSharedDurability(durability);
            return;
        }
        setRawDurability(durability);
    }

    /**
     * <p>直接写入本子零件的原始耐久值（不经过共享耐久委托），供 {@code AbstractPart<?>} 广播共享耐久使用。</p>
     * <p>Directly writes this sub-part's raw durability, bypassing shared-durability delegation.
     * Used by {@link AbstractPart<?>#setSharedDurability(float)} to broadcast the shared value.</p>
     */
    public void setRawDurability(float durability) {
        float durabilityCap = this.getMaxDurability() * part.durabilityLimitRatio();
        this.syncedData.set(DATA_DURABILITY_ID, Math.clamp(durability, 0.0F, durabilityCap));
    }

    /**
     * <p>读取本子零件的原始耐久值（不经过共享耐久委托）。</p>
     */
    public float getRawDurability() {
        return super.getDurability();
    }

    /**
     * <p>获取零件的最大耐久度，如果部件内零件共享耐久度，则返回共享最大耐久度；否则返回自身最大耐久度。</p>
     * <p>This method returns the maximum durability of the sub-part, taking into account whether the part shares durability with its sub-parts.</p>
     *
     * @return 最大耐久度 The maximum durability of the sub-part.
     */
    @Override
    public float getMaxDurability() {
        return (part.type.shareDurability ? part.getSharedMaxDurability() : attr.durability);
    }

    /**
     * <p>获取本零件为部件共享耐久度的贡献。</p>
     * <p>This method returns the contribution of the part to the shared durability of its sub-parts.</p>
     *
     * @return 本零件为部件共享耐久度的贡献 The contribution of the part to the shared durability of its sub-parts.
     */
    public float getSharedMaxDurability() {
        return attr.durability;
    }

    @Override
    public SubPart getSubPart() {
        return this;
    }

    @Override
    public EnergyGrid getEnergyGrid() {
        return part.assembly != null
                ? getSubsystemController().getEnergyGrid()
                : null;
    }

    @NotNull
    @Override
    public SubsystemController getSubsystemController() {
        return part.assembly.getSubsystemController();
    }

    @NotNull
    @Override
    public Map<String, Float> getExtraMass() {
        return extraMassMap;
    }

    @Override
    public void onMassChange(float totalExtraMass) {
        // 在物理线程安全地更新刚体质量
        var physLevel = getPhysicsLevel();
        float newMass = getAttr().getMass() + totalExtraMass;
        if (physLevel != null) {
            physLevel.submitImmediateTask(PPhase.ALL, () -> {
                body.setMass(newMass);
                return null;
            });
        }
    }

    public Map<String, OBone> getBones() {
        return attr.getBones(part.variant);
    }

    public Transform getLocalMassCenterTransform() {
        return getAttr().getMassCenterTransform();
    }

    /**
     * 轻量世界坐标查询——直接取 transform 的翻译分量，零矩阵分配。
     * 用于 LOD 系统的距离判断，避免构建完整 Matrix4f。
     */
    public Vec3 getRenderPosition(Number partialTicks) {
        var t = transform.getTranslation(); // JME Vector3f，字段直读，零分配
        return new Vec3(t.x, t.y, t.z);
    }

    /**
     * 渲染线程：把 Part 的模型根空间映射到 SubPart 的插值刚体位姿。
     * 关节目标来自父 SubPart，子 SubPart 由连接器带动；绘制时抵消从模型根到
     * {@code start_bone} 的插值动画链，只保留碰撞使用的起始骨绑定变换和子树内部动画。
     * <p>换基本身（含变体倍率与质心）由 {@link SubPartAttr#getRenderModelToBodyLocal} 给出，
     * 与装配预览、3D HUD 共用同一份，避免同贴图的两条路径尺寸不一致。</p>
     *
     * @param number 插值系数，0-1
     * @return 渲染用位姿矩阵，常用于渲染
     */
    public Matrix4f getRenderWorldPositionMatrix(@NotNull Number number) {
        return getWorldPositionMatrix(number).mul(attr.getRenderModelToBodyLocal(
                part.variant, part.getModelController().getModel(), number.floatValue()));
    }
}
