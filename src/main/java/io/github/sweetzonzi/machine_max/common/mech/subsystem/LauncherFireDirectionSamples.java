package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;

import java.util.Map;

/**
 * 客户端在同一次物理快照中采集出射方向和武器站后坐角，使相机、小环与刚体位姿对齐。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class LauncherFireDirectionSamples {
    private LauncherFireDirectionSamples() {
    }

    /**
     * 主线程在物理线程获准推进下一步前遍历本端子系统。
     *
     * @param event 当前维度已完成的物理快照
     */
    @SubscribeEvent
    public static void onSnapshotReady(PhysicsSnapshotReadyEvent event) {
        Level level = event.getPhysicsLevel().getMcLevel();
        if (!level.isClientSide()) return;
        Map<Integer, DestroyableObject> objects = ObjectManager.levelDestroyableObjects.get(level);
        if (objects == null || objects.isEmpty()) return;
        for (DestroyableObject object : objects.values()) {
            if (!(object instanceof SubPart subPart)) continue;
            for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                if (subsystem instanceof LauncherSubsystem launcher) {
                    launcher.captureEffectiveFireDirectionSample();
                } else if (subsystem instanceof WeaponControllerSubsystem controller) {
                    controller.captureRecoilSample();
                }
            }
        }
    }
}
