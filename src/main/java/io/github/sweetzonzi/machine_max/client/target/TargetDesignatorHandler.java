package io.github.sweetzonzi.machine_max.client.target;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.item.prop.TargetDesignatorItem;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.ray.BlockRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TargetLock;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 客户端主线程在相机更新后调度本地生效宿主观测。按键和 HUD 使用宿主发布的同一轮结果。
 * 手持指示器独立维护本地候选与锁，只有玩家没有绑定锁定宿主时才使用。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class TargetDesignatorHandler {
    private static final double LOCK_RANGE = 512.0;
    private static final double SCAN_RANGE = 256.0;

    private static final List<Target> HAND_CONTACTS = new ArrayList<>();
    private static final List<Target> HAND_VIEW = Collections.unmodifiableList(HAND_CONTACTS);
    @Nullable
    private static Target handLock;
    private static int handRevision;

    private TargetDesignatorHandler() {
    }

    /**
     * 客户端主线程读取玩家已绑定且能工作的宿主，不依赖相机模式或当前设备的锁定能力。
     *
     * @return 当前可操作宿主，未绑定、失效或跨世界时为空
     */
    @Nullable
    public static ITargetLockHost getActiveLockHost() {
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.player instanceof IEntityMixin binding) || mc.level == null) return null;
        ITargetLockHost host = binding.machine_Max$getActiveLockHost();
        return host != null && host.getLevel() == mc.level && host.canHoldTargetLock() ? host : null;
    }

    /**
     * 客户端主线程核对手持模式。即使未跨 tick，进入并离开宿主也会使手持状态失效。
     *
     * @return 本轮有有效的手持指示器时为真
     */
    private static boolean hasHandObservation() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        return player instanceof IEntityMixin binding && player.level() == mc.level
                && handRevision == binding.machine_Max$getLockHostRevision()
                && binding.machine_Max$getActiveLockHost() == null
                && player.getMainHandItem().getItem() instanceof TargetDesignatorItem;
    }

    /**
     * 客户端主线程读取手持指示器的本地锁定。
     *
     * @return 可选取的手持锁定目标，未持有或无效时为空
     */
    @Nullable
    public static Target lock() {
        return handLock != null && hasHandObservation() && handLock.isLockable() ? handLock : null;
    }

    /**
     * 客户端主线程开始绘制一组标记时核对一次获取源。设备变化使整轮接触、识别与预览一起失效。
     *
     * @return 宿主或手持指示器的只读发现表，有效期到下一轮观测或绑定交接
     */
    public static List<Target> candidates() {
        ITargetLockHost host = getActiveLockHost();
        if (host == null) return hasHandObservation() ? HAND_VIEW : List.of();
        TargetLock observation = host.targetLock();
        if (!observation.hasCurrentContacts()) observation.invalidateContacts();
        return observation.getContacts();
    }

    /**
     * 客户端主线程读取本轮可锁定目标。
     *
     * @return 保持发现顺序的可锁子集，手持模式与无有效来源时为空表
     */
    public static List<Target> lockCandidates() {
        ITargetLockHost host = getActiveLockHost();
        return host != null && host.targetLock().hasCurrentContacts() ? host.targetLock().getLockCandidates() : List.of();
    }

    /**
     * 客户端主线程按本轮观测决定是否显示名称。手持指示器没有传感器识别门。
     *
     * @param target 正在绘制的目标，可为空
     * @return 本轮通过识别门或来自手持模式时为真
     */
    public static boolean isIdentifiedNow(@Nullable Target target) {
        if (target == null) return false;
        ITargetLockHost host = getActiveLockHost();
        return host == null ? hasHandObservation() : host.targetLock().isIdentified(target);
    }

    /**
     * 客户端主线程读取与短按共用的预览项，含超距项。
     *
     * @return 本轮下一候选，无候选或当前来源不能锁定时为空
     */
    @Nullable
    public static Target nextLockCandidate() {
        ITargetLockHost host = getActiveLockHost();
        return host == null ? null : host.targetLock().getNextCandidate();
    }

    /**
     * 客户端主线程短按释放时提交预览项，锁定对象在发送前核对本轮来源和可锁子集。
     */
    public static void requestNextLockCandidate() {
        ITargetLockHost host = getActiveLockHost();
        if (host == null) return;
        TargetLock observation = host.targetLock();
        observation.requestTargetLock(observation.getNextCandidate());
    }

    /**
     * 客户端主线程确定预览是否应标为超距。
     *
     * @param candidate 本轮预览项，可为空
     * @return 当前来源能锁定且候选超出锁定距离时为真
     */
    public static boolean isOutOfLockRange(@Nullable Target candidate) {
        ITargetLockHost host = getActiveLockHost();
        return host != null && host.targetLock().isOutOfLockRange(candidate);
    }

    /**
     * 客户端主线程读取独立于本轮发现表的锁定标记。
     *
     * @return 宿主的同步锁定目标或手持指示器的本地锁定，无有效目标时为空
     */
    @Nullable
    public static Target displayedLock() {
        ITargetLockHost host = getActiveLockHost();
        return host == null ? lock() : host.targetLock().target();
    }

    /**
     * 客户端主线程为需要目标世界点的消费者取样。座椅上报的手动瞄准输入独立保存。
     *
     * @param fallback 未锁定时的准星世界点，单位为格
     * @return 逻辑刻末的锁定点，没有有效锁定时返回准星点
     */
    public static Vec3 resolveAimPoint(Vec3 fallback) {
        ITargetLockHost host = getActiveLockHost();
        if (host != null) {
            Vec3 point = host.targetLock().point(1);
            return point == null ? fallback : point;
        }
        Target target = lock();
        return target == null ? fallback : target.point(1);
    }

    /**
     * 客户端主线程只响应步行手持指示器的本地使用。命中同一目标时清锁，不发送宿主请求。
     *
     * @param player 使用指示器的玩家
     */
    public static void onUse(Player player) {
        Minecraft mc = Minecraft.getInstance();
        if (player != mc.player || mc.level == null || !(player instanceof IEntityMixin binding)
                || binding.machine_Max$getActiveLockHost() != null
                || !(player.getMainHandItem().getItem() instanceof TargetDesignatorItem)) return;
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getViewVector(1f).scale(LOCK_RANGE));
        RayHit nearest = RayQueryContext.begin(mc.level, player, eye, end, null).withTerrain().nearestHit();
        if (!(nearest instanceof SubPartRayHit hit)) return;
        Target picked = pick(hit);
        if (picked == null) return;
        if (handRevision != binding.machine_Max$getLockHostRevision()) HAND_CONTACTS.clear();
        handLock = lock() == picked ? null : picked;
        handRevision = binding.machine_Max$getLockHostRevision();
    }

    /** 命中框可锁就锁框，否则退回它所属的载具。 */
    @Nullable
    private static Target pick(SubPartRayHit hit) {
        if (hit.hitBox().isLockable()) return hit.hitBox();
        AbstractPart<?> part = hit.subPart().part;
        return part.assembly instanceof VehicleCore vehicle && vehicle.isLockable() ? vehicle : null;
    }

    /**
     * 客户端主线程每刻在相机逻辑更新后观测一次。座椅以意图圈排序，自身宿主以相机光轴排序。
     *
     * @param event 客户端逻辑刻结束事件
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onClientTick(ClientTickEvent.Post event) {
        HAND_CONTACTS.clear();
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (!(player instanceof IEntityMixin binding) || mc.level == null) {
            handLock = null;
            return;
        }
        ITargetLockHost host = binding.machine_Max$getActiveLockHost();
        if (host != null) {
            handLock = null;
            if (host.getLevel() != mc.level || !host.canHoldTargetLock()) {
                host.targetLock().invalidateContacts();
                return;
            }
            var camera = mc.gameRenderer.getMainCamera();
            Vec3 position = camera.getPosition();
            Vec3 aimPoint = host instanceof SeatSubsystem ? CameraController.getRenderedAimIntentPointWorld() : null;
            Vec3 direction = aimPoint == null ? SparkMathKt.toVec3(camera.getLookVector()) : aimPoint.subtract(position);
            host.targetLock().updateContacts(position, direction);
            return;
        }
        handLock = lock();
        if (!(player.getMainHandItem().getItem() instanceof TargetDesignatorItem)) return;
        handRevision = binding.machine_Max$getLockHostRevision();
        collect(mc, player);
    }

    /**
     * 客户端主线程释放旧玩家或旧世界的本地引用，同步身份由各个宿主独立维护。
     *
     * @param player 离开本地控制的玩家，退出登录失败的连接时可为空
     */
    private static void reset(@Nullable LocalPlayer player) {
        HAND_CONTACTS.clear();
        handLock = null;
        if (!(player instanceof IEntityMixin binding)) return;
        ITargetLockHost host = binding.machine_Max$getActiveLockHost();
        if (host != null) host.targetLock().invalidateContacts();
        ITargetLockHost intrinsic = binding.machine_Max$getIntrinsicLockHost();
        if (intrinsic != null) binding.machine_Max$unbindIntrinsicLockHost(intrinsic);
    }

    /**
     * 客户端主线程在重生时只清理被替换的玩家。
     *
     * @param event 客户端玩家实例交接事件
     */
    @SubscribeEvent
    public static void onPlayerClone(ClientPlayerNetworkEvent.Clone event) {
        reset(event.getOldPlayer());
    }

    /**
     * 客户端主线程在切换世界时清理所属玩家。
     *
     * @param event 世界卸载事件，集成服务端世界不参与本地观测
     */
    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide() && event.getLevel() == Minecraft.getInstance().level) {
            reset(Minecraft.getInstance().player);
        }
    }

    /**
     * 客户端主线程断开连接时释放手持目标及自身绑定。
     *
     * @param event 客户端退出连接事件
     */
    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        reset(event.getPlayer());
    }

    /**
     * 客户端主线程按手持指示器的扫描半径和方块遮挡收集本地目标。
     *
     * @param mc 当前客户端
     * @param player 使用指示器的本地玩家
     */
    private static void collect(Minecraft mc, LocalPlayer player) {
        Vec3 eye = player.getEyePosition();
        double rangeSqr = SCAN_RANGE * SCAN_RANGE;
        VehicleCore riding = ridingVehicle(player);
        TargetManager.forEachVehicleTarget(mc.level, TargetManager.boundsAround(eye, SCAN_RANGE), vehicle -> {
            if (vehicle == riding) return false;
            Vec3 center = vehicle.point(1);
            return center.distanceToSqr(eye) <= rangeSqr
                    && BlockRayHit.clip(mc.level, player, eye, center) == null;
        }, target -> {
            Vec3 point = target.point(1);
            if (point.distanceToSqr(eye) > rangeSqr) return;
            if (BlockRayHit.clip(mc.level, player, eye, point) != null) return;
            HAND_CONTACTS.add(target);
        });
    }

    /** 玩家所骑乘载具的装配体，没有时返回 {@code null}；自己的载具不作为标注目标。 */
    @Nullable
    private static VehicleCore ridingVehicle(Player player) {
        return player.getVehicle() instanceof MMVehicleEntity actor ? actor.getVehicleCore() : null;
    }
}
