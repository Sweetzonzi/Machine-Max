package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.score_reward.EntityReward;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Entry;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Feedback;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 同一片空间里连续发生的一段回放。所有时刻以客户端 tick 为单位。 */
final class ReplayScene {
    static final int HOLD = 30;
    static final int MAX_HITS = 512;
    static final int MAX_TARGETS = 3;
    final Vec3 origin;
    final int start;
    int last;
    final LinkedHashMap<UUID, ReplayTarget> targets = new LinkedHashMap<>();
    final Map<UUID, Vec3> extra = new LinkedHashMap<>();
    final ArrayDeque<Hit> hits = new ArrayDeque<>();
    final ReplayLabels labels = new ReplayLabels();
    final ArrayDeque<Wave> waves = new ArrayDeque<>();
    final ArrayDeque<Fragment> fragments = new ArrayDeque<>();
    Vec3 crewDirection = Vec3.ZERO;
    Vec3 direction = Vec3.ZERO;
    float scale;
    float offsetX, offsetY;
    float lastFrame;
    final Map<Integer, Integer> spallIds = new LinkedHashMap<>();

    /** 一次真实接触。锚点跟随命中箱，折线路径使用结算点。 */
    static final class Hit {
        final int tick;
        final ReplayTarget target;
        final ReplayTarget.Body body;
        final Vector3f local;
        final Entry entry;
        final ResourceLocation spall;
        Vec3 point;
        Vec3 incoming = Vec3.ZERO;
        Vec3 outgoing = Vec3.ZERO;
        boolean matched;
        int order;
        Vec3 previous;
        boolean fragment;

        /**
         * 客户端主线程把世界轴偏移转回刚体局部，便于炮塔旋转时贴住表面。
         *
         * @param tick 命中时刻
         * @param target 该车独立的内构展开时刻
         * @param body 受击刚体
         * @param sub 当时的同步子零件
         * @param entry 私有结算反馈
         * @param point 接触点估计，弹丸同步到达后由实际碰撞点校准
         */
        Hit(int tick, ReplayTarget target, ReplayTarget.Body body, SubPart sub, Entry entry, Vec3 point) {
            this.target = target;
            this.tick = tick;
            this.body = body;
            this.entry = entry;
            this.point = point;
            local = entry.contact() != null ? entry.contact().pointLocal().toVector3f()
                    : sub.getQuaternionf().transformInverse(entry.offset().toVector3f());
            var box = sub.hitBoxes.get(entry.hitBoxKey(sub));
            var material = box == null ? null : sub.armorMaterial(box).armor().spall();
            spall = material != null && material.usable() && entry.feedback() != Feedback.EXTERIOR
                    ? material.projectileId() : null;
            incoming = entry.contact() == null ? approach(entry)
                    : new Vec3(sub.getQuaternionf().transform(entry.contact().direction().toVector3f()));
        }

        /**
         * 客户端主线程只按速度回推来弹。普通近战射线只携带单位视线，
         * 未击穿条目的喷射轴是表面法线。MM 弹丸另可用碰撞同步补齐来向。
         *
         * @param entry 实际接触
         * @return 可用于绘制的单位来向，缺失时为零
         */
        static Vec3 approach(Entry entry) {
            if (!entry.penetrated() || entry.blast()) return Vec3.ZERO;
            Vec3 velocity = entry.spray();
            if (entry.projectileId() == 0 && velocity.lengthSqr() <= 1.0001) return Vec3.ZERO;
            return velocity.normalize();
        }
    }

    /** 已匹配起爆点的名义球面。 */
    record Wave(int tick, Vec3 point, float speed, float radius, boolean secondary) {}
    /** 实际生成的破片，终点取命中或客户端弹道采样。 */
    record Fragment(int tick, ReplayTarget target, Vec3 start, Vec3 end) {}

    /**
     * 客户端主线程建立本地坐标系，避免远距离单精度投影丢失细节。
     *
     * @param origin 首次命中点
     * @param tick 首次命中时刻
     */
    ReplayScene(Vec3 origin, int tick) {
        this.origin = origin;
        start = last = tick;
    }

