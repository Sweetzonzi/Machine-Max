package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.external.js.hook.Hook;
import org.jetbrains.annotations.ApiStatus;

/**
 * 脚本子系统静态属性：保存脚本正文或脚本文件路径。
 * <p>
 * <b>WIP：</b>字段语义与脚本 API 尚未定稿。
 */
@ApiStatus.Experimental
public class ScriptableSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    public final String script;

    public ScriptableSubsystemStaticAttr(
            BasicSubsystemStaticAttr.BasicAttr basicAttr, BasicParticleAttr particleAttr, String script, BasicSoundAttr sounds) {
        super(basicAttr, sounds, particleAttr);
        this.script = script;
        Hook.run(this, basicDurability, script);
    }

    public static final MapCodec<ScriptableSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            Codec.STRING.optionalFieldOf("script", "").forGetter(ScriptableSubsystemStaticAttr::getScript),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, ScriptableSubsystemStaticAttr::new));

    private String getScript() {
        return script;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

}
