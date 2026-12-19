package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleEffectDeserializer;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.minecraft.resources.ResourceLocation;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/** 用 Spark 实际加载水花资源并推进世界空间粒子，覆盖方向、着色和自然消散。 */
class WaterParticleTest {
    /**
     * 测试线程定位客户端直接引用的粒子，独立推进单个发射器。
     * @param path 粒子资源路径
     * @param yaw 发射方向绕 Y 轴的弧度
     * @return 出生并积分一帧的发射器
     */
    private static ParticleEmitterInstance spawn(String path, float yaw) throws IOException {
        var id = ResourceLocation.fromNamespaceAndPath("machine_max", path);
        for (var file : ContentFiles.jsonInEveryNamespace("particles")) {
            if (!file.getFileName().toString().equals(path + ".particle.json")) continue;
            var json = ContentFiles.json(file);
            var desc = json.getAsJsonObject("particle_effect").getAsJsonObject("description");
            if (!id.toString().equals(desc.get("identifier").getAsString())) continue;
            var emitter = new ParticleEmitterInstance(ParticleEffectDeserializer.deserialize(id, json), null);
            emitter.setRotation(new Quaternionf().rotationY(yaw));
            emitter.tick(null, 0.05f);
            var buffer = emitter.getDoubleBuffer();
            assertTrue(buffer.getActiveCount() > 0, id.toString());
            var particles = buffer.getRender();
            for (int i = 0; i < buffer.getActiveCount(); i++) {
                assertTrue((particles.getCollFlags(i) & ParticleArray.COLL_ENABLED) != 0);
                assertTrue((particles.getCollFlags(i) & ParticleArray.COLL_EXPIRE) != 0);
                assertTrue(particles.getCollRadius(i) > 0);
                assertEquals(1f, particles.getR(i), 1e-5f);
                assertEquals(1f, particles.getG(i), 1e-5f);
                assertEquals(1f, particles.getB(i), 1e-5f);
                assertTrue(particles.getA(i) > 0 && particles.getA(i) < 1);
            }
            return emitter;
        }
        return fail("缺少水花资源 " + id);
    }

    /** 测试线程核对甩水方向随发射器旋转，重力持续降低竖直速度。 */
    @Test
    void sprayRotatesAndFalls() throws IOException {
        for (float yaw : new float[]{0, (float) Math.PI}) {
            var emitter = spawn("water_spray", yaw);
            var buffer = emitter.getDoubleBuffer();
            var first = buffer.getRender();
            for (int i = 0; i < buffer.getActiveCount(); i++) {
                assertTrue(first.getVelZ(i) * Math.cos(yaw) > 0);
                assertTrue(first.getVelY(i) > 0);
            }
            float upward = first.getVelY(0);
            emitter.tick(null, 0.05f);
            assertTrue(buffer.getRender().getVelY(0) < upward);
            assertDissipates(emitter);
        }
    }

    /** 测试线程核对水平泡沫有向上的法线，随时间向外漂移。 */
    @Test
    void foamStaysOnSurface() throws IOException {
        var emitter = spawn("water_foam", 0);
        var buffer = emitter.getDoubleBuffer();
        for (int tick = 0; tick < 6; tick++) {
            var particles = buffer.getRender();
            for (int i = 0; i < buffer.getActiveCount(); i++) {
                assertTrue(particles.getDirY(i) > 0.99f);
                assertEquals(0, particles.getVelY(i), 1e-5);
                assertTrue(particles.getPosY(i) > 0 && particles.getPosY(i) < 0.1);
                assertTrue(particles.getVelZ(i) > 0);
            }
            emitter.tick(null, 0.05f);
        }
        assertDissipates(emitter);
    }

    /**
     * 测试线程验证短时特效能自行收尾。
     * @param emitter 已经出粒的瞬时发射器
     */
    private static void assertDissipates(ParticleEmitterInstance emitter) {
        for (int tick = 0; tick < 40; tick++) emitter.tick(null, 0.05f);
        assertFalse(emitter.isEmitting());
        assertEquals(0, emitter.getDoubleBuffer().getActiveCount());
    }
}
