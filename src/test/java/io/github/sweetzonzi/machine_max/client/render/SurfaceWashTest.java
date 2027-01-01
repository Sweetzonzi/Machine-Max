package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleEffectDeserializer;
import cn.solarmoon.spark_core.particle.common.ParticleEmitterInstance;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static io.github.sweetzonzi.machine_max.client.render.DustTrail.Surface.*;
import static org.junit.jupiter.api.Assertions.*;

/** 在测试主线程验证排气锥的地表覆盖、衰减和 Spark 世界空间粒子的生命周期。 */
class SurfaceWashTest {
    /** 测试主线程以岸线为界，垂直排气须同时覆盖两侧，外圈气流指向各自外侧。 */
    @Test
    void verticalConeStraddlesShoreAndPushesOutward() {
        Vec3 down = new Vec3(0, -1, 0);
        Vec3[] rays = new Vec3[4];
        for (double phase = 0; phase < 2 * Math.PI; phase += 0.17) {
            int count = SurfaceWash.directions(down, phase, 0.4, rays);
            boolean left = false, right = false, center = false;
            for (int i = 0; i < count; i++) {
                Vec3 ray = rays[i];
                assertEquals(1, ray.length(), 1e-6);
                assertTrue(ray.y < 0);
                left |= ray.x < 0;
                right |= ray.x > 0;
                center |= ray.equals(down);
                Vec3 flow = SurfaceWash.outflow(down, ray, phase);
                assertEquals(0, flow.y);
                assertTrue(flow.lengthSqr() > 0);
                if (!ray.equals(down)) assertTrue(flow.dot(ray) > 0);
            }
            assertTrue(left && right && center);
        }
    }

    /** 测试主线程验证水平喷口的锥体下缘能触地，斜喷顺流，向上排气跳过地面探测。 */
    @Test
    void shallowJetsCanReachGroundWithoutBlowingBackwards() {
        Vec3[] rays = new Vec3[4];
        assertEquals(0, SurfaceWash.directions(new Vec3(0, 1, 0), 0, 0.4, rays));
        for (Vec3 axis : new Vec3[]{new Vec3(0, 0, -1), new Vec3(-1, 0, 0), new Vec3(1, -0.3, 1).normalize()}) {
            for (double phase = 0; phase < 2 * Math.PI; phase += 0.17) {
                int count = SurfaceWash.directions(axis, phase, 0.4, rays);
                assertTrue(count > 0);
                for (int i = 0; i < count; i++) {
                    assertTrue(rays[i].y < 0);
                    assertTrue(rays[i].dot(axis) > 0);
                    assertTrue(SurfaceWash.outflow(axis, rays[i], phase).dot(axis) > 0);
                }
            }
        }
    }

    /** 测试主线程验证距离、入射角、地表与负载对冲刷强弱的约束。 */
    @Test
    void materialIncidenceAndDistanceLimitTheWash() {
        double near = SurfaceWash.intensity(1, -1, 0.1);
        assertTrue(near > SurfaceWash.intensity(1, -1, 0.8));
        assertTrue(near > SurfaceWash.intensity(1, -0.25, 0.1));
        assertTrue(near > SurfaceWash.intensity(0.5, -1, 0.1));
        assertEquals(0, SurfaceWash.intensity(0, -1, 0));
        assertEquals(0, SurfaceWash.intensity(1, -1, 1));
        assertEquals(0, SurfaceWash.intensity(1, 1, 0));
        double hard = SurfaceWash.dustFactor(PAVEMENT);
        assertTrue(hard > 0);
        for (var surface : new DustTrail.Surface[]{SAND, RED_SAND, GRAVEL, SOIL, GRASS, SNOW}) {
            assertTrue(SurfaceWash.dustFactor(surface) > hard);
        }
        assertEquals(0, SurfaceWash.dustFactor(MUD));
        assertEquals(0, SurfaceWash.dustFactor(OTHER));
    }

    /** 测试主线程确认冲击前强后弱，掠地仅在高速区间随速度增强。 */
    @Test
    void pulsesDieAwayAndFastPassesBuildStrength() {
        assertTrue(SurfaceWash.burstRate(3) > SurfaceWash.burstRate(2));
        assertTrue(SurfaceWash.burstRate(2) > SurfaceWash.burstRate(1));
        assertTrue(SurfaceWash.burstRate(1) > 0);
        assertEquals(0, SurfaceWash.burstRate(0));
        assertEquals(0, SurfaceWash.flybyDrive(12));
        assertTrue(SurfaceWash.flybyDrive(50) > 0);
        assertTrue(SurfaceWash.flybyDrive(50) < SurfaceWash.flybyDrive(100));
        assertEquals(1, SurfaceWash.flybyDrive(400));
    }

