package io.github.sweetzonzi.machine_max.common.mech;

import com.jme3.bullet.RotaryGraph;
import com.jme3.bullet.PhysicsTickListener;
import com.jme3.bullet.PhysicsSpace;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWorld;

import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.network.payload.SimulationScalePayload;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.event.PhysicsLevelInitEvent;
import cn.solarmoon.spark_core.event.PhysicsInputEvent;
import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent;
import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.SolverMode;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileManager;
import io.github.sweetzonzi.machine_max.common.mech.part.data.SubPartData;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.grab.GrabManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPartImpulse;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionPostSettlement;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.common.visual.VisualEffectHelper;
import io.github.sweetzonzi.machine_max.network.payload.assembly.ClientRequestVehicleDataPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.TrackLinkSyncPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleActivityPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleAssemblySyncPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleCreatePayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleRemovePayload;
import io.github.sweetzonzi.machine_max.util.ChunkHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

@EventBusSubscriber(modid = MachineMax.MOD_ID)
public class ObjectManager {
    private static final Map<Level, VehicleDrives> drives = new ConcurrentHashMap<>();

    /**
     * 物理线程查询本维度的轴系和本步读数。服务端需要旋转约束扩展。
     * @param level 游戏维度
     * @return 服务端动力图，在客户端和无扩展的世界返回 null
     */
    public static PowertrainWorld powertrain(Level level) {
        var drive = drives.get(level);
        return drive == null ? null : drive.world;
    }

    // Spark 的 Pre 事件后还会执行拆装任务。排在 PhysicsLevel 后的监听器才能看到最终关节。
    private static final class VehicleDrives implements PhysicsTickListener {
        final PowertrainWorld world;
        final ArrayList<SubsystemController> owners = new ArrayList<>();
        boolean pending;

        VehicleDrives(PhysicsSpace space) {
            world = new PowertrainWorld(space);
            space.addTickListener(this);
        }

        @Override
        public void prePhysicsTick(PhysicsSpace space, float dt) {
            world.submitVehicles(owners, dt);
            pending = true;
        }

        void finish() {
            if (pending) {
                pending = false;
                world.finish();
            }
        }

        @Override
        public void physicsTick(PhysicsSpace space, float dt) {
            // 卸载与 Post 相交时，也要完成已预留电量的结算。
            finish();
        }
    }

    private static final Map<Level, Map<UUID, VehicleCore>> levelVehicles = new ConcurrentHashMap<>();
    // 服务端主线程：区块待办必须等维度载具读档完成，空存档也算就绪。
    private static final Set<ServerLevel> loadedVehicleLevels = new HashSet<>();
    private static final Map<Level, Map<UUID, VehicleCore>> activeVehicles = new ConcurrentHashMap<>();
    private static final Map<VehicleCore, CompletableFuture<Boolean>> vehicleOperations = new ConcurrentHashMap<>();
    private static final Map<VehicleCore, ClientActivityRequest> clientActivityRequests = new ConcurrentHashMap<>();
    private record ClientActivityRequest(boolean active) {}
    private static final Set<Level> closedLevels = Collections.newSetFromMap(Collections.synchronizedMap(new WeakHashMap<>()));
    public static final Map<Level, Map<Integer, DestroyableObject>> levelDestroyableObjects = new ConcurrentHashMap<>();
    public static final Map<Level, ProjectileManager> levelProjectileManagers = new ConcurrentHashMap<>();
    /** 每个 Level 的碰撞结算器。物理线程结算冲量，主线程消费车辙样本，维度卸载时释放。 */
    public static final Map<Level, CollisionPostSettlement> levelCollisionSettlements = new ConcurrentHashMap<>();
    /**
     * 每 Level 本轮零件结算累积的物理冲量命令。
     *
     * <p>只由主线程写入与清空；同一 Level 的全部零件结算完成后取出不可变快照并以
     * {@code PPhase.PRE} 统一发布。失效约束的 {@code PPhase.ALL} 移除任务在结算过程中已先提交，
     * 物理侧在受控边界按 {@code ALL → PRE} 承接本批命令。</p>
     */
    private static final Map<Level, List<SubPartImpulse>> levelImpulses = new ConcurrentHashMap<>();

    private static final Map<UUID, VehicleCore> serverAllVehicles = HashMap.newHashMap(64);
    public static final Map<UUID, VehicleCore> clientAllVehicles = HashMap.newHashMap(64);
    public static final Map<UUID, VehicleCore> serverVehiclesToAdd = new HashMap<>();
    public static final Map<UUID, VehicleCore> clientVehiclesToAdd = new HashMap<>();

    public static void addDestroyableObject(DestroyableObject object) {
        Level level = object.level;
        levelDestroyableObjects.computeIfAbsent(level, k -> new ConcurrentHashMap<>()).put(object.getId(), object);
    }

    public static ProjectileManager getOrCreateProjectileManager(Level level) {
        return levelProjectileManagers.computeIfAbsent(level, ProjectileManager::new);
    }

    /**
     * 取（必要时创建）该 Level 的碰撞 Post 结算器。
     *
     * @param level 目标维度
     * @return 该维度的结算器；同一维度始终返回同一实例
     */
    public static CollisionPostSettlement collisionSettlement(Level level) {
        return levelCollisionSettlements.computeIfAbsent(level, CollisionPostSettlement::new);
    }

    /** 注销传入实例；同 ID 的另一个对象可能仍在使用该同步地址。 */
    public static void removeDestroyableObject(DestroyableObject object) {
        var objects = levelDestroyableObjects.get(object.level);
        if (objects != null) objects.remove(object.getId(), object);
    }

    public static void removeDestroyableObject(Level level, int id) {
        if (levelDestroyableObjects.containsKey(level)) {
            levelDestroyableObjects.get(level).remove(id);
        } else {
            MachineMax.LOGGER.warn("尝试从维度{}中移除不存在的DestroyableObject: {}", level.dimension().location(), id);
        }
    }

    @Nullable
    public static DestroyableObject getDestroyableObject(Level level, int id) {
        if (levelDestroyableObjects.containsKey(level)) {
            return levelDestroyableObjects.get(level).get(id);
        } else return null;
    }

    public static void initVehicle(VehicleCore vehicle){
        if (vehicle.level.isClientSide()){
            clientVehiclesToAdd.put(vehicle.getUuid(), vehicle);
        } else serverVehiclesToAdd.put(vehicle.getUuid(), vehicle);
    }

