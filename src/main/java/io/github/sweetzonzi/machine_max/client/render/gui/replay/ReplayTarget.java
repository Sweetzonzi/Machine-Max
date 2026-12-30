package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.animation.model.origin.OPolygon;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.client.render.gui.XrayOutline;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.score_reward.EntityKillReward;
import io.github.sweetzonzi.machine_max.common.score_reward.EntityReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PartDestroyReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.SubsystemDisableReward;
import io.github.sweetzonzi.machine_max.common.score_reward.VehicleDestroyReward;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Entry;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Feedback;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.locale.Language;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户端回放中的一辆载具。只持有外观、子系统和乘员的几何、寻址键和位姿样本，
 * 目标离开同步范围或解体后仍能播完。渲染与采样都在客户端主线程。
 */
final class ReplayTarget {
    private final boolean interior;
    int revealTick = Integer.MAX_VALUE;
    final Map<Integer, Body> bodies = new LinkedHashMap<>();
    final Body anchor;
    private record Module(int owner, int index) {}
    private final Map<Module, ReplayDamage> modules = new LinkedHashMap<>();
    final List<ReplayDamage> disabledModules = new ArrayList<>();
    final List<ReplayCrew> crew = new ArrayList<>();
    private static final int MAX_CREW = 32;
    int destroyed = Integer.MAX_VALUE;
    static final int MAX_CUBES = 6144;
    static final int MAX_MODULE_CUBES = 4096;
    private final int shellLimit;
    private int remaining = MAX_CUBES;
    private int moduleBudget = MAX_MODULE_CUBES;

    /** 单根外观骨骼或子系统命中箱的静态表面。 */
    static final class Surface {
        final String key;
        @Nullable final ReplayDamage module;
        final float[] vertices;
        final int cubeCount;

        /**
         * 客户端主线程保存本段回放所需的独立几何。
         *
         * @param key 骨骼名
         * @param module 子系统显色轨道，普通外观为空
         * @param vertices 刚体局部四边形顶点
         * @param cubeCount 实际计入预算的立方体数
         */
        private Surface(String key, @Nullable ReplayDamage module, float[] vertices, int cubeCount) {
            this.key = key;
            this.module = module;
            this.vertices = vertices;
            this.cubeCount = cubeCount;
        }

        /**
         * 客户端采集时识别 Spark 声明的可见面。
         *
         * @param face 模型四边形
         * @return 四个原始 UV 分量至少一个非零
         */
        private static boolean hasUv(OPolygon face) {
            return face.getU1() != 0 || face.getV1() != 0 || face.getU2() != 0 || face.getV2() != 0;
        }

        /**
         * 客户端采集超出配额的外观骨骼时，按表面积优先保留车体、炮管和装甲等大块轮廓。
         *
         * @param cube 模型立方体
         * @return 局部表面积的一半
         */
        private static double area(OCube cube) {
            Vec3 size = cube.getSize();
            return Math.abs(size.x * size.y) + Math.abs(size.y * size.z) + Math.abs(size.z * size.x);
        }

        /**
         * 客户端主线程烘焙可见面。与 AssemblyHud3D 的普通绘制和强制绘制对应，
         * 外观只收有 UV 的面，命中箱只有在获准展示其绑定的子系统时才收全部面。
         *
         * @param bone 模型骨骼
         * @param modelToBody 模型根到刚体局部的变换
         * @param hitBox 是否为声明的命中箱
         * @param module 允许显示的子系统轨道，未绑定或仅显示外观时为空
         * @param budget 本层可用的立方体数
         * @return 可绘制的几何，无可见面时为空
         */
        @Nullable
        static Surface bake(OBone bone, Matrix4f modelToBody, boolean hitBox, @Nullable ReplayDamage module, int budget) {
            if (hitBox && module == null) return null;
            int capacity = Math.min(bone.getCubes().size(), budget);
            if (capacity == 0) return null;
            var transform = new Matrix4f(modelToBody).mul(bone.applyTransformToLocal(new Matrix4f(), null));
            float[] vertices = new float[capacity * 6 * 4 * 3];
            int i = 0, count = 0;
            var point = new Vector3f();
            List<OCube> cubes = bone.getCubes();
            if (!hitBox && capacity < cubes.size()) {
                cubes = new ArrayList<>(cubes);
                cubes.sort(Comparator.comparingDouble(Surface::area).reversed());
            }
            for (var cube : cubes) {
                int start = i;
                var local = new Matrix4f(transform).mul(cube.buildLocalTransformMatrix());
                for (var face : cube.getPolygonSet()) {
                    if (!hitBox && !hasUv(face)) continue;
                    for (var v : face.getVertexes()) {
                        point.set(v.getX(), v.getY(), v.getZ()).mulPosition(local);
                        vertices[i++] = point.x;
                        vertices[i++] = point.y;
                        vertices[i++] = point.z;
                    }
                }
                if (i > start && ++count == capacity) break;
            }
            if (count == 0) return null;
            return new Surface(bone.getName(), module, i == vertices.length ? vertices : Arrays.copyOf(vertices, i), count);
        }
    }

