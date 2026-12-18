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
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端目标标注状态：手持指示器时查询其候选，乘坐载具时查询座位传感器候选。
 *
 * <p>步行时由目标指示器维护的锁定是客户端状态，不经过网络同步；乘坐载具时读取座位的服务端锁定。
 * 步行状态每 tick 轮询手持物，手上不再是指示器时释放锁定；目标自己不可锁时同样释放，不缓存布尔值。</p>
 *
 * <p>候选集每 tick 重建一次。乘坐载具时合并座位所有可用视点发现的目标，再按渲染相机位置到
 * 瞄准意图点的方向排序；步行时只在手持指示器时查询载具与可锁碰撞箱。</p>
 *
 * <p>遮挡判定只处理地形：{@link BlockRayHit#clip} 在射线到达目标点之前命中方块就丢弃这一项。
 * 载具互挡不在这里处理。</p>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class TargetDesignatorHandler {

    /** 右键锁定的射线长度，单位米。 */
    private static final double LOCK_RANGE = 512.0;
    /**
     * 标注的扫描半径，单位米。
     *
     * <p>取值范围同时是遮挡射线的开销上限：每 tick 每个候选各一条 {@code level.clip}，
     * 半径内的候选数量决定这条开销。再远的框只有几个像素，挡不挡都看不清。</p>
     */
    private static final double SCAN_RANGE = 256.0;

    @Nullable
    private static Target lock;
    private static final List<Target> CANDIDATES = new ArrayList<>();
    private TargetDesignatorHandler() {
    }

    /** 当前锁定，没有时为 {@code null}。 */
    @Nullable
    public static Target lock() {
        return lock;
    }

    /**
     * 本 tick 的候选目标：先每辆可锁载具一个框，再是该载具上声明了 {@code lockable} 的命中框。
     * 未手持指示器时为空。
     */
    public static List<Target> candidates() {
        return CANDIDATES;
    }

    /** 当前短按锁定键将选中的目标；目标在当前候选列表外时返回 {@code null}。 */
    @Nullable
    public static Target nextLockCandidate() {
        SeatSubsystem seat = controlledSeat();
        if (seat == null) return null;
        int index = nextLockCandidateIndex(seat.getTargetLock());
        return index < 0 ? null : CANDIDATES.get(index);
    }

    /** 提交与 HUD 黄色标记相同的首选候选。 */
    public static void requestNextLockCandidate() {
        SeatSubsystem seat = controlledSeat();
        if (seat == null) return;
        int index = nextLockCandidateIndex(seat.getTargetLock());
        if (index >= 0) seat.requestTargetLock(CANDIDATES.get(index));
    }

    /** 取相机排序表头；表头就是当前锁定目标时，改取下一项。 */
    private static int nextLockCandidateIndex(@Nullable Target currentLock) {
        int count = CANDIDATES.size();
        if (count == 0) return -1;
        if (currentLock == null || !sameTarget(CANDIDATES.get(0), currentLock)) return 0;
        return count > 1 ? 1 : -1;
    }

    /** 用稳定目标身份比较候选与当前锁定，避免依赖目标包装对象的引用。 */
    private static boolean sameTarget(Target first, Target second) {
        return TargetIdentity.of(first).equals(TargetIdentity.of(second));
    }

    /** 当前座位锁定优先显示；步行时返回目标指示器自身的锁定。 */
    @Nullable
    public static Target displayedLock() {
        SeatSubsystem seat = controlledSeat();
        if (seat != null) return seatLock(seat);
        return lock;
    }

    /** 当前玩家正在控制的座位；未乘坐有效座位时为 {@code null}。 */
    @Nullable
    private static SeatSubsystem controlledSeat() {
        Minecraft mc = Minecraft.getInstance();
        return mc.player instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat ? seat : null;
    }

    /** 座位锁定在客户端仍可锁时返回该目标，否则为 {@code null}。 */
    @Nullable
    private static Target seatLock(SeatSubsystem seat) {
        Target current = seat.getTargetLock();
        return current != null && current.isLockable() ? current : null;
    }

    /**
     * 把锁定点接到瞄准上行通道：乘坐载具时座位锁定优先（且仍可锁）用目标真值点；
     * 步行时用目标指示器锁定且仍可锁时用目标真值点，否则原样返回准星点。
     *
     * <p>瞄准点是每 tick 上报一次的，因此取当 tick 末的状态（插值系数 1），不带插值。</p>
     *
     * <p>武器控制器与发射器不区分这个点来自准星还是锁定，因此不需要新载荷。</p>
     */
    public static Vec3 resolveAimPoint(Vec3 fallback) {
        SeatSubsystem seat = controlledSeat();
        Target seatTarget = seat == null ? null : seatLock(seat);
        if (seatTarget != null) return seatTarget.point(1);
        Target current = lock;
        return current != null && current.isLockable() ? current.point(1) : fallback;
    }

    /**
     * 右键：射线最近的一条命中是可锁碰撞箱时成为锁定；命中的是没声明 {@code lockable} 的部位时改锁整辆载具；
     * 再次右键同一目标取消；最近的一条命中是地形（或根本不是载具）时锁定不变。
     */
    public static void onUse(Player player) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getViewVector(1f).scale(LOCK_RANGE));
        RayHit nearest = RayQueryContext.begin(mc.level, player, eye, end, null)
                .withTerrain()
                .nearestHit();
        if (!(nearest instanceof SubPartRayHit hit)) return;
        Target picked = pick(hit);
        if (picked == null) return;
        lock = lock == picked ? null : picked;
    }

    /** 命中框可锁就锁框，否则退回它所属的载具。 */
    @Nullable
    private static Target pick(SubPartRayHit hit) {
        if (hit.hitBox().isLockable()) return hit.hitBox();
        AbstractPart<?> part = hit.subPart().part;
        return part.assembly instanceof VehicleCore vehicle && vehicle.isLockable() ? vehicle : null;
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        CANDIDATES.clear();
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null) {
            lock = null;
            return;
        }
        if (player instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat) {
            lock = null;
            var camera = mc.gameRenderer.getMainCamera();
            Vec3 observationPosition = camera.getPosition();
            // 排序轴取渲染相机到本帧瞄准意图点的射线，与 HUD 圆环和武器目标同源；未就绪时回退光轴。
            Vec3 aimPoint = CameraController.getRenderedSeatAimPointWorld();
            if (aimPoint == null) aimPoint = CameraController.getExpectedAimPointWorld();
            Vec3 observationDirection = aimPoint == null
                    ? SparkMathKt.toVec3(camera.getLookVector())
                    : aimPoint.subtract(observationPosition);
            seat.collectTargetLockCandidates(observationPosition, observationDirection, CANDIDATES);
            return;
        }
        if (!(player.getMainHandItem().getItem() instanceof TargetDesignatorItem)) {
            lock = null;
            return;
        }
        if (lock != null && !lock.isLockable()) lock = null;
        collect(mc, player);
    }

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
            CANDIDATES.add(target);
        });
    }

    /** 玩家所骑乘载具的装配体，没有时返回 {@code null}；自己的载具不作为标注目标。 */
    @Nullable
    private static VehicleCore ridingVehicle(Player player) {
        return player.getVehicle() instanceof MMVehicleEntity actor ? actor.getVehicleCore() : null;
    }
}
