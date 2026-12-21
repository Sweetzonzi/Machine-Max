package io.github.sweetzonzi.machine_max.common.mech.vehicle;

import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.*;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkManager;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.google.common.graph.EndpointPair;
import com.google.common.graph.MutableNetwork;
import com.google.common.graph.NetworkBuilder;
import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.shapes.infos.ChildCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.visual.VisualEffectHelper;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import io.github.sweetzonzi.machine_max.common.mech.physics_test.PhysicsTest;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalTopology;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetType;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetTypes;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.ConnectorAlignmentHelper;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.assembly.ConnectionData;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.VehicleStructureChangeEvent;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLinkData;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractGroundControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.EngineSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TurretDriverSubsystem;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardManager;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardScoring;
import io.github.sweetzonzi.machine_max.common.score_reward.VehicleDestroyReward;
import io.github.sweetzonzi.machine_max.compat.tacz.TaczCompat;
import io.github.sweetzonzi.machine_max.compat.tacz.TaczGunKill;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.github.sweetzonzi.machine_max.network.payload.assembly.ConnectorAttachPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.ConnectorDetachPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.PartRemovePayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.TrackLinkSyncPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleMergePayload;
import jme3utilities.math.MyMath;
import kotlin.ranges.IntRange;
import lombok.Getter;
import lombok.Setter;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SyncedDataHolder;
import net.minecraft.core.SectionPos;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.*;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Getter
public class VehicleCore implements SyncedDataHolder, IPartAssembly, Target {
    private static final float COMBO_ATTACH_MAX_POS_ERROR = ConnectorAlignmentHelper.DEFAULT_MAX_POS_ERROR;
    private static final float COMBO_ATTACH_MAX_DIRECTION_ERROR = ConnectorAlignmentHelper.DEFAULT_MAX_DIRECTION_ERROR;//约1e-4°以内视为方向对齐（locator 严格对齐场景）

    //存储所有部件与连接关系
    public final MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>> partNet =
            NetworkBuilder.undirected().allowsParallelEdges(true).allowsSelfLoops(true).build();
    //存储所有部件
    public final ConcurrentMap<UUID, RegularPart> partMap = new java.util.concurrent.ConcurrentHashMap<>();
    /** 履带列表。履带是载具级关系 + 状态对象，没有独立刚体；列表项本身即身份。 */
    public final CopyOnWriteArrayList<TrackLink> trackLinks = new CopyOnWriteArrayList<>();
    /**
     * 本物理步累加中的气动合力（世界坐标，N）。物理线程独占：子零件在
     * {@code SubPart.prePhysicsTick()} 里累加，下一步开头换进 {@link #aeroForceLastStep}。
     */
    private final Vector3f aeroForceStep = new Vector3f();
    /**
     * 上一个物理步的气动合力合计（世界坐标，N）。物理线程独占，只服务行车记录仪。
     * 取到的是内部复用向量，只读、不要留存。
     */
    private final Vector3f aeroForceLastStep = new Vector3f();
    /** 本物理步累加中的履带张力大小合计（N，各条履带相加）；物理线程独占。 */
    private float trackTensionStep;
    /** 上一个物理步的履带张力大小合计（N）；物理线程独占，只服务行车记录仪。 */
    private float trackTensionLastStep;
    public String name = "Vehicle";//载具名称
    public final Level level;//载具所在世界
    @Setter
    public UUID uuid;//载具UUID
    @Setter
    private ChunkPos oldChunkPos = new ChunkPos(0, 0);
    public int tickCount = 0;
    /** 物理线程发布的挂入结果；总表和活跃资格另由 ObjectManager 维护。 */
    private volatile boolean physicsAttached;
    //属性
    private static final EntityDataAccessor<Float> DATA_HP_ID = SynchedEntityData.defineId(VehicleCore.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> DATA_DESTROYED_ID = SynchedEntityData.defineId(VehicleCore.class, EntityDataSerializers.BOOLEAN);
    private final SynchedEntityData synchedData;
    private final AssemblySync.PoseBaseline syncPoses = new AssemblySync.PoseBaseline();
    private float maxHp = 20f;//耐久度上限（本地重算，不走网络同步）
    private boolean destroyedHandled = false;
    private Vec3 position = Vec3.ZERO;//位置
    /** 客户端摘下期间的视野判定中心。与物理真值和呈现位姿分开。 */
    @Setter @Nullable private Vec3 roiCenter;
    private double roiRadius;
    private Vec3 velocity = Vec3.ZERO;//速度
    private Vec3 oldPosition = Vec3.ZERO;//上一帧位置
    private Vec3 oldVelocity = Vec3.ZERO;//上一帧速度
    @Nullable
    private volatile MMVehicleEntity actorEntity;
    public float totalMass = 0;//总质量
    public int statusSyncCountDown = 5;//状态同步倒计时
    public boolean inLoadedChunk = false;//是否睡眠
    public boolean loadFromSavedData = false;//是否已加载
    public boolean loaded = false;//是否已加载完毕
    public boolean isRemoved = false;//是否已被移除
    /**
     * 分裂残件：本载具由一次载具分裂产生，或由残件再次分裂产生。
     * <p>残件不是整车，耐久被打到零时只结算命中与部件战果，不记整车摧毁战果——否则
     * 一台车被打散成九个连通分量后，逐个打掉每个分量都会各发一份整车摧毁。只有分裂时
     * 保留原载具身份的连通分量仍是整车；残件身份随 {@code VehicleData} 持久化，收纳或
     * 抄录蓝图得到的副本重新放置时按整车处理。</p>
     */
    private boolean splitFragment;
    /** 物理刚体是否已被冻结（测试用例专用） */
    private volatile boolean physicsFrozen = false;
    /** 当前已保活的区块集合（服务端），用于对比并释放不再占用的区块（null = 尚未保活） */
    @Nullable
    private Set<ChunkPos> heldChunkPositions = null;
    /**
     * 服务端：召唤/加载后等待下方物理地形构建完成期间，以平动/转动系数归零把刚体原地钉住不坠落
     * （true = 等待中）。
     * <p>不使用运动学模式：关节一旦进入物理空间，把两端刚体切成运动学即构成 Bullet 不支持的
     * 「两运动学体间关节」，见 {@link #freezePhysicsForTerrainWait()}。
     */
    private volatile boolean waitingForTerrain = false;
    /** 等待物理地形期间累计的 tick 数，超时强制解除钉住，防止地形异常导致永久悬停 */
    private int terrainWaitTicks = 0;
    /** 等待物理地形的最长 tick 数（100 tick = 5 秒），超时后强制解除钉住 */
    private static final int TERRAIN_WAIT_TIMEOUT_TICKS = 100;
    //控制
    public SubsystemController subSystemController;
    private final AtomicInteger skillCount = new AtomicInteger();
    public ControlMode mode = ControlMode.GROUND;//控制模式

    public enum ControlMode {GROUND, PLANE, SHIP, MECH}

    //渲染
    public float cameraDistance = 4f;//相机距离
    /** 客户端结构变更时，新零件的呈现位姿与整车形心可能尚未同步。 */
    private boolean cameraDistancePending;

    /** 获取当前绑定的载具实体代理。 */
    @Nullable
    public MMVehicleEntity getActorEntity() {
        return actorEntity;
    }

    /** 按子系统注册顺序取第一台仍归属本车、且有有效操作者的车控。 */
    @Nullable
    public LivingEntity getDrivingController() {
        for (AbstractSubsystem subsystem : subSystemController.getAllSubsystems()) {
            if (subsystem instanceof AbstractGroundControllerSubsystem ground
                    && ground.getSubPart().part.assembly == this) {
                LivingEntity controller = ground.getController();
                if (controller != null) return controller;
            }
        }
        return null;
    }

    /** 客户端将服务端跟踪到的实体代理绑定到载具核心。 */
    public boolean bindActorEntity(MMVehicleEntity actor) {
        if (actor == null || isRemoved || !uuid.equals(actor.getVehicleUuid())) return false;
        MMVehicleEntity current = actorEntity;
        if (current != null && current != actor && !current.isRemoved()) return false;
        actorEntity = actor;
        return true;
    }

    /** 仅清除当前代理的绑定，避免迟到的旧代理移除新代理引用。 */
    public void clearActorEntity(MMVehicleEntity actor) {
        if (actorEntity == actor) actorEntity = null;
    }

    /** 服务端主线程维护代理生命周期；插入失败时由下一次 Level tick 重试。 */
    public void maintainActorEntity() {
        if (level.isClientSide()) return;
        if (isRemoved || !ObjectManager.isVehicleRegistered(this)) {
            removeActorEntity();
            return;
        }
        MMVehicleEntity current = actorEntity;
        if (current != null && !current.isRemoved()) {
            current.syncFromVehicle();
            return;
        }

        MMVehicleEntity replacement = new MMVehicleEntity(level, this);
        if (level.addFreshEntity(replacement)) {
            actorEntity = replacement;
        } else {
            replacement.discard();
        }
    }

    /** 移除当前代理并清空核心引用；重复调用不会产生副作用。 */
    public void removeActorEntity() {
        MMVehicleEntity current = actorEntity;
        actorEntity = null;
        if (current != null && !current.isRemoved()) current.discard();
    }

    /** 合并当前物理快照中的全部子零件包围盒；地图标记位置仍取载具核心形心。 */
    @Nullable
    public AABB getActorBounds() {
        AABB result = null;
        for (RegularPart part : partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                AABB subPartBounds = subPart.getPhysicsBoundingBox();
                if (subPartBounds == null) continue;
                result = result == null ? subPartBounds : new AABB(
                        Math.min(result.minX, subPartBounds.minX),
                        Math.min(result.minY, subPartBounds.minY),
                        Math.min(result.minZ, subPartBounds.minZ),
                        Math.max(result.maxX, subPartBounds.maxX),
                        Math.max(result.maxY, subPartBounds.maxY),
                        Math.max(result.maxZ, subPartBounds.maxZ));
            }
        }
        return result;
    }

    public VehicleCore(Level level, RegularPart rootPart) {
        this.level = level;
        this.subSystemController = new SubsystemController(this);
        this.synchedData = this.createSynchedData();
        this.uuid = rootPart.uuid;
        this.position = this.oldPosition = rootPart.rootSubPart.getPresentationPosition();
        ObjectManager.initVehicle(this);
        this.addPart(rootPart);
        subSystemController.initAllSubsystems();//子系统初始化
        recalculateMaxHp(HpRecalcMode.INIT_TO_MAX);
    }

    /**
     * 从普通部件存档批量恢复载具，先预检引用，再分配实例。
     *
     * <p>预检全部部件的定义、变体、数据类型与 UUID，并核对连接引用能在存档集合及静态定义中找到目标。
     * 部件映射以 DTO 内的 UUID 建立，拒绝重复身份；输入映射的字符串键不用于连接寻址。</p>
     * <p>预检通过后注册待加入载具，按模式恢复部件，再建立连接、履带、HP 与子系统。
     * 构造阶段捕获到异常时释放已创建的履带和未入世部件，并撤销待加入注册，跳过正常拆离掉落。</p>
     *
     * @param level 恢复目标世界
     * @param savedData 已准备好位置基准的载具存档，本构造器不负责坐标归一化
     * @param restoreMode 部件状态恢复策略；收纳物品用完整模式，蓝图用骨架模式
     * @throws IllegalArgumentException 存档型号、身份或连接引用预检失败时抛出
     */
    public VehicleCore(Level level, VehicleData savedData, PartRestoreMode restoreMode) {
        this.level = level;
        this.subSystemController = new SubsystemController(this);
        this.synchedData = this.createSynchedData();
        this.uuid = savedData.uuid;
        this.splitFragment = savedData.isSplitFragment();
        // 血量以比例持久化：待部件重建并重算上限后再换算为绝对值
        final float savedHpRatio = Math.clamp(savedData.hpRatio, 0f, 1f);
        this.position = savedData.pos;
        this.oldPosition = savedData.pos;
        this.name = savedData.name;
        Map<UUID, RegularPartData> pending = new HashMap<>();
        for (RegularPartData data : savedData.parts.values()) {
            if (!(PartFactory.validateRestore(data, level.isClientSide()) instanceof RegularPartType)) {
                throw new IllegalArgumentException("Invalid regular part in vehicle: " + data.registryKey);
            }
            if (pending.putIfAbsent(UUID.fromString(data.uuid), data) != null) throw new IllegalArgumentException("Duplicate part UUID: " + data.uuid);
        }
        for (ConnectionData connection : savedData.connections) {
            validateSavedConnector(level, pending, connection.partUuidA, connection.subPartNameA, connection.advConnectorName);
            validateSavedConnector(level, pending, connection.partUuidS, connection.subPartNameS, connection.simpleConnectorName);
        }
        ObjectManager.initVehicle(this);
        try {
            //重建部件
            for (RegularPartData partData : savedData.parts.values()) {
                this.addPart(PartFactory.restoreRegular(partData, level, restoreMode));
            }
            //重建连接关系
            for (ConnectionData connectionData : savedData.connections) {
                RegularPart partA = partMap.get(connectionData.partUuidA);
                RegularPart partB = partMap.get(connectionData.partUuidS);
                if (partA != null && partB != null) {
                    AbstractConnector advConnector = partA.subParts.get(connectionData.subPartNameA).getConnector(connectionData.getAdvConnectorName());
                    AbstractConnector simpleConnector = partB.subParts.get(connectionData.subPartNameS).getConnector(connectionData.getSimpleConnectorName());
                    if (advConnector != null && simpleConnector != null) {
                        advConnector.setActualTransform(connectionData.posRotA.toTransform());
                        simpleConnector.setActualTransform(connectionData.posRotS.toTransform());
                        this.attachConnector(advConnector, simpleConnector, null);
                    } else MachineMax.LOGGER.error("Connector {} not found in vehicle {}.", connectionData, this.name);
                } else throw new IllegalArgumentException("未在载具中找到连接数据所需的部件");
            }
            //履带在部件与连接关系之后重建；GearJoint 等到 onAddToLevel（刚体入世）再建
            for (TrackLinkData savedLink : savedData.trackLinks) {
                // 蓝图只带「零件与履带的组装关系」，不含内容物数据与组装进度：一律按方案重建，
                // 放出来是 0/N，由焊枪扣 N 节建成；装配体物品（FULL_STATE）按保存的材料状态原样恢复
                TrackLinkData linkData = restoreMode == PartRestoreMode.STRUCTURE_ONLY
                        ? savedLink.asPlan() : savedLink;
                // 存档加载：型号缺失即丢弃该条履带，不回退默认型号
                TrackLink link = TrackLink.fromData(this, linkData, false);
                if (link != null) trackLinks.add(link);
            }
            recalculateMaxHp(HpRecalcMode.INIT_TO_MAX);//先按新上限填满，再按保存的比例恢复
            this.setHp(getMaxHp() * savedHpRatio);
            recalculateCameraDistance();
            subSystemController.initAllSubsystems();
        } catch (Exception e) {
            trackLinks.forEach(TrackLink::dispose);
            subSystemController.discardUninitialized();
            for (RegularPart part : partMap.values()) {
                part.assembly = null;
                part.discardUnattached();
            }
            partMap.clear();
            ObjectManager.clientVehiclesToAdd.remove(uuid, this);
            ObjectManager.serverVehiclesToAdd.remove(uuid, this);
            throw e;
        }
    }

