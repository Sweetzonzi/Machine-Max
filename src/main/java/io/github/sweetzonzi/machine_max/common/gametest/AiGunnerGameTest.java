package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AiGunnerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AiGunnerSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AiGunnerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;

/**
 * 在真实服务端世界验证无人炮手的选敌、视线与火控信号接线。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class AiGunnerGameTest {

    private static final String BATCH = "mmAiGunner";
    private static final String TEMPLATE = "part_foundation";
    private static final String CONTROLLER_NAME = "subsystem.machine_max.main_controller";
    /** 通用用例的型号：未配置点射节奏，扳机位因此恒为真。 */
    private static final String DEFAULT_MODEL = "machine_max:basic_ai_gunner";
    /** 点射用例的型号：带 `burst_ticks` / `burst_pause_ticks` 的实战调校。 */
    private static final String BURST_MODEL = "mute_steel:standard_ai_gunner";

    /**
     * 用例由框架调用静态入口，无需构造测试类。
     */
    private AiGunnerGameTest() {
    }

    /**
     * 在服务端主线程验证最近目标、目标保持、失效重选和信号槽隔离。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void selectsNearestPlayerHoldsTargetAndReleasesLostTarget(GameTestHelper helper) {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        Player nearest = addPlayer(helper, GameType.SURVIVAL, origin.add(4, 0, 0));
        Player farther = addPlayer(helper, GameType.SURVIVAL, origin.add(9, 0, 0));
        try {
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), nearest, true,
                    "首轮扫描应选择最近的合格玩家");
            AimInputSignal seatAim = new AimInputSignal(origin.add(0, 0, 3), Vec2.ZERO,
                    AimTargetState.Mode.WORLD, true, 0);
            fixture.seat().sendSignalToTarget(AiGunnerSubsystem.CONTROL_CHANNEL, fixture.weapon(), seatAim);

            farther.moveTo(origin.x + 2, origin.y, origin.z, 0, 0);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), nearest, true,
                    "当前目标仍有效时，不因出现更近候选而切换");

            nearest.discard();
            helper.assertTrue(!EntityTarget.of(nearest).isLockable(), "移除的实体不可继续锁定");
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), farther, true,
                    "当前目标失效后应立即选择新的最近目标");

            farther.discard();
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), AiGunnerSubsystem.CONTROL_CHANNEL, fixture.ai())
                            == EmptySignal.INSTANCE,
                    "没有可用目标时撤销 AI 自己的控制输入");
            helper.assertTrue(delivered(fixture.weapon(), AiGunnerSubsystem.CONTROL_CHANNEL, fixture.seat()) == seatAim,
                    "清理 AI 的控制输入时不得覆盖座位发送者的槽位");
            helper.succeed();
        } finally {
            nearest.discard();
            farther.discard();
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程验证扫描半径外的玩家不会收到瞄准和开火响应。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void ignoresPlayersBeyondScanRange(GameTestHelper helper) {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        Player outside = addPlayer(helper, GameType.SURVIVAL, origin.add(40, 0, 0));
        try {
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), AiGunnerSubsystem.CONTROL_CHANNEL, fixture.ai()) == null,
                    "扫描距离以外的玩家不能成为目标，也不得触发开火");
            helper.succeed();
        } finally {
            outside.discard();
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程验证默认敌我筛选会排除创造模式与旁观模式玩家。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void ignoresCreativeAndSpectatorPlayers(GameTestHelper helper) {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        Player creative = addPlayer(helper, GameType.CREATIVE, origin.add(3, 0, 0));
        Player spectator = addPlayer(helper, GameType.SPECTATOR, origin.add(4, 0, 0));
        try {
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), AiGunnerSubsystem.CONTROL_CHANNEL, fixture.ai()) == null,
                    "创造与旁观者玩家都不是首版敌对目标，也不得输出开火请求");
            helper.succeed();
        } finally {
            creative.discard();
            spectator.discard();
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程验证调试命令的查询、设置及选敌效果。结束时恢复开关。
     *
     * @param helper 测试场地和断言助手
     * @throws com.mojang.brigadier.exceptions.CommandSyntaxException 查询命令无法解析或执行时抛出
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void creativePlayersCanBeEnabledAsTargetsForTesting(GameTestHelper helper) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        Player creative = addPlayer(helper, GameType.CREATIVE, origin.add(3, 0, 0));
        boolean previous = AiGunnerSubsystem.areCreativePlayersHostile();
        try {
            helper.getLevel().getServer().getCommands().performPrefixedCommand(
                    helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel()),
                    "mm ai hostile creative_players true");
            int queryResult = helper.getLevel().getServer().getCommands().getDispatcher().execute(
                    "mm ai hostile creative_players",
                    helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel()));
            helper.assertTrue(queryResult > 0, "省略布尔参数时应能查询创造模式玩家敌对状态");
            helper.assertTrue(AiGunnerSubsystem.areCreativePlayersHostile(),
                    "调试命令应开启创造模式玩家目标开关");
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), creative, true,
                    "调试开关启用后，创造模式玩家可以成为目标");
            helper.succeed();
        } finally {
            AiGunnerSubsystem.setCreativePlayersHostile(previous);
            creative.discard();
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程验证挡住扫描视线的方块会阻止 AI 获取目标。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void blockOcclusionPreventsTargetAcquisition(GameTestHelper helper) {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        Player player = addPlayer(helper, GameType.SURVIVAL, origin.add(8, 0, 0));
        BlockPos obstruction = BlockPos.containing(origin.x + 4, origin.y, origin.z);
        BlockState previous = helper.getLevel().getBlockState(obstruction);
        helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
        try {
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), AiGunnerSubsystem.CONTROL_CHANNEL, fixture.ai()) == null,
                    "实体与扫描点之间有方块时不可发现");
            helper.succeed();
        } finally {
            // 同一批次的其它用例共用这个世界坐标，遮挡方块必须还原，否则会挡住它们 +X 方向的视线。
            helper.getLevel().setBlockAndUpdate(obstruction, previous);
            player.discard();
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程验证非玩家活物同样是合法目标，并持续请求开火。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void targetsVisibleLivingEntities(GameTestHelper helper) {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        // 各用例共用世界原点附近的绝对坐标，先把扫描走廊清空，避免其它用例留下的方块改变视线结论。
        for (int dx = 1; dx <= 5; dx++) {
            helper.getLevel().setBlockAndUpdate(
                    BlockPos.containing(origin.x + dx, origin.y, origin.z), Blocks.AIR.defaultBlockState());
        }
        LivingEntity husk = addMob(helper, EntityType.HUSK, origin.add(5, 0, 0));
        try {
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), husk, true,
                    "可见的活物应成为目标并持续请求开火");
            helper.succeed();
        } finally {
            husk.discard();
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程验证隐身活物不可见，不会被选为目标。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void ignoresInvisibleLivingEntities(GameTestHelper helper) {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        LivingEntity husk = addMob(helper, EntityType.HUSK, origin.add(5, 0, 0));
        husk.setInvisible(true);
        try {
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), AiGunnerSubsystem.CONTROL_CHANNEL, fixture.ai()) == null,
                    "隐身活物不可成为目标，也不得请求开火");
            helper.succeed();
        } finally {
            husk.discard();
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程验证型号配置的点射节奏：连打段每 tick 请求开火，停火段只投瞄准点，一轮走完重新起手。
     * <p>
     * 节奏长度全部读自型号静态属性，用例不固定任何调校数值；内容作者改配置时这里跟随变化。
     * 停火段仍要断言瞄准点在更新，否则"停火"就变成了"松手不管"，炮塔不会在间歇里继续收敛。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 400)
    public static void burstRhythmAlternatesFireAndPause(GameTestHelper helper) {
        Fixture fixture = createFixture(helper, BURST_MODEL);
        AiGunnerSubsystemStaticAttr model = fixture.attr().getStaticAttribute();
        int burstTicks = model.getBurstTicks();
        int pauseTicks = model.getBurstPauseTicks();
        helper.assertTrue(burstTicks > 0,
                "夹具型号 " + BURST_MODEL + " 应配置点射节奏（burst_ticks > 0），否则本用例没有可断言的连打段");
        Vec3 origin = position(fixture.host());
        for (int dx = 1; dx <= 5; dx++) {
            helper.getLevel().setBlockAndUpdate(
                    BlockPos.containing(origin.x + dx, origin.y, origin.z), Blocks.AIR.defaultBlockState());
        }
        Mob cow = addMob(helper, EntityType.COW, origin.add(5, 0, 0));
        // 关掉 AI 让目标停在原地：本用例只验证节奏，视线与距离必须整段保持成立。
        cow.setNoAi(true);
        try {
            for (int tick = 0; tick < burstTicks + pauseTicks; tick++) {
                fixture.ai().onTick();
                boolean expectedFiring = tick < burstTicks;
                assertAim(helper, fixture.weapon(), fixture.ai(), cow, expectedFiring,
                        "点射第 " + tick + " tick 的扳机位应为 " + expectedFiring);
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "一轮连打与停火走完后应从第一轮连打重新起手");
            helper.succeed();
        } finally {
            cow.discard();
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程给现有炮塔接入无人炮手，复用其座椅和武器控制器。
     *
     * @param helper 提供场地位置及服务端世界的测试助手
     * @return 用于选敌和信号断言的装配体；调用者负责清理
     */
    private static Fixture createFixture(GameTestHelper helper) {
        return createFixture(helper, DEFAULT_MODEL);
    }

    /**
     * 在服务端主线程给现有炮塔接入指定型号的无人炮手。
     *
     * @param helper 提供场地位置及服务端世界的测试助手
     * @param modelName 已登记的无人炮手静态型号 ID
     * @return 用于选敌和信号断言的装配体；调用者负责清理
     */
    private static Fixture createFixture(GameTestHelper helper, String modelName) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("t90a:t90a_turret"));
        RegularPart part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        SubPart turret = part.subParts.get("sub_part.machine_max.main");
        AiGunnerSubsystemAttr attr = new AiGunnerSubsystemAttr(
                ResourceLocation.parse(modelName),
                Map.of(AiGunnerSubsystem.CONTROL_CHANNEL, List.of(CONTROLLER_NAME)));
        AiGunnerSubsystem ai = new AiGunnerSubsystem(turret, "subsystem.machine_max.ai_gunner", attr);
        turret.installSubsystem("subsystem.machine_max.ai_gunner", ai);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        WeaponControllerSubsystem weapon = (WeaponControllerSubsystem) turret.findOwnSubsystem(CONTROLLER_NAME);
        SeatSubsystem seat = (SeatSubsystem) turret.findOwnSubsystem("subsystem.machine_max.gunner_seat");
        return new Fixture(vehicle, turret, ai, weapon, seat, attr);
    }

    /**
     * 在服务端主线程向测试世界加入指定游戏模式的模拟玩家。
     *
     * @param helper 测试世界和模拟玩家工厂
     * @param gameType 模拟玩家的游戏模式
     * @param position 出生点的世界坐标（格）
     * @return 已加入测试世界的玩家；加入失败时触发断言
     */
    private static Player addPlayer(GameTestHelper helper, GameType gameType, Vec3 position) {
        Player player = helper.makeMockPlayer(gameType);
        player.moveTo(position.x, position.y, position.z, 0, 0);
        helper.assertTrue(helper.getLevel().addFreshEntity(player), "模拟玩家应成功加入测试世界");
        return player;
    }

    /**
     * 在服务端主线程向测试世界加入指定类型的活物。
     *
     * @param helper 测试世界和实体工厂
     * @param type 要生成的活物类型
     * @param position 出生点的世界坐标（格）
     * @return 已加入测试世界的活物；创建或加入失败时触发断言
     */
    private static Mob addMob(GameTestHelper helper, EntityType<? extends Mob> type, Vec3 position) {
        Mob mob = type.create(helper.getLevel());
        helper.assertTrue(mob != null, "测试活物应能创建");
        mob.moveTo(position.x, position.y, position.z, 0, 0);
        helper.assertTrue(helper.getLevel().addFreshEntity(mob), "测试活物应成功加入测试世界");
        return mob;
    }

    /**
     * 在服务端主线程将子零件位置转换为实体查询所用的向量。
     *
     * @param subPart 提供位置的宿主子零件
     * @return 子零件位置的世界坐标（格）
     */
    private static Vec3 position(SubPart subPart) {
        var point = subPart.getPosition();
        return new Vec3(point.x, point.y, point.z);
    }

    /**
     * 在服务端主线程核对目标接口与火控收到的那一条复合信号：瞄准点、扳机位与类型。
     *
     * @param helper 当前用例的断言助手
     * @param weapon 接收控制输入的武器控制器
     * @param ai 发送控制信号的无人炮手
     * @param expected 应被选中的活物
     * @param expectedFiring 期望的扳机位
     * @param message 断言失败时附带的场景说明
     */
    private static void assertAim(GameTestHelper helper,
                                  WeaponControllerSubsystem weapon,
                                  AiGunnerSubsystem ai,
                                  LivingEntity expected,
                                  boolean expectedFiring,
                                  String message) {
        Object signal = delivered(weapon, AiGunnerSubsystem.CONTROL_CHANNEL, ai);
        helper.assertTrue(signal instanceof AimInputSignal, message + "（必须输出 AimInputSignal）");
        EntityTarget target = EntityTarget.of(expected);
        helper.assertTrue(target.entity() == expected, "EntityTarget 应直接返回原版实体");
        helper.assertTrue(target.point(1).distanceToSqr(expected.getBoundingBox().getCenter()) < 1.0e-6,
                "tick 末瞄准点应为实体包围盒中心");
        AimInputSignal aim = (AimInputSignal) signal;
        helper.assertTrue(aim.aimPoint.distanceToSqr(target.point(1)) < 1.0e-6,
                message + "（瞄准点应取实体包围盒中心）");
        helper.assertTrue(aim.firing == expectedFiring, message + "（扳机位应等于期望值）");
    }

    /**
     * 在服务端主线程按发送者读取指定输入槽，不混入其它来源的信号。
     *
     * @param receiver 信号接收者
     * @param channel 待读取的频道名称
     * @param sender 槽位所属的信号发送者
     * @return 该槽位的信号值；频道或槽位为空时返回 {@code null}
     */
    private static Object delivered(ISignalReceiver receiver, String channel, ISignalSender sender) {
        SignalChannel slot = receiver.getSignalInputChannels().get(channel);
        return slot == null ? null : slot.get(sender);
    }

    private record Fixture(VehicleCore vehicle, SubPart host, AiGunnerSubsystem ai,
                           WeaponControllerSubsystem weapon, SeatSubsystem seat, AiGunnerSubsystemAttr attr) {
    }
}