    /**
     * 丢弃客户端侧的全部载具实例，包括尚未挂入维度的暂存实例。
     *
     * <p>清除旧世界的索引和挂摘请求；新世界的载具由服务端逐车登记，收到激活通知后才挂入。</p>
     *
     * <p>调用线程：主线程（客户端）。</p>
     */
    public static void clearClientVehicleCache() {
        for (Level level : List.copyOf(levelVehicles.keySet())) {
            if (level.isClientSide()) clearClientVehicleCache(level);
        }
        clientVehiclesToAdd.clear();
    }

    /**
     * 客户端主线程：清理指定世界的载具索引和表现，并作废待执行的摘挂请求。
     *
     * @param level 待清理的客户端世界
     */
    private static void clearClientVehicleCache(Level level) {
        activeVehicles.remove(level);
        var vehicles = levelVehicles.remove(level);
        if (vehicles != null) for (VehicleCore vehicle : vehicles.values()) {
            vehicle.removeActorEntity();
            clientActivityRequests.remove(vehicle);
            clientAllVehicles.remove(vehicle.uuid, vehicle);
            vehicle.stopClientActivity();
            vehicle.partMap.values().forEach(part -> part.subParts.values().forEach(ObjectManager::removeDestroyableObject));
        }
        clientVehiclesToAdd.values().removeIf(vehicle -> vehicle.level == level);
    }

    /**
     * 主线程：登记载具并请求激活。服务端登记后保存快照，并向同维度玩家发送创建包。
     *
     * @param vehicle 待登记的载具实例
     * @return 本次成功登记时为 {@code true}；不等待物理挂入完成
     */
    public static boolean addVehicle(VehicleCore vehicle) {
        if (vehicle.level instanceof ServerLevel level) {
            if (!registerVehicle(vehicle)) return false;
            saveVehicles(level);
            PacketDistributor.sendToPlayersInDimension(level, registration(level, new VehicleData(vehicle)));
            activateVehicle(vehicle).whenComplete((success, error) -> {
                if (error != null) MachineMax.LOGGER.error("载具 {} 挂入失败，保留登记和存档", vehicle.uuid, error);
            });
            return true;
        }
        if (!registerClientVehicle(vehicle)) return false;
        setClientVehicleActive(vehicle, true);
        return true;
    }

    /**
     * 客户端主线程：按结构数据登记副本和子零件 ID，不挂入物理世界。
     * 同一世界已登记该 UUID 时保留现有实例。
     *
     * @param level 接收载具的客户端世界
     * @param data 载具结构和身份数据
     */
    public static void registerClientVehicle(Level level, VehicleData data) {
        if (!level.isClientSide() || closedLevels.contains(level)
                || levelVehicles.getOrDefault(level, Map.of()).containsKey(data.getUuid())) return;
        registerClientVehicle(new VehicleCore(level, data, PartRestoreMode.FULL_STATE));
    }

    private static boolean registerClientVehicle(VehicleCore vehicle) {
        if (vehicle.isRemoved || closedLevels.contains(vehicle.level) || isVehicleRegistered(vehicle)) return false;
        publishRegistration(vehicle);
        return true;
    }

    /** 主线程：只登记服务端实例及子零件 ID，不挂物理、不广播。返回是否新登记。 */
    public static boolean registerVehicle(VehicleCore vehicle) {
        if (!acceptsVehicleOperation(vehicle) || serverAllVehicles.containsKey(vehicle.uuid)) return false;
        publishRegistration(vehicle);
        return true;
    }

    /**
     * 主线程：把载具和子零件写入总表、UUID 与子零件 ID 索引，不改变活跃资格。
     *
     * @param vehicle 已通过登记检查的载具实例
     */
    private static void publishRegistration(VehicleCore vehicle) {
        levelVehicles.computeIfAbsent(vehicle.level, k -> new ConcurrentHashMap<>()).put(vehicle.uuid, vehicle);
        if (vehicle.level.isClientSide()) {
            clientAllVehicles.put(vehicle.uuid, vehicle);
            clientVehiclesToAdd.remove(vehicle.uuid, vehicle);
        } else {
            serverAllVehicles.put(vehicle.uuid, vehicle);
            serverVehiclesToAdd.remove(vehicle.uuid, vehicle);
        }
        vehicle.partMap.values().forEach(part -> part.subParts.values().forEach(ObjectManager::addDestroyableObject));
    }

    /** 任意线程：查总表中的已登记实例，不含构造暂存。 */
    public static boolean isVehicleRegistered(VehicleCore vehicle) {
        return levelVehicles.getOrDefault(vehicle.level, Map.of()).get(vehicle.uuid) == vehicle;
    }

    /**
     * 任意线程：查询载具实例所属世界的本端活跃表。
     *
     * @param vehicle 待查询的载具实例
     * @return 表中保存的正是该实例时为 {@code true}
     */
    public static boolean isVehicleActive(VehicleCore vehicle) {
        return runningVehicles(vehicle.level).get(vehicle.uuid) == vehicle;
    }

    /** 任意线程：交互另要求没有进行中的摘挂操作；忙碌标记不直接公开。 */
    public static boolean canInteractWithVehicle(VehicleCore vehicle) {
        return isVehicleActive(vehicle) && !vehicleOperations.containsKey(vehicle);
    }

    /** 任意线程：通用对象保留自己的运行规则，归属载具的子零件服从活跃表。 */
    public static boolean canTickObject(DestroyableObject object) {
        return !object.isRemoved && (!(object instanceof SubPart subPart)
                || !(subPart.part.assembly instanceof VehicleCore vehicle) || isVehicleActive(vehicle));
    }

    /** 任意线程：按对象 ID 寻址的业务入口也要检查载具交互资格。 */
    public static boolean canInteractWithObject(DestroyableObject object) {
        return object != null && !object.isRemoved && (!(object instanceof SubPart subPart)
                || !(subPart.part.assembly instanceof VehicleCore vehicle) || canInteractWithVehicle(vehicle));
    }

    /** 查询已登记载具的只读快照，供客户端目标枚举等不改变表的调用方使用。 */
    public static Collection<VehicleCore> registeredVehicles(Level level) {
        return List.copyOf(levelVehicles.getOrDefault(level, Map.of()).values());
    }

