package io.github.sweetzonzi.machine_max.common.mech.vehicle.roi;

import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleActivityPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleAssemblySyncPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehiclePositionsPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehiclePositionsPayload.Position;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleInterest.*;

/**
 * 服务端主线程独占。每个维度按玩家实例维护订阅，独立于服务端物理挂入和实体跟踪。
 * 先向已有观察者发送本 tick 的增量，再转移订阅，进入者以完整快照建立基线。
 */
public final class VehicleRoiManager {
    private static final Map<ServerLevel, VehicleRoiManager> LEVELS = new IdentityHashMap<>();
    private final Map<ServerPlayer, Observer> observers = new IdentityHashMap<>();
    private final Map<VehicleCore, Position> positions = new IdentityHashMap<>();

    /**
     * 主线程丢弃没有接收者的清理批次。下一次挂入会直接发送当前弹痕表。
     * @param vehicle 当前无人跟踪的载具。
     */
    private static void discardClearedDecals(VehicleCore vehicle) {
        for (var part : vehicle.partMap.values()) part.drainClearedDecals();
    }

    private static final class Observer {
        List<UUID> requested = List.of();
        long leaseUntil;
        final Map<VehicleCore, Long> tracked = new IdentityHashMap<>();
        final Map<VehicleCore, Long> hits = new IdentityHashMap<>();
    }

    private VehicleRoiManager() {}

    /** 服务端主线程在结构包之后为已跟踪的合并车或带战损的新部件建立统一快照。
     * @param vehicle 已完成拓扑更新的载具
     */
    public static void publishDecalBaseline(VehicleCore vehicle) {
        discardClearedDecals(vehicle);
        var level = (ServerLevel) vehicle.level;
        VehicleAssemblySyncPayload state = null;
        for (ServerPlayer player : level.players()) {
            if (!tracking(player, vehicle)) continue;
            if (state == null) state = VehicleAssemblySyncPayload.snapshot(vehicle);
            PacketDistributor.sendToPlayer(player, state);
        }
    }

    /**
     * 服务端主线程记录最新申请，每轮只裁决一次。同玩家的空集合可以撤回视觉申请。
     *
     * @param player 申请人
     * @param vehicles 解码阶段限长的只读身份列表
     */
    public static void request(ServerPlayer player, List<UUID> vehicles) {
        if (vehicles.size() > MAX_REQUESTS) return;
        var observer = observer(player);
        observer.requested = List.copyOf(vehicles);
        observer.leaseUntil = player.serverLevel().getGameTime() + LEASE_TICKS;
    }

    /**
     * 服务端主线程记录射手已命中的载具。碰撞、无射手的伤害和跨世界引用不能建立关系。
     *
     * @param shooter 权威伤害来源解析出的玩家
     * @param vehicle 被命中的载具
     */
    public static void hit(@Nullable ServerPlayer shooter, VehicleCore vehicle) {
        if (shooter == null || shooter.level() != vehicle.level || shooter.isRemoved()) return;
        observer(shooter).hits.put(vehicle, vehicle.level.getGameTime() + HOLD_TICKS);
    }

    /**
     * 服务端主线程按世界和玩家实例查找订阅。
     *
     * @param player 观察者
     * @return 当前世界和玩家实例独享的状态
     */
    private static Observer observer(ServerPlayer player) {
        return LEVELS.computeIfAbsent(player.serverLevel(), ignored -> new VehicleRoiManager())
                .observers.computeIfAbsent(player, ignored -> new Observer());
    }

    /**
     * 服务端主线程在拆分通知发出前继承源车订阅。客户端按同一结构操作继承本地摘挂状态。
     *
     * @param source 分裂前的源车
     * @param split 复用源车部件的独立载具
     */
    public static void inherit(VehicleCore source, VehicleCore split) {
        var manager = LEVELS.get(source.level);
        if (manager == null) return;
        manager.positions.remove(source);
        for (Observer observer : manager.observers.values()) {
            if (observer.tracked.containsKey(source)) {
                observer.tracked.put(split, source.level.getGameTime() + HOLD_TICKS);
            }
        }
    }

