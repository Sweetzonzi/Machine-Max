package io.github.sweetzonzi.machine_max.network.handler.pda;

import io.github.sweetzonzi.machine_max.common.item.prop.PdaDepositService;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.network.payload.pda.PdaBindShortcutPayload;
import io.github.sweetzonzi.machine_max.network.payload.pda.PdaDepositPayload;
import io.github.sweetzonzi.machine_max.network.payload.pda.PdaSelectShortcutPayload;
import io.github.sweetzonzi.machine_max.network.payload.pda.PdaSetDesignModePayload;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Routes PDA requests on the server main thread. Validation belongs to {@link PdaDepositService}. */
public final class PdaPayloadHandler {
    private PdaPayloadHandler() {}

    public static void handleDeposit(PdaDepositPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        PdaDepositService.DepositResult result =
                PdaDepositService.deposit(player, payload.hand(), payload.slots(), payload.all());
        if (result.stored() > 0) {
            player.displayClientMessage(Component.translatable(
                    MMLanguageRegistry.MESSAGE_PDA_DEPOSIT_SUCCESS.tag, result.stored()), true);
        } else if (result.rejected() > 0) {
            player.displayClientMessage(Component.translatable(
                    MMLanguageRegistry.MESSAGE_PDA_DEPOSIT_REJECTED.tag, result.rejected()), true);
        }
    }

    public static void handleBindShortcut(PdaBindShortcutPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        PdaDepositService.bindShortcut(player, payload.hand(), payload.shortcutIndex(), payload.recipe().orElse(null));
    }

    public static void handleSelectShortcut(PdaSelectShortcutPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        PdaDepositService.selectShortcut(player, payload.hand(), payload.shortcutIndex());
    }

    public static void handleSetDesignMode(PdaSetDesignModePayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        PdaDepositService.setDesignMode(player, payload.hand(), payload.on());
    }
}
