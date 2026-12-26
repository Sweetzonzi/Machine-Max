package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleDefinitionLoader;
import cn.solarmoon.spark_core.particle.client.ParticleEmitterManager;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.DustTrail.Source;
import io.github.sweetzonzi.machine_max.client.render.DustTrail.Surface;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionEffectManager.CollisionSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.client.particle.TerrainParticle;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 客户端主线程在地表接触快照消费后统一分配扬尘。每个有效接地源仅维护一个持续发射器，
 * 停车、离地或切换材质时留在世界中的尘团按自身寿命消散。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class VehicleDustEffects {
    private static final ResourceLocation SAND = effect("dust_sand");
    private static final ResourceLocation RED_SAND = effect("dust_red_sand");
    private static final ResourceLocation EARTH = effect("dust_earth");
    private static final ResourceLocation GRAVEL = effect("dust_gravel");
    private static final ResourceLocation SNOW = effect("dust_snow");
    private static final ResourceLocation RUBBER = effect("tire_smoke");
    private static final Map<Object, VehicleDustEffects> SOURCES = new IdentityHashMap<>();
    private static final int RANGE = 80;

    private final DustTrail trail = new DustTrail();
    private final VehicleCore vehicle;
    private final Source source;
    private ParticleEffectDefinition template;
    private Block ground;
    private ParticleEmitterInstance emitter;
    private CollisionSnapshot hit;
    private double distanceSq;

    /**
     * 客户端主线程为一条履带、一个独立车轮或一个普通部件创建接地源。
     *
     * @param vehicle 消耗扬尘名额的车辆
     * @param source 接触来源，只有独立轮胎允许在硬地滑移时产生胎烟
     */
    private VehicleDustEffects(VehicleCore vehicle, Source source) {
        this.vehicle = vehicle;
        this.source = source;
    }

    /**
     * 客户端主线程在类初始化时定位内置粒子。
     *
     * @param path 粒子定义名称
     * @return 内容包资源标识
     */
    private static ResourceLocation effect(String path) {
        return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, path);
    }

    /**
     * 客户端主线程只收集实际承载且具有新快照的轮面，履带共用一个键。
     *
     * @param wheel 轮面所属子零件
     * @param track 正常工作的履带，独立车轮或断带时为 null
     * @param contact 本轮地表接触完成态
     */
    public static void report(SubPart wheel, TrackLink track, CollisionSnapshot contact) {
        if (!(wheel.part.assembly instanceof VehicleCore vehicle)) return;
        if (contact.impactSpeed() < 2 && (!wheel.isWheelSupported()
                || (contact.sourceVelocity().horizontalDistanceSqr() < 1 && contact.slipSpeed() < 0.9f))) return;
        collect(track == null ? wheel : track, vehicle, wheel.trackLink == null ? Source.TIRE : Source.TRACK, contact);
    }

    /**
     * 客户端主线程汇总普通部件与地形的相对运动。落地、侧擦与托底使用同一部件名额。
     *
     * @param part 接触子零件
     * @param contact 两次消费之间的最强地表扰动
     */
    public static void reportBody(SubPart part, CollisionSnapshot contact) {
        if (part.part.assembly instanceof VehicleCore vehicle) collect(part.part, vehicle, Source.BODY, contact);
    }

    /**
     * 客户端主线程在高速下落骤停但无撞击回调时，核对包围盒底心与实际方块碰撞面。
     * 只向粒子系统提交一次近似着地点，不向接触音、物理或地表破坏系统回写。
     *
     * @param part 急减速的子零件
     * @param track 在位履带，独立轮面或普通部件为 null
     * @param speed 着地前下落速率，至少 4 米每秒
     * @return 在已加载的地形表面上确认近似着地点时为真
     */
    public static boolean reportLanding(SubPart part, TrackLink track, float speed) {
        if (!(part.part.assembly instanceof VehicleCore vehicle)) return false;
        boolean wheel = !part.attr.wheelRadius.isEmpty();
        if (wheel ? !part.isWheelSupported() : !part.attr.blockCollision.collidesWithTerrain()) return false;
        var bounds = part.getPhysicsBoundingBox();
        if (bounds == null) return false;
        var level = part.getLevel();
        Vec3 center = bounds.getCenter();
        double tolerance = wheel ? 0.20 : 0.14;
        BlockPos pos = BlockPos.containing(center.x, bounds.minY - tolerance, center.z);
        if (!level.hasChunkAt(pos)) return false;
        BlockState state = level.getBlockState(pos);
        for (var local : state.getCollisionShape(level, pos).toAabbs()) {
            var box = local.move(pos);
            if (Math.abs(box.maxY - bounds.minY) > tolerance || center.x < box.minX || center.x > box.maxX
                    || center.z < box.minZ || center.z > box.maxZ) continue;
            var point = new Vec3(center.x, box.maxY, center.z);
            var velocity = new Vec3(0, -speed, 0);
            var hit = new CollisionSnapshot(state, velocity, point, velocity, 0,
                    wheel ? part.getMaxWheelRadius() : 0, 0, 0, speed, pos);
            if (wheel) report(part, track, hit);
            else collect(part.part, vehicle, Source.BODY, hit);
            return true;
        }
        return false;
    }

    /**
     * 客户端主线程按对象身份汇总接触。拆装或履带状态变化时使原发射器自然停喷。
     *
     * @param key 履带、轮面子零件或普通部件
     * @param vehicle 拥有接触的车辆
     * @param kind 接触来源
     * @param contact 接触快照
     */
    private static void collect(Object key, VehicleCore vehicle, Source kind, CollisionSnapshot contact) {
        var current = SOURCES.get(key);
        if (current == null || current.vehicle != vehicle || current.source != kind) {
            if (current != null) current.stop();
            current = new VehicleDustEffects(vehicle, kind);
            SOURCES.put(key, current);
        }
        current.trail.include(contact);
    }

    /**
     * 客户端主线程优先分配近处的出尘点。未获得名额的发射器停喷，避免在旧位置继续排尘。
     *
     * @param event 客户端逻辑帧结束事件
     */
    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (SOURCES.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level != null && mc.isPaused()) return;
        Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        ParticleStatus mode = mc.options.particles().get();
        var candidates = new ArrayList<VehicleDustEffects>(SOURCES.size());
        SOURCES.values().removeIf(source -> {
            source.hit = level == null ? null : source.trail.take(source.source, level.random.nextFloat());
            if (level == null || source.vehicle.level != level || source.vehicle.isRemoved
                    || source.hit == null || mode == ParticleStatus.MINIMAL
                    || (source.distanceSq = camera.distanceToSqr(source.hit.worldContactPoint())) > RANGE * RANGE) {
                source.stop();
                return true;
            }
            candidates.add(source);
            return false;
        });
        // 把名额留给瞬时撞击，其余持续接触按镜头距离分配。
        candidates.sort(Comparator.comparing((VehicleDustEffects s) -> s.hit.impactSpeed() < 2)
                .thenComparingDouble(s -> s.distanceSq));
        var budget = new Budget(mode == ParticleStatus.DECREASED);
        for (var source : candidates) {
            if (!budget.available(source.vehicle) || !source.emit(level, mode)) source.stop();
            else budget.reserve(source.vehicle);
        }
    }

    /** 客户端主线程按实际出尘的来源扣减名额，空跑的车轮不占用预算。 */
    static final class Budget {
        private final Map<Object, Integer> used = new IdentityHashMap<>();
        private final int perVehicle;
        private int remaining;

        /**
         * 客户端主线程为当前逻辑帧分配名额。最少粒子档直接停喷。
         *
         * @param reduced 减少粒子档使用较低的单车和全局上限
         */
        Budget(boolean reduced) {
            remaining = reduced ? 12 : 32;
            perVehicle = reduced ? 2 : 4;
        }

        /**
         * 客户端主线程检查本帧可用的接地源名额。
         *
         * @param vehicle 车辆身份
         * @return 全局与单车均有余额时为真
         */
        boolean available(Object vehicle) {
            return remaining > 0 && used.getOrDefault(vehicle, 0) < perVehicle;
        }

        /**
         * 客户端主线程登记一个已排尘或抛出碎屑的接地源。
         *
         * @param vehicle 车辆身份
         */
        void reserve(Object vehicle) {
            remaining--;
            used.merge(vehicle, 1, Integer::sum);
        }
    }

    /**
     * 客户端主线程根据接地表面判断能否扬尘，材质选择独立于雕刻权限。
     *
     * @param state 接触方块
     * @return 表面类型，未识别表面不产生轮面粒子
     */
    private static Surface classify(BlockState state) {
        if (state.is(Blocks.RED_SAND)) return Surface.RED_SAND;
        if (state.is(BlockTags.SAND)) return Surface.SAND;
        if (state.is(BlockTags.SNOW) || state.is(Blocks.POWDER_SNOW)) return Surface.SNOW;
        if (state.is(Blocks.MUD) || state.is(Blocks.MUDDY_MANGROVE_ROOTS)) return Surface.MUD;
        if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.MYCELIUM)) return Surface.GRASS;
        if (state.is(Blocks.GRAVEL)) return Surface.GRAVEL;
        if (state.is(BlockTags.DIRT) || state.is(Blocks.DIRT_PATH)) return Surface.SOIL;
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) return Surface.PAVEMENT;
        return Surface.OTHER;
    }

    /**
     * 客户端主线程在接地处按滑动方向抛出方块碎屑，浮尘沿运动尾流散开。
     *
     * @param level 出尘点所在的客户端世界
     * @param mode 玩家粒子选项，最少档在进入本方法前已过滤
     * @return 本帧是否占用一个接地源名额
     */
    private boolean emit(ClientLevel level, ParticleStatus mode) {
        // 同形方块换材质时，实际地表可能比物理区段快。移动结构只使用其自身接触快照。
        BlockPos terrain = hit.terrainPos();
        if (terrain != null && !level.hasChunkAt(terrain)) return false;
        BlockState state = terrain == null ? hit.blockState() : level.getBlockState(terrain);
        Surface surface = classify(state);
        if (surface == Surface.OTHER) return false;
        Vec3 point = hit.worldContactPoint();
        BlockPos above = BlockPos.containing(point.x, point.y + 0.25, point.z);
        if (!level.hasChunkAt(above) || !level.getFluidState(above).isEmpty()) return false;
        boolean reduced = mode == ParticleStatus.DECREASED;
        float force = surface == Surface.PAVEMENT ? hit.slipSpeed() : hit.disturbance();
        double speed = hit.sourceVelocity().horizontalDistance();
        float scale = DustTrail.scale(surface, level.isRainingAt(above), source, speed, force);
        Vec3 outward = source == Source.BODY ? Vec3.ZERO : DustTrail.outward(hit, vehicle.getPosition());
        boolean debris = surface != Surface.PAVEMENT && distanceSq < 32 * 32
                && scatter(level, state, surface, point, outward, speed, force, reduced);
        if (scale == 0) {
            stop();
            return debris;
        }
        ResourceLocation effect = switch (surface) {
            case SAND -> SAND;
            case RED_SAND -> RED_SAND;
            case GRAVEL -> GRAVEL;
            case SNOW -> SNOW;
            case PAVEMENT -> RUBBER;
            default -> EARTH;
        };
        var definition = ParticleDefinitionLoader.getInstance().getDefinition(effect);
        if (definition == null) return false;
        var manager = ParticleEmitterManager.getInstance();
        if (emitter == null || template != definition || ground != state.getBlock() || !emitter.isEmitting()
                || manager.getEmitter(emitter.getInstanceId()) != emitter
                || emitter.getPosition().distanceToSqr(point) > 64) {
            stop();
            template = definition;
            ground = state.getBlock();
            var colored = surface == Surface.PAVEMENT ? definition
                    : DustTint.apply(definition, state, reduced ? 0 : hit.impactSpeed());
            emitter = new ParticleEmitterInstance(colored, level);
            manager.add(emitter);
        }
        emitter.setVelocity(outward);
        emitter.updateTransform(new Matrix4f().translation((float) point.x, (float) point.y + 0.08f, (float) point.z)
                .rotateY(DustTrail.yaw(hit)).scale(reduced ? scale * 0.72f : scale));
        return true;
    }

    /**
     * 客户端主线程抛出少量短寿命碎屑。使用接触方块的模型贴图与原版重力，
     * 初速度按行进方向、轮面滑动和碰撞强度计算。仅强撞击允许一次抛出多粒。
     *
     * @param level 客户端世界
     * @param state 客户端可见的方块状态
     * @param surface 接触地表
     * @param point 世界接触点
     * @param outward 轮面朝外的水平速度，米每秒
     * @param speed 车体水平速度，米每秒
     * @param force 接触扰动速度，米每秒
     * @param reduced 减少粒子档
     * @return 至少生成一个方块碎屑时为真
     */
    private boolean scatter(ClientLevel level, BlockState state, Surface surface, Vec3 point, Vec3 outward,
                            double speed, float force, boolean reduced) {
        boolean impact = hit.impactSpeed() >= 2;
        double rolling = source == Source.BODY || surface == Surface.GRASS || surface == Surface.MUD ? 0
                : Math.clamp((speed - 2) / 12, 0, 1) * (surface == Surface.GRAVEL ? 0.65 : 0.36);
        double chance = Math.max(rolling, Math.clamp((force - 1) / 6, 0, 1));
        if (!impact && level.random.nextFloat() >= chance * (reduced ? 0.28 : 1)) return false;
        int count = impact && !reduced ? Math.clamp((int) (force * 0.6), 2, 5) : 1;
        Vec3 throwSpeed = hit.contactVel().scale(0.016).add(outward.scale(0.06));
        var pos = hit.terrainPos() != null ? hit.terrainPos() : BlockPos.containing(point.x, point.y - 0.05, point.z);
        var random = level.random;
        for (int i = 0; i < count; i++) {
            var chip = new TerrainParticle(level, point.x + random.triangle(0, 0.22), point.y + 0.08,
                    point.z + random.triangle(0, 0.22), 0, 0, 0, state, pos);
            chip.updateSprite(state, pos);
            chip.setParticleSpeed(Math.clamp(throwSpeed.x, -0.18, 0.18) + random.triangle(0, 0.09),
                    0.065 + random.nextDouble() * 0.09 + Math.min(0.11, force * 0.012),
                    Math.clamp(throwSpeed.z, -0.18, 0.18) + random.triangle(0, 0.09));
            chip.setLifetime(5 + random.nextInt(8));
            chip.scale(surface == Surface.GRAVEL ? 1.6f : 1.1f);
            Minecraft.getInstance().particleEngine.add(chip);
        }
        return true;
    }

    /**
     * 客户端主线程停止生成粒子，交由 Spark 在存量粒子到期后回收实例。
     * 可以在没有发射器的情况下重复调用。
     */
    private void stop() {
        if (emitter != null) {
            emitter.stopEmitting();
            emitter = null;
        }
    }
}
