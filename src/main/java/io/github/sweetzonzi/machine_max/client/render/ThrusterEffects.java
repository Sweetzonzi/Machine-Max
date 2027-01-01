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
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.visual.ThrusterPresentation;
import jme3utilities.math.MyQuaternion;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;

/**
 * 客户端主线程独占。每个安装位持有一个工作声，每个挂点与效果组合持有独立发射器，
 * 并维护供屏幕空间光照读取的平滑负载与按挂点登记的瞬态点火闪光。
 * 点火闪焰发射器在排空前持续跟随挂点，粒子所处空间由内容包模板决定；持续效果退出时让在场粒子自然排空。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class ThrusterEffects implements ThrusterPresentation {
    public static final ThrusterEffects INSTANCE = new ThrusterEffects();
    private static final int MAX_IGNITION_FLASHES = 128;
    private static final com.jme3.math.Vector3f LOCAL_EXHAUST_AXIS = new com.jme3.math.Vector3f(0f, 0f, -1f);

    private final IdentityHashMap<ThrusterSubsystem, Source> active = new IdentityHashMap<>();
    private final IdentityHashMap<Level, List<IgnitionFlash>> ignitionFlashes = new IdentityHashMap<>();
    private final List<IgnitionEmitter> ignitionEmitters = new ArrayList<>();
    private final com.jme3.math.Vector3f exhaustJmeScratch = new com.jme3.math.Vector3f();
    private final Vector3f exhaustJomlScratch = new Vector3f();

    /** 持续尾焰屏幕空间光采集回调（每活跃喷口挂点一次）。 */
    @FunctionalInterface
    public interface WorkingLightConsumer {
        void accept(Vec3 originWorld, Vector3f exhaustWorld, ThrusterSubsystemStaticAttr.WorkingLight config, float load);
    }

    /** 点火瞬闪屏幕空间光采集回调（每活跃闪光挂点一次）。 */
    @FunctionalInterface
    public interface IgnitionLightConsumer {
        void accept(Vec3 originWorld, Vector3f exhaustWorld, ThrusterSubsystemStaticAttr.IgnitionLight config, float normalizedAge);
    }

    private ThrusterEffects() {}

    /**
     * 客户端主线程在点火交付时播放声音与瞬态冲刷，各挂点按型号生成闪焰与点火光。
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
        var ignitionLight = model.getLights().onIgnite().orElse(null);
        var effects = model.getParticles().onIgnite();
        float thrust = ignition.stages().isEmpty() ? 0 : ignition.stages().getFirst().thrust();
        float load = ignition.impulse() > 0 ? 1 : model.load(thrust);
        // 按一刻折算点火冲量。多个挂点分摊同一台设备的瞬时效果。
        double peak = Math.max(ignition.impulse() * 20.0, thrust);
        double strength = drive(peak, load) / Math.sqrt(1 + install.getExtraLocators().size());
        SurfaceWash.burst(device.getLevel(), SparkMathKt.toVec3(main.getTranslation()),
                new Vec3(extractExhaustAxis(main, exhaustJomlScratch)), strength);
        if (ignitionLight != null) {
            recordIgnitionFlash(device, install.getLocator(), main, ignitionLight);
        }
        if (!effects.isEmpty()) {
            flash(device, install.getLocator(), main, effects, ignition.impulse(), thrust, load);
        }
        for (String extra : install.getExtraLocators()) {
            var pose = transform(device, extra, 1f);
            if (pose == null) continue;
            SurfaceWash.burst(device.getLevel(), SparkMathKt.toVec3(pose.getTranslation()),
                    new Vec3(extractExhaustAxis(pose, exhaustJomlScratch)), strength);
            if (ignitionLight != null) {
                recordIgnitionFlash(device, extra, pose, ignitionLight);
            }
            if (!effects.isEmpty()) {
                flash(device, extra, pose, effects, ignition.impulse(), thrust, load);
            }
        }
    }

    /**
     * 在主线程为单个喷口挂点登记一条瞬态点火光；同一游戏刻内同一设备同一挂点只保留一条，防止合并脉冲叠加过曝。
     */
    private void recordIgnitionFlash(ThrusterSubsystem device, String locator, Transform pose,
                                     ThrusterSubsystemStaticAttr.IgnitionLight config) {
        Level level = device.getLevel();
        if (level == null || !level.isClientSide()) return;
        long now = level.getGameTime();
        List<IgnitionFlash> list = ignitionFlashes.computeIfAbsent(level, key -> new ArrayList<>());
        purgeFlashes(list, now);
        Vec3 origin = SparkMathKt.toVec3(pose.getTranslation());
        Vector3f exhaust = extractExhaustAxis(pose, new Vector3f());
        for (int i = list.size() - 1; i >= 0; i--) {
            IgnitionFlash existing = list.get(i);
            if (existing.device == device && existing.locator.equals(locator) && existing.startGameTime == now) {
                existing.fallbackOrigin = origin;
                existing.fallbackExhaust.set(exhaust);
                return;
            }
        }
        if (list.size() >= MAX_IGNITION_FLASHES) {
            list.remove(0);
        }
        list.add(new IgnitionFlash(device, locator, config, now, origin, exhaust));
    }

    /**
     * 客户端主线程在单个挂点创建点火发射器。
     *
     * @param device 本台推进器
     * @param locator 喷口挂点名
     * @param pose 挂点的动画世界位姿
     * @param ids 点火效果资源
     * @param impulse 起步冲量，N·s
     * @param thrust 首段推力，N
     * @param load 点火负载，范围 [0, 1]
     */
    private void flash(ThrusterSubsystem device, String locator, Transform pose, List<ResourceLocation> ids,
                       float impulse, float thrust, float load) {
        for (var id : ids) {
            var base = ParticleDefinitionLoader.getInstance().getDefinition(id);
            if (base == null) continue;
            var instance = ThrusterParameters.create(true, base, device.getLevel(), impulse, thrust, load, true);
            var previous = base.getEmitterPreset().hasLocalPosition() ? transform(device, locator, 0f) : null;
            emit(device, pose, instance, previous);
            ignitionEmitters.add(new IgnitionEmitter(device, locator, instance, device.getLevel().getGameTime()));
        }
    }

    /**
     * 客户端主线程接收正推力样本。没有尾焰、工作声或灯光的旋翼也参与地表采样。
     *
     * @param device 正在施力的推进器
     * @param thrust 步末实际推力，牛顿
     * @param load 型号归一化负载，范围 [0, 1]
     * @param igniting 是否处在固定点火段
     */
    @Override
    public void update(ThrusterSubsystem device, float thrust, float load, boolean igniting) {
        var install = device.installation();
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

    /** 客户端资源重载时断开所有工作状态与点火闪光，下一次可见样本从当前资源重新建立。 */
    public void clear() {
        for (var source : active.values()) source.stop();
        active.clear();
        ignitionFlashes.clear();
        ignitionEmitters.clear();
    }

    /**
     * 客户端渲染线程遍历当前维度所有正在工作的推进器喷口光效（覆盖主挂点与全部附加挂点）。
     *
     * @param level       当前客户端维度
     * @param partialTick 本帧插值系数
     * @param consumer    每活跃喷口挂点的回调
     */
    public void forEachWorkingLight(Level level, float partialTick, WorkingLightConsumer consumer) {
        if (level == null || active.isEmpty()) return;
        for (Source source : active.values()) {
            ThrusterSubsystem device = source.device;
            if (device.getLevel() != level || device.isDestroyed()) continue;
            var install = device.installation();
            var workingLight = install.getStaticAttribute().getLights().working().orElse(null);
            if (workingLight == null) continue;
            var subPart = device.getSubPart();
            if (subPart == null || subPart.isRemoved() || subPart.isDestroyed()
                    || subPart.body == null || !subPart.body.isInWorld()
                    || !subPart.part.permitsSubsystemWork()) {
                continue;
            }
            float load = source.sampleLoad(partialTick);
            if (!(load > 0f)) continue;
            emitWorkingLocator(device, install.getLocator(), partialTick, workingLight, load, consumer);
            for (String extra : install.getExtraLocators()) {
                emitWorkingLocator(device, extra, partialTick, workingLight, load, consumer);
            }
        }
    }

    private void emitWorkingLocator(ThrusterSubsystem device, String locator, float partialTick,
                                    ThrusterSubsystemStaticAttr.WorkingLight config, float load,
                                    WorkingLightConsumer consumer) {
        Transform pose = transform(device, locator, partialTick);
        if (pose == null) return;
        Vec3 origin = SparkMathKt.toVec3(pose.getTranslation());
        Vector3f exhaust = extractExhaustAxis(pose, exhaustJomlScratch);
        consumer.accept(origin, exhaust, config, load);
    }

    /**
     * 客户端渲染线程遍历当前维度尚未燃尽的推进器点火瞬闪光（每个挂点独立条目）。
     *
     * @param level       当前客户端维度
     * @param partialTick 本帧插值系数
     * @param consumer    每条有效点火光的回调
     */
    public void forEachIgnitionLight(Level level, float partialTick, IgnitionLightConsumer consumer) {
        if (level == null) return;
        List<IgnitionFlash> list = ignitionFlashes.get(level);
        if (list == null || list.isEmpty()) return;
        long gameTime = level.getGameTime();
        purgeFlashes(list, gameTime);
        for (int i = 0; i < list.size(); i++) {
            IgnitionFlash entry = list.get(i);
            float durationTicks = entry.config.duration() * 20f;
            float ageTicks = Math.max(0f, (gameTime - entry.startGameTime) + partialTick);
            if (ageTicks >= durationTicks) continue;
            Vec3 origin = entry.fallbackOrigin;
            Vector3f exhaust = exhaustJomlScratch.set(entry.fallbackExhaust);
            ThrusterSubsystem device = entry.device;
            if (device.getLevel() == level && !device.isDestroyed()) {
                var subPart = device.getSubPart();
                if (subPart != null && !subPart.isRemoved() && !subPart.isDestroyed()
                        && subPart.body != null && subPart.body.isInWorld()) {
                    Transform pose = transform(device, entry.locator, partialTick);
                    if (pose != null) {
                        origin = SparkMathKt.toVec3(pose.getTranslation());
                        exhaust = extractExhaustAxis(pose, exhaustJomlScratch);
                        entry.fallbackOrigin = origin;
                        entry.fallbackExhaust.set(exhaust);
                    }
                }
            }
            consumer.accept(origin, exhaust, entry.config, ageTicks / durationTicks);
        }
    }

    /**
     * 客户端主线程回收失活设备，在 Spark 粒子管理器发射前刷新闪焰与地表气流。
     *
     * @param event 客户端逻辑刻结束事件
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (mc.isPaused()) return;
        INSTANCE.updateIgnitionEmitters(mc);
        if (mc.level != null) {
            List<IgnitionFlash> list = INSTANCE.ignitionFlashes.get(mc.level);
            if (list != null) {
                purgeFlashes(list, mc.level.getGameTime());
                if (list.isEmpty()) INSTANCE.ignitionFlashes.remove(mc.level);
            }
        }
        if (INSTANCE.active.isEmpty()) return;
        INSTANCE.active.values().removeIf(source -> {
            if (mc.level != null && source.getLevel() == mc.level && !source.device.getSubPart().isRemoved
                    && mc.level.getGameTime() - source.updated <= 2) return false;
            source.stop();
            return true;
        });
    }

    /**
     * 客户端主线程折算近地气流。350 N 对应绝对推力项的半幅，负载控制同一型号的收放。
     *
     * @param thrust 工作推力或点火等效推力，牛顿，非负
     * @param load 归一化负载，范围 [0, 1]
     * @return 归一化气流强度，无负载时为零
     */
    private static double drive(double thrust, float load) {
        return Math.sqrt(load * thrust / (thrust + 350.0));
    }

    /**
     * 客户端主线程按 tick 把仍在排空的点火闪焰发射器追到当前挂点位姿，与尾焰共用同一套帧间插值历史。
     * 宿主离开、被摧毁或挂点消失时停在最后一次位姿继续燃尽；同一游戏刻只写入一次历史。
     *
     * @param mc 客户端实例，读取当前维度与游戏刻
     */
    private void updateIgnitionEmitters(Minecraft mc) {
        if (ignitionEmitters.isEmpty() || mc.level == null) return;
        Level level = mc.level;
        long now = level.getGameTime();
        for (int i = ignitionEmitters.size() - 1; i >= 0; i--) {
            IgnitionEmitter entry = ignitionEmitters.get(i);
            if (entry.instance.isExpired() || entry.level != level) {
                ignitionEmitters.remove(i);
                continue;
            }
            if (entry.updatedTick == now) continue;
            entry.updatedTick = now;
            if (entry.device.getLevel() != level || entry.device.isDestroyed()) continue;
            Transform pose = transform(entry.device, entry.locator, 1f);
            if (pose != null) {
                entry.instance.updateTransform(SparkMathKt.toMatrix4f(pose));
                entry.instance.setVelocity(SparkMathKt.toVec3(entry.device.getSubPart().getLinearVelocity()));
            }
        }
    }

    /** 客户端主线程退出当前世界时停止该世界的声源、尾焰与点火光。 */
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

    /** 只旋转返回的画面姿态。对齐后局部 −Z 是排气方向，物理始终从绑定姿态采样。 */
    @Nullable
    public static Transform transform(ThrusterSubsystem device, String locator, float partialTick) {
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

    private Vector3f extractExhaustAxis(Transform pose, Vector3f out) {
        MyQuaternion.rotate(pose.getRotation(), LOCAL_EXHAUST_AXIS, exhaustJmeScratch);
        float len = exhaustJmeScratch.length();
        if (len > 1e-6f && Float.isFinite(len)) {
            out.set(exhaustJmeScratch.x / len, exhaustJmeScratch.y / len, exhaustJmeScratch.z / len);
        } else {
            out.set(0f, 0f, -1f);
        }
        return out;
    }

    private static void purgeFlashes(List<IgnitionFlash> list, long gameTime) {
        list.removeIf(entry -> (gameTime - entry.startGameTime) >= entry.config.duration() * 20f);
    }

    /** 单个喷口挂点的瞬态点火光条目；设备仍在世时跟随挂点实时位姿，移除后在最后位姿自然燃尽。 */
    private static final class IgnitionFlash {
        final ThrusterSubsystem device;
        final String locator;
        final ThrusterSubsystemStaticAttr.IgnitionLight config;
        final long startGameTime;
        Vec3 fallbackOrigin;
        final Vector3f fallbackExhaust;

        IgnitionFlash(ThrusterSubsystem device, String locator, ThrusterSubsystemStaticAttr.IgnitionLight config,
                      long startGameTime, Vec3 fallbackOrigin, Vector3f fallbackExhaust) {
            this.device = device;
            this.locator = locator;
            this.config = config;
            this.startGameTime = startGameTime;
            this.fallbackOrigin = fallbackOrigin;
            this.fallbackExhaust = fallbackExhaust;
        }
    }

    /** 单束点火闪焰的在场发射器；记录所在维度与最近写入位姿的游戏刻，避免同一 tick 重复推进插值历史。 */
    private static final class IgnitionEmitter {
        final ThrusterSubsystem device;
        final String locator;
        final ParticleEmitterInstance instance;
        final Level level;
        long updatedTick;

        IgnitionEmitter(ThrusterSubsystem device, String locator, ParticleEmitterInstance instance, long updatedTick) {
            this.device = device;
            this.locator = locator;
            this.instance = instance;
            this.level = device.getLevel();
            this.updatedTick = updatedTick;
        }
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

    /** 客户端主线程维护每台推进器的声源、平滑负载和轮流取样的地表气流。 */
    private final class Source implements ISoundSpreader {
        final ThrusterSubsystem device;
        final List<Plume> plumes = new ArrayList<>();
        final SurfaceWash wash = new SurfaceWash();
        int nextOutlet;
        Vec3 position = Vec3.ZERO;
        float volume;
        float prevLoad;
        float currentLoad;
        long loadTick = Long.MIN_VALUE;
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

        /**
         * 客户端主线程更新工作声与尾焰，每刻选取一个挂点提交地表采样。
         *
         * @param main 主挂点世界位姿
         * @param thrust 实际推力，牛顿
         * @param load 归一化负载，范围 [0, 1]
         * @param igniting 是否处在固定点火段
         */
        void update(Transform main, float thrust, float load, boolean igniting) {
            long now = getLevel().getGameTime();
            updated = now;
            if (loadTick == Long.MIN_VALUE) {
                prevLoad = load;
                currentLoad = load;
                loadTick = now;
            } else if (now != loadTick) {
                prevLoad = currentLoad;
                currentLoad = load;
                loadTick = now;
            } else {
                currentLoad = load;
            }
            volume = load;
            position = SparkMathKt.toVec3(main.getTranslation());
            var install = device.installation();
            var loop = install.getStaticAttribute().getSounds().working();
            if (sound == null && loop.getRange(1) > 0) {
                sound = playSpreadingSound(loop, SoundSource.NEUTRAL, 0, 0, true);
            }
            var extra = install.getExtraLocators();
            String outlet = nextOutlet == 0 ? install.getLocator() : extra.get(nextOutlet - 1);
            Transform nozzle = nextOutlet == 0 ? main : transform(device, outlet, 1f);
            nextOutlet = (nextOutlet + 1) % (extra.size() + 1);
            if (nozzle != null) {
                wash.flow(getLevel(), nozzle == main ? position : SparkMathKt.toVec3(nozzle.getTranslation()),
                        new Vec3(extractExhaustAxis(nozzle, exhaustJomlScratch)), drive(thrust, load), 0);
            }
            for (var plume : plumes) {
                var pose = plume.locator.equals(install.getLocator()) ? main
                        : plume.locator.equals(outlet) ? nozzle : transform(device, plume.locator, 1f);
                plume.update(device, pose, thrust, load, igniting);
            }
        }

        /** 渲染线程按帧插值系数读取平滑负载，消除 20 Hz 同步步阶。 */
        float sampleLoad(float partialTick) {
            return Mth.lerp(Math.clamp(partialTick, 0f, 1f), prevLoad, currentLoad);
        }

        /** 客户端主线程停止本台设备的工作声和粒子，存量粒子按各自寿命消散。 */
        void stop() {
            wash.stop();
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
