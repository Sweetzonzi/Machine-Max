package io.github.sweetzonzi.machine_max.client;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.AssemblyEffects;
import io.github.sweetzonzi.machine_max.client.render.SurfaceWash;
import io.github.sweetzonzi.machine_max.client.render.ThrusterEffects;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherEffects;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TargetLock;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterSubsystem;
import io.github.sweetzonzi.machine_max.common.registry.MMVisualEffects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import org.joml.Vector3f;

@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public class ClientSetup {
    /**
     * 客户端初始化阶段登记表现入口，目标提示音由客户端主线程按资源 ID 在听者位置播放。
     *
     * @param event 客户端初始化事件
     */
    @SubscribeEvent
    public static void init(FMLClientSetupEvent event) {
        MMVisualEffects.init();
        ThrusterSubsystem.installPresentation(ThrusterEffects.INSTANCE);
        VehicleCore.installMotionSink(vehicle ->
                AssemblyEffects.submit(vehicle, vehicle.getPosition(), vehicle.getVelocity()));
        LauncherEffects.installMuzzleWash((level, pose, strength) -> {
            var forward = SparkMathKt.toQuaternionf(pose.getRotation()).transform(new Vector3f(0, 0, -1));
            SurfaceWash.blast(level, SparkMathKt.toVec3(pose.getTranslation()), new Vec3(forward), strength);
        });
        TargetLock.installTargetSoundPlayer(id -> Minecraft.getInstance().getSoundManager().play(
                SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(id), 1.0F, 1.0F)));
        MachineMax.LOGGER.debug("Client setup complete");
    }
    /**
     * 客户端主线程在资源应用阶段解除当前粒子模板与循环声的引用。
     *
     * @param event 客户端重载监听器注册事件
     */
    @SubscribeEvent
    public static void registerReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) manager -> {
            ThrusterEffects.INSTANCE.clear();
            SurfaceWash.clear();
        });
    }
}
