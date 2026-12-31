package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainFrame;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.TrackControlSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CrossDriveSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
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

/** M1A2 模板双流试验。主线程布置道路，物理线程固定挡位并测量每个已解子步。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CrossDriveTerrainGameTest {
    private enum Lane { FLAT, STEP, LEDGE, FREE, DROP, CLEAR, TURN, REFERENCE, PARTIAL, CONTROL }
    private static final ResourceLocation TEMPLATE = ResourceLocation.parse("m1a2_sep:m1a2_sep");
    private static final ResourceLocation CROSS = ResourceLocation.parse("machine_max:gametest_m1_cross");
    private static final double SECONDS = 9;
    private static final int EDGE = 8;
    private static final boolean SWEEP = "1".equals(System.getenv("MM_REV_SWEEP"));

    /**
     * 主线程在独立跑道上对照平路、台阶、单侧落差与整车落地。
     * @param helper 服务端测试场景与断言环境
     */
    @GameTest(template = "part_foundation", batch = "mmCrossTerrain", timeoutTicks = 580)
    public static void abramsCrossDrive(GameTestHelper helper) {
        var level = helper.getLevel();
        boolean dedicated = level.getServer() instanceof GameTestServer;
        BlockPos base = dedicated ? new BlockPos(320, 180, 560) : helper.absolutePos(new BlockPos(1, 18, 1));
        var forced = new HashSet<ChunkPos>();
        var laid = new ArrayList<BlockPos>();
        var fleet = new ArrayList<Trial>();
        Runnable cleanup = () -> {
            for (Trial t : fleet) {
                t.stopped = true;
                if (ObjectManager.isVehicleRegistered(t.vehicle)) ObjectManager.removeVehicle(t.vehicle, false);
            }
            for (var p : laid) if (level.getBlockState(p).is(Blocks.STONE)) level.removeBlock(p, false);
            laid.clear();
            for (var c : forced) level.setChunkForced(c.x, c.z, false);
            forced.clear();
        };
        helper.runAtTickTime(570, cleanup);
        var model = CrossDriveSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"drive_ratio":1,"steering_ratio":2,"steering_hold_torque":50000}
                """)).getOrThrow();
        var previous = MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(CROSS, model);
        try {
            for (var mode : RevLimitSweep.values()) for (Lane lane : Lane.values()) {
                if (mode != RevLimitSweep.K25 && (!SWEEP || !dedicated
                        || lane != Lane.REFERENCE && lane != Lane.STEP && lane != Lane.DROP)) continue;
                var at = base.offset(fleet.size() * 18, 0, 0);
                if (dedicated) {
                    for (int x = (at.getX() - 7) >> 4; x <= (at.getX() + 7) >> 4; x++)
                        for (int z = (at.getZ() - 54) >> 4; z <= (at.getZ() + 7) >> 4; z++)
                            if (level.setChunkForced(x, z, true)) forced.add(new ChunkPos(x, z));
                }
                for (int x = -7; x <= 7; x++) for (int d = -7; d <= 54; d++) {
                    boolean step = lane == Lane.STEP || lane == Lane.CLEAR || lane == Lane.TURN;
                    int rise = d >= EDGE && step ? 1 : 0;
                    if ((lane == Lane.LEDGE || lane == Lane.FREE) && x < 0 && d >= EDGE && d < EDGE + 12) rise = -1;
                    var p = at.offset(x, rise, -d);
                    helper.assertTrue(level.isEmptyBlock(p.above()), "路面上方被占用 " + p);
                    if (dedicated && level.getBlockState(p).is(Blocks.STONE)) continue;
                    helper.assertTrue(level.isEmptyBlock(p), "试验路面被占用 " + p);
                    level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
                    laid.add(p);
                }
                var t = new Trial(helper, at, lane, mode);
                fleet.add(t);
                helper.assertTrue(ObjectManager.addVehicle(t.vehicle), "整车登记失败 " + lane);
            }
        } catch (RuntimeException | Error e) {
            cleanup.run();
            throw e;
        } finally {
            if (previous == null) MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.remove(CROSS);
            else MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(CROSS, previous);
        }
        for (var t : fleet) t.schedule();
        helper.startSequence().thenWaitUntil(() -> {
            for (var t : fleet) helper.assertTrue(t.stopped, "等待双流地形试验 " + t.lane + " " + t.time);
        }).thenExecute(() -> {
            try {
                for (var t : fleet) t.report();
                for (var t : fleet) t.verify(helper);
            } finally {
                cleanup.run();
            }
        }).thenSucceed();
    }

    private static final class Trial {
        final Lane lane;
        final RevLimitSweep mode;
        String bench;
        final BlockPos origin;
        final VehicleCore vehicle;
        final EngineSubsystem engine;
        final GearboxSubsystem main, steer;
        final CrossDriveSubsystem cross;
        final TrackDriverSubsystem left, right;
        final SubPart hull;
        final List<SubPart> parts = new ArrayList<>();
        final Map<Long, Integer> surfaces = new HashMap<>();
        final double[] contacts = new double[3];
        final StringBuilder csv = new StringBuilder("""
                step,t,dt,travel,x,h,v,yaw,NL,NR,Nbody,omega0,omega,throttle,netNm,Jclutch,Jmain,Jsteer,D,S,JD,JS,Jhold,L,R,JL,JR,extJ,extWork,energy,rotErr,portErr,steering
                """);
        volatile boolean stopped;
        Throwable error;
        double time, startZ, startH, distance, highest = -1e9, maxMomentum, maxPort, peakHold;
        double extImpulse, extWork;
        long last = -1;
        int kicks, reactions;
        boolean steering, masksReady, eased;
        double previousSteer, previousMain, peakBody, maxHeight = -1e9, minHeight = 1e9;
        int steps, lost, unsupported, single, powered, turning;

        /**
         * 主线程仅替换样车的机内接线。保留模板的履带、碰撞、悬架、发动机型号和主箱。
         * @param helper 测试场景
         * @param origin 车体投放点下方的方块
         * @param lane 路面与输入工况
         * @param mode 本车的红线外衰减试验参数
         */
        Trial(GameTestHelper helper, BlockPos origin, Lane lane, RevLimitSweep mode) {
            this.mode = mode;
            this.origin = origin;
            this.lane = lane;
            var level = helper.getLevel();
            var data = Objects.requireNonNull(MMDynamicRes.TEMPLATES.get(TEMPLATE));
            vehicle = new VehicleCore(level, data.instantiate(level), PartRestoreMode.FULL_STATE);
            vehicle.setPos(Vec3.atCenterOf(origin).add(0, (lane == Lane.DROP ? 2.5 : .75) - data.min.y, 0));
            var owner = vehicle.getSubsystemController();
            var installed = owner.getAllSubsystems();
            var stock = installed.stream().filter(EngineSubsystem.class::isInstance)
                    .map(EngineSubsystem.class::cast).findFirst().orElseThrow();
            hull = stock.getSubPart();
            main = installed.stream().filter(GearboxSubsystem.class::isInstance)
                    .map(GearboxSubsystem.class::cast).findFirst().orElseThrow();
            var diff = installed.stream().filter(TransmissionSubsystem.class::isInstance).findFirst().orElseThrow();
            var driver = installed.stream().filter(TrackControllerSubsystem.class::isInstance).findFirst().orElseThrow();
            left = (TrackDriverSubsystem) hull.findOwnSubsystem("subsystem.machine_max.left_track");
            right = (TrackDriverSubsystem) hull.findOwnSubsystem("subsystem.machine_max.right_track");
            for (var old : List.of(stock, diff, driver)) {
                owner.removeSubsystem(old, false);
                hull.part.unsubscribe(old);
            }
            // 沿用控制器安装槽存放刚性分动器。两只箱的离合及油门由试验脚本直接给定。
            var split = new TransmissionSubsystem(hull, driver.name, new TransmissionSubsystemAttr(
                    ResourceLocation.parse("machine_max:locked_differential"), Map.of(main.name, 1f, "steer", 1f)));
            engine = mode.engine(hull, stock.name, new EngineSubsystemAttr(
                    stock.attr.modelName, split.name, stock.attr.rpmOutputTargets));
            steer = new GearboxSubsystem(hull, "steer", new GearboxSubsystemAttr(
                    main.attr.modelName, diff.name + "#steering", Map.of(), Map.of()));
            cross = new CrossDriveSubsystem(hull, diff.name, new CrossDriveSubsystemAttr(CROSS, left.name, right.name));
            var added = List.<AbstractSubsystem>of(split, engine, steer, cross);
            for (var s : added) hull.installSubsystem(s.name, s);
            owner.addSubsystems(added);
            for (var s : added) s.setTargetFromNames();
            owner.onVehicleStructureChanged();
            for (var part : vehicle.partMap.values()) parts.addAll(part.subParts.values());
            main.setClutched(false);
            main.switchGear(main.minPositiveGear + 5);
            main.setClutched(true);
            steer.setClutched(false);
            steer.switchGear(steer.minPositiveGear);
            for (var drive : List.of(left, right))
                drive.getSignalChannel("car_control", SignalPins.TRACK_CONTROL).put(cross, new TrackControlSignal(0, 0, true));
            engine.getSignalChannel(engine.getAcceptedChannels().getFirst(), SignalPins.THROTTLE).put(cross, 1f);
            cross.getSignalChannel("cross_control", SignalPins.STEERING_HOLD).put(cross, lane != Lane.FREE);
        }

        /** 物理线程每次 PRE 只安排一次对应的 POST 读回，完成后通过 stopped 向主线程发布。 */
        void schedule() {
            var physics = hull.getPhysicsLevel();
            physics.submitImmediateTask(PPhase.PRE, () -> {
                if (stopped) return null;
                try {
                    if (SWEEP && lane == Lane.FLAT && bench == null) bench = RevLimitSweep.bench();
                    extWork = extImpulse = 0;
                    if (lane == Lane.CLEAR && !masksReady) {
                        for (var p : parts) if (p.trackLink == null) p.body.removeCollideWithGroup(CollisionGroups.TERRAIN);
                        masksReady = true;
                    }
                    if (!vehicle.isWaitingForTerrain() && ObjectManager.canInteractWithVehicle(vehicle)) {
                        boolean partial = lane == Lane.PARTIAL || lane == Lane.CONTROL;
                        if (partial && time >= 4 - 1e-6 && !eased) {
                            engine.getSignalChannel(engine.getAcceptedChannels().getFirst(), SignalPins.THROTTLE)
                                    .put(cross, .10f);
                            eased = true;
                        }
                        boolean pulse = lane == Lane.FLAT && (kicks == 0 && time >= 3 - 1e-6 || kicks == 1 && time >= 7 - 1e-6)
                                || lane == Lane.PARTIAL && kicks == 0 && time >= 7 - 1e-6;
                        if (pulse) {
                            var joint = left.connector.joint;
                            var wheel = joint.getBodyB();
                            double before = energy(wheel);
                            extImpulse = 100;
                            wheel.applyTorqueImpulse(joint.getAxis(0, new Vector3f()).multLocal((float) extImpulse));
                            extWork = energy(wheel) - before;
                            kicks++;
                        }
                        boolean turn = lane == Lane.TURN && time >= 1 - 1e-6
                                || (partial || lane == Lane.FLAT || lane == Lane.REFERENCE) && time >= 6 - 1e-6;
                        if (turn && !steering) {
                            cross.getSignalChannel("cross_control", SignalPins.STEERING_HOLD).put(cross, false);
                            steer.setClutched(true);
                            steering = true;
                        }
                    }
                    physics.submitImmediateTask(PPhase.POST, () -> {
                        if (stopped) return null;
                        try {
                            var graph = ObjectManager.powertrain(vehicle.level);
                            var f = graph == null ? null : graph.lastSolved(vehicle.getSubsystemController());
                            if (f != null && !vehicle.isWaitingForTerrain() && f.valid(engine) && f.valid(left) && f.valid(right)) {
                                observe(f);
                            } else if (steps > 0) lost++;
                            if (time >= (lane == Lane.TURN ? 4.5 : SECONDS) - 1e-6) stopped = true;
                            else schedule();
                        } catch (Throwable e) {
                            error = e;
                            stopped = true;
                        }
                        return null;
                    });
                } catch (Throwable e) {
                    error = e;
                    stopped = true;
                }
                return null;
            });
        }

        /**
         * 物理线程计算单个动态刚体的机械能，势能零点取起始路面。
         * @param body 已入世刚体
         * @return 平动、转动和重力势能之和，J
         */
        double energy(PhysicsRigidBody body) {
            double height = body.getPhysicsLocationDp(null).y - origin.getY() - 1;
            return body.kineticEnergy() - body.getMass() * body.getGravity(null).y * height;
        }

        /** 物理线程汇总当前解步的左右轮系及其余车体对静态地形的法向冲量，单位 N·s。 */
        void contacts() {
            if (surfaces.isEmpty()) for (var p : parts) {
                int side = 2;
                if (p.trackLink != null) {
                    if (p.trackLink == left.drivenSubPart().trackLink) side = 0;
                    else if (p.trackLink == right.drivenSubPart().trackLink) side = 1;
                }
                surfaces.put(p.body.nativeId(), side);
            }
            Arrays.fill(contacts, 0);
            for (long id : hull.getPhysicsLevel().getWorld().listManifoldIds()) {
                long a = PersistentManifolds.getBodyAId(id), b = PersistentManifolds.getBodyBId(id);
                Integer side = surfaces.get(a);
                if (side == null) {
                    side = surfaces.get(b);
                    b = a;
                }
                if (side == null) continue;
                var other = PhysicsCollisionObject.findInstance(b);
                if (other == null || !other.isStatic() || (other.getCollisionGroup() & CollisionGroups.TERRAIN) == 0) continue;
                for (int i = 0; i < PersistentManifolds.countPoints(id); i++) {
                    long point = PersistentManifolds.getPointId(id, i);
                    contacts[side] += Math.max(0, ManifoldPoints.getAppliedImpulse(point));
                }
            }
        }

        /**
         * 物理线程读取同一子步的端速和有符号冲量，按和差机构及曲轴动量校验。
         * @param f 车辆本步结果，仅在回调内借用
         */
        void observe(PowertrainFrame f) {
            if (last >= 0 && f.worldStep() != last + 1) lost++;
            last = f.worldStep();
            double dt = f.stepSeconds();
            var center = hull.body.getPhysicsLocationDp(null);
            if (steps++ == 0) {
                startZ = center.z;
                startH = center.y;
            }
            distance = startZ - center.z;
            highest = Math.max(highest, center.y - startH);
            contacts();
            double nL = contacts[0], nR = contacts[1];
            peakBody = Math.max(peakBody, contacts[2]);
            if (time >= 1) {
                minHeight = Math.min(minHeight, center.y);
                maxHeight = Math.max(maxHeight, center.y);
            }
            if (nL < 1 && nR < 1) unsupported++;
            if (nL < 1 && nR >= 1 && distance > EDGE - 4) single++;
            double w0 = f.sourceStartOmega(engine), w = f.sourceOmega(engine), net = f.sourceTorque(engine);
            if (mode == RevLimitSweep.K25 && w0 > engine.RED_LINE_SPEED) {
                double red = engine.RED_LINE_SPEED;
                double redBurn = engine.torqueAt(red, f.sourceOpening(engine), dt, true)
                        - engine.torqueAt(red, 0, dt, false);
                double drag = engine.shaft.limitDrag(w0, engine.getDampingTorque(w0), dt);
                double expected = redBurn * Math.pow(5, -25 * (w0 / red - 1)) - drag;
                if (!(Math.abs(expected - net) < 1e-6))
                    throw new IllegalStateException("超转燃烧矩与实际内阻不匹配 " + last);
            }
            double jc = f.clutchImpulse(engine), jm = f.inputImpulse(main), jt = f.inputImpulse(steer);
            double d = f.boxInputOmega(cross, DRIVE), s = f.boxInputOmega(cross, STEERING);
            double jd = f.inputImpulse(cross, DRIVE), js = f.inputImpulse(cross, STEERING);
            double hold = f.holdImpulse(cross, STEERING);
            double l = f.axleOmega(left), r = f.axleOmega(right), jl = f.driveImpulse(left), jr = f.driveImpulse(right);
            double inertia = engine.attr.staticAttribute.inertia;
            double rotor = inertia * (w - w0) - net * dt + jc;
            double port = d * jd + s * js - l * jl - r * jr;
            double e = .5 * inertia * w * w;
            for (var p : parts) if (p.body.isDynamic()) e += energy(p.body);
            maxMomentum = Math.max(maxMomentum, Math.max(Math.abs(rotor), Math.abs(jc - jm - jt)));
            maxPort = Math.max(maxPort, Math.abs(port));
            peakHold = Math.max(peakHold, Math.abs(hold));
            if (extImpulse != 0 && Math.abs(js - previousSteer) > 1 && Math.abs(jm - previousMain) > .01) reactions++;
            previousSteer = js;
            previousMain = jm;
            if (!Double.isFinite(e + d + s + jm + jt + nL + nR + contacts[2]))
                throw new IllegalStateException("整车或端口读数非有限 " + last);
            if (Math.abs(hold) > f.holdCapacity(cross, STEERING) * dt + 1e-5 || hold * s > 1e-5)
                throw new IllegalStateException("保持制动容量或功率方向异常 " + last);
            if (Math.abs(jl - .5 * jd + js) > 1e-5 || Math.abs(jr - .5 * jd - js) > 1e-5
                    || Math.abs(d - (l + r) * .5) > 1e-5 || Math.abs(s - r + l) > 1e-5)
                throw new IllegalStateException("左右输出的速度或角冲量不满足双流关系 " + last);
            if (Math.abs(jd) > .1) powered++;
            if (steering && Math.abs(jt) > .01) turning++;
            csv.append(last).append(',').append(time).append(',').append(dt)
                    .append(',').append(distance).append(',').append(center.x - origin.getX() - .5)
                    .append(',').append(center.y - origin.getY() - 1).append(',').append(-hull.body.getLinearVelocity(null).z)
                    .append(',').append(hull.body.getAngularVelocity(null).y)
                    .append(',').append(nL).append(',').append(nR).append(',').append(contacts[2])
                    .append(',').append(w0).append(',').append(w).append(',').append(f.sourceOpening(engine)).append(',').append(net).append(',').append(jc)
                    .append(',').append(jm).append(',').append(jt).append(',').append(d).append(',').append(s)
                    .append(',').append(jd).append(',').append(js).append(',').append(hold).append(',').append(l)
                    .append(',').append(r).append(',').append(jl).append(',').append(jr)
                    .append(',').append(extImpulse).append(',').append(extWork).append(',').append(e)
                    .append(',').append(rotor).append(',').append(port).append(',').append(steering ? 1 : 0).append('\n');
            time += dt;
        }

        /** 主线程在试车结束后写出逐步记录。 */
        void report() {
            MachineMax.LOGGER.info("M1Cross {} {} steps={} lost={} forward={} rise={} powered={} air={} single={} hold={} turn={} rotor={} port={} error={}",
                    lane, mode, steps, lost, distance, highest, powered, unsupported, single, peakHold, turning, maxMomentum, maxPort, error);
            try {
                var dir = Files.createDirectories(Path.of("logs", SWEEP ? "rev-limit" : "m1-cross"));
                if (bench != null) Files.writeString(dir.resolve("bench.csv"), bench);
                Files.writeString(dir.resolve(lane + (SWEEP ? "_" + mode : "") + ".csv"), csv);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /**
         * 主线程要求试验达到指定工况并核对动力图收支。
         * @param helper 断言环境
         */
        void verify(GameTestHelper helper) {
            if (error != null) throw new IllegalStateException(lane.name(), error);
            helper.assertTrue(lost == 0 && powered > 0 && steps > 0, lane + " 缺少连续的双流动力图读回");
            helper.assertTrue(maxMomentum < 1e-4 && maxPort < 1e-4, lane + " 曲轴或端口收支异常");
            if (lane == Lane.FLAT) helper.assertTrue(kicks == 2 && reactions == 2, "外力当步缺少两路反力 " + reactions);
            if (lane == Lane.PARTIAL) helper.assertTrue(kicks == 1 && reactions == 1, "部分油门下外力反拖未传递");
            if (lane == Lane.FLAT || lane == Lane.REFERENCE || lane == Lane.TURN
                    || lane == Lane.PARTIAL || lane == Lane.CONTROL)
                helper.assertTrue(turning > 0, lane + " 转向支路未传力");
            if (lane == Lane.STEP || lane == Lane.CLEAR || lane == Lane.TURN)
                helper.assertTrue(distance > EDGE - 4 && maxHeight - minHeight > .2, lane + " 未测到台阶抬升");
            if (lane == Lane.CLEAR) helper.assertTrue(peakBody == 0, "关闭车体地形接触后有残余冲量");
            if (lane == Lane.LEDGE || lane == Lane.FREE) helper.assertTrue(single > 0, lane + " 未测到左侧卸载");
            if (lane == Lane.DROP) helper.assertTrue(unsupported > 0 && unsupported < steps, "未经历整车落地");
            if (lane == Lane.FREE) helper.assertTrue(peakHold == 0, "自由轴有残留保持力");
        }
    }
}
