package io.github.sweetzonzi.machine_max.client.network;

import io.github.sweetzonzi.machine_max.client.render.gui.screen.BlueprintResearchScreen;
import io.github.sweetzonzi.machine_max.client.render.toast.BlueprintResearchToast;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.network.payload.research.ResearchCompletePayload;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import java.awt.Color;

@OnlyIn(Dist.CLIENT)
public final class ClientResearchHandler {
    private ClientResearchHandler() {}

    public static void handleComplete(ResearchCompletePayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (!payload.product().isEmpty()) {
            mc.getToasts().addToast(
                    new BlueprintResearchToast(
                            payload.product(),
                            MMLanguageRegistry.TOAST_RESEARCH_COMPLETE.translated(),
                            payload.product().getHoverName().copy().withColor(Color.WHITE.getRGB())
                    )
            );
        }
    }

    /**
     * 打开研究台界面（研发树 / 蓝图库）。
     *
     * <p>由 {@code ResearchClientboundHandler} 在客户端主线程调用。</p>
     */
    public static void openBlueprintResearchScreen() {
        Minecraft.getInstance().setScreen(new BlueprintResearchScreen());
    }

}
