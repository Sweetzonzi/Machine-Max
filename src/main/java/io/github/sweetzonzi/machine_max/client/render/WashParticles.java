package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleDefinitionLoader;
import cn.solarmoon.spark_core.particle.client.ParticleEmitterManager;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/** 客户端主线程按地表材质复用一组世界空间发射器，岸线两侧独立取色、计量与停喷。 */
final class WashParticles {
    private static final ResourceLocation[] LAND = {
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "wash_dust")
    };
    private static final ResourceLocation[] WATER = {
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "wash_spray"),
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "wash_foam"),
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "wash_mist")
    };
    private final ResourceLocation[] layers;
    private final ParticleEmitterInstance[] emitters;
    private final BlockState surface;
    private double rate;
    private int idleTicks;

    /**
     * 客户端主线程为一种材质保留独立的粒子层。
     *
     * @param water 命中水面时使用飞沫、泡沫与水雾
     * @param surface 供扬尘取色的地表方块状态
     */
    WashParticles(boolean water, BlockState surface) {
        this.surface = surface;
        layers = water ? WATER : LAND;
        emitters = new ParticleEmitterInstance[layers.length];
    }

    /**
     * 客户端主线程合并同材质落点的速率，优先在本刻轮换到的外圈点出生。
     *
     * @param level 当前世界
     * @param point 命中顶面的世界坐标，格
     * @param out 地表铺开的水平方向，航迹取航向的反向
     * @param strength 冲刷强度，范围 (0, 1]
     * @param share 本落点的发射率倍率，正数
     * @param flying 是否从航迹中心向两侧抛洒
     * @param connected 是否允许沿上一刻到本刻的连续地表插值出生
     */
    void emit(ClientLevel level, Vec3 point, Vec3 out, double strength, double share,
              boolean flying, boolean connected) {
        if (rate == 0) {
            var pose = new Matrix4f().translation((float) point.x, (float) point.y + 0.05f, (float) point.z)
                    .rotateY((float) Math.atan2(out.x, out.z)).scale((float) (0.5 + 0.75 * strength));
            var manager = ParticleEmitterManager.getInstance();
            for (int i = 0; i < layers.length; i++) {
                var template = ParticleDefinitionLoader.getInstance().getDefinition(layers[i]);
                var emitter = emitters[i];
                if (emitter == null || emitter.getDefinition() != template || !emitter.isEmitting()
                        || manager.getEmitter(emitter.getInstanceId()) != emitter) {
                    if (emitter != null) emitter.stopEmitting();
                    emitters[i] = null;
                    if (template == null) continue;
                    emitters[i] = emitter = new ParticleEmitterInstance(template, level);
                    if (layers == LAND) DustTint.fromBlock(surface).applyTo(emitter);
                    emitter.setTransform(pose);
                    manager.add(emitter);
                } else if (connected) {
                    emitter.updateTransform(pose);
                } else {
                    emitter.setTransform(pose);
                }
                emitter.setVariable("mm_flyby", flying ? 1 : 0);
            }
        }
        rate += share;
    }

    /**
     * 客户端主线程发布本刻累计速率。短暂射空时暂停出生，持续一秒无命中时释放发射器。
     *
     * @return 已停喷且可从气流源清理时为真
     */
    boolean flush() {
        for (var emitter : emitters) {
            if (emitter != null) emitter.setVariable("mm_wash", rate);
        }
        idleTicks = rate > 0 ? 0 : idleTicks + 1;
        rate = 0;
        if (idleTicks < 20) return false;
        stop();
        return true;
    }

    /** 客户端主线程停止所有粒子层的出生，交给 Spark 排空在场粒子。 */
    void stop() {
        for (var emitter : emitters) {
            if (emitter != null) emitter.stopEmitting();
        }
    }
}
