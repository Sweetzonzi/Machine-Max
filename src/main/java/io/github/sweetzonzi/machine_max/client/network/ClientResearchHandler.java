package io.github.sweetzonzi.machine_max.client.network;

import io.github.sweetzonzi.machine_max.client.render.gui.screen.BlueprintResearchScreen;
import io.github.sweetzonzi.machine_max.client.render.toast.BlueprintResearchToast;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.network.payload.research.ResearchCompletePayload;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;

import java.awt.*;

@OnlyIn(Dist.CLIENT)
public class ClientResearchHandler {
    public static void handleComplete(ResearchCompletePayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (!payload.product().isEmpty()) {
            mc.execute(() -> mc.getToasts().addToast(
                    new BlueprintResearchToast(
                            payload.product(),
                            MMLanguageRegistry.TOAST_RESEARCH_COMPLETE.translated(),
                            payload.product().getHoverName().copy().withColor(Color.WHITE.getRGB())
                    )
            ));
        }
    }

    /**
     * 打开研究台界面（研发树 / 蓝图库）。
     *
     * <p>由共通包的载荷处理器 {@code ResearchScreenOpenHandler} 以方法引用转发进来：触发打开的消息
     * 必须能经服务端转发，而打开界面只能在客户端做，因此界面类只在这里出现。</p>
     */
    public static void openBlueprintResearchScreen() {
        Minecraft.getInstance().setScreen(new BlueprintResearchScreen());
    }

}