    /**
     * 不分配实例地校验一端连接引用。
     * <p>按存档内部 UUID 查部件，再核对保存的子零件集合和当前变体定义中的连接点名称；
     * 只校验路径存在，实际连接器配对与几何关系由后续连接流程检查。</p>
     */
    private static void validateSavedConnector(Level level, Map<UUID, RegularPartData> parts,
                                               UUID uuid, String child, String connector) {
        RegularPartData data = parts.get(uuid);
        if (data == null || !data.subParts.containsKey(child)) throw new IllegalArgumentException("Missing connected part: " + uuid + "/" + child);
        var attr = PartFactory.resolve(level.isClientSide(), data.registryKey).getVariant(data.variant).subParts.get(child);
        if (attr == null || (!attr.connectors.containsKey(connector)
                && data.subParts.get(child).customConnectors.stream().noneMatch(hole -> hole.name().equals(connector)))) {
            throw new IllegalArgumentException("Missing connected connector: " + uuid + "/" + child + "/" + connector);
        }
    }

    /**
     * 载具拓扑仅接受普通部件定义，其他种类在实例分配或拓扑变更前拒绝。
     */
    @Override public boolean acceptsPartType(AbstractPartType type) { return type instanceof RegularPartType; }
    /**
     * 按实例 UUID 查询载具当前持有的普通部件；未命中返回 null。
     */
    @Override public RegularPart findPart(UUID id) { return partMap.get(id); }

    /** IPartAssembly 接口要求的 getSubsystemController()，Lombok @Getter 生成的是 getSubSystemController()（大写S），需要显式声明 */
    @Override
    public SubsystemController getSubsystemController() {
        return this.subSystemController;
    }

    /**
     * <p>载具因拓扑结构发生变化而分裂为多个部分时使用的构造方法</p>
     * <p>Method used to create a new vehicle when the topology of the vehicle changes and splits into multiple parts</p>
     *
     * @param uuid       新载具的UUID UUID of the new Vehicle
     * @param partNet    新载具的拓扑结构 Structure of the new Vehicle
     * @param oldVehicle 被分裂的载具 The vehicle that was split
     */
    public VehicleCore(Level level, UUID uuid, MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>> partNet, VehicleCore oldVehicle) {
        this.level = level;
        this.subSystemController = new SubsystemController(this);
        this.synchedData = this.createSynchedData();
        this.uuid = uuid;
        // 分裂产生的新载具一律是残件；保留原身份的连通分量不经过本构造器，仍是整车。
        this.splitFragment = true;
        this.name = oldVehicle.name;
        this.position = oldVehicle.position;
        this.roiCenter = oldVehicle.roiCenter;
        this.synchedData.set(DATA_HP_ID, 0f);
        for (RegularPart part : partNet.nodes()) {
            Set<AbstractSubsystem> subsystems = part.getAllSubsystems();
            oldVehicle.subSystemController.removeSubsystems(subsystems, true);
            oldVehicle.partMap.remove(part.uuid);
            oldVehicle.partNet.removeNode(part);
            this.partMap.put(part.uuid, part);
            this.partNet.addNode(part);
            part.assembly = this;
            this.subSystemController.addSubsystems(subsystems);
        }
        for (Pair<AbstractConnector, SimpleConnector> edge : partNet.edges()) {
            EndpointPair<RegularPart> connectedParts = partNet.incidentNodes(edge);
            this.partNet.addEdge(connectedParts, edge);
        }
        this.updateTotalMass();
        this.onStructureChanged(VehicleStructureChangeEvent.Reason.SPLIT);
    }

    /**
     * 拓扑变化后的统一收尾：质量、HP 上限、相机距离、子系统握手与结构事件。
     *
     * <p>这四件事总是成组出现且顺序敏感——{@code setHp} 用当前 {@code maxHp} 夹紧，
     * 而 {@code maxHp} 只由 {@code recalculateMaxHp} 更新，所以合并路径必须先在写 HP 之前
     * 重算上限。把它们收进一个方法，调用点只需声明“发生了什么”。</p>
     *
     * @param reason 触发场景，决定 HP 上限的重算方式，也随事件发给订阅方
     */
    public void onStructureChanged(VehicleStructureChangeEvent.Reason reason) {
        onStructureChanged(reason, modeFor(reason));
    }

    /**
     * 同 {@link #onStructureChanged(VehicleStructureChangeEvent.Reason)}，但由调用方指定
     * HP 上限的重算方式：分裂时上限已由 {@code distributeSplitHp} 与分裂出的新载具负责，
     * 这里既不能增长也不能夹紧。
     */
    private void onStructureChanged(VehicleStructureChangeEvent.Reason reason, HpRecalcMode mode) {
        roiRadius = 0;
        updateTotalMass();
        recalculateMaxHp(mode);
        if (level.isClientSide()) cameraDistancePending = true;
        else recalculateCameraDistance();
        clearSignalStorage();
        rebuildSignalTargets();
        subSystemController.onVehicleStructureChanged();
        if (isPhysicsAttached()) {
            // 双端都发：只挂服务端会让专用服务器上的客户端永远收不到，单机同 JVM 又看起来正常
            NeoForge.EVENT_BUS.post(new VehicleStructureChangeEvent(this, reason));
        }
    }

    /**
     * 主线程：清空受影响装配体的信号存储，包括子系统与 Part 的普通输入频道、部件级键值存储、
     * 总线临时存储、端口与交互区缓冲，以及已发布的最近反馈。<br>
     * 清空先于首跳表重建与发现，新绑定面对的是空槽；后续业务 tick、物理采样与主线程反馈重新填充。
     */
    public void clearSignalStorage() {
        SignalTopology.clearSignalStorage(partMap.values(), subSystemController);
    }

    /**
     * 主线程：按当前归属与配对连接重建全部首跳表，覆盖子系统、信号端口与交互区。
     * <p>
     * 合并、分裂与拆件之后，旧表可能仍指向已离开的装配体或已删除的频道；先在局部解析并整体替换，
     * 再进入子系统发现，读者因此不会看到半张表。首跳表只在本端主线程构建与读取。
     * <p>
     * 调用点有两处：{@link #onStructureChanged} 覆盖运行期的合并、分裂与拆件；{@link #onAddToLevel}
     * 覆盖"载具构造完成后的第一次"。后者不能省——模板与存档载具的接线发生在构造期，而那时载具尚未入世，
     * {@code attachConnectorInSameVehicle} 会跳过 {@code onStructureChanged}（它同时负责发事件与发包），
     * 于是跨零件的交互区停在一个接线尚未完成的快照上。
     */
    public void rebuildSignalTargets() {
        SignalTopology.rebuildSignalTargets(partMap.values());
    }

    private static HpRecalcMode modeFor(VehicleStructureChangeEvent.Reason reason) {
        return switch (reason) {
            case ADD -> HpRecalcMode.GROW_WITH_MAX_DELTA;
            case SPLIT -> HpRecalcMode.NONE;
            default -> HpRecalcMode.CLAMP_ONLY;
        };
    }

    private enum HpRecalcMode {
        INIT_TO_MAX,
        GROW_WITH_MAX_DELTA,
        CLAMP_ONLY,
        /** 只重算上限，不动当前 HP */
        NONE
    }

    private SynchedEntityData createSynchedData() {
        SynchedEntityData.Builder builder = new SynchedEntityData.Builder(this);
        builder.define(DATA_HP_ID, 20.0f);
        builder.define(DATA_DESTROYED_ID, false);
        return builder.build();
    }

    public SynchedEntityData getSyncedData() {
        return this.synchedData;
    }

