package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.score_reward.EntityReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PartDestroyReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.SubsystemDisableReward;
import io.github.sweetzonzi.machine_max.common.score_reward.VehicleDestroyReward;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Entry;
import io.github.sweetzonzi.machine_max.network.payload.explosion.ExplosionDetonatePayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesHitPayload.HitEntry;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesSpawnPayload.SpawnEntry;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 客户端主线程唯一的命中回放入口。射手的车体接触或乘员战果能开启录制，维度广播只提供少量短时匹配数据。
 * 不向世界写入对象，也不调用音效或粒子入口。
 */
public final class HitReplayHud implements LayeredDraw.Layer {
    public static final HitReplayHud INSTANCE = new HitReplayHud();
    private static final int CACHE = 1024;
    private static final int WAIT = 6;
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final ArrayDeque<ReplayScene> scenes = new ArrayDeque<>();
    private final ArrayDeque<ReplayScene.Wave> waves = new ArrayDeque<>();
    private final ArrayDeque<Result> results = new ArrayDeque<>();
    private final Map<Integer, Spawn> launches = new LinkedHashMap<>();
    private final Map<Integer, ArrayDeque<Impact>> impacts = new LinkedHashMap<>();
    private final ReplayRenderer renderer = new ReplayRenderer();
    private int now;
    private int order;

    private record Pending(int tick, int id, Entry entry) {}
    private record Result(int tick, PlayerReward reward) {}
    private record Impact(int tick, int order, Vec3 point, Vec3 before, Vec3 after) {}
    private record Spawn(int tick, SpawnEntry entry, Vec3 point) {}

    private HitReplayHud() {}

    /**
     * 客户端主线程接收个人命中。远距离首次命中可能先于 ROI 激活和结构到达，限时等候。
     *
     * @param id 子零件编号
     * @param entry 已校验的射手条目
     */
    public void accept(int id, Entry entry) {
        if (!MMClientConfig.HIT_REPLAY.get()) return;
        Pending contact = new Pending(now, id, entry);
        Level level = Minecraft.getInstance().level;
        if (level != null && attach(level, contact)) return;
        if (pending.size() == CACHE) pending.removeFirst();
        pending.add(contact);
    }

    /**
     * 客户端主线程在弹道管理器覆写速度前保存折点，按服务端条目顺序排列。
     *
     * @param entry 实际碰撞
     * @param before 客户端当前弹速
     */
    public void impact(HitEntry entry, Vec3 before) {
        if (!MMClientConfig.HIT_REPLAY.get()) return;
        if (impacts.size() >= CACHE && !impacts.containsKey(entry.objId())) impacts.remove(impacts.keySet().iterator().next());
        var list = impacts.computeIfAbsent(entry.objId(), key -> new ArrayDeque<>());
        if (list.size() >= 16) list.removeFirst();
        list.add(new Impact(now, ++order, new Vec3(entry.hitX(), entry.hitY(), entry.hitZ()),
                before.normalize(), entry.destroyed() ? Vec3.ZERO
                : new Vec3(entry.newVelX(), entry.newVelY(), entry.newVelZ()).normalize()));
    }

    /**
     * 客户端主线程暂存生成点，用弹种和受击材料区分破片。
     *
     * @param entry 既有弹丸生成条目
     */
    public void spawn(SpawnEntry entry) {
        if (!MMClientConfig.HIT_REPLAY.get()) return;
        if (!Double.isFinite(entry.posX()) || !Double.isFinite(entry.posY()) || !Double.isFinite(entry.posZ())) return;
        if (launches.size() >= CACHE) launches.remove(launches.keySet().iterator().next());
        launches.put(entry.objId(), new Spawn(now, entry, new Vec3(entry.posX(), entry.posY(), entry.posZ())));
    }

    /**
     * 客户端主线程暂存名义波前。只有对应爆炸接触能将球面带进回放。
     *
     * @param packet 起爆参数
     */
    public void explosion(ExplosionDetonatePayload packet) {
        if (!MMClientConfig.HIT_REPLAY.get()) return;
        Vec3 point = SparkMathKt.toVec3(packet.origin());
        float step = packet.params().advancePerStep(), radius = packet.params().maxRadius();
        if (!(step > 0 && radius > 0 && Float.isFinite(step) && Float.isFinite(radius))) return;
        boolean secondary = false;
        for (var scene : scenes) for (var hit : scene.hits) {
            if (now > hit.tick && now - hit.tick < 12 && point.distanceToSqr(hit.point) < 9) secondary = true;
        }
        if (waves.size() == 64) waves.removeFirst();
        waves.add(new ReplayScene.Wave(now, point, step, radius, secondary));
    }

