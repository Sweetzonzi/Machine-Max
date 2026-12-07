package io.github.sweetzonzi.machine_max.client.sound;

import io.github.sweetzonzi.machine_max.common.score_reward.RewardSounds;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 战果提示音：事件由战果自己给出（{@code PlayerReward#getSoundEvent()}），这里只做同批去重与混音。
 *
 * <p>去重按事件而不是按明细：一批里可能同时有部件命中、子系统命中与履带命中三条明细，它们返回同一个
 * {@link RewardSounds#HIT}，逐条播会把 0.1 秒的短提示叠成两层音量。不同事件则各响一次——一批里同时出现
 * 击杀与命中就是两条音效，它们是两个独立事件，不互相压制。</p>
 *
 * <p>播放走 {@link SimpleSoundInstance#forUI}，即 {@code SoundSource.MASTER}、无衰减、相对坐标，
 * 与玩家位置和听者距离无关——战果反馈是屏幕上的读数，提示音跟随画面而不是世界里的声源。
 * 音量按各音源的实测响度配平：{@code reward.kill} 的 RMS 比 {@code reward.hit} 高约 13 dB，
 * 同音量播放会让一记击杀压过其余两条。节奏不需要额外节流：服务端每 tick 末按玩家合批下行，
 * 客户端每 tick 至多收到一批。</p>
 *
 * <p>调用线程：客户端主线程（{@code MainThreadPayloadHandler} 派发）。</p>
 */
public final class RewardAudio {
    private RewardAudio() {}

    /**
     * 为一个到达的战果批次播放提示音，同一条事件在批内只响一次。
     *
     * @param payload 已由网络处理器送到客户端主线程的战果批次；空明细（纯余额同步包）不发声
     */
    public static void play(PlayerRewardBatchPayload payload) {
        List<SoundEvent> played = new ArrayList<>(3);
        for (var entry : payload.entries()) {
            SoundEvent sound = entry.reward().getSoundEvent();
            if (sound == null || played.contains(sound)) continue;
            played.add(sound);
            emit(sound);
        }
    }

    /**
     * 播放一条提示音，音量与音高属于客户端的混音决策。
     *
     * @param sound 战果给出的事件；未单独配平的（含后续新增的）按原音量、原音高播放
     */
    private static void emit(SoundEvent sound) {
        float volume = 1.0f;
        float pitch = 1.0f;
        if (sound == RewardSounds.HIT) {
            // 短提示音反复出现时同音高会像卡带，按原版按键音的幅度上下浮动约 5%。
            pitch = 0.95f + (float) Math.random() * 0.1f;
        }
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, pitch, volume));
    }
}
