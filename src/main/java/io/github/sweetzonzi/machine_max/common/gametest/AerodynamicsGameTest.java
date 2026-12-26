package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;

/** 用同车的两个箱体验证 Bullet 射线遮挡与实际施力。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class AerodynamicsGameTest {
    /**
     * 主线程装配两个货箱，物理线程在同一积分步内测量无遮挡、近遮挡和远遮挡时的阻力。
     * 同一位置的遮挡比例应与速度无关，范围外的箱体在高速下也不应影响阻力。
     *
     * @param helper 服务端测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmAerodynamics")
    public static void occlusionRangeIsIndependentOfSpeed(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:container_16x16x8"));
        var cargo = PartFactory.createRegular(type, "default", level);
        var shield = PartFactory.createRegular(type, "default", level);
        var vehicle = new VehicleCore(level, cargo);
        vehicle.addPart(shield);
        var sample = cargo.rootSubPart;
        var blocker = shield.rootSubPart;
        float k = MMServerConfig.simulationScale().compression();
        var done = new CompletableFuture<Void>();
        sample.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            try {
                float range = sample.attr.hydrodynamics.get("").effectiveRange();
                float halfWidth = blocker.collisionShape.boundingBox(Vector3f.ZERO, Quaternion.IDENTITY, null).getXExtent();
                sample.body.setPhysicsLocation(new Vector3f(0, 280, 0));
                sample.attachToWorld();
                float slow = drag(sample, 0.25f);
                float fast = drag(sample, 8f);
                if (!(fast > slow && slow > 0)) throw new AssertionError("无遮挡阻力应随速度增大");
                // 两次 F/v 相减消去黏性项。两个采样点均低于跨音速区间，无遮挡且无角速度。
                var point = sample.attr.hydrodynamics.get("");
                double expected = 0.5 * 1.29 * k * k * sample.projectedArea.x
                        * point.leftward().get(1) * point.scale();
                double measured = (fast / 8.0 - slow / 0.25) / (8.0 - 0.25);
                if (Math.abs(measured - expected) > 1e-4 * expected) {
                    throw new AssertionError("空气阻力二次项与交战尺度不符，期望 " + expected + "，实际 " + measured);
                }

                // 让迎风面落在射程内，低速与高速分别用各自无遮挡时的阻力作基准。
                blocker.body.setPhysicsLocation(new Vector3f(-halfWidth - range * 0.75f, 280, 0));
                blocker.attachToWorld();
                float slowRatio = drag(sample, 0.25f) / slow;
                float fastRatio = drag(sample, 8f) / fast;
                if (!(slowRatio > 0 && slowRatio < 1 && Math.abs(slowRatio - fastRatio) < 1e-5f)) {
                    throw new AssertionError("同一遮挡位置的阻力保留比例应一致，低速 " + slowRatio + "，高速 " + fastRatio);
                }

                blocker.detachFromWorld();
                blocker.body.setPhysicsLocation(new Vector3f(-halfWidth - range * 2f, 280, 0));
                blocker.attachToWorld();
                if (drag(sample, 8f) != fast) throw new AssertionError("超出射程的遮挡件不应削弱高速阻力");
            } catch (Throwable error) {
                done.completeExceptionally(error);
            } finally {
                if (blocker.body.isInWorld()) blocker.detachFromWorld();
                if (sample.body.isInWorld()) sample.detachFromWorld();
            }
            done.complete(null);
            return null;
        });
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待气动遮挡采样"))
                .thenExecute(() -> {
                    try {
                        done.join();
                    } finally {
                        vehicle.onRemoveFromLevel(false);
                    }
                }).thenSucceed();
    }

    /**
     * 物理线程清除上次采样的力，沿世界 X 正向设置线速度并测量本步阻力。
     *
     * @param sample 被测子零件
     * @param speed 质心速度，单位为 m/s，取正值
     * @return 与运动方向相反的力分量，单位为 N
     */
    private static float drag(SubPart sample, float speed) {
        sample.body.clearForces();
        sample.body.setLinearVelocity(new Vector3f(speed, 0, 0));
        sample.prePhysicsTick();
        return -sample.body.totalAppliedForce(null).x;
    }
}