    @Override
    public void onSyncedDataUpdated(@NotNull List<SynchedEntityData.DataValue<?>> updatedData) {
    }

    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> key) {
        if (!level.isClientSide()) return;
        if (key.equals(DATA_DESTROYED_ID) && isDestroyed()) {
            markDestroyed();
        }
    }

    public float getHp() {
        return this.synchedData.get(DATA_HP_ID);
    }

    public void setHp(float hp) {
        this.synchedData.set(DATA_HP_ID, Math.clamp(hp, 0f, this.maxHp));
    }

    public boolean repair(float amount) {
        float oldHp = getHp();
        setHp(oldHp + amount);
        return oldHp != getHp();
    }

    public boolean isDestroyed() {
        return this.synchedData.get(DATA_DESTROYED_ID);
    }

    private float calculateMaxHpFromParts() {
        float result = 0f;
        for (RegularPart part : partMap.values()) {
            result += Math.max(0f, part.getVehicleDurabilityContribution());
        }
        if (result <= 0 && !partMap.isEmpty()) { // 回退取第一个部件的最大耐久度
            result += partMap.values().stream().toList().getFirst().getSharedMaxDurability();
        }
        return Math.max(0f, result);
    }

    private void recalculateMaxHp(HpRecalcMode mode) {
        float oldMaxHp = this.maxHp;
        float newMaxHp = calculateMaxHpFromParts();
        this.maxHp = newMaxHp;
        if (isDestroyed()) {
            setHp(0f);
            return;
        }
        switch (mode) {
            case INIT_TO_MAX -> setHp(newMaxHp);
            case GROW_WITH_MAX_DELTA -> setHp(getHp() + Math.max(0f, newMaxHp - oldMaxHp));
            case CLAMP_ONLY -> setHp(getHp());
            case NONE -> {
                // 只更新上限；当前 HP 由分裂分配或既有状态决定
            }
        }
    }

    public void applyVehicleDamage(float damage) {
        if (level.isClientSide() || damage <= 0 || isRemoved || isDestroyed()) return;
        setHp(getHp() - damage);
    }

    public void refreshMaxHp() {
        recalculateMaxHp(HpRecalcMode.CLAMP_ONLY);
    }

    private void markDestroyed() {
        this.synchedData.set(DATA_DESTROYED_ID, true);
        setHp(0f);
        for (RegularPart part : partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                if (!subPart.isDestroyed()) {
                    subPart.setDestroyed();
                }
            }
            // 同一 tick 内启动部件级倒计时，使首个同步包就带上剩余时间；已有倒计时的部件不受影响
            part.startDestroyCountdown();
        }
    }

    private void distributeSplitHp(float sourceHp, List<VehicleCore> splitVehicles) {
        List<VehicleCore> allVehicles = new ArrayList<>(1 + splitVehicles.size());
        allVehicles.add(this);
        allVehicles.addAll(splitVehicles);

        for (VehicleCore vehicle : allVehicles) {
            vehicle.recalculateMaxHp(HpRecalcMode.CLAMP_ONLY);
        }

        float totalMaxHp = 0f;
        for (VehicleCore vehicle : allVehicles) {
            totalMaxHp += vehicle.getMaxHp();
        }
        float availableHp = Math.max(sourceHp, 0f);
        if (totalMaxHp <= 1e-6f) {
            for (VehicleCore vehicle : allVehicles) vehicle.setHp(0f);
            return;
        }

        float assignedHp = 0f;
        for (int i = 0; i < allVehicles.size(); i++) {
            VehicleCore vehicle = allVehicles.get(i);
            float shareHp = (i == allVehicles.size() - 1)
                    ? (availableHp - assignedHp)
                    : (availableHp * vehicle.getMaxHp() / totalMaxHp);
            vehicle.setHp(shareHp);
            assignedHp += vehicle.getHp();
        }
    }

    /**
     * 主线程tick，默认tps=20
     */
    public void preTick() {
//        if (tickCount == 100)
//            recalculateCameraDistance();

        // 仅在服务端维护载具占用区块的保活注册（客户端刚体为运动学模式，无需保活）
        if (!level.isClientSide() && !isRemoved) {
            updateVehicleTerrainHold();
            // 等待地形就绪期间：每 tick 复查，就绪后解除刚体钉住恢复受力；
            // 超时兜底：长时间未就绪（地形构建异常）强制解除，避免载具永久悬停
            if (waitingForTerrain) {
                terrainWaitTicks++;
                if (isVehicleTerrainReady() || terrainWaitTicks > TERRAIN_WAIT_TIMEOUT_TICKS) {
                    if (terrainWaitTicks > TERRAIN_WAIT_TIMEOUT_TICKS) {
                        MachineMax.LOGGER.warn("载具 {} 等待物理地形超时（{} tick），强制解除刚体钉住", uuid, terrainWaitTicks);
                    }
                    waitingForTerrain = false;
                    unfreezePhysicsForTerrainWait();
                }
            }
        }

        //保持激活与控制量更新
        Vec3 newPos = new Vec3(0, 0, 0);
        Vec3 newVel = new Vec3(0, 0, 0);
        int count = 0;
        for (RegularPart part : partMap.values()) {
            // 摧毁状态只有服务端有权威：客户端通过子零件同步标志推导，移除统一由 PartRemovePayload 驱动
            if (!level.isClientSide()) {
                part.tickDestroyState();
                if (part.isDestroyed() && part.getDestroyTime() <= 0) {
                    removePart(part);
                    continue;
                }
            }
            // 取呈现位姿：形心喂给相机支点（第三人称绕心）、目标点与剔除，三者在客户端都要与模型
            // 同一条时间轴，否则车体看起来会在屏幕上跳（模型平滑、支点还在按包跳动）。
            // 服务端没有呈现缓冲，getPresentationPosition() 逐位等于 getPosition()。
            Vec3 partPos = part.rootSubPart.getPresentationPosition();
            Vec3 partVel = SparkMathKt.toVec3(part.rootSubPart.getLinearVelocity());
            newPos = newPos.add(partPos);//计算载具形心位置
            newVel = newVel.add(partVel);//计算载具形心速度
            count++;
            if (inLoadedChunk && !isRemoved) part.onTick();
        }
        if (count > 0) {
            this.oldPosition = this.position;
            this.oldVelocity = this.velocity;
            this.position = newPos.scale((double) 1 / count);//更新载具形心位置
            if (cameraDistancePending && inLoadedChunk && !isRemoved) {
                cameraDistancePending = false;
                recalculateCameraDistance();
            }
            this.velocity = newVel.scale((double) 1 / count);//更新载具形心速度
        }
        if (partMap.values().isEmpty() || this.position.y < -1024) {
            ObjectManager.removeVehicle(this);//移除掉出世界的载具
            return;
        }
        if (inLoadedChunk && !isRemoved) {
            if (!loaded) {
                loaded = true;
            }
            subSystemController.tick();
            subSystemController.postTick();
            // 收尾之后再采样一轮脏字段：onPostTick 里写入的同步值也属于本轮，不能等下一个 tick
            subSystemController.flushSync(getAssemblyId());
        } else if (this.velocity.length() < 30) {
//            deactivate();//休眠
        }
        if (!isDestroyed() && getHp() <= 0f) {
            markDestroyed();
        }
        if (!level.isClientSide()) {
            for (TrackLink link : new ArrayList<>(trackLinks)) link.serverTick();
        } else {
            for (TrackLink link : new ArrayList<>(trackLinks)) link.clientTick();
        }
        tickCount++;
    }

    public void prePhysicsTick() {
        // 诊断合计发布已完成的上一物理步：控制器在本步开头采样时读取上一物理步的完整合计，
        // 不含采样点之后才施加的气动与张力
        aeroForceLastStep.set(aeroForceStep);
        aeroForceStep.set(0f, 0f, 0f);
        trackTensionLastStep = trackTensionStep;
        trackTensionStep = 0f;
        subSystemController.prePhysicsTick();
        // 动画物理刻与主线程 tick 必须同门控：否则物理线程持续写入共享 pose 而主线程不发布，导致渲染冻结
        if (inLoadedChunk && !isRemoved) {
            for (RegularPart part : partMap.values()) {
                part.onPrePhysicsTick();
            }
            subSystemController.postAnimationPhysicsTick();
            if (!level.isClientSide()) {
                for (TrackLink link : trackLinks) {
                    link.applyTension();
                    link.applyWaterForces();
                }
            }
        }
    }

    public void postPhysicsTick() {
        if (!level.isClientSide && statusSyncCountDown > 0) statusSyncCountDown--;
        subSystemController.postPhysicsTick();
        for (RegularPart part : partMap.values()) {
            part.onPostPhysicsTick();
        }
    }

    /**
     * 物理线程：子零件把本步受到的气动力累加进本步合计。
     *
     * <p>只服务行车记录仪——用它的分量变化区分"推力在抖"和"阻力在抖"。不参与物理计算，
     * 也不被任何物理量读回。读取上一步的完整合计用 {@link #getAeroForceLastStep()}，
     * 本步正在累加的这份在采样点还没累完。</p>
     *
     * @param x 世界坐标 x 分量（N）
     * @param y 世界坐标 y 分量（N）
     * @param z 世界坐标 z 分量（N）
     */
    public void accumulateAeroForce(float x, float y, float z) {
        aeroForceStep.addLocal(x, y, z);
    }

    /**
     * 物理线程：履带把本步施加的张力累加进本步合计。
     *
     * <p>取大小而不是分量：张力沿包络抓轮，方向绕一圈各不相同，分量合计会互相抵消；
     * 大小合计随带内张力水平单调变化，正好用来判断带是不是在周期性松紧。</p>
     *
     * @param forceMagnitude 一对相邻成员之间的张力大小（N）
     */
    public void accumulateTrackTension(float forceMagnitude) {
        trackTensionStep += forceMagnitude;
    }

    /**
     * 激活载具所有零件的运动体
     */
    public void activate() {
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            for (RegularPart part : partMap.values()) part.subParts.values().forEach(subPart -> subPart.body.activate());
            return null;
        });
    }

    /**供测试用例调用的冻结方法*/
    public void freezeAllPhysics(PhysicsTest testInstance) {
        if (testInstance != null) {
            if (physicsFrozen) return;
            physicsFrozen = true;
            SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
                for (RegularPart part : partMap.values()) {
                    for (SubPart subPart : part.subParts.values()) {
                        var body = subPart.body;
                        if (!body.isInWorld()) continue;
                        testInstance.storeBody(body); //去除力之前记录
                    }
                }
                return null;
            });
        }
    }

    /**供测试用例调用的解冻方法*/
    public void unfreezeAllPhysics(PhysicsTest testInstance) {
        if (testInstance != null) {
            physicsFrozen = false;
            SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
                for (RegularPart part : partMap.values()) {
                    for (SubPart subPart : part.subParts.values()) {
                        var body = subPart.body;
                        if (!body.isInWorld()) continue;
                        testInstance.resetBody(body);
                    }
                }
                return null;
            });
        }
    }

    /**
     * 服务端：等待下方物理地形构建期间，把整车刚体原地钉住，不受重力也不被关节内力推动。
     * <p>做法是平动/转动系数归零并清空速度与受力，<b>不改动运动学模式</b>：关节创建后即在物理空间中，
     * 此时把两端刚体切成运动学就构成 Bullet 不支持的「两运动学体间关节」，在多线程求解构建下会崩掉物理线程。
     * <p><b>调用线程：</b>物理线程（任务提交，由物理线程执行）。
     */
    private void freezePhysicsForTerrainWaitNow() {
            Vector3f zero = new Vector3f(0f, 0f, 0f);
            for (RegularPart part : partMap.values()) {
                for (SubPart subPart : part.subParts.values()) {
                    PhysicsRigidBody body = subPart.body;
                    if (!body.isInWorld()) continue;
                    body.clearForces();
                    body.setLinearVelocity(zero);
                    body.setAngularVelocity(zero);
                    body.setLinearFactor(zero);
                    body.setAngularFactor(zero);
                }
            }
    }

    /**
     * 服务端：解除 {@link #freezePhysicsForTerrainWait()} 的钉住，恢复刚体受力。
     * <p>恢复系数后立即清空速度，避免解除瞬间带着累积速度弹出，并激活刚体使其参与本 tick 求解。
     * <p><b>调用线程：</b>物理线程（任务提交，由物理线程执行）。
     */
    private void unfreezePhysicsForTerrainWait() {
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            Vector3f unit = new Vector3f(1f, 1f, 1f);
            Vector3f zero = new Vector3f(0f, 0f, 0f);
            for (RegularPart part : partMap.values()) {
                for (SubPart subPart : part.subParts.values()) {
                    PhysicsRigidBody body = subPart.body;
                    if (!body.isInWorld()) continue;
                    body.clearForces();
                    body.setLinearFactor(unit);
                    body.setAngularFactor(unit);
                    body.setLinearVelocity(zero);
                    body.setAngularVelocity(zero);
                    body.activate();
                }
            }
            return null;
        });
    }

    /**
     * 更新载具占用区块的保活注册（仅服务端调用）。
     * <p>
     * 计算当前 AABB 覆盖的区块与 section Y 范围，通过 PhysicsChunkManager
     * 将承载区块强制保持加载并激活（MC ticket），载具在哪地形就在哪，
     * 不会因玩家离开导致区块卸载而失去支撑。
     * 每 tick 调用会刷新 MC ticket 寿命；载具移动时自动释放不再占用的区块。
     */
    private void updateVehicleTerrainHold() {
        AABB aabb = getAABB(true);
        // 无有效包围盒（如无部件）时释放全部保活并返回
        if (aabb.getXsize() <= 0 || aabb.getYsize() <= 0 || aabb.getZsize() <= 0) {
            releaseVehicleHeldChunks();
            return;
        }
        int xMin = SectionPos.blockToSectionCoord((int) Math.floor(aabb.minX));
        int xMax = SectionPos.blockToSectionCoord((int) Math.floor(aabb.maxX));
        int zMin = SectionPos.blockToSectionCoord((int) Math.floor(aabb.minZ));
        int zMax = SectionPos.blockToSectionCoord((int) Math.floor(aabb.maxZ));
        // 相比 AABB 向下多保活一个 section，确保支撑载具的地面刚体也被激活，
        // 与 isVehicleTerrainReady() 的检查范围保持一致，避免检查范围覆盖了未被激活的 section 导致永久等待
        int yMinSec = SectionPos.blockToSectionCoord((int) Math.floor(aabb.minY)) - 1;
        int yMaxSec = SectionPos.blockToSectionCoord((int) Math.floor(aabb.maxY));

        Set<ChunkPos> newChunkPosSet = new HashSet<>();
        for (int x = xMin; x <= xMax; x++) {
            for (int z = zMin; z <= zMax; z++) {
                newChunkPosSet.add(new ChunkPos(x, z));
            }
        }

        // 释放不再被载具占用的区块
        if (heldChunkPositions != null) {
            for (ChunkPos cp : heldChunkPositions) {
                if (!newChunkPosSet.contains(cp)) {
                    SparkLevel.getPhysicsLevel(level).getTerrainManager().releaseVehicleHeldChunkTerrain(uuid, cp);
                }
            }
        }

        // 保活当前占用的区块（每 tick 调用即刷新 ticket 寿命）
        PhysicsChunkManager mgr = SparkLevel.getPhysicsLevel(level).getTerrainManager();
        for (ChunkPos chunkPos : newChunkPosSet) {
            mgr.holdVehicleChunkTerrain(uuid, chunkPos, yMinSec, yMaxSec);
        }
        this.heldChunkPositions = newChunkPosSet;
    }

    /**
     * 检查载具 AABB 覆盖的物理地形是否已全部就绪（已加载 + 已构建 + 已激活）。
     * 服务端召唤/加载载具后用于决定刚体能否恢复动态，避免地形未就绪时坠落穿透。
     * 检查范围与保活范围一致（含 AABB 下方一个 section 的支撑地面）。
     */
    private boolean isVehicleTerrainReady() {
        AABB aabb = getAABB(true);
        if (aabb.getXsize() <= 0 || aabb.getYsize() <= 0 || aabb.getZsize() <= 0) {
            return false;
        }
        int xMin = SectionPos.blockToSectionCoord((int) Math.floor(aabb.minX));
        int xMax = SectionPos.blockToSectionCoord((int) Math.floor(aabb.maxX));
        int zMin = SectionPos.blockToSectionCoord((int) Math.floor(aabb.minZ));
        int zMax = SectionPos.blockToSectionCoord((int) Math.floor(aabb.maxZ));
        int yMinSec = SectionPos.blockToSectionCoord((int) Math.floor(aabb.minY)) - 1;
        int yMaxSec = SectionPos.blockToSectionCoord((int) Math.floor(aabb.maxY));
        PhysicsChunkManager mgr = SparkLevel.getPhysicsLevel(level).getTerrainManager();
        for (int x = xMin; x <= xMax; x++) {
            for (int z = zMin; z <= zMax; z++) {
                if (!mgr.isTerrainReady(new ChunkPos(x, z), new IntRange(yMinSec, yMaxSec))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 在主线程释放本载具占用的全部区块保活，不影响同区块的其他持有者。
     */
    public void releaseVehicleHeldChunks() {
        if (heldChunkPositions == null) return;
        if (SparkLevel.isSparkLevel(level)) {
            PhysicsChunkManager mgr = SparkLevel.getPhysicsLevel(level).getTerrainManager();
            for (ChunkPos cp : heldChunkPositions) {
                mgr.releaseVehicleHeldChunkTerrain(uuid, cp);
            }
        }
        this.heldChunkPositions = null;
    }

    public void updateTotalMass() {
        this.totalMass = 0;
        for (RegularPart part : partMap.values()) {
            this.totalMass += part.totalMass;
        }
    }

    /**
     * 将部件添加到载具中
     * 已有载具应使用{@link VehicleCore#attachConnector}方法添加部件并连接部件接口
     *
     * @param candidate 待接纳的公共部件实例，必须是普通部件
     * @see VehicleCore#attachConnector
     */
    public void addPart(AbstractPart<?> candidate) {
        if (!(candidate instanceof RegularPart part)) throw new IllegalArgumentException("Vehicle requires RegularPart");
        part.assembly = this;
        for (AbstractSubsystem subSystem : part.getAllSubsystems()) {//连接部件内子系统的信号传输关系
            subSystem.setTargetFromNames();
        }
        for (AbstractConnector connector : part.allConnectors.values()) {//连接部件内信号端口的传输关系
            if (connector.signalPort != null) connector.signalPort.setTargetFromNames();
        }
        // 交互区的终端表不在这里建：它要沿连接点读到对侧零件的表，而此刻接线还没做（本方法在
        // attachConnector 里先于 attach 被调用）。子系统的表是纯具名的、端口的表也只解析本零件内的名字，
        // 两者与接线无关；交互区则统一交给 onStructureChanged 与 onAddToLevel 重建。
        partMap.put(part.uuid, part);
        partNet.addNode(part);
        roiRadius = 0;
        subSystemController.addSubsystems(part.getAllSubsystems());
        this.updateTotalMass();
    }

    public void removePart(AbstractPart<?> candidate) {
        if (!(candidate instanceof RegularPart part)) throw new IllegalArgumentException("Vehicle requires RegularPart");
        removePart(part, Map.of());
    }

    /**
     * 主线程拆件并处理剩余部件的连通分量。客户端登记副本即使未挂入也须迁移部件和子系统。
     *
     * @param part 待拆部件，必须属于本车
     * @param spiltVehicles 服务端分配的代表部件 UUID 到分出载具 UUID 的映射，服务端调用传空表
     */
    public void removePart(RegularPart part, Map<UUID, UUID> spiltVehicles) {
        if (partMap.containsValue(part)) {
            UUID partUuid = part.getUuid();
            float hpBeforeSplit = getHp();
            subSystemController.removeSubsystems(part.getAllSubsystems(), false);
            partNet.removeNode(part);
            partMap.remove(part.uuid, part);
            part.destroy();
            var spiltPartNets = partNetSpiltCheck();
            if (level.isClientSide()) {
                // 已登记的客户端副本都按服务端分配的身份拆分，摘挂状态交给 addSpiltVehicle 继承。
                clientHandleSpilt(spiltPartNets, spiltVehicles, hpBeforeSplit);
            } else if (isPhysicsAttached()) {
                Map<UUID, UUID> splitIds = spiltPartNets.size() <= 1
                        ? Map.of() : serverHandleSpilt(spiltPartNets, hpBeforeSplit);
                PacketDistributor.sendToPlayersInDimension((ServerLevel) level, new PartRemovePayload(uuid, partUuid, splitIds));
            }
            boolean split = spiltPartNets.size() > 1;
            if (partMap.values().isEmpty() && !level.isClientSide())
                ObjectManager.removeVehicle(this);//如果所有部件都被移除，则销毁载具
            else {
                if (isPhysicsAttached()) this.activate();
                // 分裂时上限由 distributeSplitHp 与分裂出的新载具负责
                onStructureChanged(VehicleStructureChangeEvent.Reason.REMOVE,
                        split ? HpRecalcMode.NONE : HpRecalcMode.CLAMP_ONLY);
            }
            refreshTrackLinks();
        } else MachineMax.LOGGER.error("在载具{}中找不到部件{}，无法移除 ", this.uuid, part.name);
    }

    public void removePart(UUID uuid, Map<UUID, UUID> spiltVehicles) {
        if (partMap.containsKey(uuid)) {
            RegularPart part = partMap.get(uuid);
            this.removePart(part, spiltVehicles);
        } else MachineMax.LOGGER.error("在载具{}中找不到部件{}，无法移除 ", this.uuid, uuid.toString());
    }

    /**
     * 主线程连接本车的两个接口，或将一个尚未归属载具的普通部件装到本车。
     * 成功时更新连接关系和部件拓扑，服务端按载具的挂入状态同步结构变化。
     *
     * <p>跨载具合并不属于受支持的拼装操作。调用方不得依赖该分支合并两辆已登记载具。
     * 两车在客户端的物理挂入状态不同时，{@link #clientHandleMerge} 可能留下已转移部件的刚体。</p>
     *
     * @param connector1 第一端连接点，至少一端须属于本车
     * @param connector2 第二端连接点，两端中至少一个须为简单连接点
     * @param newPart 待安装的普通部件，连接本车已有部件时传 {@code null}
     * @return 两端接合成功或已经互相连接时返回 {@code true}，连接请求被拒绝时返回 {@code false}
     * @throws IllegalArgumentException 连接点所属部件不是普通部件
     * @throws UnsupportedOperationException 两端都不是简单连接点
     */
    public boolean attachConnector(AbstractConnector connector1, AbstractConnector connector2, @Nullable RegularPart newPart) {
        IPartAssembly assembly1 = connector1.subPart.part.assembly;
        IPartAssembly assembly2 = connector2.subPart.part.assembly;
        if (assembly1 == null && assembly2 == null) {
            MachineMax.LOGGER.error("连接失败：连接点所属部件未绑定装配体");
            return false;
        }
        if (assembly1 != this && assembly2 != this) {
            MachineMax.LOGGER.error("连接失败：连接点{}与{}都不属于装配体{}", connector1.name, connector2.name, this.uuid);
            return false;
        }

        AbstractConnector advancedConnector;
        SimpleConnector simpleConnector;
        if (connector2 instanceof SimpleConnector) {
            simpleConnector = (SimpleConnector) connector2;
            advancedConnector = connector1;
        } else if (connector1 instanceof SimpleConnector) {
            simpleConnector = (SimpleConnector) connector1;
            advancedConnector = connector2;
        } else throw new UnsupportedOperationException("连接点之一必须是SimpleConnector类型");

        requireRegular(advancedConnector.subPart.part);
        requireRegular(simpleConnector.subPart.part);
        // 幂等路径：两端已经互指时不再重复接合，只补齐可能缺失的图边。
        // 巡检修复与重发的接合包都靠这一条收敛，不会因为「已经连着」而报占用错误。
        // 同件配对也有一条自环边，所以这一段必须放在同件分支之前。
        if (advancedConnector.getAttachedConnector() == simpleConnector
                && simpleConnector.getAttachedConnector() == advancedConnector) {
            if (ensureConnectionEdge(advancedConnector, simpleConnector) && isPhysicsAttached()) {
                onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
                this.activate();
            }
            return true;
        }
        if (advancedConnector.subPart.part == simpleConnector.subPart.part) {
            return attachSamePartDynamic(advancedConnector, simpleConnector);
        }
        IPartAssembly advAssembly = advancedConnector.subPart.part.assembly;
        IPartAssembly simpAssembly = simpleConnector.subPart.part.assembly;

        if (advAssembly == simpAssembly || (advAssembly == null || simpAssembly == null)) {
            return attachConnectorInSameVehicle(advancedConnector, simpleConnector, newPart);
        } else {
            // 跨装配体合并：双方都必须是 VehicleCore
            if (!(advAssembly instanceof VehicleCore advVeh) || !(simpAssembly instanceof VehicleCore simpVeh)) {
                MachineMax.LOGGER.error("连接失败：跨装配体合并仅支持 VehicleCore");
                return false;
            }
            if (advVeh.level != simpVeh.level || this.level != advVeh.level) {
                MachineMax.LOGGER.error("连接失败：跨维度载具不可连接");
                return false;
            }
            if (newPart != null) {
                MachineMax.LOGGER.error("连接失败：跨载具合并不支持newPart参数");
                return false;
            }
            VehicleCore donorVehicle = advVeh == this ? simpVeh : advVeh;
            MachineMax.LOGGER.warn("尝试跨载具合并（暂不支持），保留载具 {}，被吸收载具 {}", uuid, donorVehicle.uuid);
            return attachConnectorAcrossVehicles(advancedConnector, simpleConnector, donorVehicle);
        }
    }

    /**
     * 补入一条已经成立、但拓扑里缺失的连接边。
     *
     * <p>只用于稳定边界巡检：Connector 双端引用已经互指时，图边是唯一可能落后的事实。
     * 同 {@code Part} 的动态配对写成自环边，两端是同一个节点。</p>
     *
     * @return 是否真的补入了一条边
     */
    private boolean ensureConnectionEdge(AbstractConnector advancedConnector, SimpleConnector simpleConnector) {
        RegularPart partA = requireRegular(advancedConnector.subPart.part);
        RegularPart partB = requireRegular(simpleConnector.subPart.part);
        Pair<AbstractConnector, SimpleConnector> edge = Pair.of(advancedConnector, simpleConnector);
        if (partNet.edgesConnecting(partA, partB).contains(edge)) return false;
        partNet.addEdge(partA, partB, edge);
        return true;
    }

    /**
     * 同一个 {@code Part} 内两个 {@code SubPart} 之间的运行时动态连接。
     *
     * <p>两端都必须不是内部连接点：内部连接点是模型定义的永久结构，在部件构造期由
     * {@link AbstractPart#autoAttachInternalConnectors()} 自动配对，不走运行时入口。</p>
     *
     * <p>配对写成 {@code partNet} 的自环边（两端是同一个节点），因此随 {@code ConnectionData}
     * 一起持久化，读档时按保存的安装姿态重建。客户端经
     * {@link io.github.sweetzonzi.machine_max.network.payload.assembly.ConnectorAttachPayload}
     * 走到同一条路径，因此两端看到同一对 Connector。</p>
     *
     * @return 连接是否成功建立
     */
    private boolean attachSamePartDynamic(AbstractConnector advancedConnector, SimpleConnector simpleConnector) {
        if (advancedConnector.internal || simpleConnector.internal) {
            MachineMax.LOGGER.error("同件动态连接的两端不得是内部连接点：{} <-> {}",
                    advancedConnector.getName(), simpleConnector.getName());
            return false;
        }
        RegularPart part = requireRegular(advancedConnector.subPart.part);
        boolean attached = part.attachSamePartDynamic(advancedConnector, simpleConnector);
        if (!attached) return false;
        ensureConnectionEdge(advancedConnector, simpleConnector);
        if (isPhysicsAttached()) {
            advancedConnector.addToLevel();
            onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            this.activate();
            if (!level.isClientSide()) {
                PacketDistributor.sendToPlayersInDimension((ServerLevel) this.level, new ConnectorAttachPayload(
                        this.uuid,
                        List.of(new ConnectionData(advancedConnector, simpleConnector)),
                        false,
                        null
                ));
            }
        }
        return true;
    }

    /**
     * 在公共连接入口收窄普通部件类型；其他种类直接拒绝，避免进入载具专用拓扑逻辑。
     */
    private static RegularPart requireRegular(AbstractPart<?> part) {
        if (!(part instanceof RegularPart regular)) throw new IllegalArgumentException("Vehicle requires RegularPart");
        return regular;
    }

    private boolean attachConnectorInSameVehicle(AbstractConnector advancedConnector, SimpleConnector simpleConnector, @Nullable RegularPart newPart) {
        // 条件失败或预事件否决时，不得发布孤立部件、重算生命值或改变总质量。
        if (!advancedConnector.attach(simpleConnector)) return false;
        if (newPart != null && !partMap.containsKey(newPart.uuid) && (advancedConnector.subPart.part == newPart || simpleConnector.subPart.part == newPart)) {
            this.addPart(newPart);
            recalculateMaxHp(HpRecalcMode.GROW_WITH_MAX_DELTA);
        }
        List<ConnectionData> comboList = new java.util.ArrayList<>(1);

        this.partNet.addEdge(//添加连接关系
                requireRegular(advancedConnector.subPart.part),
                requireRegular(simpleConnector.subPart.part),
                Pair.of(advancedConnector, simpleConnector)
        );
        if (newPart != null) {
            if (!level.isClientSide()) comboList = comboAttachConnector(newPart);//检查同部件内是否仍有可连接的接口，如有则连接
            newPart.addToLevel();//将新部件加入到世界
        }
        if (isPhysicsAttached()) {
            advancedConnector.addToLevel();//将关节约束加入到世界
            // 新部件的 HP 增量在本方法前半段已按 GROW 记入，这里再算一次得到的是零增量
            onStructureChanged(newPart != null
                    ? VehicleStructureChangeEvent.Reason.ADD
                    : VehicleStructureChangeEvent.Reason.ATTACH);
            this.activate();
            if (!level.isClientSide()) {
                comboList.addFirst(new ConnectionData(advancedConnector, simpleConnector));//特殊连接点在前面，以保证连接点属性得到正确应用
                //发包客户端创建连接关系
                PacketDistributor.sendToPlayersInDimension((ServerLevel) this.level, new ConnectorAttachPayload(
                        this.uuid,
                        comboList,
                        newPart != null,
                        newPart == null ? null : new RegularPartData(newPart)
                ));
            }
        }
        return true;
    }

    private boolean attachConnectorAcrossVehicles(AbstractConnector advancedConnector, SimpleConnector simpleConnector, VehicleCore donorVehicle) {
        if (!level.isClientSide() && (!ObjectManager.canInteractWithVehicle(this)
                || !ObjectManager.canInteractWithVehicle(donorVehicle))) return false;
        boolean attached = advancedConnector.attach(simpleConnector);
        if (!attached) return false;

        float mergedHp = this.getHp() + donorVehicle.getHp();
        this.absorbVehicle(donorVehicle);
        this.partNet.addEdge(
                requireRegular(advancedConnector.subPart.part),
                requireRegular(simpleConnector.subPart.part),
                Pair.of(advancedConnector, simpleConnector)
        );
        this.recalculateMaxHp(HpRecalcMode.CLAMP_ONLY);
        this.setHp(mergedHp);

        if (isPhysicsAttached()) advancedConnector.addToLevel();
        onStructureChanged(VehicleStructureChangeEvent.Reason.MERGE);
        this.activate();

        List<ConnectionData> newConnections = List.of(new ConnectionData(advancedConnector, simpleConnector));
        if (!level.isClientSide()) {
            if (!ObjectManager.removeMergedVehicle(donorVehicle)) {
                MachineMax.LOGGER.error("载具{}合并后无法移除被吸收载具{}", this.uuid, donorVehicle.uuid);
                return false;
            }
            PacketDistributor.sendToPlayersInDimension(
                    (ServerLevel) this.level,
                    new VehicleMergePayload(this.uuid, donorVehicle.uuid, newConnections)
            );
        }
        return true;
    }

    private void absorbVehicle(VehicleCore donorVehicle) {
        if (donorVehicle == this) return;
        if (donorVehicle.level != this.level)
            throw new IllegalArgumentException("不能合并不同维度的载具");

        // 测试阶段不做履带随成员迁移：被吸收载具的履带先解散
        for (TrackLink link : new ArrayList<>(donorVehicle.trackLinks)) link.dissolve();
        donorVehicle.trackLinks.clear();

        List<Map.Entry<EndpointPair<RegularPart>, Pair<AbstractConnector, SimpleConnector>>> donorEdges = new ArrayList<>();
        for (Pair<AbstractConnector, SimpleConnector> edge : donorVehicle.partNet.edges()) {
            donorEdges.add(Map.entry(donorVehicle.partNet.incidentNodes(edge), edge));
        }

        // 顺序由两段节点序相接：先保留接收方现有节点序，再按被吸收方的节点序追加。
        // partMap 是并发映射，它的迭代序不承载安装序，不能用来决定优先级。
        for (RegularPart part : new ArrayList<>(donorVehicle.partNet.nodes())) {
            Set<AbstractSubsystem> subsystems = part.getAllSubsystems();
            donorVehicle.subSystemController.removeSubsystems(subsystems, true);
            donorVehicle.partMap.remove(part.uuid);
            donorVehicle.partNet.removeNode(part);
            this.partMap.put(part.uuid, part);
            this.partNet.addNode(part);
            part.assembly = this;
            this.subSystemController.addSubsystems(subsystems);
        }

        for (Map.Entry<EndpointPair<RegularPart>, Pair<AbstractConnector, SimpleConnector>> edgeEntry : donorEdges) {
            EndpointPair<RegularPart> connectedParts = edgeEntry.getKey();
            this.partNet.addEdge(connectedParts.nodeU(), connectedParts.nodeV(), edgeEntry.getValue());
        }
        donorVehicle.updateTotalMass();
    }

    public void clientHandleMerge(VehicleCore donorVehicle, List<ConnectionData> newConnections) {
        if (!level.isClientSide()) return;
        if (donorVehicle == this) {
            MachineMax.LOGGER.warn("收到无效合并包：保留载具与被移除载具相同 {}", this.uuid);
            return;
        }
        float mergedHp = this.getHp() + donorVehicle.getHp();
        var movedParts = List.copyOf(donorVehicle.partMap.values());
        this.absorbVehicle(donorVehicle);
        // 收到合并包时，被吸收载具可能已经登记，但物理挂入尚未完成。
        movedParts.forEach(RegularPart::addToLevel);
        this.recalculateMaxHp(HpRecalcMode.CLAMP_ONLY);
        this.setHp(mergedHp);
        this.updateTotalMass();
        for (ConnectionData connection : newConnections) {
            Pair<AbstractConnector, SimpleConnector> connectorPair = this.connectionDataToConnectorPair(connection);
            if (connectorPair == null) continue;
            this.attachConnector(connectorPair.getFirst(), connectorPair.getSecond(), null);
        }
        if (newConnections.isEmpty()) {
            onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            this.activate();
        }
        if (!ObjectManager.removeMergedVehicle(donorVehicle)) {
            MachineMax.LOGGER.error("客户端处理载具合并时无法移除被吸收载具{}", donorVehicle.uuid);
        }
    }

    @Nullable
    private Pair<AbstractConnector, SimpleConnector> connectionDataToConnectorPair(ConnectionData connection) {
        try {
            RegularPart partA = this.partMap.get(connection.partUuidA);
            RegularPart partB = this.partMap.get(connection.partUuidS);
            if (partA == null || partB == null) {
                MachineMax.LOGGER.error("载具{}中未找到连接关系对应部件: {}", this.uuid, connection);
                return null;
            }
            AbstractConnector connectorA = partA.subParts.get(connection.subPartNameA).getConnector(connection.getAdvConnectorName());
            AbstractConnector connectorB = partB.subParts.get(connection.subPartNameS).getConnector(connection.getSimpleConnectorName());
            if (!(connectorB instanceof SimpleConnector simpleConnector) || connectorA == null) {
                MachineMax.LOGGER.error("载具{}中未找到连接关系对应连接点: {}", this.uuid, connection);
                return null;
            }
            return Pair.of(connectorA, simpleConnector);
        } catch (Exception e) {
            MachineMax.LOGGER.error("解析连接关系失败: {}", connection, e);
            return null;
        }
    }

    /**
     * 检查同部件内是否仍有可连接的接口，如有则连接
     *
     * @param newPart 新安装的部件
     * @return 新增的连接关系列表
     */
    private List<ConnectionData> comboAttachConnector(RegularPart newPart) {
        List<ConnectionData> result = new java.util.ArrayList<>();
        for (SubPart newSubPart : newPart.subParts.values()) {//遍历新安装部件的零件
            for (AbstractConnector connector1 : newSubPart.orderedConnectors()) {//遍历新安装部件内的接口
                if (!connector1.internal && !connector1.hasPart()) {//若无连接零件且不为内部零件，则尝试连接载具已有其他接口
                    for (RegularPart part : partNet.nodes()) {//遍历载具内所有部件
                        if (part == newPart) continue;//跳过新安装的部件
                        for (SubPart subPart : part.subParts.values()) {//遍历所有部件部件内的所有零件
                            for (AbstractConnector connector2 : subPart.orderedConnectors()) {
                                if (connector2.internal || connector2.hasPart()) continue;//跳过内部接口和已连接接口
                                AbstractConnector advancedConnector;
                                SimpleConnector simpleConnector;
                                if (connector2 instanceof SimpleConnector) {
                                    simpleConnector = (SimpleConnector) connector2;
                                    advancedConnector = connector1;
                                } else if (connector1 instanceof SimpleConnector) {
                                    simpleConnector = (SimpleConnector) connector1;
                                    advancedConnector = connector2;
                                } else continue;//二者中存在AttachPointConnector时才可尝试连接
                                if (!ConnectorAlignmentHelper.isAlignedForAttach(
                                        advancedConnector,
                                        simpleConnector,
                                        COMBO_ATTACH_MAX_POS_ERROR,
                                        COMBO_ATTACH_MAX_DIRECTION_ERROR
                                )) continue;
                                advancedConnector.alignActualTransformForJoint(simpleConnector);//连接前校正 actualTransform，避免关节初始应力异常
                                boolean attached = advancedConnector.attach(simpleConnector);//先连接，成功后再写入拓扑，避免产生伪连接
                                if (attached) {
                                    this.partNet.addEdge(//添加连接关系
                                            requireRegular(advancedConnector.subPart.part),
                                            requireRegular(simpleConnector.subPart.part),
                                            Pair.of(advancedConnector, simpleConnector)
                                    );
                                    result.add(new ConnectionData(advancedConnector, simpleConnector));//打包新增连接关系
                                }
                            }
                        }
                    }
                }
            }
        }
        return result;
    }

    public void detachConnector(AbstractConnector connector) {
        detachConnectors(List.of(connector));
    }

    public void detachConnectors(List<AbstractConnector> connectors) {
        List<Pair<AbstractConnector, SimpleConnector>> connections = new ArrayList<>();
        for (AbstractConnector connector : connectors) {
            if (connector.subPart.part.assembly == this) {
                if (!connector.internal) {//若是与外部部件连接的接口，则需要移除载具核心中记录的连接关系
                    if (connector.hasPart()) {
                        if (connector instanceof AdvancedConnector)
                            connections.add(Pair.of(connector, (SimpleConnector) connector.attachedConnector));
                        else connections.add(Pair.of(connector.attachedConnector, (SimpleConnector) connector));
                    } else
                        MachineMax.LOGGER.warn("载具{}的接口{}未连接到任何部件，无法断开连接", this.name, connector.name);
                } else MachineMax.LOGGER.warn("载具{}的接口{}为内部接口，无法断开连接", this.name, connector.name);
            } else MachineMax.LOGGER.error("接口{}不属于载具{}，无法断开连接", connector.name, this.name);
        }
        detachConnections(connections);
    }

    private void detachConnections(List<Pair<AbstractConnector, SimpleConnector>> connections) {
        detachConnections(connections, Map.of());
    }

    /**
     * <p>断开载具中指定的连接关系并检查连通性，若分裂为多个部分则相应创建新载具</p>
     * <p>Detach the specified connection relationship in the vehicle and check connectivity. If the connectivity is split into multiple parts, new vehicles are created accordingly.</p>
     *
     * @param connections
     * @param spiltVehicles
     */
    public void detachConnections(List<Pair<AbstractConnector, SimpleConnector>> connections, Map<UUID, UUID> spiltVehicles) {
        List<ConnectionData> connectionsToRemove = new ArrayList<>();
        float hpBeforeSplit = getHp();
        boolean changed = false;
        for (Pair<AbstractConnector, SimpleConnector> connection : connections) {
            AbstractConnector advancedConnector = connection.getFirst();
            SimpleConnector simpleConnector = connection.getSecond();
            boolean wasAttached = advancedConnector.hasPart();
            // 先让 Connector 判定这次断开是否成立（内部连接、预事件否决、已断开都不可作为成功），
            // 只有成立了才改图：否则会出现「否决了断开但图边已删除」，两端连接事实从此分叉。
            boolean detached = advancedConnector.detach(false);
            if (!detached && wasAttached) continue; // 预事件否决或内部永久连接
            boolean samePart = advancedConnector.subPart.part == simpleConnector.subPart.part;
            // 同件配对同样有图边（自环）；配对可能没有对应图边（例如连接记录之外的恢复路径），按已断开处理。
            boolean edgeRemoved = partNet.removeEdge(connection);
            // 已经断开、也没有图边可删：这条请求什么都不改，不进入收尾与发包。
            if (!detached && !edgeRemoved) continue;
            changed = true;
            if (isPhysicsAttached()) this.activate();
            if (!samePart && !edgeRemoved) {
                MachineMax.LOGGER.error("载具{}中未找到连接关系{}，无法移除", this.name, connection);
            }
            // 已断开的配对两端都要收到解扣，客户端据此清掉镜像。
            if (!level.isClientSide()) connectionsToRemove.add(new ConnectionData(connection));
        }
        if (!changed) return;
        finishConnectionChange(connectionsToRemove, hpBeforeSplit, spiltVehicles);
    }

    /**
     * 删掉一条已经失效、但仍留在图里的陈旧连接边。
     *
     * <p>只用于稳定边界巡检：Connector 双端引用已经不成立，图边却还在。删除后走与普通解扣
     * 相同的收尾（连通性、分裂、同步），客户端收到解扣包时也能按“已断开的配对”删边。</p>
     *
     * @return 是否真的删掉了一条边
     */
    public boolean dropStaleConnectionEdge(AbstractConnector advancedConnector, SimpleConnector simpleConnector) {
        if (!partNet.removeEdge(Pair.of(advancedConnector, simpleConnector))) return false;
        List<ConnectionData> removed = level.isClientSide()
                ? List.of()
                : List.of(new ConnectionData(advancedConnector, simpleConnector));
        finishConnectionChange(removed, getHp(), Map.of());
        return true;
    }

    /** 一次连接变化之后的统一收尾：连通性、分裂、拆解包与结构事件。 */
    private void finishConnectionChange(List<ConnectionData> connectionsToRemove, float hpBeforeSplit,
                                        Map<UUID, UUID> spiltVehicles) {
        var spiltPartNets = partNetSpiltCheck();
        if (!level.isClientSide()) {//若是服务端，则向客户端发包通知拆解接口
            if (spiltPartNets.size() <= 1) {//未分裂为多个载具
                PacketDistributor.sendToPlayersInDimension((ServerLevel) level, new ConnectorDetachPayload(
                        uuid, connectionsToRemove, Map.of()));
            } else {//分裂为至少两个部分
                //发包通知客户端拆除接口，并将分裂出的新载具UUID一同传输
                PacketDistributor.sendToPlayersInDimension((ServerLevel) level, new ConnectorDetachPayload(
                        uuid, connectionsToRemove, serverHandleSpilt(spiltPartNets, hpBeforeSplit)));
            }
        } else {//客户端行为，仅应被载具断开连接的网络包调用
            clientHandleSpilt(spiltPartNets, spiltVehicles, hpBeforeSplit);
        }
        boolean split = spiltPartNets.size() > 1;
        onStructureChanged(split
                        ? VehicleStructureChangeEvent.Reason.SPLIT
                        : VehicleStructureChangeEvent.Reason.DETACH,
                split ? HpRecalcMode.NONE : HpRecalcMode.CLAMP_ONLY);
        refreshTrackLinks();
    }

    /**
     * 服务端处理载具分裂：保留总质量最大的部分，其余部分分裂为新载具
     *
     * @param spiltPartNets 连通性检查得出的所有子网络集合
     * @return 发送给客户端的同步 Map (子网络中某个部件的 UUID -> 新载具 UUID)
     */
    private Map<UUID, UUID> serverHandleSpilt(Set<MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>>> spiltPartNets, float sourceHp) {
        Map<UUID, UUID> spiltVehiclesToSend = new LinkedHashMap<>();
        List<VehicleCore> createdVehicles = new ArrayList<>();
        synchronized (partNet) { // 对图对象加锁，防止计算期间结构被修改
            if (spiltPartNets.size() <= 1) return Map.of();

            // 1. 将子网络转为列表并按总质量降序排序；质量相同时按各分量最早成员在旧节点序中的位置决胜
            Map<RegularPart, Integer> nodeIndex = HashMap.newHashMap(partNet.nodes().size());
            int nextIndex = 0;
            for (RegularPart node : partNet.nodes()) nodeIndex.put(node, nextIndex++);
            List<MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>>> sortedNets = new ArrayList<>(spiltPartNets);
            sortedNets.sort(Comparator
                    .comparingDouble(this::calculateNetworkMass).reversed()
                    .thenComparingInt(net -> earliestNodeIndex(net, nodeIndex)));

            // 2. 索引为 0 的网络（质量最大者）保留当前载具身份，不进行处理。
            // 3. 从索引 1 开始，将较小的部分剥离并创建新载具。
            for (int i = 1; i < sortedNets.size(); i++) {
                MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>> network = sortedNets.get(i);
                UUID newVehicleUuid = UUID.randomUUID();

                // 取该分量最早成员的 UUID，用于客户端识别是哪一部分分裂了；
                // network.nodes() 已按旧节点序排列，迭代首项即最早成员
                UUID referencePartUuid = network.nodes().iterator().next().uuid;

                // 调用分裂构造函数：
                // 该构造函数内部会从当前载具 (this) 中移除对应的 RegularPart 和子系统
                VehicleCore newVehicle = new VehicleCore(level, newVehicleUuid, network, this);
                ObjectManager.addSpiltVehicle(newVehicle, this);
                createdVehicles.add(newVehicle);
                spiltVehiclesToSend.put(referencePartUuid, newVehicleUuid);
            }

            distributeSplitHp(sourceHp, createdVehicles);
            // 更新当前载具（即保留下来的最大部分）的总质量
            this.updateTotalMass();
            if (level instanceof ServerLevel serverLevel) ObjectManager.saveVehicles(serverLevel);
        }

        // 先完成耐久分配，再创建 LivingEntity 代理，避免新代理以临时满血或零血状态入世。
        for (VehicleCore vehicle : createdVehicles) {
            vehicle.maintainActorEntity();
            for (SeatSubsystem seat : vehicle.getAllSeats()) {
                seat.rebindPassengerToActor();
            }
        }
        return spiltVehiclesToSend;
    }

    /**
     * 辅助方法：计算一个子网络中所有部件的总质量
     */
    private float calculateNetworkMass(MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>> network) {
        float total = 0;
        for (RegularPart part : network.nodes()) {
            total += part.totalMass;
        }
        return total;
    }

    /** 分量决胜依据：该分量所有成员中最小的旧节点序下标。 */
    private static int earliestNodeIndex(MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>> network,
                                        Map<RegularPart, Integer> nodeIndex) {
        int earliest = Integer.MAX_VALUE;
        for (RegularPart part : network.nodes()) {
            Integer index = nodeIndex.get(part);
            if (index != null && index < earliest) earliest = index;
        }
        return earliest;
    }

    private void clientHandleSpilt(Set<MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>>> spiltPartNets, Map<UUID, UUID> spiltVehicles, float sourceHp) {
        List<VehicleCore> createdVehicles = new ArrayList<>();
        for (Map.Entry<UUID, UUID> entry : spiltVehicles.entrySet()) {
            RegularPart part = partMap.get(entry.getKey());
            if (part == null) continue;
            UUID spiltVehicleUUID = entry.getValue();
            for (var vehicle : spiltPartNets) {
                if (vehicle.nodes().contains(part)) {
                    //为分离的部件指定新的VehicleCore
                    VehicleCore spiltVehicle = new VehicleCore(level, spiltVehicleUUID, vehicle, this);
                    ObjectManager.addSpiltVehicle(spiltVehicle, this);
                    createdVehicles.add(spiltVehicle);
                    break;//处理下一个被分离的部件
                }
            }
        }
        if (!createdVehicles.isEmpty()) {
            distributeSplitHp(sourceHp, createdVehicles);
        } else {
            recalculateMaxHp(HpRecalcMode.CLAMP_ONLY);
        }
    }

    /**
     * <p>获取载具部件连接关系图的所有联通子图的集合，用于连通性检查</p>
     * <p>GetVehicleVariable all the connected sub-graphs of the vehicle part connection graph, used for connectivity check.</p>
     *
     * <p>节点序属于装配状态：每个分量内先按<b>旧节点序</b>加入全部节点，再加边（{@code addEdge} 会隐式
     * 加入缺失端点，先加边会把端点排到不该在的位置）。分量按各自最早成员在旧节点序中的位置排列，
     * 因此返回集合的迭代序也承载了决胜依据。</p>
     *
     * @return 连通子图集合 Subgraph set
     */
    public Set<MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>>> partNetSpiltCheck() {
        synchronized (partNet) { // 对图对象加锁，防止计算期间结构被修改
            if (partNet.nodes().isEmpty()) return Set.of();

            List<RegularPart> nodeOrder = new ArrayList<>(partNet.nodes());
            Map<RegularPart, Integer> nodeIndex = HashMap.newHashMap(nodeOrder.size());
            for (int i = 0; i < nodeOrder.size(); i++) nodeIndex.put(nodeOrder.get(i), i);

            Set<RegularPart> unvisited = new HashSet<>(nodeOrder); // 只做成员判定与访问标记
            List<List<RegularPart>> components = new ArrayList<>();

            for (RegularPart startPart : nodeOrder) {
                if (!unvisited.remove(startPart)) continue;
                // 1. 开启一个新的连通子图搜索
                List<RegularPart> componentNodes = new ArrayList<>();
                Queue<RegularPart> queue = new LinkedList<>();

                queue.add(startPart);
                componentNodes.add(startPart);

                // 2. BFS 搜索所有连通的节点
                while (!queue.isEmpty()) {
                    RegularPart current = queue.poll();
                    for (RegularPart neighbor : partNet.adjacentNodes(current)) {
                        if (unvisited.remove(neighbor)) {
                            componentNodes.add(neighbor);
                            queue.add(neighbor);
                        }
                    }
                }
                // 3. 分量内按旧节点序排列；起点是旧节点序里最早的未访问节点，因此这同时是分量间顺序
                componentNodes.sort(Comparator.comparingInt(nodeIndex::get));
                components.add(componentNodes);
            }

            Set<MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>>> splitPartNets =
                    LinkedHashSet.newLinkedHashSet(components.size());
            for (List<RegularPart> componentNodes : components) {
                MutableNetwork<RegularPart, Pair<AbstractConnector, SimpleConnector>> splitPartNet =
                        NetworkBuilder.undirected().allowsParallelEdges(true).allowsSelfLoops(true).build();
                // 先按序加入全部节点
                for (RegularPart node : componentNodes) splitPartNet.addNode(node);
                // 再加边，端点此时都已存在，不会再改变节点序
                for (RegularPart node : componentNodes) {
                    for (Pair<AbstractConnector, SimpleConnector> edge : partNet.incidentEdges(node)) {
                        EndpointPair<RegularPart> incidentNodes = partNet.incidentNodes(edge);
                        splitPartNet.addEdge(incidentNodes.nodeU(), incidentNodes.nodeV(), edge);
                    }
                }
                splitPartNets.add(splitPartNet);
            }
            return splitPartNets;
        }
    }

    public void setPos(Vec3 pos) {
        Vector3f delta = PhysicsHelperKt.toBVector3f(pos.subtract(this.position));
        if (!isPhysicsAttached()) moveRelatively(delta);
        else SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            moveRelatively(delta);
            return null;
        });
        this.position = pos;
    }

    private void moveRelatively(Vector3f delta) {
        Transform transform = new Transform();
        for (RegularPart part : partMap.values()) {
            part.rootSubPart.body.getTransform(transform);
            transform.setTranslation(transform.getTranslation().add(delta));
            part.setTransform(transform);
        }
    }

    /**
     * 主线程 Main thread
     * <p>设置整个载具的姿态（位置+旋转），所有部件保持相对位置与相对姿态不变。</p>
     * <p>载具由多个 RegularPart 组成，入点变换应作用于整车，不能逐个应用到每个部件，否则多部件会叠在同一姿态上。</p>
     */
    public void setTransform(Transform transform) {
        if (!isPhysicsAttached()) applyTransform(transform);
        else SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            applyTransform(transform);
            return null;
        });
        this.position = SparkMathKt.toVec3(transform.getTranslation());
    }

    /** 将整车姿态变换应用到所有部件：先映射到整车参考姿态的局部系，再套用新的目标姿态 */
    private void applyTransform(Transform transform) {
        Transform inverse = null;
        Transform partWorld = new Transform();
        for (RegularPart part : partMap.values()) {
            part.rootSubPart.body.getTransform(partWorld);
            if (inverse == null) {
                // 以第一个部件的根零件当前世界姿态作为整车参考姿态
                inverse = partWorld.invert();
            }
            // partWorld = inverse * partWorld：部件相对整车参考的局部姿态
            MyMath.combine(partWorld, inverse, partWorld);
            // partWorld = transform * partWorld：套用新的整车姿态
            MyMath.combine(partWorld, transform, partWorld);
            part.setTransform(partWorld);
        }
    }

    /** 主线程更新区块状态。客户端卸载区块时，停止由载具 tick 维护的发动机、开火、炮塔与接触音效。 */
    public void setInLoadedChunk(boolean loadedChunk) {
        if (inLoadedChunk && !loadedChunk && level.isClientSide()) {
            stopClientSoundEffects();
        }
        inLoadedChunk = loadedChunk;
    }

    /**
     * 客户端主线程：停止由载具 tick 更新的发动机、开火、炮塔和接触音效。
     */
    private void stopClientSoundEffects() {
        for (AbstractSubsystem subsystem : subSystemController.getAllSubsystems()) {
            if (subsystem instanceof EngineSubsystem engine) engine.stopClientFmodSound();
            if (subsystem instanceof LauncherSubsystem launcher) launcher.stopClientFmodFire();
            if (subsystem instanceof TurretDriverSubsystem turret) turret.stopClientSound();
        }
        for (RegularPart part : partMap.values()) {
            for (SubPart subPart : part.subParts.values()) subPart.collisionHandler.effectManager.stopAll();
        }
    }

    public void onAddToLevel() {
        // 崩溃根因已实测确认为"两运动学体间的关节"（Bullet 不支持），与加入顺序无关。
        // 此处保持先刚体后关节的顺序作为工程惯例：连接器 addToLevel 内部经 submitImmediateTask 保证刚体入世界后再 addJoint
        partMap.values().forEach(RegularPart::addToLevel);
        trackLinks.forEach(TrackLink::onAddToLevel);
        // 装配完成后的第一次全量重建。模板与存档载具在构造期不在世界里，每次接线都会跳过
        // onStructureChanged（它同时负责发事件与发包），于是构造期按部件逐个建立的表就停在
        // "接线尚未完成"的那一刻：跨零件的交互区在 addPart 时解析不到对侧端口，终端表因此为空，
        // 直到下一次结构变化才恢复。入世是装配真正完成的时刻，在这里补一次重建。
        rebuildSignalTargets();
        if (!level.isClientSide()) {
            // 服务端：召唤/加载后立即发起下方地形保活，避免地形异步构建期间载具坠落穿透
            updateVehicleTerrainHold();
            if (!isVehicleTerrainReady()) {
                // 地形未就绪：先钉住刚体（平动/转动系数归零）不坠地，等待 preTick 复查就绪后解除
                waitingForTerrain = true;
                SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
                    freezePhysicsForTerrainWaitNow();
                    return null;
                });
            }
        }
        this.physicsAttached = true;
    }

    /** 主线程：结构登记完成后重建跨零件信号，并在挂入前请求承载地形。 */
    public void preparePhysicsAttachment() {
        rebuildSignalTargets();
        updateVehicleTerrainHold();
    }

    /**
     * 客户端主线程：在物理挂入前重建信号目标，应用已收到的子系统同步值，并重置子零件位姿插值。
     */
    public void prepareClientPhysicsAttachment() {
        roiCenter = null;
        roiRadius = 0;
        rebuildSignalTargets();
        subSystemController.applyPendingValues();
        partMap.values().forEach(part -> part.subParts.values().forEach(SubPart::snapPresentationPose));
        // 摘下期间车辆可能移动很远。首次渲染和本轮视锥判定都以新快照为准。
        position = oldPosition = presentationCenter();
    }

    /**
     * 客户端主线程：冻结末次呈现位姿，并停止载具音效、清理连接点提示。
     */
    public void stopClientActivity() {
        roiRadius = 0;
        stopClientSoundEffects();
        for (TrackLink link : trackLinks) link.stopClientActivity();
        for (RegularPart part : partMap.values()) for (SubPart subPart : part.subParts.values()) {
            subPart.freezePresentationPose();
            subPart.orderedConnectors().forEach(VisualEffectHelper.attachPoints::remove);
        }
    }

    /** 物理线程：整体挂入已登记结构，保留对象身份，不登记 ID、不另行投递任务。 */
    public void attachToWorld() {
        for (RegularPart part : partMap.values()) part.attachToWorld();
        if (!level.isClientSide()) for (TrackLink link : trackLinks) link.attachToWorld();
        if (!level.isClientSide() && !isVehicleTerrainReady()) {
            waitingForTerrain = true;
            terrainWaitTicks = 0;
            freezePhysicsForTerrainWaitNow();
        }
        physicsAttached = true;
    }

    /** 物理线程：先摘除所有约束，再摘刚体和触发体；保留结构、伤害队列和 ID。 */
    public void detachFromWorld() {
        for (TrackLink link : trackLinks) link.detachFromWorld();
        for (RegularPart part : partMap.values()) part.subParts.values().forEach(SubPart::detachConnectorConstraints);
        for (RegularPart part : partMap.values()) part.detachFromWorld();
        physicsAttached = false;
    }

    /**
     * 任意线程均可通过装配体接口查询载具的物理挂入状态。
     * @return 是否完成物理挂入，不表示总表或活跃资格
     */
    @Override
    public boolean isInLevel() {
        return isPhysicsAttached();
    }

    /** 主线程：分裂沿用已挂入的部件，合并清空捐赠车；只记录结果，不重新挂摘。 */
    public void setTransferredPhysicsAttached(boolean attached) {
        physicsAttached = attached;
    }

    /** 主线程：永久销毁，保留正常库存掉落规则。 */
    public void onRemoveFromLevel() {
        onRemoveFromLevel(true);
    }

    /**
     * 主线程：永久清除结构、物理资源和子系统，不能用于可逆停用。
     * @param dropItems 是否按通常规则掉落未转移的库存
     */
    public void onRemoveFromLevel(boolean dropItems) {
        isRemoved = true;
        removeActorEntity();
        releaseVehicleHeldChunks();
        List<Runnable> cleanup = new ArrayList<>();
        for (TrackLink link : trackLinks) link.dispose(cleanup);
        trackLinks.clear();
        subSystemController.destroy(dropItems);
        // 先收集全车的约束清理，再收集刚体清理。主线程可以随即释放结构表。
        for (RegularPart part : partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                for (AbstractConnector connector : subPart.orderedConnectors()) connector.destroyInBatch(cleanup);
            }
        }
        for (RegularPart part : partMap.values()) {
            partNet.removeNode(part);
            part.destroyAfterConstraints(cleanup);
        }
        partMap.clear();
        ObjectManager.clientVehiclesToAdd.remove(uuid, this);
        ObjectManager.serverVehiclesToAdd.remove(uuid, this);
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
            for (Runnable task : cleanup) {
                try {
                    task.run();
                } catch (RuntimeException error) {
                    MachineMax.LOGGER.error("载具 {} 的物理资源终止清理失败", uuid, error);
                }
            }
            physicsAttached = false;
            return null;
        });
    }

    /**
     * 载具的所有履带持久状态。
     */
    public List<TrackLinkData> trackLinkData() {
        List<TrackLinkData> result = new ArrayList<>(trackLinks.size());
        for (TrackLink link : trackLinks) {
            TrackLinkData data = link.toData();
            if (data != null) result.add(data);
        }
        return result;
    }

    /** 服务端主线程把活跃载具的履带状态同步给已跟踪该车的观察者。 */
    public void syncTrackLinks() {
        if (level.isClientSide() || !ObjectManager.isVehicleActive(this)) return;
        VehicleRoiManager.sendRuntime((ServerLevel) level, this,
                new TrackLinkSyncPayload(uuid, trackLinkData()));
    }

    /** 客户端：收到履带全量状态后重建运行时对象（不建约束）。 */
    public void applyTrackLinkData(List<TrackLinkData> data) {
        if (!level.isClientSide()) return;
        for (TrackLink link : new ArrayList<>(trackLinks)) link.dispose();
        trackLinks.clear();
        for (TrackLinkData linkData : data) {
            // 客户端：缺型号只影响本地表现，回退默认型号的视觉与属性，保留原始 typeId
            TrackLink link = TrackLink.fromData(this, linkData, true);
            if (link != null) trackLinks.add(link);
        }
    }

    public void registerTrackLink(TrackLink link) {
        trackLinks.addIfAbsent(link);
    }

    public void removeTrackLink(TrackLink link) {
        trackLinks.remove(link);
    }

    /**
     * 拓扑变化（销毁 / 拆卸 / 分裂）后刷新所有履带。
     *
     * <p>用快照迭代：失效履带会在 {@code refreshMembers()} 内部解散并从
     * {@link #trackLinks} 移除。</p>
     */
    public void refreshTrackLinks() {
        for (TrackLink link : new ArrayList<>(trackLinks)) {
            link.refreshMembers();
        }
    }

    /**
     * 将载具的所有部件存入一个Map中。
     *
     * <p>键序即零件安装序，取自 {@link #partNet} 的节点序（节点按连接流程逐个加入）；持久化与
     * 网络编码都沿用这份顺序，因此恢复后重新注册子系统时执行序不变。</p>
     *
     * @return resourceType:部件UUID，value:部件数据
     */
    public Map<String, RegularPartData> getPartData() {
        Map<String, RegularPartData> result = LinkedHashMap.newLinkedHashMap(partNet.nodes().size());
        partNet.nodes().forEach(part -> result.put(part.uuid.toString(), new RegularPartData(part)));
        return result;
    }

    /**
     * 将载具的所有连接关系存入一个List中
     *
     * @return 连接关系列表
     */
    public List<ConnectionData> getConnectionData() {
        List<ConnectionData> result = new ArrayList<>();
        partNet.edges().forEach(connectorPair -> result.add(new ConnectionData(connectorPair)));
        return result;
    }

    public AABB getAABB() {
        return getAABB(false);
    }

    /** 地形保活与入世等待还要覆盖独立浮力盒。碰撞、交互和视距沿用刚体边界。 */
    private AABB getAABB(boolean includeBuoyancy) {
        double xMin = Float.MAX_VALUE;
        double yMin = Float.MAX_VALUE;
        double zMin = Float.MAX_VALUE;
        double xMax = -Float.MAX_VALUE;
        double yMax = -Float.MAX_VALUE;
        double zMax = -Float.MAX_VALUE;
        Vector3f min = new Vector3f();
        Vector3f max = new Vector3f();
        for (RegularPart part : this.partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                var state = PhysicsBodyExtensionKt.stateOf(subPart.body);
                state.getCachedBoundingBox().getMin(min);
                state.getCachedBoundingBox().getMax(max);
                if (includeBuoyancy && subPart.getBuoyancyHandler() != null) {
                    // 使用随碰撞包围盒采集的双精度位置。装配构造期可单独写入 transform。
                    double reach = subPart.attr.getBuoyancyGeometry().reach();
                    var p = state.getAbsoluteLocation();
                    xMin = Math.min(xMin, p.x - reach);
                    yMin = Math.min(yMin, p.y - reach);
                    zMin = Math.min(zMin, p.z - reach);
                    xMax = Math.max(xMax, p.x + reach);
                    yMax = Math.max(yMax, p.y + reach);
                    zMax = Math.max(zMax, p.z + reach);
                }
                if (min.x < xMin) xMin = min.x;
                if (min.y < yMin) yMin = min.y;
                if (min.z < zMin) zMin = min.z;
                if (max.x > xMax) xMax = max.x;
                if (max.y > yMax) yMax = max.y;
                if (max.z > zMax) zMax = max.z;
            }
        }
        return new AABB(xMin, yMin, zMin, xMax, yMax, zMax);
    }

    /**
     * 按当前整车几何重算第三人称的相机退距。
     * <p>
     * 中心与各子零件两侧都取<b>呈现位姿</b>（{@link #position} 由呈现位姿求均值得到）：
     * 两者若不在同一条时间轴上，客户端会凭空多出一段「形心到网络真值」的差距
     * （一个样本，高速时约一米余），退距被算大，视线就跟着往外缩。
     */
    public void recalculateCameraDistance() {
        this.cameraDistance = Math.max(4f, presentationRadius(position));
    }

    /** @return 主线程读取各部件根子件的呈现均值，单位为格 */
    private Vec3 presentationCenter() {
        if (partMap.isEmpty()) return position;
        Vec3 center = Vec3.ZERO;
        for (var part : partMap.values()) center = center.add(part.rootSubPart.getPresentationPosition());
        return center.scale(1.0 / partMap.size());
    }

    /**
     * 主线程读取与给定中心同一时刻的子件位置和碰撞形状。
     *
     * @param center 以呈现姿态计算的整车中心
     * @return 覆盖全部子件的球半径，单位为格
     */
    private float presentationRadius(Vec3 center) {
        float maxDistance = 0f;
        for (RegularPart part : this.partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                float distance = (float) center.distanceTo(subPart.getPresentationPosition());
                float radius = subPart.collisionShape.maxRadius() + distance;
                if (radius > maxDistance) maxDistance = radius;
            }
        }
        return maxDistance;
    }

    /**
     * 客户端主线程优先读取摘下期间的粗坐标。挂入后使用整车的呈现中心。
     *
     * @return 视野测试的世界坐标，格
     */
    public Vec3 getRoiCenter() {
        return roiCenter == null ? position : roiCenter;
    }

    /**
     * 客户端主线程按同一份呈现姿态计算包围半径。粗坐标可能离冻结姿态很远，不能混用。
     * 按根子件均值取中心，与服务端位置定义一致。拓扑或摘挂变化时失效。
     *
     * @return 保守的几何半径，单位为格，最小半格
     */
    public double getRoiRadius() {
        if (roiRadius <= 0) roiRadius = Math.max(0.5, presentationRadius(presentationCenter()));
        return roiRadius;
    }

    // ========================================
    // IPartAssembly 接口实现
    // ========================================

    @Override
    public UUID getAssemblyId() {
        return this.uuid;
    }

    @Override
    public String getAssemblyName() {
        return this.name;
    }

    @Override
    public void setAssemblyName(String name) {
        this.name = name;
    }

    @Override
    public float getTotalMass() {
        return this.totalMass;
    }

    @Override
    public void onPartDamage(AbstractPart<?> part, float damage) {
        this.applyVehicleDamage(damage);
    }

    /**
     * 服务端主线程按本批命中的伤害总量扣车体 HP，同时保留第一笔跨零的命中作为唯一责任来源。
     * 分裂、结构上限重算、无上下文伤害与其他写 HP 的路径不使用本入口。
     *
     * @param part 通告此批命中的部件
     * @param hits 本批按结算顺序排列的命中，每笔含折算后的车体伤害
     */
    @Override
    public void onPartDamage(AbstractPart<?> part, List<SubPartHitDamage> hits) {
        if (level.isClientSide() || isRemoved || isDestroyed()) return;
        float oldHp = getHp();
        float total = 0f;
        SubPartHitDamage fatalHit = null;
        for (SubPartHitDamage hit : hits) {
            VehicleRoiManager.hit(RewardManager.damagePlayer(hit.ctx()), this);
            total += hit.vehicleDamage();
            if (fatalHit == null && oldHp > 0f && total >= oldHp) fatalHit = hit;
        }
        if (total > 0f) onPartDamage(part, total);
        if (fatalHit == null || getHp() > 0f) return;
        // 分裂残件不是整车：直接返回，只保留命中与部件战果。
        if (splitFragment) return;
        // 枪击击杀事件：伤害是入队结算的，命中瞬间判不出致命那一发，只有这里知道是谁打穿的
        if (TaczCompat.isLoaded()) TaczGunKill.postVehicleKill(this, fatalHit);
        var player = RewardManager.damagePlayer(fatalHit.ctx());
        if (player == null) return;
        int target = player.level() == level ? fatalHit.part().rootSubPart.getId() : PlayerReward.NO_TARGET;
        RewardManager.report(player, new VehicleDestroyReward(RewardScoring.vehicleDestroy(), target));
    }

    @Override
    public void connect(AbstractConnector connector1, AbstractConnector connector2, @Nullable AbstractPart<?> candidate) {
        if (candidate != null && !(candidate instanceof RegularPart)) throw new IllegalArgumentException("Vehicle requires RegularPart");
        RegularPart newPart = (RegularPart) candidate;
        this.attachConnector(connector1, connector2, newPart);
    }

    @Override
    public void disconnect(AbstractConnector connector) {
        this.detachConnector(connector);
    }

    @Override
    public void activatePhysics() {
        this.activate();
    }

    /**
     * 一次性动画事件广播给本载具的每个部件，是 {@code global} 事件地址的宿主实现。
     *
     * <p>点击与拓扑变化都在主线程，遍历 {@link #partMap} 的同时不会有别的线程拆装部件；
     * 没有对应动画控制器的部件会忽略未知事件，因此不需要按型号筛选。</p>
     */
    @Override
    public void broadcastInteractionEvent(String eventName) {
        for (RegularPart part : partMap.values()) {
            part.triggerInteractionEvent(eventName);
        }
    }

    // ==================== Target 接口实现 ====================

    /** 载具目标使用装配体 UUID 在接收端解析。 */
    @Override
    public TargetType<VehicleCore, TargetTypes.VehicleIdentity> type() {
        return TargetTypes.VEHICLE;
    }

    @Override
    public Component label() {
        return Component.literal(name);
    }

    /**
     * 真值点取形心：{@link #position} 每 tick 由各零件根子部件位置取均值写入，
     * 读档与分裂时同样赋值；上一 tick 的值在 {@link #oldPosition} 里，两者按系数插值。
     *
     * <p>那些「根子部件位置」取自
     * {@link io.github.sweetzonzi.machine_max.common.mech.DestroyableObject#getPresentationPosition()}：
     * 客户端因此与可见模型同一条时间轴（瞄准的目标点落在你看到的位置上），服务端没有呈现缓冲，
     * 取到的就是真实形心。
     *
     * <p>系数到 1 时直接返回当前值，避免 {@code a + (b - a) * 1} 的浮点误差让逐 tick 的调用方
     * 拿到与 {@link #getPosition()} 差一个 ulp 的点。</p>
     */
    @Override
    public Vec3 point(Number partialTick) {
        return partialTick.doubleValue() >= 1.0
                ? position
                : oldPosition.lerp(position, partialTick.doubleValue());
    }

    @Override
    public boolean isLockable() {
        return !isDestroyed() && !isRemoved;
    }

    /**
     * 按全车碰撞几何投影到参考根子零件的局部轴，再计算有向包围盒的特征尺寸。
     *
     * <p>参考根取部件设计质量最大的普通部件的根子零件，质量相同时取部件 UUID 字符串序
     * 最小者；选择不读取位姿，因此整车整体旋转时局部尺寸与观察方向分量保持同值。各子零件
     * 当前朝向参与求包络，炮塔转动会改变整车轮廓。只读取主线程当前物理同步位姿与已构建的
     * 物理碰撞形状，不读取客户端渲染剔除盒。</p>
     *
     * @param toViewer 从目标指向观察视点的世界方向，允许未归一化
     * @return 投影轮廓面积的平方根，单位为格；无有效几何或方向时为 {@code 0}
     */
    @Override
    public double visualExtent(Vec3 toViewer) {
        if (toViewer == null) return 0.0;
        SubPart reference = findVisualReferenceSubPart();
        if (reference == null) return 0.0;
        Quaternionf referenceRotation = reference.getPresentationRotation();
        Quaternion inverseReference = SparkMathKt.toBQuaternion(referenceRotation).inverse();
        Vec3 referencePosition = reference.getPresentationPosition();
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        boolean found = false;
        for (RegularPart part : partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                if (subPart.isRemoved || subPart.collisionShape == null) continue;
                Quaternion relativeBody = inverseReference.mult(
                        SparkMathKt.toBQuaternion(subPart.getPresentationRotation()));
                Matrix3f relativeAxes = relativeBody.toRotationMatrix();
                Vec3 subPartPosition = subPart.getPresentationPosition();
                Vector3f relativePosition = relativeAxes.mult(new Vector3f(
                        (float) (subPartPosition.x - referencePosition.x),
                        (float) (subPartPosition.y - referencePosition.y),
                        (float) (subPartPosition.z - referencePosition.z)), new Vector3f());
                for (ChildCollisionShape child : subPart.collisionShape.listChildren()) {
                    Vector3f relativeOffset = relativeAxes.mult(
                            child.copyOffset(new Vector3f()), new Vector3f());
                    relativeOffset.addLocal(relativePosition);
                    Quaternion childRotation = child.copyRotation(new Quaternion());
                    Quaternion relativeRotation = relativeBody.mult(childRotation);
                    BoundingBox box = new BoundingBox();
                    child.getShape().boundingBoxWithoutRecalculate(
                            relativeOffset, relativeRotation.toRotationMatrix(), box);
                    Vector3f min = box.getMin(new Vector3f());
                    Vector3f max = box.getMax(new Vector3f());
                    if (!finiteBounds(min) || !finiteBounds(max)) continue;
                    minX = Math.min(minX, min.x);
                    minY = Math.min(minY, min.y);
                    minZ = Math.min(minZ, min.z);
                    maxX = Math.max(maxX, max.x);
                    maxY = Math.max(maxY, max.y);
                    maxZ = Math.max(maxZ, max.z);
                    found = true;
                }
            }
        }
        if (!found) return 0.0;
        return TargetAcquisition.orientedBoxExtent(
                maxX - minX, maxY - minY, maxZ - minZ, toViewer, referenceRotation);
    }

    /**
     * 按既有设计质量顺序选取决定整车局部轴与体素朝向的参考根子零件。
     *
     * @return 可用的参考根子零件；没有已保留的根子零件时为 {@code null}
     */
    @Nullable
    private SubPart findVisualReferenceSubPart() {
        RegularPart selected = null;
        for (RegularPart part : partMap.values()) {
            SubPart root = part.rootSubPart;
            if (root == null || root.isRemoved) continue;
            if (selected == null || part.totalMass > selected.totalMass
                    || (part.totalMass == selected.totalMass
                    && part.uuid.toString().compareTo(selected.uuid.toString()) < 0)) {
                selected = part;
            }
        }
        return selected == null ? null : selected.rootSubPart;
    }

    private static boolean finiteBounds(Vector3f vector) {
        return Float.isFinite(vector.x) && Float.isFinite(vector.y) && Float.isFinite(vector.z);
    }

    // ==================== 座位查找 API ====================

    /**
     * 获取载具上所有 {@link AbstractControllableSubsystem} 实例（含 SeatSubsystem 和其他可控子系统）。
     */
    public List<AbstractControllableSubsystem> getAllControllableSubsystems() {
        return subSystemController.getAllSubsystems().stream()
                .filter(s -> s instanceof AbstractControllableSubsystem)
                .map(s -> (AbstractControllableSubsystem) s)
                .collect(Collectors.toList());
    }

    /**
     * 获取载具上所有 {@link SeatSubsystem}（座位）。
     *
     * <p>顺序只由结构决定：<b>部件 UUID 升序 → 子零件声明序 → 子系统声明序</b>。这个顺序不读位姿、
     * 不读名字、不读会话计数器，因此炮塔转动、悬挂起伏都改变不了编号；存档恢复后 UUID 不变，
     * 编号也不变。用同一份蓝图重新放置会生成新 UUID，编号可能变——编号只承诺“同一台载具在其
     * 生命周期内稳定”。</p>
     */
    public List<SeatSubsystem> getAllSeats() {
        List<UUID> partIds = new ArrayList<>(partMap.keySet());
        Collections.sort(partIds);
        List<SeatSubsystem> seats = new ArrayList<>();
        for (UUID partId : partIds) {
            RegularPart part = partMap.get(partId);
            if (part == null) continue;
            for (SubPart subPart : part.subParts.values()) {
                for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                    if (subsystem instanceof SeatSubsystem seat) seats.add(seat);
                }
            }
        }
        return seats;
    }

    /**
     * 载具是否有任何已占用座位。
     *
     * <p>占用位由服务端权威维护并同步到客户端，可供撬棍提示与服务端操作门禁共用。</p>
     */
    public boolean hasOccupiedSeats() {
        for (AbstractSubsystem subsystem : subSystemController.getAllSubsystems()) {
            if (subsystem instanceof SeatSubsystem seat && seat.isOccupied()) return true;
        }
        return false;
    }

    /**
     * 获取载具上所有未被占用的座位，顺序同 {@link #getAllSeats()}。
     */
    public List<SeatSubsystem> getEmptySeats() {
        return getAllSeats().stream().filter(seat -> !seat.isOccupied()).toList();
    }

    /**
     * 获取载具上第一个未被占用的座位，没有则返回 null。
     */
    @Nullable
    public SeatSubsystem getFirstEmptySeat() {
        for (SeatSubsystem seat : getAllSeats()) {
            if (!seat.isOccupied()) return seat;
        }
        return null;
    }

    /**
     * 获取载具上第一个座位（无论是否被占用），没有则返回 null。
     */
    @Nullable
    public SeatSubsystem getFirstSeat() {
        List<SeatSubsystem> seats = getAllSeats();
        return seats.isEmpty() ? null : seats.getFirst();
    }

    /**
     * 按 {@link #getAllSeats()} 的顺序回绕一圈找下一个可换入的座位，跳过自身与不可用座位。
     *
     * @param from    当前座位；不在本装配体座位表里时返回 null
     * @param forward true 顺向、false 逆向
     * @return 目标座位；没有其它可用座位时返回 null
     */
    @Nullable
    public SeatSubsystem nextSeat(SeatSubsystem from, boolean forward) {
        List<SeatSubsystem> seats = getAllSeats();
        int index = seats.indexOf(from);
        if (index < 0 || seats.size() < 2) return null;
        int direction = forward ? 1 : -1;
        for (int step = 1; step < seats.size(); step++) {
            SeatSubsystem candidate = seats.get(Math.floorMod(index + step * direction, seats.size()));
            if (candidate != from && candidate.isAvailable()) return candidate;
        }
        return null;
    }
}
