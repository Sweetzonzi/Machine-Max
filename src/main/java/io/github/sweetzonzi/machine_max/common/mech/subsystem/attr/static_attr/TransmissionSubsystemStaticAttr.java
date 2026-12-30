package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import lombok.Getter;

import java.util.List;

/**
 * 传动装置的差速锁模式、限滑容量和控制频道。
 */
@Getter
public class TransmissionSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    public final diffLockMode diffLock; // 控制差速锁接合的方式。
    public final float lockTorque; // 限滑摩擦副额定扭矩，单位 N·m。
    public final float diffLockSensitivity;// 限滑行可用扭矩容量的比例，求解时限制在 [0, 1]。
    public final float autoDiffLockThreshold; // 自动限滑触发阈值，折算轴速的最大偏差占均速绝对值的百分比。
    public final List<String> manualDiffLockInputChannels;//控制信号名，优先级递减，留空接收所有信号

    public enum diffLockMode {
        TRUE,
        FALSE,
        AUTO,
        MANUAL
    }

    public static final MapCodec<TransmissionSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            Codec.STRING.optionalFieldOf("diff_lock", "auto").forGetter(TransmissionSubsystemStaticAttr::getDiffLock),
            Codec.floatRange(0, Float.MAX_VALUE).optionalFieldOf("lock_torque", 10000f)
                    .forGetter(TransmissionSubsystemStaticAttr::getLockTorque),
            Codec.FLOAT.optionalFieldOf("diff_lock_sensitivity", 1f).forGetter(TransmissionSubsystemStaticAttr::getDiffLockSensitivity),
            Codec.FLOAT.optionalFieldOf("auto_diff_lock_threshold", 10f).forGetter(TransmissionSubsystemStaticAttr::getAutoDiffLockThreshold),
            Codec.STRING.listOf().optionalFieldOf("control_inputs", List.of("car_control")).forGetter(TransmissionSubsystemStaticAttr::getManualDiffLockInputChannels),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, TransmissionSubsystemStaticAttr::new));

    public TransmissionSubsystemStaticAttr(
            BasicSubsystemStaticAttr.BasicAttr basicAttr,
            BasicParticleAttr particleAttr,
            String diffLock,
            float lockTorque,
            float diffLockSensitivity,
            float autoDiffLockThreshold,
            List<String> manualDiffLockInputChannels,
            BasicSoundAttr sounds
    ) {
        super(basicAttr, sounds, particleAttr);
        this.diffLock = diffLockMode.valueOf(diffLock.toUpperCase());
        this.lockTorque = lockTorque;
        this.diffLockSensitivity = diffLockSensitivity;
        this.autoDiffLockThreshold = autoDiffLockThreshold;
        this.manualDiffLockInputChannels = manualDiffLockInputChannels;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

    private String getDiffLock() {
        return diffLock.toString().toLowerCase();
    }
}
