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
 * 客户端在物理快照刷新时推进发射器的出射方向插值样本。
 * 快照节拍与刚体位姿的上一/当前帧完全一致，避免 HUD 混用插值位姿与瞬时方向。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class LauncherFireDirectionSamples {
    private LauncherFireDirectionSamples() {
    }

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
                }
            }
        }
    }
}
