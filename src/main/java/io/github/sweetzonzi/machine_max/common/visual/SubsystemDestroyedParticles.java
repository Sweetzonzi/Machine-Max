package io.github.sweetzonzi.machine_max.common.visual;

import cn.solarmoon.spark_core.api.ParticleEffects;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 子系统被摧毁时的持续粒子表现。
 *
 * <p>内容只在型号的 {@code particles.on_destroyed} 里声明"喷什么"，喷多久由粒子定义自己的
 * {@code emitter_lifetime_once.active_time} 决定，本类不读时长。</p>
 *
 * <p>发射器绑在子系统自己身上，定位器名用保留值 {@link AbstractSubsystem#HITBOX_CENTER_LOCATOR}：
 * {@link AbstractSubsystem#getLocatorTransform} 因此每 tick 交出本子系统命中箱的几何中心，烟就从这个
 * 子系统的命中箱上冒，宿主开到哪烟跟到哪。粒子定义不声明 {@code emitter_local_space} 时粒子本身存世界
 * 坐标，已经喷出去的那一段留在原地继续上浮，跟上来的是新喷的——烟柱自然拖在车后。内容包不需要为一个
 * "喷烟点"配 locator，没有命中箱的型号（绑定炮闩的弹药架、没有命中箱的导弹架）回退到宿主呈现位置。</p>
 *
 * <p>触发点是同步数据的摧毁边沿（{@link AbstractSubsystem#onSyncedDataUpdated}）：只有真正
 * 发生摧毁时才点烟，读档恢复出来的"已摧毁"状态不点。修复回到恢复门槛、或子系统随宿主拆离时
 * 软停——不再出生新粒子，已经铺在空中的烟按各自寿命散完，不整片消失。</p>
 *
 * <p>同一个子系统重复收到摧毁边沿时按已有发射器去重，不会叠出一摞烟柱。</p>
 *
 * <p><b>调用线程：</b>客户端主线程。服务端调用直接返回，不产生世界副作用。</p>
 */
public final class SubsystemDestroyedParticles {

    /** 在喷的发射器：子系统 → 发射器实例。拆离与修复时按子系统整组停掉。 */
    private static final ConcurrentMap<AbstractSubsystem, List<UUID>> ACTIVE = new ConcurrentHashMap<>();

    private SubsystemDestroyedParticles() {
    }

    /**
     * 子系统的摧毁边沿：按型号声明逐个起持续发射器。
     *
     * <p>没有声明粒子、服务端执行、宿主已移除，或同一子系统已经在喷时都不做事。</p>
     *
     * @param subsystem 刚被摧毁的子系统
     */
    public static void onDestroyed(AbstractSubsystem subsystem) {
        Level level = subsystem.getLevel();
        if (!level.isClientSide()) return;
        List<ResourceLocation> effects = subsystem.getAttr().getDestroyedParticles();
        if (effects.isEmpty()) return;
        if (ACTIVE.containsKey(subsystem)) return;
        SubPart host = subsystem.getSubPart();
        if (host == null || host.isRemoved) return;

        List<UUID> instances = new ArrayList<>(effects.size());
        for (ResourceLocation effect : effects) {
            UUID instance = ParticleEffects.burstPersistent(
                    level, effect, subsystem, AbstractSubsystem.HITBOX_CENTER_LOCATOR);
            if (instance != null) instances.add(instance);
        }
        if (!instances.isEmpty()) ACTIVE.put(subsystem, List.copyOf(instances));
    }

    /**
     * 停掉本子系统在喷的粒子：修复到恢复门槛、或子系统随宿主拆离时调用。
     *
     * <p>软停，只断新粒子的出生；同一子系统没有在喷时是空操作。</p>
     *
     * @param subsystem 已恢复或已拆离的子系统
     */
    public static void stop(AbstractSubsystem subsystem) {
        Level level = subsystem.getLevel();
        List<UUID> instances = ACTIVE.remove(subsystem);
        if (instances == null || !level.isClientSide()) return;
        for (UUID instance : instances) {
            ParticleEffects.stopEmitting(level, instance);
        }
    }
}
