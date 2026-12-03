package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.seat.SeatSwitchReason;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 车外登入之外的座位迁移：车内换座与跨子零件换座。
 *
 * <p>不走 {@link SeatSubsystem#setPassenger} 的完整下车/上车流程：那条路径会
 * {@code stopRiding} → 下车点搜索 → {@code dismountTo}，并给客户端玩家加一次冲量。</p>
 *
 * <p>整条路径在服务端主线程完成。不同 SubPart 上的座位仍共用同一个载具代理，
 * 因此换座只交接座位状态，不改变原版骑乘关系。</p>
 */
public final class SeatSwitchHelper {

    /** 正在换座或恢复代理挂载的乘客，用于抑制旧实体的下车点搜索 */
    private static final Set<UUID> SWITCHING = ConcurrentHashMap.newKeySet();

    private SeatSwitchHelper() {
    }

    /** 该乘客此刻是否处于换座挂载过程中 */
    public static boolean isSwitching(@Nullable Entity entity) {
        return entity != null && SWITCHING.contains(entity.getUUID());
    }

    public static void beginSwitch(@Nullable Entity entity) {
        if (entity != null) SWITCHING.add(entity.getUUID());
    }

    public static void endSwitch(@Nullable Entity entity) {
        if (entity != null) SWITCHING.remove(entity.getUUID());
    }

    /**
     * 把乘客从 {@code from} 迁移到 {@code to}。
     *
     * <p>顺序：① 校验当前骑乘代理 ② 交接上车点缓存 ③ 清旧座位 ④ 接管新座位。
     * 原版乘客关系不变，因此无需先下车再上车。</p>
     *
     * @return {@link SeatSwitchReason#OK} 或 {@link SeatSwitchReason#MOUNT_FAILED}
     */
    public static SeatSwitchReason switchSeat(LivingEntity passenger, SeatSubsystem from, SeatSubsystem to) {
        if (from.getSubPart() == null || to.getSubPart() == null) return SeatSwitchReason.MOUNT_FAILED;
        if (from.passenger != passenger || (to.passenger != null && to.passenger != passenger)
                || (to != from && !to.isAvailable())) return SeatSwitchReason.OCCUPIED;
        VehicleCore vehicle = from.getVehicleCore();
        MMVehicleEntity actor = vehicle == null ? null : vehicle.getActorEntity();
        if (vehicle != to.getVehicleCore() || actor == null || passenger.getVehicle() != actor) {
            return SeatSwitchReason.MOUNT_FAILED;
        }

        // ① 交接上车点：控制关系仍指向旧座位，能取到旧座位的缓存
        to.updateBoardingOffset(passenger);
        // ② 清旧座位：骑乘代理不变，不下车也不加冲量
        from.detachForSwitch(passenger);
        to.attachForSwitch(passenger);
        return SeatSwitchReason.OK;
    }
}
