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
 * <p>候选集每 tick 重建一次。乘坐载具时只读当前获取源：发现表用于接触标记与有锁定能力来源的下一候选排序，
 * 锁定表用于区分可锁与超距候选；排序使用渲染相机位置到意图圈焦点的方向但不改变资格；
 * 步行时只在手持指示器时查询载具与可锁碰撞箱。</p>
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
    /** 当前获取源通过发现门的接触，用于 HUD 接触标记。 */
    private static final List<Target> SEARCH_CANDIDATES = new ArrayList<>();
    /** 发现结果中同时通过当前获取源锁定距离门的目标，用于首选、切锁与请求。 */
    private static final List<Target> LOCK_CANDIDATES = new ArrayList<>();
    /** 本 tick 当前获取源是否具备锁定能力；仅乘车状态可能为 {@code true}。 */
    private static boolean lockCapableSource;
    /** 本 tick 满足识别门的发现接触，只供当帧 HUD 呈现，不跨 tick 保留。 */
    private static final List<Target> IDENTIFIED_NOW = new ArrayList<>();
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
        return SEARCH_CANDIDATES;
    }

    /** 当前获取源通过锁定获取门的候选，按同一渲染方向排序。 */
    public static List<Target> lockCandidates() {
        return LOCK_CANDIDATES;
    }

    /**
     * 目标此刻是否可显示名称：座位来源按本 tick 当前获取源满足识别门的接触判断；
     * 步行手持指示器没有传感器识别门，沿用发现目标直接显示名称。
     * 服务端判定不依赖该值，也不保存跨 tick 记忆。
     *
     * @param target 当前呈现的目标；可为 {@code null}
     * @return 此刻可显示目标名称时为 {@code true}
     */
    public static boolean isIdentifiedNow(@Nullable Target target) {
        if (target == null) return false;
        if (controlledSeat() == null) return true;
        return containsIdentity(IDENTIFIED_NOW, target);
    }

    /**
     * 当前短按锁定键预览的下一候选；当前来源无锁定能力或没有候选时返回 {@code null}。
     *
     * <p>候选从发现结果中按渲染方向取表头或第二项，超出有效锁定距离的目标同样保留在序列中。</p>
     */
    @Nullable
    public static Target nextLockCandidate() {
        SeatSubsystem seat = controlledSeat();
        if (seat == null) return null;
        int index = nextLockCandidateIndex(seat.getTargetLock());
        return index < 0 ? null : SEARCH_CANDIDATES.get(index);
    }

    /** 提交与 HUD 黄色标记相同的首选候选；只有通过锁定距离门的目标才发送请求。 */
    public static void requestNextLockCandidate() {
        SeatSubsystem seat = controlledSeat();
        if (seat == null) return;
        int index = nextLockCandidateIndex(seat.getTargetLock());
        if (index < 0) return;
        Target candidate = SEARCH_CANDIDATES.get(index);
        if (!isOutOfLockRange(candidate)) seat.requestTargetLock(candidate);
    }

    /** 在发现排序表中取表头；表头就是当前锁定目标时改取下一项；无锁定能力时没有候选。 */
    private static int nextLockCandidateIndex(@Nullable Target currentLock) {
        if (!lockCapableSource) return -1;
        int count = SEARCH_CANDIDATES.size();
        if (count == 0) return -1;
        if (currentLock == null || !sameTarget(SEARCH_CANDIDATES.get(0), currentLock)) return 0;
        return count > 1 ? 1 : -1;
    }

    /**
     * 判断候选是否位于当前获取源的有效锁定距离之外。
     *
     * <p>有锁定能力时，发现结果中未进入锁定表的候选即为超距；来源没有锁定能力或候选为空时返回
     * {@code false}，不把不可锁能力来源的发现目标标成超距。</p>
     *
     * @param candidate 当前待呈现的目标；可为 {@code null}
     * @return 当前来源有锁定能力且候选超出其有效锁定距离时为 {@code true}
     */
    public static boolean isOutOfLockRange(@Nullable Target candidate) {
        return candidate != null && lockCapableSource && !containsIdentity(LOCK_CANDIDATES, candidate);
    }

    /** 用稳定目标身份比较候选与当前锁定，避免依赖目标包装对象的引用。 */
    private static boolean sameTarget(Target first, Target second) {
        return TargetIdentity.of(first).equals(TargetIdentity.of(second));
    }

    /** 候选表中是否已有与目标身份相同的元素，避免依赖包装对象引用。 */
    private static boolean containsIdentity(List<Target> candidates, Target wanted) {
        for (Target candidate : candidates) {
            if (sameTarget(candidate, wanted)) return true;
        }
        return false;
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
        SEARCH_CANDIDATES.clear();
        LOCK_CANDIDATES.clear();
        IDENTIFIED_NOW.clear();
        lockCapableSource = false;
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
            Vec3 aimPoint = CameraController.getRenderedAimIntentPointWorld();
            Vec3 observationDirection = aimPoint == null
                    ? SparkMathKt.toVec3(camera.getLookVector())
                    : aimPoint.subtract(observationPosition);
            lockCapableSource = seat.currentSourceCanLock();
            seat.collectTargetContacts(observationPosition, observationDirection,
                    SEARCH_CANDIDATES, LOCK_CANDIDATES, IDENTIFIED_NOW);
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
            SEARCH_CANDIDATES.add(target);
        });
    }

    /** 玩家所骑乘载具的装配体，没有时返回 {@code null}；自己的载具不作为标注目标。 */
    @Nullable
    private static VehicleCore ridingVehicle(Player player) {
        return player.getVehicle() instanceof MMVehicleEntity actor ? actor.getVehicleCore() : null;
    }
}
