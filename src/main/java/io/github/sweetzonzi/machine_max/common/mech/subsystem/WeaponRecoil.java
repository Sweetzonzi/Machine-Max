package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WeaponControllerSubsystemStaticAttr.Aim;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/** 物理线程积分站级后坐，客户端主线程仅在物理快照屏障处采集偏角。 */
final class WeaponRecoil {
    private double pendingX, pendingY;
    private double confirmedX, confirmedY;

    /** 客户端收包只写主线程累加器。 */
    void confirm(double right, double up) {
        confirmedX += right;
        confirmedY += up;
    }
    private double vx, vy;
    private double x, y;
    private Vec2 previous = Vec2.ZERO, current = Vec2.ZERO;

    /**
     * 客户端主线程在物理步暂停的快照事件中保存两轴角度，与枪口小环共用插值区间。
     * 样本随本站的空间重置一起释放。
     */
    void capture() {
        queue(confirmedX, confirmedY);
        confirmedX = confirmedY = 0;
        previous = current;
        current = x == 0 && y == 0 ? Vec2.ZERO : new Vec2((float) x, (float) y);
    }

    /**
     * 客户端主线程只读两份呈现样本，渲染帧不推进回正。
     *
     * @param partialTick 两份物理快照间的插值比例，范围 [0, 1]
     * @return 向右、向上为正的偏角（度），无后坐时返回零向量
     */
    Vec2 interpolate(float partialTick) {
        if (previous == current) return current;
        return new Vec2(previous.x + (current.x - previous.x) * partialTick,
                previous.y + (current.y - previous.y) * partialTick);
    }

    /** 各管出膛时累计本步冲击，不改变本步任何管的执行方向。 */
    void queue(double right, double up) {
        pendingX += right;
        pendingY += up;
    }

    /** 物理步结束，各管已完成出膛。偏角在冲击时刻连续。 */
    void finishStep() {
        vx += pendingX;
        vy += pendingY;
        pendingX = pendingY = 0;
    }

    /** 每个物理步开始时解析积分，包括没有有效目标的时段。dt 以秒计。 */
    void advance(Aim aim, double dt) {
        if (vx == 0 && vy == 0 && x == 0 && y == 0) return;
        double a = Math.log(2) / aim.recoilKickHalfLife();
        double b = Math.log(2) / aim.recoilRecoveryHalfLife();
        double kick = Math.exp(-a * dt), recovery = Math.exp(-b * dt);
        double gap = Math.abs(a - b);
        double k = gap == 0 ? dt * kick : Math.max(kick, recovery) * -Math.expm1(-gap * dt) / gap;
        x = recovery * x + k * vx;
        y = recovery * y + k * vy;
        vx *= kick;
        vy *= kick;
        if (Math.max(Math.abs(vx), Math.abs(vy)) < 1e-10 && Math.max(Math.abs(x), Math.abs(y)) < 1e-10) {
            vx = vy = x = y = 0;
        }
    }

    /**
     * 将右、上两个切向分量合成一次大圆旋转，保持瞄准距离。竖直时以面向 +Z 的右轴为基准。
     * 返回值只用于执行点，不写回基础跟随方向。
     */
    Vec3 apply(Vec3 origin, Vec3 followed) {
        if (x == 0 && y == 0) return followed;
        Vec3 delta = followed.subtract(origin);
        double distance = delta.length();
        Vec3 forward = delta.scale(1 / distance);
        double flat = forward.horizontalDistance();
        Vec3 right = flat > 1e-12 ? new Vec3(-forward.z / flat, 0, forward.x / flat) : new Vec3(-1, 0, 0);
        Vec3 up = right.cross(forward);
        double angle = Math.hypot(x, y);
        double radians = Math.toRadians(angle);
        Vec3 tangent = right.scale(x).add(up.scale(y));
        return origin.add(delta.scale(Math.cos(radians))).add(tangent.scale(distance * Math.sin(radians) / angle));
    }
}