    /**
     * 渲染与回收共用同一只时钟。先用三 tick 反推来向，随后半速展开六 tick 的接触，
     * 最后追随实时节奏。连续点射不重置时钟。
     *
     * @param now 本地时刻
     * @return 整段的播放时刻
     */
    float cursor(float now) {
        float age = now - start;
        return now - 3f - Math.clamp((age - 3f) * .5f, 0f, 6f);
    }

    /**
     * 渲染线程按回放游标展开一辆车的内构。半速区间每个回放 tick 占两个实际 tick，
     * 因此区间内的差值要再计一次，跨越变速点时过渡也持续两个实际 tick。
     *
     * @param time 当前播放时刻
     * @param reveal 该车首次符合展示条件的命中时刻
     * @return 从实心外观到完整剖视的混合比例
     */
    float exposure(float time, int reveal) {
        return Math.clamp(elapsed(time, reveal) * .5f, 0f, 1f);
    }

    /**
     * 客户端渲染线程将游标时间差换算成正常播放速度下的 tick 数，暂停和慢动作共用回放时钟。
     *
     * @param time 播放游标
     * @param event 片段内的事件时刻
     * @return 事件到当前帧的实际播放时长，未到达时为负
     */
    float elapsed(float time, int event) {
        return time - event + Math.max(0f, Math.min(time, start + 6) - event);
    }

    /**
     * 客户端主线程按同车、同弹或同一爆炸的邻近条件选景。零号表示无弹丸编号。
     *
     * @param id 载具编号
     * @param point 世界接触点
     * @param projectile 弹丸编号
     * @param wave 已匹配的波前
     * @param tick 当前时刻
     * @return 是否可延续此场景
     */
    boolean accepts(UUID id, Vec3 point, int projectile, Wave wave, int tick) {
        if (tick - last > HOLD) return false;
        if (targets.containsKey(id)) return true;
        if (wave != null && waves.contains(wave)) return true;
        if (extra.containsKey(id)) return true;
        if (tick - last > 5) return false;
        for (var hit : hits) {
            if (tick - hit.tick > 5) continue;
            if (projectile > 0 && hit.entry.projectileId() == projectile) return true;
            if (point.distanceToSqr(hit.point) <= 12 * 12) return true;
        }
        return false;
    }

    /**
     * 客户端主线程接收本地射手的一条命中。预算外目标仅保留位置提示。
     *
     * @param vehicle 目标装配体
     * @param sub 受击刚体
     * @param entry 命中结算结果
     * @param point 世界接触点
     * @param wave 可能关联的起爆
     * @param tick 接收时刻
     */
    void add(VehicleCore vehicle, SubPart sub, Entry entry, Vec3 point, Wave wave, int tick) {
        last = tick;
        if (wave != null && !waves.contains(wave)) {
            if (waves.size() == 16) waves.removeFirst();
            waves.add(wave);
        }
        var target = target(vehicle, sub, point, tick, entry.feedback() != Feedback.EXTERIOR,
                entry.feedback() == Feedback.DISABLED);
        if (target == null) return;
        var body = target.capture(sub, origin, tick);
        var box = sub.hitBoxes.get(entry.hitBoxKey(sub));
        boolean subsystem = box != null && box.getSubsystem() != null;
        if (entry.feedback() == Feedback.EXTERIOR && subsystem) return;
        target.contact(sub, body, entry, subsystem, tick);
        if (hits.size() == MAX_HITS) hits.removeFirst();
        var hit = new Hit(tick, target, body, sub, entry, point);
        hit.fragment = spallIds.containsKey(entry.projectileId());
        hits.add(hit);
    }

