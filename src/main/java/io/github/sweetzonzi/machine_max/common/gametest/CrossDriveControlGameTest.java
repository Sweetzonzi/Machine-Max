package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainFrame;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.subsystem.CrossDriveSubsystem.Input.*;

/** 整车试验仅操纵驾驶输入。行驶与转向支路由随包接线和正式控制器管理。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CrossDriveControlGameTest {
    private enum Run {
        SLOW(2, 5, 100), MEDIUM(5, 9, 100), FAST(9, 9, 100), SPRINT(15, 16, 100),
        ACCEL(0, 2, 55, 8), REVERSE(-2.25, 6, 100), LEFT(0, 1, 100), RIGHT(0, 1, -100),
        COAST_SLOW(SLOW, 100, 6), COAST_MEDIUM(MEDIUM, 100, 3), COAST_FAST(FAST, -100, 3),
        COAST_SPRINT(SPRINT, 100, 3), COAST_REVERSE(REVERSE, 100, 6);

        final double target;
        final int entry, steer, turnSeconds;
        final Run reference;

        Run(double target, int entry, int steer) {
            this(target, entry, steer, 5);
        }

        Run(double target, int entry, int steer, int turnSeconds) {
            this.target = target;
            this.entry = entry;
            this.steer = steer;
            this.reference = null;
            this.turnSeconds = turnSeconds;
        }

        Run(Run reference, int steer, int turnSeconds) {
            this.target = reference.target;
            this.entry = reference.entry;
            this.steer = steer;
            this.reference = reference;
            this.turnSeconds = turnSeconds;
        }
    }

    /**
     * 主线程在互相隔离的平路上验证左右原地、行进变向与双流自动选挡。
     * @param helper 测试场景与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmCrossControl", timeoutTicks = 850)
    public static void singleEngineSteering(GameTestHelper helper) {
        runTrials(helper, "m1a2_sep");
    }

    /**
     * 主线程在独立批次用 2S38 的正式部件复跑相同驾驶输入。
     * @param helper 测试场景与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmCrossControl2S38", timeoutTicks = 850)
    public static void steering2S38(GameTestHelper helper) {
        runTrials(helper, "2s38");
    }

    /**
     * 主线程以 MT-LB 正式底盘验证双流转向、滑行与原地转向。
     * @param helper 测试场景与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmCrossControlMTLB", timeoutTicks = 850)
    public static void steeringMTLB(GameTestHelper helper) {
        runTrials(helper, "mtlb");
    }

    /**
     * 主线程以 T-90A 正式整车验证双流转向、滑行与原地转向。
     * @param helper 测试场景与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmCrossControlT90A", timeoutTicks = 850)
    public static void steeringT90A(GameTestHelper helper) {
        runTrials(helper, "t90a");
    }

    /**
     * 主线程为同一车型铺设平路，按驾驶场景分别采样并清理试车台。
     * @param helper 测试场景与断言入口
     * @param model 随包车型的命名空间与模板名
     */
    private static void runTrials(GameTestHelper helper, String model) {
        var level = helper.getLevel();
        boolean isolated = level.getServer() instanceof GameTestServer;
        BlockPos base = isolated ? new BlockPos(-640, 180, 704) : helper.absolutePos(new BlockPos(0, 22, 0));
        var data = Objects.requireNonNull(MMDynamicRes.TEMPLATES.get(ResourceLocation.fromNamespaceAndPath(model, model)));
        var placement = new VehiclePlacementService(level, data);
        var lanes = new ArrayList<Trial>();
        var vehicles = new ArrayList<VehicleCore>();
        var forced = new HashSet<ChunkPos>();
        var laid = new ArrayList<BlockPos>();
        Runnable cleanup = () -> {
            for (var t : lanes) t.done = true;
            for (var vehicle : vehicles) {
                if (ObjectManager.isVehicleRegistered(vehicle)) ObjectManager.removeVehicle(vehicle, false);
            }
            for (var p : laid) if (level.getBlockState(p).is(Blocks.STONE)) level.removeBlock(p, false);
            laid.clear();
            for (var p : forced) level.setChunkForced(p.x, p.z, false);
            forced.clear();
        };
        helper.runAtTickTime(840, cleanup);
        try {
            for (var run : Run.values()) {
                Run road = run.reference == null ? run : run.reference;
                int length = switch (road) {
                    case LEFT, RIGHT, REVERSE -> 10;
                    case SLOW -> 35;
                    case ACCEL, MEDIUM -> 95;
                    case FAST -> 145;
                    case SPRINT -> 320;
                    default -> throw new AssertionError(road);
                };
                int width = switch (road) {
                    case LEFT, RIGHT -> 10;
                    case SLOW, REVERSE -> 22;
                    case SPRINT, ACCEL -> 70;
                    default -> 50;
                };
                int behind = road == Run.REVERSE || road == Run.ACCEL ? 40 : 12;
                int offset = run.steer < 0 ? width - 12 : 0;
                var origin = base.offset(86 * run.ordinal() - offset, 0, 0);
                for (int x = -width + offset; x <= 12 + offset; x++) for (int z = -length; z <= behind; z++) {
                    var p = origin.offset(x, 0, z);
                    if (isolated && (x == -width + offset || (p.getX() & 15) == 0) && (z == -length || (p.getZ() & 15) == 0)) {
                        var chunk = new ChunkPos(p);
                        if (level.setChunkForced(chunk.x, chunk.z, true)) forced.add(chunk);
                    }
                    if (isolated && level.getBlockState(p).is(Blocks.STONE)) continue;
                    helper.assertTrue(level.isEmptyBlock(p) && level.isEmptyBlock(p.above()), "跑道占用 " + p);
                    level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
                    laid.add(p);
                }
                // 对齐车体参考根，模板保存时的世界朝向不参与跑道布置。
                var vehicle = placement.instantiateAndAdd(PartRestoreMode.FULL_STATE,
                        Vec3.atCenterOf(origin).add(0, .75, 0), Quaternion.IDENTITY, true);
                helper.assertTrue(vehicle != null, "试车登记失败 " + run);
                vehicles.add(vehicle);
                lanes.add(new Trial(vehicle, model, run, origin));
            }
            for (var trial : lanes) trial.start();
        } catch (RuntimeException | Error failure) {
            cleanup.run();
            throw failure;
        }
        helper.startSequence().thenWaitUntil(() -> {
            for (var t : lanes) helper.assertTrue(t.done, "等待双流车控 " + t.run + " " + t.time);
        }).thenExecute(() -> {
            try {
                for (var t : lanes) t.report();
                for (var t : lanes) t.verify(helper);
            } finally {
                cleanup.run();
            }
        }).thenSucceed();
    }

    private static final class Trial {
        final String model;
        final Run run;
        final VehicleCore vehicle;
        final BlockPos origin;
        final TrackControllerSubsystem controller;
        final EngineSubsystem engine;
        final GearboxSubsystem main, steer;
        final CrossDriveSubsystem cross;
        final StringBuilder csv = new StringBuilder(
                "step,t,x,z,h,v,yaw,gas,steer,parking,rpm,opening,main,aux,md,ms,cd,cs,D,S,HD,HS,JD,JS,Jmain,Jsteer,omegaL,omegaR\n");
        volatile boolean done;
        Throwable failure;
        double time, yaw, after, forward, lateral, worldForward, nextInput, startX, startZ;
        boolean parked;
        double coastEntry, coastRise, firstYaw, releasedOpening;
        boolean assisted;
        int driven, turning, held, shifts, reverseGears, gaps;
        long last = -1;
        boolean switching;
        final boolean pivot;

        /**
         * 主线程从已登记的整车取得驾驶和采样对象。
         * @param vehicle 按跑道朝向放置的载具
         * @param model 随包车型的命名空间
         * @param run 驾驶场景
         * @param origin 跑道起点的路面方块坐标
         */
        Trial(VehicleCore vehicle, String model, Run run, BlockPos origin) {
            this.model = model;
            this.origin = origin;
            this.run = run;
            pivot = run == Run.LEFT || run == Run.RIGHT;
            this.vehicle = vehicle;
            controller = vehicle.getSubsystemController().getAllSubsystems().stream()
                    .filter(TrackControllerSubsystem.class::isInstance).map(TrackControllerSubsystem.class::cast)
                    .findFirst().orElseThrow();
            var hull = controller.getSubPart();
            main = (GearboxSubsystem) hull.findOwnSubsystem("subsystem.machine_max.gearbox");
            steer = (GearboxSubsystem) hull.findOwnSubsystem("subsystem." + model + ".steering_box");
            engine = (EngineSubsystem) hull.findOwnSubsystem("subsystem.machine_max.engine");
            cross = (CrossDriveSubsystem) hull.findOwnSubsystem("subsystem." + model + ".cross_drive");
        }

        /** 主线程在试车入世后建立驾驶信号。 */
        void start() {
            input();
            schedule();
        }

        /** 试验线程用纵向踏板近似维持目标车速，弯中加速组持续满油门。 */
        void input() {
            int gas = run == Run.ACCEL ? 100 : 0;
            if (run.target != 0) {
                double error = Math.abs(run.target) - controller.speed * Math.signum(run.target);
                gas = (int) Math.copySign(Math.clamp(13 + 95 * error, 0, 100), run.target);
            }
            // 滑行组松开踏板 0.4 s 后单按转向。低速与倒车延长到 6 s，覆盖过渡到原地转向的阶段。
            boolean coast = run.reference != null;
            if (coast && time + 1e-6 >= run.entry - .4) gas = 0;
            int turn = time + 1e-6 >= run.entry && time + 1e-6 < run.entry + run.turnSeconds
                    ? run.steer : 0;
            controller.getSignalChannel(controller.getAcceptedChannels().getFirst(), SignalPins.MOVE).put(controller,
                    new MoveInputSignal(new byte[]{0, 0, (byte) gas, 0, (byte) turn, 0}, new byte[6]), 100);
        }

        /** 物理线程每个已求解子步采样一次，结束时向主线程发布结果。 */
        void schedule() {
            var physics = controller.getPhysicsLevel();
            physics.submitImmediateTask(PPhase.PRE, () -> {
                if (!done) physics.submitImmediateTask(PPhase.POST, () -> {
                    if (done) return null;
                    try {
                        var world = ObjectManager.powertrain(vehicle.level);
                        var f = world == null ? null : world.lastSolved(vehicle.getSubsystemController());
                        if (f != null && f.valid(engine) && controller.hasDriveInput() && !vehicle.isWaitingForTerrain())
                            observe(f);
                        else if (time > 0) gaps++;
                        int duration = run.turnSeconds + (pivot || run.reference != null ? 2 : 0);
                        if (time >= run.entry + duration - 1e-6) done = true;
                        else schedule();
                    } catch (Throwable e) {
                        failure = e;
                        done = true;
                    }
                    return null;
                });
                return null;
            });
        }

        /**
         * 物理线程记录水平轨迹、横摆、挡位与两支路冲量。
         * @param f 同一子步的动力图读回
         */
        void observe(PowertrainFrame f) {
            if (last >= 0 && last + 1 != f.worldStep()) gaps++;
            last = f.worldStep();
            var body = controller.getSubPart().body;
            var pos = body.getPhysicsLocationDp(null);
            if (pos.y < origin.getY() + 1) throw new AssertionError(run + " 车体落到跑道以下 " + pos);
            // 放置锚点是包围盒底心，位移以车体自身的起始位置为准。
            if (time == 0) {
                startX = pos.x;
                startZ = pos.z;
            }
            double x = pos.x - startX, z = startZ - pos.z;
            double rate = body.getAngularVelocity(null).y;
            double d = f.boxInputOmega(cross, DRIVE), s = f.boxInputOmega(cross, STEERING);
            double hd = f.holdCapacity(cross, DRIVE), hs = f.holdCapacity(cross, STEERING);
            double jm = f.inputImpulse(main), js = f.inputImpulse(steer);
            boolean moving = main.isClutched(), turningDrive = steer.isClutched();
            if (main.isShifting() && steer.isShifting())
                throw new AssertionError("两支路同时换挡 " + run);
            if (moving && hd > 0 || turningDrive && hs > 0)
                throw new AssertionError("同轴同时驱动和保持 " + run);
            if (moving && Math.abs(jm) > .001) {
                driven++;
                if (main.gearRatios[main.getCurrentGear()] < 0) reverseGears |= 1 << main.getCurrentGear();
            }
            if (pivot && time >= run.entry + 5) {
                parked = !turningDrive && hs > 0 && controller.actualHandBrake > .5 && Math.abs(rate) < .1;
            } else if (time >= run.entry) {
                if (main.isShifting() && !switching && turningDrive) shifts++;
                if (turningDrive && Math.abs(js) > .001) turning++;
                if (hd > 0 && !moving && Math.abs(d) < .01) held++;
                yaw += rate * f.stepSeconds();
                after += f.stepSeconds();
            }
            if (run.reference != null && time + 1e-6 >= run.entry) {
                double elapsed = time + 1e-6 - run.entry;
                if (elapsed < f.stepSeconds()) coastEntry = Math.abs(controller.speed);
                if (elapsed < 1) {
                    firstYaw += rate * f.stepSeconds();
                    assisted |= Math.abs(controller.actualThrottle) < .01 && f.sourceOpening(engine) > .01 && turningDrive;
                }
                if (elapsed < run.turnSeconds) {
                    coastRise = Math.max(coastRise, Math.abs(controller.speed) - coastEntry);
                    if (controller.actualHandBrake > .01) throw new AssertionError(run + " 滑行转向触发驻车");
                    if (rate * Math.signum(run.target * run.steer) < -.08)
                        throw new AssertionError(run + " 持续转向时横摆反向 " + rate);
                } else releasedOpening = Math.max(releasedOpening, f.sourceOpening(engine));
            }
            switching = main.isShifting();
            // 弯中车头旋转，前进方向按车体纵向速度积分。原地漂移用世界坐标测量。
            forward += controller.speed * f.stepSeconds();
            worldForward = z;
            lateral = x;
            double u = d / cross.attr.staticAttribute.driveRatio, v = s / cross.attr.staticAttribute.steeringRatio;
            csv.append(last).append(',').append(time).append(',').append(x).append(',').append(z)
                    .append(',').append(pos.y - origin.getY() - 1).append(',').append(controller.speed).append(',').append(rate)
                    .append(',').append(controller.actualThrottle).append(',').append(controller.getCrossSteering())
                    .append(',').append(controller.actualHandBrake).append(',').append(f.sourceOmega(engine) * 30 / Math.PI)
                    .append(',').append(f.sourceOpening(engine)).append(',').append(main.gearNames.get(main.getCurrentGear()))
                    .append(',').append(steer.gearNames.get(steer.getCurrentGear())).append(',').append(main.isShifting() ? 1 : 0)
                    .append(',').append(steer.isShifting() ? 1 : 0).append(',').append(moving ? 1 : 0)
                    .append(',').append(turningDrive ? 1 : 0).append(',').append(d).append(',').append(s)
                    .append(',').append(hd).append(',').append(hs).append(',').append(f.inputImpulse(cross, DRIVE))
                    .append(',').append(f.inputImpulse(cross, STEERING)).append(',').append(jm).append(',').append(js)
                    .append(',').append(u - v).append(',').append(u + v).append('\n');
            time += f.stepSeconds();
            if (time + 1e-6 >= nextInput) {
                input();
                nextInput += .1;
            }
        }

        /** 主线程保存轨迹与挡位时序。 */
        void report() {
            MachineMax.LOGGER.info("CrossControl {} {} t={} turn={} drive={} held={} shifts={} reverse={} gaps={} yaw={} x={} z={} error={}",
                    model, run, time, turning, driven, held, shifts, reverseGears, gaps, yaw, lateral, worldForward, failure);
            try {
                String folder = model.equals("m1a2_sep") ? "m1-control" : model + "-control";
                Files.writeString(Files.createDirectories(Path.of("logs", folder)).resolve(run + ".csv"), csv);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /**
         * 主线程验证行进方向、转向符号、原地保持和弯中换挡。
         * @param helper 场景断言入口
         */
        void verify(GameTestHelper helper) {
            if (failure != null) throw new IllegalStateException(run.name(), failure);
            helper.assertTrue(gaps == 0 && turning > 0 && after > 4, run + " 转向支路或动力帧缺失");
            helper.assertTrue(yaw * (run.target < 0 ? -1 : 1) * Math.signum(run.steer) > .1,
                    run + " 横摆方向或幅度异常 " + yaw);
            if (pivot) {
                helper.assertTrue(held > 0 && Math.hypot(lateral, worldForward) < 1, "原地保持失效 " + run);
                helper.assertTrue(parked, "松开转向后未恢复直行保持与自动驻车 " + run);
            } else helper.assertTrue(driven > 0 && forward * (run.target < 0 ? -1 : 1) > 1, "主支路方向异常 " + run);
            if (run.reference != null) {
                helper.assertTrue(assisted && firstYaw * Math.signum(run.target * run.steer) > .08,
                        run + " 松油转向首秒响应不足 " + firstYaw);
                helper.assertTrue(coastRise < .3, run + " 松油转向意外加速 " + coastRise);
                helper.assertTrue(releasedOpening == 0, run + " 松舵后油门残留 " + releasedOpening);
            }
            if (run == Run.ACCEL) helper.assertTrue(shifts > 0, "未出现转向支路接合时的主箱换挡");
            if (run == Run.REVERSE) {
                helper.assertTrue(reverseGears != 0, "倒挡没有向履带传力");
                if (model.equals("m1a2_sep")) helper.assertTrue(Integer.bitCount(reverseGears) > 1, "倒挡未升挡");
            }
        }
    }
}