    /**
     * 服务端主线程清除订阅。停用时保留客户端登记，永久删除的生命周期由结构包负责。
     *
     * @param vehicle 离开活跃表或登记表的载具
     * @param notify 是否向已跟踪的观察者发送摘除通知
     */
    public static void forget(VehicleCore vehicle, boolean notify) {
        var manager = LEVELS.get(vehicle.level);
        if (manager == null) return;
        manager.positions.remove(vehicle);
        manager.observers.forEach((player, observer) -> {
            observer.hits.remove(vehicle);
            if (!notify && observer.requested.contains(vehicle.uuid)) {
                observer.requested = observer.requested.stream().filter(id -> !id.equals(vehicle.uuid)).toList();
            }
            if (observer.tracked.remove(vehicle) != null && notify && player.level() == vehicle.level && !player.isRemoved()) {
                PacketDistributor.sendToPlayer(player, new VehicleActivityPayload(vehicle.level.dimension(), vehicle.uuid, false));
                PacketDistributor.sendToPlayer(player, new VehiclePositionsPayload(vehicle.level.dimension(),
                        List.of(new Position(vehicle.uuid, vehicle.getPosition()))));
            }
        });
    }

    /**
     * 服务端主线程在世界卸载时释放实例引用。
     *
     * @param level 被卸载的服务端世界
     */
    public static void unload(ServerLevel level) {
        LEVELS.remove(level);
    }

    /**
     * 服务端主线程检查指定观察者是否已接收运行状态。
     *
     * @param player 观察者
     * @param vehicle 载具实例
     * @return 同世界、当前玩家和载具实例共同拥有订阅时为真
     */
    public static boolean tracking(ServerPlayer player, VehicleCore vehicle) {
        var manager = LEVELS.get(vehicle.level);
        if (manager == null || player.level() != vehicle.level || player.isRemoved()) return false;
        var observer = manager.observers.get(player);
        return observer != null && observer.tracked.containsKey(vehicle);
    }

    /**
     * 主线程发送宿主运行增量。外部装配体遵循其宿主的维度广播语义。
     *
     * @param level 发送世界
     * @param assembly 当前装配体，独立控制器可以为空
     * @param payload 已一次性采样的子系统、连接器或部件状态
     */
    public static void sendRuntime(ServerLevel level, @Nullable IPartAssembly assembly, CustomPacketPayload payload) {
        if (assembly instanceof VehicleCore vehicle) {
            for (var player : level.players()) {
                if (tracking(player, vehicle)) PacketDistributor.sendToPlayer(player, payload);
            }
        } else {
            PacketDistributor.sendToPlayersInDimension(level, payload);
        }
    }

    /**
     * 服务端主线程在子件结算后调用。无人跟踪时跳过位姿组包，下一名观察者将取得全量基线。
     *
     * @param level 当前世界
     * @param active 当前参与模拟的载具，按身份寻址
     */
    public static void tick(ServerLevel level, Map<UUID, VehicleCore> active) {
        if (level.players().isEmpty()) {
            LEVELS.remove(level);
            for (var vehicle : active.values()) discardClearedDecals(vehicle);
            return;
        }
        var manager = LEVELS.computeIfAbsent(level, ignored -> new VehicleRoiManager());
        manager.observers.keySet().removeIf(player -> player.level() != level || player.isRemoved() || !level.players().contains(player));
        long now = level.getGameTime();
        boolean sample = now % POSITION_INTERVAL == 0;
        Map<VehicleCore, Position> changed = new IdentityHashMap<>();
        for (var vehicle : active.values()) {
            if (vehicle.isRemoved) continue;
            VehicleAssemblySyncPayload delta = null;
            for (ServerPlayer player : level.players()) {
                if (!tracking(player, vehicle)) continue;
                if (delta == null) delta = VehicleAssemblySyncPayload.collectChanges(vehicle);
                if (delta.common().repeatPose() || !delta.common().entries().isEmpty() || !delta.status().isEmpty()
                        || !delta.cleared().isEmpty()) {
                    PacketDistributor.sendToPlayer(player, delta);
                }
            }
            if (delta == null) {
                vehicle.getSyncPoses().invalidate();
                discardClearedDecals(vehicle);
            }
            if (sample || !manager.positions.containsKey(vehicle)) {
                var position = new Position(vehicle.uuid, vehicle.getPosition());
                if (!position.equals(manager.positions.put(vehicle, position))) changed.put(vehicle, position);
            }
        }
        for (var player : level.players()) {
            var observer = observer(player);
            List<Position> batch = new ArrayList<>();
            update(player, observer, active, now, changed, batch);
            changed.forEach((vehicle, position) -> {
                if (!observer.tracked.containsKey(vehicle)) batch.add(position);
            });
            for (int from = 0; from < batch.size(); from += VehiclePositionsPayload.MAX_ENTRIES) {
                int to = Math.min(batch.size(), from + VehiclePositionsPayload.MAX_ENTRIES);
                PacketDistributor.sendToPlayer(player, new VehiclePositionsPayload(level.dimension(), batch.subList(from, to)));
            }
        }
    }

