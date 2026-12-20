package io.github.sweetzonzi.machine_max.common.mech.vehicle;

import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.event.NeedsCollisionEvent;
import cn.solarmoon.spark_core.event.PhysicsContactEvent;
import cn.solarmoon.spark_core.physics.body.ManifoldPoint;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkManager;
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection;
import cn.solarmoon.spark_core.physics.terrain.SectionSnapshot;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.*;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.ArmorLevel;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableRigidObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.score_reward.ConnectorDetachReward;
import io.github.sweetzonzi.machine_max.common.score_reward.HitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PartDestroyReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardManager;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardScoring;
import io.github.sweetzonzi.machine_max.common.score_reward.TrackHitReward;
import net.minecraft.server.level.ServerPlayer;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Feedback;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IModularSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.HydrodynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.SubPartAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy.BuoyancyHandler;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.collision.CollisionHandler;
import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.CustomConnectorData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import net.minecraft.world.phys.Vec3;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.connector.ConnectorImpactEvent;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.InteractBox;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.InteractBoxes;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.util.ShapeHelper;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.MassUtil;
import io.github.sweetzonzi.machine_max.util.terrain.LocalHeightField;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.ToDoubleFunction;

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
        if (!contact.roadBody().isStatic()) {
            centerVelocity.subtractLocal(MMMath.relPointWorldVel(contact.roadLocalPoint(), contact.roadBody()));
        }
        // 轮胎自转会更换接地的胎面材料点，不能用当前轮转角旋转上一接触的力臂。
        var wheelVelocity = body.getAngularVelocity(null).cross(contact.wheelArmWorld());
        return DynamicUtil.projectWheelContactMotion(centerVelocity, wheelVelocity, contact.normal(),
                MMMath.localVectorToWorldVector(Vector3f.UNIT_X, rotation));
    }

    /**
     * 读取物理快照中的世界空间刚体包围盒，供载具包络等物理查询使用。
     *
     * @return 当前快照的世界空间包围盒；物理快照尚未生成时返回 null
     */
    @Nullable
    public AABB getPhysicsBoundingBox() {
        BoundingBox bounds = PhysicsBodyExtensionKt.stateOf(body).getCachedBoundingBox();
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

    /** 从客户端的物理快照计算整个呈现区间的保守包络，保留半格装饰余量。 */
    @Nullable
    private AABB buildRenderBoundingBox() {
        if (!body.isInWorld()) return null;
        var state = PhysicsBodyExtensionKt.stateOf(body);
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
    public final AbstractPart<?> part;
    public String name;
    public final SubPartAttr attr;
    public final ConcurrentHashMap<String, HitBox> hitBoxes = new ConcurrentHashMap<>();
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
    /**
     * 待结算命中事件：命中发生线程（主线程或物理线程）入队，主线程统一结算阶段清空。
     * <p>事件携带耐久伤害、结构冲击与物理冲量所需的数据；履带吸收标记是入口附加的一位状态。</p>
     */
    private final ConcurrentLinkedQueue<SubPartDamageEvent.Pre> accumulatedHits = new ConcurrentLinkedQueue<>();
    //物理
    public final boolean GROUND_COLLISION_ONLY;//是否仅和零件之下的地面方块碰撞
    public final float stepHeight;
    public Vec3 projectedArea = null;
    /** 服务端启用高度场的零件在本步采样的最低点。禁用攀爬时不采样。 */
    public float bodyMinY = -99999;
    public final HashSet<BlockPos> climbableBlocks = new HashSet<>();
    public final LocalHeightField heightField = new LocalHeightField(3);//爬坡辅助用高度场
    public final CollisionHandler collisionHandler;
    @Nullable
    private final BuoyancyHandler buoyancyHandler;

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
     * 创建子零件刚体及其碰撞、地形和交互运行时数据。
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
        this.name = name;
        this.attr = attr;
        this.terrainGeometry = attr.blockCollision.collidesWithTerrain() || !attr.wheelRadius.isEmpty()
                ? new TerrainGeometry(collisionShape, attr.isWheelSurface) : null;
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
        this.stepHeight = attr.stepHeight;
        this.projectedArea = attr.projectedArea;
        this.collisionHandler = new CollisionHandler(this);
        this.buoyancyHandler = !level.isClientSide() && attr.getBuoyancyGeometry().pointCount() > 0
                ? new BuoyancyHandler(this) : null;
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

    /** 主线程：完成零件终止清理，独立销毁走旧入口，整车销毁沿用同一批物理任务。 */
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
     * <b>相位是硬约束：</b>本方法由 {@link #preTick()} 调用，而它在 {@code LevelTickEvent.Pre} 的
     * HIGHEST 优先级上，早于 Spark 在 HIGH 优先级里对每个刚体做的 {@code stateOf(...)} 快照。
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

    /** 结算主线程状态；客户端在 Spark 采集物理快照后更新渲染剔除盒。 */
    @Override
    public void postTick() {
        // 父类在本次主线程 tick 发送脏字段，先将已完成的物理步结果写入同步表。
        if (!isRemoved) {
            if (level.isClientSide()) {
                if (part.assembly instanceof VehicleCore) renderBoundingBox = buildRenderBoundingBox();
            } else {
                getSyncedData().set(WHEEL_SUPPORTED_ID, isWheelSupported());
            }
        }
        super.postTick();
        for (AbstractConnector connector : this.orderedConnectors()) connector.mcTick();
        collisionHandler.effectManager.tick();
    }

    // ===== 临时流体动力计算向量缓存，避免每 tick 分配 =====
    @Getter(AccessLevel.NONE)
    private final List<PhysicsRayTestResult> aeroRayHits = new ArrayList<>();
    private final Vector3f tmpRigidVel = new Vector3f();
    private final Vector3f tmpLocalVel = new Vector3f();
    private final Vector3f tmpWorldVel = new Vector3f();
    private final Vector3f tmpRayDir = new Vector3f();
    private final Vector3f tmpTarget = new Vector3f();
    private final Vector3f tmpLocalAeroForce = new Vector3f();
    private final Vector3f tmpRigidAeroForce = new Vector3f();

    /**
     * 执行一个物理步前的子零件更新。
     * <p>重置本步轮面支撑采样、刷新命中框和连接器状态，并计算服务端的地形高度场及可爬方块列。</p>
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
        if (tmpWorldVel.lengthSquared() > 0.01f) {
            for (Map.Entry<String, HydrodynamicAttr> entry : attr.hydrodynamics.entrySet()) {
                String name = entry.getKey();
                HydrodynamicAttr hydrodynamicAttr = entry.getValue();

                for (String locatorName : attr.hydrodynamicLocators.get(name)) {
                    // 默认作用点位于刚体原点。局部位置和朝向在计算中只读。
                    Transform hydroCenterTransform = findLocatorLocalTransform(locatorName);
                    Vector3f hydroCenterPos = hydroCenterTransform == null ? Vector3f.ZERO : hydroCenterTransform.getTranslation();
                    Quaternion hydroCenterRot = hydroCenterTransform == null ? Quaternion.IDENTITY : hydroCenterTransform.getRotation();

                    // === 计算气动点局部速度 ===
                    MMMath.relPointLocalVel(hydroCenterPos, this.body, tmpRigidVel);
                    MyQuaternion.rotate(hydroCenterRot, tmpRigidVel, tmpLocalVel);

                    if (tmpLocalVel.lengthSquared() < 0.01f) continue;

                    // === 遮挡检测（仅一次，沿来流方向） ===
                    float occlusion = 1f;
                    double range = hydrodynamicAttr.effectiveRange();
                    if (range > 0) {
                        // 世界坐标下的来流方向
                        MyQuaternion.rotate(hydroCenterRot, tmpLocalVel, tmpRayDir);
                        tmpRayDir.negateLocal().normalize();

                        Vector3f pos = getLocatorWorldPos(locatorName);
                        tmpTarget.set(tmpRayDir).multLocal((float) range).addLocal(pos);

                        List<PhysicsRayTestResult> results =
                                getPhysicsLevel().getWorld().rayTest(pos, tmpTarget, aeroRayHits);

                        for (PhysicsRayTestResult ray : results) {
                            var hit = ray.getCollisionObject();
                            if (hit == this.body) continue;

                            var owner = PhysicsBodyExtensionKt.getOwner(hit);
                            if (owner instanceof SubPart sp &&
                                    sp.part.assembly == this.part.assembly &&
                                    sp.attr.hydroPriority >= attr.hydroPriority) {

                                occlusion = Math.min(occlusion, ray.getHitFraction());
                                break;
                            }
                        }
                        aeroRayHits.clear();
                    }

                    if (occlusion <= 0f) continue;

                    // === 气动力计算（气动点局部坐标） ===
                    tmpLocalAeroForce.set(
                            DynamicUtil.aeroDynamicForce(
                                    1.29f,        // kg/m^3 空气密度
                                    1.8e-5f,      // Pa·s 动力粘度
                                    this.projectedArea,
                                    hydrodynamicAttr,
                                    tmpLocalVel
                            )
                    ).multLocal(occlusion);

                    // === 转回刚体局部坐标 ===
                    MyQuaternion.rotateInverse(hydroCenterRot, tmpLocalAeroForce, tmpRigidAeroForce);

                    // === 应用到世界 ===
                    Quaternion rotation = body.getPhysicsRotation(null);
                    Vector3f worldAeroForce = MMMath.localVectorToWorldVector(tmpRigidAeroForce, rotation);
                    this.body.applyForce(
                            worldAeroForce,
                            MMMath.localVectorToWorldVector(hydroCenterPos, rotation)
                    );
                    // 行车记录仪：整车气动合力按装配体累加，不参与物理
                    if (this.part.assembly instanceof VehicleCore vehicle) {
                        vehicle.accumulateAeroForce(worldAeroForce.x, worldAeroForce.y, worldAeroForce.z);
                    }
                }
            }
        }
        //攀爬辅助处理
        if (attr.blockCollision.collidesWithTerrain()) {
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
            // 仅在中心方块发生变化时重建高度场 (定期重建以反映方块更新)。ground 模式的接触
            // 优先使用平滑面，climb_assist 允许轮面在浅侵入且抬升跟得上时提前接管。
            if (blockX != lastHFBlockX || blockZ != lastHFBlockZ || physicsTickCount % 100 == 0) {
                heightField.rebuild(getPhysicsLevel(), blockX, blockZ, bodyMinY);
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
            var topAt = new ClimbSurface(getPhysicsLevel().terrainManager);
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    range.collect(x, z, topAt, climbableBlocks);
                }
            }
        }

    }

    /**
     * 物理线程在一次方块范围扫描或一次虚拟立面搜索内复用所在区段的引用。
     * 换区段时重新查找，方块快照逐格实时读取，保证同一步内已破坏的方块立即失效。
     */
    private static final class ClimbSurface implements ToDoubleFunction<BlockPos> {
        private final PhysicsChunkManager manager;
        private PhysicsChunkSection section;
        private int cx, cy, cz;

        private ClimbSurface(PhysicsChunkManager manager) {
            this.manager = manager;
        }

        /**
         * 读取可参与高度场的地表顶高。
         *
         * @param pos 世界坐标，仅本次读取有效
         * @return 世界顶高，未加载或无有效地表时返回 NaN
         */
        @Override
        public double applyAsDouble(BlockPos pos) {
            int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
            if (section == null || x != cx || y != cy || z != cz) {
                cx = x;
                cy = y;
                cz = z;
                section = manager.getSectionForBlockPos(pos);
                if (section == null) return Double.NaN;
            }
            SectionSnapshot.BlockSnapshot block = section.getBlockSnapshot(pos);
            if (block == null || !LocalHeightField.isHeightFieldSurface(block.getState())) return Double.NaN;
            BlockState state = block.getState();
            double height = state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                    ? 1.0 : state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).max(Direction.Axis.Y);
            return pos.getY() + height;
        }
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
                maxPenetration, climbableBlocks, new ClimbSurface(getPhysicsLevel().terrainManager), this::climbWallFaceTouchesWheel);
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
     * 返回命中箱的等效护甲厚度（mm RHA），已计入耐久衰减与入射角。
     * <p>
     * 入射角只对启用了 {@code angle_effect} 的材质生效，等效厚度为
     * {@code 垂直厚度 / |cosθ|}；缺少命中几何（速度或法线为零）时按垂直入射处理。
     * <p>
     * 上下文中的 {@link BFDamageContext#penetration()} 是入射前的有效穿深，
     * 角度修正全部落在护甲侧——伤害来源不应预先按角度折减穿深，否则会对启用
     * 角度效应的材质重复计入。
     */
    @Override
    public float getRHA(BFDamageContext ctx) {
        HitBox hitBox = findHitBox(ctx);
        float verticalRha = getRHA(hitBox);
        if (!armorMaterial(hitBox).armor().angleEffect()) return verticalRha;
        return ArmorUtil.getEquivalentArmor(verticalRha,
                ArmorUtil.getImpactAngle(ctx.hitVelocity(), ctx.hitNormal()));
    }

    /**
     * 该 SubPart 的垂直等效装甲厚度（mm RHA），已计入耐久衰减，不含入射角修正。
     *
     * <p>履带存活时取履带装甲层，耐久比例取**命中该成员时它所压的那一块材料扇区**：
     * 同一发命中的装甲判定与耐久扣减因此落在同一段带上。</p>
     *
     * @param hitBox 命中的碰撞箱；为 {@code null} 时只可能走履带装甲层
     */
    public float getRHA(@Nullable HitBox hitBox) {
        TrackLink track = this.trackLink;
        if (hasLiveTrack(track)) {
            return ArmorUtil.rha(track.attr().armor(), track.attr().thicknessMm(),
                    track.sectorRatio(this));
        }
        return hitBox == null ? 0f : hitBox.getRHA(this);
    }

    /**
     * 履带接触的唯一判据：履带在位（已建造且未断带），且命中的是本零件轮的轮面。
     *
     * <p>{@code setupFriction} 与 {@code setupContactFriction} 共用该判定；非轮面的
     * 碰撞箱（车体、悬挂等）仍走自身材料。未建造的带只有设计、没有材料，不提供轮面摩擦；
     * 断带后轮面退回各轮自身的材质，表现为明显打滑。</p>
     *
     * @param hitBoxIndex 碰撞点索引
     */
    public boolean isTrackContact(int hitBoxIndex) {
        TrackLink track = this.trackLink;
        return hasLiveTrack(track) && isWheel(hitBoxIndex) && isWheelSurface(hitBoxIndex);
    }

    /**
     * 接触物理使用的材料：履带轮面用履带材料，其余用碰撞箱的有效材料。
     *
     * @param hitBoxIndex 碰撞点索引
     * @param hitBox      命中的碰撞箱
     */
    public MaterialAttr contactMaterial(int hitBoxIndex, HitBox hitBox) {
        if (isTrackContact(hitBoxIndex)) return trackLink.attr().material();
        return hitBox.attr.getEffectiveMaterial();
    }

    /**
     * 命中结算使用的材料：履带存活时整条履带包住轮组，成员 SubPart 的所有命中都先用
     * 履带装甲层；断带后回退到命中碰撞箱自身的材料。
     *
     * @param hitBox 命中的碰撞箱；缺失时回退默认材质
     */
    public MaterialAttr armorMaterial(@Nullable HitBox hitBox) {
        TrackLink track = this.trackLink;
        if (hasLiveTrack(track)) return track.attr().material();
        return hitBox == null ? MaterialAttr.DEFAULT : hitBox.attr.getEffectiveMaterial();
    }

    /**
     * 产片用的装甲层物理厚度（mm），与 {@link #getRHA} / {@link #armorMaterial} 同一派生规则。
     *
     * <p>履带存活时取履带型号的 {@code thickness_mm}，否则取命中箱的 {@code thickness}。
     * 这个值只用于把「每 10 mm 满额片数」换算成这块板的满额片数，不参与穿甲判定：等效装甲厚度
     * {@code A_eff} 与它不是同一个量，不能用 {@code mm RHA} 回推物理厚度。</p>
     *
     * @param hitBox 命中的碰撞箱；与 {@link #getRHA(HitBox)} 相同，为 {@code null} 时只可能走履带装甲层
     * @return 厚度（mm）；没有可用的装甲层时为 0
     */
    public float armorThicknessMm(@Nullable HitBox hitBox) {
        TrackLink track = this.trackLink;
        if (hasLiveTrack(track)) return track.attr().thicknessMm();
        return hitBox == null ? 0f : hitBox.attr.thickness;
    }

    /**
     * 装甲伤害修正：条件化修改器 → 线性减伤 → 百分比乘算。
     *
     * <p>与 {@link HitBox#modifyDamage} 同构；材料取自 {@link #armorMaterial}，
     * 耐久比例取自履带（存活时）或本 SubPart。</p>
     *
     * @param hitBox 命中的碰撞箱
     * @param source 伤害来源
     * @param amount 原始伤害量
     * @return 修正后的伤害量
     */
    public float modifyArmorDamage(@Nullable HitBox hitBox, DamageSource source, float amount) {
        MaterialAttr.ArmorAttr armor = armorMaterial(hitBox).armor();
        float ratio = hasLiveTrack(trackLink)
                ? trackLink.sectorRatio(this)
                : getMaxDurability() > 0f ? Math.clamp(getDurability() / getMaxDurability(), 0f, 1f) : 1f;
        float dmg = armor.damageModifiers().apply(source, amount);
        dmg = Math.max(0f, dmg - ArmorUtil.resist(armor, ratio));
        return dmg * ArmorUtil.mult(armor, ratio);
    }

    /**
     * 「履带能否替成员轮吃下这一发」。
     *
     * <p>三件事必须同时成立：履带没被释放、已经建造（材料扇区非空）、没有断带。未建造的带只有
     * 设计没有材料，既不能吸伤害，也不能作为机械件存在——这一条是所有履带门控的唯一来源。</p>
     */
    private static boolean hasLiveTrack(@Nullable TrackLink track) {
        return track != null && !track.isDisposed() && track.isBuilt() && !track.isBroken();
    }

    /** 本次伤害是否由普通碰撞发起（见 {@link MMDamageExtensions#COLLISION_IMPACT}）。 */
    private static boolean isCollisionImpact(BFDamageContext ctx) {
        Boolean flag = ctx.extensions().get(MMDamageExtensions.COLLISION_IMPACT);
        return flag != null && flag;
    }

    @Override
    public ArmorLevel getArmorLevel(BFDamageContext ctx) {
        return ArmorLevel.fromRha(getRHA(ctx));
    }

    /**
     * 应用命中框的穿深修正（{@code penetration_modifiers}）。
     * <p>
     * 这是全流程中施加该修正的唯一位置：上下文里的 {@link BFDamageContext#penetration()}
     * 必须是未经护甲修正的原始穿深，构造上下文的调用方不要预先调用
     * {@link HitBox#modifyPiercing}，否则修正会被乘两次。
     * </p>
     */
    @Override
    public float modifyPenetration(BFDamageContext ctx) {
        TrackLink track = this.trackLink;
        if (hasLiveTrack(track)) {
            return track.attr().armor().piercingModifiers().apply(ctx.source(), ctx.penetration());
        }
        HitBox hitBox = findHitBox(ctx);
        return hitBox.modifyPiercing(ctx.source(), ctx.penetration());
    }

    @Override
    public boolean isArmorPenetrated(BFDamageContext ctx) {
        return modifyPenetration(ctx) > getRHA(ctx);
    }

    /**
     * 穿甲结果判定：跳弹 → 击穿 → 未击穿。
     * <p>
     * 默认实现仅区分击穿/未击穿，此处覆写增加跳弹判定：
     * 根据入射角、弹丸口径、穿深和装甲RHA综合计算跳弹概率。
     * 碾压时（口径或穿深远超装甲）免疫跳弹。
     *
     * @param ctx 命中上下文
     * @return PENETRATED / BLOCKED / RICOCHET
     */
    @Override
    public PenetrationResult resolvePenetration(BFDamageContext ctx) {
        // 普通碰撞不是弹道命中：不掷跳弹随机数，也没有穿深概念
        if (isCollisionImpact(ctx)) return PenetrationResult.BLOCKED;

        // 计算入射角（与法线夹角，度）；缺少弹道信息时按垂直入射处理
        float impactAngleDeg = (float) Math.toDegrees(
                ArmorUtil.getImpactAngle(ctx.hitVelocity(), ctx.hitNormal()));

        // 从扩展容器读取口径（mm），若未写入则回退到0（无碾压保护）
        float caliber = ctx.extensions().get(BFDamageExtensions.CALIBER);
        float effectivePen = modifyPenetration(ctx);
        float armorRha = getRHA(ctx);

        // 跳弹判定
        if (ArmorUtil.shouldRicochet(impactAngleDeg, caliber, effectivePen, armorRha)) {
            return PenetrationResult.RICOCHET;
        }

        return isArmorPenetrated(ctx) ? PenetrationResult.PENETRATED : PenetrationResult.BLOCKED;
    }

    /**
     * 根据穿甲结果计算最终伤害量（毫米级精度）。
     * <p>
     * PENETRATED：击穿，伤害由碰撞箱的 {@code modifyDamage} 处理（考虑装甲后效衰减）；
     * BLOCKED / RICOCHET：未击穿，若碰撞箱支持钝伤（{@code hasUnpenDamage}），
     * 按穿深/装甲厚度比计算钝伤比例（幂函数衰减），否则为 0。
     *
     * @param ctx    命中上下文
     * @param result 由 {@link #resolvePenetration} 返回的穿甲结果
     * @return 最终伤害量
     */
    @Override
    public float calculateFinalDamage(BFDamageContext ctx, PenetrationResult result) {
        TrackLink track = this.trackLink;
        HitBox hitBox = findHitBox(ctx);
        if (isCollisionImpact(ctx)) {
            // 碰撞伤害的 baseDamage 已按双方防护分配完毕，这里只走材质修正；
            // 忽略 unpen_power 与穿深比例，避免把 HP 伪装成毫米穿深
            return modifyArmorDamage(hitBox, ctx.source(), ctx.baseDamage());
        }
        if (hasLiveTrack(track)) {
            var armor = track.attr().armor();
            if (result == PenetrationResult.PENETRATED) {
                return modifyArmorDamage(hitBox, ctx.source(), ctx.baseDamage());
            }
            if (armor.unpen_power() > 0f) {
                float rha = getRHA(ctx);
                if (rha > 0f) {
                    float ratio = Math.clamp(modifyPenetration(ctx) / rha, 0f, 1f);
                    float unpenDmg = ctx.baseDamage() * (float) Math.pow(ratio, armor.unpen_power());
                    return modifyArmorDamage(hitBox, ctx.source(), unpenDmg);
                }
            }
            return 0f;
        }
        if (result == PenetrationResult.PENETRATED) {
            return hitBox.modifyDamage(ctx.source(), ctx.baseDamage());
        }
        if (hitBox.hasUnpenDamage()) {
            float rha = getRHA(ctx);
            if (rha > 0) {
                float ratio = Math.clamp(modifyPenetration(ctx) / rha, 0f, 1f);
                float unpenDmg = ctx.baseDamage() * (float) Math.pow(ratio, hitBox.getUnpenPower());
                return hitBox.modifyDamage(ctx.source(), unpenDmg);
            }
        }
        return 0f;
    }

    /**
     * 零件命中入口：登记一条完整命中记录，耐久、结构冲击与物理冲量由主线程按各自许可结算。
     *
     * <p>本方法是命中数据唯一的收集点：同一次命中的目标、伤害来源、协议上下文、目标命中箱、
     * 入口事件取消标志、金额、结构冲击量与命中几何在这里一次构造并入队，随后不再回读可变上下文。
     * 履带吸收耐久与击退回退公式仍在本方法内即时处理，保持既有的耐久与击退语义。</p>
     *
     * <p>命中音效与命中火花不在这里发出：两者都在主线程的
     * {@link #settleAccumulatedDamage()} 里按同一笔命中记录一并决定并发给客户端，
     * 因此音频与视觉共用同一个穿甲判据，也不会因为物理线程直接发包而绕过主线程结算。</p>
     *
     * <p><b>调用线程：</b>命中发生线程（主线程或物理线程），与 {@link BFDamageApi#hurt} 的调用线程相同。
     * 本方法不操作物理体：需要物理副作用的命令一律投递到 PPhase 队列。</p>
     *
     * @param source 伤害来源
     * @param amount 本次调用收到的伤害量
     * @return 是否接受了本次命中
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (isRemoved) return false;
        if (level.isClientSide()) return true;
        // 通过 TB 上下文栈取回完整的命中上下文
        BFDamageContext ctx = BFDamageApi.getContextFor(this);
        if (ctx == null) {
            // 不在协议管线内，尝试用低信息量上下文模拟
            ctx = createContextFromVanilla(source, amount);
        }
        if (ctx == null) {
            // 仍不在协议管线内，丢弃伤害
            return false;
        }
        // 触发伤害事件：取消标志随命中记录传递，不提前返回，结构冲击仍有自己的许可通道
        SubPartDamageEvent.Pre event = NeoForge.EVENT_BUS.post(new SubPartDamageEvent.Pre(this, ctx, amount));
        ctx = event.getCtx();
        amount = event.getDamageAmount(); // 以事件最终结果为准
        // 履带存活期间由履带装甲层吸收伤害：扣履带耐久，跳过 SubPart 自身耐久 / HitBox 子系统伤害
        TrackLink track = this.trackLink;
        boolean trackAbsorbed = !event.isCanceled() && hasLiveTrack(track);
        // 一次构造入口事件；零伤害、入口取消与履带吸收的命中同样入队，三条通道分别判定
        accumulateHit(event, trackAbsorbed);
        if (event.isCanceled()) return false;
        // 板后产片：入口事件之后、履带扣耐久之前判定，A_eff 读到的仍是本次命中时的扇区系数
        ArmorSpall.judge(this, ctx);
        if (trackAbsorbed) {
            // 伤害落到「命中那一刻该成员压着的那一块材料扇区」，与装甲两步用同一条派生规则
            track.damage(track.sectorOf(this), amount, getId(), RewardManager.damagePlayer(ctx));
            return true;
        }
        // 命中音效与火花的表现在主线程结算阶段随命中记录一并发出，本方法不直接播表现
        return true;
    }

    /**
     * 把一条入口命中事件入队，等待主线程统一结算。
     * <p><b>调用线程：</b>命中发生线程（主线程或物理线程）。</p>
     *
     * @param event         本次命中的入口事件
     * @param trackAbsorbed 履带装甲层是否已吸收本次耐久伤害
     */
    private void accumulateHit(SubPartDamageEvent.Pre event, boolean trackAbsorbed) {
        event.setTrackAbsorbed(trackAbsorbed);
        // 只为实际入账的零件耐久伤害设置受击反馈时间：入口取消与履带吸收都不在零件耐久入账
        if (!event.isCanceled() && !trackAbsorbed && event.getDamageAmount() > 0f) {
            hurtTime = hurtDuration;
        }
        accumulatedHits.add(event);
    }

    @Override
    @Nullable
    public BFDamageContext createContextFromVanilla(DamageSource source, float amount) {
        // 原版伤害没有弹道上下文；补出方向，使刚体冲量与入射角不只对显式协议命中生效。
        return BFDamageContext.builder()
                .source(source)
                .baseDamage(amount)
                .hitVelocity(vanillaHitVelocity(source))
                .penetration(amount)
                .build();
    }

    /**
     * 从协议外伤害来源推导入射方向：爆炸取来源位置指向本零件，投射物取飞行方向，
     * 活体取视线，其余有源位置伤害取来源位置指向本零件；无源位置时返回零矢量。
     */
    private Vec3 vanillaHitVelocity(DamageSource source) {
        if (source.is(DamageTypes.EXPLOSION) || source.is(DamageTypes.PLAYER_EXPLOSION)) {
            return radialHitVelocity(source.getSourcePosition());
        }
        Entity direct = source.getDirectEntity();
        if (direct instanceof Projectile projectile) {
            Vec3 motion = projectile.getDeltaMovement();
            return motion.lengthSqr() > 1.0e-12 ? motion.scale(20.0) : Vec3.ZERO;
        }
        if (direct instanceof LivingEntity attacker) {
            return attacker.getViewVector(1.0f);
        }
        return radialHitVelocity(source.getSourcePosition());
    }

    private Vec3 radialHitVelocity(@Nullable Vec3 origin) {
        if (origin == null) return Vec3.ZERO;
        Vector3f location = body.getPhysicsLocation(null);
        Vec3 direction = new Vec3(location.x - origin.x, location.y - origin.y, location.z - origin.z);
        return direction.lengthSqr() > 1.0e-12 ? direction : Vec3.ZERO;
    }

    /**
     * 根据上下文查找命中的碰撞箱
     */
    @NotNull
    private HitBox findHitBox(@NotNull BFDamageContext ctx) {
        HitBox hitBox = ctx.extensions().get(MMDamageExtensions.HIT_BOX);
        if (hitBox != null) return hitBox;
        // 回退：找装甲最厚的
        return findStrongestHitBox();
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
     * <p>根据冲击和各连接点的距离，把冲击分配到各个连接点</p>
     * <p>Distributes the impact to each connector based on the distance to each connector</p>
     * <p>本方法只计算分配表，不应用冲击：调用方先取得完整的分配表，再逐项应用，
     * 避免同一笔冲击在分配过程中因连接断开而重新归一化。</p>
     *
     * @param impact      本次命中的总冲击量
     * @param impactPoint 冲击点（世界坐标）
     * @return 连接点 → 分配到的冲击量；没有可参与分配的连接点时为空 Map
     */
    protected Map<AbstractConnector, Float> distributeDamageImpactToConnectors(float impact, Vector3f impactPoint) {
        // 先按距离收集权重，归一化后就地改写为分配量，避免为 Post 事件再复制一份 Map
        Map<AbstractConnector, Float> distribution = new HashMap<>();
        float totalImpactWeight = 0;
        // 可调节参数
        final float DISTANCE_EXPONENT = 2.0f; // 距离指数：1=反比，2=平方反比
        final float MIN_DISTANCE = 0.1f; // 最小距离，防止除零和过大的权重
        for (AbstractConnector connector : this.orderedConnectors()) {
            if (!connector.hasPart() || connector.isInternal() || connector.attr.getImpactMultiplier() <= 0)
                continue; // 仅有连接且可破坏的连接点参与分配
            Vector3f connectorPos = MMMath.relPointWorldPos(connector.offsetFromMassCenter.getTranslation(), this.body);
            float distance = Math.max(connectorPos.distance(impactPoint), MIN_DISTANCE);
            // 权重是距离的指数反比，距离越远权重越小
            float weight = 1.0f / (float) Math.pow(distance, DISTANCE_EXPONENT);
            distribution.put(connector, weight);
            totalImpactWeight += weight;
        }
        if (totalImpactWeight <= 0f) return Map.of();
        // 分配冲击伤害
        for (Map.Entry<AbstractConnector, Float> entry : distribution.entrySet()) {
            entry.setValue(impact * (entry.getValue() / totalImpactWeight));
        }
        return distribution;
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
     * <p>结算本次批次内的每一条命中事件：逐次应用结构冲击与耐久伤害，批次结束后统一扣减耐久并通告装配体，在主线程中统一处理，参见 {@link DestroyableObject#postTick()}</p>
     * <p>Settles each hit event of the batch, then applies the durability loss and notifies the assembly, handled in the main thread, see {@link DestroyableObject#postTick()}</p>
     *
     * <p>四条通道独立结算：结构冲击按连接点自己的许可处理，不被入口取消或零耐久伤害跳过；
     * 耐久伤害在入口取消、履带吸收与非正金额时不入账；物理冲量由 Level 级主线程列表统一发布，
     * 本方法不直接投递冲量。入口获准的接触逐笔生成表现，附近特效按单包限额发送，
     * 射手按实际命中分片接收自己的结果。</p>
     *
     * <p>命中箱所属子系统另有两条钩子：{@code onHit} 对每一笔未被入口取消、未被履带吸收的命中
     * 恰好调用一次，与金额是否为正无关，且排在 {@code onHurt} 之前；{@code onHurt} 只在金额为正时
     * 调用（见 {@link io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem#onHit}）。</p>
     *
     * <p><b>调用线程：</b>主线程（每个 Level 在本轮全部零件结算完成后统一发布冲量）。</p>
     */
    @Override
    protected void settleAccumulatedDamage() {
        if (level.isClientSide() || accumulatedHits.isEmpty()) return;
        float remaining = Math.max(0f, getDurability()); // 本批开始前读取一次，批内沿用该值
        float drained = 0f;                              // 本批此前已结算的量（取自子系统事件的最终金额）
        BFDamageContext fatalHit = null;
        List<SubPartHitDamage> hits = new ArrayList<>();
        List<SubPartHitEffectPayload.Entry> effects = new ArrayList<>();
        List<ServerPlayer> shooters = new ArrayList<>();
        // TaCZ 等模组可以对同一交点分别结算普通伤害和穿甲伤害。只合并表现，耐久与战果逐笔结算。
        Map<Projectile, Integer> projectileEffects = new HashMap<>();
        while (!accumulatedHits.isEmpty()) {
            SubPartDamageEvent.Pre event = accumulatedHits.poll();
            if (event == null) continue;
            BFDamageContext ctx = event.getCtx();
            // 结构冲击：独立通道，入口取消、履带吸收与零耐久伤害都不跳过它
            applyStructuralImpact(event);
            // 物理冲量：同样独立于耐久分支，子系统取消耐久不影响它；只收进 Level 级列表，不在此发布
            queuePhysicsImpulse(event);
            HitBox hitBox = findHitBox(ctx);
            if (event.isCanceled()) continue;
            if (event.isTrackAbsorbed()) {
                if (hitBox != null) collectHitEffect(ctx, hitBox, event, false, effects, shooters, projectileEffects);
                // 正伤害由履带结算并上报；零伤害没有入履带队列，在这里保留一次履带命中反馈。
                if (event.getDamageAmount() <= 0f) {
                    var player = RewardManager.damagePlayer(ctx);
                    if (player != null) RewardManager.report(player, new TrackHitReward(0));
                }
                continue;
            }
            float entryDamage;
            if (hitBox != null && hitBox.getSubsystem() != null) {
                entryDamage = hitBox.getSubsystem().settleHit(event);
            } else {
                entryDamage = event.getDamageAmount();
            }
            // 钩子可以阻断向车体传伤，但本次实际接触和模块损坏需要保留。
            if (hitBox != null) {
                boolean damaged = !event.isCanceled() && entryDamage > 0f && event.getDamageAmount() > 0f && remaining > drained;
                collectHitEffect(ctx, hitBox, event, damaged, effects, shooters, projectileEffects);
            }
            if (entryDamage <= 0f) {
                if (!event.isCanceled()) reportSettledHit(event, 0f);
                continue;
            }
            if (event.isCanceled()) continue; // 被子系统取消的命中不产生记录，也不扣耐久
            // 广播事件：金额与上下文沿用入队原值，供第三方记账
            NeoForge.EVENT_BUS.post(new SubPartDamageEvent.Post(this, ctx, entryDamage));

            // 子系统可以下调本次金额：事件最终金额是零件耐久与载具伤害的唯一输入
            float effective = Math.max(0f, event.getDamageAmount());
            // 本次命中开始前的剩余耐久：用于把本次伤害拆成"零件承受"与"溢出摧毁"两段
            float leftBefore = Math.max(0f, remaining - drained);
            reportSettledHit(event, Math.min(effective, leftBefore));
            if (effective <= 0f) continue;
            float vehicleDamage = part.assemblyDamage(effective, leftBefore, isDestroyed());
            drained += effective;
            if (leftBefore > 0f && drained >= remaining) fatalHit = ctx;
            if (vehicleDamage > 0f) {
                hits.add(new SubPartHitDamage(effective, vehicleDamage, ctx, part));
            }
        }
        if (drained > 0f) {
            setDurability(Math.clamp(getDurability() - drained, 0, getMaxDurability()));
            part.onDurabilityChanged();
            // 部件已进入倒计时时，追加伤害加速部件级倒计时；推进不得低于全局配置的下限
            if (part.isDestroyed()) {
                int extraAdvance = Math.round(drained * MMServerConfig.getSubPartDestroyAdvanceTicksPerDamage());
                part.advanceDestroyTimer(extraAdvance);
            }
        }
        // 通告晚于耐久写入：装配体可以据此读取零件的最新状态
        if (!hits.isEmpty() && part.assembly != null) {
            part.assembly.onPartDamage(part, List.copyOf(hits));
        }
        // 附近表现与定向命中合并分发，同一个接收者只播放一次世界特效。
        if (!effects.isEmpty() && level instanceof ServerLevel serverLevel) {
            SubPartHitEffectPayload.broadcast(serverLevel, getPresentationPosition(), getId(), effects, shooters);
        }
        // 在基类的判毁阶段之前提交同一个状态边沿，这样无需跨方法保存致命伤及其归属。
        if (fatalHit != null && checkDestroyed()) {
            setDestroyed();
            if (part.isDestroyed()) reportPartDestroyed(fatalHit);
        }
        // 同步包由基类 postTick 在结算之后统一发送，本方法内不发送
    }

    /**
     * 在主线程提交已结算的命中。普通弹丸与破片用同一条路径，只按归因和实际命中结果判定。
     *
     * @param event 已入队的命中事件，穿甲结果来自其伤害上下文
     * @param appliedDamage 本次命中实际扣去的子零件耐久
     */
    private void reportSettledHit(SubPartDamageEvent.Pre event, float appliedDamage) {
        var ctx = event.getCtx();
        var player = RewardManager.damagePlayer(ctx);
        if (player == null) return;
        var result = ctx.penetrationResult();
        var outcome = result == null ? HitReward.Outcome.HIT : switch (result) {
                    case PENETRATED -> HitReward.Outcome.PENETRATED;
                    case BLOCKED -> HitReward.Outcome.BLOCKED;
                    case RICOCHET -> HitReward.Outcome.RICOCHET;
                };
        int target = player.level() == level ? getId() : PlayerReward.NO_TARGET;
        int score = outcome == HitReward.Outcome.RICOCHET ? 0 : RewardScoring.hit(appliedDamage);
        RewardManager.report(player, new HitReward(score, outcome, target));
    }

    /**
     * 上报最后一个子零件因受击实际摧毁后确认的部件战果。
     *
     * @param ctx 使当前子零件耐久首次归零的命中
     */
    private void reportPartDestroyed(BFDamageContext ctx) {
        var player = RewardManager.damagePlayer(ctx);
        if (player == null) return;
        int target = player.level() == level ? part.rootSubPart.getId() : PlayerReward.NO_TARGET;
        RewardManager.report(player, new PartDestroyReward(RewardScoring.partDestroy(), target));
    }

    /**
     * 服务端主线程为一笔获准的命中确定收件人。对射手保留实际结算结果，
     * 含零扣血与履带吸收。普通攻击需要真实命中箱和交点，缺少几何的耐久结算不触发回放。
     *
     * @param ctx 入口监听后的弹道上下文
     * @param hitBox 实际命中箱
     * @param event 本次结算的事件
     * @param damaged 本次命中实际扣减了宿主耐久
     * @param effects 本批世界特效和个人反馈
     * @param shooters 与条目逐一对应的可选射手
     * @param projectileEffects 本批中各外部投射物最近的表现条目下标
     */
    private void collectHitEffect(BFDamageContext ctx, HitBox hitBox, SubPartDamageEvent.Pre event, boolean damaged,
                                  List<SubPartHitEffectPayload.Entry> effects, List<ServerPlayer> shooters,
                                  Map<Projectile, Integer> projectileEffects) {
        int projectileId = ctx.handler() instanceof BallisticProjectile shot ? shot.getId() : 0;
        boolean blast = projectileId == 0 && (ctx.extensions().contains(MMDamageExtensions.SPALL_PENETRATION_MULTIPLIER)
                || ctx.source().is(DamageTypeTags.IS_EXPLOSION));
        ServerPlayer player = RewardManager.damagePlayer(ctx);
        Feedback feedback = Feedback.NONE;
        // BF 构造器把未填写的点设为 Vec3.ZERO 单例。按引用识别缺省值，允许射线实际落在世界原点。
        if (player != null && player.level() == level && !player.isRemoved()
                && ctx.extensions().get(MMDamageExtensions.HIT_BOX) == hitBox && hitBox.subPart == this
                && ctx.hitPoint() != Vec3.ZERO && Double.isFinite(ctx.hitPoint().lengthSqr())
                && !ctx.source().is(DamageTypes.FLY_INTO_WALL) && !ctx.source().is(MMDamageTypes.PART_COLLISION)
                && part.assembly instanceof VehicleCore vehicle && MMServerConfig.HIT_REPLAY.get() > 0) {
            VehicleRoiManager.hit(player, vehicle);
            feedback = MMServerConfig.HIT_REPLAY.get() == 1 ? Feedback.EXTERIOR
                    : event.isSubsystemDisabled() ? Feedback.DISABLED
                    : (hitBox.getSubsystem() != null ? event.isSubsystemDamaged() : damaged)
                    ? Feedback.DAMAGED : Feedback.CONTACT;
        }
        if (feedback == Feedback.NONE && effects.size() >= SubPartHitEffectPayload.MAX_ENTRIES) return;
        boolean penetrated = ctx.penetrationResult() == null ? isArmorPenetrated(ctx)
                : ctx.penetrationResult() == PenetrationResult.PENETRATED;
        Vec3 sprayDir = penetrated ? ctx.hitVelocity() : ctx.hitNormal();
        Vec3 offset = ctx.hitPoint().subtract(getPresentationPosition());
        var effect = new SubPartHitEffectPayload.Entry(hitBox.getHitBoxKey(),
                (float) offset.x, (float) offset.y, (float) offset.z,
                (float) sprayDir.x, (float) sprayDir.y, (float) sprayDir.z,
                penetrated, event.isTrackAbsorbed(), projectileId, ImpactFlash.strength(ctx),
                feedback, blast, ctx.penetrationResult() == PenetrationResult.RICOCHET);
        if (feedback != Feedback.NONE && projectileId == 0 && !blast && ctx.source().getDirectEntity() instanceof Projectile projectile) {
            Integer previous = projectileEffects.get(projectile);
            if (previous != null && shooters.get(previous) == player) {
                var combined = effects.get(previous).combineContact(effect);
                if (combined != null) {
                    effects.set(previous, combined);
                    return;
                }
            }
            projectileEffects.put(projectile, effects.size());
        }
        effects.add(effect);
        shooters.add(feedback == Feedback.NONE ? null : player);
    }


    /**
     * 应用一次命中的结构冲击：先算完整分配表，再逐连接点施加冲击，记录实际解扣的战果，最后发出已应用事件。
     *
     * <p>分配与伤害结算解耦——输入是记录里定稿的<b>穿甲前原始伤害</b>
     * （{@link BFDamageContext#baseDamage()}）与命中箱冲击修正，而不是调用方收到的最终伤害，
     * 因此未击穿与跳弹的命中同样会冲击结构。耐久分支的取消不跳过它；
     * 要阻止某次命中扰动结构，取消 {@link ConnectorImpactEvent.Pre}。</p>
     *
     * <p><b>调用线程：</b>主线程（统一结算阶段）。</p>
     *
     * @param entryEvent 本次命中的入口事件
     */
    protected void applyStructuralImpact(SubPartDamageEvent.Pre entryEvent) {
        BFDamageContext ctx = entryEvent.getCtx();
        HitBox hitBox = findHitBox(ctx);
        float impact = hitBox != null ? hitBox.modifyImpact(ctx.source(), ctx.baseDamage()) : 0f;
        if (impact <= 0f) return;
        ConnectorImpactEvent.Pre event = NeoForge.EVENT_BUS.post(
                new ConnectorImpactEvent.Pre(this, ctx, hitBox, impact));
        if (event.isCanceled()) return;
        // 先算完整分配表：同一笔冲击不能在分配过程中因断开连接而重新归一化
        Map<AbstractConnector, Float> distribution = distributeDamageImpactToConnectors(
                impact, PhysicsHelperKt.toBVector3f(ctx.hitPoint()));
        ServerPlayer recipient = RewardManager.damagePlayer(ctx);
        // 逐项即时应用：减免、倍率、完整性更新与断开判定都在连接点内完成
        for (Map.Entry<AbstractConnector, Float> entry : distribution.entrySet()) {
            AbstractConnector connector = entry.getKey();
            boolean wasConnected = connector.hasPart();
            connector.applyImpact(entry.getValue());
            // 完整性降到零也可能被解扣事件否决，只看当前配对是否已经解除。
            if (recipient != null && wasConnected && !connector.hasPart()) {
                reportConnectorDetach(recipient, connector);
            }
        }
        NeoForge.EVENT_BUS.post(new ConnectorImpactEvent.Post(this, ctx, hitBox, impact, distribution));
    }

    /**
     * 上报命中造成的解扣；冲击可能分到邻件，地址取实际承受冲击的连接点。
     *
     * @param recipient 本次命中的责任玩家
     * @param connector 本次冲击解除配对的连接点
     */
    private void reportConnectorDetach(ServerPlayer recipient, AbstractConnector connector) {
        SubPart owner = connector.getSubPart();
        int index = recipient.level() == owner.level ? owner.connectorIndex(connector) : PlayerReward.NO_TARGET;
        int target = index >= 0 ? owner.getId() : PlayerReward.NO_TARGET;
        RewardManager.report(recipient, target >= 0
                ? new ConnectorDetachReward(RewardScoring.connectorDetach(), target, index)
                : new ConnectorDetachReward(RewardScoring.connectorDetach(), PlayerReward.NO_TARGET, PlayerReward.NO_TARGET));
    }

    /**
     * 把一次命中的物理冲量收进 Level 级主线程列表。
     *
     * <p>显式提供 {@code BFDamageExtensions.IMPULSE}（包括显式 0）时按该值处理，不进入伤害启发式——
     * 弹道框架自己算过动量时，任何再推导都是重复施加。未提供时按 {@link HitImpulseModel} 的
     * 伤害/耐久比规律推导：弹丸、近战与爆炸共用同一条规律，各自只换斜率，爆炸另换速度渐近线。
     * 普通碰撞（{@link MMDamageTypes#PART_COLLISION}）不施加额外冲量，由物理引擎自身的接触响应负责。
     * 入口取消与履带吸收的命中不施加冲量。</p>
     *
     * <p>冲量方向取命中速度方向，作用点取命中点，两者一起表达线冲量与角冲量。没有命中速度就没有
     * 方向可言，因此无几何命中的来源（{@code /kill}、虚空、溺水等）不产生冲量。命令在物理线程的
     * {@code PPhase.PRE} 阶段统一应用，主线程不直接操作刚体。</p>
     *
     * <p><b>调用线程：</b>主线程（统一结算阶段）。</p>
     *
     * @param event 本次命中的入口事件
     */
    private void queuePhysicsImpulse(SubPartDamageEvent.Pre event) {
        BFDamageContext ctx = event.getCtx();
        if (event.isCanceled() || event.isTrackAbsorbed()) return;
        Vector3f direction = PhysicsHelperKt.toBVector3f(ctx.hitVelocity());
        if (direction.lengthSquared() <= 1e-6f) return;
        DamageSource source = ctx.source();
        float knockBack;
        if (ctx.extensions().contains(BFDamageExtensions.IMPULSE)) {
            // 弹道框架显式提供了冲量（N·s），直接取用（可能为 0 表示明确不击退）
            knockBack = ctx.extensions().get(BFDamageExtensions.IMPULSE);
        } else if (source.is(MMDamageTypes.PART_COLLISION)) {
            // 一般碰撞伤害不需要额外冲量，物理引擎负责处理
            return;
        } else {
            // 未提供 IMPULSE：由伤害启发式推导。取穿甲与减伤之前的原始伤害，
            // 否则装甲把伤害削到零时冲量跟着消失，未击穿的重击就不会再把车体打得晃动。
            // 三档共用同一条曲线，只有斜率不同：挥砍把体重带进这一击，同一点伤害代表的动量比弹丸高一个数量级；
            // 爆炸连速度渐近线都更高。近战与弹丸只能按来源类型区分——两者的伤害值本身是重叠的。
            float impulsePerRatio = MMServerConfig.impactImpulsePerDamageRatio();
            float maxSpeed = MMServerConfig.impactMaxSpeed();
            if (source.is(DamageTypeTags.IS_EXPLOSION)) {
                impulsePerRatio = MMServerConfig.blastImpulsePerDamageRatio();
                maxSpeed = MMServerConfig.blastMaxSpeed();
            } else if (source.getDirectEntity() instanceof LivingEntity) {
                impulsePerRatio = MMServerConfig.meleeImpulsePerDamageRatio();
            }
            knockBack = HitImpulseModel.impulse(
                    ctx.baseDamage(), getMaxDurability(), body.getMass(), impulsePerRatio, maxSpeed);
            if (source.getDirectEntity() != null && source.getWeaponItem() != null) {
                knockBack *= EnchantmentHelper.modifyKnockback((ServerLevel) level, source.getWeaponItem(), source.getDirectEntity(), source, 1.0f);
            }
        }
        if (!Float.isFinite(knockBack) || knockBack <= 1e-6f) return;
        Vector3f impulse = direction.normalize().mult(knockBack);
        if (part.assembly != null) part.assembly.activatePhysics();
        ObjectManager.queueImpulse(level, new SubPartImpulse(this, impulse, PhysicsHelperKt.toBVector3f(ctx.hitPoint())));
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
     * 履带 GearJoint 与动画带速使用 R；内表面包络在此值上扣除履带厚度 t，使用 R-t。
     * 尺寸约定见 {@code docs/plan/进行中/履带系统-物理实现设计文档.md} §2.4。</p>
     *
     * @return 最大轮半径；没有轮面时为 0
     */
    public float getMaxWheelRadius() {
        float max = 0f;
        for (float radius : attr.getWheelRadius().values()) {
            if (radius > max) max = radius;
        }
        return max;
    }

    /**
     * 物理线程：本零件当前激活轮面的最大半径（m）；没有有效轮面时为 0。
     * HitBox 条件由 {@link #prePhysicsTick()} 更新；判毁本身保留碰撞，因此这里按碰撞箱激活状态筛选。
     */
    public float getMaxActiveWheelRadius() {
        if (isRemoved) return 0f;
        float max = 0f;
        for (var entry : attr.getWheelRadius().entrySet()) {
            float radius = entry.getValue();
            if (Float.isFinite(radius) && radius > max && getHitBox(entry.getKey()).isActive()) {
                max = radius;
            }
        }
        return max;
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
    private Transform findLocatorLocalTransform(String locatorName) {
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
        return new Transform(
                PhysicsHelperKt.toBVector3f(translation),
                SparkMathKt.toBQuaternion(world.getNormalizedRotation(new Quaternionf()))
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
