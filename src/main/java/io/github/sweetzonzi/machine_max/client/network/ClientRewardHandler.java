package io.github.sweetzonzi.machine_max.client.network;

import io.github.sweetzonzi.machine_max.client.render.gui.replay.HitReplayHud;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.RewardBannerOverlay;
import io.github.sweetzonzi.machine_max.client.sound.RewardAudio;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 战果批次到达客户端后的全部反应入口。
 *
 * <p>横幅累计读数和徽标，提示音负责听觉，命中回放按目标编号标记失效与摧毁。
 * 三个消费者独立读取同一批战果。</p>
 */
@OnlyIn(Dist.CLIENT)
public final class ClientRewardHandler {
    private ClientRewardHandler() {}

    /**
     * 把一个到达的战果批次分发给各客户端反馈。
     *
     * @param payload 已由 {@code PlayerRewardBatchHandler} 送到客户端主线程的批次；空明细的纯余额包同样会走这里，两个消费者各自忽略
     */
    public static void accept(PlayerRewardBatchPayload payload) {
        RewardBannerOverlay.accept(payload);
        RewardAudio.play(payload);
        HitReplayHud.INSTANCE.rewards(payload);
    }
}