    /**
     * 服务端主线程合并近距、操控、持锁、命中和视觉需求。视觉申请不能挤占强制跟踪。
     *
     * @param player 观察者
     * @param observer 观察者在本世界的订阅
     * @param active 当前模拟中的载具
     * @param now 世界游戏时间，tick
     * @param changed 本轮公共采样中有变化的坐标
     * @param batch 该玩家本轮的坐标批次，退出者与常规采样共用
     */
    private static void update(ServerPlayer player, Observer observer, Map<UUID, VehicleCore> active, long now,
                               Map<VehicleCore, Position> changed, List<Position> batch) {
        var mixin = (IEntityMixin) player;
        var control = mixin.machine_Max$getControllingSubsystem();
        var host = control == null ? null : control.getSubPart();
        var controlled = host == null ? null : host.part.assembly;
        var mounted = player.getVehicle() instanceof MMVehicleEntity entity ? entity.getVehicleCore() : null;
        var lock = mixin.machine_Max$getActiveLockHost();
        Target target = lock != null && lock.isControlledBy(player) ? lock.targetLock().target() : null;
        var locked = target instanceof HitBox box ? box.subPart.part.assembly : target;
        var eye = player.position();
        observer.hits.values().removeIf(until -> until <= now);
        for (var vehicle : active.values()) {
            if (vehicle == mounted || vehicle == controlled || vehicle == locked || observer.hits.containsKey(vehicle)
                    || eye.distanceToSqr(vehicle.getPosition()) <= NEAR * NEAR) {
                hold(player, observer, vehicle, now);
            }
        }
        if (now >= observer.leaseUntil) observer.requested = List.of();
        int budget = ACTIVATIONS_PER_TICK;
        for (UUID id : observer.requested) {
            var vehicle = active.get(id);
            if (vehicle == null || !(eye.distanceToSqr(vehicle.getPosition()) <= RANGE * RANGE)) continue;
            if (!observer.tracked.containsKey(vehicle)) {
                if (budget == 0) continue;
                budget--;
            }
            hold(player, observer, vehicle, now);
        }
        var it = observer.tracked.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            var vehicle = entry.getKey();
            if (entry.getValue() > now && active.get(vehicle.uuid) == vehicle) continue;
            it.remove();
            if (vehicle.isRemoved) continue;
            PacketDistributor.sendToPlayer(player, new VehicleActivityPayload(vehicle.level.dimension(), vehicle.uuid, false));
            if (!changed.containsKey(vehicle)) batch.add(new Position(vehicle.uuid, vehicle.getPosition()));
        }
    }

    /**
     * 服务端主线程延长订阅，仅在首次建立时发送运行快照和挂入通知。
     *
     * @param player 接收者
     * @param observer 当前订阅
     * @param vehicle 已活跃的载具
     * @param now 当前 tick
     */
    private static void hold(ServerPlayer player, Observer observer, VehicleCore vehicle, long now) {
        if (observer.tracked.put(vehicle, now + HOLD_TICKS) == null) {
            ObjectManager.pushVehicleRuntimeState(vehicle, player);
        }
    }
}
