package io.github.sweetzonzi.machine_max.network.handler;

import io.github.sweetzonzi.machine_max.client.render.gui.replay.HitReplayHud;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.post.ExplosionLightState;
import io.github.sweetzonzi.machine_max.common.mech.explosion.BlastDetonationEffects;
import io.github.sweetzonzi.machine_max.common.mech.explosion.BlastFrontVisual;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import io.github.sweetzonzi.machine_max.network.payload.explosion.ExplosionDetonatePayload;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Registers the blast front, light, particles and sound on the client main thread. */
public final class ExplosionDetonateHandler {
    private ExplosionDetonateHandler() {}

    public static void handle(ExplosionDetonatePayload payload, IPayloadContext context) {
        if (!FMLEnvironment.dist.isClient()) return;
        Level level = context.player().level();
        if (!level.isClientSide()) return;
        if (payload.dimension() != level.dimension()) {
            MachineMax.LOGGER.error("从错误维度收到起爆包: {}", payload.dimension());
            return;
        }

        ExplosionManager.get(level).addVisual(new BlastFrontVisual(payload.origin(), payload.params(), payload.seed()));
        HitReplayHud.INSTANCE.explosion(payload);
        ExplosionLightState.onDetonate(level, payload.origin(), payload.params());
        BlastDetonationEffects.playOnDetonate(level, payload.origin(), payload.params());
    }
}
