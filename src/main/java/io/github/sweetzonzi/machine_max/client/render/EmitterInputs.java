package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.common.data.EmitterPreset;
import cn.solarmoon.spark_core.particle.common.data.IEmitterComponent;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;

import java.util.ArrayList;
import java.util.Arrays;

/** 客户端主线程为单次发射附加输入。只复用编译结果，资源模板不持有实例参数。 */
final class EmitterInputs {
    private EmitterInputs() {}

    /**
     * 依次在形状等预编译组件前插入调用方的专属组件，使 onSpawn 参数在出生位置求值前生效。
     *
     * @param base 资源加载器的只读模板
     * @param inputs 本次发射的输入，空项跳过
     * @return 仅供当前发射器使用的定义
     */
    static ParticleEffectDefinition prepend(ParticleEffectDefinition base, IEmitterComponent... inputs) {
        var preset = base.getEmitterPreset();
        var existing = preset.getAllComponents();
        var components = new ArrayList<IEmitterComponent>(existing.length + inputs.length);
        for (var input : inputs) if (input != null) components.add(input);
        if (components.isEmpty()) return base;
        components.addAll(Arrays.asList(existing));
        var combined = new EmitterPreset(components, preset.getDefinitions(), preset.hasLocalPosition(),
                preset.hasLocalRotation(), preset.hasLocalVelocity(), preset.getSpawnRateExpr(),
                preset.getMaxParticlesExpr(), preset.getExpirationExpr(), preset.getActiveTimeExpr(),
                preset.getNumParticlesExpr());
        return new ParticleEffectDefinition(base.getIdentifier(), base.getDescription(), combined,
                base.getParticlePreset(), base.getCurves(), base.getEvents());
    }
}