    /**
     * 客户端主线程接收可独立开窗的乘员战果，以及为已有目标补全状态的失效和摧毁事件。
     *
     * @param payload 玩家战果批次
     */
    public void rewards(PlayerRewardBatchPayload payload) {
        if (!MMClientConfig.HIT_REPLAY.get()) return;
        for (var entry : payload.entries()) {
            var reward = entry.reward();
            if (!(reward instanceof EntityReward entity && entity.crew != null
                    || reward instanceof SubsystemDisableReward
                    || reward instanceof PartDestroyReward
                    || reward instanceof VehicleDestroyReward)) continue;
            if (results.size() == 128) results.removeFirst();
            results.add(new Result(now, reward));
        }
    }

    /**
     * 客户端主线程按名义传播距离选择时间最接近的起爆，结果只影响表现。
     *
     * @param point 爆炸实际命中点
     * @param tick 反馈到达时刻
     * @return 最贴近的波前，缺少依据时为空
     */
    private ReplayScene.Wave matchWave(Vec3 point, int tick) {
        ReplayScene.Wave best = null;
        double error = WAIT;
        for (var wave : waves) {
            double distance = point.distanceTo(wave.point());
            if (distance > wave.radius() + 1 || wave.tick() > tick + 1) continue;
            double delta = Math.abs(tick - wave.tick() - distance / wave.speed());
            if (delta <= error) {
                error = delta;
                best = wave;
            }
        }
        return best;
    }

    /**
     * 客户端主线程将接触挂入同车或相邻的命中段，保留最近三个独立场景。
     *
     * @param level 当前世界
     * @param contact 待匹配接触
     * @return 已绑定目标，或超出等待时间
     */
    private boolean attach(Level level, Pending contact) {
        if (now - contact.tick > WAIT) return true;
        if (!(ObjectManager.getDestroyableObject(level, contact.id) instanceof SubPart sub)
                || !(sub.part.assembly instanceof VehicleCore vehicle) || !ObjectManager.isVehicleActive(vehicle)) return false;
        Entry entry = contact.entry;
        Vec3 point = ReplayScene.point(sub, entry);
        var wave = entry.blast() ? matchWave(point, contact.tick) : null;
        select(vehicle, point, entry.projectileId(), wave).add(vehicle, sub, entry, point, wave, now);
        return true;
    }

    /**
     * 客户端主线程解析服务端确认的座位宿主，允许车体结构晚于战果抵达。
     *
     * @param level 当前客户端世界
     * @param reward 带有回放地址的乘员战果
     * @return 已消费该次命中
     */
    private boolean attachCrew(Level level, EntityReward reward) {
        if (!(ObjectManager.getDestroyableObject(level, reward.crew.subPartId()) instanceof SubPart sub)
                || !(sub.part.assembly instanceof VehicleCore vehicle) || !ObjectManager.isVehicleActive(vehicle)) return false;
        Vec3 point = SparkMathKt.toVec3(sub.getPosition());
        var shooter = Minecraft.getInstance().player;
        Vec3 direction = shooter == null ? Vec3.ZERO : point.subtract(shooter.getEyePosition()).normalize();
        select(vehicle, point, 0, null).addCrew(vehicle, sub, reward, point, direction, now);
        return true;
    }

    /**
     * 客户端主线程选择同车或相邻场景，优先复用已经存在的整车轨道。
     *
     * @param vehicle 目标载具
     * @param point 世界坐标
     * @param projectile 弹丸编号，未知时为零
     * @param wave 可选的起爆波前
     * @return 调整至前景的回放段
     */
    private ReplayScene select(VehicleCore vehicle, Vec3 point, int projectile, ReplayScene.Wave wave) {
        ReplayScene selected = null;
        for (var scene : scenes) {
            if (scene.accepts(vehicle.uuid, point, projectile, wave, now)) {
                if (scene.targets.containsKey(vehicle.uuid)) {
                    selected = scene;
                    break;
                }
                if (selected == null) selected = scene;
            }
        }
        if (selected == null) selected = new ReplayScene(point, now);
        scenes.remove(selected);
        scenes.addFirst(selected);
        if (scenes.size() > 3) scenes.removeLast();
        return selected;
    }

    /**
     * 客户端主线程按同一弹丸的最近折点匹配命中，按碰撞顺序串接同 tick 的穿透。
     *
     * @param scene 正在录制的回放
     */
    private void matchShots(ReplayScene scene) {
        for (var hit : scene.hits) {
            if (hit.matched || now - hit.tick > WAIT || hit.entry.projectileId() <= 0) continue;
            var list = impacts.get(hit.entry.projectileId());
            if (list == null) {
                var launch = launches.get(hit.entry.projectileId());
                if (launch != null && hit.incoming.lengthSqr() == 0) {
                    hit.incoming = hit.point.subtract(launch.point).normalize();
                }
                continue;
            }
            Impact nearest = null;
            double best = Double.POSITIVE_INFINITY;
            for (var candidate : list) {
                double distance = hit.point.distanceToSqr(candidate.point);
                if (distance < best) {
                    best = distance;
                    nearest = candidate;
                }
            }
            if (nearest == null) continue;
            list.remove(nearest);
            hit.point = nearest.point;
            hit.matched = true;
            hit.order = nearest.order;
            if (nearest.before.lengthSqr() > .5) hit.incoming = nearest.before;
            hit.outgoing = nearest.after;
            ReplayScene.Hit previous = null;
            ReplayScene.Hit next = null;
            for (var other : scene.hits) {
                if (!other.matched || other.entry.projectileId() != hit.entry.projectileId()) continue;
                if (other.order < hit.order && (previous == null || previous.order < other.order)) previous = other;
                if (other.order > hit.order && (next == null || next.order > other.order)) next = other;
            }
            if (previous != null) hit.previous = previous.point;
            if (next != null) next.previous = hit.point;
        }
    }

