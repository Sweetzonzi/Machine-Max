package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.Aim;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import net.minecraft.world.phys.Vec3;

/** 物理线程积分站级后坐，客户端主线程仅在物理快照屏障处采集偏角。 */
final class WeaponRecoil {
    // 两轴分别向右、向上为正。冲击和角速度用度/秒，偏角和快照用度。
    private Vec2 pending = Vec2.ZERO;
    private Vec2 confirmed = Vec2.ZERO;
    private Vec2 velocity = Vec2.ZERO;
    private Vec2 offset = Vec2.ZERO;
    private Vec2 previous = Vec2.ZERO, current = Vec2.ZERO;

    /**
     * 客户端主线程收包时累加确认的冲击。
     *
     * @param kick 本发的角速度增量（度/秒）
     */
    void confirm(Vec2 kick) {
        confirmed = confirmed == Vec2.ZERO ? kick : confirmed.add(kick);
    }

    /**
     * 客户端主线程在物理步暂停的快照事件中保存两轴角度，与枪口小环共用插值区间。
     * 样本随本站的空间重置一起释放。
     */
    void capture() {
        if (confirmed != Vec2.ZERO) {
            queue(confirmed);
            confirmed = Vec2.ZERO;
        }
        previous = current;
        current = offset;
    }

    /**
     * 客户端主线程只读两份呈现样本，渲染帧不推进回正。
     *
     * @param partialTick 两份物理快照间的插值比例，范围 [0, 1]
     * @return 向右、向上为正的偏角（度），无后坐时返回零向量
     */
    Vec2 interpolate(float partialTick) {
        if (previous == current || partialTick == 1) return current;
        if (partialTick == 0) return previous;
        return previous.add(current.sub(previous).mul(partialTick));
    }

    /**
     * 物理线程在出膛时、客户端主线程在快照屏障处累计本步冲击，步末统一生效。
     *
     * @param kick 角速度增量（度/秒）
     */
    void queue(Vec2 kick) {
        pending = pending == Vec2.ZERO ? kick : pending.add(kick);
    }

    /** 物理步结束，各管已完成出膛。偏角在冲击时刻连续。 */
    void finishStep() {
        if (pending == Vec2.ZERO) return;
        velocity = velocity == Vec2.ZERO ? pending : velocity.add(pending);
        pending = Vec2.ZERO;
    }

    /**
     * 物理线程在每步开始时积分，没有有效目标时后坐也会回正。
     *
     * @param aim 武器站跟瞄与后坐配置
     * @param dt 物理步长（秒，正数）
     */
    void advance(Aim aim, double dt) {
        if (velocity == Vec2.ZERO && offset == Vec2.ZERO) return;
        double a = Math.log(2) / aim.recoilKickHalfLife();
        double b = Math.log(2) / aim.recoilRecoveryHalfLife();
        double kick = Math.exp(-a * dt), recovery = Math.exp(-b * dt);
        double gap = Math.abs(a - b);
        double k = gap == 0 ? dt * kick : Math.max(kick, recovery) * -Math.expm1(-gap * dt) / gap;
        offset = offset.mul(recovery).add(velocity.mul(k));
        velocity = velocity.mul(kick);
        if (Math.max(Math.abs(velocity.x()), Math.abs(velocity.y())) < 1e-10
                && Math.max(Math.abs(offset.x()), Math.abs(offset.y())) < 1e-10) {
            velocity = offset = Vec2.ZERO;
        }
    }

    /**
     * 物理线程随跟瞄基础方向一起发布本步后坐，主线程可在新目标方向上应用同一份偏角。
     *
     * @return 不含待结算冲击的不可变偏角（度）
     */
    Vec2 offset() {
        return offset;
    }

    /**
     * 物理线程计算本步自由瞄准后的执行点。
     *
     * @param origin 稳定世界起点（格）
     * @param followed 自由瞄准修正后的世界点（格）
     * @return 叠加后坐偏角的等距世界点
     */
    Vec3 apply(Vec3 origin, Vec3 followed) {
        return apply(origin, followed, offset);
    }

    /**
     * 主线程和物理线程将两轴偏角合成一次大圆旋转。竖直时以面向 +Z 的右轴为基准。
     *
     * @param origin 稳定世界起点（格）
     * @param followed 自由瞄准修正后的世界点（格），与起点不重合
     * @param offset 右、上两轴的后坐偏角（度）
     * @return 等距执行点，无后坐时直接返回输入点
     */
    static Vec3 apply(Vec3 origin, Vec3 followed, Vec2 offset) {
        if (offset == Vec2.ZERO) return followed;
        double angle = offset.length();
        if (angle == 0) return followed;
        Vec3 delta = followed.subtract(origin);
        double distance = delta.length();
        Vec3 forward = delta.scale(1 / distance);
        double flat = forward.horizontalDistance();
        Vec3 right = flat > 1e-12 ? new Vec3(-forward.z / flat, 0, forward.x / flat) : new Vec3(-1, 0, 0);
        Vec3 up = right.cross(forward);
        double radians = Math.toRadians(angle);
        Vec3 tangent = right.scale(offset.x()).add(up.scale(offset.y()));
        return origin.add(delta.scale(Math.cos(radians))).add(tangent.scale(distance * Math.sin(radians) / angle));
    }
}
