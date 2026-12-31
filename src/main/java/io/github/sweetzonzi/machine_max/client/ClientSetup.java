package io.github.sweetzonzi.machine_max.client;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.ThrusterEffects;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterSubsystem;
import io.github.sweetzonzi.machine_max.common.registry.MMVisualEffects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public class ClientSetup {
    /**
     * 客户端初始化阶段登记表现入口，座位提示音由客户端主线程按资源 ID 在听者位置播放。
     *
     * @param event 客户端初始化事件
     */
    @SubscribeEvent
    public static void init(FMLClientSetupEvent event) {
        MMVisualEffects.init();
        ThrusterSubsystem.installPresentation(ThrusterEffects.INSTANCE);
        SeatSubsystem.installTargetSoundPlayer(id -> Minecraft.getInstance().getSoundManager().play(
                SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(id), 1.0F, 1.0F)));
        MachineMax.LOGGER.debug("Client setup complete");
    }
    /** 客户端资源应用阶段解除当前模板与循环声的引用。 */
    @SubscribeEvent
    public static void registerReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) manager -> ThrusterEffects.INSTANCE.clear());
    }
}
