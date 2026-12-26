package io.github.sweetzonzi.machine_max.client.render;

import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionEffectManager.CollisionSnapshot;
import net.minecraft.world.phys.Vec3;

/**
 * 客户端主线程在一轮接地快照内选取出尘端。每条履带或独立车轮各持有一份。
 * 使用接触处的地速，转向、侧滑和倒车均无需读取驾驶输入。
 */
final class DustTrail {
    enum Surface { SAND, RED_SAND, SOIL, GRASS, MUD, SNOW, PAVEMENT, OTHER }

    private CollisionSnapshot contact;

    /**
     * 客户端主线程按地速投影选择落后的承载点。原地搓动时选滑速最大的接触。
     *
     * @param next 当前轮面完成态，速度为米每秒，坐标为世界坐标
     */
    void include(CollisionSnapshot next) {
        if (contact == null || trails(next, contact)) contact = next;
    }

    /**
     * 客户端主线程比较同一条带上的两个接触位置。
     *
     * @param next 待选接触
     * @param current 已选接触
     * @return 候选点离开地面的顺序更晚或低速时滑速更高则为真
     */
    private static boolean trails(CollisionSnapshot next, CollisionSnapshot current) {
        Vec3 motion = next.sourceVelocity();
        if (motion.horizontalDistanceSqr() < 0.25) return next.slipSpeed() > current.slipSpeed();
        Vec3 a = next.worldContactPoint(), b = current.worldContactPoint();
        return (a.x - b.x) * motion.x + (a.z - b.z) * motion.z < 0;
    }

    /**
     * 客户端主线程每 tick 消费一次，断触时不会重用历史接触。
     *
     * @return 当前出尘端，本轮无承载时为 null
     */
    CollisionSnapshot take() {
        var result = contact;
        contact = null;
        return result;
    }

    /**
     * 客户端主线程计算尘团尺度。地速决定平稳滚动的扬尘，滑速决定空转和抱死的扬尘。
     *
     * @param surface 出尘处地表
     * @param wet 露天降雨或湿润地面
     * @param tire 独立轮胎可在硬路面产生胎烟
     * @param speed 水平地速，米每秒
     * @param slip 接触平面滑速，米每秒
     * @return 世界空间发射器缩放倍率，0 表示不产生悬浮粒子
     */
    static float scale(Surface surface, boolean wet, boolean tire, double speed, float slip) {
        if (wet) return 0;
        float rolling = (float) Math.clamp((speed - 1.2) / 10, 0, 1);
        float sliding = Math.clamp((slip - 0.9f) / 6, 0, 1);
        float amount = switch (surface) {
            case SAND, RED_SAND -> rolling + sliding * 0.85f;
            case SOIL -> (rolling + sliding * 0.8f) * 0.62f;
            case GRASS -> sliding * 0.32f;
            case SNOW -> (rolling + sliding * 0.7f) * 0.78f;
            case PAVEMENT -> tire ? Math.clamp((slip - 4f) / 8f, 0, 0.65f) : 0;
            case MUD, OTHER -> 0;
        };
        return amount < 0.08f ? 0 : Math.min(1.35f, 0.28f + amount);
    }

    /**
     * 客户端主线程确定喷射方向，行进时偏向车后方，静止空转按接触点运动方向。
     *
     * @param hit 当前承载点与速度
     * @return 绕世界 Y 轴旋转的弧度，粒子资源沿局部 +Z 喷射
     */
    static float yaw(CollisionSnapshot hit) {
        Vec3 v = hit.sourceVelocity(), slip = hit.contactVel();
        double x = -v.x + slip.x * 0.55, z = -v.z + slip.z * 0.55;
        return (float) Math.atan2(x, z);
    }
}
