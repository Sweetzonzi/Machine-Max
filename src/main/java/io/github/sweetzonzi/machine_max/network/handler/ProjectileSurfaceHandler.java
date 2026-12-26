package io.github.sweetzonzi.machine_max.network.handler;

import io.github.sweetzonzi.machine_max.client.render.ProjectileSurfaceEffects;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileHitSounds;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileSurfacePayload;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** 将服务端确认的方块和水面接触交给客户端主线程回放。 */
public final class ProjectileSurfaceHandler {
    private ProjectileSurfaceHandler() {}

    /**
     * 客户端主线程按命中前的材质播放粒子。方块入口叠加弹种与材质的命中音。
     *
     * @param payload 同一维度的有序表面事件
     * @param context 接收端上下文，维度已切换时跳过整批
     */
    public static void handle(ProjectileSurfacePayload payload, IPayloadContext context) {
        if (!FMLEnvironment.dist.isClient()) return;
        Level level = context.player().level();
        if (!level.isClientSide() || !level.dimension().equals(payload.dimension())) return;
        for (var hit : payload.hits()) {
            if (!ProjectileSurfacePayload.valid(hit)) continue;
            if (hit.kind() == ProjectileSurfaceHit.Kind.BLOCK_ENTRY) {
                var point = hit.point();
                var sound = hit.state().getSoundType();
                level.playLocalSound(point.x, point.y, point.z, sound.getHitSound(), SoundSource.BLOCKS,
                        sound.getVolume(), sound.getPitch(), false);
                ProjectileHitSounds.playGroundHit(level, hit.projectileId(), point);
            }
            ProjectileSurfaceEffects.play(level, hit);
        }
    }
}
