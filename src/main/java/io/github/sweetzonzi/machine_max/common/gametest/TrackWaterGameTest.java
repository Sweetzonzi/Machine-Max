package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.FluidCollisionUtil;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy.VehicleWaterContact;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;

/** 用真实履带约束和 Spark 水柱，在一次物理 PRE 内隔离测量各轮的力与力矩。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TrackWaterGameTest {
    private static final double LENGTH = 0.75;

    /**
     * 主线程用同步位姿驱动表现采样。两侧反转分别甩向两端，水柱加深时只允许气泡。
     * @param helper 服务端测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmTrackWater")
    public static void paddleAtActualWaterline(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 1, 2));
        var data = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("mtlb:mtlb"));
        var vehicle = new VehicleCore(level, data.instantiate(level), PartRestoreMode.FULL_STATE);
        var contact = new VehicleWaterContact();
        try {
            var left = vehicle.trackLinks.getFirst();
            var right = vehicle.trackLinks.getLast();
            for (var link : vehicle.trackLinks) {
                var wheels = link.members();
                for (int i = 0; i < wheels.size(); i++) {
                    var wheel = wheels.get(i);
                    // 测试结构可能远离原点，整格轮位在同步浮点坐标下也能区分两端。
                    wheel.setPosition(new Vector3f(pos.getX(), pos.getY() + 0.25f + wheel.getMaxWheelRadius(),
                            pos.getZ() - 1 + Math.round(2f * i / (wheels.size() - 1))));
                    wheel.setRotation(new Quaternion());
                    wheel.setLinearVelocity(Vector3f.ZERO);
                    wheel.setAngularVelocity(Vector3f.ZERO);
                }
                var drive = link.sprocket();
                drive.setAngularVelocity(new Vector3f((link == left ? 2f : -2f) / drive.getMaxWheelRadius(), 0, 0));
            }
            for (int z = 1; z <= 3; z++) helper.setBlock(2, 1, z, Blocks.AIR);
            helper.assertTrue(contact.track(left) == null, "离水时应停止拨水");
            for (int z = 1; z <= 3; z++) helper.setBlock(2, 1, z, Blocks.WATER);
            var a = contact.track(left);
            var b = contact.track(right);
            helper.assertTrue(a != null && b != null && !a.submerged() && !b.submerged(), "浅水应产生水面效果");
            double surface = pos.getY() + level.getFluidState(pos).getHeight(level, pos);
            helper.assertTrue(Math.abs(a.position().y - surface) < 1e-5, "飞沫应起于实际液面");
            helper.assertTrue(a.direction().z < 0 && b.direction().z > 0 && a.position().z < b.position().z,
                    "反转应同时改变水花方向和出水端");
            left.sprocket().setLinearVelocity(new Vector3f(0, 0, 2));
            helper.assertTrue(contact.track(left) == null, "下轮缘相对水静止时不甩水");
            for (int z = 1; z <= 3; z++) {
                helper.setBlock(2, 2, z, Blocks.WATER);
                helper.setBlock(2, 3, z, Blocks.WATER);
            }
            var deep = contact.track(right);
            helper.assertTrue(deep != null && deep.submerged(), "深水不得在轮边产生水面飞沫");
        } finally {
            vehicle.onRemoveFromLevel(false);
        }
        helper.succeed();
    }

    /**
     * 取模板的轮、齿轮约束和型号参数，将轮心压缩排列在同一格水柱内。
     * 测量期间不积分，避免地面接触、发动机与悬挂干扰。
     * @param helper 服务端测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmTrackWater", timeoutTicks = 240)
    public static void trackWaterForceAndReaction(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        helper.setBlock(2, 1, 2, Blocks.STONE);
        for (int y = 2; y <= 3; y++) {
            helper.setBlock(1, y, 2, Blocks.STONE);
            helper.setBlock(3, y, 2, Blocks.STONE);
            helper.setBlock(2, y, 1, Blocks.STONE);
            helper.setBlock(2, y, 3, Blocks.STONE);
            helper.setBlock(2, y, 2, Blocks.WATER);
        }
        var data = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("mtlb:mtlb"));
        var vehicle = new VehicleCore(level, data.instantiate(level), PartRestoreMode.FULL_STATE);
        var track = vehicle.getTrackLinks().getFirst();
        var broken = vehicle.getTrackLinks().getLast();
        var config = track.attr().waterPropulsion().orElseThrow();
        broken.damage(0, 1e6f);
        broken.serverTick();
        helper.assertTrue(track.isBuilt() && !track.isBroken() && broken.isBroken(), "需要完整带与断带各一条");
        boolean clockwise = track.toData().clockwise();
        SparkLevel.scheduleChunkLoad(level, new ChunkPos(pos), pos.getY(), pos.getY() + 1, 0, 240);
        var physics = track.sprocket().getPhysicsLevel();
        var result = new CompletableFuture<Void>();
        helper.startSequence().thenWaitUntil(() -> {
            var section = physics.getTerrainManager().getSectionByCoords(pos.getX() >> 4, pos.getZ() >> 4, (pos.getY() + 1) >> 4);
            helper.assertTrue(section != null && section.getFluidIndex() != null
                    && section.getFluidIndex().hasColumn((pos.getX() & 15) + ((pos.getZ() & 15) << 4)), "等待水柱快照");
        }).thenExecute(() -> physics.submitImmediateTask(PPhase.PRE, () -> {
            try {
                var sample = physics.sampleFluid(pos.getX() + 0.5, pos.getY() + 1.5, pos.getZ() + 0.5);
                if (sample == null) throw new AssertionError("上层水体未就绪");
                double surface = sample.getSurfaceY();
                double density = FluidCollisionUtil.INSTANCE.getFluidPhysicsData(sample.getFluidId()).getDensity();
                double force = 0.5 * density * LENGTH * config.effectiveAreaPerMeter() * 4;
                for (var part : vehicle.getPartMap().values()) part.attachToWorld();
                place(track, pos, surface, clockwise);
                track.attachToWorld();
                check(track, 0, 2, force, -force, "下行程推进与反扭矩");
                check(track, 0, -2, -force, force, "反转");
                check(track, 2, 2, 0, 0, "轮缘与水相对静止");
                check(track, 2, 0, -force, force, "锁止滑行");
                place(track, pos, surface - 0.8, clockwise);
                double back = force * config.returnRatio();
                check(track, 0, 2, force - back, -force - back, "回程抵消推力并增加轴负载");
                place(track, pos, surface + 1.0, clockwise);
                check(track, 0, 2, 0, 0, "离水");
                // 非均匀轮序的相邻跨长各取一半。只让一个中间轮的下轮缘浸没半个板厚。
                int count = track.members().size() - 1;
                int index = count / 2;
                var single = track.members().get(index);
                var center = new Vec3d();
                single.body.getPhysicsLocationDp(center);
                center.y = surface + single.getMaxWheelRadius() - track.attr().thicknessMeters() * 0.5;
                single.body.setPhysicsLocationDp(center);
                double partial = force * index / (count * count);
                check(track, 0, 2, partial, -partial, "单个轮缘部分浸水，干轮不分摊");
                place(track, pos, surface, clockwise);
                track.detachFromWorld();
                check(track, 0, 2, 0, 0, "摘除约束");
                track.attachToWorld();
                check(track, 0, 2, force, -force, "约束重挂");
                place(broken, pos, surface, clockwise);
                broken.attachToWorld();
                check(broken, 0, 2, 0, 0, "断带");
            } catch (Throwable ex) {
                result.completeExceptionally(ex);
            } finally {
                vehicle.detachFromWorld();
            }
            result.complete(null);
            return null;
        })).thenWaitUntil(() -> helper.assertTrue(result.isDone(), "等待轮缘受力测量"))
                .thenExecute(() -> {
                    try {
                        result.join();
                    } finally {
                        vehicle.onRemoveFromLevel(false);
                    }
                }).thenSucceed();
    }

    /**
     * 物理线程沿 Z 轴非均匀排布，确保拨水总面积由长度决定。
     * @param link 待测履带
     * @param pos 水柱下层方块
     * @param y 轮心世界高度
     * @param clockwise 铺设绕向
     */
    private static void place(TrackLink link, BlockPos pos, double y, boolean clockwise) {
        var wheels = link.members();
        for (int i = 0; i < wheels.size(); i++) {
            double t = i / (double) (wheels.size() - 1);
            double z = pos.getZ() + 0.5 + (clockwise ? LENGTH : -LENGTH) * (t * t - 0.5);
            var body = wheels.get(i).body;
            body.setPhysicsLocationDp(new Vec3d(pos.getX() + 0.5, y, z));
            body.setPhysicsRotation(new Quaternion().fromAngles((float) (t * Math.PI), 0, 0));
        }
    }

    /**
     * 物理线程检查合力和各轮轴向力矩折算出的总切向负载。
     * @param link 待测履带
     * @param speed 轮心沿 Z 的速度，m/s
     * @param belt 履带带速，m/s
     * @param expected 期望 Z 向合力，N
     * @param load 期望轴负载，N
     * @param stage 测量工况
     */
    private static void check(TrackLink link, float speed, float belt, double expected, double load, String stage) {
        for (var wheel : link.members()) {
            var body = wheel.body;
            body.activate();
            body.clearForces();
            body.setLinearVelocity(new Vector3f(0, 0, speed));
            body.setAngularVelocity(new Vector3f(belt / wheel.getMaxWheelRadius(), 0, 0));
        }
        link.applyWaterForces();
        double thrust = 0, reaction = 0;
        for (var wheel : link.members()) {
            thrust += wheel.body.totalAppliedForce(null).z;
            reaction += wheel.body.totalAppliedTorque(null).x / wheel.getMaxWheelRadius();
        }
        if (!(Math.abs(thrust - expected) < 0.01 && Math.abs(reaction - load) < 0.01)) {
            throw new AssertionError(stage + " 推力/负载实测 " + thrust + "/" + reaction + "，期望 " + expected + "/" + load);
        }
    }
}
