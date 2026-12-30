package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleEffectDeserializer;
import cn.solarmoon.spark_core.particle.client.ParticleMolangEnvironment;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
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
    @ValueSource(strings = {"dust_sand", "dust_red_sand", "dust_earth", "dust_gravel", "dust_snow", "tire_smoke"})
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
        double firstStep = env.evaluate(rate);
        assertTrue(firstStep * 0.05 >= 1, "单步接触也需要生成粒子");
        if (!name.equals("tire_smoke")) {
            env.setVariable("ground_burst", 3);
            assertTrue(env.evaluate(rate) > firstStep, "强撞击在第一步集中扬尘");
        }
        env.bindEmitter(0.5, 10, new double[4]);
        double nearby = env.evaluate(rate);
        env.setVariable("ground_burst", 0);
        assertEquals(nearby, env.evaluate(rate), "正常滚动与撞击共用稳态速率");
        ctx.bindCamera(Vec3.ZERO, new Matrix4f().translation(72, 0, 0));
        double distant = env.evaluate(rate);
        assertTrue(distant > 0 && distant < nearby);

        var tint = DustTint.lighten(0.6f, 0.4f, 0.15f);
        assertTrue(tint.red() > 0.6 && tint.red() - tint.blue() < 0.45);
        env.setVariable("ground_red", tint.red());
        env.setVariable("ground_green", tint.green());
        env.setVariable("ground_blue", tint.blue());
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
        if (name.equals("dust_sand")) {
            assertTrue(particles.getR(1) > particles.getG(1) && particles.getG(1) > particles.getB(1));
            assertTrue(particles.getR(1) <= 1 && particles.getB(1) > 0);
        } else if (!name.equals("tire_smoke")) {
            assertEquals(tint.red(), particles.getR(1), 1e-5);
            assertEquals(tint.green(), particles.getG(1), 1e-5);
            assertEquals(tint.blue(), particles.getB(1), 1e-5);
        }
        assertEquals(0, particles.getA(0));
        assertTrue(0 < particles.getA(1) && particles.getA(1) < particles.getA(2));
        assertTrue(particles.getA(2) < 1);
    }

    @Test
    void groundDustUsesSmallDistinctPixelMasks() throws IOException {
        var atlas = javax.imageio.ImageIO.read(PARTICLES.resolve("../textures/particle/ground_dust.png").toFile());
        for (String name : new String[]{"dust_sand", "dust_red_sand", "dust_earth", "dust_gravel", "dust_snow", "tire_smoke"}) {
            var effect = JsonParser.parseString(Files.readString(PARTICLES.resolve(name + ".particle.json")))
                    .getAsJsonObject().getAsJsonObject("particle_effect");
            assertEquals("machine_max:textures/particle/ground_dust", effect.getAsJsonObject("description")
                    .getAsJsonObject("basic_render_parameters").get("texture").getAsString());
            var uv = effect.getAsJsonObject("components").getAsJsonObject("minecraft:particle_appearance_billboard")
                    .getAsJsonObject("uv");
            assertEquals(atlas.getWidth(), uv.get("texture_width").getAsInt());
            assertEquals(atlas.getHeight(), uv.get("texture_height").getAsInt());
            int width = uv.getAsJsonArray("uv_size").get(0).getAsInt();
            int height = uv.getAsJsonArray("uv_size").get(1).getAsInt();
            int y = uv.getAsJsonArray("uv").get(1).getAsInt();
            var masks = new java.util.HashSet<String>();
            for (int x = 0; x < atlas.getWidth(); x += width) {
                int[] pixels = atlas.getRGB(x, y, width, height, null, 0, width);
                assertTrue(java.util.Arrays.stream(pixels).anyMatch(pixel -> pixel >>> 24 == 0));
                assertTrue(java.util.Arrays.stream(pixels).anyMatch(pixel -> pixel >>> 24 > 128));
                masks.add(java.util.Arrays.toString(pixels));
            }
            assertTrue(masks.size() > 1);
        }
    }
}
