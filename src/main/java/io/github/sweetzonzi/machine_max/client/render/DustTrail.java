package io.github.sweetzonzi.machine_max.client.render;

import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionEffectManager.CollisionSnapshot;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;

/**
 * 客户端主线程汇总一帧内的真实接地快照。每条履带、独立车轮或普通部件各持有一份。
 */
final class DustTrail {
    enum Surface { SAND, RED_SAND, SOIL, GRAVEL, GRASS, MUD, SNOW, PAVEMENT, OTHER }
    enum Source { TRACK, TIRE, BODY }

    private final ArrayList<CollisionSnapshot> contacts = new ArrayList<>();

    /**
     * 客户端主线程登记一个本轮实际接触的位置与地表。
     *
     * @param next 来自完成物理步的快照
     */
    void include(CollisionSnapshot next) {
        contacts.add(next);
    }

    /**
     * 客户端主线程每帧消费一次。行驶中的履带从接地段后半部选取真实承载轮，
     * 不在悬空处插值。原地转向与普通刮擦选扰动最强的一点。
     *
     * @param source 接触来源
     * @param random 本帧采样值，范围 [0, 1)
     * @return 本轮出尘接触，无接触时为 null
     */
    CollisionSnapshot take(Source source, float random) {
        if (contacts.isEmpty()) return null;
        CollisionSnapshot best = contacts.getFirst();
        double vx = 0, vz = 0;
        if (contacts.size() > 1) {
            for (var hit : contacts) {
                vx += hit.sourceVelocity().x;
                vz += hit.sourceVelocity().z;
                if (hit.disturbance() > best.disturbance()) best = hit;
            }
            if (source == Source.TRACK && best.impactSpeed() < 2
                    && vx * vx + vz * vz > 0.25 * contacts.size() * contacts.size()) {
                best = rearContact(vx, vz, random);
            }
        }
        contacts.clear();
        return best;
    }

    /**
     * 客户端主线程按地速投影均匀抽取后半段接触。倒车时速度反向，出尘段随之交换。
     *
     * @param vx 各承载轮的合计 X 速度，米每秒
     * @param vz 各承载轮的合计 Z 速度，米每秒
     * @param random 本帧采样值，范围 [0, 1)
     * @return 本轮后半段的一个承载点
     */
    private CollisionSnapshot rearContact(double vx, double vz, float random) {
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (var hit : contacts) {
            var p = hit.worldContactPoint();
            double along = p.x * vx + p.z * vz;
            min = Math.min(min, along);
            max = Math.max(max, along);
        }
        double middle = (min + max) * 0.5;
        contacts.removeIf(hit -> hit.worldContactPoint().x * vx + hit.worldContactPoint().z * vz > middle);
        return contacts.get((int) (random * contacts.size()));
    }

    /**
     * 客户端主线程计算尘团尺度。普通接触只看接触点本身，轮面还计入滚动地速。
     *
     * @param surface 出尘处地表
     * @param wet 露天降雨或湿润地面
     * @param source 接触来源
     * @param speed 水平地速，米每秒
     * @param disturbance 接触扰动速度，米每秒
     * @return 世界空间发射器缩放倍率，0 表示不产生悬浮粒子
     */
    static float scale(Surface surface, boolean wet, Source source, double speed, float disturbance) {
        if (wet) return 0;
        float rolling = source == Source.BODY ? 0 : (float) Math.clamp((speed - 1.2) / 10, 0, 1);
        float sliding = Math.clamp((disturbance - 0.9f) / 6, 0, 1);
        float amount = switch (surface) {
            case SAND, RED_SAND -> rolling + sliding * 0.85f;
            case SOIL -> (rolling + sliding * 0.8f) * 0.70f;
            case GRAVEL -> (rolling + sliding * 0.8f) * 0.53f;
            case GRASS -> sliding * 0.36f;
            case SNOW -> (rolling + sliding * 0.7f) * 0.78f;
            case PAVEMENT -> source == Source.TIRE ? Math.clamp((disturbance - 4f) / 8f, 0, 0.65f) : 0;
            case MUD, OTHER -> 0;
        };
        return amount < 0.08f ? 0 : Math.min(1.28f, 0.30f + amount);
    }

    /**
     * 客户端主线程确定喷射方向，行进时偏向车后方，静止空转按接触点运动方向。
     *
     * @param hit 当前接触点与速度
     * @return 绕世界 Y 轴旋转的弧度，粒子资源沿局部 +Z 喷射
     */
    static float yaw(CollisionSnapshot hit) {
        Vec3 v = hit.sourceVelocity(), slip = hit.contactVel();
        return (float) Math.atan2(-v.x + slip.x * 0.55, -v.z + slip.z * 0.55);
    }

    /**
     * 客户端主线程给车轮和履带两侧的浮尘一个向外的初速度。中央接触和原地空转无侧偏。
     *
     * @param hit 承载接触
     * @param center 车辆形心的世界坐标
     * @return 垂直于行进方向的水平速度，米每秒
     */
    static Vec3 outward(CollisionSnapshot hit, Vec3 center) {
        Vec3 v = hit.sourceVelocity();
        double speed = v.horizontalDistance();
        if (speed < 0.5) return Vec3.ZERO;
        Vec3 p = hit.worldContactPoint();
        double side = ((p.x - center.x) * v.z - (p.z - center.z) * v.x) / speed;
        double factor = Math.clamp(side * 1.8, -1, 1) * Math.min(0.19, 1.65 / speed);
        return new Vec3(v.z * factor, 0, -v.x * factor);
    }
}