    /**
     * 客户端 tick 末匹配从真实受击点附近生成的材料破片，每片至多一条初始轨迹。
     * 有结算点时采用结算点，否则只画客户端已观测到的飞行段。
     *
     * @param level 当前世界
     * @param scene 正在录制的回放
     */
    private void matchFragments(Level level, ReplayScene scene) {
        var manager = ObjectManager.levelProjectileManagers.get(level);
        if (manager == null || launches.isEmpty()) return;
        for (var source : scene.hits) {
            if (source.spall == null || now - source.tick > WAIT) continue;
            var iterator = launches.values().iterator();
            while (iterator.hasNext()) {
                var spawn = iterator.next();
                if (!source.spall.equals(spawn.entry.typeKey()) || spawn.point.distanceToSqr(source.point) > 1
                        || Math.abs(spawn.tick - source.tick) > 3) continue;
                int id = spawn.entry.objId();
                Vec3 end = null;
                for (var hit : scene.hits) {
                    if (hit.entry.projectileId() == id) {
                        hit.fragment = true;
                        if (hit.previous == null) end = hit.point;
                    }
                }
                var list = impacts.get(id);
                if (end == null && list != null && !list.isEmpty()) end = list.getFirst().point;
                if (end == null) {
                    int idx = manager.findIndexByObjId(id);
                    if (idx < 0) continue;
                    end = new Vec3(manager.posX[idx], manager.posY[idx], manager.posZ[idx]);
                }
                if (spawn.point.distanceToSqr(end) < .0001) continue;
                if (scene.spallIds.size() == CACHE) scene.spallIds.remove(scene.spallIds.keySet().iterator().next());
                scene.spallIds.put(id, now);
                if (scene.fragments.size() == 128) scene.fragments.removeFirst();
                Vec3 segment = end.subtract(spawn.point);
                if (segment.lengthSqr() > 36) end = spawn.point.add(segment.normalize().scale(6));
                scene.fragments.add(new ReplayScene.Fragment(Math.max(source.tick, spawn.tick), source.target, spawn.point, end));
                iterator.remove();
            }
        }
    }

    /** 客户端 tick 末合并各包，暂停时冻结本地时钟。 */
    public void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !MMClientConfig.HIT_REPLAY.get()) {
            if (now != 0 || !scenes.isEmpty() || !pending.isEmpty() || !impacts.isEmpty()
                    || !launches.isEmpty() || !waves.isEmpty() || !results.isEmpty()) clear();
            return;
        }
        if (mc.isPaused()) return;
        pending.removeIf(contact -> attach(mc.level, contact));
        scenes.removeIf(scene -> scene.advance(mc.level, now));
        results.removeIf(r -> now - r.tick > WAIT
                || r.reward instanceof EntityReward entity && attachCrew(mc.level, entity));
        for (var scene : scenes) {
            matchShots(scene);
            matchFragments(mc.level, scene);
            for (var result : results) {
                if (result.reward instanceof EntityReward) continue;
                for (var target : scene.targets.values()) {
                    target.reward(result.reward, Math.max(scene.start, result.tick));
                }
            }
        }
        launches.values().removeIf(s -> now - s.tick > WAIT);
        impacts.values().removeIf(list -> list.isEmpty() || now - list.getLast().tick > WAIT);
        waves.removeIf(w -> now - w.tick() > Math.min(100, w.radius() / w.speed() + WAIT));
        ++now;
    }

    /** 客户端主线程在切换世界、退出或关闭回放时释放所有工作数据。 */
    public void clear() {
        pending.clear();
        scenes.clear();
        waves.clear();
        impacts.clear();
        launches.clear();
        results.clear();
        renderer.close();
        now = order = 0;
    }

    /**
     * 客户端 HUD 层绘制最近命中的前景组。
     *
     * @param graphics 游戏 GUI 绘图上下文
     * @param delta 当前帧插值
     */
    @Override
    public void render(@NotNull GuiGraphics graphics, @NotNull DeltaTracker delta) {
        if (scenes.isEmpty() || Minecraft.getInstance().options.hideGui || !MMClientConfig.HIT_REPLAY.get()) return;
        var scene = scenes.getFirst();
        renderer.render(graphics, scene, scene.cursor(now - 1 + delta.getGameTimeDeltaPartialTick(true)));
    }
}
