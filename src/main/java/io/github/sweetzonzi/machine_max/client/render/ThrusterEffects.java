package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
import cn.solarmoon.spark_core.particle.client.ParticleDefinitionLoader;
import cn.solarmoon.spark_core.particle.client.ParticleEmitterManager;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;
import cn.solarmoon.spark_core.sound.ISoundSpreader;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterSubsystem;
import io.github.sweetzonzi.machine_max.common.visual.ThrusterPresentation;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;

/**
 * 客户端主线程独占。每个安装位持有一个工作声，每个挂点与效果组合持有独立发射器。
 * 瞬发样本不持有设备引用，持续效果退出时让在场粒子自然排空。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class ThrusterEffects implements ThrusterPresentation {
    public static final ThrusterEffects INSTANCE = new ThrusterEffects();
    private final IdentityHashMap<ThrusterSubsystem, Source> active = new IdentityHashMap<>();

    private ThrusterEffects() {}

    /**
     * 客户端主线程按当前型号播放一次点火，主挂点出声，所有喷口各产生一束闪焰。
     *
     * @param device 完成一次点火交付的安装实例
     */
    @Override
    public void ignite(ThrusterSubsystem device) {
        var install = device.installation();
        var model = install.getStaticAttribute();
        var ignition = model.getIgnition().orElse(null);
        if (ignition == null) return;
        Transform main = transform(device, install.getLocator(), 1f);
        if (main == null || !visible(device, main)) return;
        var sound = model.getSounds().onIgnite();
        if (sound.getRange(1) > 0) {
            SpreadingSoundHelper.playSpreadingSound(device.getLevel(), sound, SoundSource.NEUTRAL,
                    SparkMathKt.toVec3(main.getTranslation()), SparkMathKt.toVec3(device.getSubPart().getLinearVelocity()),
                    1f, 1f, device.getSoundSpeed(null));
        }
        var effects = model.getParticles().onIgnite();
        if (effects.isEmpty()) return;
        float thrust = ignition.stages().isEmpty() ? 0 : ignition.stages().getFirst().thrust();
        float load = ignition.impulse() > 0 ? 1 : model.load(thrust);
        flash(device, main, effects, ignition.impulse(), thrust, load);
        for (String extra : install.getExtraLocators()) {
            var pose = transform(device, extra, 1f);
            if (pose != null) flash(device, pose, effects, ignition.impulse(), thrust, load);
        }
    }

    /**
     * 客户端主线程在单个挂点创建点火发射器。
     *
     * @param device 本台推进器
     * @param pose 挂点的动画世界位姿
     * @param ids 点火效果资源
     * @param impulse 起步冲量，N·s
     * @param thrust 首段推力，N
     * @param load 点火负载，范围 [0, 1]
     */
    private static void flash(ThrusterSubsystem device, Transform pose, List<ResourceLocation> ids,
                              float impulse, float thrust, float load) {
        for (var id : ids) {
            var base = ParticleDefinitionLoader.getInstance().getDefinition(id);
            if (base == null) continue;
            var instance = ThrusterParameters.create(true, base, device.getLevel(), impulse, thrust, load, true);
            emit(device, pose, instance, null);
        }
    }

    @Override
    public void update(ThrusterSubsystem device, float thrust, float load, boolean igniting) {
        var install = device.installation();
        var model = install.getStaticAttribute();
        if (model.getParticles().working().isEmpty() && model.getSounds().working().getRange(1) <= 0) return;
        Transform main = transform(device, install.getLocator(), 1f);
        if (main == null || !visible(device, main)) {
            stop(device);
            return;
        }
        var source = active.computeIfAbsent(device, Source::new);
        source.update(main, thrust, load, igniting);
    }

    @Override
    public void stop(ThrusterSubsystem device) {
        Source source = active.remove(device);
        if (source != null) source.stop();
    }

    /** 客户端资源重载时断开所有工作状态，下一次可见样本从当前资源重新建立。 */
    public void clear() {
        for (var source : active.values()) source.stop();
        active.clear();
    }

    /** 客户端主线程在宿主退出模拟或世界切换时收回未再刷新的设备。 */
    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (INSTANCE.active.isEmpty()) return;
        var mc = Minecraft.getInstance();
        if (mc.isPaused()) return;
        INSTANCE.active.values().removeIf(source -> {
            if (mc.level != null && source.getLevel() == mc.level && !source.device.getSubPart().isRemoved
                    && mc.level.getGameTime() - source.updated <= 2) return false;
            source.stop();
            return true;
        });
    }

    /** 客户端主线程退出当前世界时停止该世界的声源与尾焰。 */
    @SubscribeEvent
    public static void onUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) INSTANCE.clear();
    }

    private static boolean visible(ThrusterSubsystem device, Transform main) {
        var mc = Minecraft.getInstance();
        if (mc.level != device.getLevel() || device.getSubPart().isRemoved) return false;
        double range = mc.options.getEffectiveRenderDistance() * 16d;
        var position = main.getTranslation();
        return mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(position.x, position.y, position.z) <= range * range;
    }

    /** 只旋转返回的画面姿态。粒子局部 −Z 是排气方向，物理始终从绑定姿态采样。 */
    @Nullable
    private static Transform transform(ThrusterSubsystem device, String locator, float partialTick) {
        var part = device.getSubPart();
        if (part.isRemoved || !part.hasLocator(locator)) return null;
        Transform pose = part.getAnimatedLocatorWorldTransform(locator, partialTick);
        if (pose == null) pose = part.getLerpedLocatorWorldTransform(locator, partialTick);
        var axis = device.installation().getDirection();
        if (axis.x() != 0 || axis.y() != 0 || axis.z() != 1) {
            var alignment = new Quaternionf().rotationTo(0, 0, 1, axis.x(), axis.y(), axis.z());
            pose.getRotation().multLocal(SparkMathKt.toBQuaternion(alignment));
        }
        return pose;
    }

    /**
     * 客户端主线程设置发射器初始位姿并加入管理器。
     *
     * @param device 本台推进器
     * @param pose 当前 tick 的挂点位姿
     * @param instance 已写入样本的发射器
     * @param previous 上一 tick 的挂点位姿，用于局部空间粒子首帧插值；不需要时传 null
     * @return 加入管理器后的实例
     */
    private static ParticleEmitterInstance emit(ThrusterSubsystem device, Transform pose,
                                                ParticleEmitterInstance instance, @Nullable Transform previous) {
        if (previous != null) {
            instance.setTransform(SparkMathKt.toMatrix4f(previous));
            instance.updateTransform(SparkMathKt.toMatrix4f(pose));
        } else {
            instance.setTransform(SparkMathKt.toMatrix4f(pose));
        }
        instance.setVelocity(SparkMathKt.toVec3(device.getSubPart().getLinearVelocity()));
        ParticleEmitterManager.getInstance().add(instance);
        return instance;
    }

    /** 单挂点、单效果的工作尾焰。模板被重新编译时，原发射器软停。 */
    private static final class Plume {
        final String locator;
        final ResourceLocation id;
        ParticleEffectDefinition template;
        ParticleEmitterInstance instance;

        Plume(String locator, ResourceLocation id) {
            this.locator = locator;
            this.id = id;
        }

        void update(ThrusterSubsystem jet, @Nullable Transform pose, float thrust, float load, boolean igniting) {
            var base = ParticleDefinitionLoader.getInstance().getDefinition(id);
            if (pose == null || base == null) {
                stop();
                return;
            }
            if (instance == null || base != template || !instance.isEmitting() || instance.isExpired()
                    || instance.getEmitterAge() > 0 && ParticleEmitterManager.getInstance()
                    .getEmitter(instance.getInstanceId()) != instance) {
                stop();
                template = base;
                var created = ThrusterParameters.create(false, base, jet.getLevel(), 0, thrust, load, igniting);
                var previous = base.getEmitterPreset().hasLocalPosition()
                        ? transform(jet, locator, 0f) : null;
                instance = emit(jet, pose, created, previous);
            } else {
                ThrusterParameters.update(instance, thrust, load, igniting);
                instance.setVelocity(SparkMathKt.toVec3(jet.getSubPart().getLinearVelocity()));
                instance.updateTransform(SparkMathKt.toMatrix4f(pose));
            }
        }

        void stop() {
            if (instance != null) instance.stopEmitting();
            instance = null;
            template = null;
        }
    }

    /** 主挂点唯一的循环声源。声音传播系统按客户端 tick 查询位置和实际负载。 */
    private static final class Source implements ISoundSpreader {
        final ThrusterSubsystem device;
        final List<Plume> plumes = new ArrayList<>();
        Vec3 position = Vec3.ZERO;
        float volume;
        UUID sound;
        long updated;

        Source(ThrusterSubsystem device) {
            this.device = device;
            var install = device.installation();
            for (var id : install.getStaticAttribute().getParticles().working()) {
                plumes.add(new Plume(install.getLocator(), id));
                for (String extra : install.getExtraLocators()) plumes.add(new Plume(extra, id));
            }
        }

        void update(Transform main, float thrust, float load, boolean igniting) {
            updated = getLevel().getGameTime();
            volume = load;
            position = SparkMathKt.toVec3(main.getTranslation());
            var install = device.installation();
            var loop = install.getStaticAttribute().getSounds().working();
            if (sound == null && loop.getRange(1) > 0) {
                sound = playSpreadingSound(loop, SoundSource.NEUTRAL, 0, 0, true);
            }
            for (var plume : plumes) {
                var pose = plume.locator.equals(install.getLocator()) ? main : transform(device, plume.locator, 1f);
                plume.update(device, pose, thrust, load, igniting);
            }
        }

        void stop() {
            for (var plume : plumes) plume.stop();
            if (sound != null) stopSound(sound);
            sound = null;
        }

        @Override public @NotNull Level getLevel() { return device.getLevel(); }
        @Override public @NotNull Vec3 getPosition(UUID id) { return position; }
        @Override public @NotNull Vec3 getSpeed(UUID id) { return device.getSpeed(id); }
        @Override public float getSoundSpeed(UUID id) { return device.getSoundSpeed(id); }
        @Override public float getVolume(UUID id) { return volume; }
        @Override public boolean shouldApplyInteriorEffect(@Nullable Entity listener, boolean firstPerson) {
            return device.shouldApplyInteriorEffect(listener, firstPerson);
        }
    }
}
