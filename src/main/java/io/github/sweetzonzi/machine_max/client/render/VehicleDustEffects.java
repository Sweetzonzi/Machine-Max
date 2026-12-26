package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleDefinitionLoader;
import cn.solarmoon.spark_core.particle.client.ParticleEmitterManager;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.DustTrail.Surface;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionEffectManager.CollisionSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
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
 * 客户端主线程在轮面快照消费后统一分配扬尘。每个有效接地源仅维护一个持续发射器，
 * 松开油门、离地或切换材质时留在世界中的尘团按自身寿命消散。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class VehicleDustEffects {
    private static final ResourceLocation SAND = effect("dust_sand");
    private static final ResourceLocation RED_SAND = effect("dust_red_sand");
    private static final ResourceLocation EARTH = effect("dust_earth");
    private static final ResourceLocation SNOW = effect("dust_snow");
    private static final ResourceLocation RUBBER = effect("tire_smoke");
    private static final Map<Object, VehicleDustEffects> SOURCES = new IdentityHashMap<>();
    private static final int RANGE = 80;

    private final DustTrail trail = new DustTrail();
    private final VehicleCore vehicle;
    private final boolean tire;
    private ParticleEmitterInstance emitter;
    private CollisionSnapshot hit;
    private double distanceSq;

    /**
     * 客户端主线程为一条履带或一个独立车轮创建接地源。
     *
     * @param vehicle 消耗扬尘名额的车辆
     * @param tire 独立轮面允许在硬地滑移时产生胎烟，履带的负重轮除外
     */
    private VehicleDustEffects(VehicleCore vehicle, boolean tire) {
        this.vehicle = vehicle;
        this.tire = tire;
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
        if (!wheel.isWheelSupported() || !(wheel.part.assembly instanceof VehicleCore vehicle)) return;
        if (contact.sourceVelocity().horizontalDistanceSqr() < 1 && contact.slipSpeed() < 0.9f) return;
        Object key = track == null ? wheel : track;
        var source = SOURCES.get(key);
        if (source == null || source.vehicle != vehicle) {
            if (source != null) source.stop();
            source = new VehicleDustEffects(vehicle, wheel.trackLink == null);
            SOURCES.put(key, source);
        }
        source.trail.include(contact);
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
            source.hit = source.trail.take();
            if (level == null || source.vehicle.level != level || source.vehicle.isRemoved
                    || source.hit == null || mode == ParticleStatus.MINIMAL
                    || (source.distanceSq = camera.distanceToSqr(source.hit.worldContactPoint())) > RANGE * RANGE) {
                source.stop();
                return true;
            }
            candidates.add(source);
            return false;
        });
        candidates.sort(Comparator.comparingDouble(s -> s.distanceSq));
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
        if (state.is(BlockTags.DIRT) || state.is(Blocks.DIRT_PATH) || state.is(Blocks.GRAVEL)) return Surface.SOIL;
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
        Surface surface = classify(hit.blockState());
        if (surface == Surface.OTHER) return false;
        Vec3 point = hit.worldContactPoint();
        BlockPos above = BlockPos.containing(point.x, point.y + 0.25, point.z);
        if (!level.hasChunkAt(above) || !level.getFluidState(above).isEmpty()) return false;
        boolean reduced = mode == ParticleStatus.DECREASED;
        float slip = hit.slipSpeed();
        float scale = DustTrail.scale(surface, level.isRainingAt(above), tire, hit.sourceVelocity().horizontalDistance(), slip);
        boolean debris = surface != Surface.PAVEMENT && slip > 1 && distanceSq < 32 * 32
                && level.random.nextFloat() < Math.min(1, slip / 7f) * (reduced ? 0.25f : 1f);
        if (debris) {
            Vec3 v = hit.contactVel();
            level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK, hit.blockState()),
                    point.x, point.y + 0.08, point.z, v.x * 0.04, 0.08 + level.random.nextDouble() * 0.14, v.z * 0.04);
        }
        if (scale == 0) {
            stop();
            return debris;
        }
        ResourceLocation effect = switch (surface) {
            case SAND -> SAND;
            case RED_SAND -> RED_SAND;
            case SNOW -> SNOW;
            case PAVEMENT -> RUBBER;
            default -> EARTH;
        };
        var definition = ParticleDefinitionLoader.getInstance().getDefinition(effect);
        if (definition == null) return false;
        var manager = ParticleEmitterManager.getInstance();
        if (emitter == null || emitter.getDefinition() != definition || !emitter.isEmitting()
                || manager.getEmitter(emitter.getInstanceId()) != emitter
                || emitter.getPosition().distanceToSqr(point) > 64) {
            stop();
            emitter = new ParticleEmitterInstance(definition, level);
            manager.add(emitter);
        }
        emitter.updateTransform(new Matrix4f().translation((float) point.x, (float) point.y + 0.13f, (float) point.z)
                .rotateY(DustTrail.yaw(hit)).scale(reduced ? scale * 0.72f : scale));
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
