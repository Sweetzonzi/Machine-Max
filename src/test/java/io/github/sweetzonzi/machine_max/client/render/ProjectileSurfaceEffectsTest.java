package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleEffectDeserializer;
import cn.solarmoon.spark_core.particle.client.ParticleMolangEnvironment;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import cn.solarmoon.spark_core.particle.common.data.IParticleComponent;
import cn.solarmoon.spark_core.particle.common.data.ParticleEffectDefinition;
import cn.solarmoon.spark_core.particle.common.data.ParticlePreset;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 用 Spark 运行时验证命中粒子在发射和每帧更新时消费的参数。 */
class ProjectileSurfaceEffectsTest {
    private record Burst(int count, int tier, boolean exit, int row) {}

    private static ParticleEmitterInstance emitter(ParticleEffectDefinition effect, DustTint color, Burst burst) {
        var emitter = new ParticleEmitterInstance(effect);
        emitter.setVariables(Map.of(
                "impact_count", burst.count(),
                "impact_tier", burst.tier(),
                "impact_exit", burst.exit() ? 1 : 0,
                "impact_row", burst.row()));
        if (color != null) color.applyTo(emitter);
        return emitter;
    }

    /**
     * 加载内置命中粒子，核对服务端事件对应的资源标识。
     *
     * @param name 内置粒子资源名
     * @return 供多个命中点共用的预编译模板
     * @throws IOException 资源读取失败
     */
    private static ParticleEffectDefinition load(String name) throws IOException {
        var id = ResourceLocation.fromNamespaceAndPath("machine_max", name);
        var file = ContentFiles.PACKS.resolve("Machine-Max_Builtin/machine_max/particles/" + name + ".particle.json");
        var effect = ParticleEffectDeserializer.deserialize(id, ContentFiles.parse(file));
        assertEquals(id, effect.getDescription().getIdentifier());
        assertFalse(effect.getEmitterPreset().hasLocalPosition());
        assertTrue(effect.getEmitterPreset().hasLocalVelocity());
        return effect;
    }

    /**
     * 模拟客户端主线程向上发射。两批粒子共用预编译模板，计数与图集行各自独立。
     *
     * @param name 命中粒子资源名
     * @throws IOException 资源读取失败
     */
    @ParameterizedTest
    @ValueSource(strings = {"impact_dust", "impact_spark", "impact_plume", "impact_ejecta",
            "impact_drop", "impact_foam", "impact_mist"})
    void normalAndBudgetApplyToOneBurst(String name) throws IOException {
        var effect = load(name);
        boolean soil = name.equals("impact_ejecta");
        var entry = new Burst(3, 0, false, soil ? 8 : 0);
        var exit = new Burst(7, 2, true, 16);
        for (var burst : new Burst[]{entry, exit}) {
            var color = name.equals("impact_dust") || soil ? DustTint.lighten(0.7f, 0.75f, 0.85f) : null;
            var emitter = emitter(effect, color, burst);
            emitter.updateTransform(new Matrix4f().translation(8, 0, 0).rotateX((float) (-Math.PI / 2)));
            emitter.tick(null, 0.05f);
            var buf = emitter.getDoubleBuffer().getRender();
            assertEquals(burst.count(), buf.getCount());
            for (int i = 0; i < buf.getCount(); i++) {
                assertTrue(buf.getWidth(i) > 0 && buf.getHeight(i) > 0);
                if (name.equals("impact_foam")) {
                    assertEquals(0, buf.getVelY(i), 1e-5, "泡沫沿水面散开");
                } else {
                    assertTrue(buf.getVelY(i) > 0, "地面与水面喷射沿外法线");
                }
                if (color != null) {
                    // 两张图集都按 8 像素分行，用实际 UV 高度核对取色行。
                    float stride = buf.getV1(i) - buf.getV0(i);
                    assertTrue(stride > 0 && buf.getV1(i) <= 1);
                    assertEquals(burst.row() / 8f, buf.getV0(i) / stride, 1e-5);
                    if (soil) {
                        assertTrue(buf.getB(i) > buf.getG(i) && buf.getG(i) > buf.getR(i), "泥沙保留方块色相");
                    } else if (burst.row() == 16) {
                        assertEquals(color.red(), buf.getR(i), 1e-5);
                        assertEquals(color.green(), buf.getG(i), 1e-5);
                        assertEquals(color.blue(), buf.getB(i), 1e-5);
                    }
                }
            }
            emitter.tick(null, 0.05f);
            assertEquals(burst.count(), emitter.getDoubleBuffer().getActiveCount(), "次帧不能重复发射");
        }
    }

