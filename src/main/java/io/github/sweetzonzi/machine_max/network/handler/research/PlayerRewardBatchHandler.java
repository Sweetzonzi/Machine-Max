package io.github.sweetzonzi.machine_max.network.handler.research;

import io.github.sweetzonzi.machine_max.client.render.gui.hud.RewardBannerOverlay;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** 在客户端主线程先覆盖余额镜像，再派发与余额独立的战果表现。 */
public final class PlayerRewardBatchHandler {
    private PlayerRewardBatchHandler() {}

    public static void handle(PlayerRewardBatchPayload payload, IPayloadContext context) {
        var player = context.player();
        payload.balance().ifPresent(balance -> player.getData(MMAttachments.getBLUEPRINT()).setRp(player, balance));
        RewardBannerOverlay.accept(payload);
    }
}
