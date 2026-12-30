package io.github.sweetzonzi.machine_max.network.handler;

import io.github.sweetzonzi.machine_max.client.network.ClientSubPartHits;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** 双端注册入口只引用共通的载荷签名。 */
public final class SubPartHitEffectHandler {
    private SubPartHitEffectHandler() {}

    /**
     * 客户端主线程先转交射手反馈，世界特效只在本地已解析目标且本批允许时播放。
     * @param payload 服务端合批发来的命中记录
     * @param context 载荷接收上下文（主线程）
     */
    public static void handle(SubPartHitEffectPayload payload, IPayloadContext context) {
        if (!FMLEnvironment.dist.isClient()) return;
        var level = context.player().level();
        if (level.isClientSide()) ClientSubPartHits.handle(level, payload);
    }
}
