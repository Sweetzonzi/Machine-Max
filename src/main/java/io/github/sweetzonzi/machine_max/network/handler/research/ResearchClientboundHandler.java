package io.github.sweetzonzi.machine_max.network.handler.research;

import io.github.sweetzonzi.machine_max.client.network.ClientResearchHandler;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.network.payload.research.ResearchCompletePayload;
import io.github.sweetzonzi.machine_max.network.payload.research.ResearchScreenOpenPayload;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Receives research UI notifications on the client main thread. */
public final class ResearchClientboundHandler {
    private ResearchClientboundHandler() {}

    public static void handleComplete(ResearchCompletePayload payload, IPayloadContext context) {
        if (!FMLEnvironment.dist.isClient()) return;
        Player player = context.player();
        if (!player.level().isClientSide()) return;

        var research = player.getData(MMAttachments.getBLUEPRINT());
        research.getCompletedResearches().add(payload.researchId());
        research.markDirty(player);
        ClientResearchHandler.handleComplete(payload);
    }

    public static void handleScreenOpen(ResearchScreenOpenPayload payload, IPayloadContext context) {
        if (!FMLEnvironment.dist.isClient() || !context.player().level().isClientSide()) return;
        ClientResearchHandler.openBlueprintResearchScreen();
    }
}
