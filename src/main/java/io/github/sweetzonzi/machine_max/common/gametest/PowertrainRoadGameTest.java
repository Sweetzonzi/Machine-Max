package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.IEnergyStorage;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShiftPreview;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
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

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

/** 真实模板、控制频道、方块地面和服务端物理步。只从驾驶输入驱动车辆。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PowertrainRoadGameTest {

    /**
     * 主线程构造四台第一方载具，其中两台使用同一模板，在服务端物理世界观测油门、制动和转向的响应。
     * @param helper 负责加载结构、推进测试并汇报断言的 GameTest 环境
     */
    @GameTest(template = "part_foundation", batch = "mmRoadDrive", timeoutTicks = 320)
    public static void productionVehicles(GameTestHelper helper) {
        var fleet = new ArrayList<Drive>();
        var ground = new ArrayList<BlockPos>();
        var forced = new HashSet<ChunkPos>();
        var level = helper.getLevel();
        // 专用测试服的随机出生点可达千万格。采用固定短跑道，以免 MM 的单精度装配坐标吞掉轮距。
        boolean isolated = level.getServer() instanceof GameTestServer;
        BlockPos base = isolated ? new BlockPos(128, 48, 128) : helper.absolutePos(new BlockPos(0, 14, 1));
        Runnable cleanup = () -> {
            for (Drive run : fleet) run.close();
            for (var block : ground) {
                if (level.getBlockState(block).is(Blocks.STONE)) level.removeBlock(block, false);
            }
            ground.clear();
            for (var pos : forced) level.setChunkForced(pos.x, pos.z, false);
            forced.clear();
        };
        helper.runAtTickTime(310, cleanup);
        int center = 0;
        for (String template : List.of("machine_max:mini_ev", "machine_max:ae86", "mtlb:mtlb", "machine_max:ae86")) {
            var origin = base.offset(center, 0, 0);
            if (isolated) {
                for (int x = (origin.getX() - 8) >> 4; x <= (origin.getX() + 8) >> 4; ++x)
                    for (int z = (origin.getZ() - 9) >> 4; z <= (origin.getZ() + 9) >> 4; ++z)
                        if (level.setChunkForced(x, z, true)) forced.add(new ChunkPos(x, z));
            }
            for (int x = -8; x <= 8; ++x) for (int z = -9; z <= 9; ++z) {
                var at = origin.offset(x, 0, z);
                helper.assertTrue(level.isEmptyBlock(at.above()), "测试路面上有障碍 " + at.above());
                // 专用测试服可能在清理前保存了石质跑道。复用相同路面，只回收本轮铺设的方块。
                if (isolated && level.getBlockState(at).is(Blocks.STONE)) continue;
                helper.assertTrue(level.isEmptyBlock(at), "测试路面被其它方块占用 " + at);
                level.setBlockAndUpdate(at, Blocks.STONE.defaultBlockState());
                ground.add(at);
            }
            var run = new Drive(helper, template, origin);
            fleet.add(run);
            center += 20;
        }
        // 两台同模板车在同一物理世界同时驱动，覆盖整条接线在世界索引中的隔离。
        Set<UUID> ids = new HashSet<>();
        for (Drive drive : fleet) {
            for (UUID part : drive.vehicle.partMap.keySet())
                helper.assertTrue(ids.add(part), "重复放置的动力部件身份冲突 " + part);
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    for (var run : fleet) helper.assertTrue(ObjectManager.canInteractWithVehicle(run.vehicle)
                            && !run.vehicle.isWaitingForTerrain(), "等待地形及载具 " + run.name);
                })
                .thenExecute(() -> fleet.forEach(Drive::start))
                .thenIdle(16)
                .thenExecute(() -> fleet.forEach(run -> run.input(100, 0, false)))
                .thenIdle(24)
                .thenExecute(() -> fleet.forEach(Drive::serviceBrake))
                .thenIdle(4)
                .thenExecute(() -> fleet.forEach(run -> run.input(75, run.tracked ? 100 : 0, false)))
                .thenIdle(8)
                .thenExecute(() -> fleet.forEach(run -> run.input(0, 0, true)))
                .thenIdle(12)
                .thenExecute(() -> fleet.getFirst().installBattery())
                .thenIdle(22)
                .thenExecute(() -> {
                    try {
                        fleet.forEach(Drive::report);
                        for (var run : fleet) run.verify(helper);
                    } finally {
                        cleanup.run();
                    }
                }).thenSucceed();
    }

    /** 电网试验负载，按储能契约接入。测试不登记内容包电池类型。 */
    private static final class TestCell implements IEnergyStorage {
        float energy = 1000;
        public float getStoredEnergy() { return energy; }
        public float getMaxStoredEnergy() { return 2000; }
        public float getMaxChargeRate() { return 20; }
        public float getMaxDischargeRate() { return 100; }
        public void onEnergyStored(float joules) { energy += joules; }
        public float getPowerDemand() { return 0; }
        public void onPowerSupplied(float watts) {}
        public float getProductionCapacity() { return 0; }
        public void onPowerProduced(float watts) {}
    }

    private static final class Drive {
        final String name, channel;
        final VehicleCore vehicle;
        final AbstractGroundControllerSubsystem controller;
        final List<PowertrainWiring.Mount> mounts;
        final PowertrainWiring.Mount source;
        final boolean tracked;
        final double roadHeight;
        volatile boolean stopped, powered, braking, service;
        volatile Throwable error;
        volatile String status;
        int previews, compared, searched, propelling, mismatches;
        double gainError, torqueError, capacityError;
        volatile int solved, driven, delay = -1, engaged, turned, stops, footStops;
        volatile double peakImpulse, peakBrake, peakForward, work, endSpeed, height;
        double launchSpeed;
        double previous = Double.NaN, residual;
        volatile TestCell battery;
        double consumption, cellWork, peakWatts, recovered, generating;
        volatile int supplied;
        int started = -1;

        Drive(GameTestHelper helper, String name, BlockPos origin) {
            this.name = name;
            var data = Objects.requireNonNull(MMDynamicRes.TEMPLATES.get(ResourceLocation.parse(name)), name);
            vehicle = new VehicleCore(helper.getLevel(), data.instantiate(helper.getLevel()), PartRestoreMode.FULL_STATE);
            roadHeight = origin.getY() + 1;
            vehicle.setPos(Vec3.atCenterOf(origin).add(0, .75 - data.min.y, 0));
            var owner = vehicle.getSubsystemController();
            controller = owner.getAllSubsystems().stream().filter(AbstractGroundControllerSubsystem.class::isInstance)
                    .map(AbstractGroundControllerSubsystem.class::cast).findFirst().orElseThrow();
            tracked = controller instanceof TrackControllerSubsystem;
            channel = controller.getAcceptedChannels().getFirst();
            mounts = owner.powertrain().mounts();
            source = mounts.stream().filter(m -> m.kind == Kind.SOURCE).findFirst().orElseThrow();
            helper.assertTrue(ObjectManager.addVehicle(vehicle), "载具登记失败 " + name);
        }

        void installBattery() {
            var cell = new TestCell();
            vehicle.getSubsystemController().energyGrid.registerConsumer(cell);
            battery = cell;
            input(100, 0, false);
        }

        void start() {
            input(0, 0, false);
            sample();
        }

        void serviceBrake() {
            launchSpeed = endSpeed;
            powered = false;
            service = true;
            controller.getSignalChannel(channel, SignalPins.MOVE).put(controller,
                    new MoveInputSignal(new byte[6], new byte[] {0, 0, -100, 0, 0, 0}), 100);
        }

        void input(int gas, int direction, boolean brake) {
            controller.getSignalChannel(channel, SignalPins.MOVE).put(controller,
                    new MoveInputSignal(new byte[] {0, 0, (byte) gas, 0, (byte) direction, 0}, new byte[6]), 100);
            controller.getSignalChannel(channel, SignalPins.HAND_BRAKE).put(controller, brake, 100);
            powered = gas != 0;
            service = false;
            braking = brake;
        }

        void sample() {
            var physics = controller.getPhysicsLevel();
            physics.submitImmediateTask(PPhase.PRE, () -> {
                if (!stopped) physics.submitImmediateTask(PPhase.POST, () -> {
                    try {
                        if (!stopped) {
                            observe(1f / physics.getTps());
                            sample();
                        }
                    } catch (Throwable failure) {
                        error = failure;
                    }
                    return null;
                });
                return null;
            });
        }

        void observe(double dt) {
            var graph = Objects.requireNonNull(ObjectManager.powertrain(vehicle.level));
            var frame = graph.lastSolved(vehicle.getSubsystemController());
            if (frame != null) {
                frame.requestPreview();
                var preview = frame.preview((ITorqueProvider) source.system);
                if (preview != null && preview.worldStep() == frame.worldStep()) {
                    if (preview.reason() == ShiftPreview.Reason.REPLAY_MISMATCH) mismatches++;
                    if (Double.isFinite(preview.maxCapacityError())) {
                        previews++;
                        gainError = Math.max(gainError, preview.maxGainError());
                        torqueError = Math.max(torqueError, preview.maxTorqueError());
                        capacityError = Math.max(capacityError, preview.maxCapacityError());
                        if (preview.evaluated() > 0) compared++;
                        if (preview.evaluated() > 1) searched++;
                        if (preview.predictedImpulse() > 0 && Double.isFinite(preview.predictedImpulse())
                                && (preview.reason() == ShiftPreview.Reason.HOLD
                                || preview.reason() == ShiftPreview.Reason.IMPROVEMENT
                                || preview.reason() == ShiftPreview.Reason.PROTECTION)) {
                            propelling++;
                            if (source.system instanceof MotorSubsystem motor && !(preview.suggestedOpening(motor) > 0))
                                throw new AssertionError("直驱电车前进建议方向错误");
                        }
                    }
                }
            }
            var rotor = graph.reading(source.key);
            height = controller.getSubPart().body.getPhysicsLocation(null).y - roadHeight;
            if (solved % 50 == 0) status = graph.states().get(source.key) + "/" + graph.status(source.key)
                    + " gas=" + controller.actualThrottle + " hand=" + controller.actualHandBrake;
            if (rotor == null) {
                previous = Double.NaN;
                return;
            }
            ++solved;
            double inertia = source.system instanceof MotorSubsystem m ? m.attr.staticAttribute.inertia
                    : ((EngineSubsystem) source.system).attr.staticAttribute.inertia;
            double momentum = inertia * rotor.omega();
            if (Double.isFinite(previous))
                residual = Math.max(residual, Math.abs(previous + rotor.appliedTorque() * dt + rotor.impulse() - momentum));
            previous = momentum;
            if (source.system instanceof MotorSubsystem m) {
                if (battery == null) work += Math.max(0, m.shaftWork());
                else {
                    consumption = 1000 - battery.getStoredEnergy();
                    if (m.shaftWork() >= 0) cellWork += m.shaftWork();
                    else {
                        generating -= m.shaftWork();
                        recovered += Math.min(-m.shaftWork() * m.attr.staticAttribute.generatorEfficiency,
                                battery.getMaxChargeRate() * dt);
                    }
                    peakWatts = Math.max(peakWatts, m.shaftWork() / dt);
                    if (m.shaftWork() > 0) ++supplied;
                }
            }
            boolean accelerating = powered && controller.actualThrottle > .1f && graph.states().get(source.key) == State.READY;
            if (accelerating && started < 0) started = solved;
            int clutched = 0;
            double sum = 0;
            for (var mount : mounts) {
                if (mount.kind != Kind.AXLE) continue;
                var wheel = graph.reading(mount.key);
                if (wheel == null) continue;
                if (mount.hub.joint.getRotationMotor(0).isMotorEnabled())
                    throw new AssertionError("滚动轴速度电机和动力图同时工作");
                if (mount.system instanceof TrackDriverSubsystem drive && drive.steeringEngaged()) ++clutched;
                double brake = graph.impulse(new Actuator(mount.key, ""));
                sum += Math.abs(wheel.impulse() + brake);
                if (service && controller.actualBrake > 0 && !controller.handBrake && controller.actualHandBrake < .001f
                        && Math.abs(brake) > 1e-6) ++footStops;
                if (braking && controller.actualHandBrake > .5 && Math.abs(brake) > 1e-6) {
                    ++stops;
                    peakBrake = Math.max(peakBrake, Math.abs(brake));
                }
            }
            endSpeed = -controller.getSubPart().getLinearVelocityLocal().z;
            if (accelerating) {
                ++engaged;
                peakForward = Math.max(peakForward, endSpeed);
                if (sum > 1e-5 && Math.abs(rotor.impulse()) > 1e-6) {
                    ++driven;
                    if (delay < 0) delay = solved - started;
                    peakImpulse = Math.max(peakImpulse, sum);
                    if (clutched == 1) ++turned;
                }
            }
        }

        void report() {
            MachineMax.LOGGER.info("P6a road {} samples={} scored={} searched={} propelling={} mismatch={} K={} torque={} capacity={}",
                    name, previews, compared, searched, propelling, mismatches, gainError, torqueError, capacityError);
            if (battery != null) MachineMax.LOGGER.info("P4 battery debit={} J drive={} J overrun={} J credit={} J peak={} W steps={}",
                    consumption, cellWork, generating, recovered, peakWatts, supplied);
            MachineMax.LOGGER.info("P4 road {} solved={} engaged={} driven={} delay={} peak={} brake={} service={} turn={} motorWork={} residual={} launch={} forward={} end={} y={} {}",
                    name, solved, engaged, driven, delay, peakImpulse, peakBrake, footStops, turned, work, residual,
                    launchSpeed, peakForward, endSpeed, height, status);
        }

        void verify(GameTestHelper helper) {
            if (error != null) throw new IllegalStateException(name, error);
            if (source.system instanceof MotorSubsystem motor) {
                double w = 200 * Math.PI / 30;
                var a = motor.attr.staticAttribute.dampingFactors;
                double expected = a.get(0) + a.get(1) * w + a.get(2) * w * w;
                helper.assertTrue(expected > 0 && Math.abs(motor.getDampingTorque(w) - expected) < 1e-8
                        && motor.getDampingTorque(-w) == -motor.getDampingTorque(w)
                        && motor.getDampingTorque(0) == 0, name + " 电机内阻转速换算或方向错误");
            }
            if (battery != null) {
                helper.assertTrue(supplied > 0 && peakWatts <= 100.01, "电机应受 100 W 放电上限约束 " + peakWatts);
                helper.assertTrue(Math.abs(consumption - (cellWork - recovered)) < .03,
                        "电网与电磁功及限流回充不符 " + consumption + "/" + cellWork + "/" + recovered);
            }
            helper.assertTrue(previews > 0 && mismatches == 0, name + " 现挡重算错误 " + mismatches + "/" + previews);
            helper.assertTrue(compared > 0 || tracked, name + " 无有效选挡试算");
            helper.assertTrue(propelling > 0, name + " 未得到有效的正向牵引建议");
            if (name.endsWith("ae86")) helper.assertTrue(searched > 0, name + " 未评估过候选挡位");
            helper.assertTrue(driven > 0 && delay == 0, name + " 接合后应在首个油门子步传力 " + status);
            helper.assertTrue(residual < 1e-5, name + " 转子角动量不平衡 " + residual);
            helper.assertTrue(footStops > 0, name + " 松开手刹后应能独立施加行车制动");
            helper.assertTrue(stops > 0, name + " 驻车制动必须有独立的实交冲量");
            // 首次传力只能验证响应。还须在持续给油 1.2 s 后越过低挡怠速同步点，防止转子吃掉加速扭矩。
            helper.assertTrue(launchSpeed > (tracked ? 1.2 : 2.5) && height > 0,
                    name + " 持续给油 1.2 s 后加速不足 " + launchSpeed + " m/s");
            if (tracked) helper.assertTrue(turned > 0, name + " 单侧分离时外侧应继续收到驱动力");
            if (source.system instanceof MotorSubsystem) helper.assertTrue(work > 1, "额定供电下持续给油未做有效正功 " + work);
        }

        void close() {
            stopped = true;
            if (ObjectManager.isVehicleRegistered(vehicle)) ObjectManager.removeVehicle(vehicle, false);
        }
    }
}