    /**
     * 模拟客户端主线程，以相同的随机样本比较各档初速度、出入口锥角与单粒子近距淡出。
     *
     * @param name 命中粒子资源名
     * @throws IOException 资源读取失败
     */
    @ParameterizedTest
    @ValueSource(strings = {"impact_dust", "impact_spark", "impact_plume", "impact_ejecta",
            "impact_drop", "impact_foam", "impact_mist"})
    void launchAndCameraFadeUseInstanceParameters(String name) throws IOException {
        var effect = load(name);
        var env = new ParticleMolangEnvironment();
        env.bindEmitter(0, 1, new double[4]);
        env.getContext().bindCamera(Vec3.ZERO, new Matrix4f().translation(8, 0, 0));
        var tint = DustTint.lighten(0.5f, 0.3f, 0.2f);
        env.setVariable("ground_red", tint.red());
        env.setVariable("ground_green", tint.green());
        env.setVariable("ground_blue", tint.blue());
        var particles = new ParticleArray(4);
        double[] spread = new double[4];
        double[] speed = new double[4];
        for (int i = 0; i < 4; i++) {
            particles.allocate();
            env.setVariable("impact_count", 1);
            env.setVariable("impact_tier", Math.min(i, 2));
            env.setVariable("impact_exit", i == 3 ? 1 : 0);
            env.setVariable("impact_row", 8);
            env.bindParticle(0.08, 1, new double[]{0.15, 0.45, 0.6, 0.8});
            for (var component : effect.getEmitterPreset().getAllComponents()) {
                component.onSpawn(particles, i, env);
            }
            for (var component : effect.getParticlePreset().getAllComponents()) {
                component.onApply(particles, i, env);
            }
            double lateral = Math.hypot(particles.getVelX(i), particles.getVelY(i));
            double normal = particles.getVelZ(i);
            speed[i] = Math.hypot(lateral, normal);
            spread[i] = Math.atan2(lateral, normal);

            particles.setPos(i, 0, 0, i == 0 ? 0.2f : 8);
            env.getContext().bindParticlePosition(particles, i, null);
            for (var component : effect.getParticlePreset().getUpdateComponents()) {
                component.tick(particles, i, 0.05f, env);
            }
        }
        assertTrue(speed[0] < speed[1] && speed[1] < speed[2], "档位越高，喷射越快");
        if (!name.equals("impact_foam")) assertTrue(spread[3] < spread[2], "出口锥角更小");
        assertEquals(0, particles.getA(0));
        assertTrue(particles.getA(1) > 0 && particles.getA(1) <= 1);
        if (name.equals("impact_spark")) {
            // 加色混合使用 ONE、ONE，淡出需要压低 RGB。
            assertEquals(0, particles.getR(0) + particles.getG(0) + particles.getB(0));
            assertTrue(particles.getR(1) > 0);
        }
        if (name.equals("impact_dust") || name.equals("impact_ejecta")) {
            assertTrue(particles.getR(1) > particles.getG(1) && particles.getG(1) > particles.getB(1));
        }
    }

