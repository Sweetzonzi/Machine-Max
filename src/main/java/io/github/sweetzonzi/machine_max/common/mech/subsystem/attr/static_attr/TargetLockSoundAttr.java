package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.mojang.serialization.MapCodec;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicSubsystemStaticAttr.BasicSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;

/**
 * 持锁子系统的音效配置。操作者提示音按事件 ID 播放，各字段独立使用内置默认值。
 *
 * @param basicSounds 激活、停用与损毁时的空间音效
 * @param targetLocked 锁定或换目标时的本地提示音
 * @param targetLost 主动解锁或被动脱锁时的本地提示音
 */
public record TargetLockSoundAttr(BasicSoundAttr basicSounds, ResourceLocation targetLocked,
                                  ResourceLocation targetLost) {
    private static final TargetLockSoundAttr DEFAULT = new TargetLockSoundAttr(
            BasicSoundAttr.DEFAULT,
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subsystem.ai.target_locked"),
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subsystem.ai.target_lost"));
    public static final MapCodec<TargetLockSoundAttr> FIELD = RecordCodecBuilder.<TargetLockSoundAttr>create(instance ->
            instance.group(
                    BasicSoundAttr.basicSounds(TargetLockSoundAttr::basicSounds),
                    ResourceLocation.CODEC.optionalFieldOf("target_locked", DEFAULT.targetLocked)
                            .forGetter(TargetLockSoundAttr::targetLocked),
                    ResourceLocation.CODEC.optionalFieldOf("target_lost", DEFAULT.targetLost)
                            .forGetter(TargetLockSoundAttr::targetLost)
            ).apply(instance, TargetLockSoundAttr::new)).optionalFieldOf("sounds", DEFAULT);

    /**
     * 客户端主线程按服务端确认的身份选择一次提示音，目标在本地是否可解析不影响结果。
     *
     * @param before 本批写入前的锁定身份，空值表示未锁定
     * @param after 本批写入后的锁定身份，空值表示未锁定
     * @return 身份相同时为空，其他情况返回对应提示音的事件 ID
     */
    public Optional<ResourceLocation> targetCue(@Nullable TargetIdentity before, @Nullable TargetIdentity after) {
        if (Objects.equals(before, after)) return Optional.empty();
        return Optional.of(after == null ? targetLost : targetLocked);
    }
}
