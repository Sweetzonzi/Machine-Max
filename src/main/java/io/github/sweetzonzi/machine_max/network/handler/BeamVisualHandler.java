package io.github.sweetzonzi.machine_max.network.handler;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamPreset;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamVisualEvent;
import io.github.sweetzonzi.machine_max.network.payload.projectile.BeamVisualPayload;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 光束视觉包的接收端处理器：校验维度后经 {@link BeamVisualEvent#dispatch} 交给客户端渲染队列。
 */
public final class BeamVisualHandler {
    private BeamVisualHandler() {
    }

    public static void handle(BeamVisualPayload payload, IPayloadContext context) {
        if (!FMLEnvironment.dist.isClient()) return;
        Level level = context.player().level();
        if (!level.isClientSide()) return;
        if (payload.dimension() != level.dimension()) {
            MachineMax.LOGGER.warn("从错误维度收到光束视觉包: {}", payload.dimension());
            return;
        }
        BeamVisualEvent.dispatch(new BeamVisualEvent(
                payload.dimension(),
                payload.beamKey(),
                BeamPreset.byOrdinal(payload.presetOrdinal()),
                new Vec3(payload.startX(), payload.startY(), payload.startZ()),
                new Vec3(payload.endX(), payload.endY(), payload.endZ()),
                new Vec3(payload.upX(), payload.upY(), payload.upZ()),
                payload.impacted(),
                payload.stop(),
                payload.scattered(),
                payload.scattered()
                        ? new Vec3(payload.normalX(), payload.normalY(), payload.normalZ())
                        : Vec3.ZERO
        ));
    }
}