    /** 主线程遍历已登记载具，不创建集合快照。回调期间不要修改载具登记表。 */
    public static void forEachRegisteredVehicle(Level level, Consumer<? super VehicleCore> action) {
        levelVehicles.getOrDefault(level, Map.of()).values().forEach(action);
    }

    /** 仅供管理器调度读取，不向外暴露可写的活跃表。 */
    private static Map<UUID, VehicleCore> runningVehicles(Level level) {
        return activeVehicles.getOrDefault(level, Map.of());
    }

    /**
     * 客户端主线程：请求摘挂本地副本，不回传，也不改变登记状态。
     * 未登记的 UUID 直接忽略。
     *
     * @param level 接收通知的客户端世界
     * @param uuid 该世界中已登记载具的 UUID
     * @param active {@code true} 表示请求挂入，{@code false} 表示请求摘除
     */
    public static void setClientVehicleActive(Level level, UUID uuid, boolean active) {
        if (!level.isClientSide()) return;
        VehicleCore vehicle = levelVehicles.getOrDefault(level, Map.of()).get(uuid);
        if (vehicle != null) setClientVehicleActive(vehicle, active);
    }

    private static void setClientVehicleActive(VehicleCore vehicle, boolean active) {
        var level = vehicle.level;
        if (!isVehicleRegistered(vehicle) || closedLevels.contains(level)) return;
        if (active && isVehicleActive(vehicle) && !clientActivityRequests.containsKey(vehicle)) return;
        var request = new ClientActivityRequest(active);
        clientActivityRequests.put(vehicle, request);
        if (active) {
            vehicle.prepareClientPhysicsAttachment();
        } else {
            removeActiveVehicle(vehicle);
            var subsystems = vehicle.getSubsystemController();
            // 停用后不再执行载具 tick，在收尾前应用仍留在缓冲中的服务端增量。
            subsystems.applyPendingValues();
            subsystems.onAssemblyDeactivating();
            vehicle.stopClientActivity();
        }

        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
            if (!isCurrentClientRequest(vehicle, request)) return null;
            boolean attached = false;
            try {
                if (active) {
                    vehicle.attachToWorld();
                    attached = true;
                } else vehicle.detachFromWorld();
            } catch (RuntimeException error) {
                if (active) {
                    try {
                        vehicle.detachFromWorld();
                    } catch (RuntimeException rollback) {
                        error.addSuppressed(rollback);
                    }
                }
                MachineMax.LOGGER.error("客户端载具 {} 摘挂失败", vehicle.uuid, error);
            }
            boolean publish = attached;
            Minecraft.getInstance().execute(() -> {
                if (!isCurrentClientRequest(vehicle, request)) return;
                if (publish) putActiveVehicle(vehicle);
                clientActivityRequests.remove(vehicle, request);
            });
            return null;
        });
    }

    private static boolean isCurrentClientRequest(VehicleCore vehicle, ClientActivityRequest request) {
        return clientActivityRequests.get(vehicle) == request && !closedLevels.contains(vehicle.level)
                && !vehicle.isRemoved && isVehicleRegistered(vehicle);
    }

    private static void putActiveVehicle(VehicleCore vehicle) {
        activeVehicles.computeIfAbsent(vehicle.level, k -> new ConcurrentHashMap<>()).put(vehicle.uuid, vehicle);
    }

    private static void removeActiveVehicle(VehicleCore vehicle) {
        var vehicles = activeVehicles.get(vehicle.level);
        if (vehicles != null) vehicles.remove(vehicle.uuid, vehicle);
    }

    /** 服务端主线程：判断该实例是否允许发起新的生命周期操作。 */
    private static boolean acceptsVehicleOperation(VehicleCore vehicle) {
        return vehicle.level instanceof ServerLevel level && level.getServer().isSameThread()
                && level.getServer().isRunning() && !closedLevels.contains(level)
                && !vehicle.isRemoved && !vehicleOperations.containsKey(vehicle);
    }

    /** 服务端主线程：请求挂入；成功后才入活跃表，忙或未登记时拒绝。不得在主线程等待。 */
    public static CompletionStage<Boolean> activateVehicle(VehicleCore vehicle) {
        return changeVehicleActivity(vehicle, true);
    }

    /** 服务端主线程：结束交互并请求摘除；总表和 ID 不变。不得在主线程等待。 */
    public static CompletionStage<Boolean> deactivateVehicle(VehicleCore vehicle) {
        return changeVehicleActivity(vehicle, false);
    }

    /** 服务端主线程：同车最多一个请求；物理事务和回滚均由同一个 ALL 任务执行。 */
    private static CompletionStage<Boolean> changeVehicleActivity(VehicleCore vehicle, boolean activate) {
        if (!acceptsVehicleOperation(vehicle) || !isVehicleRegistered(vehicle)) return CompletableFuture.completedFuture(false);
        if (isVehicleActive(vehicle) == activate && vehicle.isPhysicsAttached() == activate) return CompletableFuture.completedFuture(true);
        var level = (ServerLevel) vehicle.level;
        var result = new CompletableFuture<Boolean>();
        vehicleOperations.put(vehicle, result);
        try {
            if (activate) vehicle.preparePhysicsAttachment();
            else if (isVehicleActive(vehicle)) endVehicleActivity(vehicle, true);
            SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
                if (closedLevels.contains(level)) return null;
                RuntimeException failure = null;
                try {
                    if (activate) vehicle.attachToWorld();
                    else vehicle.detachFromWorld();
                } catch (RuntimeException error) {
                    failure = error;
                    try {
                        if (activate) vehicle.detachFromWorld();
                        else vehicle.attachToWorld();
                    } catch (RuntimeException rollback) {
                        error.addSuppressed(rollback);
                        vehicle.setTransferredPhysicsAttached(false);
                    }
                }
                var error = failure;
                level.getServer().execute(() -> finishVehicleActivity(vehicle, result, activate, error));
                return null;
            });
        } catch (RuntimeException error) {
            finishVehicleActivity(vehicle, result, activate, error);
        }
        return result;
    }

    /** 服务端主线程：先清交互与可选收尾同步，再撤掉活跃资格。 */
    private static void endVehicleActivity(VehicleCore vehicle, boolean flush) {
        vehicle.getSubsystemController().onAssemblyDeactivating();
        var grabs = GrabManager.getIfPresent(vehicle.level);
        if (grabs != null) grabs.releaseVehicle(vehicle);
        if (flush) vehicle.getSubsystemController().flushSync(vehicle.uuid);
        VehicleRoiManager.forget(vehicle, flush);
        removeActiveVehicle(vehicle);
        vehicle.getAssemblyGeometry().invalidate();
    }

    /** 服务端主线程：旧结果或已卸载的 Level 不得重新入表；提交后才允许下一请求。 */
    private static void finishVehicleActivity(VehicleCore vehicle, CompletableFuture<Boolean> result, boolean activate,
                                              @Nullable RuntimeException error) {
        if (vehicleOperations.get(vehicle) != result) return;
        var level = (ServerLevel) vehicle.level;
        boolean valid = !closedLevels.contains(level) && isVehicleRegistered(vehicle);
        try {
            if (valid && vehicle.isPhysicsAttached() && (!activate || error == null)) {
                vehicle.getSyncPoses().invalidate();
                putActiveVehicle(vehicle);
            } else if (valid) vehicle.releaseVehicleHeldChunks();
            // 本轮结算后由 ROI 按观察者建立订阅，服务端挂入本身不向客户端授予活跃资格。
        } catch (RuntimeException commitError) {
            if (error == null) error = commitError;
            else error.addSuppressed(commitError);
        } finally {
            vehicleOperations.remove(vehicle, result);
        }
        if (error != null) result.completeExceptionally(error);
        else result.complete(valid);
    }

    /**
     * 服务端主线程：给已登记该车的客户端发送完整运行状态，再通知副本挂入。
     * 不向其他维度的玩家补发，也不补发非活跃载具。
     *
     * @param vehicle 待补发的载具实例
     * @param player 已收到该车登记数据的接收者
     */
    public static void pushVehicleRuntimeState(VehicleCore vehicle, ServerPlayer player) {
        if (!isVehicleActive(vehicle) || !VehicleRoiManager.tracking(player, vehicle)) return;
        sendClientActivation(vehicle, payload -> PacketDistributor.sendToPlayer(player, payload));
    }

    /**
     * 服务端主线程：用各类状态包发送完整运行状态，最后发送挂入通知。
     *
     * @param vehicle 已激活且已向接收者登记的载具
     * @param send 按调用顺序向本次接收者发送载荷的操作
     */
    private static void sendClientActivation(VehicleCore vehicle, Consumer<CustomPacketPayload> send) {
        var state = VehicleAssemblySyncPayload.snapshot(vehicle);
        var subsystems = vehicle.getSubsystemController().snapshotSyncedValues(vehicle.getAssemblyId());
        var tracks = new TrackLinkSyncPayload(vehicle.uuid, vehicle.trackLinkData());
        send.accept(state);
        if (subsystems != null) send.accept(subsystems);
        send.accept(tracks);
        send.accept(new VehicleActivityPayload(vehicle.level.dimension(), vehicle.uuid, true));
    }

    /**
     * 给单个玩家补发本维度已跟踪载具的运行状态与挂入通知。
     * 调用前先发送登记包，使客户端能按载具 UUID 和子零件 ID 找到对象。
     * <p>
     * <b>调用线程：</b>主线程（服务端）。
     *
     * @param level  载具所在维度
     * @param player 接收方
     */
    public static void pushVehicleRuntimeState(Level level, ServerPlayer player) {
        if (level.isClientSide()) return;
        for (VehicleCore vehicle : runningVehicles(level).values()) {
            pushVehicleRuntimeState(vehicle, player);
        }
    }

    /**
     * 主线程：登记分裂出的载具。服务端提交继承的物理挂入状态；客户端按源车的本地活跃状态或待执行请求处理。
     *
     * @param vehicle 分裂产生并持有转移部件的载具
     * @param source 分裂前的源载具，供客户端查询本地摘挂状态
     */
    public static void addSpiltVehicle(VehicleCore vehicle, VehicleCore source) {
        if (!vehicle.level.isClientSide()) {
            if (!registerVehicle(vehicle)) throw new IllegalStateException("Cannot register split vehicle " + vehicle.uuid);
            vehicle.setTransferredPhysicsAttached(true);
            putActiveVehicle(vehicle);
            VehicleRoiManager.inherit(source, vehicle);
        } else {
            if (!registerClientVehicle(vehicle)) return;
            var request = clientActivityRequests.get(source);
            if (request != null) setClientVehicleActive(vehicle, request.active());
            else if (isVehicleActive(source)) {
                vehicle.setTransferredPhysicsAttached(true);
                putActiveVehicle(vehicle);
            }
        }
    }

    /**
     * 从载具管理器中移除VehicleCore
     * 并将载具从相应维度移除
     *
     * @param vehicle 载具核心
     */
    public static boolean removeVehicle(VehicleCore vehicle) {
        return removeVehicle(vehicle, true);
    }

    /** 主线程：提交永久移除并发删除包；收纳和管理清理传 false，不生成库存掉落。 */
    public static boolean removeVehicle(VehicleCore vehicle, boolean dropItems) {
        if (!isVehicleRegistered(vehicle)) return false;
        if (vehicle.level instanceof ServerLevel level) {
            if (!acceptsVehicleOperation(vehicle)) return false;
            var operation = new CompletableFuture<Boolean>();
            vehicleOperations.put(vehicle, operation);
            try {
                if (isVehicleActive(vehicle)) endVehicleActivity(vehicle, false);
                commitUnregistration(vehicle, dropItems);
                saveVehicles(level);
                PacketDistributor.sendToPlayersInDimension(level, new VehicleRemovePayload(level.dimension(), vehicle.uuid));
            } finally {
                vehicleOperations.remove(vehicle, operation);
            }
        } else {
            clientActivityRequests.remove(vehicle);
            removeActiveVehicle(vehicle);
            levelVehicles.get(vehicle.level).remove(vehicle.uuid, vehicle);
            clientAllVehicles.remove(vehicle.uuid, vehicle);
            vehicle.isRemoved = true;
            vehicle.onRemoveFromLevel(false);
        }
        return true;
    }

    /** 服务端主线程：只注销非活跃载具并启动终止清理，不单独广播。 */
    public static boolean unregisterVehicle(VehicleCore vehicle) {
        if (!acceptsVehicleOperation(vehicle) || !isVehicleRegistered(vehicle) || isVehicleActive(vehicle)) return false;
        commitUnregistration(vehicle, true);
        return true;
    }

    /** 服务端主线程：移除总表与查询索引，再交付永久清理。 */
    private static void commitUnregistration(VehicleCore vehicle, boolean dropItems) {
        VehicleRoiManager.forget(vehicle, false);
        vehicle.isRemoved = true;
        vehicle.removeActorEntity();
        levelVehicles.get(vehicle.level).remove(vehicle.uuid, vehicle);
        serverAllVehicles.remove(vehicle.uuid, vehicle);
        vehicle.partMap.values().forEach(part -> part.subParts.values().forEach(ObjectManager::removeDestroyableObject));
        vehicle.onRemoveFromLevel(dropItems);
    }

    /**
     * 用于载具合并后的被吸收载具移除：
     * 仅从管理器注销，不销毁部件，不广播VehicleRemovePayload
     *
     * @param vehicle 被吸收载具
     * @return 是否成功移除
     */
    public static boolean removeMergedVehicle(VehicleCore vehicle) {
        if (vehicle == null) return false;
        if (!isVehicleRegistered(vehicle) || (!vehicle.level.isClientSide() && !acceptsVehicleOperation(vehicle))) return false;
        if (!vehicle.partMap.isEmpty() || !vehicle.getTopology().nodes().isEmpty()) {
            MachineMax.LOGGER.error("载具{}仍包含部件，拒绝按合并流程移除", vehicle.getUuid());
            return false;
        }

        Map<UUID, VehicleCore> vehiclesInLevel = levelVehicles.get(vehicle.level);
        if (vehiclesInLevel != null) vehiclesInLevel.remove(vehicle.uuid);
        removeActiveVehicle(vehicle);

        if (!vehicle.level.isClientSide()) {
            VehicleRoiManager.forget(vehicle, false);
            serverAllVehicles.remove(vehicle.getUuid());
            serverVehiclesToAdd.remove(vehicle.getUuid());
            saveVehicles((ServerLevel) vehicle.level);
        } else {
            clientActivityRequests.remove(vehicle);
            clientAllVehicles.remove(vehicle.getUuid());
            clientVehiclesToAdd.remove(vehicle.getUuid());
        }

        vehicle.isRemoved = true;
        vehicle.removeActorEntity();
        vehicle.setTransferredPhysicsAttached(false);
        vehicle.releaseVehicleHeldChunks();
        vehicle.subSystemController.discardUninitialized();
        return true;
    }

    /** 主线程：管理命令永久清理当前维度载具，不生成库存掉落。 */
    public static int removeAllVehiclesInLevel(Level level) {
        var vehicles = levelVehicles.getOrDefault(level, Map.of()).values();
        int i = 0;
        for (VehicleCore vehicle : new HashSet<>(vehicles)) {
            if (removeVehicle(vehicle, false)) i++;
        }
        return i;
    }

    @Nullable
    public static VehicleCore getVehicle(Level level, UUID uuid) {
        var vehicles = levelVehicles.getOrDefault(level, Map.of());
        VehicleCore vehicle = vehicles.get(uuid);
        if (vehicle == null) {
            if (level.isClientSide()) vehicle = clientVehiclesToAdd.get(uuid);
        }
        return vehicle;
    }

    /**
     * 客户端每 tick 推进一次本 Level 全部可毁对象的呈现位姿。
     *
     * <p><b>调用方是客户端 tick 的最前相位</b>（{@code ClientTickEvent.Pre}，早于
     * {@code ClientLevel#tickEntities}）。连接点、座位与渲染都读取 SubPart 呈现样对，
     * 因此推进必须早于实体 tick，否则这些消费者会与模型差一个 tick。</p>
     *
     * <p>不按「是不是投射物」分流：投射物的 {@code oldTransform}/{@code transform} 由
     * {@code ProjectileManager} 在 {@code preTick} 里整对重写（本地模拟，不参与网络延迟），
     * 因此这里写进去的值随后会被那一处覆盖，缓冲对它们只有空转的开销。</p>
     *
     * <p><b>调用线程：</b>客户端主线程。</p>
     *
     * @param mcLevel 目标维度
     */
    public static void advanceClientPresentation(Level mcLevel) {
        levelDestroyableObjects.computeIfAbsent(mcLevel, k -> new ConcurrentHashMap<>())
                .values()
                .forEach(object -> { if (canTickObject(object)) object.advancePresentationPose(); });
    }

    /**
     * 主线程在 Spark 交付 ALL/PRE 任务前准备投射物、载具及派生刚体。
     * @param event 每个维度每游戏刻一次的输入阶段
     */
    @SubscribeEvent
    public static void onPreTick(PhysicsInputEvent event) {
        Level mcLevel = event.getLevel();
        // 投射物管理器生命周期 Pre（含寿命递减 + 投射物 preTick）
        ProjectileManager pm = levelProjectileManagers.get(mcLevel);
        if (pm != null) {
            pm.preTick();
        }
        runningVehicles(mcLevel).values().forEach(vehicleCore -> {
            updateVehicleChunk(vehicleCore); // 先更新区块加载状态，确保 preTick 中 inLoadedChunk 已是最新值
            vehicleCore.preTick();
        });
        if (!mcLevel.isClientSide()) {
            registeredVehicles(mcLevel).forEach(VehicleCore::maintainActorEntity);
        }
        // 非投射物的 DestroyableObject preTick（投射物已由 pm.preTick 处理）
        levelDestroyableObjects.computeIfAbsent(mcLevel, k -> new ConcurrentHashMap<>()).values().forEach(obj -> {
            if (pm != null && pm.containsProjectile(obj.getId())) return;
            if (canTickObject(obj)) obj.preTick();
        });
    }

    /**
     * 主线程在业务查询前通知本维度的活跃载具，子零件遍历留到首次查询。
     * @param event 刚体和查询世界已同步的维度
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onSnapshotReady(PhysicsSnapshotReadyEvent event) {
        for (var vehicle : runningVehicles(event.getPhysicsLevel().getMcLevel()).values()) {
            vehicle.getAssemblyGeometry().invalidatePhysics();
        }
    }

    /**
     * 主线程完成本维度的载具结算，提交已验证的软地轨迹并更新投射物。
     *
     * @param event 逻辑世界本次 tick 的结束事件
     */
    @SubscribeEvent(priority = EventPriority.NORMAL)
    public static void onPostTick(LevelTickEvent.Post event) {
        Level mcLevel = event.getLevel();
        ProjectileManager pm = levelProjectileManagers.get(mcLevel);
        // 非投射物的 DestroyableObject postTick（投射物已由 pm.postTick 处理）
        levelDestroyableObjects.computeIfAbsent(mcLevel, k -> new ConcurrentHashMap<>()).values().forEach(obj -> {
            if (pm != null && pm.containsProjectile(obj.getId())) return;
            if (canTickObject(obj)) obj.postTick();
        });
        // 整车的伤害与结构变化均已结算。外部装配体在自己的宿主采样点收集子件。
        if (mcLevel instanceof ServerLevel serverLevel) {
            var settlement = levelCollisionSettlements.get(serverLevel);
            if (settlement != null) settlement.flushRuts(serverLevel);
            VehicleRoiManager.tick(serverLevel, runningVehicles(mcLevel));
        }
        // 投射物管理器生命周期 Post（含投射物 postTick + SoA → SynchedEntityData）
        if (pm != null) {
            pm.postTick();
        }
        // 本 Level 全部零件结算完成后统一发布本批物理冲量：A 零件产生冲量、B 零件随后打断连接时，
        // A 的冲量也要等 B 完成；失效约束的 ALL 任务已在结算过程中先提交
        publishImpulses(mcLevel);
    }

    /**
     * 把一条物理冲量命令收进本 Level 的主线程待发布列表。
     *
     * <p>调用方是零件统一结算阶段；本方法只登记，不投递物理任务。同一 Level 的全部零件结算完成后
     * 由 {@link #publishImpulses(Level)} 统一发布。</p>
     *
     * <p><b>调用线程：</b>主线程。</p>
     *
     * @param level    零件所在维度
     * @param impulse 本次命中产生的冲量命令
     */
    public static void queueImpulse(Level level, SubPartImpulse impulse) {
        levelImpulses.computeIfAbsent(level, k -> new ArrayList<>()).add(impulse);
    }

    /**
     * 统一发布本 Level 本轮结算累积的物理冲量。
     *
     * <p>取出待发布列表的不可变快照并清空主线程列表，然后把整批命令以单个 {@code PPhase.PRE}
     * 任务提交给物理侧。失效约束的移除任务是 {@code PPhase.ALL}，在结算过程中已经提交；
     * 物理侧在受控边界先处理 {@code ALL} 再处理 {@code PRE}，因此本批冲量不会推动已经失效的约束。</p>
     *
     * <p><b>调用线程：</b>主线程。物理线程只读取发布后的不可变快照。</p>
     *
     * @param level 目标维度
     */
    private static void publishImpulses(Level level) {
        List<SubPartImpulse> batch = levelImpulses.remove(level);
        if (batch == null || batch.isEmpty()) return;
        List<SubPartImpulse> snapshot = List.copyOf(batch);
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            for (SubPartImpulse impulse : snapshot) {
                impulse.apply();
            }
            return null;
        });
    }

    @SubscribeEvent
    public static void onPrePhysicsTick(PhysicsLevelTickEvent.Pre event) {
        Level mcLevel = event.getLevel().getMcLevel();
        // 碰撞结算器必须先开始新子步，再执行各载具的物理业务
        int tps = event.getLevel().getTps();
        double dt = tps > 0 ? 1d / tps : 0;
        collisionSettlement(mcLevel).beginStep((float) dt);
        var drive = drives.get(mcLevel);
        if (drive != null) drive.owners.clear();
        for (var vehicle : runningVehicles(mcLevel).values()) {
            if (!isVehicleActive(vehicle)) continue;
            vehicle.prePhysicsTick(dt);
            if (drive != null) drive.owners.add(vehicle.getSubsystemController());
        }
        ProjectileManager pm = levelProjectileManagers.get(mcLevel);
        // 非投射物的 DestroyableObject prePhysicsTick（投射物已由 pm.prePhysicsTick 处理）
        levelDestroyableObjects.computeIfAbsent(mcLevel, k -> new ConcurrentHashMap<>()).values().forEach(obj -> {
            if (pm != null && pm.containsProjectile(obj.getId())) return;
            if (canTickObject(obj)) obj.prePhysicsTick();
        });
        // 投射物管理器生命周期 PrePhysics（含投射物 prePhysicsTick + 质点批量积分碰撞）
        if (pm != null) {
            pm.prePhysicsTick(event.getLevel());
        }
    }

    @SubscribeEvent
    public static void onPostPhysicsTick(PhysicsLevelTickEvent.Post event) {
        Level mcLevel = event.getLevel().getMcLevel();
        // 先读轴系并结算本子步碰撞，再让载具和子系统消费结果
        var drive = drives.get(mcLevel);
        if (drive != null) drive.finish();
        collisionSettlement(mcLevel).settle(event.getLevel().getWorld());
        runningVehicles(mcLevel).values().forEach(vehicle -> {
            if (isVehicleActive(vehicle)) vehicle.postPhysicsTick();
        });
        ProjectileManager pm = levelProjectileManagers.get(mcLevel);
        // 非投射物的 DestroyableObject postPhysicsTick（投射物已由 pm.postPhysicsTick 处理）
        levelDestroyableObjects.computeIfAbsent(mcLevel, k -> new ConcurrentHashMap<>()).values().forEach(obj -> {
            if (pm != null && pm.containsProjectile(obj.getId())) return;
            if (canTickObject(obj)) obj.postPhysicsTick();
        });
        // 投射物管理器生命周期 PostPhysics（含投射物 postPhysicsTick → 刚体回写 SoA）
        if (pm != null) {
            pm.postPhysicsTick();
        }
    }

    private static void updateVehicleChunk(VehicleCore vehicle) {
        if (vehicle.isRemoved) return;
        Level level = vehicle.getLevel();// 获取载具所在的世界
        ChunkPos chunkPos = ChunkHelper.getChunkPos(vehicle.getPosition());// 使用ChunkHelper计算载具当前位置的区块坐标
        if (!vehicle.getOldChunkPos().equals(chunkPos)) {// 检查载具是否移动到了新的区块
            vehicle.setOldChunkPos(chunkPos);// 更新旧区块坐标为当前区块坐标
        }
        // 服务端：载具占用的物理区块已保活（不卸载），载具永远有地形支撑，始终视为 inLoadedChunk；
        // 客户端无 PhysicsChunkManager，仍以区块加载状态驱动
        if (level.isClientSide()) {
            vehicle.setInLoadedChunk(level.getChunkSource().hasChunk(chunkPos.x, chunkPos.z));
        } else {
            vehicle.setInLoadedChunk(true);
        }
    }

    /**
     * 按服务端内存里的载具现状生成一份载具数据集合。<br>
     * 每次调用都按当前状态重新序列化，因此结果反映的是"此刻"：部件树、连接器、
     * 子系统实例与子系统存档字段都取当前值。与 {@code LEVEL_VEHICLES} 里已有的内容无关，
     * 那份是上一次显式更新附件时的快照。
     * <p>
     * 两个用途都要求"此刻"：发给客户端的载具数据包必须与紧随其后的
     * {@link #pushVehicleRuntimeState(VehicleCore, ServerPlayer)} 描述同一棵部件树，
     * 否则同步值会寻址到客户端不存在（或已消失）的结构上；落盘同样用这份结果覆盖快照。
     * <p>
     * <b>调用线程：</b>主线程（服务端）。
     *
     * @param level 载具所在维度
     * @return 该维度当前全部载具的数据；维度内没有载具时为空集
     */
    public static Set<VehicleData> snapshotVehicles(Level level) {
        return captureVehicles(level, new HashSet<>());
    }

    private static Set<VehicleData> captureVehicles(Level level, Set<VehicleData> into) {
        for (VehicleCore vehicle : levelVehicles.getOrDefault(level, Map.of()).values()) {
            into.add(new VehicleData(vehicle));
        }
        return into;
    }

    /** 运行期维度附件记住宿主。刚解码的普通集合尚未入世，必须保持原样。 */
    private static final class LevelVehicles extends HashSet<VehicleData> {
        private final ServerLevel level;

        LevelVehicles(ServerLevel level) {
            this.level = level;
        }
    }

    /**
     * 维度附件在 LevelEvent.Save 之前写盘。编码时从登记表取现状，避免读档恢复已经打掉的膛内弹。
     * 关服封住新操作后登记表仍然有效，直到对应维度卸载。
     * @param saved 维度附件中的快照，解码和载具加载期间直接沿用
     * @return 本次实际写入存档的载具集合
     */
    public static Set<VehicleData> vehiclesForDisk(Set<VehicleData> saved) {
        if (saved instanceof LevelVehicles live && loadedVehicleLevels.contains(live.level))
            return snapshotVehicles(live.level);
        return saved;
    }

    public static void saveVehicles(ServerLevel serverLevel) {
        serverLevel.setData(MMAttachments.getLEVEL_VEHICLES(),
                captureVehicles(serverLevel, new LevelVehicles(serverLevel)));
    }

    /**
     * 服务端主线程在单车编辑提交后更新维度附件，保证紧接着的存盘能读到新值。
     * 只重建目标车的数据，其他车辆沿用各自的快照。
     * @param vehicle 已登记且允许交互的服务端载具
     */
    public static void saveVehicle(VehicleCore vehicle) {
        if (!(vehicle.level instanceof ServerLevel level) || getVehicle(level, vehicle.uuid) != vehicle) return;
        var attachment = MMAttachments.getLEVEL_VEHICLES();
        var snapshot = new LevelVehicles(level);
        snapshot.addAll(level.getData(attachment));
        snapshot.removeIf(data -> data.uuid.equals(vehicle.uuid));
        snapshot.add(new VehicleData(vehicle));
        level.setData(attachment, snapshot);
    }

    /** 只清理为本次发送独立采样的结构数据，存盘仍使用完整的 snapshotVehicles。 */
    private static VehicleCreatePayload registration(Level level, VehicleData data) {
        for (var part : data.parts.values())
            for (var sub : part.subParts.values())
                sub.subsystemData.values().forEach(SubPartData::omitLauncherInventory);
        return new VehicleCreatePayload(level.dimension(), data);
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void transmitVehicleData(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            PacketDistributor.sendToPlayer(player, io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileTablePayload.current());
            PacketDistributor.sendToPlayer(player, new SimulationScalePayload(SimulationScale.current()));
            sendLevelVehicles(player);
        }
    }

    /**
     * 服务端主线程先逐车发送登记包，再给已有订阅补发状态。首次跟踪在本轮结算后建立。
     *
     * @param player 已进入目标维度的接收者
     */
    public static void sendLevelVehicles(ServerPlayer player) {
        Level level = player.level();
        for (VehicleData vehicle : snapshotVehicles(level)) {
            PacketDistributor.sendToPlayer(player, registration(level, vehicle));
        }
        pushVehicleRuntimeState(level, player);
    }

    /**
     * 服务端物理世界初始化完成后加载存档载具。
     *
     * @param level 世界
     */
    public static void loadVehicles(Level level) {
        if (level.isClientSide() || closedLevels.contains(level)) return;
        Set<VehicleData> savedVehicles = level.getData(MMAttachments.getLEVEL_VEHICLES());
        if (!savedVehicles.isEmpty()) {
            MachineMax.LOGGER.info("正在从维度{}加载{}个载具...", level.dimension().location(), savedVehicles.size());
            int i = 0;
            try {
                for (VehicleData savedVehicleData : savedVehicles) {
                    try {
                        VehicleCore vehicle = new VehicleCore(level, savedVehicleData, PartRestoreMode.FULL_STATE);
                        vehicle.loadFromSavedData = true;
                        if (addVehicle(vehicle)) i++;
                    } catch (Exception e) {
                        MachineMax.LOGGER.error("载具加载失败，出错载具数据：{}", savedVehicleData, e);
                    }
                }
            } catch (Exception e) {
                MachineMax.LOGGER.error("有载具未能成功加载，已跳过出错载具");
            }
            MachineMax.LOGGER.info("已成功从维度{}加载{}个载具", level.dimension().location(), i);
        }
        if (level instanceof ServerLevel serverLevel) {
            loadedVehicleLevels.add(serverLevel);
            // 空档也要安装运行期附件，后续仅登记、未挂入的载具同样参与保存。
            if (savedVehicles.isEmpty()) saveVehicles(serverLevel);
        }
    }

    /**
     * 在服务端主线程查询该维度能否登记结构生成的载具。
     * @param level 待放置车辆所在的服务端维度
     * @return 载具存档已读完（包括空存档），且维度尚未关闭时为 {@code true}
     */
    public static boolean hasLoadedVehicles(ServerLevel level) {
        return loadedVehicleLevels.contains(level) && !closedLevels.contains(level);
    }

    @SubscribeEvent
    public static void onServerStart(ServerAboutToStartEvent event) {
        SimulationScale.install(MMServerConfig.simulationScale());
        loadedVehicleLevels.clear();
        serverAllVehicles.clear();
        serverVehiclesToAdd.clear();
    }

    /**
     * 服务端主线程：最终保存前封住生命周期入口，保留总表供最终保存使用。
     * @param event 服务器开始关闭事件
     */
    @SubscribeEvent
    public static void stopVehicleOperations(ServerStoppingEvent event) {
        for (ServerLevel level : event.getServer().getAllLevels()) closedLevels.add(level);
    }

    /**
     * 客户端进入新世界或新维度时，丢弃上一世界残留的载具缓存。
     *
     * <p>在请求新维度的载具数据前清空。目标维度即使没有任何载具，也不依赖收包触发清理。</p>
     *
     * <p>调用线程：主线程（客户端）。</p>
     */
    @SubscribeEvent
    public static void clearClientVehiclesOnLevelLoad(LevelEvent.Load event) {
        Level level = (Level) event.getLevel();
        if (!level.isClientSide()) return;
        MachineMax.LOGGER.info("客户端进入维度{}，清理上一世界的载具缓存", level.dimension().location());
        clearClientVehicleCache();
    }

    /**
     * 世界初始化时在物理线程设置约束参数，并在服务端加载载具。
     * 双向求解属于整个物理世界，轮胎接触点在缓存方向分支控制第二轴贡献。
     *
     * @param event 本次创建的物理世界及所属维度
     */
    @SubscribeEvent
    public static void loadVehicleData(PhysicsLevelInitEvent event) {
        Level level = event.getLevel().getMcLevel();
        PhysicsLevel physicsLevel = event.getLevel();
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            var solver = physicsLevel.getWorld().getSolverInfo();
            // 只有服务端在碰撞回调中写入轮胎与履带方向。
            if (!level.isClientSide()) {
                var space = physicsLevel.getWorld();
                if (RotaryGraph.isSupported(space)) {
                    drives.computeIfAbsent(level, ignored -> new VehicleDrives(space));
                } else {
                    MachineMax.LOGGER.error("{} 无法启用载具驱动和制动，服务端需要支持旋转约束 ABI 2 的双精度单线程 Bullet 库",
                            level.dimension().location());
                }
                solver.setMode(solver.mode() | SolverMode.Use2Directions | SolverMode.CacheDirection);
            }
            solver.setGlobalCfm(1e-5f);
            solver.setNumIterations(50);
            solver.setSplitImpulseThreshold(-0.05f);
//            Plane plane = new Plane(Vector3f.UNIT_Y, -59.5f);//测试平面
//            PlaneCollisionShape shape = new PlaneCollisionShape(plane);
//            PhysicsRigidBody body = new PhysicsRigidBody(shape, 0);
//            physicsLevel.getWorld().add(body);
//            CompoundCollisionShape shape = new CompoundCollisionShape();
//            for(int i=0;i<16;i++){
//                for(int j=0;j<1;j++){
//                    for (int k = 0; k < 16; k++) {
//                        shape.addChildShape(new BoxCollisionShape(new Vector3f(0.5f, 0.5f, 0.5f)), new Vector3f(i, j, k));
//                    }
//                }
//            }
//            shape.addChildShape(new BoxCollisionShape(new Vector3f(8f,8f,8f)), new Vector3f());
//            for (int i = -2; i < 3; i++){
//                for (int j = 0; j < 24; j++){
//                    PhysicsRigidBody body = new PhysicsRigidBody(shape, 0);
//                    body.setPhysicsLocation(new Vector3f(i*16, -50, j*16));
//                    physicsLevel.getWorld().add(body);
//                }
//            }
            return null;
        });
        ResourceKey<Level> dimension = level.dimension();
        if (level instanceof ServerLevel serverLevel) serverLevel.getServer().execute(() -> loadVehicles(serverLevel));
        else if (Minecraft.getInstance().getConnection() != null) {
            PacketDistributor.sendToServer(new ClientRequestVehicleDataPayload(dimension));
            MachineMax.LOGGER.info("客户端切换至维度{}，向服务器请求维度内现有载具数据", level.dimension().location());
        }
    }

    /**
     * 卸载世界时清除该维度持有的运行期数据。
     *
     * <p>客户端额外丢弃该维度的载具表与可破坏对象表，并清空全部客户端载具实例：
     * 这是 {@link #clearClientVehiclesOnLevelLoad} 之外的兜底。退回标题或断开连接后，
     * 要到下次进入世界才会有新的 {@code LevelEvent.Load}；不在这里丢弃的话，
     * 这些实例会一直持有已经卸载的 {@code ClientLevel}。</p>
     *
     * <p>调用线程：主线程。</p>
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void unloadVehicleData(LevelEvent.Unload event) {
        Level level = (Level) event.getLevel();
        closedLevels.add(level);
        if (level instanceof ServerLevel serverLevel) {
            VehicleRoiManager.unload(serverLevel);
            loadedVehicleLevels.remove(serverLevel);
            activeVehicles.remove(level);
            var registered = levelVehicles.remove(level);
            if (registered != null) registered.values().forEach(vehicle -> {
                vehicle.removeActorEntity();
                serverAllVehicles.remove(vehicle.uuid, vehicle);
            });
            serverVehiclesToAdd.values().removeIf(vehicle -> vehicle.level == level);
            List<CompletableFuture<Boolean>> pending = new ArrayList<>();
            vehicleOperations.forEach((vehicle, result) -> {
                if (vehicle.level == level && vehicleOperations.remove(vehicle, result)) pending.add(result);
            });
            pending.forEach(result -> result.complete(false));
        }
        levelDestroyableObjects.remove(level);
        levelProjectileManagers.remove(level);
        // 监听器和原生图的释放随 PhysicsSpace.destroy 在物理世界销毁时完成。
        drives.remove(level);
        levelCollisionSettlements.remove(level);
        levelImpulses.remove(level);
        if (level.isClientSide()) {
            clearClientVehicleCache(level);
            VisualEffectHelper.attachPoints.clear();
            VisualEffectHelper.boundingBox = null;
            VisualEffectHelper.partToPlace = null;
        }
    }

}
