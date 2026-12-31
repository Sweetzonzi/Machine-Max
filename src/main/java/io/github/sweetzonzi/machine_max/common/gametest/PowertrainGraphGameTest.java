package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.common.mech.signal.WheelControlSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;


import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.bullet.PhysicsTickListener;
import com.jme3.bullet.CollisionSpace;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.*;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.*;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TransmissionSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring.key;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PowertrainGraphGameTest {
    private static final String BATCH = "mmPowertrainGraph";
    private static final ResourceLocation SOCKET = id("gametest_shaft_socket");
    private enum Layout { STANDARD, HYBRID, GEAR_CONFLICT, ELECTRIC, TWIN, SPLIT, CONFLICT }
    private static final ResourceLocation CROSS = id("gametest_cross_drive");
    private static final ResourceLocation OPEN = id("gametest_shaft_diff");

    private static ResourceLocation id(String name) {
        return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name);
    }

    private static RegularPart part(GameTestHelper helper, String name) {
        var type = PartDefinitions.regular(false).get(name.contains(":") ? ResourceLocation.parse(name) : id(name));
        return PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
    }

    @GameTest(template = "part_foundation", batch = BATCH)
    public static void stockR700UsesLocalSlots(GameTestHelper helper) {
        RegularPart chassis = part(helper, "r700_chassis");
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), chassis);
        try {
            var host = chassis.rootSubPart;
            var engine = host.findOwnSubsystem("subsystem.machine_max.engine");
            var box = host.findOwnSubsystem("subsystem.machine_max.gearbox");
            var wheel = host.findOwnSubsystem("subsystem.machine_max.back_wheel_driver");
            var entries = vehicle.getSubsystemController().powertrain().mounts();
            check(entries.size() == 4, "R700 应发布发动机、变速箱和两个轮端");
            var wiring = vehicle.getSubsystemController().powertrain();
            var drive = (IDriveAxle) wheel;
            var sources = wiring.sourcesOf(drive);
            check(sources.size() == 1 && sources.getFirst() == engine && sources == wiring.sourcesOf(drive),
                    "轮端反查应复用实际安装的发动机列表");
            check(wiring.gearboxesUpstreamOf(drive).equals(List.of(box))
                    && wiring.axlesOf((ITorqueProvider) engine).equals(List.of(drive)), "R700 正反向查轴");
            var foreign = new EngineSubsystem(host, engine.name, ((EngineSubsystem) engine).attr);
            check(wiring.axlesOf(foreign).isEmpty(), "同槽新实例不能命中安装快照");
            check(target(entries, engine).equals(key(box)), "原装发动机接线错误");
            check(target(entries, box).equals(key(wheel)), "原装变速箱接线错误");
        } finally {
            vehicle.onRemoveFromLevel(false);
        }
        helper.succeed();
    }

    private static Key target(List<PowertrainWiring.Mount> entries, AbstractSubsystem source) {
        return entries.stream().filter(e -> e.system == source).findFirst().orElseThrow()
                .outputs.getFirst().target;
    }

    /**
     * 主线程核验直驱电动车与单流履带车的开放差速器、轮端连接及双向查询。
     * @param helper 测试场景与断言入口
     */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void stockElectricAndTrackedOutputs(GameTestHelper helper) {
        for (String name : List.of("mini_ev_hull", "type59:type59_hull")) {
            boolean electric = name.equals("mini_ev_hull");
            var vehicle = new VehicleCore(helper.getLevel(), part(helper, name));
            try {
                var entries = vehicle.getSubsystemController().powertrain().mounts();
                var box = entries.stream().filter(e -> e.kind == Kind.DIFFERENTIAL).findFirst().orElseThrow();
                var source = entries.stream().filter(e -> e.kind == Kind.SOURCE).findFirst().orElseThrow();
                if (electric) check(source.system instanceof MotorSubsystem
                        && target(entries, source.system).equals(box.key), "Mini EV 电机接线错误");
                else {
                    var gear = entries.stream().filter(e -> e.kind == Kind.GEAR).findFirst().orElseThrow();
                    check(target(entries, source.system).equals(gear.key)
                            && target(entries, gear.system).equals(box.key), "单流履带车传动链断开");
                }
                Set<Key> driven = new HashSet<>();
                for (var edge : box.outputs) {
                    check(edge.state == State.READY && edge.ratio == (electric ? 8 : 1), "输出声明或速比丢失");
                    var wheel = entries.stream().filter(e -> e.key.equals(edge.target)).findFirst().orElseThrow();
                    check(wheel.hub != null && (electric ? wheel.system instanceof WheelDriverSubsystem
                            : wheel.system instanceof TrackDriverSubsystem), "实际轮端类型或连接器错误");
                    driven.add(wheel.key);
                    var wiring = vehicle.getSubsystemController().powertrain();
                    var axle = (IDriveAxle) wheel.system;
                    check(wiring.axleAt(wheel.hub) == axle && wiring.sourcesOf(axle).equals(List.of(source.system))
                            && wiring.axlesOf((ITorqueProvider) source.system).contains(axle), "轮履对象查询不对称");
                }
                check(driven.size() == 2, "左右驱动端未独立寻址");
            } finally {
                vehicle.onRemoveFromLevel(false);
            }
        }
        helper.succeed();
    }

    /**
     * 主线程检查存档单位、双精度和旋向。换用不同惯量时，按同一个角速度恢复。
     * @param helper 当前测试场景
     */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void signedShaftSpeedSurvivesReload(GameTestHelper helper) {
        var chassis = part(helper, "r700_chassis");
        try {
            var host = chassis.rootSubPart;
            var engine = (EngineSubsystem) host.findOwnSubsystem("subsystem.machine_max.engine");
            var attr = new MotorSubsystemAttr(id("small_motor"), "out", Map.of());
            check(engine.attr.staticAttribute.inertia != attr.staticAttribute.inertia, "夹具要求两种不同惯量");
            double initial = engine.getRotSpeed();
            var bad = new CompoundTag();
            bad.putDouble("shaft_omega", Double.NaN);
            engine.loadData(bad);
            check(engine.getRotSpeed() == initial, "非有限角速度污染初速");
            for (double omega : new double[]{-Math.PI, 0, 100 * Math.PI}) {
                var tag = new CompoundTag();
                tag.putDouble("shaft_omega", omega);
                engine.loadData(tag);
                var saved = engine.saveData(new CompoundTag());
                check(saved.contains("shaft_omega", Tag.TAG_DOUBLE) && saved.getDouble("shaft_omega") == omega
                        && engine.getRotSpeed() == omega, "发动机轴速精度或方向错误");
                var motor = new MotorSubsystem(host, "test_motor", attr);
                motor.loadData(saved);
                var roundTrip = motor.saveData(new CompoundTag());
                check(roundTrip.contains("shaft_omega", Tag.TAG_DOUBLE) && roundTrip.getDouble("shaft_omega") == omega
                        && motor.getRotSpeed() == omega, "电机轴速随惯量变化");
            }
        } finally {
            chassis.discardUnattached();
        }
        helper.succeed();
    }

    /**
     * 主线程或物理线程独立核算源轴角动量。
     * @param engine 夹具中的发动机
     * @return 惯量和轴速的乘积，单位 N·m·s
     */
    private static double momentum(EngineSubsystem engine) {
        return engine.attr.staticAttribute.inertia * engine.getRotSpeed();
    }

    /** 用屏障确定性地在 Bullet 已求解、物理线程尚未回读的窗口内发布新接线。 */
    // 并发握手要求主线程在隔离求解结束后立即发布，不能与占用服务端物理线程的万步测量同批。
    @GameTest(template = "part_foundation", batch = "mmPowertrainHandshake", timeoutTicks = 160)
    public static void concurrentHandshakeDiscardsOldFeedback(GameTestHelper helper) {
        var chassis = part(helper, "r700_chassis");
        var vehicle = new VehicleCore(helper.getLevel(), chassis);
        var owner = vehicle.getSubsystemController();
        var engine = (EngineSubsystem) chassis.rootSubPart.findOwnSubsystem("subsystem.machine_max.engine");
        var saved = new CompoundTag();
        saved.putDouble("shaft_omega", -Math.PI);
        engine.loadData(saved);
        double initial = -Math.PI * engine.attr.staticAttribute.inertia;
        var solved = new CompletableFuture<Void>();
        var published = new CompletableFuture<Void>();
        var done = new CompletableFuture<Void>();
        Thread.ofPlatform().name("MM GameTest isolated shaft").daemon().start(() -> {
            try {
                var space = new PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT);
                try (var world = new PowertrainWorld(space)) {
                    space.addCollisionObject(chassis.rootSubPart.body);
                    chassis.rootSubPart.body.setAngularVelocity(new Vector3f(1, 0, 0));
                    world.prepare(List.of(owner), Set.of());
                    world.drive(key(engine), 100, 0);
                    space.update(.01f, 0);
                    solved.complete(null);
                    published.orTimeout(5, TimeUnit.SECONDS).join();
                    world.finish();
                    check(world.reading(key(engine)) == null, "过期的图反馈泄漏到新代次");
                    near(momentum(engine) - initial, 1, "已交付的角冲量必须保留");
                    world.prepare(List.of(owner), Set.of());
                    step(space, world);
                    check(world.reading(key(engine)) != null, "下一物理步没有恢复");
                    near(world.reading(key(engine)).omega(), engine.getRotSpeed(), "车体自转混入源轴读数");
                    near(momentum(engine) - initial, 1, "重复积分了上一代命令");
                } finally {
                    space.destroy();
                    CollisionSpace.setLocalThreadPhysicsSpace(null);
                }
                done.complete(null);
            } catch (Throwable failure) {
                done.completeExceptionally(failure);
            }
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(solved.isDone() || done.isDone(), "等待独立物理世界"))
                .thenExecute(() -> {
                    owner.publishPowertrainWiring();
                    published.complete(null);
                })
                .thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待跨代读回"))
                .thenExecute(() -> {
                    try {
                        done.join();
                    } finally {
                        vehicle.onRemoveFromLevel(false);
                    }
                }).thenSucceed();
    }

    /** 车间台架以真实轮胎部件为安装体，部件、连接器、驱动、挂接和握手都走游戏路径。 */
    private static final class Rig {
        final List<RegularPart> parts = new ArrayList<>();
        final List<Pair<AdvancedConnector, SimpleConnector>> joints = new ArrayList<>();
        final VehicleCore vehicle;
        final EngineSubsystem engine;
        final MotorSubsystem assist;
        final GearboxSubsystem auxiliary;
        final GearboxSubsystem gear;
        final TransmissionSubsystem transfer, bridge;
        final WheelDriverSubsystem left, right;
        final Pair<AdvancedConnector, SimpleConnector> split, leftHub;

        final CrossDriveSubsystem cross;
        final EngineSubsystem secondary;
        final Layout layout;

        Rig(GameTestHelper helper) { this(helper, Layout.STANDARD); }

        Rig(GameTestHelper helper, Layout layout) {
            this.layout = layout;
            boolean hybrid = layout == Layout.HYBRID;
            boolean gearboxConflict = layout == Layout.GEAR_CONFLICT;
            boolean dual = layout != Layout.STANDARD && !hybrid && !gearboxConflict;
            boolean shared = layout == Layout.SPLIT;
            MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(CROSS,
                    io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CrossDriveSubsystemStaticAttr.CODEC
                            .codec().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                            {"drive_ratio":4,"steering_ratio":2,"drive_hold_torque":1200,"steering_hold_torque":300}
                            """)).getOrThrow());
            MMDynamicRes.CONNECTORS.put(SOCKET, ConnectorStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                    JsonParser.parseString("{\"type\":\"advanced\",\"direction\":\"xp\"}")).getOrThrow());
            MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(OPEN, TransmissionSubsystemStaticAttr.CODEC.codec()
                    .parse(JsonOps.INSTANCE, JsonParser.parseString("{\"mode\":\"open\"}")).getOrThrow());
            BlockPos base = helper.absolutePos(new BlockPos(1, 12, 1));
            for (int i = 0; i < 8; i++) {
                var p = part(helper, "r700_wheel");
                p.setTransform(new Transform().setTranslation(new Vector3f(base.getX(), base.getY(), base.getZ())));
                parts.add(p);
            }
            wire(0, "out", 1, "box");
            split = wire(1, "out", 2, "case");
            wire(2, "out", 3, shared ? "" : dual ? "diff#drive" : "diff");
            wire(3, "left", 4, "drive");
            wire(3, "right", 5, "drive");
            leftHub = wire(4, "hub", 6, "");
            wire(5, "hub", 7, "");
            engine = install(new EngineSubsystem(host(shared ? 3 : 0), "source",
                    new EngineSubsystemAttr(id("r700_engine"), shared ? "divider" : hybrid ? "merge" : "out", Map.of())));
            if (shared) install(new TransmissionSubsystem(host(3), "divider", new TransmissionSubsystemAttr(
                    id("locked_differential"), Map.of("box", 1f, "steer_box", 1f))));
            secondary = layout == Layout.TWIN ? install(new EngineSubsystem(host(3), "secondary",
                    new EngineSubsystemAttr(id("r700_engine"), "steer_box", Map.of()))) : null;
            if (dual) {
                assist = shared || secondary != null ? null : install(new MotorSubsystem(host(3), "assist",
                        new MotorSubsystemAttr(id("small_motor"), layout == Layout.CONFLICT ? "diff" : "diff#steering", Map.of())));
                auxiliary = assist != null ? null : install(new GearboxSubsystem(host(3), "steer_box",
                        new GearboxSubsystemAttr(id("r700_gearbox"), "diff#steering", Map.of(), Map.of())));
                if (auxiliary != null) auxiliary.setClutched(true);
            } else if (gearboxConflict) {
                assist = install(new MotorSubsystem(host(1), "assist",
                        new MotorSubsystemAttr(id("small_motor"), "box", Map.of())));
                auxiliary = null;
            } else if (hybrid) {
                install(new TransmissionSubsystem(host(0), "merge",
                        new TransmissionSubsystemAttr(OPEN, Map.of("out", 1f))));
                assist = install(new MotorSubsystem(host(0), "assist",
                        new MotorSubsystemAttr(id("small_motor"), "aux", Map.of())));
                auxiliary = install(new GearboxSubsystem(host(0), "aux",
                        new GearboxSubsystemAttr(id("r700_gearbox"), "merge", Map.of(), Map.of())));
                auxiliary.setClutched(true);
            } else {
                assist = null;
                auxiliary = null;
            }
            gear = install(new GearboxSubsystem(host(shared ? 3 : 1), "box",
                    new GearboxSubsystemAttr(id("r700_gearbox"), shared ? "diff" : "out", Map.of(), Map.of())));
            gear.setClutched(true);
            transfer = install(new TransmissionSubsystem(host(2), "case",
                    new TransmissionSubsystemAttr(OPEN, Map.of("out", 1f))));
            cross = dual ? install(new CrossDriveSubsystem(host(3), "diff",
                    new CrossDriveSubsystemAttr(CROSS, "left", "right"))) : null;
            bridge = dual ? null : install(new TransmissionSubsystem(host(3), "diff",
                    new TransmissionSubsystemAttr(OPEN, Map.of("left", 1f, "right", 1f))));
            left = driver(4);
            right = driver(5);
            vehicle = new VehicleCore(helper.getLevel(), parts.getFirst());
            for (int i = 1; i < parts.size(); ++i) vehicle.addPart(parts.get(i));
            for (var pair : joints) check(vehicle.attachConnector(pair.getFirst(), pair.getSecond(), null),
                    "挂接失败 " + pair.getFirst().name);
            vehicle.getSubsystemController().onVehicleStructureChanged();
            var entries = vehicle.getSubsystemController().powertrain().mounts();
            if (dual || gearboxConflict) return;
            var merge = hybrid ? host(0).findOwnSubsystem("merge") : null;
            check(entries.size() == (hybrid ? 9 : 6)
                    && target(entries, engine).equals(key(hybrid ? merge : gear))
                    && (!hybrid || target(entries, merge).equals(key(gear)) && target(entries, auxiliary).equals(key(merge)))
                    && target(entries, gear).equals(key(transfer)) && target(entries, transfer).equals(key(bridge)),
                    "跨部件动力路径错误");
            var outputs = entries.stream().filter(e -> e.system == bridge).findFirst().orElseThrow().outputs;
            check(outputs.getFirst().target.equals(key(left))
                    && outputs.getLast().target.equals(key(right)), "同名轮端串线");
        }

        private SubPart host(int i) { return parts.get(i).rootSubPart; }

        private static <T extends AbstractSubsystem> T install(T system) {
            system.getSubPart().installSubsystem(system.name, system);
            return system;
        }

        private WheelDriverSubsystem driver(int i) {
            return install(new WheelDriverSubsystem(host(i), "drive",
                    new WheelDriverSubsystemAttr(id("r700_back_wheel_driver"), "hub", Map.of(), Map.of())));
        }

        void disableContacts() {
            for (var part : parts) part.rootSubPart.body.setContactResponse(false);
        }

        private Pair<AdvancedConnector, SimpleConnector> wire(int from, String slot, int to, String target) {
            var out = new ConnectorAttr("fixture", SOCKET, null, "", Map.of(), Map.of(), false);
            var in = new ConnectorAttr("fixture", SOCKET, null, target, Map.of(), Map.of(), false);
            var a = new AdvancedConnector(slot, out, host(from), new Transform());
            var b = new SimpleConnector("in", in, host(to), new Transform());
            host(from).connectors.put(slot, a);
            host(to).connectors.put("in", b);
            var pair = Pair.of(a, b);
            joints.add(pair);
            return pair;
        }

        void shutdown() {
            Set<VehicleCore> remaining = new LinkedHashSet<>();
            for (var p : parts) if (p.assembly instanceof VehicleCore v) remaining.add(v);
            for (var v : remaining) {
                if (ObjectManager.isVehicleRegistered(v)) ObjectManager.removeVehicle(v, false);
                else if (!v.isRemoved) v.onRemoveFromLevel(false);
            }
            MMDynamicRes.CONNECTORS.remove(SOCKET);
            MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.remove(OPEN);
            MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.remove(CROSS);
        }

        void detach(Pair<AdvancedConnector, SimpleConnector> pair) {
            vehicle.detachConnections(List.of(Pair.of((AbstractConnector) pair.getFirst(), pair.getSecond())), Map.of());
        }

        void rejoin(Pair<AdvancedConnector, SimpleConnector> pair, int donorPart) {
            var donor = (VehicleCore) host(donorPart).part.assembly;
            check(vehicle.attachConnector(pair.getFirst(), pair.getSecond(), null), "重新合车失败");
            check(host(donorPart).part.assembly == vehicle && donor.getSubsystemController().powertrain()
                    .mounts().isEmpty() && !ObjectManager.isVehicleRegistered(donor), "合车后残留供体");
        }
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void brokenRepairedAndUnboundShaft(GameTestHelper helper) {
        runRig(helper, Layout.STANDARD);
    }

    @GameTest(template = "part_foundation", batch = "mmPowertrainHybrid", timeoutTicks = 160)
    public static void mergedSourcesShareBoxAndWheelLimits(GameTestHelper helper) {
        runRig(helper, Layout.HYBRID);
    }

    /**
     * 主线程搭建跨件发动机与本地电机直接争用同一变速箱的夹具，物理线程核对两条边。
     * @param helper 当前测试场景
     */
    @GameTest(template = "part_foundation", batch = "mmGearConflict", timeoutTicks = 160)
    public static void gearboxRejectsTwoDirectSources(GameTestHelper helper) { runRig(helper, Layout.GEAR_CONFLICT); }

    @GameTest(template = "part_foundation", batch = "mmCrossMotor", timeoutTicks = 160)
    public static void crossDriveWithMotor(GameTestHelper helper) { runRig(helper, Layout.ELECTRIC); }

    @GameTest(template = "part_foundation", batch = "mmCrossTwin", timeoutTicks = 160)
    public static void crossDriveWithTwoEngines(GameTestHelper helper) { runRig(helper, Layout.TWIN); }

    @GameTest(template = "part_foundation", batch = "mmCrossSplit", timeoutTicks = 160)
    public static void crossDriveWithSingleEngine(GameTestHelper helper) { runRig(helper, Layout.SPLIT); }

    @GameTest(template = "part_foundation", batch = "mmCrossConflict", timeoutTicks = 160)
    public static void crossDriveDetectsDefaultAliasConflict(GameTestHelper helper) { runRig(helper, Layout.CONFLICT); }

    private static void runRig(GameTestHelper helper, Layout layout) {
        var rig = new Rig(helper, layout);
        var result = new CompletableFuture<Void>();
        rig.host(0).getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            var previous = CollisionSpace.getCollisionSpace();
            try {
                var space = new PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT);
                try {
                    space.setGravity(new Vector3f());
                    rig.disableContacts();
                    for (var p : rig.parts) space.addCollisionObject(p.rootSubPart.body);
                    for (var pair : rig.joints) space.addJoint(pair.getFirst().joint);
                    for (var driver : List.of(rig.left, rig.right)) freeAxle(driver);
                    try (var world = new PowertrainWorld(space)) {
                        if (layout == Layout.GEAR_CONFLICT) {
                            var owner = rig.vehicle.getSubsystemController();
                            world.prepare(List.of(owner), Set.of());
                            step(space, world);
                            var frame = world.lastSolved(owner);
                            check(frame.edgeState(rig.engine) == State.INVALID, "变速箱冲突时跨件输入未隔离");
                            check(frame.edgeState(rig.assist) == State.INVALID, "变速箱冲突时本地输入未隔离");
                            check(owner.powertrain().sourcesOf(rig.gear).isEmpty(), "冲突输入混入变速箱上游查询");
                        } else if (rig.cross != null) exerciseCross(rig, space, world);
                        else if (layout == Layout.HYBRID) exerciseHybrid(rig, space, world);
                        else {
                            exercise(rig, space, world);
                            measureSteadyState(rig, space, world);
                        checkReengagement(rig, space, world);
                        }
                    }
                } finally {
                    space.destroy();
                }
                result.complete(null);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            } finally {
                CollisionSpace.setLocalThreadPhysicsSpace(previous);
            }
            return null;
        });
        helper.startSequence().thenWaitUntil(() ->
                helper.assertTrue(result.isDone(), "等待物理线程完成动力图台架")).thenExecute(() -> {
            try {
                result.join();
                var saved = rig.engine.saveData(new CompoundTag());
                var restored = new EngineSubsystem(rig.host(0), "restored", rig.engine.attr);
                restored.loadData(saved);
                check(saved.contains("shaft_omega", Tag.TAG_DOUBLE)
                        && restored.getRotSpeed() == rig.engine.getRotSpeed(), "转子存卸载");
            } catch (CompletionException error) {
                MachineMax.LOGGER.error("动力图台架失败", error.getCause());
                helper.fail(error.getCause().toString());
            } finally {
                rig.shutdown();
            }
        }).thenSucceed();
    }

    /** 在离合分开的最后一步外力拖快车轮，下一步必须重新检查同步转速。 */
    private static void checkReengagement(Rig rig, PhysicsSpace space, PowertrainWorld world) {
        var box = rig.gear;
        var owners = List.of(rig.vehicle.getSubsystemController());
        box.manualShift(true);
        int selected = box.getCurrentGear();
        int steps = (int) Math.ceil((box.attr.staticAttribute.switchTime - 1e-7) / .01);
        for (int i = 0; i < steps; i++) {
            world.submitVehicles(owners, .01f);
            check(box.isShifting() && !box.isClutched(), "离合提前接合 " + i + "/" + steps);
            step(space, world);
        }
        for (var wheel : List.of(rig.left, rig.right)) {
            var joint = wheel.connector.joint;
            joint.getBodyA().setAngularVelocity(new Vector3f());
            joint.getBodyB().setAngularVelocity(joint.getAxis(0, new Vector3f()).multLocal(200));
        }
        world.submitVehicles(owners, .01f);
        check(!box.isShifting() && box.isProtectionOpen() && !box.isClutched()
                && box.getCurrentGear() == selected, "外力反拖超速时应阻止重新接合并保持手选挡");
        step(space, world);
        for (var part : rig.parts) part.rootSubPart.body.setAngularVelocity(new Vector3f());
        world.submitVehicles(owners, .01f);
        check(box.isClutched() && !box.isProtectionOpen() && !box.permitsAutomaticShift(), "反拖结束后应恢复手选挡");
        step(space, world);
        box.setClutched(false);
        box.manualShift(false);
        world.submitVehicles(owners, .01f);
        check(!box.isShifting() && !box.isClutched() && box.getCurrentGear() == selected - 1, "踩离合换挡应立即选挡并保持分离");
        step(space, world);
        box.setClutched(true);
        world.submitVehicles(owners, .01f);
        check(box.isClutched(), "安全时松开踏板未恢复传动");
        step(space, world);
        MachineMax.LOGGER.info("P6a reengagement interrupted={} overspeedHeld=true restored=true", steps);
    }

    /** 物理线程对真实接线和滚动关节直接施加台架命令。
     * @param rig 独立测试装配体
     * @param space 双精度物理世界
     * @param world 当前动力图
     */
    private static void exerciseCross(Rig rig, PhysicsSpace space, PowertrainWorld world) {
        var owner = rig.vehicle.getSubsystemController();
        var owners = List.of(owner);
        var wiring = owner.powertrain();
        var drive = CrossDriveSubsystem.Input.DRIVE;
        var steer = CrossDriveSubsystem.Input.STEERING;
        if (rig.layout == Layout.CONFLICT) {
            world.prepare(owners, Set.of());
            step(space, world);
            var frame = world.lastSolved(owner);
            check(frame.edgeState(rig.assist) == State.INVALID && frame.edgeState(rig.transfer, "out") == State.INVALID,
                    "默认与显式行驶输入冲突时必须同时拒绝");
            return;
        }
        check(wiring.sourcesOf(rig.cross, drive).equals(List.of(rig.engine)), "行驶轴来源错误");
        check(wiring.sourcesOf(rig.cross, steer).equals(List.of(rig.assist != null ? rig.assist
                : rig.secondary != null ? rig.secondary : rig.engine)), "转向轴来源错误");
        for (var box : new GearboxSubsystem[]{rig.gear, rig.auxiliary}) if (box != null) {
            for (int i = 0; i < 500 && box.isShifting(); i++) box.onPrePhysicsTick();
            check(box.engagedRatio() != 0, "双流台架箱未接合");
        }
        boolean shared = rig.layout == Layout.SPLIT;
        var engine = key(rig.engine);
        var steering = new Key(key(rig.cross).part(), key(rig.cross).subPart(), rig.cross.name, true);
        for (int i = 0; i < 12; i++) {
            if (i == 5 && rig.auxiliary != null) rig.auxiliary.setClutched(false);
            var cuts = i == 9 ? Set.of(new Outlet(key(rig.cross), "left")) : Set.<Outlet>of();
            world.prepare(owners, cuts);
            double before = momentum(rig.engine);
            world.drive(engine, 120, 40);
            if (rig.assist != null) world.drive(key(rig.assist), -25, 0);
            if (rig.secondary != null) world.drive(key(rig.secondary), 60, 15);
            if (shared) {
                world.limit(new Actuator(key(rig.gear), ""), 40);
                world.limit(new Actuator(key(rig.auxiliary), ""), 15);
            }
            if (i >= 5) world.limit(new Actuator(steering, ""), 300);
            if (i == 7) rig.host(6).body.applyTorqueImpulse(new Vector3f(-8, 0, 0));
            step(space, world);
            var frame = world.lastSolved(owner);
            near(momentum(rig.engine) - before, 1.2 - frame.clutchImpulse(rig.engine), "曲轴冲量收支");
            double d = frame.inputImpulse(rig.cross, drive), s = frame.inputImpulse(rig.cross, steer);
            if (i == 9) {
                check(Double.isNaN(d) && Double.isNaN(s), "输出断轴后双流箱仍交付");
                near(frame.driveImpulse(rig.right), 0, "断轴残留");
                continue;
            }
            var l = frame.axleOmega(rig.left);
            var r = frame.axleOmega(rig.right);
            near(frame.boxInputOmega(rig.cross, drive), 2 * (l + r), "行驶轴速");
            near(frame.boxInputOmega(rig.cross, steer), r - l, "转向轴速");
            near(frame.driveImpulse(rig.left), 2 * d - s, "左侧转置交付");
            near(frame.driveImpulse(rig.right), 2 * d + s, "右侧转置交付");
            near(frame.holdCapacity(rig.cross, steer), i >= 5 ? 300 : 0, "转向保持容量");
            double power = frame.boxInputOmega(rig.cross, drive) * d + frame.boxInputOmega(rig.cross, steer) * s;
            near(power, l * frame.driveImpulse(rig.left) + r * frame.driveImpulse(rig.right), "双流端口功率方向");
            if (i == 0) check(Math.abs(d) > 1e-6 && Math.abs(s) > 1e-6, "双轴应同时传递");
            if (shared) near(frame.clutchImpulse(rig.engine),
                    frame.inputImpulse(rig.gear) + frame.inputImpulse(rig.auxiliary), "单机双离合反力合计");
            if (i >= 5 && rig.auxiliary != null) near(s, frame.holdImpulse(rig.cross, steer), "转向离合分离");
            check(Math.abs(frame.holdImpulse(rig.cross, steer)) <= (i >= 5 ? 3.000001 : 0), "保持容量超限");
        }
        var brake = rig.cross.getSignalChannel("cross_control",
                io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins.DRIVE_HOLD);
        brake.put(rig.cross, true);
        rig.gear.setClutched(false);
        rig.host(6).body.applyTorqueImpulse(new Vector3f(20, 0, 0));
        world.submitVehicles(owners, .01f);
        step(space, world);
        var frame = world.lastSolved(owner);
        double hold = frame.holdImpulse(rig.cross, drive);
        check(Math.abs(hold) > 1e-7 && Math.abs(hold) <= 12.000001, "行驶保持引脚未提交有效容量");
        near(frame.inputImpulse(rig.cross, drive), hold, "行驶轴分离后只应接收保持反力");
        brake.remove(rig.cross);
        world.submitVehicles(owners, .01f);
        step(space, world);
        near(frame.holdImpulse(rig.cross, drive), 0, "保持请求释放后残留制动");
        near(frame.holdCapacity(rig.cross, drive), 0, "行驶保持容量未清空");
        if (rig.auxiliary != null) rig.auxiliary.setClutched(true);
        measureSteadyState(rig, space, world);
    }

    private static void exerciseHybrid(Rig rig, PhysicsSpace space, PowertrainWorld world) {
        var owner = rig.vehicle.getSubsystemController();
        var wiring = owner.powertrain();
        var owners = List.of(owner);
        var sources = wiring.sourcesOf(rig.left);
        check(sources.size() == 2 && sources.contains(rig.engine) && sources.contains(rig.assist)
                && wiring.sourcesOf(rig.gear).equals(sources), "共箱两源查询");
        check(wiring.sourcesOf(rig.auxiliary).equals(List.of(rig.assist))
                && wiring.affectedSources(rig.auxiliary).equals(sources), "副箱上游与关联源混淆");
        check(wiring.gearboxesUpstreamOf(rig.right).size() == 2, "轮端应可见主副箱");
        for (var box : List.of(rig.gear, rig.auxiliary)) {
            for (int i = 0; i < 500 && box.isShifting(); i++) box.onPrePhysicsTick();
            check(box.engagedRatio() != 0, "主副箱未接合");
        }
        double direct = rig.gear.engagedRatio() * .5;
        double viaAux = direct * rig.auxiliary.engagedRatio();
        world.prepare(owners, Set.of());
        world.drive(key(rig.engine), 120, 45);
        world.drive(key(rig.assist), -70, 20);
        step(space, world);
        var frame = world.lastSolved(owner);
        near(frame.gain(rig.engine, rig.left), direct, "主箱源增益");
        near(frame.gain(rig.assist, rig.left), viaAux, "副箱源增益");
        for (var axle : List.of(rig.left, rig.right)) {
            double a = frame.driveImpulseFrom(rig.engine, axle);
            double b = frame.driveImpulseFrom(rig.assist, axle);
            check(a * b < 0, "相向驱动必须保留符号");
            near(a, -direct * world.reading(key(rig.engine)).impulse(), "主源反力");
            near(b, -viaAux * world.reading(key(rig.assist)).impulse(), "副源反力");
            near(a + b + frame.lockTransfer(axle) - frame.brakeImpulse(axle),
                    world.reading(key(axle)).impulse(), "轮端净实交冲量分解");
        }

        world.setShiftPreviewEnabled(true);
        for (int i = 0; i < 10; i++) {
            world.submitVehicles(owners, .01f);
            step(space, world);
            var preview = frame.preview(rig.assist);
            check(preview != null && preview == frame.preview(rig.gear) && preview == frame.preview(rig.left)
                    && preview.reason() == ShiftPreview.Reason.NO_DRIVE, "共箱现挡旁路应完成重算后等待驾驶员");
            near(preview.maxGainError(), 0, "共箱增益复算");
            near(preview.maxTorqueError(), 0, "共箱两源源矩复算");
            near(preview.maxCapacityError(), 0, "共箱轮端限矩复算");
        }

        rig.auxiliary.setClutched(false);
        world.prepare(owners, Set.of());
        world.drive(key(rig.engine), 80, 20);
        world.drive(key(rig.assist), 80, 20);
        step(space, world);
        check(frame.preview(rig.assist) == null && frame.coupled(rig.engine, rig.left)
                && !frame.coupled(rig.assist, rig.left), "副箱分离不应切断并联动力");
        near(frame.driveImpulseFrom(rig.assist, rig.left), 0, "副箱分离仍在传力");
        near(frame.gain(rig.engine, rig.left), direct, "主箱独立传力");

        rig.auxiliary.setClutched(true);
        rig.engine.getSignalChannel(rig.engine.getAcceptedChannels().getFirst(), SignalPins.THROTTLE)
                .put(rig.engine, .35f);
        rig.assist.getSignalChannel(rig.assist.getAcceptedChannels().getFirst(), SignalPins.THROTTLE)
                .put(rig.engine, .45f);
        rig.auxiliary.manualShift(true);
        world.submitVehicles(owners, .01f);
        step(space, world);
        near(frame.sourceOpening(rig.engine), .35, "独立分支换挡不得切断主源");
        near(frame.sourceOpening(rig.assist), 0, "副箱换挡时电机未断矩");
        rig.gear.manualShift(true);
        world.submitVehicles(owners, .01f);
        step(space, world);
        near(frame.sourceOpening(rig.engine), 0, "共箱换挡时发动机未断油");
        near(frame.sourceOpening(rig.assist), 0, "共箱换挡时电机未断矩");
    }

    // 夹具在独立世界中执行，线程计数按提交、Bullet 步进和读回分别采集。
    private static void measureSteadyState(Rig rig, PhysicsSpace space, PowertrainWorld world) {
        if (!(java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean meter)
                || !meter.isThreadAllocatedMemorySupported() || !meter.isThreadAllocatedMemoryEnabled()) return;
        rig.gear.setClutched(true);
        var owners = List.of(rig.vehicle.getSubsystemController());
        Set<Outlet> cuts = Set.of();
        var source = key(rig.engine);
        // 单机刚性分流有两副独立离合，选行驶支路的传力行采样。
        boolean split = rig.layout == Layout.SPLIT;
        var clutch = new Actuator(split ? key(rig.gear) : source, "");
        var left = key(rig.left);
        var brake = new Actuator(left, "");
        final int count = 4096;
        world.prepare(owners, cuts);
        step(space, world);
        var engine = world.shaft(source);
        var axle = world.shaft(left);
        long submit = 0, solve = 0, read = 0;
        int clean = 0, longest = 0;
        long generation = axle.generation();
        double sum = 0;
        for (int i = -count; i < count * 2; i++) {
            long start = meter.getCurrentThreadAllocatedBytes();
            double torque = (i & 1) == 0 ? 1 : -1;
            if (i < count) {
                world.prepare(owners, cuts);
                world.drive(source, torque, 30);
                world.limit(brake, 2);
            } else {
                world.prepare();
                engine.drive(torque, 30);
                axle.brake(2);
            }
            if (split) world.limit(clutch, 30);
            long prepared = meter.getCurrentThreadAllocatedBytes();
            space.update(.01f, 0);
            long stepped = meter.getCurrentThreadAllocatedBytes();
            world.finish();
            var wheel = world.reading(left);
            sum += wheel.omega() + world.impulse(clutch);
            long finished = meter.getCurrentThreadAllocatedBytes();
            if (i < 0) continue;
            check(wheel == axle && engine == world.shaft(source), "稳定工况的轴句柄失效");
            check(generation == wheel.generation(), "稳定工况发生重挂");
            submit += prepared - start;
            solve += stepped - prepared;
            read += finished - stepped;
            clean = prepared == start && finished == stepped ? clean + 1 : 0;
            longest = Math.max(longest, clean);
            if (i == count - 1 || i == count * 2 - 1) {
                MachineMax.LOGGER.info("P3 allocation mode={} steps={} prepare={} step={} read={} bytes cleanRun={} layout={}",
                        i < count ? "key" : "shaft", count, submit, solve, read, longest, rig.layout);
                // 要求存在连续的零分配区间，同时保留整个窗口的实测值以识别偶发分配。
                check(longest >= 256, "稳态动力图无法连续 256 步无分配提交及读回");
                submit = solve = read = 0;
                clean = longest = 0;
            }
        }
        check(Double.isFinite(sum), "稳态轴速或冲量无效");
        // 实车提交路径，包含信号读取、调速器、离合和轮端制动控制。
        submit = solve = read = 0;
        clean = longest = 0;
        rig.engine.getSignalChannel(rig.engine.getAcceptedChannels().getFirst(), SignalPins.THROTTLE)
                .put(rig.engine, .25f);
        for (var wheel : List.of(rig.left, rig.right))
            wheel.getSignalChannel(wheel.getAcceptedChannels().getFirst(), SignalPins.WHEEL_CONTROL)
                    .put(rig.engine, new WheelControlSignal(.1f, 0, 0));
        world.setShiftPreviewEnabled(true);
        for (int i = -1024; i < 1024; ++i) {
            long start = meter.getCurrentThreadAllocatedBytes();
            world.submitVehicles(owners, .01f);
            long sent = meter.getCurrentThreadAllocatedBytes();
            space.update(.01f, 0);
            long stepped = meter.getCurrentThreadAllocatedBytes();
            world.finish();
            long end = meter.getCurrentThreadAllocatedBytes();
            if (i < 0) continue;
            submit += sent - start;
            solve += stepped - sent;
            read += end - stepped;
            clean = start == sent && end == stepped ? clean + 1 : 0;
            longest = Math.max(longest, clean);
            check(engine.valid() && axle.valid() && axle.generation() == generation, "实际子系统提交时出现重挂");
            var preview = world.lastSolved(owners.getFirst()).preview(rig.engine);
            check(preview != null && preview.reason() != ShiftPreview.Reason.REPLAY_MISMATCH,
                    "旁路现挡重算与实际提交不一致");
        }
        MachineMax.LOGGER.info("P4 allocation steps=1024 submit={} step={} read={} bytes cleanRun={} layout={}",
                submit, solve, read, longest, rig.layout);
        check(longest >= 256, "实际驱动和制动信号下应连续 256 步零分配提交及读回");
    }

    private static void freeAxle(WheelDriverSubsystem driver) {
        var joint = driver.connector.joint;
        if (joint == null) return;
        joint.getRotationMotor(0).setMotorEnabled(false);
        joint.set(MotorParam.LowerLimit, 3, 1f);
        joint.set(MotorParam.UpperLimit, 3, -1f);
    }

    private static void exercise(Rig rig, PhysicsSpace space, PowertrainWorld world) {
        var owner = rig.vehicle.getSubsystemController();
        var owners = List.of(owner);
        var source = key(rig.engine);
        var left = key(rig.left);
        var right = key(rig.right);
        var diff = key(rig.bridge);
        var cut = new HashSet<>(Set.of(new Outlet(diff, "left")));
        // 原装变速箱构造时曾切挡，接合信号不能跳过换挡窗口。
        if (rig.gear.isShifting()) {
            world.prepare(owners, Set.of());
            check(world.states().get(source) == State.OPEN, "换挡期间仍传力");
            step(space, world);
            for (int i = 0; i < 500 && rig.gear.isShifting(); ++i) rig.gear.onPrePhysicsTick();
        }
        int index = rig.gear.getCurrentGear();
        double ratio = rig.gear.gearRatios[index];
        rig.gear.gearRatios[index] = 0;
        world.prepare(owners, Set.of());
        check(world.states().get(source) == State.OPEN, "空挡应断开动力通路");
        double free = momentum(rig.engine);
        world.drive(source, 80, 50);
        step(space, world);
        near(momentum(rig.engine) - free, 80 * (double) .01f, "空挡下转子应自由升速");
        near(world.reading(left).impulse(), 0, "空挡左轮收到驱动冲量");
        near(world.reading(right).impulse(), 0, "空挡右轮收到驱动冲量");
        ITorqueProvider provider = rig.engine;
        var freeFrame = world.lastSolved(owner);
        check(freeFrame.valid(provider) && freeFrame.state(provider) == State.OPEN
                && Double.isNaN(freeFrame.sourceSlip(provider)) && !freeFrame.coupled(provider, rig.left),
                "空挡转子和滑差有效性");
        near(freeFrame.boxOutputOmega(rig.gear), world.reading(diff).omega(), "空挡仍可查询下游轴速");
        near(freeFrame.driveImpulseFrom(provider, rig.left), 0, "空挡传递项");
        long freeStep = freeFrame.worldStep();

        rig.gear.gearRatios[index] = ratio;
        world.prepare(owners, Set.of());
        check(world.states().get(source) == State.READY, "完整传动不可用 " + world.states());
        world.drive(source, 80, 50);
        step(space, world);
        double delivered = world.reading(left).impulse();
        check(Math.abs(delivered) > 1e-7, "无地面接触的轮端仍须获得冲量");
        near(delivered, world.reading(right).impulse(), "开差等扭矩");
        near(delivered * 2, world.reading(diff).impulse(), "差速器输入冲量");
        var frame = world.lastSolved(owner);
        check(frame.worldStep() == freeStep + 1 && frame.coupled(provider, rig.left)
                && frame.transmitting(provider, rig.left, 1e-8), "源必须接通并传力");
        near(frame.gain(provider, rig.left), ratio / 2, "开差源轮增益");
        near(frame.sourceSyncOmega(provider), frame.boxInputOmega(rig.gear), "源同步端速");
        near(frame.sourceSlip(rig.engine), frame.sourceOmega(provider)
                - ratio * (frame.axleOmega(rig.left) + frame.axleOmega(rig.right)) * .5, "源离合滑差");
        near(frame.driveImpulseFrom(provider, rig.left), delivered, "直接冲量");
        near(frame.clutchImpulse(provider), -world.reading(source).impulse(), "源离合正号约定");
        near(frame.driveImpulse(rig.left), frame.driveImpulseFrom(provider, rig.left)
                + frame.lockTransfer(rig.left), "驱动冲量分解");
        near(frame.clutchLimit(rig.engine), 50, "源离合容量");
        near(frame.lockImpulse(rig.bridge, "right"), 0, "开放差速器限滑行");
        near(world.impulse(new Actuator(source, "")) * rig.gear.gearRatios[rig.gear.getCurrentGear()],
                delivered * 2, "变速箱反算");
        double before = momentum(rig.engine);
        rig.host(0).body.setAngularFactor(new Vector3f());
        world.prepare(owners, Set.of());
        check(world.states().get(source) == State.WAITING, "地形钉住期间应暂停源绑定");
        near(world.lastSolved(owner).driveImpulseFrom(provider, rig.left), delivered, "prepare 清空了冻结读数");
        world.drive(source, 80, 50);
        step(space, world);
        check(world.reading(source) == null, "冻结源不能读出本步有效结果");
        near(before, momentum(rig.engine), "冻结期间不应积累动力矩");
        rig.host(0).body.setAngularFactor(new Vector3f(1, 1, 1));
        world.prepare(owners, cut);
        check(world.states().get(source) == State.BROKEN && world.reading(left) == null, "断轴后残留绑定或读数");
        world.drive(source, 80, 50);
        world.limit(new Actuator(left, ""), 10);
        step(space, world);
        near(0, world.reading(right).impulse(), "断轴后开差另一端仍有驱动");
        check(frame.edgeState(rig.bridge, "left") == State.BROKEN
                && frame.edgeState(rig.bridge, "right") == State.READY, "断轴槽位");
        near(frame.driveImpulse(rig.left), 0, "制动误计驱动");
        near(frame.netImpulse(rig.left), -frame.brakeImpulse(rig.left), "制动行符号");
        check(Math.abs(world.reading(left).impulse()) > 1e-8, "断轴后制动行丢失");
        near(before + 80 * (double) .01f, momentum(rig.engine), "断轴时转子丢失或重复施力");
        long freeGeneration = world.reading(source).generation();
        cut.clear();
        world.prepare(cut);
        check(world.states().get(source) == State.READY, "原地修复断轴未恢复接线");
        step(space, world);
        check(world.reading(source).generation() > freeGeneration, "修复后仍绑定自由转子图");
        var joint = rig.left.connector.joint;
        space.removeJoint(joint);
        world.prepare(owners, Set.of());
        check(world.states().get(source) == State.WAITING, "临时失绑应等待");
        step(space, world);
        check(world.reading(left) == null, "已摘关节不能读回旧冲量");
        near(0, world.reading(right).impulse(), "失绑后单侧残留传力");
        space.addJoint(joint);
        world.prepare(owners, Set.of());
        world.drive(source, 80, 20);
        step(space, world);
        check(Math.abs(world.reading(left).impulse()) > 1e-8, "关节恢复后未重新绑定");
        near(world.reading(left).impulse(), world.reading(right).impulse(), "恢复开差");
        var rotorControl = new Actuator(source, "");
        Shaft rotor = world.reading(source);
        long generation = rotor.generation();
        world.prepare(owners, Set.of());
        check(!rotor.valid() && Double.isNaN(world.impulse(rotorControl)), "步前不能读到上一子步的结果");
        step(space, world);
        check(rotor.valid() && world.reading(source) == rotor, "稳定安装应继续使用原轴对象");
        check(world.reading(source).generation() == generation, "相同接线不应重装图");
        near(0, world.reading(right).impulse(), "上一子步的控制命令泄漏");
        rig.gear.setClutched(false);
        world.prepare(owners, Set.of());
        check(world.states().get(source) == State.OPEN, "离合器分离后仍传力");
        step(space, world);
        near(0, world.reading(right).impulse(), "离合打开后的轴冲量");
        before = momentum(rig.engine);
        world.prepare(List.of(), Set.of());
        step(space, world);
        check(world.states().isEmpty() && world.reading(source) == null && !rotor.valid(), "卸载后仍然绑定");
        check(world.lastSolved(owner) == null && !frame.valid(provider)
                && Double.isNaN(frame.gain(provider, rig.left)), "卸载后快照失效");
        world.prepare(owners, Set.of());
        step(space, world);
        near(before, momentum(rig.engine), "卸载重挂时转子重置");

        var steering = rig.left.connector.joint.getRotationMotor(1);
        steering.setMotorEnabled(true);
        steering.set(MotorParam.TargetVelocity, 1f);
        rig.left.setActive(false);
        world.submitVehicles(owners, .01f);
        step(space, world);
        check(world.reading(left) == null, "停用轮驱时滚动轴应退出动力图");
        near(steering.get(MotorParam.TargetVelocity), 0, "轮驱退出动力图时转向伺服残留了目标速度");
        rig.left.setActive(true);
        world.submitVehicles(owners, .01f);
        step(space, world);
        check(world.reading(left) != null, "重新启用轮驱后未重挂滚动轴");
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 180)
    public static void splitAndMergeWhileDriving(GameTestHelper helper) {
        var rig = new Rig(helper);
        rig.host(0).getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            rig.disableContacts();
            freeAxle(rig.left);
            freeAxle(rig.right);
            return null;
        });
        helper.assertTrue(ObjectManager.addVehicle(rig.vehicle), "测试车登记失败");
        var live = new Live(rig);
        helper.runAtTickTime(170, () -> {
            live.stop();
            rig.shutdown();
        });
        var sequence = helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.canInteractWithVehicle(rig.vehicle), "等待挂入"))
                .thenExecute(live::start)
                .thenWaitUntil(() -> live.await(helper, 0));
        for (int i = 0; i < 3; ++i) {
            int first = 4 * i + 1;
            sequence.thenExecute(() -> {
                        rig.detach(rig.split);
                        var split = (VehicleCore) rig.host(0).part.assembly;
                        check(split != rig.vehicle && rig.host(3).part.assembly == rig.vehicle, "源与车桥应分属两车");
                        var sourcePart = split.getSubsystemController().powertrain().mounts();
                        check(sourcePart.size() == 2 && sourcePart.stream().anyMatch(e -> e.system == rig.engine)
                                && rig.vehicle.getSubsystemController().powertrain().mounts().size() == 4,
                                "拆车后成员没有随原实例迁移");
                        live.request = first;
                    })
                    .thenWaitUntil(() -> live.await(helper, first))
                    .thenExecute(() -> {
                        rig.rejoin(rig.split, 0);
                        live.request = first + 1;
                    })
                    .thenWaitUntil(() -> live.await(helper, first + 1))
                    .thenExecute(() -> {
                        rig.detach(rig.leftHub);
                        check(rig.host(6).part.assembly != rig.vehicle && rig.left.connector.joint == null,
                                "拆掉左轮后轮毂仍绑定");
                        live.request = first + 2;
                    })
                    .thenWaitUntil(() -> live.await(helper, first + 2))
                    .thenExecute(() -> {
                        rig.rejoin(rig.leftHub, 6);
                rig.host(0).getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                    freeAxle(rig.left);
                    return null;
                });
                        live.request = first + 3;
                    })
                    .thenWaitUntil(() -> live.await(helper, first + 3));
        }
        sequence.thenExecute(live::stop)
                .thenWaitUntil(() -> helper.assertTrue(live.closed.isDone(), "等待物理解绑"))
                .thenExecute(() -> {
                    live.closed.join();
                    rig.shutdown();
                }).thenSucceed();
    }

    /** 复用世界唯一的图，最后一个监听器用已知净矩和离合容量覆盖夹具源指令，核对冲量守恒。 */
    private static final class Live implements PhysicsTickListener {
        final Rig rig;
        final CompletableFuture<Void> closed = new CompletableFuture<>();
        volatile int request, observed = -1;
        volatile Throwable error;
        volatile boolean stopping;
        volatile String detail = "";
        PowertrainWorld world;
        int phase;
        double previous;
        boolean submitted;
        long lastGeneration;

        final Key engineKey, leftKey, rightKey;

        Live(Rig rig) {
            this.rig = rig;
            engineKey = key(rig.engine);
            leftKey = key(rig.left);
            rightKey = key(rig.right);
        }

        void start() {
            var physics = rig.host(0).getPhysicsLevel();
            physics.submitImmediateTask(PPhase.PRE, () -> {
                world = ObjectManager.powertrain(physics.getMcLevel());
                if (world == null) error = new IllegalStateException("服务端未安装旋转图");
                else if (!stopping) physics.getWorld().addTickListener(this);
                return null;
            });
        }

        @Override
        public void prePhysicsTick(PhysicsSpace space, float dt) {
            if (stopping || error != null) return;
            try {
                phase = request;
                previous = momentum(rig.engine);
                world.drive(engineKey, 80, 30);
                submitted = true;
            } catch (Throwable failure) {
                error = failure;
            }
        }

        @Override
        public void physicsTick(PhysicsSpace space, float dt) {
            // Pre 途中注册的监听器可以先收到同一步的 Post。
            if (!submitted) return;
            submitted = false;
            if (stopping || error != null) return;
            try {
                finish(dt);
            } catch (Throwable failure) {
                error = failure;
            }
        }

        void stop() {
            if (stopping) return;
            stopping = true;
            var physics = rig.host(0).getPhysicsLevel();
            physics.submitImmediateTask(PPhase.PRE, () -> {
                physics.getWorld().removeTickListener(this);
                closed.complete(null);
                return null;
            });
        }

        void await(GameTestHelper helper, int expected) {
            if (error != null) {
                stop();
                rig.shutdown();
                throw new IllegalStateException("动态拆装失败", error);
            }
            helper.assertTrue(observed == expected, "等待拆装物理步 " + expected + " " + detail);
        }

        private void finish(float dt) {
            var source = world.reading(engineKey);
            var left = world.reading(leftKey);
            var right = world.reading(rightKey);
            var state = world.states().get(engineKey);
            if (source != null && Double.isFinite(previous))
                near(previous + 80.0 * dt + source.impulse(), momentum(rig.engine), "跨车迁移的角动量不连续");
            if (source != null) check(Math.abs(source.impulse()) <= 30.0 * dt + 1e-7, "重接超过离合器限矩");
            if (phase <= observed) return;
            detail = state + " / " + world.status(engineKey) + " / " + source + " / " + left + " / " + right;
            boolean noWheel = phase % 4 == 3;
            if (source == null || right == null || !noWheel && left == null) return;
            if (phase % 2 == 1) {
                if (state != State.OPEN) return;
                near(0, source.impulse(), "拆车后仍有跨车传力");
                if (noWheel) check(left == null, "已拆轮残留轴端读数");
                else near(0, left.impulse(), "左轮残余驱动");
                near(0, right.impulse(), "右轮残余驱动");
            } else {
                if (state != State.READY) return;
                near(left.impulse(), right.impulse(), "合车后开差冲量");
                check(Math.abs(left.impulse()) > 1e-8, "未恢复驱动");
            }
            check(source.generation() > lastGeneration, "沿用了旧图");
            lastGeneration = source.generation();
            observed = phase;
        }
    }

    private static void step(PhysicsSpace space, PowertrainWorld world) {
        space.update(.01f, 0);
        world.finish();
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    private static void near(double actual, double expected, String what) {
        check(Math.abs(actual - expected) < 1e-6 * Math.max(1, Math.abs(expected)),
                what + " " + actual + " != " + expected);
    }
}
