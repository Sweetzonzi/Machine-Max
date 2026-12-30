package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;
import cn.solarmoon.spark_core.particle.common.data.component.lifetime.EmitterLifetimeLooping;
import net.minecraft.world.level.Level;

/** 客户端主线程写进每台发射器的推进器 MoLang 样本。输入属于单个发射器，不引用安装实例。 */
final class ThrusterParameters {
    private ThrusterParameters() {}

    /**
     * 客户端主线程构造独立发射器并写入首帧样本。首闪保留有界的单次寿命，
     * 循环或缺少时限的模板只发射一轮。
     *
     * @param flash 是否点火闪焰，true 时对循环/无时限模板在首个粒子刻后软停
     * @param base 内容包提供的粒子模板
     * @param level 发射器所在世界
     * @param impulse 起步冲量，N·s
     * @param thrust 首段或工作推力，N
     * @param load 负载，范围 [0, 1]
     * @param igniting 是否处于固定点火段
     * @return 已注入本喷口样本的实例，停喷后在场粒子自然排空
     */
    static ParticleEmitterInstance create(boolean flash, ParticleEffectDefinition base, Level level,
                                          float impulse, float thrust, float load, boolean igniting) {
        if (!flash) {
            var instance = new ParticleEmitterInstance(base, level);
            apply(instance, impulse, thrust, load, igniting);
            return instance;
        }
        var preset = base.getEmitterPreset();
        boolean once = preset.getActiveTimeExpr() != null
                && preset.getDefinitions().stream().noneMatch(EmitterLifetimeLooping.class::isInstance);
        var instance = new ParticleEmitterInstance(base, level) {
            /**
             * 客户端粒子线程保留首帧出生和粒子自身寿命。
             *
             * @param world 当前客户端世界
             * @param dt 粒子步长，s
             */
            @Override
            public void tick(Level world, float dt) {
                super.tick(world, dt);
                if (isEmitting() && (!once || !Float.isFinite(getEmitterLifetime()))) stopEmitting();
            }
        };
        apply(instance, impulse, thrust, load, igniting);
        return instance;
    }

    /**
     * 客户端主线程把一轮样本写入发射器的实例变量空间。存活粒子共享实时值。
     *
     * @param instance 目标发射器
     * @param impulse 起步冲量，N·s
     * @param thrust 步末推力，N
     * @param load 负载，范围 [0, 1]
     * @param igniting 是否处于固定点火段
     */
    static void apply(ParticleEmitterInstance instance, float impulse, float thrust, float load, boolean igniting) {
        instance.setVariable("mm_thrust", thrust);
        instance.setVariable("mm_load", load);
        instance.setVariable("mm_igniting", igniting ? 1 : 0);
        instance.setVariable("mm_impulse", impulse);
    }

    /**
     * 客户端主线程刷新持续尾焰的样本，起步冲量在持续阶段归零。
     *
     * @param instance 目标发射器
     * @param thrust 步末推力，N
     * @param load 负载，范围 [0, 1]
     * @param igniting 是否处于固定点火段
     */
    static void update(ParticleEmitterInstance instance, float thrust, float load, boolean igniting) {
        apply(instance, 0f, thrust, load, igniting);
    }
}