    /**
     * 模拟客户端主线程逐刻观察同一颗粒子。上升和下降都要能看见它，
     * 空中颗粒的宽度保持稳定，水滴只沿竖直方向伸展，触水后贴水平面减速扩散并淡出。
     * 相机在水面旁，液面采用非整数的负高度。
     *
     * @param name 受重力作用的粒子资源名
     * @throws IOException 资源读取失败
     */
    @ParameterizedTest
    @ValueSource(strings = {"impact_plume", "impact_drop", "impact_ejecta"})
    void pixelArcsRiseAndFallBeforeExpiry(String name) throws IOException {
        boolean water = !name.equals("impact_ejecta");
        float surface = -53.125f;
        var base = observedFrom(load(name), new Vec3(0, surface + 1, 0));
        for (int tier = 0; tier <= 2; tier++) {
            var effect = water ? ProjectileSurfaceEffects.withWaterSpread(base, surface) : base;
            var emitter = emitter(effect, null, new Burst(1, tier, false, water ? 0 : 8));
            emitter.updateTransform(new Matrix4f().translation(8, surface + 0.04f, 0)
                    .rotateX((float) (-Math.PI / 2)));
            float peak = 0, width = 0, height = 0;
            boolean falling = false, landed = false;
            double radius = 0, speed = Double.POSITIVE_INFINITY;
            float alpha = 1;
            int afloat = 0;
            for (int step = 0; step < 80 && emitter.isActive(); step++) {
                emitter.tick(null, 0.05f);
                var buf = emitter.getDoubleBuffer().getRender();
                if (buf.getCount() == 0) break;
                if (step == 0) {
                    assertTrue(buf.getVelY(0) > 0);
                    width = buf.getWidth(0);
                    height = buf.getHeight(0);
                    if (water) assertTrue(height > width, "快速上升的水滴沿竖直方向伸展");
                    else assertEquals(width, height, 1e-5, "方块碎片保持正方形");
                    if (!water) assertTrue((buf.getCollFlags(0) & ParticleArray.COLL_EXPIRE) != 0);
                }
                float y = buf.getPosY(0) - surface;
                peak = Math.max(peak, y);
                if (water) {
                    assertTrue(y >= 0, "水滴不穿过液面");
                    if (buf.getDirY(0) == 1) {
                        assertEquals(0, buf.getVelY(0), 1e-5);
                        assertEquals(0, y, 0.05, "泡沫紧贴水面");
                        double nextRadius = Math.hypot(buf.getPosX(0) - 8, buf.getPosZ(0));
                        double nextSpeed = Math.hypot(buf.getVelX(0), buf.getVelZ(0));
                        assertTrue(nextRadius > radius && nextSpeed < speed);
                        assertTrue(buf.getA(0) < alpha);
                        if (afloat == 0) assertTrue(buf.getA(0) > 0);
                        radius = nextRadius;
                        speed = nextSpeed;
                        alpha = buf.getA(0);
                        afloat++;
                        landed = true;
                        continue;
                    }
                    assertEquals(0, afloat, "泡沫不会再次升空");
                }
                assertEquals(width, buf.getWidth(0), 1e-5);
                if (water) assertTrue(buf.getHeight(0) >= width, "水滴到达顶点也保留完整像素块");
                else assertEquals(height, buf.getHeight(0), 1e-5);
                assertTrue(buf.getA(0) > 0, "从抛出到接触表面始终可见");
                if (y <= 0) {
                    landed = true;
                    break;
                }
                if (buf.getVelY(0) < 0 && y < peak) falling = true;
            }
            assertTrue(falling && landed, "粒子在空中有下降段，随后落回表面");
            if (water) assertTrue(afloat > 1 && emitter.isExpired(), "水滴连续滑行后回收");
        }
    }

    /**
     * 客户端模拟器按随机半径与方位角采样主柱和外围水花：出生半径越大，轴向速度越低。
     * 每颗粒子都沿各自的随机方位角向外展开。
     *
     * @throws IOException 资源读取失败
     */
    @Test
    void waterLaunchSlowsContinuouslyFromAxisToOuterSpray() throws IOException {
        var plume = load("impact_plume");
        var drop = load("impact_drop");
        for (int tier = 0; tier <= 2; tier++) {
            for (var layer : new ParticleArray[]{launch(plume, tier, 0, 64), launch(drop, tier, 0, 64)}) {
                int n = layer.getCount();
                assertTrue(n > 8);
                for (int i = 0; i < n; i++) {
                    float x = layer.getPrevPosX(i), z = layer.getPrevPosZ(i);
                    assertTrue(x * layer.getVelX(i) + z * layer.getVelZ(i) > 0, "水滴沿随机方位角径向向外展开");
                    for (int j = i + 1; j < n; j++) {
                        double ri = Math.hypot(x, z);
                        double rj = Math.hypot(layer.getPrevPosX(j), layer.getPrevPosZ(j));
                        if (Math.abs(ri - rj) < 0.02) continue;
                        boolean lower = ri > rj ? layer.getVelY(i) < layer.getVelY(j)
                                : layer.getVelY(i) > layer.getVelY(j);
                        assertTrue(lower, "轴向速度随出生半径递减");
                    }
                }
            }
        }
    }