    /** 一个独立运动的子零件。 */
    static final class Body {
        final int id;
        final int partRoot;
        final ReplayTrack track = new ReplayTrack();
        final Vector3f min = new Vector3f(Float.POSITIVE_INFINITY);
        final Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY);
        final List<Surface> surfaces = new ArrayList<>();
        int destroyed = Integer.MAX_VALUE;

        /**
         * 客户端主线程保存部件归属，用于解析部件摧毁战果。
         *
         * @param sub 被采样的子零件
         */
        Body(SubPart sub) {
            id = sub.getId();
            partRoot = sub.part.rootSubPart.getId();
        }

        /**
         * 客户端主线程同步采集刚体位姿与轮廓耐久，避免接触物理线程的刚体。
         *
         * @param sub 当前同步实例
         * @param origin 本段回放的世界原点
         * @param tick 采样时刻
         */
        void record(SubPart sub, Vec3 origin, int tick) {
            track.put(tick, SparkMathKt.toVec3(sub.getPosition()).subtract(origin).toVector3f(),
                    sub.getQuaternionf(), XrayOutline.healthByte(sub));
        }
    }

    /**
     * 客户端主线程在首次命中时记录整车，以根部件或碰撞箱较多的部件为跟踪基准。
     *
     * @param vehicle 客户端已登记的目标
     * @param hit 首次命中的子零件
     * @param origin 场景原点
     * @param tick 初始时刻
     * @param interior 本次反馈允许展示内构
     */
    ReplayTarget(VehicleCore vehicle, SubPart hit, Vec3 origin, int tick, boolean interior) {
        this.interior = interior;
        // 先统计整车实际需求。固定按部件遍历顺序耗尽外观额度会截掉后面的炮管和侧裙。
        var installed = vehicle.getTopology().installedParts();
        var sizes = new IntArrayList();
        int moduleCubes = 0;
        for (var part : installed) for (var sub : part.subParts.values()) {
            for (var bone : sub.getBones().values()) {
                if (bone.getCubes().isEmpty()) continue;
                String name = bone.getName();
                if (sub.attr.hitBoxes.containsKey(name)) {
                    var box = sub.hitBoxes.get(name);
                    if (interior && box != null && box.getSubsystem() != null) moduleCubes += bone.getCubes().size();
                } else if (!sub.attr.interactBoxes.containsKey(name)) {
                    int count = 0;
                    for (var cube : bone.getCubes()) {
                        for (var face : cube.getPolygonSet()) {
                            if (!Surface.hasUv(face)) continue;
                            count++;
                            break;
                        }
                    }
                    if (count > 0) sizes.add(count);
                }
            }
        }
        shellLimit = shellLimit(sizes, moduleCubes);
        var root = vehicle.partMap.get(vehicle.uuid);
        if (root == null) root = installed.stream()
                .max(java.util.Comparator.comparingInt(part -> part.rootSubPart.hitBoxes.size())).orElse(null);
        anchor = capture(root == null ? hit.part.rootSubPart : root.rootSubPart, origin, tick);
        capture(hit, origin, tick);
        for (var part : installed) {
            for (var sub : part.subParts.values()) capture(sub, origin, tick);
        }
    }

    /**
     * 客户端主线程为绑定的内构留出实际用量，外观共享余量。小骨骼用足所需，
     * 大骨骼均分余量，让超限模型的细节取舍与部件遍历顺序无关。
     *
     * @param sizes 每根外观骨骼的可见立方体数，临时列表按升序原地排列
     * @param moduleCubes 允许展示的内构立方体总数
     * @return 单根外观骨骼的采集上限，整车还受剩余总量约束
     */
    static int shellLimit(IntArrayList sizes, int moduleCubes) {
        int available = MAX_CUBES - Math.min(MAX_MODULE_CUBES, moduleCubes);
        Arrays.sort(sizes.elements(), 0, sizes.size());
        for (int i = 0; i < sizes.size(); i++) {
            int share = available / (sizes.size() - i);
            if (sizes.getInt(i) > share) return Math.max(1, share);
            available -= sizes.getInt(i);
        }
        return MAX_CUBES;
    }

    /**
     * 客户端主线程分别采集外观与内构。命中箱按声明识别，子系统按实际绑定解析，支持跨子零件寻址。
     *
     * @param sub 同步实例
     * @param origin 场景原点
     * @param tick 记录时刻
     * @return 对应的刚体轨道
     */
    Body capture(SubPart sub, Vec3 origin, int tick) {
        Body existing = bodies.get(sub.getId());
        if (existing != null) return existing;
        Body body = new Body(sub);
        bodies.put(body.id, body);
        body.record(sub, origin, tick);
        var point = new Vector3f();
        var modelToBody = sub.attr.getModelToBodyLocal(sub.part.variant);
        for (var bone : sub.getBones().values()) {
            String name = bone.getName();
            boolean hitBox = sub.attr.hitBoxes.containsKey(name);
            if (!hitBox && sub.attr.interactBoxes.containsKey(name)) continue;
            ReplayDamage module = null;
            if (hitBox && interior) {
                var box = sub.hitBoxes.get(name);
                var system = box == null ? null : box.getSubsystem();
                if (system != null) {
                    var host = system.getSubPart();
                    int index = host.subsystemIndex(system);
                    module = index < 0 ? new ReplayDamage(system.getName())
                            : modules.computeIfAbsent(new Module(host.getId(), index), id -> new ReplayDamage(system.getName()));
                }
            }
            int budget = Math.min(remaining, hitBox ? moduleBudget : shellLimit);
            var surface = Surface.bake(bone, modelToBody, hitBox, module, budget);
            if (surface == null) continue;
            for (int i = 0; i < surface.vertices.length; i += 3) {
                point.set(surface.vertices[i], surface.vertices[i + 1], surface.vertices[i + 2]);
                body.min.min(point);
                body.max.max(point);
            }
            if (module != null && module.pose == null) module.locate(body.track, surface.vertices);
            body.surfaces.add(surface);
            remaining -= surface.cubeCount;
            if (hitBox) moduleBudget -= surface.cubeCount;
        }
        return body;
    }

    /**
     * 客户端 tick 末沿运行时编号跟踪拆分后的原部件，离场时停在最后一帧。
     *
     * @param level 当前世界
     * @param origin 场景原点
     * @param tick 采样时刻
     */
    void record(Level level, Vec3 origin, int tick) {
        for (Body body : bodies.values()) {
            if (ObjectManager.getDestroyableObject(level, body.id) instanceof SubPart sub
                    && sub.part.assembly instanceof VehicleCore vehicle && ObjectManager.isVehicleActive(vehicle)) {
                body.record(sub, origin, tick);
            }
        }
        for (var entry : modules.entrySet()) {
            var track = entry.getValue();
            if (tick < track.damaged || tick >= track.disabled) continue;
            var id = entry.getKey();
            if (!(ObjectManager.getDestroyableObject(level, id.owner) instanceof SubPart host)) continue;
            var system = host.subsystemAt(id.index);
            if (system != null) track.sample(tick, system.getDurability(), system.getMaxDurability());
        }
    }

    /**
     * 客户端主线程判断本次接触能否展示内构。爆炸直接损坏子系统时可以没有穿甲结果。
     *
     * @param entry 本次接触
     * @param subsystem 命中箱是否绑定子系统
     * @return 是否足以展开该车内构
     */
    static boolean reveals(Entry entry, boolean subsystem) {
        if (entry.feedback() == Feedback.NONE || entry.feedback() == Feedback.EXTERIOR
                || entry.trackAbsorbed() || entry.ricochet()) return false;
        return entry.penetrated() || entry.blast() && subsystem
                && (entry.feedback() == Feedback.DAMAGED || entry.feedback() == Feedback.DISABLED);
    }

    /**
     * 客户端主线程记录本车首次有效穿透和各子系统结算时刻。连射中的未击穿接触保持已展开的状态。
     *
     * @param sub 受击子零件
     * @param body 受击刚体
     * @param entry 射手结算条目
     * @param subsystem 命中箱是否绑定子系统
     * @param tick 命中时刻
     */
    void contact(SubPart sub, Body body, Entry entry, boolean subsystem, int tick) {
        if (!interior) return;
        if (reveals(entry, subsystem)) reveal(sub.level, tick);
        if (!subsystem) return;
        Feedback feedback = entry.feedback();
        for (var surface : body.surfaces) {
            if (surface.module == null || !surface.key.equals(entry.hitBoxKey(sub))) continue;
            if (feedback == Feedback.DAMAGED) surface.module.damaged = Math.min(surface.module.damaged, tick);
            if (feedback == Feedback.DISABLED) {
                surface.module.locate(body.track, surface.vertices);
                disable(surface.module, tick);
            }
        }
    }

    /**
     * 客户端主线程在首次展开该车时采集各座位的同步乘员，空座不产生模型。
     *
     * @param level 当前世界
     * @param tick 首次获准展示的时刻
     */
    private void reveal(Level level, int tick) {
        if (revealTick != Integer.MAX_VALUE) return;
        revealTick = tick;
        for (var body : bodies.values()) {
            if (!(ObjectManager.getDestroyableObject(level, body.id) instanceof SubPart host)) continue;
            for (var system : host.ownSubsystems()) {
                if (crew.size() >= MAX_CREW) return;
                if (system instanceof SeatSubsystem seat && seat.isOccupied()) {
                    captureMember(body, seat, seat.getPassengerId(), tick);
                }
            }
        }
    }

    /**
     * 客户端主线程按战果中的座椅定位。已死亡、离座的乘员也能占用原来的位置。
     * 只在内构模式接受座位序号，不能由座椅本身的耐久推断乘员结果。
     *
     * @param sub 战果指向的宿主
     * @param body 已记录的宿主轨道
     * @param reward 射手收到的乘员战果
     * @param tick 记录时刻
     */
    void crewContact(SubPart sub, Body body, EntityReward reward, int tick) {
        if (!interior || !reward.crew.interior()
                || !(sub.subsystemAt(reward.crew.seatIndex()) instanceof SeatSubsystem seat)) return;
        reveal(sub.level, tick);
        boolean kill = reward instanceof EntityKillReward;
        for (var member : crew) {
            if (member.match(body.track, reward.crew.seatIndex(), reward.entityId, tick)) {
                member.strike(tick, kill);
                return;
            }
        }
        if (crew.size() >= MAX_CREW) {
            var expendable = crew.stream().filter(member -> !member.hasResult()).findFirst();
            if (expendable.isEmpty()) return;
            crew.remove(expendable.get());
        }
        var member = captureMember(body, seat, reward.entityId, tick);
        if (member != null) member.strike(tick, kill);
    }

    /**
     * 客户端主线程只保留乘员的静态模型与显示名，不持有实体引用。
     *
     * @param body 座位宿主
     * @param seat 已解析的座位
     * @param id 同维度实体编号
     * @param tick 该次在座开始展示的时刻
     * @return 乘员快照，缺少可用几何时为空
     */
    @Nullable
    private ReplayCrew captureMember(Body body, SeatSubsystem seat, int id, int tick) {
        var entity = seat.getLevel().getEntity(id) instanceof LivingEntity living ? living : null;
        var model = ReplayCrewModel.capture(seat, entity);
        if (model == null) return null;
        String name = entity == null ? Language.getInstance().getOrDefault("subsystem.machine_max.seat")
                : entity.getDisplayName().getString();
        var member = new ReplayCrew(body.track, seat.getSubPart().subsystemIndex(seat), id, tick, model, seat.getName(), name);
        crew.add(member);
        return member;
    }

    /**
     * 客户端主线程把碰撞反馈和个人战果合并为同一次瘫痪。部件整体摧毁不会为每个子系统生成标注。
     *
     * @param track 已确认的模块
     * @param tick 结果时刻
     */
    private void disable(ReplayDamage track, int tick) {
        if (track.disabled == Integer.MAX_VALUE && track.pose != null) disabledModules.add(track);
        track.disabled = Math.min(track.disabled, tick);
    }

    /**
     * 客户端主线程按现有战果的目标编号补全跨部件失效和摧毁结果。
     *
     * @param reward 服务端战果
     * @param tick 本地接收时刻
     */
    void reward(PlayerReward reward, int tick) {
        if (!interior) return;
        if (reward instanceof VehicleDestroyReward kill && bodies.containsKey(kill.subPartId)) {
            destroyed = Math.min(destroyed, tick);
        } else if (reward instanceof PartDestroyReward part && bodies.containsKey(part.subPartId)) {
            for (Body body : bodies.values()) {
                if (body.partRoot == part.subPartId) body.destroyed = Math.min(body.destroyed, tick);
            }
        } else if (reward instanceof SubsystemDisableReward module) {
            var track = modules.get(new Module(module.subPartId, module.subsystemIndex));
            if (track != null) disable(track, tick);
        }
    }
}
