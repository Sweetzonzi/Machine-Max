package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
import cn.solarmoon.spark_core.sound.ISoundSpreader;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyGeometry;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.jetbrains.annotations.NotNull;

import java.util.IdentityHashMap;
import java.util.UUID;

/** 客户端主线程按装配体实例维护一条掠地航迹和一个随动风声源。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class AssemblyEffects implements ISoundSpreader {
    private static final IdentityHashMap<IPartAssembly, AssemblyEffects> ACTIVE = new IdentityHashMap<>();
    private static final Vec3 UP = new Vec3(0, 1, 0);
    private final IPartAssembly owner;
    private final AssemblyGeometry geometry;
    private long generation;
    private boolean submitted, complete, wash, audio;
    private Vec3 velocity, center, previousOffset;
    private boolean passed;
    private SurfaceWash trail;
    private UUID wind;
    private float volume;

    private AssemblyEffects(IPartAssembly owner) {
        this.owner = owner;
        geometry = owner.getAssemblyGeometry();
        generation = geometry.generation();
    }

    /**
     * 客户端主线程在对象结算前提交一次宿主运动。客户端机体镜像无需权威物理挂入。
     * @param owner 当前世界的装配体实例
     * @param position 用于距离粗筛的呈现位置（格）
     * @param velocity 与位置配对的世界速度（格每秒）
     */
    public static void submit(IPartAssembly owner, Vec3 position, Vec3 velocity) {
        var mc = Minecraft.getInstance();
        if (mc.level != owner.getLevel() || mc.isPaused() || owner.getAssemblyGeometry() == null) return;
        double speed = velocity.lengthSqr();
        if (!Double.isFinite(speed) || speed <= 16 * 16) return;
        double distance = mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(position);
        boolean wash = distance < 72 * 72 && velocity.horizontalDistanceSqr() > 22 * 22
                && mc.options.particles().get() != ParticleStatus.MINIMAL;
        boolean audio = distance < 32 * 32 && mc.options.getSoundSourceVolume(SoundSource.MASTER) > 0
                && mc.options.getSoundSourceVolume(SoundSource.NEUTRAL) > 0;
        if (!wash && !audio) return;
        var state = ACTIVE.computeIfAbsent(owner, AssemblyEffects::new);
        if (state.generation != state.geometry.generation()) {
            state.stop();
            state.generation = state.geometry.generation();
        }
        state.submitted = true;
        state.velocity = velocity;
        state.wash = wash;
        state.audio = audio;
    }

    /**
     * 客户端主线程在对象管理器遍历前开启本世界有需求的批次。
     * @param event 当前维度刻末事件
     */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void begin(LevelTickEvent.Post event) {
        if (!event.getLevel().isClientSide()) return;
        for (var state : ACTIVE.values()) {
            if (state.submitted && state.getLevel() == event.getLevel()
                    && state.generation == state.geometry.generation()) state.geometry.beginPresentation();
        }
    }

    /**
     * 客户端主线程在全部子件贡献完毕后发布几何。后续换装仍可使本次发布失效。
     * @param event 当前维度刻末事件
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void finish(LevelTickEvent.Post event) {
        if (!event.getLevel().isClientSide()) return;
        for (var state : ACTIVE.values()) {
            if (state.getLevel() == event.getLevel() && state.geometry.collecting()) {
                state.geometry.finishPresentation();
                state.complete = true;
            }
        }
    }

    /**
     * 客户端主线程在船体水线判定后、地表粒子预算分配前消费本刻的完整结果。
     * @param mc 客户端，调用方跳过暂停刻
     */
    static void tick(Minecraft mc) {
        for (var it = ACTIVE.values().iterator(); it.hasNext();) {
            var state = it.next();
            var sample = state.owner.getPresentationGeometry();
            if (!state.submitted || !state.complete || sample == null || state.getLevel() != mc.level
                    || state.generation != state.geometry.generation()
                    || state.owner instanceof VehicleCore v && (v.isRemoved || !v.inLoadedChunk)) {
                state.stop();
                it.remove();
                continue;
            }
            state.submitted = state.complete = false;
            state.update(sample, mc.gameRenderer.getMainCamera().getPosition());
        }
    }

    /**
     * 客户端主线程以几何中心定位声音、以世界盒底面中心探测地表。
     * @param sample 当前宿主完整的呈现结果
     * @param listener 听者世界位置（格）
     */
    private void update(AssemblyGeometry.Sample sample, Vec3 listener) {
        var world = sample.worldBounds();
        var next = world.getCenter();
        double stepLimit = 6 + velocity.length() * 0.1;
        if (center != null && center.distanceToSqr(next) > stepLimit * stepLimit) resetHistory();
        center = next;
        if (audio) updateSound(sample.shapeVolume(), center.subtract(listener));
        else stopSoundLoop();
        if (wash && !(owner instanceof VehicleCore v && VehicleWaterEffects.isWet(v))) {
            if (trail == null) trail = new SurfaceWash();
            var box = sample.localBounds();
            double span = TargetAcquisition.orientedBoxExtent(box.getXsize(), box.getYsize(), box.getZsize(),
                    UP, sample.referenceRotation());
            trail.flyby(getLevel(), new Vec3(center.x, world.minY, center.z), velocity, span);
        } else if (trail != null) trail.stop();
    }

    /**
     * 客户端主线程由速度和形状体积设置有上限的风声增益。投影或关节变化不改变体积。
     * @param shapeVolume 建模体积（格³）
     * @param offset 听者指向装配体中心的世界向量（格）
     */
    private void updateSound(double shapeVolume, Vec3 offset) {
        double speed = velocity.length();
        volume = windGain(speed, shapeVolume);
        if (wind == null && volume > 0) {
            wind = playSpreadingSound(SoundEvents.ELYTRA_FLYING, SoundSource.NEUTRAL, 3, 2, true);
        }
        if (offset.lengthSqr() > 20 * 20) passed = false;
        if (!passed && previousOffset != null && crossesListener(previousOffset, offset, speed)) {
            passed = true;
            SpreadingSoundHelper.playSpreadingSound(getLevel(), SoundEvents.BREEZE_SLIDE, SoundSource.NEUTRAL,
                    center, velocity, 0.85f, 2 * volume);
        }
        previousOffset = offset;
    }

    /** 客户端主线程将速度（格每秒）及形状体积（格³）映射到 [0, 0.45]。 */
    static float windGain(double speed, double volume) {
        double size = Math.cbrt(volume);
        return (float) (0.45 * Math.clamp((speed - 16) / 54, 0, 1) * Math.min(1, 1.5 * size / (size + 3)));
    }

    /**
     * 客户端主线程判断最近点是否落在本刻相对运动线段内，排除同乘和听者瞬移。
     * @param from 上刻相对位置（格）
     * @param to 本刻相对位置（格）
     * @param speed 宿主速度（格每秒）
     * @return 近距离高速通过最近点时为真，线段起点不重复触发
     */
    static boolean crossesListener(Vec3 from, Vec3 to, double speed) {
        Vec3 step = to.subtract(from);
        double lengthSq = step.lengthSqr();
        double limit = 6 + speed * 0.1;
        if (lengthSq < 1.1 * 1.1 || lengthSq > limit * limit) return false;
        double t = -from.dot(step) / lengthSq;
        return t > 0 && t <= 1 && from.add(step.scale(t)).lengthSqr() <= 14 * 14;
    }

    /** 客户端主线程在失去声音需求时停掉当前宿主的循环声。 */
    private void stopSoundLoop() {
        if (wind != null) stopSound(wind);
        wind = null;
        previousOffset = null;
        passed = false;
    }

    /** 客户端主线程断开跳跃位置之间的音效与航迹。 */
    private void resetHistory() {
        stopSoundLoop();
        if (trail != null) trail.stop();
        center = null;
    }

    /** 客户端主线程释放该实例的当批采集与效果历史。 */
    private void stop() {
        resetHistory();
        submitted = complete = false;
        geometry.cancelPresentation();
    }

    /** 客户端主线程在世界卸载或资源重载时释放全部实例。 */
    static void clear() {
        ACTIVE.values().forEach(AssemblyEffects::stop);
        ACTIVE.clear();
    }

    @Override public @NotNull Level getLevel() { return owner.getLevel(); }
    @Override public @NotNull Vec3 getPosition(UUID id) { return center; }
    @Override public @NotNull Vec3 getSpeed(UUID id) { return velocity; }
    @Override public float getVolume(UUID id) { return volume; }
}
