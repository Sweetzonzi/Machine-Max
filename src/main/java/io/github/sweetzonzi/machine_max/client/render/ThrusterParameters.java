package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleMolangEnvironment;
import cn.solarmoon.spark_core.particle.common.data.IEmitterComponent;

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