    /**
     * 在水面上方比较不同速度的同尺寸粒子，验证拉伸只受竖直速率影响且有上限。
     */
    @Test
    void waterStretchUsesVerticalSpeedInBothDirections() {
        var spread = new ProjectileWaterSpread(0);
        var env = new ParticleMolangEnvironment();
        var particles = new ParticleArray(5);
        float[] speeds = {0, 7, -7, 100, -200};
        for (int i = 0; i < speeds.length; i++) {
            particles.allocate();
            particles.setPos(i, 0, 20, 0);
            particles.setVel(i, i * 3, speeds[i], 5);
            particles.setWidth(i, 1);
            particles.setHeight(i, 1);
            spread.tick(particles, i, 0.05f, env);
            assertEquals(1, particles.getWidth(i));
        }
        assertEquals(1, particles.getHeight(0), "顶点保持基础比例");
        assertTrue(particles.getHeight(1) > particles.getHeight(0));
        assertEquals(particles.getHeight(1), particles.getHeight(2), "同速上升和下降拉伸一致");
        assertTrue(particles.getHeight(3) > particles.getHeight(1));
        assertEquals(particles.getHeight(4), particles.getHeight(3), "高速拉伸有上限");
    }

    /**
     * 无世界模拟在每刻开始时清空相机，夹具在着色求值前绑定固定观察点与世界坐标。
     *
     * @param base 共享的世界空间粒子定义
     * @param camera 相机世界坐标，格
     * @return 仅本次试验使用的粒子定义
     */
    private static ParticleEffectDefinition observedFrom(ParticleEffectDefinition base, Vec3 camera) {
        var preset = base.getParticlePreset();
        var components = new ArrayList<>(Arrays.asList(preset.getAllComponents()));
        components.addFirst(new IParticleComponent() {
            /**
             * 在当前粒子的位置上模拟可用的客户端相机。
             *
             * @param buf 世界空间粒子缓冲区
             * @param index 当前粒子序号
             * @param dt 逻辑步长，秒
             * @param env 本发射器的表达式环境
             */
            @Override
            public void tick(ParticleArray buf, int index, float dt, ParticleMolangEnvironment env) {
                env.getContext().bindCamera(camera, new Matrix4f());
                env.getContext().bindParticlePosition(buf, index, null);
            }
        });
        var particles = new ParticlePreset(components, preset.getDefinitions(), preset.getFaceCameraMode(),
                preset.hasLighting(), preset.getCollisionEvents());
        return new ParticleEffectDefinition(base.getIdentifier(), base.getDescription(), base.getEmitterPreset(),
                particles, base.getCurves(), base.getEvents());
    }

    /**
     * 模拟客户端主线程比较同档的抛射分布：主柱比水花更竖直，方块碎屑按材质行递减，
     * 外圈喷射比内芯更偏水平。
     *
     * @throws IOException 资源读取失败
     */
    @Test
    void coresAndCrownsHaveDistinctLaunchAngles() throws IOException {
        var plume = load("impact_plume");
        var drop = load("impact_drop");
        var debris = load("impact_ejecta");
        for (int tier = 0; tier <= 2; tier++) {
            var core = launch(plume, tier, 0, 512);
            var crown = launch(drop, tier, 0, 512);
            assertTrue(meanVelY(core) > meanVelY(crown), "主柱比水花更竖直");
            assertTrue(meanSpread(core) < meanSpread(crown), "主柱比水花更集中");
            var soil = launch(debris, tier, 8, 512);
            var mud = launch(debris, tier, 16, 512);
            var rock = launch(debris, tier, 24, 512);
            assertTrue(meanVelY(soil) > meanVelY(mud) && meanVelY(mud) > meanVelY(rock),
                    "同档高抛初速按干土、湿泥、硬质碎片递减");
            double outerMin = Double.POSITIVE_INFINITY;
            double innerMax = 0;
            for (int i = 0; i < soil.getCount(); i++) {
                double value = spread(soil, i);
                if (soil.getRandom2(i) > 0.5) outerMin = Math.min(outerMin, value);
                else innerMax = Math.max(innerMax, value);
            }
            assertTrue(outerMin > innerMax, "外圈喷射比内芯更偏水平");
        }
    }

