package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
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

    @GameTest(template = "part_foundation", batch = BATCH)
    public static void stockElectricAndTrackedOutputs(GameTestHelper helper) {
        for (String name : List.of("mini_ev_hull", "mtlb:mtlb")) {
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
                            && target(entries, gear.system).equals(box.key), "MT-LB 传动链断开");
                }
                Set<Key> driven = new HashSet<>();
                for (var edge : box.outputs) {
                    check(edge.state == State.READY && edge.ratio == (electric ? 8 : 1), "输出声明或速比丢失");
                    var wheel = entries.stream().filter(e -> e.key.equals(edge.target)).findFirst().orElseThrow();
                    check(wheel.hub != null && (electric ? wheel.system instanceof WheelDriverSubsystem
                            : wheel.system instanceof TrackDriverSubsystem), "实际轮端类型或连接器错误");
                    driven.add(wheel.key);
                }
                check(driven.size() == 2, "左右驱动端未独立寻址");
            } finally {
                vehicle.onRemoveFromLevel(false);
            }
        }
        helper.succeed();
    }

    /** 用屏障确定性地在 Bullet 已求解、物理线程尚未回读的窗口内发布新接线。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void concurrentHandshakeDiscardsOldFeedback(GameTestHelper helper) {
        var chassis = part(helper, "r700_chassis");
        var vehicle = new VehicleCore(helper.getLevel(), chassis);
        var owner = vehicle.getSubsystemController();
        var engine = (EngineSubsystem) chassis.rootSubPart.findOwnSubsystem("subsystem.machine_max.engine");
        engine.setRotSpeed(0);
        var solved = new CompletableFuture<Void>();
        var published = new CompletableFuture<Void>();
        var done = new CompletableFuture<Void>();
        Thread.ofPlatform().name("MM GameTest isolated shaft").daemon().start(() -> {
            try {
                var space = new PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT);
                try (var world = new PowertrainWorld(space)) {
                    space.addCollisionObject(chassis.rootSubPart.body);
                    world.prepare(List.of(owner), Set.of());
                    world.drive(key(engine), 100, 0);
                    space.update(.01f, 0);
                    solved.complete(null);
                    published.orTimeout(5, TimeUnit.SECONDS).join();
                    world.finish();
                    check(world.reading(key(engine)) == null, "过期的图反馈泄漏到新代次");
                    near(engine.shaft.momentum(), 1, "已交付的角冲量必须保留");
                    world.prepare(List.of(owner), Set.of());
                    step(space, world);
                    check(world.reading(key(engine)) != null, "下一物理步没有恢复");
                    near(engine.shaft.momentum(), 1, "重复积分了上一代命令");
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
                    owner.rebuildAllEnergyPaths();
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
        final GearboxSubsystem gear;
        final TransmissionSubsystem transfer, bridge;
        final WheelDriverSubsystem left, right;
        final Pair<AdvancedConnector, SimpleConnector> split, leftHub;

        Rig(GameTestHelper helper) {
            MMDynamicRes.CONNECTORS.put(SOCKET, ConnectorStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                    JsonParser.parseString("{\"type\":\"advanced\",\"direction\":\"xp\"}")).getOrThrow());
            MMDynamicRes.SERVER_STATIC_SUBSYSTEM_ATTRS.put(OPEN, TransmissionSubsystemStaticAttr.CODEC.codec()
                    .parse(JsonOps.INSTANCE, JsonParser.parseString("{\"diff_lock\":\"false\"}")).getOrThrow());
            BlockPos base = helper.absolutePos(new BlockPos(1, 12, 1));
            for (int i = 0; i < 8; i++) {
                var p = part(helper, "r700_wheel");
                p.setTransform(new Transform().setTranslation(new Vector3f(base.getX(), base.getY(), base.getZ())));
                parts.add(p);
            }
            wire(0, "out", 1, "box");
            split = wire(1, "out", 2, "case");
            wire(2, "out", 3, "diff");
            wire(3, "left", 4, "drive");
            wire(3, "right", 5, "drive");
            leftHub = wire(4, "hub", 6, "");
            wire(5, "hub", 7, "");
            engine = install(new EngineSubsystem(host(0), "source",
                    new EngineSubsystemAttr(id("r700_engine"), "out", Map.of())));
            gear = install(new GearboxSubsystem(host(1), "box",
                    new GearboxSubsystemAttr(id("r700_gearbox"), "out", Map.of(), Map.of())));
            gear.setClutched(true);
            transfer = install(new TransmissionSubsystem(host(2), "case",
                    new TransmissionSubsystemAttr(OPEN, Map.of("out", 1f))));
            bridge = install(new TransmissionSubsystem(host(3), "diff",
                    new TransmissionSubsystemAttr(OPEN, Map.of("left", 1f, "right", 1f))));
            left = driver(4);
            right = driver(5);
            vehicle = new VehicleCore(helper.getLevel(), parts.getFirst());
            for (int i = 1; i < parts.size(); ++i) vehicle.addPart(parts.get(i));
            for (var pair : joints) check(vehicle.attachConnector(pair.getFirst(), pair.getSecond(), null),
                    "挂接失败 " + pair.getFirst().name);
            vehicle.getSubsystemController().onVehicleStructureChanged();
            var entries = vehicle.getSubsystemController().powertrain().mounts();
            check(entries.size() == 6 && target(entries, engine).equals(key(gear))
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
        var rig = new Rig(helper);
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
                        exercise(rig, space, world);
                        measureSteadyState(rig, space, world);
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
                near(restored.shaft.momentum(), rig.engine.shaft.momentum(), "转子存卸载");
            } catch (CompletionException error) {
                MachineMax.LOGGER.error("动力图台架失败", error.getCause());
                helper.fail(error.getCause().toString());
            } finally {
                rig.shutdown();
            }
        }).thenSucceed();
    }

    // 夹具在独立世界中执行，线程计数按提交、Bullet 步进和读回分别采集。
    private static void measureSteadyState(Rig rig, PhysicsSpace space, PowertrainWorld world) {
        if (!(java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean meter)
                || !meter.isThreadAllocatedMemorySupported() || !meter.isThreadAllocatedMemoryEnabled()) return;
        rig.gear.setClutched(true);
        var owners = List.of(rig.vehicle.getSubsystemController());
        Set<Outlet> cuts = Set.of();
        var source = key(rig.engine);
        var clutch = new Actuator(source, "");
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
                MachineMax.LOGGER.info("P3 allocation mode={} steps={} prepare={} step={} read={} bytes cleanRun={}",
                        i < count ? "key" : "shaft", count, submit, solve, read, longest);
                // 要求存在连续的零分配区间，同时保留整个窗口的实测值以识别偶发分配。
                check(longest >= 256, "稳态动力图无法连续 256 步无分配提交及读回");
                submit = solve = read = 0;
                clean = longest = 0;
            }
        }
        check(Double.isFinite(sum), "稳态轴速或冲量无效");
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
        world.prepare(owners, Set.of());
        check(world.states().get(source) == State.READY, "完整传动不可用 " + world.states());
        world.drive(source, 80, 50);
        step(space, world);
        double delivered = world.reading(left).impulse();
        check(Math.abs(delivered) > 1e-7, "无地面接触的轮端仍须获得冲量");
        near(delivered, world.reading(right).impulse(), "开差等扭矩");
        near(delivered * 2, world.reading(diff).impulse(), "差速器输入冲量");
        near(world.impulse(new Actuator(source, "")) * rig.gear.gearRatios[rig.gear.getCurrentGear()],
                delivered * 2, "变速箱反算");
        double before = rig.engine.shaft.momentum();
        rig.host(0).body.setAngularFactor(new Vector3f());
        world.prepare(owners, Set.of());
        check(world.states().get(source) == State.WAITING, "地形钉住期间应暂停源绑定");
        world.drive(source, 80, 50);
        step(space, world);
        check(world.reading(source) == null, "冻结源不能读出本步有效结果");
        near(before, rig.engine.shaft.momentum(), "冻结期间不应积累动力矩");
        rig.host(0).body.setAngularFactor(new Vector3f(1, 1, 1));
        world.prepare(owners, cut);
        check(world.states().get(source) == State.BROKEN && world.reading(left) == null, "断轴后残留绑定或读数");
        world.drive(source, 80, 50);
        world.limit(new Actuator(left, ""), 10);
        step(space, world);
        near(0, world.reading(right).impulse(), "断轴后开差另一端仍有驱动");
        check(Math.abs(world.reading(left).impulse()) > 1e-8, "断轴后制动行丢失");
        near(before + 80 * (double) .01f, rig.engine.shaft.momentum(), "断轴时转子丢失或重复施力");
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
        before = rig.engine.shaft.momentum();
        world.prepare(List.of(), Set.of());
        step(space, world);
        check(world.states().isEmpty() && world.reading(source) == null && !rotor.valid(), "卸载后仍然绑定");
        world.prepare(owners, Set.of());
        step(space, world);
        near(before, rig.engine.shaft.momentum(), "卸载重挂时转子重置");
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 180)
    public static void splitAndMergeWhileDriving(GameTestHelper helper) {
        var rig = new Rig(helper);
        rig.host(0).getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            rig.disableContacts();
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

    /** 只接管夹具的滚动轴，回调顺序与 Spark 的真实物理世界一致。 */
    private static final class Live {
        final Rig rig;
        final CompletableFuture<Void> closed = new CompletableFuture<>();
        volatile int request, observed = -1;
        volatile Throwable error;
        volatile boolean stopping;
        volatile String detail = "";
        PowertrainWorld world;
        int phase;
        double previous;
        long lastGeneration;

        final List<SubsystemController> owners = new ArrayList<>(2);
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
                if (stopping || error != null) return null;
                try {
                    if (world == null) world = new PowertrainWorld(physics.getWorld());
                    prepare();
                    physics.submitImmediateTask(PPhase.POST, () -> {
                        try {
                            finish(1f / physics.getTps());
                            if (!stopping) start();
                        } catch (Throwable failure) {
                            error = failure;
                        }
                        return null;
                    });
                } catch (Throwable failure) {
                    error = failure;
                }
                return null;
            });
        }

        void stop() {
            if (stopping) return;
            stopping = true;
            var physics = rig.host(0).getPhysicsLevel();
            physics.submitImmediateTask(PPhase.PRE, () -> {
                try {
                    if (world != null) {
                        world.close();
                        world = null;
                    }
                    closed.complete(null);
                } catch (Throwable failure) {
                    closed.completeExceptionally(failure);
                }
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

        private void prepare() {
            phase = request;
            previous = rig.engine.shaft.momentum();
            freeAxle(rig.left);
            freeAxle(rig.right);
            owners.clear();
            for (int i = 0; i < rig.parts.size(); ++i) {
                if (rig.parts.get(i).assembly instanceof VehicleCore v && !owners.contains(v.getSubsystemController()))
                    owners.add(v.getSubsystemController());
            }
            world.prepare(owners, Set.of());
            world.drive(engineKey, 80, 30);
        }

        private void finish(float dt) {
            world.finish();
            var source = world.reading(engineKey);
            var left = world.reading(leftKey);
            var right = world.reading(rightKey);
            var state = world.states().get(engineKey);
            if (source != null && Double.isFinite(previous))
                near(previous + 80.0 * dt + source.impulse(), rig.engine.shaft.momentum(), "跨车迁移的角动量不连续");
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