    /** 测试主线程验证水平占地决定航迹尺度，高度、平移和水平坐标轴交换不影响结果。 */
    @Test
    void flybyDependsOnHorizontalFootprint() {
        var fragment = new AABB(0, 0, 0, 0.3, 0.3, 0.3);
        var vehicle = new AABB(0, 0, 0, 2, 1, 4);
        var aircraft = new AABB(0, 0, 0, 12, 3, 16);
        assertTrue(SurfaceWash.footprint(fragment) < SurfaceWash.footprint(vehicle));
        assertTrue(SurfaceWash.footprint(vehicle) < SurfaceWash.footprint(aircraft));
        assertEquals(SurfaceWash.footprint(vehicle), SurfaceWash.footprint(new AABB(1, 2, 3, 5, 99, 5)));
        assertEquals(0, SurfaceWash.footprint(new AABB(1, 0, 1, 1, 2, 5)));
        assertEquals(1, SurfaceWash.footprint(aircraft.inflate(100)));
    }

    /** 测试主线程验证冲击径向衰减，侧后方可受扰且弱于正面。 */
    @Test
    void blastWrapsBehindTheMuzzleWithinReach() {
        double front = SurfaceWash.blastIntensity(1, 0.25, 1);
        double side = SurfaceWash.blastIntensity(1, 0.25, 0);
        double rear = SurfaceWash.blastIntensity(1, 0.25, -1);
        assertTrue(front > side && side > rear && rear > 0);
        assertTrue(side > SurfaceWash.blastIntensity(1, 0.75, 0));
        assertTrue(side > SurfaceWash.blastIntensity(0.5, 0.25, 0));
        assertEquals(0, SurfaceWash.blastIntensity(1, 1, 1));
        assertEquals(0, SurfaceWash.blastIntensity(1, 2, 1));
    }

    /**
     * 测试主线程验证飞沫、泡沫、水雾和尘土在两帧之间出生，横向速度大于沿航迹的后向速度。
     *
     * @throws IOException 粒子定义读取失败
     */
    @Test
    void flybyFillsTheTrackAndFansOutSideways() throws IOException {
        for (String id : new String[]{"wash_spray", "wash_foam", "wash_mist", "wash_dust"}) {
            var emitter = emitter(id);
            emitter.setVariable("mm_flyby", 1);
            emitter.setVariable("mm_wash", 1);
            emitter.setTransform(new Matrix4f().translation(0, 1, 4));
            emitter.updateTransform(new Matrix4f().translation(0, 1, -4));
            emitter.tick(null, 0.05f);
            var particles = emitter.getDoubleBuffer().getRender();
            boolean between = false;
            for (int i = 0; i < particles.getCount(); i++) {
                between |= Math.abs(particles.getPosZ(i)) < 2;
                assertTrue(particles.getVelZ(i) > 0, id);
                assertTrue(Math.abs(particles.getVelX(i)) > particles.getVelZ(i), id);
                assertTrue(particles.getPosX(i) * particles.getVelX(i) >= 0, id);
            }
            assertTrue(between, id);
        }
    }

    /**
     * 测试主线程读取实际模板并关闭无世界夹具的碰撞。
     *
     * @param id 内置冲刷粒子定义路径
     * @return 待设置位姿和速率的世界空间发射器
     * @throws IOException 粒子定义读取失败
     */
    private static ParticleEmitterInstance emitter(String id) throws IOException {
        var json = ContentFiles.parse(ContentFiles.PACKS.resolve(
                "Machine-Max_Builtin/machine_max/particles/" + id + ".particle.json"));
        var base = ParticleEffectDeserializer.deserialize(ResourceLocation.parse("machine_max:" + id), json);
        assertFalse(base.getEmitterPreset().hasLocalPosition());
        var emitter = new ParticleEmitterInstance(base, null);
        emitter.setCollisionEnabled(false);
        return emitter;
    }

    /**
     * 测试主线程用实际粒子模板检查射空停生、世界空间运动和停机排空。无世界夹具关闭碰撞。
     *
     * @throws IOException 粒子定义读取失败
     */
    @Test
    void particlesStayInWorldAndDrainAfterShutdown() throws IOException {
        for (String id : new String[]{"wash_dust", "wash_spray", "wash_foam", "wash_mist"}) {
            var emitter = emitter(id);
            emitter.setTransform(new Matrix4f().translation(10, 1, 0));
            emitter.setVariable("mm_flyby", 0);
            emitter.setVariable("mm_wash", 0);
            emitter.tick(null, 0.05f);
            assertEquals(0, emitter.getDoubleBuffer().getActiveCount());
            emitter.setVariable("mm_wash", 1);
            for (int i = 0; i < 20 && emitter.getDoubleBuffer().getActiveCount() == 0; i++) emitter.tick(null, 0.05f);
            int born = emitter.getDoubleBuffer().getActiveCount();
            assertTrue(born > 0, id);
            var particles = emitter.getDoubleBuffer().getRender();
            for (int i = 0; i < born; i++) {
                assertTrue(particles.getVelZ(i) > 0);
                assertTrue(particles.getVelY(i) > 0);
            }
            emitter.setVariable("mm_wash", 0);
            emitter.setTransform(new Matrix4f().translation(-10, 1, 0));
            emitter.tick(null, 0.05f);
            assertEquals(born, emitter.getDoubleBuffer().getActiveCount());
            assertTrue(emitter.getDoubleBuffer().getRender().getPosX(0) > 0);
            emitter.stopEmitting();
            assertFalse(emitter.isExpired());
            for (int i = 0; i < 200 && !emitter.isExpired(); i++) emitter.tick(null, 0.05f);
            assertTrue(emitter.isExpired(), id);
        }
    }
}
