package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem.Settings;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.FireAllocationAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreTable;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.registry.MMEntities;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 在真实服务端世界验证 basic_ai 的选敌、视线、目标关系表与火控信号接线。
 * <p>
 * 目标关系用例用 {@code machine_max_test:} 命名空间的探针型号：通用探针每 tick 可重扫，换队探针把
 * 重扫间隔拉到 200 tick 并带点射节奏；计分板队伍使用用例专名，退出时连同模拟实体一起还原。
 * <p>
 * 两条夹具纪律：所有造实体都发生在 {@code try} 之内，收尾统一用 {@link #discard(Entity)}——本批次的
 * 用例共用同一块世界坐标，任何一次提前抛异常留下的活物都会成为后续用例的候选目标；要让活物隐身必须走
 * {@link #makeInvisible(LivingEntity)}，{@code Entity#setInvisible} 会被原版下一个 tick 按药水效果重写。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BasicAiGameTest {

    private static final String BATCH = "mmBasicAi";
    private static final String TEMPLATE = "part_foundation";
    private static final String CONTROLLER_NAME = "subsystem.machine_max.main_controller";
    /** 用例自己声明的瞄准频道：接线由夹具的 `aim_outputs` 给出，AI 不认频道名。 */
    private static final String CONTROL_CHANNEL = "crew_gunner_control";
    /** 通用用例的型号：未配置 `decide`，交战门等于扫描半径，扳机位恒为真。 */
    private static final String DEFAULT_MODEL = "machine_max:basic_ai_gunner";
    /** 被测 AI 的子系统名；第二台用另一名字，信号槽因此按发送者分开。 */
    private static final String AI_NAME = "subsystem.machine_max.ai_gunner";
    private static final String SECOND_AI_NAME = "subsystem.machine_max.ai_gunner_secondary";
    private static final String TURRET_PART = "t90a:t90a_turret";
    private static final String TURRET_SUB_PART = "sub_part.machine_max.main";
    private static final String GUNNER_SEAT = "subsystem.machine_max.gunner_seat";
    /** 目标关系用例的探针型号：每 tick 都可以重扫，用来验证规则表的经久行为。 */
    private static final ResourceLocation PROBE_DEFINITION =
            ResourceLocation.parse("machine_max_test:basic_ai_probe");
    /** 带点射节奏的探针型号：扫描 48、交战 32，连打 5 tick、停火 5 tick。 */
    private static final ResourceLocation BURST_PROBE_DEFINITION =
            ResourceLocation.parse("machine_max_test:basic_ai_burst_probe");
    /** 各用例按需注册的探针型号，退出时连同 {@link #PROBE_DEFINITION} 一起移除。 */
    private static final List<ResourceLocation> EXTRA_PROBE_DEFINITIONS = new ArrayList<>();
    /** 目标关系用例专用的计分板队伍名，避免与真实内容或其它用例互相影响。 */
    private static final String BLUE_TEAM = "mm_ai_test_blue";
    private static final String RED_TEAM = "mm_ai_test_red";
    /** 隐身用例给药水效果的时长（tick）：用例只活几 tick，取一分钟免得中途过期。 */
    private static final int INVISIBILITY_TICKS = 20 * 60;

    /**
     * 用例由框架调用静态入口，无需构造测试类。
     */
    private BasicAiGameTest() {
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
        Player nearest = null;
        Player farther = null;
        try {
            nearest = addPlayer(helper, GameType.SURVIVAL, origin.add(4, 0, 0));
            farther = addPlayer(helper, GameType.SURVIVAL, origin.add(9, 0, 0));
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), nearest, true,
                    "首轮扫描应选择最近的合格玩家");
            AimInputSignal seatAim = new AimInputSignal(origin.add(0, 0, 3), Vec2.ZERO,
                    AimTargetState.Mode.WORLD, true, 0);
            fixture.seat().sendSignalToTarget(CONTROL_CHANNEL, fixture.weapon(), seatAim);

            farther.moveTo(origin.x + 2, origin.y, origin.z, 0, 0);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), nearest, true,
                    "当前目标仍有效时，不因出现更近候选而切换");

            discard(nearest);
            helper.assertTrue(!EntityTarget.of(nearest).isLockable(), "移除的实体不可继续锁定");
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), farther, true,
                    "当前目标失效后应立即选择新的最近目标");

            discard(farther);
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai())
                            == EmptySignal.INSTANCE,
                    "没有可用目标时撤销 AI 自己的控制输入");
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.seat()) == seatAim,
                    "清理 AI 的控制输入时不得覆盖座位发送者的槽位");
            helper.succeed();
        } finally {
            discard(nearest);
            discard(farther);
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
        Player outside = null;
        try {
            outside = addPlayer(helper, GameType.SURVIVAL, origin.add(40, 0, 0));
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai()) == null,
                    "扫描距离以外的玩家不能成为目标，也不得触发开火");
            helper.succeed();
        } finally {
            discard(outside);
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
        Player creative = null;
        Player spectator = null;
        try {
            creative = addPlayer(helper, GameType.CREATIVE, origin.add(3, 0, 0));
            spectator = addPlayer(helper, GameType.SPECTATOR, origin.add(4, 0, 0));
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai()) == null,
                    "创造与旁观者玩家都不是首版敌对目标，也不得输出开火请求");
            helper.succeed();
        } finally {
            discard(creative);
            discard(spectator);
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 在服务端主线程验证调试命令的查询、选敌及关系变化后的信号撤销。结束时恢复开关。
     *
     * @param helper 测试场地和断言助手
     * @throws com.mojang.brigadier.exceptions.CommandSyntaxException 查询命令无法解析或执行时抛出
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void creativePlayersCanBeEnabledAsTargetsForTesting(GameTestHelper helper) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        Player creative = null;
        boolean previous = BasicAiSubsystem.areCreativePlayersHostile();
        try {
            creative = addPlayer(helper, GameType.CREATIVE, origin.add(3, 0, 0));
            helper.getLevel().getServer().getCommands().performPrefixedCommand(
                    helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel()),
                    "mm ai hostile creative_players true");
            int queryResult = helper.getLevel().getServer().getCommands().getDispatcher().execute(
                    "mm ai hostile creative_players",
                    helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel()));
            helper.assertTrue(queryResult > 0, "省略布尔参数时应能查询创造模式玩家敌对状态");
            helper.assertTrue(BasicAiSubsystem.areCreativePlayersHostile(),
                    "调试命令应开启创造模式玩家目标开关");
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), creative, true,
                    "调试开关启用后，创造模式玩家可以成为目标");

            BasicAiSubsystem.setCreativePlayersHostile(false);
            fixture.ai().onTick();
            helper.assertTrue(EntityTarget.of(creative).isLockable(), "回到中立后玩家本身仍可被锁定");
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai()) == EmptySignal.INSTANCE,
                    "已选目标变回中立时，应在当 tick 撤销 AI 的瞄准和开火请求");
            helper.succeed();
        } finally {
            BasicAiSubsystem.setCreativePlayersHostile(previous);
            discard(creative);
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
        Player player = null;
        BlockPos obstruction = BlockPos.containing(origin.x + 4, origin.y, origin.z);
        BlockState previous = helper.getLevel().getBlockState(obstruction);
        helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
        try {
            player = addPlayer(helper, GameType.SURVIVAL, origin.add(8, 0, 0));
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai()) == null,
                    "实体与扫描点之间有方块时不可发现");
            helper.succeed();
        } finally {
            // 同一批次的其它用例共用这个世界坐标，遮挡方块必须还原，否则会挡住它们 +X 方向的视线。
            helper.getLevel().setBlockAndUpdate(obstruction, previous);
            discard(player);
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
        LivingEntity husk = null;
        try {
            husk = addMob(helper, EntityType.HUSK, origin.add(5, 0, 0));
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), husk, true,
                    "可见的活物应成为目标并持续请求开火");
            helper.succeed();
        } finally {
            discard(husk);
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /**
     * 验证 basic_ai 可以锁定另一辆载具的实体代理，但不会把自身代理当成目标。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void targetsOtherVehicleButNotItsOwnProxy(GameTestHelper helper) {
        Fixture fixture = createFixture(helper);
        Vec3 origin = position(fixture.host());
        for (int dx = 1; dx <= 5; dx++) {
            helper.getLevel().setBlockAndUpdate(
                    BlockPos.containing(origin.x + dx, origin.y, origin.z), Blocks.AIR.defaultBlockState());
        }
        MMVehicleEntity ownActor = new MMVehicleEntity(helper.getLevel(), fixture.vehicle());
        ownActor.moveTo(origin.x, origin.y, origin.z, 0, 0);
        MMVehicleEntity unboundActor = new MMVehicleEntity(MMEntities.MM_VEHICLE_ENTITY.get(), helper.getLevel());
        unboundActor.moveTo(origin.x + 4, origin.y, origin.z, 0, 0);
        var targetType = PartDefinitions.regular(false).get(ResourceLocation.parse(TURRET_PART));
        RegularPart targetPart = PartFactory.createRegular(
                targetType, targetType.variants.keySet().iterator().next(), helper.getLevel());
        VehicleCore targetVehicle = new VehicleCore(helper.getLevel(), targetPart);
        try {
            targetVehicle.setPos(origin.add(10, 0, 0));
            helper.assertTrue(ObjectManager.registerVehicle(targetVehicle), "第二辆载具应成功登记");
            targetVehicle.maintainActorEntity();
            MMVehicleEntity otherActor = Objects.requireNonNull(
                    targetVehicle.getActorEntity(), "第二辆载具应创建实体代理");
            helper.assertTrue(helper.getLevel().addFreshEntity(ownActor), "自身载具代理应进入测试世界");
            helper.assertTrue(helper.getLevel().addFreshEntity(unboundActor), "未绑定代理应进入测试世界");
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), otherActor, true,
                    "应跳过自身代理和未绑定代理，并锁定另一辆有效载具");
            helper.succeed();
        } finally {
            discard(ownActor);
            discard(unboundActor);
            ObjectManager.removeVehicle(targetVehicle, false);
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
        LivingEntity husk = null;
        try {
            husk = addMob(helper, EntityType.HUSK, origin.add(5, 0, 0));
            makeInvisible(husk);
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai()) == null,
                    "隐身活物不可成为目标，也不得请求开火");
            helper.succeed();
        } finally {
            discard(husk);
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
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, BURST_PROBE_DEFINITION);
        BasicAiSubsystemStaticAttr model = fixture.attr().getStaticAttribute();
        int burstTicks = model.getBurstTicks();
        int pauseTicks = model.getBurstPauseTicks();
        helper.assertTrue(burstTicks > 0,
                "夹具型号 " + BURST_PROBE_DEFINITION + " 应配置点射节奏（decide.fire_allocation.burst_ticks > 0），否则本用例没有可断言的连打段");
        Vec3 origin = position(fixture.host());
        for (int dx = 1; dx <= 5; dx++) {
            helper.getLevel().setBlockAndUpdate(
                    BlockPos.containing(origin.x + dx, origin.y, origin.z), Blocks.AIR.defaultBlockState());
        }
        Mob cow = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(5, 0, 0));
            // 关掉 AI 让目标停在原地：本用例只验证节奏，视线与距离必须整段保持成立。
            cow.setNoAi(true);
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
            discard(cow);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证交战距离门：扫描半径内、交战距离外的目标只跟瞄不开火，进到门内才请求开火。
     * <p>
     * 两个距离都读自型号静态属性，用例不固定任何调校数值；内容作者改配置时这里跟随变化。
     * 交战门外必须仍有瞄准点，否则"等待目标靠近"就变成了"没看见目标"。
     * <p>
     * 目标沿竖直方向摆放：这条轴上没有方块，视线天然通畅，用例因此不需要改动测试场地的地块——
     * 横向挖通道会伸进相邻批次的场地，把别人的平台挖穿。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void tracksTargetOutsideEngageRangeWithoutFiring(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, BURST_PROBE_DEFINITION);
        BasicAiSubsystemStaticAttr model = fixture.attr().getStaticAttribute();
        float engageRange = model.getEngageRange();
        float scanRange = model.getScanRange();
        helper.assertTrue(engageRange < scanRange,
                "夹具型号 " + BURST_PROBE_DEFINITION + " 应把 decide.engage_range 配在 observe.scan_range 以内，否则本用例没有可断言的交战门外区间");
        Vec3 origin = position(fixture.host());
        // 目标悬在两个距离之间：扫描得到，但还没进交战门。
        double trackDistance = (engageRange + scanRange) / 2.0;
        Mob cow = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(0, trackDistance, 0));
            // 关掉 AI 并去掉重力，让目标停在空中：本用例只验证距离门，视线与距离必须整段保持成立。
            cow.setNoAi(true);
            cow.setNoGravity(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, false,
                    "交战门外的目标应继续跟瞄，但不得请求开火");
            cow.moveTo(origin.x, origin.y + 4, origin.z, 0, 0);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "目标进入交战门后应开始请求开火");
            helper.succeed();
        } finally {
            discard(cow);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /** 在服务端主线程验证只跟瞄的远处目标不会挡住后来进入交战距离的敌对目标。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void prioritizesEngageableTargetOverDistantTrack(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, BURST_PROBE_DEFINITION);
        BasicAiSubsystemStaticAttr model = fixture.attr().getStaticAttribute();
        Vec3 origin = position(fixture.host());
        double trackDistance = (model.getEngageRange() + model.getScanRange()) / 2.0;
        Mob far = null;
        Mob near = null;
        try {
            far = addMob(helper, EntityType.COW, origin.add(0, trackDistance, 0));
            near = addMob(helper, EntityType.COW, origin.add(0, 4, 0));
            makeInvisible(near);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), far, false, "起初只有远处目标可跟瞄");

            makeVisible(near);
            for (int tick = 0; tick < model.getScanIntervalTicks(); tick++) {
                fixture.ai().onTick();
            }
            assertAim(helper, fixture.weapon(), fixture.ai(), near, true,
                    "下一轮扫描应让可交战目标取代仍可见但够不到的目标");
            helper.succeed();
        } finally {
            discard(near);
            discard(far);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证队伍规则：更近的友方与未知目标都不压过较远的敌对目标，且保持中的目标
     * 不因出现更近的非敌对目标而切换。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void teamRulesSelectHostileAndKeepItOverNearerOtherRelations(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("team_rules", """
                [{"type":"team","relation":"friendly","name":"mm_ai_test_blue"},
                 {"type":"team","relation":"hostile","name":"mm_ai_test_red"}]"""));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        PlayerTeam blue = team(helper, BLUE_TEAM);
        PlayerTeam red = team(helper, RED_TEAM);
        Mob unclassified = null;
        Mob friendly = null;
        Mob hostile = null;
        try {
            unclassified = addMob(helper, EntityType.COW, origin.add(1, 0, 0));
            friendly = addMob(helper, EntityType.COW, origin.add(3, 0, 0));
            hostile = addMob(helper, EntityType.COW, origin.add(8, 0, 0));
            unclassified.setNoAi(true);
            friendly.setNoAi(true);
            hostile.setNoAi(true);
            joinTeam(helper, friendly, blue);
            joinTeam(helper, hostile, red);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), hostile, true,
                    "更近的友方与未知目标都不应压过较远的敌对目标");

            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), hostile, true,
                    "保持中的敌对目标不因更近的非敌对目标而切换");
            helper.succeed();
        } finally {
            discard(unclassified);
            discard(friendly);
            discard(hostile);
            removeTeam(helper, blue);
            removeTeam(helper, red);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证实体类型标签规则：只命中标签内的类型，更近的未命中类型不成为目标。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void entityTypeTagRuleSelectsOnlyTaggedTypes(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("entity_type_tag",
                "[{\"type\":\"entity_type_tag\",\"relation\":\"hostile\",\"id\":\"minecraft:skeletons\"}]"));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        Mob skeleton = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(2, 0, 0));
            skeleton = addMob(helper, EntityType.SKELETON, origin.add(6, 0, 0));
            cow.setNoAi(true);
            skeleton.setNoAi(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), skeleton, true,
                    "命中原版实体类型标签的骨架是唯一敌对目标；更近的牛未命中规则，按未知处理");
            helper.succeed();
        } finally {
            discard(cow);
            discard(skeleton);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证任意活物选择器：写在例外规则之后，兜住剩余全部目标。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void anySelectorCoversEveryCandidateLeftAfterExceptions(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("any_selector", """
                [{"type":"team","relation":"friendly","name":"mm_ai_test_blue"},
                 {"type":"any","relation":"hostile"}]"""));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        PlayerTeam blue = team(helper, BLUE_TEAM);
        Mob friendly = null;
        Mob hostile = null;
        try {
            friendly = addMob(helper, EntityType.COW, origin.add(2, 0, 0));
            hostile = addMob(helper, EntityType.COW, origin.add(6, 0, 0));
            friendly.setNoAi(true);
            hostile.setNoAi(true);
            joinTeam(helper, friendly, blue);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), hostile, true,
                    "更近的友方先被例外规则判成友好，剩下的活物由 any 兜成敌对");
            helper.succeed();
        } finally {
            discard(friendly);
            discard(hostile);
            removeTeam(helper, blue);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证敌意分类的 {@code enemy} 一档：原版怪物体系可交战，更近的被动动物不被选中。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void hostilityEnemySkipsNearerPassiveMobs(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("hostility_enemy",
                "[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"enemy\"}]"));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        Mob zombie = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(2, 0, 0));
            zombie = addMob(helper, EntityType.ZOMBIE, origin.add(6, 0, 0));
            cow.setNoAi(true);
            zombie.setNoAi(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), zombie, true,
                    "牛不是 Enemy 家族的成员，更近也不成为目标；僵尸属于怪物体系才是敌对目标");
            helper.succeed();
        } finally {
            discard(cow);
            discard(zombie);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证敌意分类的 {@code passive} 一档：被动活物可交战，更近的怪物不被选中。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void hostilityPassiveSkipsNearerMonsters(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("hostility_passive",
                "[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"passive\"}]"));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob zombie = null;
        Mob cow = null;
        try {
            zombie = addMob(helper, EntityType.ZOMBIE, origin.add(2, 0, 0));
            cow = addMob(helper, EntityType.COW, origin.add(6, 0, 0));
            zombie.setNoAi(true);
            cow.setNoAi(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "僵尸属于怪物体系，不在被动一档；更远的牛才是这一档里唯一的敌对目标");
            helper.succeed();
        } finally {
            discard(zombie);
            discard(cow);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证敌意分类的 {@code neutral} 一档：只会被激怒才反击的活物单独成一档，
     * 更近的被动动物与怪物都不混进来。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void hostilityNeutralSkipsNearerPassiveAndMonsterMobs(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("hostility_neutral",
                "[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"neutral\"}]"));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        Mob zombie = null;
        Mob wolf = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(2, 0, 0));
            zombie = addMob(helper, EntityType.ZOMBIE, origin.add(4, 0, 0));
            wolf = addMob(helper, EntityType.WOLF, origin.add(6, 0, 0));
            cow.setNoAi(true);
            zombie.setNoAi(true);
            wolf.setNoAi(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), wolf, true,
                    "牛是被动活物、僵尸是怪物体系，只有更远的狼属于 NeutralMob，才是这一档的目标");
            helper.succeed();
        } finally {
            discard(cow);
            discard(zombie);
            discard(wolf);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证：两个型号各带一张表时互不影响，规则顺序决定同一个目标的判别结果。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void differentModelsClassifyTheSameTargetByTheirOwnTables(GameTestHelper helper) {
        registerProbeDefinitions();
        ResourceLocation typedFirst = probeWithRules("typed_first", """
                [{"type":"entity_type","relation":"neutral","id":"minecraft:skeleton"},
                 {"type":"entity_type_tag","relation":"hostile","id":"minecraft:skeletons"}]""");
        ResourceLocation tagFirst = probeWithRules("tag_first", """
                [{"type":"entity_type_tag","relation":"hostile","id":"minecraft:skeletons"},
                 {"type":"entity_type","relation":"neutral","id":"minecraft:skeleton"}]""");
        Fixture fixture = createFixture(helper, typedFirst, tagFirst);
        BasicAiSubsystem second = fixture.secondary();
        helper.assertTrue(second != null, "夹具应装上第二台 AI");
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob skeleton = null;
        try {
            skeleton = addMob(helper, EntityType.SKELETON, origin.add(6, 0, 0));
            skeleton.setNoAi(true);
            fixture.ai().onTick();
            second.onTick();
            assertNoAim(helper, fixture.weapon(), fixture.ai(),
                    "同一目标在「精确类型=中立」在前的型号里是中立，不得被选中");
            assertAim(helper, fixture.weapon(), second, skeleton, true,
                    "同一目标在「标签=敌对」在前的型号里应判为敌对");
            helper.succeed();
        } finally {
            discard(skeleton);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void instanceOverrideClearsAimAndSurvivesSaveLoad(GameTestHelper helper) {
        registerProbeDefinitions();
        var attr = probeWithRules("instance_override", """
                [{"type":"entity_type","relation":"hostile","id":"minecraft:skeleton"}]
                """);
        var fixture = createFixture(helper, attr, attr);
        var ai = fixture.ai();
        var other = fixture.secondary();
        var origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob target = null;
        try {
            target = addMob(helper, EntityType.SKELETON, origin.add(6, 0, 0));
            target.setNoAi(true);
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, target, true, "继承规则应照常选敌");

            var empty = orient("[]");
            ai.applySettings(new Settings(empty, Optional.empty(), Optional.empty()));
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, ai) == EmptySignal.INSTANCE,
                    "提交当下即撤销旧瞄准与开火，不等下次扫描");
            var saved = ai.saveData(new net.minecraft.nbt.CompoundTag());
            ai.applySettings(Settings.INHERIT);
            ai.loadData(saved);
            helper.assertTrue(ai.getSettings().rules().equals(empty), "显式空表重载后仍是覆盖");
            ai.onTick();
            assertNoAim(helper, fixture.weapon(), ai, "空表重载后不应选敌");
            other.onTick();
            assertAim(helper, fixture.weapon(), other, target, true, "另一台使用同一型号的 AI 不受覆盖影响");

            ai.applySettings(Settings.INHERIT);
            helper.assertTrue(!ai.saveData(saved).contains("target_relations_override"), "恢复默认不存覆盖");
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, target, true, "恢复默认后重新选中敌对目标");
            helper.succeed();
        } finally {
            discard(target);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /** 在服务端主线程验证实例策略影响距离门和扳机周期，且不改变另一台同型号 AI。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void instanceEngagementControlsFireAndSurvivesSaveLoad(GameTestHelper helper) {
        registerProbeDefinitions();
        var fixture = createFixture(helper, PROBE_DEFINITION, PROBE_DEFINITION);
        var ai = fixture.ai();
        var other = fixture.secondary();
        var origin = position(fixture.host());
        Mob target = null;
        try {
            target = addMob(helper, EntityType.COW, origin.add(0, 12, 0));
            target.setNoAi(true);
            target.setNoGravity(true);
            var custom = new Settings(BasicAiSubsystemStaticAttr.AiOrient.EMPTY,
                    Optional.of(8f), Optional.of(new FireAllocationAttr(1, 2)));
            ai.applySettings(custom);
            var saved = ai.saveData(new net.minecraft.nbt.CompoundTag());
            ai.applySettings(Settings.INHERIT);
            ai.loadData(saved);
            helper.assertTrue(ai.getSettings().equals(custom), "交战策略应按实例保存和恢复");

            ai.onTick();
            other.onTick();
            assertAim(helper, fixture.weapon(), ai, target, false, "探测范围内、交战距离外只跟瞄");
            assertAim(helper, fixture.weapon(), other, target, true, "同型号的另一台 AI 使用默认交战策略");
            target.moveTo(origin.x, origin.y + 4, origin.z, 0, 0);
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, target, true, "进入交战距离后开始第一轮射击");
            ai.applySettings(custom);
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, target, false, "等值提交不重置停火相位");
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, target, false, "停火段仍然跟瞄");
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, target, true, "停火结束后进入下一轮");
            other.onTick();
            ai.setActive(false);
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, ai) == EmptySignal.INSTANCE,
                    "停用只释放本 AI 的控制槽");
            assertAim(helper, fixture.weapon(), other, target, true, "另一台 AI 保留输出");
            helper.assertTrue(ai.getSettings().equals(custom) && ai.isInteractable(), "停用不改策略，也不锁定维护口");
            helper.succeed();
        } finally {
            discard(target);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证：目标换队后下一次 AI tick 立即弃用它；没有替补时撤销本台 AI 的输出。
     * <p>
     * 探针型号的重扫间隔是 200 tick，所以「当 tick 就失效」不可能来自下一轮扫描。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void teamChangeWithoutReplacementClearsOutputOnTheNextAiTick(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, burstProbeWithRules("team_change_no_replacement", """
                [{"type":"team","relation":"hostile","name":"mm_ai_test_red"},
                 {"type":"team","relation":"friendly","name":"mm_ai_test_blue"}]"""));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        PlayerTeam blue = team(helper, BLUE_TEAM);
        PlayerTeam red = team(helper, RED_TEAM);
        Mob target = null;
        try {
            target = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            target.setNoAi(true);
            joinTeam(helper, target, red);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), target, true, "红队目标应被选中");

            joinTeam(helper, target, blue);
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai()) == EmptySignal.INSTANCE,
                    "换队后目标不再敌对且没有替补，应在当 tick 撤销本台 AI 的输出");
            helper.succeed();
        } finally {
            discard(target);
            removeTeam(helper, blue);
            removeTeam(helper, red);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证：目标换队且有替补时，替补在当 tick 接手，点射相位从新的一轮起手。
     * <p>
     * 先让原目标走到停火段，再换队；若点射相位没有随目标归零，替补接手的第一 tick 仍会是停火段。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 200)
    public static void teamChangeWithReplacementRestartsBurstOnNextAiTick(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, burstProbeWithRules("team_change_replacement", """
                [{"type":"team","relation":"hostile","name":"mm_ai_test_red"},
                 {"type":"team","relation":"friendly","name":"mm_ai_test_blue"}]"""));
        BasicAiSubsystemStaticAttr model = fixture.attr().getStaticAttribute();
        helper.assertTrue(model.getBurstTicks() > 0,
                "夹具型号 " + BURST_PROBE_DEFINITION + " 应配置点射节奏，否则本用例没有可断言的相位");
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        PlayerTeam blue = team(helper, BLUE_TEAM);
        PlayerTeam red = team(helper, RED_TEAM);
        Mob first = null;
        Mob replacement = null;
        try {
            first = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            replacement = addMob(helper, EntityType.COW, origin.add(7, 0, 0));
            first.setNoAi(true);
            replacement.setNoAi(true);
            joinTeam(helper, first, red);
            joinTeam(helper, replacement, red);
            for (int tick = 0; tick < model.getBurstTicks(); tick++) {
                fixture.ai().onTick();
                assertAim(helper, fixture.weapon(), fixture.ai(), first, true,
                        "连打第 " + tick + " tick 应请求开火");
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), first, false,
                    "连打段走完后应进入停火段，本 tick 只跟瞄");

            joinTeam(helper, first, blue);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), replacement, true,
                    "原目标换队后替补应在当 tick 接手，并从新的一轮连打起手");
            helper.succeed();
        } finally {
            discard(first);
            discard(replacement);
            removeTeam(helper, blue);
            removeTeam(helper, red);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证玩家游戏模式门禁：创造模式玩家在调试开关关闭时，无论安装项有没有规则表、
     * 表里写没写玩家敌对，都不成为目标；开关打开后初筛结果才生效。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void creativeSwitchGatesTableMatchesForCreativePlayers(GameTestHelper helper) {
        registerProbeDefinitions();
        ResourceLocation legacy = PROBE_DEFINITION;
        ResourceLocation explicit = probeWithRules("creative_gate",
                "[{\"type\":\"entity_type\",\"relation\":\"hostile\",\"id\":\"minecraft:player\"}]");
        Fixture fixture = createFixture(helper, legacy, explicit);
        BasicAiSubsystem second = fixture.secondary();
        helper.assertTrue(second != null, "夹具应装上第二台 AI");
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Player creative = null;
        boolean previous = BasicAiSubsystem.areCreativePlayersHostile();
        try {
            creative = addPlayer(helper, GameType.CREATIVE, origin.add(4, 0, 0));
            BasicAiSubsystem.setCreativePlayersHostile(false);
            fixture.ai().onTick();
            second.onTick();
            assertNoAim(helper, fixture.weapon(), fixture.ai(),
                    "没有规则表时创造模式玩家默认中立，不得瞄准");
            assertNoAim(helper, fixture.weapon(), second,
                    "表里写了玩家敌对也要再过游戏模式门禁：开关关闭时创造模式玩家仍不得瞄准");

            BasicAiSubsystem.setCreativePlayersHostile(true);
            fixture.ai().onTick();
            second.onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), creative, true,
                    "开关打开后无表安装按旧行为瞄准创造模式玩家");
            assertAim(helper, fixture.weapon(), second, creative, true,
                    "开关打开后表里的玩家敌对规则才按初筛结果生效");
            helper.succeed();
        } finally {
            BasicAiSubsystem.setCreativePlayersHostile(previous);
            discard(creative);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证游戏模式门禁只拦创造模式：表里写了玩家敌对时，生存模式玩家在开关关闭时
     * 仍是敌对目标。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void survivalPlayerStaysHostileWhenCreativeSwitchIsOff(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("survival_player",
                "[{\"type\":\"entity_type\",\"relation\":\"hostile\",\"id\":\"minecraft:player\"}]"));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Player survivor = null;
        boolean previous = BasicAiSubsystem.areCreativePlayersHostile();
        try {
            survivor = addPlayer(helper, GameType.SURVIVAL, origin.add(4, 0, 0));
            BasicAiSubsystem.setCreativePlayersHostile(false);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), survivor, true,
                    "生存模式玩家不受创造模式开关约束，表里的玩家敌对规则应当生效");
            helper.succeed();
        } finally {
            BasicAiSubsystem.setCreativePlayersHostile(previous);
            discard(survivor);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证：有规则表时，未命中规则的目标保持未知，调试开关只放开游戏模式门禁、
     * 不能把它改成敌方。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void unmatchedTargetStaysUnknownEvenWithCreativeSwitchOn(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("unmatched_red_team",
                "[{\"type\":\"team\",\"relation\":\"hostile\",\"name\":\"mm_ai_test_red\"}]"));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Player creative = null;
        Player spectator = null;
        boolean previous = BasicAiSubsystem.areCreativePlayersHostile();
        try {
            creative = addPlayer(helper, GameType.CREATIVE, origin.add(3, 0, 0));
            spectator = addPlayer(helper, GameType.SPECTATOR, origin.add(5, 0, 0));
            BasicAiSubsystem.setCreativePlayersHostile(true);
            fixture.ai().onTick();
            assertNoAim(helper, fixture.weapon(), fixture.ai(),
                    "调试开关只对没有规则表的安装生效：未命中规则的创造模式玩家仍按未知处理，旁观者不进入候选");
            helper.succeed();
        } finally {
            BasicAiSubsystem.setCreativePlayersHostile(previous);
            discard(creative);
            discard(spectator);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证：规则命中也不能绕过隐身、旁观与视线等原有候选门槛。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void rulesDoNotBypassCandidateFilters(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, probeWithRules("rules_candidate_filters", """
                [{"type":"entity_type_tag","relation":"hostile","id":"minecraft:skeletons"},
                 {"type":"entity_type","relation":"hostile","id":"minecraft:player"}]"""));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob invisibleSkeleton = null;
        Player spectator = null;
        try {
            invisibleSkeleton = addMob(helper, EntityType.SKELETON, origin.add(3, 0, 0));
            invisibleSkeleton.setNoAi(true);
            makeInvisible(invisibleSkeleton);
            spectator = addPlayer(helper, GameType.SPECTATOR, origin.add(5, 0, 0));
            fixture.ai().onTick();
            assertNoAim(helper, fixture.weapon(), fixture.ai(),
                    "规则命中也不能绕过隐身的活物与旁观者玩家这两个原有候选门槛");
            helper.succeed();
        } finally {
            discard(invisibleSkeleton);
            discard(spectator);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证评分表压过「最近优先」：更远的高分敌对目标胜出，失去它之后零分候选仍可选。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void fartherHighScoreBeatsNearerLowScore(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("farther_score", 1, """
                {"target_scores":[{"type":"constant","value":100,
                 "condition":{"type":"entity_type","id":"minecraft:husk"}}]}""", null);
        Fixture fixture = createFixture(helper, definition);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        Mob husk = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            husk = addMob(helper, EntityType.HUSK, origin.add(0, 8, 0));
            for (Mob mob : List.of(cow, husk)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), husk, true,
                    "评分表应让更远的高分目标压过更近的零分候选");
            discard(husk);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "失去高分目标后，总分为 0 的候选仍然可选");
            helper.succeed();
        } finally {
            discard(cow);
            discard(husk);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证视线检查发生在排序之后：被挡住的高分候选不会阻止排在它后面的可见低分候选。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void blockedHighScoreDoesNotBlockVisibleLowerScore(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("blocked_score", 1, """
                {"target_scores":[{"type":"constant","value":100,
                 "condition":{"type":"entity_type","id":"minecraft:husk"}}]}""", null);
        Fixture fixture = createFixture(helper, definition);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        Mob husk = null;
        BlockPos obstruction = BlockPos.containing(origin.x + 4, origin.y, origin.z);
        BlockState previous = helper.getLevel().getBlockState(obstruction);
        helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
        try {
            cow = addMob(helper, EntityType.COW, origin.add(0, 4, 0));
            husk = addMob(helper, EntityType.HUSK, origin.add(8, 0, 0));
            for (Mob mob : List.of(cow, husk)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "被挡的高分候选不得阻塞排序后面的可见低分候选");
            helper.succeed();
        } finally {
            helper.getLevel().setBlockAndUpdate(obstruction, previous);
            discard(cow);
            discard(husk);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证评分只作用于已通过关系门禁的候选：友方队伍里的最高分对象不能入选。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void filteredTargetsCannotBeSelectedByScore(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("friendly_score", 1, """
                {"target_scores":[{"type":"constant","value":1000,
                 "condition":{"type":"team","name":"mm_ai_test_blue"}}]}""", """
                [{"type":"team","relation":"friendly","name":"mm_ai_test_blue"},
                 {"type":"any","relation":"hostile"}]""");
        Fixture fixture = createFixture(helper, definition);
        PlayerTeam blue = team(helper, BLUE_TEAM);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob friendly = null;
        Mob hostile = null;
        try {
            friendly = addMob(helper, EntityType.COW, origin.add(2, 0, 0));
            hostile = addMob(helper, EntityType.COW, origin.add(6, 0, 0));
            joinTeam(helper, friendly, blue);
            for (Mob mob : List.of(friendly, hostile)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), hostile, true,
                    "友方候选即使拿到最高分也不能入选；评分只比较已通过关系门禁的候选");
            discard(hostile);
            fixture.ai().onTick();
            assertNoAim(helper, fixture.weapon(), fixture.ai(),
                    "只剩友方候选时不得改选它，即使它的分数最高");
            helper.succeed();
        } finally {
            removeTeam(helper, blue);
            discard(friendly);
            discard(hostile);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证负分不是淘汰条件：全负分时同分仍按距离择近，候选照样可选。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void negativeScoresRemainSelectable(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("negative_score", 1,
                "{\"target_scores\":[{\"type\":\"constant\",\"value\":-100}]}", null);
        Fixture fixture = createFixture(helper, definition);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob near = null;
        Mob far = null;
        try {
            near = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            far = addMob(helper, EntityType.COW, origin.add(9, 0, 0));
            for (Mob mob : List.of(near, far)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), near, true,
                    "全负分不构成淘汰条件；同分时仍按距离择近");
            helper.succeed();
        } finally {
            discard(near);
            discard(far);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证显式空评分表维持最近优先：所有候选同分 0，排序退化成距离择近。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void emptyScoreTableKeepsNearestTarget(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("empty_score", 1, "{\"target_scores\":[]}", null);
        Fixture fixture = createFixture(helper, definition);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob near = null;
        Mob far = null;
        try {
            near = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            far = addMob(helper, EntityType.COW, origin.add(9, 0, 0));
            for (Mob mob : List.of(near, far)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), near, true,
                    "显式空评分表与缺省评分表一样按距离择近");
            discard(near);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), far, true,
                    "空评分表下失去最近目标后应改选次近候选");
            helper.succeed();
        } finally {
            discard(near);
            discard(far);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证省略重选间隔时的默认策略：有效门内锁定不被高分候选打断，点射节奏照常推进。
     * <p>
     * 获得目标后不在每 tick 重新比较候选，因此门内高分目标是等到锁定失效或周期复评才会被看见；
     * 这段等待里扳机位仍按型号的点射节奏取值，停火段的瞄准点继续跟随当前目标。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 200)
    public static void defaultPolicyKeepsLockAndBurstRhythm(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("default_lock", 1, """
                {"target_scores":[{"type":"constant","value":100,
                  "condition":{"type":"entity_type","id":"minecraft:husk"}}],
                 "fire_allocation":{"burst_ticks":5,"burst_pause_ticks":5}}""", null);
        Fixture fixture = createFixture(helper, definition);
        BasicAiSubsystemStaticAttr model = fixture.attr().getStaticAttribute();
        int burstTicks = model.getBurstTicks();
        int cycleTicks = burstTicks + model.getBurstPauseTicks();
        helper.assertTrue(burstTicks > 0, "夹具型号应配置点射节奏，否则本用例没有可断言的连打段");
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        Mob husk = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            cow.setNoAi(true);
            cow.setNoGravity(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "只看到零分候选时应锁定它并进入连打段");
            husk = addMob(helper, EntityType.HUSK, origin.add(0, 5, 0));
            husk.setNoAi(true);
            husk.setNoGravity(true);
            for (int tick = 1; tick < cycleTicks; tick++) {
                fixture.ai().onTick();
                assertAim(helper, fixture.weapon(), fixture.ai(), cow, tick < burstTicks,
                        "门内出现高分候选也不得打断有效锁定；点射第 " + tick + " tick 的扳机位应按型号节奏取值");
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "一轮点射走完后应从第一轮连打重新起手，且仍锁定原来的目标");
            helper.succeed();
        } finally {
            discard(cow);
            discard(husk);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证省略与显式 {@code -1} 的重选间隔在门外替换上完全一致。
     * <p>
     * 两台 AI 接同一台炮塔、同一份评分表，只有间隔的写法不同：首次捕获都可以先跟瞄门外高分目标，
     * 门内一出现候选就按扫描间隔换靶（不比较总分），目标失效当 tick 在完整扫描范围重获，
     * 没有替代者时撤销信号。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void noRetargetConfigsAgreeOnOutsideReplacement(GameTestHelper helper) {
        String scores = """
                "target_scores":[{"type":"constant","value":100,
                 "condition":{"type":"entity_type","id":"minecraft:husk"}}]""";
        ResourceLocation explicit = scoreProbe("no_retarget_explicit", 1,
                "{\"engage_range\":8,\"retarget_interval_ticks\":-1," + scores + "}", null);
        ResourceLocation omitted = scoreProbe("no_retarget_omitted", 1,
                "{\"engage_range\":8," + scores + "}", null);
        Fixture fixture = createFixture(helper, explicit, omitted);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob husk = null;
        Mob cow = null;
        try {
            husk = addMob(helper, EntityType.HUSK, origin.add(0, 20, 0));
            cow = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            for (Mob mob : List.of(husk, cow)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            tickBoth(fixture);
            assertBothAim(helper, fixture, husk, false,
                    "首次捕获可以在门外跟瞄高分目标，但不得请求开火");
            tickBoth(fixture);
            assertBothAim(helper, fixture, cow, true,
                    "门外替换不比较总分：门内低分候选取代门外高分目标");
            tickBoth(fixture);
            assertBothAim(helper, fixture, cow, true,
                    "门内有效锁定在下一 tick 仍保持");
            discard(cow);
            tickBoth(fixture);
            assertBothAim(helper, fixture, husk, false,
                    "目标失效当 tick 应在完整扫描范围重获，不必等待任何计时");
            discard(husk);
            tickBoth(fixture);
            assertBothNoAim(helper, fixture, "没有替代者时应撤销本 AI 的信号");
            helper.succeed();
        } finally {
            discard(husk);
            discard(cow);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证省略与显式 {@code -1} 的重选间隔在目标被挡时同样当 tick 重获。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void noRetargetConfigsReacquireBlockedTargetSameTick(GameTestHelper helper) {
        String scores = """
                "target_scores":[{"type":"constant","value":100,
                 "condition":{"type":"entity_type","id":"minecraft:husk"}}]""";
        ResourceLocation explicit = scoreProbe("blocked_reacquire_explicit", 1,
                "{\"engage_range\":8,\"retarget_interval_ticks\":-1," + scores + "}", null);
        ResourceLocation omitted = scoreProbe("blocked_reacquire_omitted", 1,
                "{\"engage_range\":8," + scores + "}", null);
        Fixture fixture = createFixture(helper, explicit, omitted);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob husk = null;
        Mob cow = null;
        BlockPos obstruction = BlockPos.containing(origin.x + 3, origin.y, origin.z);
        BlockState previous = helper.getLevel().getBlockState(obstruction);
        try {
            husk = addMob(helper, EntityType.HUSK, origin.add(6, 0, 0));
            cow = addMob(helper, EntityType.COW, origin.add(0, 4, 0));
            for (Mob mob : List.of(husk, cow)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            tickBoth(fixture);
            assertBothAim(helper, fixture, husk, true, "门内高分目标应先获锁并请求开火");
            helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
            tickBoth(fixture);
            assertBothAim(helper, fixture, cow, true,
                    "当前目标被挡时应在同一 tick 改选可见候选");
            discard(cow);
            tickBoth(fixture);
            assertBothNoAim(helper, fixture, "剩余候选全被挡住时应撤销信号");
            helper.getLevel().setBlockAndUpdate(obstruction, previous);
            tickBoth(fixture);
            assertBothAim(helper, fixture, husk, true,
                    "遮挡解除后应在同一 tick 重获目标，不必等待周期复评");
            helper.succeed();
        } finally {
            helper.getLevel().setBlockAndUpdate(obstruction, previous);
            discard(husk);
            discard(cow);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证周期复评只在到期的那一 tick 抢锁。
     * <p>
     * 重选间隔 {@code N} 小于扫描间隔，因此 {@code t+N-1} 之前既不周期复评、也跑不到门外搜索：
     * 高分候选在到期前不会被看见。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void periodicRetargetStealsOnlyWhenDue(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("periodic_steal", 5, """
                {"engage_range":8,"retarget_interval_ticks":3,
                 "target_scores":[{"type":"constant","value":100,
                  "condition":{"type":"entity_type","id":"minecraft:husk"}}]}""", null);
        Fixture fixture = createFixture(helper, definition);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        Mob husk = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            cow.setNoAi(true);
            cow.setNoGravity(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "获锁时只有零分候选，应锁定它");
            husk = addMob(helper, EntityType.HUSK, origin.add(0, 5, 0));
            husk.setNoAi(true);
            husk.setNoGravity(true);
            for (int tick = 1; tick < 3; tick++) {
                fixture.ai().onTick();
                assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                        "周期复评到期前（第 " + tick + " tick）高分门内候选不得抢锁");
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), husk, true,
                    "周期复评到期那一 tick 应把门内高分候选换上来");
            helper.succeed();
        } finally {
            discard(cow);
            discard(husk);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void instanceTargetingPreservesLockAndOverridesModel(GameTestHelper helper) {
        var definition = scoreProbe("instance_targeting", 5, """
                {"engage_range":8,"retarget_interval_ticks":2,
                 "fire_allocation":{"burst_ticks":1,"burst_pause_ticks":4},
                 "target_scores":[{"type":"constant","value":100,
                  "condition":{"type":"entity_type","id":"minecraft:husk"}}]}""", null);
        var fixture = createFixture(helper, definition, definition);
        var ai = fixture.ai();
        var other = fixture.secondary();
        var origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        Mob husk = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            cow.setNoAi(true);
            cow.setNoGravity(true);
            ai.onTick();
            other.onTick();
            assertAim(helper, fixture.weapon(), ai, cow, true, "获锁时从连射段起步");
            var custom = new Settings(BasicAiSubsystemStaticAttr.AiOrient.EMPTY, Optional.empty(), Optional.empty(),
                    Optional.of(TargetScoreTable.EMPTY), Optional.of(-1));
            ai.applySettings(custom);
            assertAim(helper, fixture.weapon(), ai, cow, true, "提交评分和间隔不撤销已经发布的信号");
            husk = addMob(helper, EntityType.HUSK, origin.add(0, 5, 0));
            husk.setNoAi(true);
            husk.setNoGravity(true);
            for (int i = 0; i < 2; i++) {
                ai.onTick();
                other.onTick();
                assertAim(helper, fixture.weapon(), ai, cow, false, "关闭周期复评后不换靶，也不重置点射");
            }
            assertAim(helper, fixture.weapon(), other, husk, true, "同型号另一台仍按默认周期和评分换靶");

            var saved = ai.saveData(new net.minecraft.nbt.CompoundTag());
            ai.applySettings(Settings.INHERIT);
            ai.loadData(saved);
            helper.assertTrue(ai.getSettings().equals(custom), "显式空评分表和关闭复评均按实例保存");
            ai.applySettings(new Settings(custom.rules(), Optional.of(2f), custom.fireAllocation(),
                    custom.targetScores(), custom.retargetIntervalTicks()));
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, cow, false, "空评分表在下一次扫描选更近的目标而非型号高分目标；门外不开火");
            ai.applySettings(Settings.INHERIT);
            var restored = ai.saveData(saved);
            helper.assertTrue(!restored.contains("target_scores_override") && !restored.contains("retarget_interval_ticks_override"),
                    "恢复型号继承后复用存档不应残留覆盖");
            helper.assertTrue(ai.retargetIntervalTicks() == 2 && !ai.targetScores().isEmpty(), "恢复型号评分和周期");
            helper.succeed();
        } finally {
            discard(cow);
            discard(husk);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证周期复评先分门内门外两档：门内可见候选即使分数更低也优先于门外高分候选。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void periodicRetargetTiersInRangeBeforeOutsideScore(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("periodic_tier", 5, """
                {"engage_range":8,"retarget_interval_ticks":3,
                 "target_scores":[{"type":"distance","start_at":8,"full_at":40,"value":100}]}""", null);
        Fixture fixture = createFixture(helper, definition);
        Vec3 origin = position(fixture.host());
        Mob tracked = null;
        Mob rival = null;
        Mob near = null;
        try {
            tracked = addMob(helper, EntityType.HUSK, origin.add(0, 20, 0));
            tracked.setNoAi(true);
            tracked.setNoGravity(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), tracked, false,
                    "唯一可见候选在门外时应先获锁并保持在门外跟瞄");
            rival = addMob(helper, EntityType.HUSK, origin.add(0, 30, 0));
            near = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            for (Mob mob : List.of(rival, near)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            fixture.ai().onTick();
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), tracked, false,
                    "周期复评到期前不得换靶");
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), near, true,
                    "周期复评先分门内门外两档：门内低分候选压过门外高分候选");
            discard(near);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), rival, false,
                    "门内候选消失后，剩余门外候选之间按分数择高");
            helper.succeed();
        } finally {
            discard(tracked);
            discard(rival);
            discard(near);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证被挡的门内候选不会阻止周期复评选到可见的门外高分候选。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void periodicRetargetSkipsBlockedInRangeCandidate(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("periodic_blocked", 5, """
                {"engage_range":8,"retarget_interval_ticks":3,
                 "target_scores":[{"type":"distance","start_at":8,"full_at":40,"value":100}]}""", null);
        Fixture fixture = createFixture(helper, definition);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob tracked = null;
        Mob blocked = null;
        Mob rival = null;
        BlockPos obstruction = BlockPos.containing(origin.x + 3, origin.y, origin.z);
        BlockState previous = helper.getLevel().getBlockState(obstruction);
        helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
        try {
            tracked = addMob(helper, EntityType.HUSK, origin.add(0, 20, 0));
            blocked = addMob(helper, EntityType.COW, origin.add(6, 0, 0));
            for (Mob mob : List.of(tracked, blocked)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), tracked, false,
                    "被挡的门内候选不可见，首次捕获只能锁定可见的门外目标");
            rival = addMob(helper, EntityType.HUSK, origin.add(0, 30, 0));
            rival.setNoAi(true);
            rival.setNoGravity(true);
            fixture.ai().onTick();
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), tracked, false,
                    "周期复评到期前不得换靶");
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), rival, false,
                    "被挡的门内候选不能阻塞可见的门外高分候选");
            helper.succeed();
        } finally {
            helper.getLevel().setBlockAndUpdate(obstruction, previous);
            discard(tracked);
            discard(rival);
            discard(blocked);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证周期复评保留同一目标时不重置点射相位：复评到期两轮（{@code t+N} 与 {@code t+2N}）
     * 都落在停火段内，扳机位必须继续按原相位取值。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 200)
    public static void periodicRetargetKeepsBurstPhase(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("periodic_burst", 5, """
                {"engage_range":8,"retarget_interval_ticks":3,
                 "fire_allocation":{"burst_ticks":5,"burst_pause_ticks":5}}""", null);
        Fixture fixture = createFixture(helper, definition);
        BasicAiSubsystemStaticAttr model = fixture.attr().getStaticAttribute();
        int burstTicks = model.getBurstTicks();
        int cycleTicks = burstTicks + model.getBurstPauseTicks();
        helper.assertTrue(cycleTicks > 6,
                "夹具的点射周期应长于两轮周期复评（t+N 与 t+2N），否则相位被重置也看不出来");
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            cow.setNoAi(true);
            cow.setNoGravity(true);
            fixture.ai().onTick();
            for (int tick = 1; tick < cycleTicks; tick++) {
                fixture.ai().onTick();
                assertAim(helper, fixture.weapon(), fixture.ai(), cow, tick < burstTicks,
                        "周期复评保留同一目标时点射相位不得重置；第 " + tick + " tick 的扳机位应按原相位取值");
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), cow, true,
                    "一轮点射走完后应从连打段重新起手");
            helper.succeed();
        } finally {
            discard(cow);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程验证长重选间隔不拖住门外替换与失效重获：两者都按扫描间隔与当 tick 复核生效，
     * 与周期复评是否到期无关。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void longPeriodicIntervalDoesNotDelayReplacementOrReacquire(GameTestHelper helper) {
        ResourceLocation definition = scoreProbe("long_periodic", 1,
                "{\"engage_range\":8,\"retarget_interval_ticks\":1200}", null);
        Fixture fixture = createFixture(helper, definition);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob tracked = null;
        Mob replacement = null;
        Mob alternative = null;
        try {
            tracked = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            tracked.setNoAi(true);
            tracked.setNoGravity(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), tracked, true, "门内目标应先获锁并请求开火");
            tracked.moveTo(origin.x, origin.y + 12, origin.z, 0, 0);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), tracked, false,
                    "退到门外且没有门内候选时继续跟瞄但停火，不必等周期复评");
            replacement = addMob(helper, EntityType.COW, origin.add(4, 0, 0));
            replacement.setNoAi(true);
            replacement.setNoGravity(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), replacement, true,
                    "门内候选出现后按扫描间隔换靶，不必等周期复评到期");
            discard(replacement);
            alternative = addMob(helper, EntityType.HUSK, origin.add(0, 4, 0));
            alternative.setNoAi(true);
            alternative.setNoGravity(true);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), alternative, true,
                    "目标失效当 tick 应在完整扫描范围重获，不必等周期复评到期");
            discard(alternative);
            discard(tracked);
            fixture.ai().onTick();
            assertNoAim(helper, fixture.weapon(), fixture.ai(), "没有替代者时应撤销信号");
            helper.succeed();
        } finally {
            discard(tracked);
            discard(replacement);
            discard(alternative);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /**
     * 在服务端主线程给现有炮塔接入 basic_ai，复用其座椅和武器控制器。
     *
     * @param helper 提供场地位置及服务端世界的测试助手
     * @return 用于选敌和信号断言的装配体；调用者负责清理
     */
    private static Fixture createFixture(GameTestHelper helper) {
        return createFixture(helper, ResourceLocation.parse(DEFAULT_MODEL));
    }

    /**
     * 在服务端主线程给指定型号的 basic_ai 接上炮塔的现有座椅和武器控制器。
     *
     * @param helper 提供场地位置及服务端世界的测试助手
     * @param definition 已登记的 basic_ai 静态型号 ID
     * @return 用于选敌和信号断言的装配体；调用者负责清理
     */
    private static Fixture createFixture(GameTestHelper helper, ResourceLocation definition) {
        return createFixture(helper, definition, null);
    }

    /**
     * 在服务端主线程装一台或两台 AI：两台共用同一瞄准频道，靠子系统名区分发送者槽位；型号可以不同。
     *
     * @param helper 提供场地位置及服务端世界的测试助手
     * @param definition 第一台 AI 的型号 ID
     * @param secondDefinition 第二台 AI 的型号 ID；{@code null} 表示只装一台
     * @return 用于选敌和信号断言的装配体；调用者负责清理
     */
    private static Fixture createFixture(GameTestHelper helper, ResourceLocation definition,
                                         @Nullable ResourceLocation secondDefinition) {
        BasicAiSubsystemAttr attr = installAttr(definition);
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse(TURRET_PART));
        RegularPart part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        SubPart turret = part.subParts.get(TURRET_SUB_PART);
        BasicAiSubsystem ai = installAi(turret, AI_NAME, attr);
        BasicAiSubsystem second = secondDefinition == null ? null
                : installAi(turret, SECOND_AI_NAME, installAttr(secondDefinition));
        helper.assertTrue(Map.of(CONTROL_CHANNEL, List.of(CONTROLLER_NAME)).equals(ai.getTargetNames()),
                "AI 的接线声明应原样来自安装侧的 aim_outputs");
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        WeaponControllerSubsystem weapon = (WeaponControllerSubsystem) turret.findOwnSubsystem(CONTROLLER_NAME);
        SeatSubsystem seat = (SeatSubsystem) turret.findOwnSubsystem(GUNNER_SEAT);
        return new Fixture(vehicle, turret, ai, second, weapon, seat, attr);
    }

    /**
     * 在主线程把一台 basic_ai 挂到宿主子零件上。
     *
     * @param host 宿主子零件
     * @param name 子系统名，也是信号寻址名
     * @param attr 安装属性
     * @return 已挂上的 AI 实例
     */
    private static BasicAiSubsystem installAi(SubPart host, String name, BasicAiSubsystemAttr attr) {
        BasicAiSubsystem ai = new BasicAiSubsystem(host, name, attr);
        host.installSubsystem(name, ai);
        return ai;
    }

    /**
     * 构造一份安装属性：型号已登记，接上本用例的瞄准频道。
     *
     * @param definition 已登记的 basic_ai 静态型号 ID
     * @return 安装属性
     */
    private static BasicAiSubsystemAttr installAttr(ResourceLocation definition) {
        return new BasicAiSubsystemAttr(definition, aimOutputs());
    }

    /**
     * 本用例统一的输出接线：一条瞄准频道接到炮塔的武器控制器。
     *
     * @return 频道到目标地址列表的映射
     */
    private static Map<String, List<String>> aimOutputs() {
        return Map.of(CONTROL_CHANNEL, List.of(CONTROLLER_NAME));
    }

    /**
     * 用真实型号编解码路径解析一张 {@code target_relations} 规则表。
     *
     * @param rulesJson 规则数组的 JSON 文本
     * @return 解析后的目标关系表配置
     */
    private static BasicAiSubsystemStaticAttr.AiOrient orient(String rulesJson) {
        return BasicAiSubsystemStaticAttr.AiOrient.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"target_relations\":" + rulesJson + "}")).getOrThrow();
    }

    /**
     * 注册一个带目标关系表的探针型号：每 tick 都可以重扫，退出时随 {@link #clearProbeDefinitions()} 移除。
     *
     * @param key 型号名后缀，同一用例内必须唯一
     * @param rulesJson 规则数组的 JSON 文本
     * @return 已登记的探针型号 ID
     */
    private static ResourceLocation probeWithRules(String key, String rulesJson) {
        return registerProbe("machine_max_test:basic_ai_probe_" + key,
                "{\"type\":\"machine_max:basic_ai\","
                        + "\"observe\":{\"scan_range\":32,\"scan_interval_ticks\":1},"
                        + "\"orient\":{\"target_relations\":" + rulesJson + "}}");
    }

    /**
     * 注册一个带目标关系表与点射节奏的探针型号：扫描 48、交战 32，重扫间隔拉长到 200 tick。
     *
     * @param key 型号名后缀，同一用例内必须唯一
     * @param rulesJson 规则数组的 JSON 文本
     * @return 已登记的探针型号 ID
     */
    private static ResourceLocation burstProbeWithRules(String key, String rulesJson) {
        return registerProbe("machine_max_test:basic_ai_burst_probe_" + key,
                "{\"type\":\"machine_max:basic_ai\","
                        + "\"observe\":{\"scan_range\":48,\"scan_interval_ticks\":200},"
                        + "\"decide\":{\"engage_range\":32,"
                        + "\"fire_allocation\":{\"burst_ticks\":5,\"burst_pause_ticks\":5}},"
                        + "\"orient\":{\"target_relations\":" + rulesJson + "}}");
    }

    /**
     * 注册一个参与目标评分的探针型号：扫描半径固定 32，重扫间隔由调用方给出。
     * <p>
     * 交战门、评分表、重选间隔与火力分配都由 {@code decideJson} 原样给出，用例因此可以只声明本用例关心的
     * 那几项；关系表可选，省略时沿用「一律敌对」的旧判别。
     *
     * @param key 型号名后缀，同一用例内必须唯一
     * @param scanIntervalTicks 扫描间隔（tick），必须大于 0
     * @param decideJson {@code decide} 块的 JSON 文本，必须带花括号
     * @param orientRulesJson {@code orient.target_relations} 的规则数组文本；{@code null} 表示不写关系表
     * @return 已登记的探针型号 ID
     */
    private static ResourceLocation scoreProbe(String key, int scanIntervalTicks,
                                               String decideJson, @Nullable String orientRulesJson) {
        StringBuilder json = new StringBuilder("{\"type\":\"machine_max:basic_ai\","
                + "\"observe\":{\"scan_range\":32,\"scan_interval_ticks\":" + scanIntervalTicks + "},"
                + "\"decide\":" + decideJson);
        if (orientRulesJson != null) {
            json.append(",\"orient\":{\"target_relations\":").append(orientRulesJson).append('}');
        }
        return registerProbe("machine_max_test:basic_ai_score_probe_" + key, json.append('}').toString());
    }

    /**
     * 注册目标关系用例的基础探针型号：通用探针每 tick 都可以重扫；点射探针把重扫间隔拉长到 200 tick，
     * 并带「连打 5 tick、停火 5 tick」的点射节奏与扫描 48 / 交战 32 的距离门。
     * <p>
     * 换队用例必须用长间隔：弃用目标的判据在 tick 开头复核当前目标，与扫描计时无关；间隔拉长后
     * 「当 tick 就失效」不可能是碰巧等到下一轮扫描。
     */
    private static void registerProbeDefinitions() {
        registerProbe(PROBE_DEFINITION.toString(), "{\"type\":\"machine_max:basic_ai\","
                + "\"observe\":{\"scan_range\":32,\"scan_interval_ticks\":1}}");
        registerProbe(BURST_PROBE_DEFINITION.toString(), "{\"type\":\"machine_max:basic_ai\","
                + "\"observe\":{\"scan_range\":48,\"scan_interval_ticks\":200},"
                + "\"decide\":{\"engage_range\":32,"
                + "\"fire_allocation\":{\"burst_ticks\":5,\"burst_pause_ticks\":5}}}");
    }

    /**
     * 注册一份探针型号定义，并记入本用例的待清理列表。
     *
     * @param definition 探针型号 ID 的字符串形式
     * @param json 型号 JSON，类型必须是 {@code machine_max:basic_ai}
     * @return 已登记的探针型号 ID
     */
    private static ResourceLocation registerProbe(String definition, String json) {
        ResourceLocation id = ResourceLocation.parse(definition);
        AbstractSubsystemStaticAttr staticAttr = AbstractSubsystemStaticAttr.CODEC.parse(
                JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(id, staticAttr);
        EXTRA_PROBE_DEFINITIONS.add(id);
        return id;
    }

    /**
     * 移除目标关系用例注册的探针型号，避免影响其它批次。
     */
    private static void clearProbeDefinitions() {
        for (ResourceLocation definition : EXTRA_PROBE_DEFINITIONS) {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(definition);
        }
        EXTRA_PROBE_DEFINITIONS.clear();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(PROBE_DEFINITION);
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(BURST_PROBE_DEFINITION);
    }

    /**
     * 在服务端主线程清空 +X 方向扫描走廊上的方块：各用例共用世界原点附近的绝对坐标，
     * 前一用例留下的方块会改变视线结论。
     *
     * @param helper 测试助手
     * @param origin 扫描原点
     */
    private static void clearCorridor(GameTestHelper helper, Vec3 origin) {
        for (int dx = 1; dx <= 10; dx++) {
            helper.getLevel().setBlockAndUpdate(
                    BlockPos.containing(origin.x + dx, origin.y, origin.z), Blocks.AIR.defaultBlockState());
        }
    }

    /**
     * 在服务端主线程取得（必要时先清掉同名残留）一张测试专用计分板队伍。
     *
     * @param helper 测试助手
     * @param name 队伍内部名
     * @return 可加入玩家的队伍
     */
    private static PlayerTeam team(GameTestHelper helper, String name) {
        Scoreboard scoreboard = helper.getLevel().getScoreboard();
        PlayerTeam existing = scoreboard.getPlayerTeam(name);
        if (existing != null) scoreboard.removePlayerTeam(existing);
        return scoreboard.addPlayerTeam(name);
    }

    /**
     * 在服务端主线程把活物放进指定队伍；换队由原版计分板自动从旧队伍移除。
     * <p>
     * 队伍按下标板的实体名字记账，非玩家实体的名字是它自己的 UUID，因此同一世界里的多个目标
     * 可以分别属于不同队伍；{@code makeMockPlayer} 生成的模拟玩家共用一个名字，不能用来区分队伍。
     *
     * @param helper 测试助手
     * @param entity 目标活物
     * @param team 目标队伍
     */
    private static void joinTeam(GameTestHelper helper, LivingEntity entity, PlayerTeam team) {
        helper.assertTrue(helper.getLevel().getScoreboard()
                        .addPlayerToTeam(entity.getScoreboardName(), team),
                "目标活物应成功加入测试队伍 " + team.getName());
    }

    /**
     * 在服务端主线程移除一张测试队伍；玩家已退出或已换队时是空操作。
     *
     * @param helper 测试助手
     * @param team 待移除的队伍
     */
    private static void removeTeam(GameTestHelper helper, PlayerTeam team) {
        helper.getLevel().getScoreboard().removePlayerTeam(team);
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
     * 在主线程丢弃一个可能根本没造出来的实体。
     * <p>
     * 用例把造实体放在 {@code try} 里：第二步抛异常时第一步造出来的实体已经在世界里，而 {@code finally}
     * 拿到的字段可能仍是 {@code null}。收尾因此统一走这里，不直接调 {@link Entity#discard()}——直接调会
     * 在收尾阶段再抛一次空指针，把真正的失败原因盖掉，漏下的实体还会留在这个批次共用的世界里污染后续用例。
     *
     * @param entity 待丢弃的实体；{@code null} 表示这一条没造出来
     */
    private static void discard(@Nullable Entity entity) {
        if (entity != null) entity.discard();
    }

    /**
     * 在主线程让活物真正隐身：登记隐身效果，并立即置一次隐身共享位。
     * <p>
     * 原版把「是否隐身」当成药水效果的派生值：{@code LivingEntity#updateInvisibilityStatus} 在每次 tick
     * 的 {@code tickEffects} 里按 {@code hasEffect(INVISIBILITY)} 重写共享位，没有效果时直接清零。单靠
     * {@link Entity#setInvisible(boolean)} 只撑到该实体下一次 tick；反过来，效果本身要到下一 tick 才反映到
     * 共享位上，而用例在造出来的当 tick 就要断言。因此两步都写：效果负责之后每一 tick，手动置位负责当下。
     *
     * @param entity 要隐身的活物
     */
    private static void makeInvisible(LivingEntity entity) {
        entity.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, INVISIBILITY_TICKS, 0, false, false));
        entity.setInvisible(true);
    }

    /**
     * 在主线程撤销 {@link #makeInvisible(LivingEntity)} 留下的两份状态，让目标当 tick 就恢复可见。
     *
     * @param entity 要恢复可见的活物
     */
    private static void makeVisible(LivingEntity entity) {
        entity.removeEffect(MobEffects.INVISIBILITY);
        entity.setInvisible(false);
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
     * @param ai 发送控制信号的 basic_ai
     * @param expected 应被选中的活物
     * @param expectedFiring 期望的扳机位
     * @param message 断言失败时附带的场景说明
     */
    private static void assertAim(GameTestHelper helper,
                                  WeaponControllerSubsystem weapon,
                                  BasicAiSubsystem ai,
                                  LivingEntity expected,
                                  boolean expectedFiring,
                                  String message) {
        Object signal = delivered(weapon, CONTROL_CHANNEL, ai);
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
     * 在服务端主线程核对本台 AI 没有向火控投递瞄准：从未取得目标时槽位为空，失去目标后会写成空信号。
     *
     * @param helper 当前用例的断言助手
     * @param weapon 接收控制输入的武器控制器
     * @param ai 发送控制信号的 basic_ai
     * @param message 断言失败时附带的场景说明
     */
    private static void assertNoAim(GameTestHelper helper,
                                    WeaponControllerSubsystem weapon,
                                    BasicAiSubsystem ai,
                                    String message) {
        Object signal = delivered(weapon, CONTROL_CHANNEL, ai);
        helper.assertTrue(signal == null || signal == EmptySignal.INSTANCE,
                message + "（不得输出瞄准信号，实际为 " + signal + "）");
    }

    /**
     * 在服务端主线程推进同一台炮塔上的两台 AI：夹具不会自动 tick，对照用例必须让两台都跑同一 tick。
     *
     * @param fixture 装了两台 AI 的夹具
     */
    private static void tickBoth(Fixture fixture) {
        fixture.ai().onTick();
        Objects.requireNonNull(fixture.secondary(), "本用例需要第二台 AI").onTick();
    }

    /**
     * 在服务端主线程核对同一台炮塔上的两台 AI 都投递了期望的瞄准：第一台写显式 {@code -1}，第二台省略间隔。
     *
     * @param helper 当前用例的断言助手
     * @param fixture 装了两台 AI 的夹具
     * @param expected 应被选中的活物
     * @param expectedFiring 期望的扳机位
     * @param message 断言失败时附带的场景说明
     */
    private static void assertBothAim(GameTestHelper helper, Fixture fixture, LivingEntity expected,
                                      boolean expectedFiring, String message) {
        assertAim(helper, fixture.weapon(), fixture.ai(), expected, expectedFiring, message + "（显式 -1）");
        BasicAiSubsystem secondary = Objects.requireNonNull(fixture.secondary(), "本用例需要第二台 AI");
        assertAim(helper, fixture.weapon(), secondary, expected, expectedFiring, message + "（省略间隔）");
    }

    /**
     * 在服务端主线程核对两台 AI 都没有投递瞄准。
     *
     * @param helper 当前用例的断言助手
     * @param fixture 装了两台 AI 的夹具
     * @param message 断言失败时附带的场景说明
     */
    private static void assertBothNoAim(GameTestHelper helper, Fixture fixture, String message) {
        assertNoAim(helper, fixture.weapon(), fixture.ai(), message + "（显式 -1）");
        BasicAiSubsystem secondary = Objects.requireNonNull(fixture.secondary(), "本用例需要第二台 AI");
        assertNoAim(helper, fixture.weapon(), secondary, message + "（省略间隔）");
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

    private record Fixture(VehicleCore vehicle, SubPart host, BasicAiSubsystem ai,
                           @Nullable BasicAiSubsystem secondary,
                           WeaponControllerSubsystem weapon, SeatSubsystem seat, BasicAiSubsystemAttr attr) {
    }
}
