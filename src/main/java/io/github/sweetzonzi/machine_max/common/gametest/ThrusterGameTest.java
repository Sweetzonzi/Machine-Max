package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.WrenchAllocator;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.energy.IEnergyStorage;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.ThrusterSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** 整车测试运行真实的宿主回调。台架只在同一次物理 PRE 回调内挂入刚体、采样和摘除，排除重力与接触。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ThrusterGameTest {
    private static final String BATCH = "mmThrusters";
    private static final String SLED = "thruster_sled";
    private static final String BOX = "container_16x16x8";
    private static final String LEFT = "subsystem.machine_max.main_left";
    private static final String RIGHT = "subsystem.machine_max.main_right";

    private ThrusterGameTest() {}

    private static RegularPart part(GameTestHelper helper, String type, String variant) {
        var definition = PartDefinitions.regular(false).get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, type));
        return PartFactory.createRegular(definition, variant == null ? definition.variants.keySet().iterator().next() : variant,
                helper.getLevel());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void close(double expected, double actual, String message) {
        require(Math.abs(expected - actual) <= 1e-4 * Math.max(1, Math.abs(expected)),
                message + " 期望 " + expected + " 实测 " + actual);
    }

    private static long sequence(ThrusterSubsystem jet) {
        return jet.saveData(new CompoundTag()).getCompound("thruster").getLong("sequence");
    }


    /** 实际安装序、同型号独立状态、等推直行、差动偏航和固定段占用均取自本步设备接口。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void twinNozzlesShareOnlyTheRigidBody(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var rig = new Rig(helper, sled);
        var body = sled.rootSubPart.body;
        var jets = rig.controller.getThrusters();
        var left = jets.get(0);
        var right = jets.get(1);
        helper.assertTrue(jets.size() == 2 && left.name.equals(LEFT) && right.name.equals(RIGHT)
                && left != right && left.installation().getStaticAttribute() == right.installation().getStaticAttribute(),
                "同型号设备按安装身份分别寻址");
        helper.assertTrue(!left.tryIgnite() && rig.dynamics(sled.rootSubPart) == null, "物理步外拒绝请求");
        rig.run(helper, space -> {
            var workspace = new WrenchAllocator.Workspace(2);
            var axis = new Vector3f();
            var arm = new Vector3f();
            rig.step(.2, () -> {
                var component = rig.dynamics(sled.rootSubPart);
                require(component != null && component == rig.dynamics(sled.rootSubPart), "本步复用连通分量");
                close(100, component.mass(), "滑橇质量");
                left.worldAxis(axis);
                close(1, axis.z, "左主挂点 +Z");
                left.leverArm(arm);
                close(1, arm.x, "左侧力臂");
                right.leverArm(arm);
                close(-1, arm.x, "右侧力臂");
                left.setThrottleForStep(1);
                right.setThrottleForStep(1);
            });
            close(3, body.getLinearVelocity(null).z, "双台从零起步，斜坡各交付 150 N·s");
            close(0, body.getAngularVelocity(null).length(), "左侧辅助挂点不能产生偏航");
            close(150, left.deliveredImpulse(), "左侧实际冲量");
            close(150, right.deliveredImpulse(), "右侧实际冲量");
            rig.step(.1, () -> {
                left.setThrottleForStep(1);
                right.setThrottleForStep(0);
            });
            float yaw = body.getAngularVelocity(null).y;
            require(yaw < 0, "左侧大推力应产生负偏航");
            rig.step(.1, () -> right.setThrottleForStep(1));
            body.setAngularVelocity(new Vector3f());
            rig.step(.1, () -> right.setThrottleForStep(1));
            close(-2 * yaw, body.getAngularVelocity(null).y, "交换差动时偏航符号反转");
            rig.step(.15, () -> {
                require(left.tryIgnite(), "带目标油门点火");
                require(!left.tryIgnite(), "直接请求重入");
                left.onSignalEvent("jet", SignalPins.IGNITE, right, null, 0);
                close(800, left.knownImpulse(), "已知贡献");
                close(800, left.knownImpulse(), "重复查询");
                close(0, left.availableThrust(), "固定段占用整步");
                allocate(workspace, jets, .15, 8000, .8);
            });
            close(800, left.deliveredImpulse(), "固定通道恰好交付一次");
            close(800, left.getPresentationValue("thrust"), "步末瞬时推力");
            close(.8, left.getPresentationValue("load"), "持续额定推力作为分母");
            close(1, left.getPresentationValue("igniting"), "固定段仍在执行");
            rig.step(.1, () -> {
                close(40, left.knownImpulse(), "第二步固定贡献");
                close(500, left.availableThrust(), "只有半步可调");
                left.setThrottleForStep(1);
            });
            close(52.5, left.deliveredImpulse(), "末段接满油门");
            close(0, left.getPresentationValue("igniting"), "固定段结束");
            require(sequence(left) == 1 && sequence(right) == 0, "两台设备只发生一次有效点火");
        });
    }

    /** 物理线程复用双列工作区。先扣除不可调贡献，再把解送回各台设备。 */
    private static void allocate(WrenchAllocator.Workspace workspace, List<ThrusterSubsystem> jets,
                                 double dt, double desired, double limit) {
        workspace.target(0, 0, desired, 0, 0, 0);
        Vector3f axis = new Vector3f(), r = new Vector3f(), moment = new Vector3f();
        for (int i = 0; i < jets.size(); i++) {
            var jet = jets.get(i);
            jet.worldAxis(axis);
            jet.leverArm(r);
            double known = jet.knownImpulse() / dt;
            r.cross(axis, moment);
            workspace.subtractKnown(axis.x * known, axis.y * known, axis.z * known,
                    moment.x * known, moment.y * known, moment.z * known);
            double upper = jet.availableThrust();
            workspace.forceAtOffset(i, axis.x * upper, axis.y * upper, axis.z * upper, r.x, r.y, r.z);
            if (upper > 0) workspace.limits(i, 0, limit);
            else workspace.disable(i);
        }
        var solution = workspace.solve();
        close(0, solution.control(0), "整步固定列不可调");
        close(limit, solution.control(1), "连续列受动作上限限制");
        require(Math.abs(solution.residual(2)) > 1000, "不可达推力应保留残差");
        MachineMax.LOGGER.info("[ThrusterBench] target={}N controls=[{},{}] residual Fz={}N Ty={}Nm",
                desired, solution.control(0), solution.control(1), solution.residual(2), solution.residual(4));
        for (int i = 0; i < jets.size(); i++) jets.get(i).setThrottleForStep((float) solution.control(i));
    }

    /** 物理线程验证单步直接指令优先、总线事件与直接请求合并、两次有效脉冲不合并。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void pulseAndBusRequestsHaveOneStepScope(GameTestHelper helper) {
        var sled = part(helper, SLED, "thruster_pulse");
        var rig = new Rig(helper, sled);
        var left = rig.controller.getThrusters().getFirst();
        var right = rig.controller.getThrusters().getLast();
        rig.run(helper, space -> {
            for (int n = 1; n <= 2; n++) {
                left.onSignalEvent("jet", SignalPins.IGNITE, right, null, 0);
                rig.step(.01, () -> {
                    require(left.tryIgnite() && !left.tryIgnite(), "同一步只接受一次");
                    close(15, left.knownImpulse(), "纯起步不乘步长");
                });
                close(15, left.deliveredImpulse(), "纯冲量交付");
                close(0, left.getPresentationValue("thrust"), "步末无持续出力");
                require(sequence(left) == n, "按实际接受次数编号");
            }
            rig.step(.01, () -> {});
            close(0, left.deliveredImpulse(), "冲突请求不延后点火");
            close(.30, sled.rootSubPart.body.getLinearVelocity(null).z, "两个物理步各交付一次");
        });
    }

    /** 主线程登记储能和采样存档，物理线程先整付再结算持续功率。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void paidStagesSurviveSaveAndCompeteInInstallationOrder(GameTestHelper helper) {
        var part = part(helper, SLED, "default");
        var first = install(part, "probe_first", "assembly", "locator");
        var second = install(part, "probe_second", "assembly", "locator");
        var rig = new Rig(helper, part);
        var cell = new Cell(1200);
        rig.register(cell);
        var stage = rig.measure(space -> {
            second.onSignalEvent("probe", SignalPins.IGNITE, first, null, 0);
            first.onSignalEvent("probe", SignalPins.IGNITE, second, null, 0);
            rig.step(.15, () -> {});
            close(800, first.deliveredImpulse(), "按安装序整付");
            close(0, second.deliveredImpulse(), "余额不足一台不得分走部分电量");
            close(0, cell.balance, "整笔扣款");
        });
        var resumed = new CompletableFuture<Void>();
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(stage.isDone(), "等待首次点火"))
                .thenExecute(() -> {
                    try {
                        stage.join();
                        var saved = first.saveData(new CompoundTag());
                        helper.assertTrue(sequence(first) == 1 && sequence(second) == 0, "接受序号只属于支付成功的设备");
                        first.setActive(false);
                        first.loadData(saved);
                        cell.balance = 1200;
                        rig.measure(space -> {
                            first.onSignalEvent("probe", SignalPins.IGNITE, second, null, 0);
                            rig.step(.05, () -> require(!first.tryIgnite(), "续燃拒绝重入"));
                            close(40, first.deliveredImpulse(), "存档仅续燃剩余段");
                            close(1200, cell.balance, "恢复不重新扣电");
                            rig.step(.05, () -> {});
                            close(0, first.deliveredImpulse(), "忙时事件不能积压");
                            cell.rate = 1000;
                            rig.step(.2, () -> first.setThrottleForStep(1));
                            close(100, first.deliveredImpulse(), "半功率供电");
                            close(1000, cell.balance, "持续消耗 200 J");
                            close(1.4, part.rootSubPart.body.getLinearVelocity(null).z, "续燃和半功率合计增速");
                            cell.rate = 2000;
                            first.getSignalChannel("probe", SignalPins.THROTTLE).put(second, .8f);
                            rig.step(.1, () -> first.setThrottleForStep(0));
                            close(0, first.deliveredImpulse(), "直接零优先于总线");
                            rig.step(.1, () -> {});
                            close(80, first.deliveredImpulse(), "下一步释放直接控制");
                            first.getSignalChannel("probe", SignalPins.THROTTLE).remove(second);
                            rig.step(.1, () -> {});
                            close(0, first.deliveredImpulse(), "来源释放后停止");
                            close(840, cell.balance, "不重复结算电网");
                            first.onSignalEvent("probe", SignalPins.IGNITE, second, null, 0);
                            second.onSignalEvent("probe", SignalPins.IGNITE, first, null, 0);
                            rig.step(.1, () -> {});
                            close(840, cell.balance, "不足一台时两台均拒绝");
                            require(sequence(first) == 1 && sequence(second) == 0, "拒绝没有离散事件");
                        }).whenComplete((unused, error) -> {
                            if (error == null) resumed.complete(null);
                            else resumed.completeExceptionally(error);
                        });
                    } catch (Throwable error) {
                        resumed.completeExceptionally(error);
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(resumed.isDone(), "等待恢复读数"))
                .thenExecute(() -> {
                    try {
                        resumed.join();
                    } finally {
                        rig.closeRig();
                    }
                }).thenSucceed();
    }

    /** 同图移出关节、锁轴与分支断开都要在下一步重新判定，准备失败不能支付。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void liveJointRingAndRetiredHost(GameTestHelper helper) {
        var a = part(helper, BOX, null);
        var b = part(helper, BOX, null);
        var c = part(helper, BOX, null);
        var rig = new Rig(helper, a, b, c);
        rig.pair(0, "top", 1, "bottom");
        rig.pair(1, "top", 2, "bottom");
        rig.pair(2, "top", 0, "bottom");
        var root = a.rootSubPart;
        var branch = c.rootSubPart;
        rig.run(helper, space -> {
            double mass = root.body.getMass();
            var graph = rig.getTopology().joints();
            rig.step(.02, () -> {
                var group = rig.dynamics(root);
                require(group == rig.dynamics(branch), "环上的设备共享分量");
                close(mass * 3, group.mass(), "环中质量按身份去重");
                require(group.applyWrench(new Vector3f(), new Vector3f(0, -200, 0)), "整机纯力偶");
                close(0, root.body.getLinearVelocity(null).z + b.rootSubPart.body.getLinearVelocity(null).z
                        + branch.body.getLinearVelocity(null).z, "纯力偶不改变总动量");
            });
            space.removeJoint(rig.joints.get(2));
            rig.step(.02, () -> close(mass * 3, rig.dynamics(root).mass(), "环断一边仍能沿另一支连通"));
            space.removeJoint(rig.joints.get(1));
            branch.body.setLinearVelocity(new Vector3f());
            rig.step(.02, () -> {
                var group = rig.dynamics(root);
                close(mass * 2, group.mass(), "断支质量");
                require(group != rig.dynamics(branch), "断支单独成组");
                require(group.applyImpulse(new Vector3f(0, 0, 8), Vector3f.ZERO), "连通支平移");
                close(0, branch.body.getLinearVelocity(null).length(), "断支无冲量");
            });
            space.addJoint(rig.joints.get(1));
            require(graph == rig.getTopology().joints(), "关节离开物理空间不修改结构图");
            rig.step(.02, () -> close(mass * 3, rig.dynamics(root).mass(), "重入空间后复用结构而重查关节"));
            branch.body.setKinematic(true);
            try {
                rig.step(.02, () -> {
                    require(rig.dynamics(branch) == null, "运动学来源无效");
                    close(mass * 2, rig.dynamics(root).mass(), "代理不得参与动态质量");
                });
            } finally {
                branch.body.setKinematic(false);
            }
            rig.attached = false;
            rig.controller.beginPhysicsStep(rig, .02);
            try {
                require(rig.dynamics(root) == null, "无挂入资格时不得受力");
            } finally {
                rig.controller.endPhysicsStep();
            }
        });
    }

    /** 同一偏心位置覆盖 P−B、P−C、B−C 和零力臂。采样点在任何接触或关节求解之前。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void centerAndLocatorActOnTheSelectedScope(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var other = part(helper, BOX, null);
        List<ThrusterSubsystem> jets = new ArrayList<>();
        for (String scope : List.of("sub_part", "assembly")) {
            for (String point : List.of("center", "locator")) {
                jets.add(install(sled, "probe_" + scope + "_" + point, scope, point));
            }
        }
        var rig = new Rig(helper, sled, other);
        rig.pair(0, "bottom", 1, "top");
        var cell = new Cell(2400);
        rig.register(cell);
        rig.run(helper, space -> {
            var a = sled.rootSubPart.body;
            var b = other.rootSubPart.body;
            double center = 4d * b.getMass() / (a.getMass() + b.getMass());
            var arm = new Vector3f();
            for (int i = 0; i < jets.size(); i++) {
                var jet = jets.get(i);
                boolean local = i < 2, locator = (i & 1) != 0;
                double offset = locator ? 1 - center : local ? -center : 0;
                a.setLinearVelocity(new Vector3f());
                b.setLinearVelocity(new Vector3f());
                a.setAngularVelocity(new Vector3f());
                b.setAngularVelocity(new Vector3f());
                rig.step(.1, () -> {
                    jet.leverArm(arm);
                    close(offset, arm.x, "有效横向力臂");
                    close(locator ? -21d / 16 : 0, arm.z, "有效纵向力臂");
                    jet.setThrottleForStep(1);
                });
                double ja = a.getMass() * a.getLinearVelocity(null).z;
                double jb = b.getMass() * b.getLinearVelocity(null).z;
                double la = a.getAngularVelocity(null).y / a.getInverseInertiaLocal(new Vector3f()).y;
                double lb = b.getAngularVelocity(null).y / b.getInverseInertiaLocal(new Vector3f()).y;
                double angular = la + lb + center * ja - (4 - center) * jb;
                close(100, ja + jb, "整机线冲量");
                close(-100 * offset, angular, "绕整机质心的角冲量");
                if (local) {
                    close(0, jb, "宿主以外的刚体不直接受力");
                    close(locator ? -100 : 0, la, "绕宿主质心的局部角冲量");
                } else close(a.getAngularVelocity(null).y, b.getAngularVelocity(null).y, "整组角速度增量");
                MachineMax.LOGGER.info("[ThrusterBench] {} throttle=1 seq={} stage=-1 supplied=2000W Jz={} Ly={} r={}",
                        jet.name, sequence(jet), ja + jb, angular, arm);
            }
            close(1600, cell.balance, "每种模式只扣一次 200 J");
            b.setAngularFactor(new Vector3f(1, 0, 1));
            rig.step(.1, () -> {
                require(!jets.get(3).tryIgnite(), "锁轴时偏心出力必须在支付前拒绝");
                close(0, jets.get(3).availableThrust(), "无法施加力矩时没有连续上界");
                jets.get(3).setThrottleForStep(1);
                close(1000, jets.get(2).availableThrust(), "锁轴时中心平移可用");
            });
            close(1600, cell.balance, "锁轴拒绝不扣电");
            b.setLinearFactor(new Vector3f(1, 0, 1));
            rig.step(.1, () -> require(!jets.get(2).tryIgnite(), "平动受限时拒绝整机请求"));
            close(1600, cell.balance, "平动受限不扣电");
        });
    }

    /** 生产宿主经控制组接受本件独立指令，受损后另一台可工作，修复不重播点火。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 220)
    public static void vehicleControlAndRecovery(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var vehicle = new VehicleCore(helper.getLevel(), sled);
        vehicle.setPos(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 14, 1))));
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "滑橇应能入世");
        var jets = vehicle.getSubsystemController().getThrusters();
        var left = jets.get(0);
        var right = jets.get(1);
        var seat = (SeatSubsystem) sled.rootSubPart.findOwnSubsystem("subsystem.machine_max.seat");
        var driver = helper.makeMockPlayer(GameType.CREATIVE);
        driver.setPos(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 14, 1))));
        Runnable cleanup = () -> {
            if (ObjectManager.isVehicleRegistered(vehicle)) ObjectManager.removeVehicle(vehicle, false);
        };
        helper.runAtTickTime(210, cleanup);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.canInteractWithVehicle(vehicle)
                        && vehicle.getActorEntity() != null && !vehicle.isWaitingForTerrain() && !vehicle.isPhysicsFrozen(), "等待滑橇的地形与物理挂入"))
                .thenExecute(() -> {
                    seat.setPassenger(driver);
                    helper.assertTrue(driver.getVehicle() == vehicle.getActorEntity() && seat.isOccupied(), "真实乘员取得座位控制权");
                    seat.sendBindingSignal(0, 0);
                    seat.sendBindingSignal(2, 0);
                })
                .thenWaitUntil(() -> helper.assertTrue(sequence(left) == 1 && left.getPresentationValue("thrust") > 0,
                        "左侧点火并接续油门"))
                .thenExecute(() -> {
                    helper.assertTrue(sequence(right) == 0 && right.getPresentationValue("thrust") == 0,
                            "同型号右侧独立保持空闲");
                    seat.sendBindingSignal(0, 1);
                    left.setDurability(0);
                })
                .thenWaitUntil(() -> helper.assertTrue(left.isDestroyed(), "左侧损坏"))
                .thenExecute(() -> {
                    seat.sendBindingSignal(2, 0);
                    seat.sendBindingSignal(1, 0);
                })
                .thenWaitUntil(() -> helper.assertTrue(right.getPresentationValue("thrust") > 0
                        && left.getPresentationValue("thrust") == 0, "右侧工作不受左侧损坏影响"))
                .thenExecute(() -> {
                    seat.removePassenger();
                    left.setDurability(left.getMaxDurability());
                })
                .thenWaitUntil(() -> helper.assertTrue(!left.isDestroyed() && right.getPresentationValue("thrust") == 0,
                        "来源释放和修复"))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(sequence(left) == 1 && left.getPresentationValue("thrust") == 0, "修复后保持停喷");
                        var snapshot = vehicle.getSubsystemController().snapshotSyncedValues(vehicle.getAssemblyId());
                        helper.assertTrue(snapshot != null && snapshot.full() && snapshot.ignitions().isEmpty(),
                                "全量同步只发读数与序号基线");
                    } finally {
                        cleanup.run();
                    }
                }).thenSucceed();
    }

    /** 外部宿主的最小回调，使用真实部件、信号总线、拓扑、储能登记和 Bullet 刚体。 */
    private static final class Rig implements IPartAssembly {
        final UUID id = UUID.randomUUID();
        final Level level;
        final Map<UUID, AbstractPart<?>> parts = new LinkedHashMap<>();
        final SubsystemController controller;
        final AssemblySync.PoseBaseline poses = new AssemblySync.PoseBaseline();
        final List<New6Dof> joints = new ArrayList<>();
        final List<SubPart> hosts = new ArrayList<>();
        boolean attached;
        private Cell storage;

        Rig(GameTestHelper helper, RegularPart... members) {
            level = helper.getLevel();
            controller = new SubsystemController(level);
            for (var member : members) addPart(member);
            controller.initAllSubsystems();
        }

        @Override public UUID getAssemblyId() { return id; }
        @Override public Map<UUID, AbstractPart<?>> getPartMap() { return parts; }
        @Override public AssemblySync.PoseBaseline getSyncPoses() { return poses; }
        @Override public Level getLevel() { return level; }
        @Override public boolean isInLevel() { return attached; }
        @Override public boolean acceptsPartType(AbstractPartType type) { return true; }
        @Override public AbstractPart<?> findPart(UUID partId) { return parts.get(partId); }
        @Override public String getAssemblyName() { return "thruster_bench"; }
        @Override public void setAssemblyName(String name) {}
        @Override public float getTotalMass() { throw new AssertionError("不得读取清单总质量"); }
        @Override public SubsystemController getSubsystemController() { return controller; }
        @Override public void onPartDamage(AbstractPart<?> part, float damage) {}
        @Override public void activatePhysics() {}
        @Override public void connect(AbstractConnector a, AbstractConnector b, AbstractPart<?> part) {
            throw new UnsupportedOperationException();
        }
        @Override public void disconnect(AbstractConnector connector) { throw new UnsupportedOperationException(); }

        @Override
        public void addPart(AbstractPart<?> part) {
            parts.put(part.uuid, part);
            part.assembly = this;
            hosts.addAll(part.subParts.values());
            for (var device : part.getAllSubsystems()) device.setTargetFromNames();
            controller.addSubsystems(part.getAllSubsystems());
        }

        @Override
        public void removePart(AbstractPart<?> part) {
            controller.removeSubsystems(part.getAllSubsystems(), true);
            hosts.removeAll(part.subParts.values());
            parts.remove(part.uuid);
            part.assembly = null;
        }

        void pair(int first, String a, int second, String b) {
            var left = hosts.get(first).connectors.get("connector.machine_max." + a);
            var right = (SimpleConnector) hosts.get(second).connectors.get("connector.machine_max." + b);
            require(left.attach(right, true), "测试连接必须能配对");
            joints.add(left.joint);
        }

        void register(Cell cell) {
            storage = cell;
            controller.energyGrid.registerConsumer(cell);
        }

        void closeRig() {
            if (storage != null) controller.energyGrid.unregisterConsumer(storage);
            controller.destroy(false);
            for (var part : parts.values()) {
                part.assembly = null;
                part.discardUnattached();
            }
        }

        /** 在两次求解之间采集施力前后瞬时速度。无论断言是否通过都先清理在世关节和刚体。 */
        CompletableFuture<Void> measure(Consumer<PhysicsSpace> test) {
            var result = new CompletableFuture<Void>();
            var physics = hosts.getFirst().getPhysicsLevel();
            physics.submitImmediateTask(PPhase.PRE, () -> {
                var space = physics.getWorld();
                try {
                    try {
                        for (int i = 0; i < hosts.size(); i++) {
                            var body = hosts.get(i).body;
                            body.setPhysicsLocation(new Vector3f(4 * i, 8, 0));
                            body.setPhysicsRotation(new Quaternion());
                            body.setLinearVelocity(new Vector3f());
                            body.setAngularVelocity(new Vector3f());
                            space.addCollisionObject(body);
                        }
                        for (var joint : joints) space.addJoint(joint);
                        attached = true;
                        test.accept(space);
                    } finally {
                        attached = false;
                        for (var joint : joints) if (space.contains(joint)) space.removeJoint(joint);
                        for (var host : hosts) if (host.body.isInWorld()) space.removeCollisionObject(host.body);
                    }
                    result.complete(null);
                } catch (Throwable error) {
                    result.completeExceptionally(error);
                }
                return null;
            });
            return result;
        }

        void run(GameTestHelper helper, Consumer<PhysicsSpace> test) {
            var result = measure(test);
            helper.startSequence().thenWaitUntil(() -> helper.assertTrue(result.isDone(), "等待推进台架"))
                    .thenExecute(() -> {
                        try {
                            result.join();
                        } finally {
                            closeRig();
                        }
                    }).thenSucceed();
        }

        void step(double dt, Runnable control) {
            controller.beginPhysicsStep(this, dt);
            try {
                control.run();
                controller.prePhysicsTick();
            } finally {
                controller.endPhysicsStep();
            }
        }
    }

    /** 测试储能在主线程临时登记，清理时与设备分开解绑。 */
    private static final class Cell implements IEnergyStorage {
        float balance;
        float rate = 2000;

        Cell(float balance) { this.balance = balance; }
        public float getStoredEnergy() { return balance; }
        public float getMaxStoredEnergy() { return 5000; }
        public float getMaxChargeRate() { return 0; }
        public float getMaxDischargeRate() { return rate; }
        public void onEnergyStored(float delta) { balance += delta; }
        public float getPowerDemand() { return 0; }
        public void onPowerSupplied(float watts) {}
        public float getProductionCapacity() { return 0; }
        public void onPowerProduced(float watts) {}
    }

    private static ThrusterSubsystem install(RegularPart part, String name, String target, String point) {
        ResourceLocation id = ResourceLocation.parse("machine_max:gametest_jet");
        var model = AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"type":"machine_max:thruster","control_inputs":["probe"],"max_thrust":1000,"max_power":2000,
                 "ignition":{"impulse":600,"energy":1200,
                    "stages":[{"thrust":1600,"duration":0.1},{"thrust":800,"duration":0.1}]}}
                """)).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(id, model);
        try {
            var raw = JsonParser.parseString("""
                    {"type":"machine_max:thruster","definition":"machine_max:gametest_jet",
                     "locator":"jet_left","apply_to":"%s","force_at":"%s"}
                    """.formatted(target, point));
            var attr = (ThrusterSubsystemAttr) AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE, raw).getOrThrow();
            var result = attr.createSubsystem(part.rootSubPart, name);
            part.rootSubPart.installSubsystem(name, result);
            return result;
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(id);
        }
    }
}
