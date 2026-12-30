package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleMolangEnvironment;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import cn.solarmoon.spark_core.particle.common.data.IEmitterComponent;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;
import cn.solarmoon.spark_core.particle.common.data.component.lifetime.EmitterLifetimeLooping;
import net.minecraft.world.level.Level;

/** 客户端主线程按发射器独占的输入。不引用安装实例，尾迹排空期间不延长宿主寿命。 */
final class ThrusterParameters implements IEmitterComponent {
    private final boolean flash;
    private final float impulse;
    private float thrust;
    private float load;
    private boolean igniting;

    ThrusterParameters(boolean flash, float impulse, float thrust, float load, boolean igniting) {
        this.flash = flash;
        this.impulse = impulse;
        update(thrust, load, igniting);
    }

    /**
     * 客户端主线程构造独立发射器。首闪保留有界的单次寿命，循环或缺少时限的模板只发射一轮。
     *
     * @param base 内容包提供的粒子模板
     * @param level 发射器所在世界
     * @return 已注入本喷口参数的实例，停喷后在场粒子自然排空
     */
    ParticleEmitterInstance create(ParticleEffectDefinition base, Level level) {
        var definition = EmitterInputs.prepend(base, this);
        if (!flash) return new ParticleEmitterInstance(definition, level);
        var preset = base.getEmitterPreset();
        boolean once = preset.getActiveTimeExpr() != null
                && preset.getDefinitions().stream().noneMatch(EmitterLifetimeLooping.class::isInstance);
        return new ParticleEmitterInstance(definition, level) {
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
    }

    /** 每个持续发射器只刷新本安装的步末样本。 */
    void update(float thrust, float load, boolean igniting) {
        this.thrust = thrust;
        this.load = load;
        this.igniting = igniting;
    }

    @Override
    public void onCreate(ParticleMolangEnvironment env) {
        write(env);
    }

    @Override
    public void tick(ParticleArray particles, float dt, ParticleMolangEnvironment env) {
        if (!flash) write(env);
    }

    private void write(ParticleMolangEnvironment env) {
        env.setVariable("mm_thrust", thrust);
        env.setVariable("mm_load", load);
        env.setVariable("mm_igniting", igniting ? 1 : 0);
        env.setVariable("mm_impulse", impulse);
    }
}
