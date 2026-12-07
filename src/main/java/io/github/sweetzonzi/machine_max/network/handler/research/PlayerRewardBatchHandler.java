package io.github.sweetzonzi.machine_max.network.handler.research;

import io.github.sweetzonzi.machine_max.client.network.ClientRewardHandler;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** 在客户端主线程先覆盖余额镜像，再派发与余额独立的战果表现。 */
public final class PlayerRewardBatchHandler {
    private PlayerRewardBatchHandler() {}

    /**
     * 处理一批下行战果：先同步绝对余额，再把批次交给客户端表现层。
     *
     * <p>该载荷只由 {@code playToClient} 注册，处理器在双端注册处被绑定，因此客户端专属的调用必须落在侧别判断之后。</p>
     *
     * @param payload 服务端合批后的战果明细与可选余额
     * @param context 已由 {@code MainThreadPayloadHandler} 调度到主线程的上下文
     */
    public static void handle(PlayerRewardBatchPayload payload, IPayloadContext context) {
        var player = context.player();
        if (!FMLEnvironment.dist.isClient() || !player.level().isClientSide()) return;

        payload.balance().ifPresent(balance -> player.getData(MMAttachments.getBLUEPRINT()).setRp(player, balance));
        ClientRewardHandler.accept(payload);
    }
}
