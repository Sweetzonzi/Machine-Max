package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.api.ParticleEffects;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy.VehicleWaterContact;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy.VehicleWaterContact.Hull;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy.VehicleWaterContact.Wash;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.joml.Quaternionf;

import java.util.IdentityHashMap;
import java.util.Map;

/** 客户端主线程按整车合并入水声和水流声，按左右履带独立定位水花。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class VehicleWaterEffects {
    private static final ResourceLocation SPRAY = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "water_spray");
    private static final ResourceLocation FOAM = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "water_foam");
    private static final Map<VehicleCore, VehicleWaterEffects> ACTIVE = new IdentityHashMap<>();
    private static int frame, remaining;
    private final VehicleWaterContact contact = new VehicleWaterContact();
    private int seen, allowance;
    private long nextImpact, nextWash, nextWake;
    private boolean wet;
    private Vec3 lastPosition;

    private VehicleWaterEffects() {}

    /**
     * 客户端主线程在呈现位姿更新后采集接水状态，远车的浮箱和履带隔刻查询。
     * @param event 客户端 tick 收尾事件
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void tick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) {
            ACTIVE.clear();
            return;
        }
        if (mc.isPaused()) return;
        Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        frame++;
        remaining = switch (mc.options.particles().get()) {
            case ALL -> 24;
            case DECREASED -> 10;
            case MINIMAL -> 0;
        };
        for (var vehicle : ObjectManager.clientAllVehicles.values()) {
            if (vehicle.level != level || vehicle.isRemoved || !vehicle.inLoadedChunk
                    || !ObjectManager.isVehicleActive(vehicle)) continue;
            double distance = camera.distanceToSqr(vehicle.getPosition());
            if (!(distance < 80 * 80)) continue;
            var state = ACTIVE.computeIfAbsent(vehicle, ignored -> new VehicleWaterEffects());
            state.seen = frame;
            boolean far = distance > 32 * 32;
            if (far && (frame + vehicle.getUuid().hashCode()) % 2 != 0) continue;
            state.allowance = far ? 2 : 5;
            state.update(level, vehicle, far);
        }
        ACTIVE.values().removeIf(state -> state.seen != frame);
    }

    /**
     * 客户端主线程在掠地采样前判定浮箱是否已经产生船体水线。
     *
     * @param vehicle 当前载具
     * @return 最近一次近场采样检测到水线时为真，未跟踪时为假
     */
    static boolean isWet(VehicleCore vehicle) {
        var state = ACTIVE.get(vehicle);
        return state != null && state.wet;
    }

    /**
     * 客户端每车每次采样只取一条最显著的履带播放水声，减轻双侧同相叠音。
     * @param level 当前客户端世界
     * @param vehicle 附近载具
     * @param far 是否采用远距采样频率
     */
    private void update(ClientLevel level, VehicleCore vehicle, boolean far) {
        long now = level.getGameTime();
        Vec3 velocity = vehicle.getVelocity();
        double speed = velocity.horizontalDistance();
        if (speed > 0.2 || Math.abs(velocity.y) > 0.45) {
            Vec3 forward = speed > 0.2 ? new Vec3(velocity.x / speed, 0, velocity.z / speed) : new Vec3(0, 0, 1);
            Hull hull = contact.hull(vehicle, forward);
            if (hull != null) {
                double impact = Math.max(-velocity.y, speed * 0.42);
                if (!wet && lastPosition != null && lastPosition.distanceToSqr(vehicle.getPosition()) < 64
                        && now >= nextImpact && impact > 1.15) {
                    splash(level, hull, forward, impact);
                    nextImpact = now + 20;
                    nextWash = now + 6;
                    nextWake = now + 10;
                } else if (speed > 0.4) {
                    wake(level, hull, forward, speed, far);
                }
            }
            wet = hull != null;
            lastPosition = vehicle.getPosition();
        } else {
            // 静置期间跳过浮箱和方块查询，起步时重建接水基线。
            lastPosition = null;
        }

        Wash strongest = null;
        for (var link : vehicle.trackLinks) {
            Wash wash = contact.track(link);
            if (wash == null) continue;
            if (strongest == null || wash.speed() > strongest.speed()) strongest = wash;
            paddle(level, wash, far);
        }
        if (strongest != null && now >= nextWash) {
            float amount = (float) Math.min(1, strongest.speed() / 5);
            boolean deep = strongest.submerged();
            sound(level, strongest.position(), deep ? SoundEvents.PLAYER_SWIM : SoundEvents.BOAT_PADDLE_WATER,
                    (deep ? 0.18f : 0.48f) * amount, deep ? 0.66f : 0.84f + 0.32f * amount);
            nextWash = now + 12 - (int) (amount * 6) + level.random.nextInt(4);
        }
    }

    /**
     * 客户端主线程，整车入水时在两侧各抛一簇飞沫，声源取中点。
     * @param level 当前世界
     * @param hull 可见水线
     * @param forward 水平运动方向
     * @param impact 折算的入水速度，米每秒
     */
    private void splash(ClientLevel level, Hull hull, Vec3 forward, double impact) {
        float scale = (float) Math.min(1.8, 0.8 + impact * 0.13);
        Vec3 side = new Vec3(-forward.z, 0, forward.x);
        burst(level, SPRAY, hull.left(), side, scale);
        burst(level, SPRAY, hull.right(), side.reverse(), scale);
        burst(level, FOAM, hull.left(), forward, scale);
        burst(level, FOAM, hull.right(), forward, scale);
        sound(level, hull.left().lerp(hull.right(), 0.5),
                impact >= 4 ? SoundEvents.PLAYER_SPLASH_HIGH_SPEED : SoundEvents.GENERIC_SPLASH,
                Math.min(1.6f, scale * 0.82f), 0.84f);
    }

    /**
     * 客户端主线程，左右舷白沫向外后方漂散，高速时夹少量飞沫。
     * @param level 当前世界
     * @param hull 可见水线
     * @param forward 水平运动方向
     * @param speed 水平速度，米每秒
     * @param far 远距只保留白沫
     */
    private void wake(ClientLevel level, Hull hull, Vec3 forward, double speed, boolean far) {
        float amount = (float) Math.min(1, speed / 4);
        if (level.random.nextFloat() < 0.12f + amount * 0.58f) {
            Vec3 side = new Vec3(-forward.z, 0, forward.x);
            Vec3 back = forward.scale(-0.55);
            float scale = 0.65f + 0.65f * amount;
            burst(level, FOAM, hull.left(), back.add(side), scale);
            burst(level, FOAM, hull.right(), back.subtract(side), scale);
            if (!far && speed > 2.5 && level.random.nextBoolean()) {
                boolean left = level.random.nextBoolean();
                burst(level, SPRAY, left ? hull.left() : hull.right(), left ? side : side.reverse(), amount);
            }
        }
        if (level.getGameTime() >= nextWake) {
            sound(level, hull.left().lerp(hull.right(), 0.5), SoundEvents.PLAYER_SWIM,
                    0.3f * amount, 0.72f + 0.24f * amount);
            nextWake = level.getGameTime() + 15 + level.random.nextInt(9);
        }
    }

    /**
     * 客户端主线程，深水只在轮边冒泡，浅水按有效划水速度控制白沫与飞沫出现频率。
     * @param level 当前世界
     * @param wash 整条履带的划水结果
     * @param far 远距只保留白沫
     */
    private void paddle(ClientLevel level, Wash wash, boolean far) {
        float amount = (float) Math.min(1, wash.speed() / 5);
        if (level.random.nextFloat() > 0.1f + 0.7f * amount) return;
        Vec3 pos = wash.position(), dir = wash.direction();
        if (wash.submerged()) {
            if (!far && reserve()) level.addParticle(ParticleTypes.BUBBLE, pos.x, pos.y, pos.z, dir.x * 0.08, 0.04, dir.z * 0.08);
            return;
        }
        burst(level, FOAM, pos, dir, 0.65f + 0.6f * amount);
        if (!far && amount > 0.2f) burst(level, SPRAY, pos, dir, 0.45f + 0.72f * amount);
    }

    /**
     * 客户端主线程，同时扣减每车和全局的粒子预算。
     * @return 是否可以生成一簇粒子，声音独立限频
     */
    private boolean reserve() {
        if (allowance <= 0 || remaining <= 0) return false;
        allowance--;
        remaining--;
        return true;
    }

    /**
     * 客户端主线程，水花定义沿局部 +Z 抛射，出生后留在世界空间。
     * @param level 当前世界
     * @param effect 瞬时粒子资源
     * @param pos 水面坐标，米
     * @param direction 水平发射方向
     * @param scale 粒子尺寸、出生偏移和初速的正倍率
     */
    private void burst(ClientLevel level, ResourceLocation effect, Vec3 pos, Vec3 direction, float scale) {
        if (!reserve()) return;
        // 扫掠只检测移动时的接触。先检查整簇的出生范围，包含随机偏移与 Spark 的 0.1 米基础半宽。
        double width = 0.2 + (effect.equals(FOAM) ? 0.56 : 0.34) * scale;
        AABB spawn = AABB.ofSize(pos, width, 0.2 + 0.2 * scale, width);
        if (level.getBlockCollisions(null, spawn).iterator().hasNext()) return;
        var rotation = new Quaternionf().rotationY((float) Math.atan2(direction.x, direction.z));
        ParticleEffects.burst(level, effect, pos, rotation, new Vec3(scale, scale, scale));
    }

    /**
     * 客户端主线程本地播放原版单次采样，稍微打散音高。
     * @param level 当前世界
     * @param pos 声源坐标，米
     * @param sound 原版声音事件
     * @param volume 音量倍率
     * @param pitch 基准音高倍率
     */
    private static void sound(ClientLevel level, Vec3 pos, SoundEvent sound, float volume, float pitch) {
        level.playLocalSound(pos.x, pos.y, pos.z, sound, SoundSource.BLOCKS, volume,
                pitch * (0.94f + level.random.nextFloat() * 0.12f), false);
    }
}
