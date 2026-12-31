package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.BindingAction;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlBinding;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlMode;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiActionType;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiPulseAction;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiToggleAction;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubModule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WarheadSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 弹头子系统里<b>人工看不出来</b>的几条契约。
 *
 * <p>实机已经确认过"落地会炸""碾压会炸"，那两档是手感问题，归实机标定，本用例不重复。
 * 这里只固定玩家从画面上读不出来的部分：</p>
 *
 * <ol>
 *   <li><b>起爆即消耗</b>——弹头耐久与宿主零件耐久在同一个 tick 内归零，两个模块随后进入摧毁。
 *       "这次爆炸是效果结算出来的、还是自毁链路顺带炸的"以及两者的耐久读数，玩家都看不见。</li>
 *   <li>消耗过的弹头<b>永不恢复</b>：修到满耐久、存档往返之后仍然不炸。
 *       {@link WarheadSubsystem#shouldRecover()} 返回 {@code false} 是唯一让这条成立的地方，
 *       把它改回默认行为不会让任何一局游戏立刻出问题，只会让"捡回来的旧地雷"重新可炸。</li>
 *   <li><b>倒计时真的在等</b>——{@code fuze.delay} 大于零时，锁存与起爆不在同一个 tick。
 *       从画面上只能看出"炸了"，看不出它到底等没等。</li>
 *   <li><b>倒计时期间打坏模块的两种结局</b>——引信没了要立即起爆（雷管被诱爆），装药没了要转成
 *       殉爆且不自毁弹体。两者都"没有立刻安静下来"，差别只在弹体还在不在、引信还有没有。</li>
 *   <li><b>手动起爆频道只认声明过的名字，且是一次性指令</b>——接错频道不该起爆，消费一次之后
 *       槽位要清空，否则第二次点火永远等不到变化边沿。</li>
 * </ol>
 *
 * <p>爆炸实例本身不作为断言对象：它的寿命是 {@code max_radius / front_speed} 个物理步，
 * 比按游戏 tick 采样的窗口还短，读它只会得到一个时灵时不灵的用例。耐久归零是起爆受理的唯一
 * 后果，拿它当观测点足够且稳定。</p>
 *
 * <p>探针直接用 builtin 的 {@code machine_max:impact_test_warhead} 两个变体：{@code default}
 * 触发即炸，{@code delayed} 带 30 秒延期、倒计时提示音与 {@code warhead_ignite} 手动起爆频道。
 * 碰撞箱要先在 {@code SubPart.collisionShape} 里才有物理接触，用例内手工构造的 {@code HitBox}
 * 不进形状，物理那一档只能落在真实零件上。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WarheadImpactGameTest {
    private static final String BATCH = "mmWarhead";

    /** 弹头自毁后还要走倒计时与销毁链路，物理那一档给足 tick。 */
    private static final int IMPACT_TIMEOUT_TICKS = 400;

    /** 延期用例要等满 30 秒倒计时（600 tick），留 100 tick 余量给起爆与自毁链路。 */
    private static final int COUNTDOWN_TIMEOUT_TICKS = 700;

    private static final ResourceLocation IMPACT_PIECE = ResourceLocation.parse("machine_max:impact_test_warhead");

    /** 单个 {@code variants} 配置的解码键，见 {@code AbstractPartType#VARIANT_MAP_CODEC}。 */
    private static final String VARIANT = "default";

    /** 带 30 秒延期、倒计时提示音与手动起爆频道的同形变体。 */
    private static final String VARIANT_DELAYED = "delayed";

    /** {@code delayed} 变体声明的手动起爆频道，见 {@code impact_test_warhead_delayed.json}。 */
    private static final String IGNITE_CHANNEL = "warhead_ignite";

    /** 用例构造的撞击速度（m/s），远高于样件的 {@code min_impact_speed}。 */
    private static final float IMPACT_SPEED = 10f;

    private WarheadImpactGameTest() {
    }

    /**
     * 建一个碰炸测试件。它只有一个子零件，子系统在构造期就装好，因此不必先入世。
     *
     * @param level   用例所在的服务端 Level
     * @param variant 变体名；{@link #VARIANT} 触发即炸，{@link #VARIANT_DELAYED} 带延期与手动频道
     * @return 已建好子零件与 warhead 子系统的部件
     */
    private static RegularPart createPiece(Level level, String variant) {
        RegularPartType type = PartDefinitions.regular(false).get(IMPACT_PIECE);
        if (type == null) {
            throw new IllegalStateException("内容包缺少 " + IMPACT_PIECE + "，本用例需要它作为物理探针");
        }
        return PartFactory.createRegular(type, variant, level);
    }

    /**
     * 取部件上的弹头子系统。
     *
     * @param part 探针部件
     * @return 唯一的 warhead 子系统实例
     */
    private static WarheadSubsystem warhead(RegularPart part) {
        for (SubPart subPart : part.subParts.values()) {
            for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                if (subsystem instanceof WarheadSubsystem found) return found;
            }
        }
        throw new IllegalStateException("探针部件没有 warhead 子系统");
    }

    /** 以 10 m/s 撞地面：受理起爆，弹头与宿主零件在同一 tick 内归零。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = IMPACT_TIMEOUT_TICKS)
    public static void impactConsumesWarheadOnce(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level, VARIANT);
        WarheadSubsystem warhead = warhead(part);
        // 模板地板顶面就在 local y=5 附近；贴着它生成会让半个方块埋进地里，
        // 求解器的挤出速度会立刻越过撞击门，起爆点于是跑到用例开始观察之前
        BlockPos start = helper.absolutePos(new BlockPos(2, 8, 2));
        part.setTransform(new Transform().setTranslation(
                new Vector3f(start.getX() + .5f, start.getY(), start.getZ() + .5f)));
        VehicleCore vehicle = new VehicleCore(level, part);
        ObjectManager.addVehicle(vehicle);
        helper.runAtTickTime(IMPACT_TIMEOUT_TICKS, () -> {
            if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle);
        });

        helper.startSequence()
                // 部件入世由主线程任务排进来，等到刚体真的在物理世界里、并且已解除地形等待的钉住
                // （平动系数归零期间设进去的速度会被随后的解除清掉）再给速度
                .thenWaitUntil(() -> helper.assertTrue(part.rootSubPart.body.isInWorld()
                                && part.rootSubPart.body.getLinearFactor(new Vector3f()).lengthSquared() > 0f,
                        "部件应已进入物理世界并解除地形等待；当前 " + diagnostics(part, warhead)))
                // 高度不可靠（模板地板的位置由结构决定），直接用速度构造一次撞击：
                // 相对速度是碰撞回调唯一读的量，10 m/s 稳过 4 m/s 的撞击门
                .thenExecute(() -> part.rootSubPart.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                    part.rootSubPart.body.setLinearVelocity(new Vector3f(0f, -IMPACT_SPEED, 0f));
                    part.rootSubPart.body.activate(true);
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(warhead.getDurability() == 0f,
                        "以 " + IMPACT_SPEED + " m/s 撞地面必须受理起爆；当前 " + diagnostics(part, warhead)))
                .thenExecute(() -> helper.assertTrue(part.rootSubPart.getDurability() == 0f,
                        "起爆同时自毁宿主零件，实际 " + part.rootSubPart.getDurability()))
                .thenWaitUntil(() -> helper.assertTrue(warhead.isDestroyed(),
                        "耐久归零的下一 tick 应进入摧毁状态"))
                .thenExecute(() -> {
                    helper.assertTrue(module(warhead, WarheadSubsystem.FUZE_MODULE).isDestroyed()
                                    && module(warhead, WarheadSubsystem.CHARGE_MODULE).isDestroyed(),
                            "引信与装药两个模块都应归零并摧毁");
                    if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle);
                })
                .thenSucceed();
    }

    /** 消耗过的弹头修到满耐久、存档往返之后仍然不炸。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void consumedWarheadNeverRecovers(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level, VARIANT);
        RegularPart reloadTarget = null;
        try {
            WarheadSubsystem warhead = warhead(part);
            warhead.setDurability(0f);
            warhead.onTick();
            helper.assertTrue(warhead.isDestroyed(), "耐久归零后应进入摧毁状态");

            // 存档往返：模块化子系统的摧毁状态只由模块推导，存档里没有整机标志可读
            CompoundTag saved = warhead.saveData(new CompoundTag());
            reloadTarget = createPiece(level, VARIANT);
            WarheadSubsystem reloaded = warhead(reloadTarget);
            reloaded.loadData(saved);
            helper.assertTrue(reloaded.getDurability() == 0f,
                    "存档往返后弹头耐久应仍是 0，实际 " + reloaded.getDurability());
            helper.assertTrue(reloaded.isDestroyed(), "存档往返后应仍是已消耗状态");
            helper.assertTrue(module(reloaded, WarheadSubsystem.FUZE_MODULE).isDestroyed()
                            && module(reloaded, WarheadSubsystem.CHARGE_MODULE).isDestroyed(),
                    "存档往返后两个模块都应仍是摧毁状态");

            // 修到满：模块都能补回来，但弹头是消耗品，不该跟着恢复
            warhead.setDurability(warhead.getMaxDurability());
            helper.assertTrue(module(warhead, WarheadSubsystem.FUZE_MODULE).getDurability() > 0f,
                    "修理应把模块耐久补回来，否则这条用例测不到 shouldRecover");
            warhead.onTick();
            helper.assertTrue(warhead.isDestroyed(),
                    "修理只恢复零件与其它子系统，弹头本身不应恢复");
            helper.succeed();
        } finally {
            part.discardUnattached();
            if (reloadTarget != null) reloadTarget.discardUnattached();
        }
    }

    /**
     * 延期引信：锁存与起爆不在同一个 tick，倒计时走完之后才自毁。
     *
     * <p>触发源取交互区直连而不是碰撞：碰撞那条途径已经由 {@link #impactConsumesWarheadOnce}
     * 固定在 {@code delay = 0} 的样件上，而撞击本身会打伤引信框——把两件事叠在一起，
     * "没炸"与"炸了"之间的窗口就会被落地伤害污染。倒计时与触发源正交，{@code arm} 是两者唯一的
     * 汇合点，所以这里只验倒计时。</p>
     *
     * <p>探针在整段 30 秒倒计时里必须停在空中：模板地板就在下方十几个格，自由落体会让它在
     * 一两秒内撞地，撞地要么打坏引信框提前起爆、要么把"倒计时走完"替换成"撞击倒计时走完"。
     * 因此建好刚体后把重力清零，几何与两道门槛都不受影响。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = COUNTDOWN_TIMEOUT_TICKS)
    public static void interactIgnitesDelayedWarhead(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level, VARIANT_DELAYED);
        WarheadSubsystem warhead = warhead(part);
        // 高悬在模板地板之上：本用例不需要碰撞，落不到地面才不会多出一次撞击触发
        BlockPos start = helper.absolutePos(new BlockPos(2, 20, 2));
        part.setTransform(new Transform().setTranslation(
                new Vector3f(start.getX() + .5f, start.getY(), start.getZ() + .5f)));
        part.rootSubPart.body.setGravity(Vector3f.ZERO);
        VehicleCore vehicle = new VehicleCore(level, part);
        ObjectManager.addVehicle(vehicle);
        helper.runAtTickTime(COUNTDOWN_TIMEOUT_TICKS, () -> {
            if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle);
        });
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        // 锁存时刻，用来核对"倒计时真的走了 600 tick"而不只是"最后炸了"
        long[] latchedAt = new long[1];

        helper.startSequence()
                .thenExecute(() -> {
                    helper.assertTrue(warhead.onInteract(player) == SignalResult.CONSUME,
                            "交互区直连应锁存一次起爆");
                    helper.assertTrue(warhead.isLatched(), "锁存之后应进入倒计时");
                    latchedAt[0] = level.getGameTime();
                    helper.assertTrue(warhead.getDurability() > 0f,
                            "延期引信锁存当刻不应起爆，实际耐久 " + warhead.getDurability());
                    helper.assertTrue(part.rootSubPart.getDurability() > 0f,
                            "延期起爆之前宿主零件不应自毁，实际 " + part.rootSubPart.getDurability());
                })
                .thenWaitUntil(() -> helper.assertTrue(warhead.getDurability() == 0f,
                        "倒计时结束后必须起爆；当前 " + diagnostics(part, warhead)))
                .thenExecute(() -> {
                    long elapsed = level.getGameTime() - latchedAt[0];
                    helper.assertTrue(Math.abs(elapsed - 600L) <= 2L,
                            "30 秒延期应在锁存后 600 tick 起爆，实际 " + elapsed + " tick");
                    helper.assertFalse(warhead.isLatched(), "起爆之后应清掉锁存");
                    helper.assertTrue(part.rootSubPart.getDurability() == 0f,
                            "普通起爆同时自毁宿主零件，实际 " + part.rootSubPart.getDurability());
                    if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle);
                })
                .thenSucceed();
    }

    /**
     * 倒计时期间打坏引信：雷管被诱爆，不等截止时间就按普通效果起爆。
     *
     * <p>与 {@link #destroyedChargeCooksOff} 互为一对，两者的差别是"弹体还在不在"——
     * 引信这条路走的是普通起爆，会把两个模块与宿主零件一起归零；装药那条只消耗装药。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void destroyedFuzeFiresImmediately(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level, VARIANT_DELAYED);
        try {
            WarheadSubsystem warhead = warhead(part);
            var player = helper.makeMockPlayer(GameType.SURVIVAL);
            helper.assertTrue(warhead.onInteract(player) == SignalResult.CONSUME, "交互区直连应锁存一次起爆");
            helper.assertTrue(warhead.getDurability() > 0f, "锁存当刻不应起爆");

            warhead.routeDamage(WarheadSubsystem.FUZE_MODULE, 999f);
            helper.assertTrue(module(warhead, WarheadSubsystem.FUZE_MODULE).isDestroyed(),
                    "这一击应打掉引信模块");
            helper.assertTrue(module(warhead, WarheadSubsystem.CHARGE_MODULE).getDurability() > 0f,
                    "装药此时应还完好");

            // 框架的摧毁边沿：onTick 检测到关键模块归零后调 onDestroyed
            warhead.onTick();
            helper.assertFalse(warhead.isLatched(), "引信被毁应立即起爆并清掉锁存");
            helper.assertTrue(warhead.getDurability() == 0f,
                    "立即起爆同样把两个模块一起归零，实际 " + warhead.getDurability());
            helper.assertTrue(part.rootSubPart.getDurability() == 0f,
                    "普通起爆自毁宿主零件，实际 " + part.rootSubPart.getDurability());
            helper.succeed();
        } finally {
            part.discardUnattached();
        }
    }

    /**
     * 倒计时期间打坏装药：装药自己殉爆，只消耗装药、不自毁弹体。
     *
     * <p>断言用"引信模块与宿主零件都还活着"来区分两条路：殉爆不写
     * {@code host.setDurability(0f)}，也不把两个模块一起归零。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void destroyedChargeCooksOff(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level, VARIANT_DELAYED);
        try {
            WarheadSubsystem warhead = warhead(part);
            var player = helper.makeMockPlayer(GameType.SURVIVAL);
            helper.assertTrue(warhead.onInteract(player) == SignalResult.CONSUME, "交互区直连应锁存一次起爆");
            helper.assertTrue(warhead.getDurability() > 0f, "锁存当刻不应起爆");

            warhead.routeDamage(WarheadSubsystem.CHARGE_MODULE, 999f);
            helper.assertTrue(module(warhead, WarheadSubsystem.CHARGE_MODULE).isDestroyed(),
                    "这一击应打掉装药模块");
            helper.assertTrue(module(warhead, WarheadSubsystem.FUZE_MODULE).getDurability() > 0f,
                    "引信此时应还完好");

            warhead.onTick();
            helper.assertFalse(warhead.isLatched(), "装药被毁应转成殉爆并清掉锁存");
            helper.assertTrue(module(warhead, WarheadSubsystem.FUZE_MODULE).getDurability() > 0f,
                    "殉爆只消耗装药，引信不应被归零，实际 "
                            + module(warhead, WarheadSubsystem.FUZE_MODULE).getDurability());
            helper.assertTrue(part.rootSubPart.getDurability() > 0f,
                    "殉爆不自毁宿主零件，实际 " + part.rootSubPart.getDurability());
            helper.succeed();
        } finally {
            part.discardUnattached();
        }
    }

    /**
     * T06：同频道双引脚（{@link SignalPins#ARMED} 布尔保险 + {@link SignalPins#DETONATE} 起爆事件）。
     * 未声明频道与无关引脚一律忽略；上保险拦截引爆；解保险后事件直接锁存且无需清槽；倒计时期间重新上保险不取消倒计时。
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void signalIgnitesWarheadOnce(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level, VARIANT_DELAYED);
        try {
            WarheadSubsystem warhead = warhead(part);
            StubSender sender = new StubSender();

            // 未声明的频道一律不响应：弹头的 control_inputs 没有宽接收的退路
            sender.sendSignalToTarget("car_control", SignalPins.ARMED, warhead, Boolean.FALSE);
            helper.assertTrue(warhead.isArmed(), "未声明的频道不得改写保险状态");
            sender.emitSignal("car_control", SignalPins.DETONATE, warhead, null);
            helper.assertFalse(warhead.isLatched(), "未声明的频道不应锁存起爆");

            // 声明过的频道上发送无关引脚（MOVE / POWER）既不改保险也不误触发引爆
            warhead.setArmed(false);
            sender.sendSignalToTarget(IGNITE_CHANNEL, SignalPins.MOVE, warhead,
                    new MoveInputSignal(new byte[6], new byte[6]));
            sender.sendSignalToTarget(IGNITE_CHANNEL, SignalPins.POWER, warhead, Boolean.TRUE);
            helper.assertFalse(warhead.isArmed(), "同频道无关引脚不得改动保险");
            helper.assertFalse(warhead.isLatched(), "同频道无关引脚不得触发起爆");

            // 保险关闭时发 DETONATE 被拦截
            sender.emitSignal(IGNITE_CHANNEL, SignalPins.DETONATE, warhead, null);
            helper.assertFalse(warhead.isLatched(), "上保险状态下 DETONATE 事件必须被拦截");
            helper.assertTrue(warhead.getPresentationValue("armed") == 0.0
                            && warhead.getPresentationValue("latched") == 0.0,
                    "MoLang armed/latched 读数应与保险和锁存状态一致");

            // 同频道写 ARMED = true 解保险，再发 DETONATE 事件立即锁存且保留 ARMED 槽位不清空
            sender.sendSignalToTarget(IGNITE_CHANNEL, SignalPins.ARMED, warhead, Boolean.TRUE);
            helper.assertTrue(warhead.isArmed() && warhead.isInteractable()
                            && warhead.getPresentationValue("armed") == 1.0,
                    "ARMED = true 应解开保险并点亮交互与 MoLang 读数");

            sender.emitSignal(IGNITE_CHANNEL, SignalPins.DETONATE, warhead, null);
            helper.assertTrue(warhead.isLatched(), "解保险后 DETONATE 应立即进入倒计时");
            helper.assertTrue(warhead.getPresentationValue("latched") == 1.0, "锁存后 latched 读数应为 1");
            helper.assertTrue(warhead.getDurability() > 0f,
                    "延期引信不应在点火当刻起爆，实际耐久 " + warhead.getDurability());
            helper.assertTrue(Boolean.TRUE.equals(warhead.getSignalValueFrom(IGNITE_CHANNEL, SignalPins.ARMED, sender)),
                    "事件起爆不得清空同频道的 ARMED 值槽");

            // 倒计时期间重新写 ARMED = false 仅切保险位，不取消已经锁存的倒计时
            sender.sendSignalToTarget(IGNITE_CHANNEL, SignalPins.ARMED, warhead, Boolean.FALSE);
            helper.assertFalse(warhead.isArmed(), "倒计时中保险位仍可被写入为 false");
            helper.assertTrue(warhead.isLatched(), "已锁存的倒计时不得因重新上保险而取消");

            sender.emitSignal(IGNITE_CHANNEL, SignalPins.DETONATE, warhead, null);
            helper.assertTrue(warhead.isLatched(), "已锁存的弹头不应被重复点火改变状态");
            helper.succeed();
        } finally {
            part.discardUnattached();
        }
    }

    /**
     * T05：弹头保险关闭时同步状态、交互拦截、存档持久化与撞击拦截契约。
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = IMPACT_TIMEOUT_TICKS)
    public static void warheadSafeBlocksAllTriggersSyncsAndPersists(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level, VARIANT);
        RegularPart mirrorPart = createPiece(level, VARIANT);
        RegularPart reloadPart = createPiece(level, VARIANT);
        WarheadSubsystem warhead = warhead(part);
        try {
            warhead.setArmed(false);
            helper.assertFalse(warhead.isArmed(), "setArmed(false) 应立即落盘为上保险");
            helper.assertFalse(warhead.isInteractable(), "上保险后 isInteractable() 必须为 false");
            helper.assertTrue(warhead.getPresentationValue("armed") == 0.0
                            && warhead.getPresentationValue("latched") == 0.0,
                    "上保险后 MoLang armed/latched 均为 0");

            // 同步数据打包至镜像实例（模拟客户端收到 DATA_ARMED_ID 同步）
            WarheadSubsystem mirror = warhead(mirrorPart);
            var synced = new ArrayList<SynchedEntityData.DataValue<?>>();
            warhead.forEachSyncedValue(synced::add);
            mirror.getSynchedData().assignValues(synced);
            helper.assertFalse(mirror.isArmed(), "客户端同步镜像应读到 isArmed() == false");
            helper.assertFalse(mirror.isInteractable(), "客户端同步镜像应对上保险弹头隐藏交互提示");
            helper.assertTrue(mirror.getPresentationValue("armed") == 0.0, "同步镜像 MoLang armed 读数为 0");

            // 存档往返保留保险关闭（覆盖 default_armed = true）
            CompoundTag saved = warhead.saveData(new CompoundTag());
            WarheadSubsystem reloaded = warhead(reloadPart);
            helper.assertTrue(reloaded.isArmed(), "默认变体新实例 default_armed 应为 true");
            reloaded.loadData(saved);
            helper.assertFalse(reloaded.isArmed(), "存档重载后必须保持 isArmed() == false");

            // 交互区点击被拦截
            Player player = helper.makeMockPlayer(GameType.SURVIVAL);
            helper.assertTrue(warhead.onInteract(player) == SignalResult.PASS
                            && !warhead.isLatched() && warhead.getDurability() > 0f,
                    "上保险时交互区点击不得锁存或起爆");
        } finally {
            mirrorPart.discardUnattached();
            reloadPart.discardUnattached();
        }

        // 物理撞击测试：以超过 min_impact_speed(4 m/s) 的速度撞地，上保险不得起爆
        BlockPos start = helper.absolutePos(new BlockPos(2, 8, 2));
        part.setTransform(new Transform().setTranslation(
                new Vector3f(start.getX() + .5f, start.getY(), start.getZ() + .5f)));
        VehicleCore vehicle = new VehicleCore(level, part);
        ObjectManager.addVehicle(vehicle);
        helper.runAtTickTime(IMPACT_TIMEOUT_TICKS, () -> {
            if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle);
        });

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(part.rootSubPart.body.isInWorld()
                                && part.rootSubPart.body.getLinearFactor(new Vector3f()).lengthSquared() > 0f,
                        "部件应已进入物理世界并解除地形等待；当前 " + diagnostics(part, warhead)))
                .thenExecute(() -> part.rootSubPart.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                    part.rootSubPart.body.setLinearVelocity(new Vector3f(0f, -6f, 0f));
                    part.rootSubPart.body.activate(true);
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(
                        part.rootSubPart.getPosition().y < start.getY() - 1.5f
                                && Math.abs(part.rootSubPart.getLinearVelocity().y) < 1.0f,
                        "等待上保险弹头落到模板地板并停稳；当前 " + diagnostics(part, warhead)))
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertFalse(warhead.isArmed(), "撞击不得改变保险状态");
                    helper.assertFalse(warhead.isLatched(), "上保险弹头撞地不得锁存");
                    helper.assertTrue(!warhead.isDestroyed() && warhead.getDurability() > 0f
                                    && part.rootSubPart.getDurability() > 0f,
                            "上保险弹头撞地不得自毁；当前 " + diagnostics(part, warhead));
                    if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle);
                })
                .thenSucceed();
    }

    /**
     * T07：服务端主线程通过座位 {@link ControlBinding} 与 {@link GuiToggleAction}/{@link GuiPulseAction}
     * 操控弹头双引脚，检查离座保持、座位停用释放、重复设置保险以及起爆归属。
     *
     * @param helper 游戏测试场景与断言入口
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void warheadControlBindingGuiActionAndDismountHold(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPartType seatPartType = PartDefinitions.regular(false)
                .get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ae86_seat"));
        RegularPart seatSource = PartFactory.createRegular(seatPartType,
                seatPartType.variants.keySet().iterator().next(), level);
        SeatSubsystem templateSeat = seatSource.getAllSubsystems().stream()
                .filter(SeatSubsystem.class::isInstance)
                .map(SeatSubsystem.class::cast)
                .findFirst()
                .orElseThrow();
        var seatAttr = templateSeat.getAttr();
        seatSource.discardUnattached();

        RegularPart part1 = createPiece(level, VARIANT_DELAYED);
        RegularPart part2 = createPiece(level, VARIANT_DELAYED);
        SeatSubsystem seat1 = new SeatSubsystem(part1.rootSubPart, "probe_warhead_seat_1", seatAttr);
        SeatSubsystem seat2 = new SeatSubsystem(part2.rootSubPart, "probe_warhead_seat_2", seatAttr);
        part1.rootSubPart.installSubsystem(seat1.getName(), seat1);
        part2.rootSubPart.installSubsystem(seat2.getName(), seat2);
        VehicleCore vehicle1 = new VehicleCore(level, part1);
        VehicleCore vehicle2 = new VehicleCore(level, part2);
        try {
            WarheadSubsystem warhead1 = warhead(part1);
            WarheadSubsystem warhead2 = warhead(part2);

            ControlBinding toggleArmed = new ControlBinding("key.b", BindingAction.TOGGLE,
                    IGNITE_CHANNEL, "armed", List.of("global"));
            ControlBinding pressDetonate = new ControlBinding("key.n", BindingAction.PRESS,
                    IGNITE_CHANNEL, "detonate", List.of("global"));
            GuiToggleAction guiArmed = new GuiToggleAction("Safety", IGNITE_CHANNEL, "armed", List.of("global"));
            GuiPulseAction guiDetonate = new GuiPulseAction("Detonate", IGNITE_CHANNEL, "detonate", List.of("global"));
            ControlGroup base = new ControlGroup("base", ControlMode.INHERIT,
                    Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of(toggleArmed, pressDetonate));
            seat1.setControlGroupSet(new ControlGroupSet(base, List.of(), List.of(guiArmed, guiDetonate), -1));

            Player player = helper.makeMockPlayer(GameType.SURVIVAL);
            seat1.attachForSwitch(player);

            // 开关随座位保持，停用座位才释放保险引脚。
            warhead1.setArmed(false);
            seat1.sendBindingSignal(0, 0);
            helper.assertTrue(warhead1.isArmed(), "ControlBinding(TOGGLE -> armed) 应将弹头解保险");
            seat1.detachForSwitch(player);
            seat1.onTick();
            helper.assertTrue(Boolean.TRUE.equals(warhead1.getSignalChannel(IGNITE_CHANNEL, SignalPins.ARMED).get(seat1))
                            && guiArmed.isActive() && warhead1.isArmed() && !warhead1.isLatched(),
                    "离座后按键设定须保持，面板与保险引脚一致且不得发出起爆脉冲");
            seat1.setActive(false);
            helper.assertTrue(warhead1.getSignalChannel(IGNITE_CHANNEL, SignalPins.ARMED).get(seat1)
                            == EmptySignal.INSTANCE,
                    "停用座位应将绑定频道上的 ARMED 槽位清为 EmptySignal");
            helper.assertTrue(warhead1.isArmed(), "全部来源释放为 EmptySignal 后必须保持当前保险状态不突变");
            seat1.setActive(true);
            helper.assertTrue(Boolean.TRUE.equals(warhead1.getSignalChannel(IGNITE_CHANNEL, SignalPins.ARMED).get(seat1))
                            && !warhead1.isLatched(), "无人座位重新启用时恢复开关且不得重放脉冲");

            // 乘员接管后通过面板上保险，按键起爆请求应被拦截。
            seat1.attachForSwitch(player);
            helper.assertTrue(seat1.executeGuiAction(0, GuiActionType.TOGGLE, 1f), "GUI 请求解保险");
            helper.assertTrue(warhead1.isArmed(), "GUI 请求后应保持解保险");
            helper.assertTrue(seat1.executeGuiAction(0, GuiActionType.TOGGLE, 1f) && warhead1.isArmed(),
                    "重复的解保险请求应保持解保险");
            helper.assertFalse(seat1.executeGuiAction(0, GuiActionType.TOGGLE, Float.NaN), "拒绝非数开关值");
            helper.assertFalse(seat1.executeGuiAction(0, GuiActionType.TOGGLE, .5f), "拒绝非二值开关请求");
            helper.assertTrue(guiArmed.isActive() && warhead1.isArmed(), "非法目标不得改变开关和设备状态");
            helper.assertTrue(seat1.executeGuiAction(0, GuiActionType.TOGGLE, 0f), "GUI 请求上保险");
            helper.assertFalse(warhead1.isArmed(), "GuiToggleAction 应能重新上保险");
            helper.assertTrue(seat1.executeGuiAction(0, GuiActionType.TOGGLE, 0f) && !warhead1.isArmed(),
                    "重复的上保险请求应保持上保险");
            seat1.sendBindingSignal(1, 0);
            helper.assertFalse(warhead1.isLatched(), "上保险后 Binding PRESS(detonate) 必须被拦截");

            // 3. 重新解保险后经 ControlBinding(PRESS -> detonate) 触发，正确归属乘客
            helper.assertTrue(seat1.executeGuiAction(0, GuiActionType.TOGGLE, 1f), "重新解保险");
            helper.assertTrue(warhead1.isArmed(), "重新解保险后 isArmed 应为 true");
            seat1.sendBindingSignal(1, 0);
            helper.assertTrue(warhead1.isLatched(), "解保险后 Binding PRESS(detonate) 应锁存起爆");
            helper.assertTrue(warhead1.getPendingOwner() == player,
                    "经座位按键触发的起爆必须归属当前乘客");

            // 4. 经 GuiPulseAction(detonate) 触发同样正确归属乘客
            GuiToggleAction guiArmed2 = new GuiToggleAction("Safety", IGNITE_CHANNEL, "armed", List.of("global"));
            GuiPulseAction guiDetonate2 = new GuiPulseAction("Detonate", IGNITE_CHANNEL, "detonate", List.of("global"));
            ControlGroup emptyBase = new ControlGroup("base", ControlMode.INHERIT,
                    Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), List.of());
            var secondary = new ControlGroup("secondary", ControlMode.INHERIT, List.of());
            seat2.setControlGroupSet(new ControlGroupSet(emptyBase, List.of(secondary), List.of(guiArmed2, guiDetonate2), -1));
            seat2.attachForSwitch(player);
            warhead2.setArmed(false);
            helper.assertTrue(seat2.executeGuiAction(0, GuiActionType.TOGGLE, 1f) && warhead2.isArmed(),
                    "GuiToggleAction 解保险");
            seat2.setControlGroupSet(seat2.getControlGroupSet().withActiveIndex(0));
            helper.assertTrue(Boolean.TRUE.equals(warhead2.getSignalChannel(IGNITE_CHANNEL, SignalPins.ARMED).get(seat2))
                            && warhead2.isArmed() && !warhead2.isLatched(),
                    "切组时设备保持解保险且脉冲没有触发");
            helper.assertTrue(seat2.executeGuiAction(0, GuiActionType.TOGGLE, 0f) && !warhead2.isArmed(),
                    "切组后仍可上保险");
            helper.assertTrue(seat2.executeGuiAction(0, GuiActionType.TOGGLE, 1f) && warhead2.isArmed(),
                    "切组后仍可解保险");
            helper.assertTrue(seat2.executeGuiAction(1, GuiActionType.PULSE, 0f), "GuiPulseAction 发 detonate 事件");
            helper.assertTrue(warhead2.isLatched() && warhead2.getPendingOwner() == player,
                    "经 GUI 脉冲触发的起爆必须锁存并归属当前乘客");
            helper.succeed();
        } finally {
            vehicle1.onRemoveFromLevel();
            vehicle2.onRemoveFromLevel();
        }
    }

    /**
     * 最小信号发送者：只给值车道提供一个可用的槽位键，不参与任何路由。
     *
     * <p>{@link ISignalSender} 的抽象方法只有两张目标表，其余都是 default，因此一个空记录就够；
     * 本用例验的是接收侧（频道筛选与槽位消费），不需要真的把信号发出去。</p>
     */
    private record StubSender() implements ISignalSender {
        @Override
        public Map<String, List<String>> getTargetNames() {
            return Map.of();
        }

        @Override
        public Map<String, Map<String, ISignalReceiver>> getTargets() {
            return Map.of();
        }
    }

    /**
     * 取一个模块。
     *
     * @param warhead 弹头子系统
     * @param name    模块名
     * @return 该模块实例，非空；子系统没有声明该模块时抛出异常（用例的夹具错误，不是被测行为）
     */
    private static SubModule module(WarheadSubsystem warhead, String name) {
        SubModule module = warhead.getModule(name);
        if (module == null) throw new IllegalStateException("弹头缺少模块 '" + name + "'");
        return module;
    }

    /**
     * 起爆没有发生时打印的现场：位置、速度、耐久与命中箱活性。
     *
     * <p>撞击用例失败只有两种形状——零件根本没进物理世界，或者进了但速度没到门槛、
     * 引信框已被 {@code condition} 关掉。这几组读数足以区分。</p>
     *
     * @param part    探针部件
     * @param warhead 弹头子系统
     * @return 一行可读的现场描述
     */
    private static String diagnostics(RegularPart part, WarheadSubsystem warhead) {
        SubPart host = part.rootSubPart;
        return "pos=" + host.getPresentationPosition()
                + " vel=" + host.getLinearVelocity()
                + " durability=" + warhead.getDurability()
                + " activeBoxes=" + host.hitBoxes.entrySet().stream()
                .filter(entry -> entry.getValue().isActive())
                .map(Map.Entry::getKey)
                .toList();
    }
}
