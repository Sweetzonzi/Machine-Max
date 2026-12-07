package io.github.sweetzonzi.machine_max.client.network;

import io.github.sweetzonzi.machine_max.client.render.gui.hud.RewardBannerOverlay;
import io.github.sweetzonzi.machine_max.client.sound.RewardAudio;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

/**
 * 战果批次到达客户端后的全部反应入口。
 *
 * <p>横幅与提示音是并列的两个消费者，彼此不调用：横幅负责屏幕上的累计读数与徽标，
 * 提示音负责听觉反馈。两者对同一批战果各自解释，更换或去掉其中一个不影响另一个；
 * 新增第三种反馈（例如提示条或震动）加在这里，同样不必改动已有两种。</p>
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
    }
}
