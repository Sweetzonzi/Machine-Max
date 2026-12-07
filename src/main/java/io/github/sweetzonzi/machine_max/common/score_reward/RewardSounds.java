package io.github.sweetzonzi.machine_max.common.score_reward;

import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;

/**
 * 战果提示音的事件常量，供 {@link PlayerReward#getSoundEvent()} 的子类覆盖实现引用。
 *
 * <p>三条事件的身份与含义固定在一处，奖励子类只选择其一，不各自拼资源路径。音频资源本身登记在
 * {@code assets/machine_max/sounds.json}，由客户端按事件名解析。</p>
 *
 * <p>这些常量不参与任何网络编解码：战果类型编号本来就在批次里传输（{@code RewardType#writeType}），
 * 两端解出同一个具体类，音效就由类型决定，不需要再把事件同步一遍。</p>
 */
public final class RewardSounds {
    /** 命中：0.1 秒级的短提示音，连射时每批至多一次。 */
    public static final SoundEvent HIT = sound("reward.hit");
    /** 瘫痪与损毁：子系统瘫痪、部件摧毁、断带、连接点脱落。 */
    public static final SoundEvent DISABLE = sound("reward.disable");
    /** 击杀：击杀实体或摧毁整车。 */
    public static final SoundEvent KILL = sound("reward.kill");

    private RewardSounds() {}

    private static SoundEvent sound(String path) {
        return SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, path), 64f);
    }
}
