package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.WrenchAllocator;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyTopology;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.energy.IEnergyStorage;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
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
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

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

    /**
     * 主线程装配台架，物理线程核对喷口偏转、刚体转动和偏心位移共同决定的分配输入与实际冲量。
     *
     * @param helper 服务端测试场景
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void animatedNozzleControlsAxisAndMoment(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var centered = install(sled, "probe_center", "assembly", "center");
        var rig = new Rig(helper, sled);
        var left = rig.controller.getThrusters().getFirst();
        var host = sled.rootSubPart;
        var body = host.body;
        var locator = left.installation().getLocator();
        var bone = sled.modelController.getModel().getOrigin().getLocators().get(locator).getBone().getName();
        var motion = new KeyAnimData(new Vec3(0.5, 0, 0), new Vec3(Math.PI / 2, 0, 0), new Vec3(1, 1, 1));
        sled.animController.setPoseModifier(frame -> frame.set(bone, motion));
        rig.run(helper, space -> {
            var axis = new Vector3f();
            var arm = new Vector3f();
            float rest = host.getLocatorLocalTransform(locator).getTranslation().x;
            float shifted = rest + 0.5f * host.attr.getScale();
            sled.onPrePhysicsTick();
            rig.controller.postAnimationPhysicsTick();
            // 局部 +Z 绕 X 转到 −Y，再由本步刚体绕 Z 转到 +X。局部 X 偏移成为世界 Y 力臂。
            body.setPhysicsRotation(new Quaternion().fromAngleNormalAxis((float) (Math.PI / 2), Vector3f.UNIT_Z));
            rig.step(.02, () -> {
                left.worldAxis(axis);
                close(0, axis.distance(Vector3f.UNIT_X), "推力轴叠加喷口动画和当前刚体旋转");
                left.leverArm(arm);
                close(shifted, arm.y, "挂点位移进入整机力臂");
                centered.worldAxis(axis);
                close(0, axis.distance(Vector3f.UNIT_X), "中心施力也随喷口转向");
                centered.leverArm(arm);
                close(0, arm.length(), "中心施力不引入挂点力矩");
                require(left.tryIgnite(), "偏转喷口可以点火");
            });
            double impulse = left.deliveredImpulse();
            require(impulse > 0, "偏转喷口应交付冲量");
            close(impulse, body.getMass() * body.getLinearVelocity(null).x, "沿查询轴交付冲量");
            close(-shifted * impulse, body.getAngularVelocity(null).z / body.getInverseInertiaLocal(null).z,
                    "按查询力臂交付角冲量");

            sled.animController.setPoseModifier(null);
            sled.onPrePhysicsTick();
            rig.controller.postAnimationPhysicsTick();
            rig.step(.02, () -> {
                left.worldAxis(axis);
                close(0, axis.distance(Vector3f.UNIT_Z), "动画归零后恢复绑定轴");
                left.leverArm(arm);
                close(rest, arm.y, "绑定偏移不受上步动画污染");
            });
            close(left.deliveredImpulse(), body.getMass() * body.getLinearVelocity(null).z, "续燃使用本步挂点");
        });
    }

    /**
     * 主线程启动无人滑橇的常驻片段，物理线程验证单侧负载能驱动下一步的喷口转向。
     *
     * @param helper 服务端测试场景
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void unmannedThrusterFollowsLoopAnimation(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var rig = new Rig(helper, sled);
        var left = rig.controller.getThrusters().getFirst();
        var right = rig.controller.getThrusters().getLast();
        sled.onTick();
        rig.run(helper, space -> {
            require(sled.animController.isPlayingAnim(), "无人部件应自动播放常驻喷口片段");
            // 片段进入时从零权重起步，先完成空载混合，再施加单侧负载。
            sled.onPrePhysicsTick();
            rig.controller.postAnimationPhysicsTick();
            rig.step(.2, () -> left.setThrottleForStep(1));
            sled.onPrePhysicsTick();
            rig.controller.postAnimationPhysicsTick();
            rig.step(.02, () -> {
                var axis = new Vector3f();
                left.worldAxis(axis);
                require(Math.abs(axis.y) > 1e-5f, "有负载的喷口应随常驻动画偏转");
                right.worldAxis(axis);
                close(0, axis.distance(Vector3f.UNIT_Z), "无负载的另一侧保持绑定方向");
            });
        });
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
        helper.assertTrue(!left.tryIgnite() && rig.dynamics() == null, "物理步外拒绝请求");
        helper.assertTrue(left.previewIgnition() == null, "物理步外没有点火预算");
        rig.run(helper, space -> {
            var allocator = new TwinAllocator(jets);
            var axis = new Vector3f();
            var arm = new Vector3f();
            rig.step(.2, () -> {
                var component = rig.dynamics();
                require(component != null && component == rig.dynamics(), "本步复用整机动力学");
                close(100, component.mass(), "滑橇质量");
                left.worldAxis(axis);
                close(1, axis.z, "左主挂点 +Z");
                left.leverArm(arm);
                close(1, arm.x, "左侧力臂");
                right.leverArm(arm);
                close(-1, arm.x, "右侧力臂");
                var straight = allocator.apply(.2, 2000, 1);
                close(1, straight.control(0), "左侧满推");
                close(1, straight.control(1), "右侧满推");
                close(0, straight.residual(4), "对称推力的偏航残差");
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
                close(600, left.previewIgnition().impulse(), "预览只包含起步份额");
                close(0, left.knownImpulse(), "预览不登记点火");
                require(left.tryIgnite(), "带目标油门点火");
                require(left.previewIgnition() == null, "已接受的起步不能重复参与选角");
                require(!left.tryIgnite(), "直接请求重入");
                left.onSignalEvent("jet", SignalPins.IGNITE, right, null, 0);
                close(800, left.knownImpulse(), "已知贡献");
                close(800, left.knownImpulse(), "重复查询");
                close(0, left.availableThrust(), "固定段占用整步");
                var turn = allocator.apply(.15, 8000, .8);
                close(0, turn.control(0), "整步固定列不可调");
                close(.8, turn.control(1), "连续列受动作上限限制");
                close(8000 - 800 / .15 - 800, turn.residual(2), "不可达推力保留残差");
                close(800 / .15 - 800, turn.residual(4), "扣除固定与连续贡献后的偏航残差");
            });
            close(800, left.deliveredImpulse(), "固定通道恰好交付一次");
            close(800, left.getPresentationValue("thrust"), "步末瞬时推力");
            close(.8, left.getPresentationValue("load"), "持续额定推力作为分母");
            close(1, left.getPresentationValue("igniting"), "固定段仍在执行");
            rig.step(.1, () -> {
                close(40, left.knownImpulse(), "第二步固定贡献");
                require(left.previewIgnition() == null, "续燃占用期间不能点火");
                close(500, left.availableThrust(), "只有半步可调");
                var tail = allocator.apply(.1, 1800, 1);
                close(1, tail.control(0), "恢复上步禁用的列");
                close(.9, tail.control(1), "右列补足对称目标");
                close(1800, 400 + 500 * tail.control(0) + 1000 * tail.control(1), "按可控时间重新分配");
            });
            close(52.5, left.deliveredImpulse(), "末段接满油门");
            close(0, left.getPresentationValue("igniting"), "固定段结束");
            require(sequence(left) == 1 && sequence(right) == 0, "两台设备只发生一次有效点火");
        });
    }

    /** 物理线程复用双列工作区。每步先扣不可调贡献，把解送回各台设备，保留不可达残差。 */
    private static final class TwinAllocator {
        private final List<ThrusterSubsystem> jets;
        private final WrenchAllocator.Workspace workspace;
        private final Vector3f axis = new Vector3f();
        private final Vector3f r = new Vector3f();
        private final Vector3f moment = new Vector3f();

        TwinAllocator(List<ThrusterSubsystem> jets) {
            this.jets = jets;
            workspace = new WrenchAllocator.Workspace(jets.size());
        }

        WrenchAllocator.Solution apply(double dt, double desired, double limit) {
            workspace.target(0, 0, desired, 0, 0, 0);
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
            MachineMax.LOGGER.info("[ThrusterBench] target={}N controls=[{},{}] residual Fz={}N Ty={}Nm",
                    desired, solution.control(0), solution.control(1), solution.residual(2), solution.residual(4));
            for (int i = 0; i < jets.size(); i++) jets.get(i).setThrottleForStep((float) solution.control(i));
            return solution;
        }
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
            rig.meteredLeftStep(first, 0, .15, () -> {});
            close(800, first.deliveredImpulse(), "按安装序整付");
            close(0, second.deliveredImpulse(), "余额不足一台不得分走部分电量");
            close(0, cell.balance, "整笔扣款");
        });
        continueAfterStep(helper, stage, () -> {
            var saved = first.saveData(new CompoundTag());
            helper.assertTrue(sequence(first) == 1 && sequence(second) == 0, "接受序号只属于支付成功的设备");
            first.setActive(false);
            first.loadData(saved);
            cell.balance = 1200;
            return rig.measure(space -> {
                first.onSignalEvent("probe", SignalPins.IGNITE, second, null, 0);
                rig.meteredLeftStep(first, 0, .05, () -> require(!first.tryIgnite(), "续燃拒绝重入"));
                close(40, first.deliveredImpulse(), "存档仅续燃剩余段");
                close(1200, cell.balance, "恢复不重新扣电");
                rig.meteredLeftStep(first, 0, .05, () -> {});
                close(0, first.deliveredImpulse(), "忙时事件不能积压");
                cell.rate = 1000;
                rig.meteredLeftStep(first, 1, .2, () -> first.setThrottleForStep(1));
                close(100, first.deliveredImpulse(), "半功率供电");
                close(1000, cell.balance, "持续消耗 200 J");
                close(1.4, part.rootSubPart.body.getLinearVelocity(null).z, "续燃和半功率合计增速");
                cell.rate = 2000;
                first.getSignalChannel("probe", SignalPins.THROTTLE).put(second, .8f);
                rig.meteredLeftStep(first, 0, .1, () -> {
                    require(first.previewIgnition() == null, "余额不足时不提供起步预算");
                    first.setThrottleForStep(0);
                });
                close(0, first.deliveredImpulse(), "直接零优先于总线");
                rig.meteredLeftStep(first, .8, .1, () -> {});
                close(80, first.deliveredImpulse(), "下一步释放直接控制");
                first.getSignalChannel("probe", SignalPins.THROTTLE).remove(second);
                rig.meteredLeftStep(first, 0, .1, () -> {});
                close(0, first.deliveredImpulse(), "来源释放后停止");
                close(840, cell.balance, "不重复结算电网");
                first.onSignalEvent("probe", SignalPins.IGNITE, second, null, 0);
                second.onSignalEvent("probe", SignalPins.IGNITE, first, null, 0);
                rig.meteredLeftStep(first, 0, .1, () -> {});
                close(840, cell.balance, "不足一台时两台均拒绝");
                require(sequence(first) == 1 && sequence(second) == 0, "拒绝没有离散事件");
            });
        }, rig::closeRig);
    }

    /** 主线程走完整部件编解码与重建。实物续燃剩余段，蓝图没有付费进度或历史序号。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void restorePartKeepsProgressButBlueprintStartsIdle(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var original = new Rig(helper, sled);
        var restored = new Rig(helper);
        var first = original.controller.getThrusters().getFirst();
        var fired = original.measure(space -> {
            original.step(.15, () -> require(first.tryIgnite(), "实物点火"));
            close(800, first.deliveredImpulse(), "保存点前的冲量");
        });
        continueAfterStep(helper, fired, () -> {
            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
            RegularPartData data;
            try {
                RegularPartData.STREAM_CODEC.encode(buffer, sled.save());
                data = RegularPartData.STREAM_CODEC.decode(buffer);
                require(!buffer.isReadable(), "部件编码应恰好读完");
            } finally {
                buffer.release();
            }
            var skeleton = PartFactory.restoreRegular(data, helper.getLevel(), PartRestoreMode.STRUCTURE_ONLY);
            try {
                var empty = (ThrusterSubsystem) skeleton.rootSubPart.findOwnSubsystem(LEFT);
                require(sequence(empty) == 0 && empty.saveData(new CompoundTag()).getCompound("thruster")
                        .getInt("stage") == -1, "蓝图不能复制点火进度");
            } finally {
                skeleton.discardUnattached();
            }
            var full = PartFactory.restoreRegular(data, helper.getLevel(), PartRestoreMode.FULL_STATE);
            restored.addPart(full);
            restored.controller.onVehicleStructureChanged();
            var jet = restored.controller.getThrusters().getFirst();
            require(jet != first && sequence(jet) == 1, "复原独立设备并保留点火身份");
            var baseline = restored.controller.snapshotSyncedValues(restored.id);
            require(baseline != null && baseline.full() && baseline.events().isEmpty() && !baseline.entries().isEmpty(), "恢复时没有历史点火事件");
            return restored.measure(space -> {
                restored.step(.05, () -> {
                    close(40, jet.knownImpulse(), "新刚体只接收余段");
                    require(!jet.tryIgnite(), "续燃不能叠加起步");
                });
                close(40, jet.deliveredImpulse(), "重新挂入后的交付");
                close(.4, full.rootSubPart.body.getLinearVelocity(null).z, "实际续燃增速");
                restored.step(.05, () -> {});
                close(0, jet.deliveredImpulse(), "余段结束");
                require(sequence(jet) == 1, "没有第二次起步");
            });
        }, () -> {
            original.closeRig();
            restored.closeRig();
        });
    }

    /** 主线程把同一部件转给另一宿主。相同修订号的图要分别取样，续燃、脉冲和持续命令均不得跨装配体。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void transferDiscardsCommandsAndBurn(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var from = new Rig(helper, sled);
        var to = new Rig(helper);
        var left = from.controller.getThrusters().getFirst();
        var right = from.controller.getThrusters().getLast();
        var graph = from.getTopology().joints();
        var fired = from.measure(space -> {
            from.step(.02, () -> require(left.tryIgnite(), "原宿主点火"));
            close(632, left.deliveredImpulse(), "起步与首段");
            right.onSignalEvent("jet", SignalPins.IGNITE, left, null, 0);
            right.getSignalChannel("jet", SignalPins.THROTTLE).put(left, 1f);
        });
        continueAfterStep(helper, fired, () -> {
            from.removePart(sled);
            from.controller.onVehicleStructureChanged();
            to.addPart(sled);
            to.controller.onVehicleStructureChanged();
            require(from.controller.getThrusters().isEmpty()
                    && to.controller.getThrusters().equals(List.of(left, right)), "转移后安装身份唯一");
            var received = to.getTopology().joints();
            require(received != graph && received.revision() == graph.revision(), "不同图可有相同修订号");
            return to.measure(space -> {
                to.step(.1, () -> {
                    require(from.dynamics() == null, "发送方无受力范围");
                    close(100, to.dynamics().mass(), "接收方重建受力范围");
                    close(0, left.knownImpulse(), "离开宿主终止固定段");
                });
                close(0, left.deliveredImpulse(), "接收方没有续燃");
                close(0, right.deliveredImpulse(), "待点火和来源油门失效");
                require(sequence(left) == 1 && sequence(right) == 0, "转移不能触发点火");
                to.step(.02, () -> require(right.tryIgnite(), "接收方允许独立点火"));
                close(632, right.deliveredImpulse(), "接收方独立施力");
            });
        }, () -> {
            from.closeRig();
            to.closeRig();
        });
    }

    /** 装载时区分主定位器与各附加定位器的错误路径，使用第一方模型的真实定位器表。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 60)
    public static void invalidNozzleReportsMountPath(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        try {
            for (var missing : List.of("locator", "extra_locators[1]")) {
                var raw = JsonParser.parseString("""
                        {"type":"machine_max:thruster","definition":"machine_max:main_jet",
                         "locator":"%s","extra_locators":["jet_left_aux","missing_aux"]}
                        """.formatted(missing.equals("locator") ? "missing_primary" : "jet_left"));
                var install = AbstractSubsystemAttr.CODEC.parse(JsonOps.INSTANCE, raw).getOrThrow();
                try {
                    install.validate(sled.variant, "sub_part.machine_max.main", LEFT);
                    helper.fail("缺少挂点时应报出 " + missing);
                } catch (PackContentException expected) {
                    helper.assertTrue(expected.getMessage().contains(LEFT + "." + missing),
                            "错误字段应可定位，实测 " + expected.getMessage());
                }
            }
        } finally {
            sled.discardUnattached();
        }
        helper.succeed();
    }

    /** 已安装的损坏件保留质量，关节开关与临时离开空间不影响成员归属。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void installedMembersSurviveJointChanges(GameTestHelper helper) {
        var a = part(helper, BOX, null);
        var b = part(helper, BOX, null);
        var c = part(helper, BOX, null);
        var rig = new Rig(helper, a, b, c);
        rig.pair(0, "top", 1, "bottom");
        rig.pair(1, "top", 2, "bottom");
        rig.pair(2, "top", 0, "bottom");
        var root = a.rootSubPart;
        var branch = c.rootSubPart;
        branch.setDurability(0);
        branch.setDestroyed();
        helper.assertTrue(branch.isDestroyed(), "损坏分支应进入摧毁状态");
        rig.run(helper, space -> {
            double mass = root.body.getMass();
            var graph = rig.getTopology().joints();
            rig.step(.02, () -> {
                var group = rig.dynamics();
                require(group == rig.dynamics(), "所有查询共享同一步的动力学");
                close(mass * 3, group.mass(), "环中质量按身份去重");
                require(group.applyWrench(new Vector3f(), new Vector3f(0, -200, 0)), "整机纯力偶");
                close(0, root.body.getLinearVelocity(null).z + b.rootSubPart.body.getLinearVelocity(null).z
                        + branch.body.getLinearVelocity(null).z, "纯力偶不改变总动量");
            });
            space.removeJoint(rig.joints.get(2));
            rig.step(.02, () -> close(mass * 3, rig.dynamics().mass(), "关节不影响安装序"));
            rig.joints.get(1).setEnabled(false);
            rig.step(.02, () -> close(mass * 3, rig.dynamics().mass(), "禁用关节不拆分装配体"));
            rig.joints.get(1).setEnabled(true);
            space.removeJoint(rig.joints.get(1));
            branch.body.setLinearVelocity(new Vector3f());
            rig.step(.02, () -> {
                var whole = rig.dynamics();
                close(mass * 3, whole.mass(), "未拆卸的损坏件保留质量");
                require(whole.applyImpulse(new Vector3f(0, 0, 9), Vector3f.ZERO), "整机平移");
                close(3, branch.body.getLinearVelocity(null).z * mass, "动态成员按质量分摊");
            });
            space.removeCollisionObject(branch.body);
            rig.step(.02, () -> close(mass * 2, rig.dynamics().mass(), "离开空间的刚体不承受冲量"));
            space.addCollisionObject(branch.body);
            space.addJoint(rig.joints.get(1));
            require(graph == rig.getTopology().joints(), "关节离开物理空间不修改结构图");
            rig.step(.02, () -> close(mass * 3, rig.dynamics().mass(), "刚体重入后参与整机分配"));
            rig.attached = false;
            rig.controller.beginPhysicsStep(rig, .02);
            try {
                require(rig.dynamics() == null, "无挂入资格时不得受力");
            } finally {
                rig.controller.endPhysicsStep();
            }
        });
    }

    /** 物理线程核对同一步换图不会重定向喷口，运动学代理没有动态质量。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void oneAssemblyUsesOneDistributionPerStep(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var other = part(helper, BOX, null);
        var jet = install(sled, "probe_center", "assembly", "center");
        var rig = new Rig(helper, sled, other);
        rig.register(new Cell(2400));
        var replacement = AssemblyTopology.fromParts(rig.parts.values());
        rig.run(helper, space -> {
            var a = sled.rootSubPart.body;
            var b = other.rootSubPart.body;
            rig.step(.02, () -> {
                require(jet.tryIgnite(), "整机点火获准");
                var first = rig.dynamics();
                var topology = rig.getTopology();
                rig.replacement = replacement;
                require(topology != rig.getTopology(), "外部宿主提供另一拓扑实例");
                require(first == rig.dynamics(), "步内复用同一质量参考");
                close(a.getMass() + b.getMass(), first.mass(), "整机安装质量");
            });
            close(632 / (a.getMass() + b.getMass()), a.getLinearVelocity(null).z, "主件增速");
            close(a.getLinearVelocity(null).z, b.getLinearVelocity(null).z, "装配成员共享增速");
            b.setKinematic(true);
            try {
                rig.step(.02, () -> {
                    require(!rig.dynamics().accepts(other.rootSubPart), "运动学来源无效");
                    close(a.getMass(), rig.dynamics().mass(), "独立运动学代理不参与动态质量");
                });
            } finally {
                b.setKinematic(false);
            }
        });
    }

    /** 物理线程检查局部锁轴范围、付款撤销、存档和下一步恢复。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 160)
    public static void failedDeliveryDoesNotStartPaidCurve(GameTestHelper helper) {
        var sled = part(helper, SLED, "default");
        var other = part(helper, BOX, null);
        var local = install(sled, "probe_local", "sub_part", "center");
        var whole = install(sled, "probe_whole", "assembly", "center");
        var rig = new Rig(helper, sled, other);
        var cell = new Cell(2400);
        rig.register(cell);
        rig.run(helper, space -> {
            var b = other.rootSubPart.body;
            var lock = new Vector3f(1, 0, 1);
            var free = new Vector3f(1, 1, 1);
            rig.step(.02, () -> {
                close(600, whole.previewIgnition().impulse(), "可预览付费点火");
                close(600, whole.previewIgnition().impulse(), "重复试算不占用通道");
                close(2400, cell.balance, "预览不扣电");
                require(whole.tryIgnite(), "锁轴前预付成功");
                close(1200, cell.balance, "本步预扣");
                require(sequence(whole) == 0, "未交付的预览不进入存档");
                b.setLinearFactor(lock);
            });
            close(0, whole.deliveredImpulse(), "整机交付被拒绝");
            close(2400, cell.balance, "未发出的首步退款");
            require(sequence(whole) == 0, "交付失败不增加计数");
            rig.step(.02, () -> {
                close(1000, local.availableThrust(), "单体忽略邻件平移锁");
                require(local.tryIgnite(), "单体点火成功");
            });
            close(632, local.deliveredImpulse(), "单体收到起步及首段");
            close(0, b.getLinearVelocity(null).z, "邻件不受单体冲量");
            b.setLinearFactor(free);
            rig.step(.02, () -> {
                close(0, whole.knownImpulse(), "未交付的曲线不得续燃");
                require(whole.previewIgnition() != null, "退款后可重新试算");
            });
            rig.step(.02, () -> require(whole.tryIgnite(), "解除锁轴后独立重试"));
            close(632, whole.deliveredImpulse(), "重试包含完整起步");
            rig.step(.02, () -> require(whole.previewIgnition() == null, "续燃中禁止点火预览"));
            require(sequence(whole) == 1, "仅成功一次");
            close(0, cell.balance, "两台各支付一次");
        });
    }

    /** 同一偏心位置覆盖 P−B、P−C、B−C 和零力臂。在接触与关节求解前采样。 */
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
                var progress = jet.saveData(new CompoundTag()).getCompound("thruster");
                MachineMax.LOGGER.info("[ThrusterBench] {} throttle=1 seq={} stage={} supplied={}W Jz={} Ly={} r={}",
                        jet.name, progress.getLong("sequence"), progress.getInt("stage"),
                        rig.controller.energyGrid.getTotalConsumption(), ja + jb, angular, arm);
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
        // 在真实载具已挂入后可控地延长地形等待，避免测试结果依赖本机区块构建速度。
        var vehicle = new VehicleCore(helper.getLevel(), sled) {
            volatile boolean holdTerrain;

            @Override public boolean isWaitingForTerrain() {
                return holdTerrain || super.isWaitingForTerrain();
            }
        };
        var guarded = new CompletableFuture<Boolean>();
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
                    vehicle.holdTerrain = true;
                    right.onSignalEvent("jet", SignalPins.IGNITE, left, null, 0);
                    right.getSignalChannel("jet", SignalPins.THROTTLE).put(left, 1f);
                    sled.rootSubPart.getPhysicsLevel().submitDelayedTask(PPhase.PRE, 2, () -> {
                        guarded.complete(sequence(right) == 0 && right.deliveredImpulse() == 0);
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(guarded.isDone(), "等待地形门控时的物理读数"))
                .thenExecute(() -> {
                    helper.assertTrue(guarded.join(), "等待地形时不得接受点火或施力");
                    right.getSignalChannel("jet", SignalPins.THROTTLE).remove(left);
                    vehicle.holdTerrain = false;
                    seat.setPassenger(driver);
                    helper.assertTrue(driver.getVehicle() == vehicle.getActorEntity() && seat.isOccupied(), "真实乘员取得座位控制权");
                    seat.sendBindingSignal(0, 0);
                    seat.sendBindingSignal(2, 0);
                })
                .thenWaitUntil(() -> helper.assertTrue(sequence(left) == 1 && left.getPresentationValue("thrust") > 0,
                        "左侧点火并接续油门"))
                .thenExecute(() -> {
                    helper.assertTrue(sequence(right) == 0 && right.getPresentationValue("thrust") == 0,
                            "同型号右侧保持空闲，等待地形期间的点火请求不能积压");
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
                        helper.assertTrue(snapshot != null && snapshot.full() && snapshot.events().isEmpty() && !snapshot.entries().isEmpty(),
                                "全量同步只发读数与序号基线");
                    } finally {
                        cleanup.run();
                    }
                }).thenSucceed();
    }

    /** 两段物理测量之间在主线程存读档或转移部件。无论哪一段失败，都在主线程回收夹具。 */
    private static void continueAfterStep(GameTestHelper helper, CompletableFuture<Void> first,
                                          Supplier<CompletableFuture<Void>> resume, Runnable cleanup) {
        var next = new AtomicReference<CompletableFuture<Void>>();
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(first.isDone(), "等待首段施力"))
                .thenExecute(() -> {
                    try {
                        first.join();
                        next.set(resume.get());
                    } catch (Throwable failure) {
                        next.set(CompletableFuture.failedFuture(failure));
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(next.get().isDone(), "等待恢复后的物理读数"))
                .thenExecute(() -> {
                    try {
                        next.get().join();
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
        private AssemblyTopology<?> replacement;

        /** 物理线程可在一步内切换到主线程预装的等价拓扑，模拟外部宿主重建绑定。 */
        @Override public AssemblyTopology<?> getTopology() {
            return replacement != null ? replacement : IPartAssembly.super.getTopology();
        }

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

        /** 单刚体左台供能试验。逐步记录电表与已交付进度，独立用速度差核对线冲量及偏心角冲量。 */
        void meteredLeftStep(ThrusterSubsystem jet, double target, double dt, Runnable control) {
            var body = hosts.getFirst().body;
            double vz = body.getLinearVelocity(null).z;
            double wy = body.getAngularVelocity(null).y;
            step(dt, control);
            double j = (body.getLinearVelocity(null).z - vz) * body.getMass();
            double l = (body.getAngularVelocity(null).y - wy) / body.getInverseInertiaLocal(new Vector3f()).y;
            var progress = jet.saveData(new CompoundTag()).getCompound("thruster");
            MachineMax.LOGGER.info("[ThrusterBench] {} dt={} throttle={} seq={} stage={} supplied={}W Jz={} Ly={}",
                    jet.name, dt, target, progress.getLong("sequence"), progress.getInt("stage"),
                    controller.energyGrid.getTotalConsumption(), j, l);
            close(jet.deliveredImpulse(), j, "单刚体实际线冲量");
            close(-jet.deliveredImpulse(), l, "左台一米力臂角冲量");
        }

        void step(double dt, Runnable control) {
            try {
                controller.beginPhysicsStep(this, dt);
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
