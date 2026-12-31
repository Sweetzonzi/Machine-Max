package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.IEnergyStorage;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainFrame;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShiftPreview;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.CarControllerSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.EngineSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TransmissionSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.MotorSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CarControllerSubsystemStaticAttr;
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
        runRoad(helper, Mode.DRIVE);
    }

    @GameTest(template = "part_foundation", batch = "mmRoadReverse", timeoutTicks = 320)
    public static void reverseAndCoast(GameTestHelper helper) {
        runRoad(helper, Mode.REVERSE);
    }

    @GameTest(template = "part_foundation", batch = "mmRoadShift", timeoutTicks = 320)
    public static void fullThrottleShift(GameTestHelper helper) {
        runRoad(helper, Mode.SHIFT);
    }

    /**
     * 主线程通过脚刹和自动驻车验证反拖降挡及停车预选。
     * @param helper 负责道路、驾驶输入和断言的测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmRoadBraking", timeoutTicks = 320)
    public static void engineBrakingAndRestart(GameTestHelper helper) {
        runRoad(helper, Mode.BRAKE);
    }

    /**
     * 主线程对照自动驻车开、关时的零油门起步，并验证固定速比直驱发动机能从零转速起步。
     * @param helper 负责测试道路、输入与清理的环境
     */
    @GameTest(template = "part_foundation", batch = "mmRoadCreep", timeoutTicks = 320)
    public static void idleCreep(GameTestHelper helper) {
        runRoad(helper, Mode.CREEP);
    }

    private enum Mode { DRIVE, REVERSE, SHIFT, BRAKE, CREEP }
    private enum Setup { STOCK, ASSIST, NO_PARK, DIRECT_ENGINE }

    /**
     * 主线程在方块道路上投放模板并按工况发送信号。
     * @param helper 负责调度和回收场地的测试环境
     * @param mode 驾驶工况
     */
    private static void runRoad(GameTestHelper helper, Mode mode) {
        boolean reverse = mode == Mode.REVERSE;
        var fleet = new ArrayList<Drive>();
        var ground = new ArrayList<BlockPos>();
        var forced = new HashSet<ChunkPos>();
        var level = helper.getLevel();
        // 专用测试服的随机出生点可达千万格。采用固定短跑道，以免 MM 的单精度装配坐标吞掉轮距。
        boolean isolated = level.getServer() instanceof GameTestServer;
        BlockPos base = isolated ? new BlockPos(384, 160, 256) : helper.absolutePos(new BlockPos(0, 14, 1));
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
        // DRIVE 用单流履带车验证转向时内侧分离、外侧传力，双流车型由 CrossDriveControlGameTest 覆盖。
        var templates = switch (mode) {
            case REVERSE -> List.of("machine_max:mini_ev", "machine_max:ae86", "machine_max:ae86");
            case DRIVE -> List.of("machine_max:mini_ev", "machine_max:ae86", "type59:type59", "machine_max:ae86");
            case CREEP -> List.of("machine_max:ae86", "machine_max:ae86", "machine_max:mini_ev");
            case SHIFT, BRAKE -> List.of("machine_max:ae86");
        };
        // AE86 模板的车头朝世界 -X。长直道沿车头延长，横向宽度覆盖悬架和制动偏移。
        int length = mode == Mode.BRAKE ? 224 : mode == Mode.SHIFT ? 96 : mode == Mode.CREEP ? 72 : 8;
        try {
            int center = 0;
            for (String template : templates) {
                var origin = base.offset(center, 0, 0);
                if (isolated) {
                    for (int x = (origin.getX() - length) >> 4; x <= (origin.getX() + 8) >> 4; ++x)
                        for (int z = (origin.getZ() - 9) >> 4; z <= (origin.getZ() + 9) >> 4; ++z)
                            if (level.setChunkForced(x, z, true)) forced.add(new ChunkPos(x, z));
                }
                for (int x = -length; x <= 8; ++x) for (int z = -9; z <= 9; ++z) {
                    var at = origin.offset(x, 0, z);
                    helper.assertTrue(level.isEmptyBlock(at.above()), "测试路面上有障碍 " + at.above());
                    // 专用测试服可能在清理前保存了石质跑道。复用相同路面，只回收本轮铺设的方块。
                    if (isolated && level.getBlockState(at).is(Blocks.STONE)) continue;
                    helper.assertTrue(level.isEmptyBlock(at), "测试路面被其它方块占用 " + at);
                    level.setBlockAndUpdate(at, Blocks.STONE.defaultBlockState());
                    ground.add(at);
                }
                Setup setup = Setup.STOCK;
                if (reverse && fleet.size() == 2) setup = Setup.ASSIST;
                if (mode == Mode.CREEP && fleet.isEmpty()) setup = Setup.NO_PARK;
                if (mode == Mode.CREEP && fleet.size() == 2) setup = Setup.DIRECT_ENGINE;
                var run = new Drive(helper, template, origin, reverse, setup);
                fleet.add(run);
                center += mode == Mode.CREEP ? 84 : 20;
            }
            // 两台同模板车在同一物理世界同时驱动，覆盖整条接线在世界索引中的隔离。
            Set<UUID> ids = new HashSet<>();
            for (Drive drive : fleet) {
                for (UUID part : drive.vehicle.partMap.keySet())
                    helper.assertTrue(ids.add(part), "重复放置的动力部件身份冲突 " + part);
            }
        } catch (RuntimeException | Error failure) {
            cleanup.run();
            throw failure;
        }
        var sequence = helper.startSequence()
                .thenWaitUntil(() -> {
                    for (var run : fleet) helper.assertTrue(ObjectManager.canInteractWithVehicle(run.vehicle)
                            && !run.vehicle.isWaitingForTerrain(), "等待地形及载具 " + run.name);
                })
                .thenExecute(() -> fleet.forEach(Drive::start))
                .thenIdle(16);
        if (mode == Mode.CREEP) {
            helper.assertTrue(fleet.get(1).controller.isAutoHandBrakeEnabled(), "驻车对照车缺少自动驻车");
            sequence.thenExecute(() -> fleet.forEach(Drive::serviceBrake))
                    .thenIdle(20)
                    .thenExecute(() -> {
                        for (Drive run : fleet) {
                            helper.assertTrue(Math.abs(run.endSpeed) < .1, "脚刹未保持静止");
                            if (run.gear == null) {
                                var engine = (EngineSubsystem) run.source.system;
                                helper.assertTrue(Math.abs(engine.shaft.speed()) < 1 && engine.isActive(),
                                        "脚刹未将启用中的直驱发动机压到静止");
                            }
                            run.input(0, 0, false);
                            run.creeping = true;
                        }
                    })
                    .thenIdle(160)
                    .thenExecute(() -> {
                        for (Drive run : fleet) {
                            run.creeping = false;
                            run.verifyCreep(helper);
                            run.serviceBrake();
                        }
                    })
                    .thenIdle(24)
                    .thenExecute(() -> {
                        try {
                            for (Drive run : fleet)
                                helper.assertTrue(Math.abs(run.endSpeed) < .1, "蠕行时脚刹未停车");
                        } finally {
                            cleanup.run();
                        }
                    }).thenSucceed();
            return;
        }
        if (mode == Mode.SHIFT || mode == Mode.BRAKE) {
            Drive run = fleet.getFirst();
            sequence.thenExecute(() -> run.input(100, 0, false)).thenIdle(105);
            if (mode == Mode.BRAKE) {
                sequence.thenExecute(() -> {
                            run.checkBraking = true;
                            run.serviceBrake(20);
                        })
                        .thenWaitUntil(() -> helper.assertTrue(run.softEngagement || run.error != null,
                                "缓刹期间未观察到降挡后的离合限矩与反拖"))
                        .thenExecute(run::serviceBrake)
                        .thenWaitUntil(() -> helper.assertTrue(Math.abs(run.controller.speed) < .1,
                                "等待制动停车"))
                        .thenIdle(12)
                        .thenExecute(() -> {
                            run.verifyParked(helper);
                            run.input(0, 0, false);
                        })
                        .thenIdle(14)
                        .thenExecute(() -> {
                            run.verifyParked(helper);
                            run.input(100, 0, false);
                        })
                        .thenIdle(6)
                        .thenExecute(() -> {
                            try {
                                run.verifyParked(helper);
                                helper.assertTrue(run.restarted, "再次给油未交付正向驱动力");
                            } finally {
                                cleanup.run();
                            }
                        }).thenSucceed();
                return;
            }
            sequence.thenExecute(() -> {
                        run.highest = run.gear.getCurrentGear();
                        run.serviceBrake();
                    })
                    .thenWaitUntil(() -> helper.assertTrue(run.controller.speed < 4.5f, "等待高挡制动减速"))
                    .thenExecute(() -> {
                        run.reaccelerating = true;
                        run.input(100, 0, false);
                    })
                    .thenIdle(24)
                    .thenExecute(() -> {
                        try {
                            run.verifyShifts(helper);
                        } finally {
                            cleanup.run();
                        }
                    }).thenSucceed();
            return;
        }
        if (reverse) {
            sequence.thenExecute(() -> fleet.forEach(run -> run.input(-100, 0, false)))
                    .thenIdle(20)
                    .thenExecute(() -> fleet.forEach(run -> run.input(100, 0, false)))
                    .thenIdle(5)
                    .thenExecute(() -> {
                        try {
                            for (var run : fleet) run.verifyReverse(helper);
                        } finally {
                            cleanup.run();
                        }
                    }).thenSucceed();
            return;
        }
        sequence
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
        final boolean reverse;
        final GearboxSubsystem gear;
        final MotorSubsystem assist;
        int interrupted, reversing, inhibited, expectedOpen;
        int shifts, resumed, openSteps, peakGear, lastGear = -1;
        volatile boolean reaccelerating;
        volatile boolean checkBraking, softEngagement, restarted;
        int rollingShifts, parkingShifts;
        int downshifts, recommendations, highest, target = -1;
        double peakSync, peakRotor, lastSync;
        double minHeight = Double.POSITIVE_INFINITY;
        final List<Double> beforeShifts = new ArrayList<>();
        double reverseSpeed, firstOpening, assistOpening;
        final double roadHeight;
        volatile boolean stopped, powered, braking, service;
        volatile Throwable error;
        volatile String status;
        int previews, compared, searched, propelling, mismatches;
        double gainError, torqueError, capacityError;
        volatile int solved, driven, delay = -1, engaged, turned, stops, footStops;
        volatile double peakImpulse, peakBrake, peakForward, work, endSpeed, height;
        double launchSpeed;
        volatile boolean creeping;
        double creepTime, creepSpeed, idleRpm, creepImpulse, maxPedal, maxMotorSlip, creepSlip, maxAssistSlip;
        double directSlip, directCapacity;
        double previous = Double.NaN, residual;
        volatile TestCell battery;
        double consumption, cellWork, peakWatts, recovered, generating;
        volatile int supplied;
        int started = -1;

        /**
         * 主线程用真实装配体和控制输入创建样车。
         * @param helper 测试环境
         * @param name 载具模板
         * @param origin 路面起点
         * @param reverse 验证倒车
         * @param setup 样车动力源与驻车设置，STOCK 使用模板的完整配置
         */
        Drive(GameTestHelper helper, String name, BlockPos origin, boolean reverse, Setup setup) {
            boolean hybrid = setup == Setup.ASSIST;
            boolean releaseBrake = setup == Setup.NO_PARK || setup == Setup.DIRECT_ENGINE;
            this.name = switch (setup) {
                case ASSIST -> name + "+motor";
                case DIRECT_ENGINE -> name + "+direct_engine";
                default -> name;
            };
            this.reverse = reverse;
            var data = Objects.requireNonNull(MMDynamicRes.TEMPLATES.get(ResourceLocation.parse(name)), name);
            vehicle = new VehicleCore(helper.getLevel(), data.instantiate(helper.getLevel()), PartRestoreMode.FULL_STATE);
            roadHeight = origin.getY() + 1;
            vehicle.setPos(Vec3.atCenterOf(origin).add(0, .75 - data.min.y, 0));
            var owner = vehicle.getSubsystemController();
            var original = owner.getAllSubsystems().stream().filter(AbstractGroundControllerSubsystem.class::isInstance)
                    .map(AbstractGroundControllerSubsystem.class::cast).findFirst().orElseThrow();
            gear = owner.getAllSubsystems().stream().filter(GearboxSubsystem.class::isInstance)
                    .map(GearboxSubsystem.class::cast).findFirst().orElse(null);
            if (setup == Setup.DIRECT_ENGINE) {
                var motor = owner.getAllSubsystems().stream().filter(MotorSubsystem.class::isInstance)
                        .map(MotorSubsystem.class::cast).findFirst().orElseThrow();
                var housing = motor.getSubPart();
                var direct = new EngineSubsystem(housing, motor.name, new EngineSubsystemAttr(
                        ResourceLocation.parse("machine_max:ae86_engine"), motor.attr.powerOutputTarget, Map.of()));
                owner.removeSubsystem(motor, false);
                housing.part.unsubscribe(motor);
                housing.installSubsystem(motor.name, direct);
                owner.addSubsystems(List.of(direct));
                helper.assertTrue(gear == null, "直驱样车含有变速箱");
            }
            if (hybrid || releaseBrake) {
                // 只改本台样车的部件实例，保留同批原装车作对照。
                var body = original.getSubPart();
                if (hybrid) {
                    var engine = owner.getAllSubsystems().stream().filter(EngineSubsystem.class::isInstance)
                            .map(EngineSubsystem.class::cast).findFirst().orElseThrow();
                    var merged = new TransmissionSubsystem(body, "merge", new TransmissionSubsystemAttr(
                            ResourceLocation.parse("machine_max:open_differential"), Map.of(Objects.requireNonNull(gear).name, 1f)));
                    var primary = new EngineSubsystem(body, engine.name, new EngineSubsystemAttr(
                            engine.attr.modelName, merged.name, engine.attr.rpmOutputTargets));
                    owner.removeSubsystem(engine, false);
                    body.part.unsubscribe(engine);
                    body.installSubsystem(primary.name, primary);
                    body.installSubsystem(merged.name, merged);
                    owner.addSubsystems(List.of(primary, merged));
                    primary.setTargetFromNames();
                }
                assist = hybrid ? new MotorSubsystem(body, "assist", new MotorSubsystemAttr(
                        ResourceLocation.parse("machine_max:small_motor"), "merge", Map.of())) : null;
                var a = ((CarControllerSubsystem) original).attr;
                var outputs = new LinkedHashMap<String, List<String>>();
                a.controlOutputTargets.forEach((channel, targets) -> {
                    var copy = new ArrayList<>(targets);
                    if (assist != null) copy.add(assist.name);
                    outputs.put(channel, copy);
                });
                var model = a.modelName;
                if (releaseBrake) {
                    var codec = CarControllerSubsystemStaticAttr.CODEC.codec();
                    var config = codec.encodeStart(JsonOps.INSTANCE, a.staticAttribute).getOrThrow().getAsJsonObject();
                    config.addProperty("auto_hand_brake", false);
                    model = ResourceLocation.fromNamespaceAndPath("machine_max", "gametest_creep_" + UUID.randomUUID());
                    MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(model, codec.parse(JsonOps.INSTANCE, config).getOrThrow());
                }
                try {
                    controller = new CarControllerSubsystem(body, original.name, new CarControllerSubsystemAttr(
                            model, outputs, a.speedOutputTargets, a.throttleOutputTargets, a.steeringOutputTargets,
                            a.brakeOutputTargets, a.handbrakeOutputTargets));
                } finally {
                    if (releaseBrake) MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.remove(model);
                }
                owner.removeSubsystem(original, false);
                body.part.unsubscribe(original);
                body.installSubsystem(controller.name, controller);
                if (assist != null) body.installSubsystem(assist.name, assist);
                owner.addSubsystems(assist == null ? List.of(controller) : List.of(controller, assist));
                controller.setTargetFromNames();
                if (assist != null) assist.setTargetFromNames();
                owner.onVehicleStructureChanged();
                if (assist != null) helper.assertTrue(controller.controlsSource(assist), "共箱电机没有接上驾驶频道");
            } else {
                controller = original;
                assist = null;
            }
            if (releaseBrake) helper.assertTrue(!controller.isAutoHandBrakeEnabled(), "蠕行样车仍启用自动驻车");
            tracked = controller instanceof TrackControllerSubsystem;
            channel = controller.getAcceptedChannels().getFirst();
            mounts = owner.powertrain().mounts();
            source = mounts.stream().filter(m -> m.kind == Kind.SOURCE).findFirst().orElseThrow();
            helper.assertTrue(ObjectManager.addVehicle(vehicle), "载具登记失败 " + name);
        }

        /**
         * 主线程读取零油门、实交冲量与速度记录。
         * @param helper 断言环境
         */
        void verifyCreep(GameTestHelper helper) {
            if (error != null) throw new IllegalStateException(name, error);
            boolean parked = controller.isAutoHandBrakeEnabled();
            MachineMax.LOGGER.info("Idle road {} autoPark={} seconds={} speed={} km/h rpm={} gas={} impulse={} Nms hand={} slip={} rad/s directMax={} rad/s",
                    name, parked, creepTime, creepSpeed * 3.6, idleRpm, maxPedal, creepImpulse, controller.actualHandBrake, creepSlip, directSlip);
            helper.assertTrue(creepTime > 5 && maxPedal == 0 && idleRpm > 0 && mismatches == 0, "蠕行输入或回放异常");
            if (parked) helper.assertTrue(Math.abs(creepSpeed) < .1 && controller.actualHandBrake > .5, "驻车未保持静止");
            else {
                var engine = (EngineSubsystem) source.system;
                helper.assertTrue(creepSpeed > .5 && creepImpulse > 0 && controller.actualHandBrake == 0,
                        "松刹后未建立怠速驱动");
                if (gear == null) {
                    helper.assertTrue(directCapacity == 0 && directSlip < 1e-6 && engine.isActive(),
                            "直驱发动机发生限矩、滑差或停机 " + directCapacity + "/" + directSlip);
                    return;
                }
                helper.assertTrue(Math.abs(idleRpm * Math.PI / 30 - engine.IDLE_SPEED) < .1 * engine.IDLE_SPEED
                        && Math.abs(creepSlip) < .01 * engine.IDLE_SPEED, "蠕行未在怠速附近同步");
            }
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

        /** 主线程拉满脚刹。 */
        void serviceBrake() {
            serviceBrake(100);
        }

        /**
         * 主线程松开油门并通过独立制动通道施加脚刹。
         * @param percent 脚刹百分比，范围 0 到 100
         */
        void serviceBrake(int percent) {
            launchSpeed = endSpeed;
            powered = false;
            service = true;
            controller.getSignalChannel(channel, SignalPins.MOVE).put(controller,
                    new MoveInputSignal(new byte[6], new byte[] {0, 0, (byte) -percent, 0, 0, 0}), 100);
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
            if (reverse) {
                if (frame != null) observeReverse(frame, dt);
                return;
            }
            if (frame != null && gear != null && !tracked) observeShift(frame);
            if (frame != null) {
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
            minHeight = Math.min(minHeight, height);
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
            if (frame != null && creeping && source.system instanceof EngineSubsystem engine) {
                creepTime += dt;
                creepSpeed = endSpeed;
                idleRpm = frame.sourceOmega(engine) * 30 / Math.PI;
                creepSlip = frame.sourceSlip(engine);
                if (gear == null) {
                    directCapacity = Math.max(directCapacity, frame.clutchLimit(engine));
                    directSlip = Math.max(directSlip, Math.abs(creepSlip));
                }
                maxPedal = Math.max(maxPedal, Math.abs(frame.sourceOpening(engine)));
                creepImpulse += frame.clutchImpulse(engine);
            }
            if (frame != null && source.system instanceof MotorSubsystem motor && frame.state(motor) == State.READY)
                maxMotorSlip = Math.max(maxMotorSlip, Math.abs(frame.sourceSlip(motor)));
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

        /**
         * 物理线程分别校验持续给油及缓刹停车工况。
         * @param frame 本子步已解动力图
         */
        void observeShift(PowertrainFrame frame) {
            if (checkBraking) {
                observeBrake(frame);
                return;
            }
            var engine = (EngineSubsystem) source.system;
            int current = gear.getCurrentGear();
            if (lastGear >= 0 && current != lastGear) {
                if (current < lastGear) {
                    if (!reaccelerating || target != current || recommendations < 2 || controller.actualBrake > .01)
                        throw new AssertionError("未获连续两次建议即降挡 " + lastGear + " -> " + current);
                    downshifts++;
                }
                beforeShifts.add(lastSync);
                shifts++;
            }
            var trial = frame.preview(engine);
            if (trial != null && trial.worldStep() == frame.worldStep()) {
                int suggestion = trial.suggestedGear(gear);
                if (suggestion != target) recommendations = 0;
                target = suggestion;
                recommendations = trial.reason() == ShiftPreview.Reason.IMPROVEMENT && target < current
                        ? recommendations + 1 : 0;
            }
            lastGear = current;
            if (gear.isShifting()) {
                if (frame.sourceOpening(engine) != 0 || frame.state(engine) != State.OPEN)
                    throw new AssertionError("换挡断流期间仍有动力");
                openSteps++;
            } else if (openSteps != 0) {
                if (openSteps != gear.shiftSteps(frame.stepSeconds()) || !gear.isClutched()
                        || frame.sourceOpening(engine) <= 0 || !Double.isFinite(frame.sourceSyncOmega(engine)))
                    throw new AssertionError("升挡断流或恢复异常 " + openSteps);
                openSteps = 0;
                resumed++;
            }
            if (Double.isFinite(frame.sourceSyncOmega(engine))) {
                lastSync = frame.sourceSyncOmega(engine) / engine.RED_LINE_SPEED;
                peakSync = Math.max(peakSync, lastSync);
            }
            if (frame.valid(engine) && frame.sourceOmega(engine) / engine.RED_LINE_SPEED > peakRotor) {
                peakRotor = frame.sourceOmega(engine) / engine.RED_LINE_SPEED;
                peakGear = current;
            }
        }

        /**
         * 物理线程核对缓刹建议、停车时机、离合容量与再起步首步。
         * @param frame 本子步已解动力图
         */
        void observeBrake(PowertrainFrame frame) {
            var engine = (EngineSubsystem) source.system;
            int current = gear.getCurrentGear();
            if (current != lastGear) {
                if (gear.gearRatios[current] <= gear.gearRatios[lastGear] || gear.gearRatios[lastGear] <= 0)
                    throw new AssertionError("减速期间出现升挡或换向");
                if (Math.abs(controller.speed) < .5) {
                    if (!service || current != gear.minPositiveGear)
                        throw new AssertionError("停车预选应在踩住脚刹时完成");
                    parkingShifts++;
                } else {
                    if (target != current || recommendations < 2 || controller.actualBrake <= .01)
                        throw new AssertionError("缓刹降挡缺少连续反拖建议");
                    rollingShifts++;
                }
            }
            lastGear = current;
            var trial = frame.preview(engine);
            if (trial != null && trial.worldStep() == frame.worldStep()) {
                int suggestion = trial.suggestedGear(gear);
                if (target != suggestion) recommendations = 0;
                target = suggestion;
                recommendations = trial.reason() == ShiftPreview.Reason.ENGINE_BRAKE ? recommendations + 1 : 0;
            }
            if (frame.sourceOmega(engine) > engine.RED_LINE_SPEED || frame.sourceSyncOmega(engine) > engine.RED_LINE_SPEED)
                throw new AssertionError("降挡超速");
            if (controller.requestedDirection() != 0) {
                if (gear.isShifting() || !gear.isClutched() || frame.sourceOpening(engine) <= 0)
                    throw new AssertionError("停车后给油仍需等待换挡");
                restarted |= frame.clutchImpulse(engine) > 0;
            } else {
                if (frame.sourceOpening(engine) != 0) throw new AssertionError("反拖期间意外给油");
                double available = gear.clutchCapacity(engine, frame.sourceStartOmega(engine), frame.sourceTorque(engine),
                        frame.stepSeconds(), 0, false);
                if (rollingShifts > 0 && frame.clutchImpulse(engine) < 0
                        && frame.requestedClutchLimit(engine) < available) softEngagement = true;
            }
        }

        /**
         * 主线程核对停车预选和再次给油共用的起步挡。
         * @param helper 断言所在的测试环境
         */
        void verifyParked(GameTestHelper helper) {
            if (error != null) throw new IllegalStateException(name, error);
            helper.assertTrue(softEngagement && rollingShifts > 0 && parkingShifts == 1 && mismatches == 0,
                    "反拖、停车预选或现挡回放不符");
            helper.assertTrue(gear.getCurrentGear() == gear.minPositiveGear && gear.isClutched(),
                    "应在给油前完成起步挡接合");
        }

        void verifyShifts(GameTestHelper helper) {
            MachineMax.LOGGER.info("P6a acceleration shifts={} resumed={} highest={} down={} sync={} rotor={} peakGear={} speed={} minHeight={} before={}",
                    shifts, resumed, highest, downshifts, peakSync, peakRotor, peakGear, peakForward, minHeight, beforeShifts);
            if (error != null) throw new IllegalStateException(name, error);
            helper.assertTrue(minHeight > 0 && peakForward > 8, "加速和制动期间应留在路面上");
            helper.assertTrue(resumed > downshifts && highest >= gear.minPositiveGear + 2, "持续油门下未完成两次升挡");
            helper.assertTrue(downshifts > 0 && resumed >= highest - gear.minPositiveGear + 1,
                    "高挡制动减速后重新加速未按建议完成降挡");
            helper.assertTrue(peakRotor < 1 && mismatches == 0, "升挡后超速或现挡重算不符");
        }

        void observeReverse(PowertrainFrame frame, double dt) {
            var main = (ITorqueProvider) source.system;
            double throttle = frame.sourceOpening(main);
            double boost = assist == null ? 0 : frame.sourceOpening(assist);
            if (assist != null)
                maxAssistSlip = Math.max(maxAssistSlip, Math.abs(frame.sourceOmega(main) - frame.sourceOmega(assist)));
            if (gear != null && gear.isShifting()) {
                ++interrupted;
                expectedOpen = (int) Math.ceil((gear.attr.staticAttribute.switchTime - 1e-7) / dt);
                if (throttle != 0 || boost != 0 || gear.isClutched() || frame.state(main) != State.OPEN)
                    throw new AssertionError(name + " 换向断流期间仍在驱动 " + throttle + "/" + boost);
            } else if (controller.requestedDirection() < 0 && frame.state(main) == State.READY) {
                if (gear != null && gear.engagedRatio() >= 0) throw new AssertionError(name + " 未挂入倒挡");
                if (reversing++ == 0) {
                    firstOpening = throttle;
                    assistOpening = boost;
                }
                reverseSpeed = Math.min(reverseSpeed, controller.speed);
                if (assist != null && (boost < 0 || frame.state(assist) != State.READY))
                    throw new AssertionError("共箱电机反向抵消倒挡或断开");
            } else if (controller.speed < -1 && controller.moveInput != null && controller.moveInput[2] > 0) {
                if (throttle != 0 || boost != 0 || gear != null && gear.engagedRatio() >= 0)
                    throw new AssertionError(name + " 高速反向给油应保持挡位并抑制驱动");
                inhibited++;
            }
        }

        void verifyReverse(GameTestHelper helper) {
            MachineMax.LOGGER.info("P6a reverse {} interrupted={}/{} drive={} opening={} assist={} speed={} inhibit={} shaftDelta={}",
                    name, interrupted, expectedOpen, reversing, firstOpening, assistOpening, reverseSpeed, inhibited, maxAssistSlip);
            if (error != null) throw new IllegalStateException(name, error);
            if (assist != null) helper.assertTrue(maxAssistSlip < 1e-6, "变速箱共轴转子不同步 " + maxAssistSlip);
            helper.assertTrue(interrupted == expectedOpen && (gear == null || interrupted > 0), name + " 断流步数错误");
            helper.assertTrue(reversing > 0 && (gear == null ? firstOpening < 0 : firstOpening > 0)
                    && (assist == null || assistOpening > 0), name + " 首个接合子步驱动方向错误");
            helper.assertTrue(reverseSpeed < -1 && inhibited > 0, name + " 未验证倒车后的高速换向抑制");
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
                helper.assertTrue(maxMotorSlip < 1e-6, "刚接电机存在滑差 " + maxMotorSlip);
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