    /**
     * 客户端主线程处理独立的乘员命中。与车体接触共享一辆车和同一条时间线，
     * 没有装甲交点时仅使用观察方向构图，不生成弹道、装甲标记或破片。
     *
     * @param vehicle 目标装配体
     * @param sub 座位宿主
     * @param reward 乘员战果
     * @param point 宿主世界坐标
     * @param direction 从射手看向目标的方向
     * @param tick 记录时刻
     */
    void addCrew(VehicleCore vehicle, SubPart sub, EntityReward reward, Vec3 point, Vec3 direction, int tick) {
        last = tick;
        var target = target(vehicle, sub, point, tick, reward.crew.interior(), true);
        if (target == null) return;
        if (crewDirection.lengthSqr() < .5) crewDirection = direction;
        target.crewContact(sub, target.capture(sub, origin, tick), reward, tick);
    }

    /**
     * 客户端主线程为车体和乘员共用目标预算。超限的普通目标只保留位置提示。
     *
     * @param vehicle 目标装配体
     * @param sub 首次接触的刚体
     * @param point 世界位置
     * @param tick 记录时刻
     * @param interior 允许展开内构
     * @param priority 乘员战果或子系统瘫痪，可优先占用名额
     * @return 场景内的整车快照，超限时为空
     */
    private ReplayTarget target(VehicleCore vehicle, SubPart sub, Vec3 point, int tick, boolean interior, boolean priority) {
        var target = targets.get(vehicle.uuid);
        if (target != null) return target;
        boolean full = targets.size() >= MAX_TARGETS;
        if (full && (!priority || !makeRoom(vehicle.uuid))) {
            if (extra.size() < 12) extra.put(vehicle.uuid, point);
            return null;
        }
        target = new ReplayTarget(vehicle, sub, origin, tick, interior);
        if (full) targets.putFirst(vehicle.uuid, target);
        else targets.put(vehicle.uuid, target);
        return target;
    }

    /**
     * 客户端主线程让乘员或瘫痪目标优先于同一轮射击打落的单个刚体。仅将没有瘫痪记录的单刚体
     * 降为位置提示，同时释放对其几何和轨迹的引用。
     *
     * @param incoming 需要完整展示的目标
     * @return 是否腾出了完整目标名额
     */
    private boolean makeRoom(UUID incoming) {
        var iterator = targets.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var target = entry.getValue();
            if (target.bodies.size() != 1 || !target.disabledModules.isEmpty() || !target.crew.isEmpty()) continue;
            extra.remove(incoming);
            if (extra.size() < 12) {
                for (var hit : hits) {
                    if (hit.target == target) {
                        extra.put(entry.getKey(), hit.point);
                        break;
                    }
                }
            }
            iterator.remove();
            hits.removeIf(hit -> hit.target == target);
            fragments.removeIf(fragment -> fragment.target() == target);
            return true;
        }
        return false;
    }

    /**
     * 客户端 tick 末回收已播完的条目，并只为录制中的目标读取同步姿态。
     *
     * @param level 客户端世界
     * @param now 客户端时钟
     * @return 末次命中的尾帧是否已播放完
     */
    boolean advance(Level level, int now) {
        float time = cursor(now);
        if (time - last >= HOLD) return true;
        while (!hits.isEmpty() && time - hits.getFirst().tick > 16) hits.removeFirst();
        while (!fragments.isEmpty() && time - fragments.getFirst().tick() > 12) fragments.removeFirst();
        for (var target : targets.values()) {
            target.crew.removeIf(member -> time >= member.until);
            for (var member : target.crew) member.sample(time);
        }
        spallIds.values().removeIf(t -> now - t > 16);
        waves.removeIf(w -> (time - w.tick()) > w.radius() / w.speed() + 7);
        if (now - last <= HOLD) {
            for (var target : targets.values()) target.record(level, origin, now);
        }
        return false;
    }

    /**
     * 客户端主线程从同步位置和刚体局部接触或世界偏移还原命中点。
     *
     * @param sub 目标子零件
     * @param entry 命中反馈
     * @return 世界坐标
     */
    static Vec3 point(SubPart sub, Entry entry) {
        Vec3 offset = entry.contact() == null ? entry.offset()
                : new Vec3(sub.getQuaternionf().transform(entry.contact().pointLocal().toVector3f()));
        return SparkMathKt.toVec3(sub.getPosition()).add(offset);
    }
}
