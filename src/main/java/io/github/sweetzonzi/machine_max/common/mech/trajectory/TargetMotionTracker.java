package io.github.sweetzonzi.machine_max.common.mech.trajectory;

import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 主线程按锁定身份记录连续游戏 tick 的世界点。每个控制来源独立持有一份。
 */
public final class TargetMotionTracker {
    // 单 tick 跨过八格按位置跳变处理，避免把瞬移或重新同步的位置当成速度。
    private static final double MAX_DISPLACEMENT = 8;
    private TargetIdentity identity;
    private Vec3 point;
    private Vec3 velocity;
    private long tick;

    /**
     * 主线程记录一次目标位置。同一身份在同一 tick 只取一次样本，换锁或位置跳变会重置速度。
     *
     * @param id 服务端确认的目标身份，脱锁时为 null
     * @param position 锁定点的世界坐标，单位为格，目标失效时为 null
     * @param gameTick 世界游戏时间，单位为 tick
     * @return 两个连续样本间的平均速度，单位为格/秒。静止目标返回零向量，样本不足时返回 null
     */
    public @Nullable Vec3 sample(@Nullable TargetIdentity id, @Nullable Vec3 position, long gameTick) {
        if (id == null || position == null || !Double.isFinite(position.lengthSqr())) {
            clear();
            return null;
        }
        boolean same = id.equals(identity);
        if (same && tick == gameTick) return velocity;
        velocity = same && gameTick == tick + 1 && position.distanceToSqr(point) <= MAX_DISPLACEMENT * MAX_DISPLACEMENT
                ? position.subtract(point).scale(20) : null;
        tick = gameTick;
        identity = id;
        point = position;
        return velocity;
    }

    /**
     * 主线程清空目标身份和运动记录，下一次采样从首个位置开始。
     */
    public void clear() {
        identity = null;
        point = null;
        velocity = null;
    }
}
