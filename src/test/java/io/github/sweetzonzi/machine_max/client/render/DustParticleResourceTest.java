package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleEffectDeserializer;
import cn.solarmoon.spark_core.particle.client.ParticleMolangEnvironment;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** 用 Spark 的运行时读取随包资源，核对发射器和粒子分别使用的距离。 */
class DustParticleResourceTest {
    private static final Path PARTICLES = Path.of(
            "src/main/resources/spark_modules/Machine-Max_Builtin/machine_max/particles");

    /**
     * 模拟客户端主线程。远处发射器降低出生率，同一发射器的粒子靠近镜头时逐个淡出。
     *
     * @param name 内置粒子定义的资源路径
     * @throws IOException 无法读取粒子定义
     */
    @ParameterizedTest
    @ValueSource(strings = {"dust_sand", "dust_red_sand", "dust_earth", "dust_snow", "tire_smoke"})
    void cameraDistanceControlsSpawnRateAndIndividualAlpha(String name) throws IOException {
        var id = ResourceLocation.fromNamespaceAndPath("machine_max", name);
        var json = JsonParser.parseString(Files.readString(PARTICLES.resolve(name + ".particle.json")));
        var effect = ParticleEffectDeserializer.deserialize(id, json);
        assertEquals(id, effect.getDescription().getIdentifier());
        assertEquals("particles_blend", effect.getDescription().getMaterial());
        assertFalse(effect.getEmitterPreset().hasLocalPosition());

        var env = new ParticleMolangEnvironment();
        var ctx = env.getContext();
        var rate = effect.getEmitterPreset().getSpawnRateExpr();
        assertNotNull(rate);
        ctx.bindCamera(Vec3.ZERO, new Matrix4f().translation(8, 0, 0));
        double nearby = env.evaluate(rate);
        ctx.bindCamera(Vec3.ZERO, new Matrix4f().translation(72, 0, 0));
        double distant = env.evaluate(rate);
        assertTrue(distant > 0 && distant < nearby);

        var particles = new ParticleArray(3);
        env.bindParticle(0.5, 2, new double[4]);
        for (float distance : new float[]{0.2f, 2, 8}) {
            int index = particles.allocate();
            particles.setPos(index, 0, 0, distance);
            ctx.bindParticlePosition(particles, index, null);
            for (var component : effect.getParticlePreset().getUpdateComponents()) {
                component.tick(particles, index, 0.05f, env);
            }
        }
        assertEquals(0, particles.getA(0));
        assertTrue(0 < particles.getA(1) && particles.getA(1) < particles.getA(2));
        assertTrue(particles.getA(2) < 1);
    }
}