    /**
     * 模拟向水平法线喷出墙体碎屑。重力保持世界方向，颗粒离墙后向地面落下。
     *
     * @throws IOException 资源读取失败
     */
    @Test
    void wallGravityIsIndependentOfTheLaunchAxis() throws IOException {
        var burst = new Burst(12, 1, false, 24);
        var emitter = emitter(load("impact_ejecta"), null, burst);
        emitter.updateTransform(new Matrix4f().rotateY((float) (Math.PI / 2)));
        emitter.tick(null, 0.05f);
        var buf = emitter.getDoubleBuffer().getRender();
        assertEquals(burst.count(), buf.getCount());
        for (int i = 0; i < buf.getCount(); i++) {
            assertTrue(buf.getVelX(i) > 0);
            assertTrue(buf.getAccelY(i) < 0);
            assertEquals(0, buf.getAccelX(i), 1e-5);
            assertEquals(0, buf.getAccelZ(i), 1e-5);
        }
    }

    /**
     * 在无世界的客户端模拟器中发射一批粒子，采集首刻的世界速度。
     *
     * @param base 共享粒子定义
     * @param tier 动能档位，0 至 2
     * @param row 材质图集的纵向像素偏移
     * @return 首刻完成后的渲染缓冲区
     */
    private static ParticleArray launch(ParticleEffectDefinition base, int tier, int row) {
        return launch(base, tier, row, 12);
    }

    /**
     * 在无世界的客户端模拟器中发射指定数量的粒子，采集首刻的世界速度。
     *
     * @param base 共享粒子定义
     * @param tier 动能档位，0 至 2
     * @param row 材质图集的纵向像素偏移
     * @param count 本次瞬发粒子数
     * @return 首刻完成后的渲染缓冲区
     */
    private static ParticleArray launch(ParticleEffectDefinition base, int tier, int row, int count) {
        var emitter = emitter(base, null, new Burst(count, tier, false, row));
        emitter.updateTransform(new Matrix4f().rotateX((float) (-Math.PI / 2)));
        emitter.tick(null, 0.05f);
        return emitter.getDoubleBuffer().getRender();
    }

    /**
     * 计算相对竖直轴的离轴角。
     *
     * @param buf 首刻粒子缓冲区
     * @param index 粒子序号
     * @return 离轴角，弧度
     */
    private static double spread(ParticleArray buf, int index) {
        return Math.atan2(Math.hypot(buf.getVelX(index), buf.getVelZ(index)), buf.getVelY(index));
    }

    private static double meanVelY(ParticleArray buf) {
        double sum = 0;
        for (int i = 0; i < buf.getCount(); i++) sum += buf.getVelY(i);
        return sum / buf.getCount();
    }

    private static double meanSpread(ParticleArray buf) {
        double sum = 0;
        for (int i = 0; i < buf.getCount(); i++) sum += spread(buf, i);
        return sum / buf.getCount();
    }

    /**
     * 模拟客户端主线程把接近白色的砂粒送入最亮的随机分支。
     * 顶点颜色使用 8 位通道，超出单位区间的值会在写入顶点时回绕。
     *
     * @throws IOException 资源读取失败
     */
    @Test
    void brightSandStaysInVertexColorRange() throws IOException {
        var preset = load("impact_ejecta").getParticlePreset();
        var env = new ParticleMolangEnvironment();
        env.bindEmitter(0, 1, new double[4]);
        var tint = DustTint.lighten(1, 0.95f, 0.85f);
        env.setVariable("impact_count", 1);
        env.setVariable("impact_tier", 2);
        env.setVariable("impact_exit", 0);
        env.setVariable("impact_row", 8);
        env.setVariable("ground_red", tint.red());
        env.setVariable("ground_green", tint.green());
        env.setVariable("ground_blue", tint.blue());
        env.bindParticle(0.1, 0.5, new double[]{0.3, 0.7, 0.999, 0.5});
        var particles = new ParticleArray(1);
        particles.allocate();
        for (var component : preset.getAllComponents()) {
            component.onApply(particles, 0, env);
        }
        for (float channel : new float[]{particles.getR(0), particles.getG(0), particles.getB(0)}) {
            assertTrue(channel > 0 && channel <= 1, "砂粒颜色通道越界 " + channel);
        }
    }
}
