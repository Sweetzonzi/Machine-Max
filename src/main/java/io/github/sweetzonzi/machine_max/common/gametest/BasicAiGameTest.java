package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.jme3.math.Vector3f;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem.Settings;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicAiSubsystemStaticAttr.FireAllocationAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreTable;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.registry.MMEntities;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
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
 * 服务端 basic_ai 主题场景契约（合并自原 40 条微测试与 BasicAiPursuitGameTest）：
 * 选敌/遮挡/载具代理、交战距离门与点射节奏、关系表与换队、游戏模式门禁与调试命令、
 * 评分与复评策略、实例覆盖存档与停用、以及追击驾驶迟滞。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BasicAiGameTest {

    private static final String BATCH = "mmBasicAi";
    private static final String TEMPLATE = "part_foundation";
    private static final String CONTROLLER_NAME = "subsystem.machine_max.main_controller";
    private static final String CONTROL_CHANNEL = "crew_gunner_control";
    private static final String DEFAULT_MODEL = "machine_max:basic_ai_gunner";
    private static final String AI_NAME = "subsystem.machine_max.ai_gunner";
    private static final String SECOND_AI_NAME = "subsystem.machine_max.ai_gunner_secondary";
    private static final String TURRET_PART = "t90a:t90a_turret";
    private static final String TURRET_SUB_PART = "sub_part.machine_max.main";
    private static final String GUNNER_SEAT = "subsystem.machine_max.gunner_seat";
    private static final ResourceLocation PROBE_DEFINITION = ResourceLocation.parse("machine_max_test:basic_ai_probe");
    private static final ResourceLocation BURST_PROBE_DEFINITION = ResourceLocation.parse("machine_max_test:basic_ai_burst_probe");
    private static final List<ResourceLocation> EXTRA_PROBE_DEFINITIONS = new ArrayList<>();
    private static final String BLUE_TEAM = "mm_ai_test_blue";
    private static final String RED_TEAM = "mm_ai_test_red";
    private static final int INVISIBILITY_TICKS = 20 * 60;

    private BasicAiGameTest() {
    }

    /** 1. 基础选敌、保持、失效重选、信号槽隔离、范围/模式/隐身/遮挡过滤，以及载具代理识别。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void targetSelectionHoldOcclusionAndVehicleProxy(GameTestHelper helper) {
        Fixture fixture = createFixture(helper);
        // 代理包围盒中心偏离炮塔枢轴。把整条斜射线置于本场景上方，避免世界原点的地形介入。
        fixture.vehicle().setPos(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 12, 1))));
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        BlockPos obstruction = BlockPos.containing(origin.x + 4, origin.y, origin.z);
        BlockState previousBlock = helper.getLevel().getBlockState(obstruction);
        Player nearest = null, farther = null, outside = null, creative = null, spectator = null;
        Mob husk = null;
        MMVehicleEntity ownActor = null, unboundActor = null;
        VehicleCore targetVehicle = null;
        try {
            // 超距、创造、旁观、隐身、遮挡目标全部不可入选
            outside = addPlayer(helper, GameType.SURVIVAL, origin.add(40, 0, 0));
            creative = addPlayer(helper, GameType.CREATIVE, origin.add(3, 0, 0));
            spectator = addPlayer(helper, GameType.SPECTATOR, origin.add(4, 0, 0));
            husk = addMob(helper, EntityType.HUSK, origin.add(5, 0, 0));
            husk.setNoAi(true);
            makeInvisible(husk);
            helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
            farther = addPlayer(helper, GameType.SURVIVAL, origin.add(8, 0, 0));
            fixture.ai().onTick();
            assertNoAim(helper, fixture.weapon(), fixture.ai(), "超距、创造、旁观、隐身与被方块遮挡的候选均不得入选");

            // 解除遮挡并放入更近玩家：等待下一次扫描周期，选最近、保持锁定、失效重选、清空不覆盖座位槽位
            helper.getLevel().setBlockAndUpdate(obstruction, previousBlock);
            nearest = addPlayer(helper, GameType.SURVIVAL, origin.add(4, 0, 0));
            int scanInterval = fixture.attr().getStaticAttribute().getScanIntervalTicks();
            for (int i = 0; i < scanInterval; i++) fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), nearest, true, "应选中最近的合格生存玩家");

            AimInputSignal seatAim = new AimInputSignal(origin.add(0, 0, 3), Vec2.ZERO, AimTargetState.Mode.WORLD, true, 0);
            fixture.seat().sendSignalToTarget(CONTROL_CHANNEL, SignalPins.AIM_FIRE, fixture.weapon(), seatAim);
            farther.moveTo(origin.x + 2, origin.y, origin.z, 0, 0);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), nearest, true, "当前目标有效时不因更近候选切换");

            discard(nearest);
            nearest = null;
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), farther, true, "原目标失效后立即重选次近目标");

            discard(farther);
            farther = null;
            makeVisible(husk);
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), husk, true, "可见的非玩家活物应成为目标");

            discard(husk);
            husk = null;
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai()) == EmptySignal.INSTANCE
                            && delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.seat()) == seatAim,
                    "无目标时只撤销 AI 槽位，不覆盖座位发送者槽位");

            // 载具代理：跳过自身代理与未绑定代理，锁定另一辆有效载具的代理
            ownActor = new MMVehicleEntity(helper.getLevel(), fixture.vehicle());
            ownActor.moveTo(origin.x, origin.y, origin.z, 0, 0);
            unboundActor = new MMVehicleEntity(MMEntities.MM_VEHICLE_ENTITY.get(), helper.getLevel());
            unboundActor.moveTo(origin.x + 4, origin.y, origin.z, 0, 0);
            var targetType = PartDefinitions.regular(false).get(ResourceLocation.parse(TURRET_PART));
            RegularPart targetPart = PartFactory.createRegular(targetType, targetType.variants.keySet().iterator().next(), helper.getLevel());
            targetVehicle = new VehicleCore(helper.getLevel(), targetPart);
            targetVehicle.setPos(origin.add(10, 0, 0));
            helper.assertTrue(ObjectManager.registerVehicle(targetVehicle), "第二辆载具应成功登记");
            targetVehicle.maintainActorEntity();
            MMVehicleEntity otherActor = Objects.requireNonNull(targetVehicle.getActorEntity(), "第二辆载具应创建代理");
            helper.assertTrue(helper.getLevel().addFreshEntity(ownActor) && helper.getLevel().addFreshEntity(unboundActor),
                    "代理实体应进入世界");
            for (int i = 0; i < scanInterval; i++) fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), otherActor, true, "应跳过自身与未绑定代理，锁定另一辆载具");
            helper.succeed();
        } finally {
            helper.getLevel().setBlockAndUpdate(obstruction, previousBlock);
            discard(nearest);
            discard(farther);
            discard(outside);
            discard(creative);
            discard(spectator);
            discard(husk);
            discard(ownActor);
            discard(unboundActor);
            if (targetVehicle != null) ObjectManager.removeVehicle(targetVehicle, false);
            fixture.vehicle().onRemoveFromLevel();
        }
    }

    /** 2. 交战距离门（门外只跟瞄、进门开火、门内优先）与点射节奏（连打/停火循环且停火仍跟瞄）。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 400)
    public static void engageRangeGateAndBurstRhythm(GameTestHelper helper) {
        registerProbeDefinitions();
        Fixture fixture = createFixture(helper, BURST_PROBE_DEFINITION);
        BasicAiSubsystemStaticAttr model = fixture.attr().getStaticAttribute();
        int burstTicks = model.getBurstTicks();
        int pauseTicks = model.getBurstPauseTicks();
        double trackDistance = (model.getEngageRange() + model.getScanRange()) / 2.0;
        Vec3 origin = position(fixture.host());
        Mob far = null, near = null;
        try {
            helper.assertTrue(burstTicks > 0 && model.getEngageRange() < model.getScanRange(),
                    "夹具应同时具备点射节奏与交战门外区间");
            far = addMob(helper, EntityType.COW, origin.add(0, trackDistance, 0));
            near = addMob(helper, EntityType.COW, origin.add(0, 4, 0));
            for (Mob mob : List.of(far, near)) {
                mob.setNoAi(true);
                mob.setNoGravity(true);
            }
            makeInvisible(near);

            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), far, false, "交战门外目标只跟瞄不开火");

            // 可交战目标可见后，下一轮扫描应取代门外目标并立即起手点射节奏
            makeVisible(near);
            for (int tick = 0; tick < model.getScanIntervalTicks(); tick++) {
                fixture.ai().onTick();
            }
            assertAim(helper, fixture.weapon(), fixture.ai(), near, true, "可交战目标应取代门外跟瞄目标并开火");

            // 走完剩余连打段、停火段与新一轮起手
            for (int tick = 1; tick < burstTicks + pauseTicks; tick++) {
                fixture.ai().onTick();
                assertAim(helper, fixture.weapon(), fixture.ai(), near, tick < burstTicks,
                        "点射第 " + tick + " tick 的扳机位应符合节奏且持续跟瞄");
            }
            fixture.ai().onTick();
            assertAim(helper, fixture.weapon(), fixture.ai(), near, true, "一轮走完后应从连打重新起手");
            helper.succeed();
        } finally {
            discard(far);
            discard(near);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /** 3. 目标关系表（队伍/标签/any/三档敌意分类）、多型号独立规则顺序，以及目标换队无替补清空/有替补重启点射。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 200)
    public static void relationRulesTeamSwitchingAndPerModelTables(GameTestHelper helper) {
        registerProbeDefinitions();
        Vec3 origin = Vec3.ZERO;
        PlayerTeam blue = team(helper, BLUE_TEAM);
        PlayerTeam red = team(helper, RED_TEAM);
        Mob cow = null, zombie = null, wolf = null, skeleton = null;
        try {
            // A. 队伍、实体标签与 any 兜底规则
            ResourceLocation teamModel = probeWithRules("team_rules", """
                    [{"type":"team","relation":"friendly","name":"mm_ai_test_blue"},
                     {"type":"team","relation":"hostile","name":"mm_ai_test_red"}]""");
            ResourceLocation anyAfterFriendly = probeWithRules("any_selector", """
                    [{"type":"team","relation":"friendly","name":"mm_ai_test_blue"},
                     {"type":"any","relation":"hostile"}]""");
            Fixture f1 = createFixture(helper, teamModel, anyAfterFriendly);
            try {
                origin = position(f1.host());
                clearCorridor(helper, origin);
                cow = addMob(helper, EntityType.COW, origin.add(2, 0, 0));
                zombie = addMob(helper, EntityType.ZOMBIE, origin.add(4, 0, 0));
                wolf = addMob(helper, EntityType.WOLF, origin.add(6, 0, 0));
                skeleton = addMob(helper, EntityType.SKELETON, origin.add(8, 0, 0));
                for (Mob mob : List.of(cow, zombie, wolf, skeleton)) {
                    mob.setNoAi(true);
                    mob.setNoGravity(true);
                }
                joinTeam(helper, cow, blue);
                joinTeam(helper, skeleton, red);
                tickBoth(f1);
                assertAim(helper, f1.weapon(), f1.ai(), skeleton, true, "队伍规则跳过更近友方与未分类，选红队敌对");
                assertAim(helper, f1.weapon(), f1.secondary(), zombie, true, "any 兜底跳过友方例外，选中最近的剩余目标");
            } finally {
                f1.vehicle().onRemoveFromLevel();
            }

            // B. 敌意三档（enemy / passive / neutral）与实体类型标签 + 两型号规则顺序隔离
            ResourceLocation enemyModel = probeWithRules("h_enemy", "[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"enemy\"}]");
            ResourceLocation passiveModel = probeWithRules("h_passive", "[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"passive\"}]");
            Fixture f2 = createFixture(helper, enemyModel, passiveModel);
            try {
                tickBoth(f2);
                assertAim(helper, f2.weapon(), f2.ai(), zombie, true, "enemy 档跳过更近被动牛选中僵尸");
                assertAim(helper, f2.weapon(), f2.secondary(), cow, true, "passive 档只选被动牛");
            } finally {
                f2.vehicle().onRemoveFromLevel();
            }

            ResourceLocation neutralModel = probeWithRules("h_neutral", "[{\"type\":\"hostility\",\"relation\":\"hostile\",\"value\":\"neutral\"}]");
            ResourceLocation tagModel = probeWithRules("tag_skel", "[{\"type\":\"entity_type_tag\",\"relation\":\"hostile\",\"id\":\"minecraft:skeletons\"}]");
            Fixture f3 = createFixture(helper, neutralModel, tagModel);
            try {
                tickBoth(f3);
                assertAim(helper, f3.weapon(), f3.ai(), wolf, true, "neutral 档跳过牛和僵尸只选狼");
                assertAim(helper, f3.weapon(), f3.secondary(), skeleton, true, "entity_type_tag 只选命中骨架标签的目标");
            } finally {
                f3.vehicle().onRemoveFromLevel();
            }

            // 规则顺序：同型号目标先写先命中
            ResourceLocation typedFirst = probeWithRules("typed_first", """
                    [{"type":"entity_type","relation":"neutral","id":"minecraft:skeleton"},
                     {"type":"entity_type_tag","relation":"hostile","id":"minecraft:skeletons"}]""");
            Fixture f4 = createFixture(helper, typedFirst, tagModel);
            try {
                tickBoth(f4);
                assertNoAim(helper, f4.weapon(), f4.ai(), "精确类型中立在前时不选骨架");
                assertAim(helper, f4.weapon(), f4.secondary(), skeleton, true, "标签敌对在前时选骨架");
            } finally {
                f4.vehicle().onRemoveFromLevel();
            }

            // C. 目标换队（重扫间隔 200 tick）：有替补当 tick 接手并重启点射，无替补当 tick 清空输出
            ResourceLocation swapModel = burstProbeWithRules("team_swap", """
                    [{"type":"team","relation":"hostile","name":"mm_ai_test_red"},
                     {"type":"team","relation":"friendly","name":"mm_ai_test_blue"}]""");
            Fixture f5 = createFixture(helper, swapModel);
            try {
                int burst = f5.attr().getStaticAttribute().getBurstTicks();
                joinTeam(helper, zombie, red); // 距离 4，skeleton 在 8 同属 red
                for (int t = 0; t < burst; t++) {
                    f5.ai().onTick();
                    assertAim(helper, f5.weapon(), f5.ai(), zombie, true, "连打段应持续开火");
                }
                f5.ai().onTick();
                assertAim(helper, f5.weapon(), f5.ai(), zombie, false, "进入停火段只跟瞄");

                joinTeam(helper, zombie, blue);
                f5.ai().onTick();
                assertAim(helper, f5.weapon(), f5.ai(), skeleton, true, "换队后替补当 tick 接手并从新连打起手");

                joinTeam(helper, skeleton, blue);
                f5.ai().onTick();
                helper.assertTrue(delivered(f5.weapon(), CONTROL_CHANNEL, f5.ai()) == EmptySignal.INSTANCE,
                        "换队后无替补应在当 tick 撤销 AI 输出");
            } finally {
                f5.vehicle().onRemoveFromLevel();
            }
            helper.succeed();
        } finally {
            discard(cow);
            discard(zombie);
            discard(wolf);
            discard(skeleton);
            removeTeam(helper, blue);
            removeTeam(helper, red);
            clearProbeDefinitions();
        }
    }

    /** 4. 游戏模式门禁、创造模式敌对调试命令，以及规则不能绕过隐身/旁观候选门槛。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void gameModeGateAndCreativeHostileCommand(GameTestHelper helper) throws CommandSyntaxException {
        registerProbeDefinitions();
        ResourceLocation playerHostile = probeWithRules("creative_gate", """
                [{"type":"entity_type_tag","relation":"hostile","id":"minecraft:skeletons"},
                 {"type":"entity_type","relation":"hostile","id":"minecraft:player"}]""");
        ResourceLocation redTeamOnly = probeWithRules("unmatched_red",
                "[{\"type\":\"team\",\"relation\":\"hostile\",\"name\":\"mm_ai_test_red\"}]");
        Fixture fixture = createFixture(helper, PROBE_DEFINITION, playerHostile);
        Fixture unmatchedFixture = createFixture(helper, redTeamOnly);
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        boolean previous = BasicAiSubsystem.areCreativePlayersHostile();
        Player creative = null, spectator = null, survivor = null;
        Mob invisibleSkeleton = null;
        try {
            creative = addPlayer(helper, GameType.CREATIVE, origin.add(3, 0, 0));
            spectator = addPlayer(helper, GameType.SPECTATOR, origin.add(5, 0, 0));
            invisibleSkeleton = addMob(helper, EntityType.SKELETON, origin.add(4, 0, 0));
            invisibleSkeleton.setNoAi(true);
            makeInvisible(invisibleSkeleton);

            // 开关关闭时：无表与显式玩家规则均拦截创造模式；隐身与旁观永远被拦
            BasicAiSubsystem.setCreativePlayersHostile(false);
            tickBoth(fixture);
            assertBothNoAim(helper, fixture, "开关关闭时创造、旁观与隐身目标均不得入选");

            // 生存模式玩家不受创造开关门禁拦截
            survivor = addPlayer(helper, GameType.SURVIVAL, origin.add(6, 0, 0));
            fixture.secondary().onTick();
            assertAim(helper, fixture.weapon(), fixture.secondary(), survivor, true,
                    "生存玩家不受创造模式开关限制，表内玩家敌对规则生效");
            discard(survivor);
            survivor = null;

            // 通过命令开启并查询创造模式敌对：旧行为与玩家规则放行，但未命中规则表仍保持未知
            var commands = helper.getLevel().getServer().getCommands();
            var source = helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel());
            commands.performPrefixedCommand(source, "mm ai hostile creative_players true");
            helper.assertTrue(commands.getDispatcher().execute("mm ai hostile creative_players", source) > 0
                    && BasicAiSubsystem.areCreativePlayersHostile(), "命令应能开启并查询创造模式敌对状态");
            tickBoth(fixture);
            unmatchedFixture.ai().onTick();
            assertBothAim(helper, fixture, creative, true, "开关打开后无表与显式玩家规则均锁定创造玩家");
            assertNoAim(helper, unmatchedFixture.weapon(), unmatchedFixture.ai(),
                    "有规则表但未命中时，开启创造开关也不得把创造/旁观玩家改成敌对");

            // 关回开关当 tick 撤销信号
            BasicAiSubsystem.setCreativePlayersHostile(false);
            fixture.ai().onTick();
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, fixture.ai()) == EmptySignal.INSTANCE,
                    "目标回到中立时应在当 tick 撤销 AI 信号");
            helper.succeed();
        } finally {
            BasicAiSubsystem.setCreativePlayersHostile(previous);
            discard(creative);
            discard(spectator);
            discard(survivor);
            discard(invisibleSkeleton);
            fixture.vehicle().onRemoveFromLevel();
            unmatchedFixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /** 5. 目标评分排序、遮挡与关系门禁优先级、负分/空表退化，以及默认/-1/周期/长周期复评策略。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 200)
    public static void targetScoringVisibilityAndRetargetPolicies(GameTestHelper helper) {
        String huskScore = """
                "target_scores":[{"type":"constant","value":100,"condition":{"type":"entity_type","id":"minecraft:husk"}}]""";
        PlayerTeam blue = team(helper, BLUE_TEAM);
        Mob cow = null, husk = null, rival = null;
        BlockPos obstruction = null;
        BlockState previousBlock = null;
        try {
            // A. 评分胜过距离、失去后回落零分、被挡高分不挡可见低分、关系门禁先于评分、负分/空表仍按距离择近
            ResourceLocation scoreModel = scoreProbe("score_basic", 1, "{" + huskScore + "}", null);
            ResourceLocation gatedModel = scoreProbe("score_gated", 1,
                    "{\"target_scores\":[{\"type\":\"constant\",\"value\":1000,\"condition\":{\"type\":\"team\",\"name\":\"mm_ai_test_blue\"}}]}",
                    "[{\"type\":\"team\",\"relation\":\"friendly\",\"name\":\"mm_ai_test_blue\"},{\"type\":\"any\",\"relation\":\"hostile\"}]");
            Fixture fScore = createFixture(helper, scoreModel, gatedModel);
            Vec3 origin = position(fScore.host());
            clearCorridor(helper, origin);
            obstruction = BlockPos.containing(origin.x + 4, origin.y, origin.z);
            previousBlock = helper.getLevel().getBlockState(obstruction);
            try {
                cow = addMob(helper, EntityType.COW, origin.add(0, 4, 0));
                husk = addMob(helper, EntityType.HUSK, origin.add(8, 0, 0));
                for (Mob mob : List.of(cow, husk)) {
                    mob.setNoAi(true);
                    mob.setNoGravity(true);
                }
                joinTeam(helper, cow, blue);
                tickBoth(fScore);
                assertAim(helper, fScore.weapon(), fScore.ai(), husk, true, "更远高分 husk 胜过更近零分 cow");
                assertAim(helper, fScore.weapon(), fScore.secondary(), husk, true, "友方拿到最高分仍被关系门禁过滤");

                helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
                fScore.ai().onTick();
                assertAim(helper, fScore.weapon(), fScore.ai(), cow, true, "被挡高分目标不阻塞排序后的可见零分候选");
                helper.getLevel().setBlockAndUpdate(obstruction, previousBlock);
            } finally {
                fScore.vehicle().onRemoveFromLevel();
            }

            ResourceLocation negModel = scoreProbe("neg", 1, "{\"target_scores\":[{\"type\":\"constant\",\"value\":-100}]}", null);
            ResourceLocation emptyModel = scoreProbe("empty", 1, "{\"target_scores\":[]}", null);
            Fixture fTie = createFixture(helper, negModel, emptyModel);
            try {
                tickBoth(fTie);
                assertBothAim(helper, fTie, cow, true, "全负分与空评分表均不淘汰候选，同分按距离择近");
            } finally {
                fTie.vehicle().onRemoveFromLevel();
            }

            // B. 省略与显式 -1 重选间隔一致：门外替换（不比分数）、失效/遮挡当 tick 重获
            ResourceLocation explicitNeg1 = scoreProbe("no_retarget_exp", 1,
                    "{\"engage_range\":8,\"retarget_interval_ticks\":-1," + huskScore + "}", null);
            ResourceLocation omittedRetarget = scoreProbe("no_retarget_omit", 1,
                    "{\"engage_range\":8," + huskScore + "}", null);
            Fixture fNoRetarget = createFixture(helper, explicitNeg1, omittedRetarget);
            try {
                husk.moveTo(origin.x, origin.y + 20, origin.z, 0, 0);
                cow.moveTo(origin.x + 6, origin.y, origin.z, 0, 0);
                tickBoth(fNoRetarget);
                assertBothAim(helper, fNoRetarget, husk, false, "首次捕获可跟瞄门外高分目标但不开火");
                tickBoth(fNoRetarget);
                assertBothAim(helper, fNoRetarget, cow, true, "门外替换不比总分：门内低分取代门外高分");

                helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
                tickBoth(fNoRetarget);
                assertBothAim(helper, fNoRetarget, husk, false, "当前目标被挡当 tick 重获可见目标");
                helper.getLevel().setBlockAndUpdate(obstruction, previousBlock);
            } finally {
                fNoRetarget.vehicle().onRemoveFromLevel();
            }

            // C. 周期复评：到期才抢锁、先分门内门外两档、跳过被挡门内候选、保留同目标不重置点射相位、长周期不拖门外替换
            ResourceLocation periodicModel = scoreProbe("periodic", 5, """
                    {"engage_range":8,"retarget_interval_ticks":3,
                     "fire_allocation":{"burst_ticks":5,"burst_pause_ticks":5},
                     "target_scores":[{"type":"distance","start_at":8,"full_at":40,"value":100}]}""", null);
            ResourceLocation longPeriodic = scoreProbe("long_periodic", 1,
                    "{\"engage_range\":8,\"retarget_interval_ticks\":1200}", null);
            Fixture fPeriodic = createFixture(helper, periodicModel, longPeriodic);
            try {
                // 仅一个门内目标时，走完点射周期（跨过 t+3、t+6 复评）相位不重置
                husk.moveTo(origin.x, origin.y + 20, origin.z, 0, 0);
                makeInvisible(husk);
                cow.moveTo(origin.x + 2, origin.y, origin.z, 0, 0);
                for (int t = 0; t < 10; t++) {
                    fPeriodic.ai().onTick();
                    assertAim(helper, fPeriodic.weapon(), fPeriodic.ai(), cow, t < 5,
                            "周期复评保留同一目标时不得重置点射相位 (tick " + t + ")");
                }
                // 门外跟瞄 + 到期复评：被挡门内跳过，改选更高分门外 rival；放开可见门内后，门内低分压过门外高分
                discard(cow);
                cow = null;
                makeVisible(husk);
                fPeriodic.ai().onTick();
                assertAim(helper, fPeriodic.weapon(), fPeriodic.ai(), husk, false, "只剩门外目标时跟瞄");
                rival = addMob(helper, EntityType.HUSK, origin.add(0, 30, 0));
                rival.setNoAi(true);
                rival.setNoGravity(true);
                cow = addMob(helper, EntityType.COW, origin.add(6, 0, 0));
                cow.setNoAi(true);
                cow.setNoGravity(true);
                helper.getLevel().setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
                fPeriodic.ai().onTick();
                fPeriodic.ai().onTick();
                assertAim(helper, fPeriodic.weapon(), fPeriodic.ai(), husk, false, "复评到期前不得换靶");
                fPeriodic.ai().onTick();
                assertAim(helper, fPeriodic.weapon(), fPeriodic.ai(), rival, false, "到期复评跳过被挡门内，选可见更高分门外目标");

                helper.getLevel().setBlockAndUpdate(obstruction, previousBlock);
                for (int i = 0; i < 3; i++) fPeriodic.ai().onTick();
                assertAim(helper, fPeriodic.weapon(), fPeriodic.ai(), cow, true, "门内可见后先分门内门外两档，门内低分胜过门外高分");

                // 长周期（1200 tick）同样不拖住门外替换与目标失效重获
                fPeriodic.secondary().onTick();
                assertAim(helper, fPeriodic.weapon(), fPeriodic.secondary(), cow, true, "长周期先锁门内");
                cow.moveTo(origin.x, origin.y + 12, origin.z, 0, 0);
                fPeriodic.secondary().onTick();
                assertAim(helper, fPeriodic.weapon(), fPeriodic.secondary(), cow, false, "退到门外立刻停火");
                cow.moveTo(origin.x + 2, origin.y, origin.z, 0, 0);
                discard(cow);
                cow = null;
                fPeriodic.secondary().onTick();
                assertAim(helper, fPeriodic.weapon(), fPeriodic.secondary(), husk, false, "目标失效当 tick 重获，不等长周期");
            } finally {
                fPeriodic.vehicle().onRemoveFromLevel();
            }
            helper.succeed();
        } finally {
            if (obstruction != null && previousBlock != null) {
                helper.getLevel().setBlockAndUpdate(obstruction, previousBlock);
            }
            discard(cow);
            discard(husk);
            discard(rival);
            removeTeam(helper, blue);
            clearProbeDefinitions();
        }
    }

    /** 6. 实例级配置覆盖（关系表、交战距离、点射、评分与复评周期）：独立生效、存档往返、等值不重置、恢复继承与停用隔离。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void instanceOverridesPersistenceAndDeactivation(GameTestHelper helper) {
        registerProbeDefinitions();
        ResourceLocation model = scoreProbe("inst_override", 5, """
                {"engage_range":16,"retarget_interval_ticks":2,
                 "fire_allocation":{"burst_ticks":1,"burst_pause_ticks":4},
                 "target_scores":[{"type":"constant","value":100,"condition":{"type":"entity_type","id":"minecraft:husk"}}]}""",
                "[{\"type\":\"any\",\"relation\":\"hostile\"}]");
        Fixture fixture = createFixture(helper, model, model);
        BasicAiSubsystem ai = fixture.ai();
        BasicAiSubsystem other = fixture.secondary();
        Vec3 origin = position(fixture.host());
        clearCorridor(helper, origin);
        Mob cow = null, husk = null;
        try {
            cow = addMob(helper, EntityType.COW, origin.add(0, 10, 0));
            cow.setNoAi(true);
            cow.setNoGravity(true);

            // 关系表空覆盖立即撤销旧信号、持久化往返且不影响同型号另一台 AI
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, cow, true, "继承规则应选中目标");
            var emptyRules = orient("[]");
            ai.applySettings(new Settings(emptyRules, Optional.empty(), Optional.empty()));
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, ai) == EmptySignal.INSTANCE,
                    "覆盖空关系表当刻撤销旧信号");
            CompoundTag rulesTag = ai.saveData(new CompoundTag());
            ai.applySettings(Settings.INHERIT);
            ai.loadData(rulesTag);
            helper.assertTrue(ai.getSettings().rules().equals(emptyRules), "显式空表重载后仍保留");
            tickBoth(fixture);
            assertNoAim(helper, fixture.weapon(), ai, "空表覆盖后不选敌");
            assertAim(helper, fixture.weapon(), other, cow, true, "同型号另一台 AI 不受覆盖影响");

            // 交战距离 + 点射 + 空评分表 + 关闭复评：保存恢复、等值提交不重置相位、停用仅清本机槽位
            var custom = new Settings(BasicAiSubsystemStaticAttr.AiOrient.EMPTY,
                    Optional.of(8f), Optional.of(new FireAllocationAttr(1, 2)),
                    Optional.of(TargetScoreTable.EMPTY), Optional.of(-1));
            ai.applySettings(custom);
            CompoundTag customTag = ai.saveData(new CompoundTag());
            ai.applySettings(Settings.INHERIT);
            ai.loadData(customTag);
            helper.assertTrue(ai.getSettings().equals(custom), "完整实例策略应保存和恢复");

            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, cow, false, "覆盖交战距离 8m 后，10m 处只跟瞄不开火");
            cow.moveTo(origin.x, origin.y + 4, origin.z, 0, 0);
            husk = addMob(helper, EntityType.HUSK, origin.add(0, 6, 0));
            husk.setNoAi(true);
            husk.setNoGravity(true);
            ai.onTick();
            assertAim(helper, fixture.weapon(), ai, cow, true, "空评分表按距离选近目标并起手点射");
            ai.applySettings(custom);
            ai.onTick();
            other.onTick();
            other.onTick();
            assertAim(helper, fixture.weapon(), ai, cow, false, "等值提交不重置停火相位，关闭复评不换靶");
            assertAim(helper, fixture.weapon(), other, husk, true, "另一台仍按型号评分与周期换选高分 husk");

            ai.setActive(false);
            helper.assertTrue(delivered(fixture.weapon(), CONTROL_CHANNEL, ai) == EmptySignal.INSTANCE
                            && ai.getSettings().equals(custom) && ai.isInteractable(),
                    "停用仅释放本机控制槽，不改策略也不锁定维护口");
            assertAim(helper, fixture.weapon(), other, husk, true, "停用不影响另一台 AI 输出");

            ai.setActive(true);
            ai.applySettings(Settings.INHERIT);
            CompoundTag inheritTag = ai.saveData(new CompoundTag());
            helper.assertTrue(!inheritTag.contains("target_relations_override")
                            && !inheritTag.contains("target_scores_override")
                            && !inheritTag.contains("retarget_interval_ticks_override")
                            && ai.retargetIntervalTicks() == 2 && !ai.targetScores().isEmpty(),
                    "恢复继承后清除覆盖键并回到型号默认");
            helper.succeed();
        } finally {
            discard(cow);
            discard(husk);
            fixture.vehicle().onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    /** 7. 追击驾驶迟滞（合并自 BasicAiPursuitGameTest）：交战门外给油门、进停车带收手、再出门重启步。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void pursuesTargetOutsideEngageRangeAndStopsInside(GameTestHelper helper) {
        ResourceLocation pursuitModel = registerProbe("machine_max_test:basic_ai_pursuit_probe",
                "{\"type\":\"machine_max:basic_ai\","
                        + "\"observe\":{\"scan_range\":48,\"scan_interval_ticks\":5},"
                        + "\"decide\":{\"engage_range\":32},"
                        + "\"drive\":{\"chase_speed\":8}}");
        var chassisType = PartDefinitions.regular(false)
                .get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ae86_chassis"));
        helper.assertTrue(chassisType != null, "缺少夹具零件 machine_max:ae86_chassis");
        RegularPart chassis = PartFactory.createRegular(chassisType,
                chassisType.variants.keySet().iterator().next(), helper.getLevel());
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), chassis);
        CarControllerSubsystem controller = chassis.subParts.values().stream()
                .flatMap(sub -> sub.ownSubsystems().stream())
                .filter(CarControllerSubsystem.class::isInstance)
                .map(CarControllerSubsystem.class::cast)
                .findFirst().orElseThrow();
        BasicAiSubsystem ai = new BasicAiSubsystem(chassis.rootSubPart, "subsystem.machine_max.pursuit_probe",
                new BasicAiSubsystemAttr(pursuitModel, Map.of()));
        chassis.rootSubPart.installSubsystem("subsystem.machine_max.pursuit_probe", ai);
        chassis.rootSubPart.setLinearVelocity(Vector3f.ZERO);
        chassis.rootSubPart.setAngularVelocity(Vector3f.ZERO);
        Vec3 origin = position(chassis.rootSubPart);
        Vec3 outside = new Vec3(36.0, 20.0, 0.0);
        Vec3 inside = new Vec3(20.0, 20.0, 0.0);
        Mob target = null;
        try {
            target = addMob(helper, EntityType.HUSK, origin.add(outside));
            target.setNoAi(true);
            target.setNoGravity(true);

            ai.onTick();
            MoveInputSignal cmd = driveCommand(controller, ai);
            helper.assertTrue(cmd != null && cmd.getMoveInput()[2] > 0,
                    "门外应接管行驶并给正油门接近目标，实际 " + (cmd == null ? "null" : cmd.getMoveInput()[2]));

            target.moveTo(origin.x + inside.x, origin.y + inside.y, origin.z + inside.z, 0, 0);
            ai.onTick();
            ai.onTick();
            helper.assertTrue(driveCommand(controller, ai) == null && ai.autopilotRoute() == null,
                    "目标进停车带内应收手并清空追击参考");

            target.moveTo(origin.x + outside.x, origin.y + outside.y, origin.z + outside.z, 0, 0);
            ai.onTick();
            cmd = driveCommand(controller, ai);
            helper.assertTrue(cmd != null && cmd.getMoveInput()[2] > 0, "目标再跑出交战门时应重新起步");
            helper.succeed();
        } finally {
            discard(target);
            vehicle.onRemoveFromLevel();
            clearProbeDefinitions();
        }
    }

    // ------------------------------------------------------------------ 夹具与断言

    private static Fixture createFixture(GameTestHelper helper) {
        return createFixture(helper, ResourceLocation.parse(DEFAULT_MODEL), null);
    }

    private static Fixture createFixture(GameTestHelper helper, ResourceLocation definition) {
        return createFixture(helper, definition, null);
    }

    private static Fixture createFixture(GameTestHelper helper, ResourceLocation definition,
                                         @Nullable ResourceLocation secondDefinition) {
        BasicAiSubsystemAttr attr = new BasicAiSubsystemAttr(definition, Map.of(CONTROL_CHANNEL, List.of(CONTROLLER_NAME)));
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse(TURRET_PART));
        RegularPart part = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        SubPart turret = part.subParts.get(TURRET_SUB_PART);
        BasicAiSubsystem ai = new BasicAiSubsystem(turret, AI_NAME, attr);
        turret.installSubsystem(AI_NAME, ai);
        BasicAiSubsystem second = null;
        if (secondDefinition != null) {
            second = new BasicAiSubsystem(turret, SECOND_AI_NAME,
                    new BasicAiSubsystemAttr(secondDefinition, Map.of(CONTROL_CHANNEL, List.of(CONTROLLER_NAME))));
            turret.installSubsystem(SECOND_AI_NAME, second);
        }
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        WeaponControllerSubsystem weapon = (WeaponControllerSubsystem) turret.findOwnSubsystem(CONTROLLER_NAME);
        SeatSubsystem seat = (SeatSubsystem) turret.findOwnSubsystem(GUNNER_SEAT);
        return new Fixture(vehicle, turret, ai, second, weapon, seat, attr);
    }

    private static BasicAiSubsystemStaticAttr.AiOrient orient(String rulesJson) {
        return BasicAiSubsystemStaticAttr.AiOrient.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"target_relations\":" + rulesJson + "}")).getOrThrow();
    }

    private static ResourceLocation probeWithRules(String key, String rulesJson) {
        return registerProbe("machine_max_test:basic_ai_probe_" + key,
                "{\"type\":\"machine_max:basic_ai\","
                        + "\"observe\":{\"scan_range\":32,\"scan_interval_ticks\":1},"
                        + "\"orient\":{\"target_relations\":" + rulesJson + "}}");
    }

    private static ResourceLocation burstProbeWithRules(String key, String rulesJson) {
        return registerProbe("machine_max_test:basic_ai_burst_probe_" + key,
                "{\"type\":\"machine_max:basic_ai\","
                        + "\"observe\":{\"scan_range\":48,\"scan_interval_ticks\":200},"
                        + "\"decide\":{\"engage_range\":32,"
                        + "\"fire_allocation\":{\"burst_ticks\":5,\"burst_pause_ticks\":5}},"
                        + "\"orient\":{\"target_relations\":" + rulesJson + "}}");
    }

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

    private static void registerProbeDefinitions() {
        registerProbe(PROBE_DEFINITION.toString(), "{\"type\":\"machine_max:basic_ai\","
                + "\"observe\":{\"scan_range\":32,\"scan_interval_ticks\":1}}");
        registerProbe(BURST_PROBE_DEFINITION.toString(), "{\"type\":\"machine_max:basic_ai\","
                + "\"observe\":{\"scan_range\":48,\"scan_interval_ticks\":200},"
                + "\"decide\":{\"engage_range\":32,"
                + "\"fire_allocation\":{\"burst_ticks\":5,\"burst_pause_ticks\":5}}}");
    }

    private static ResourceLocation registerProbe(String definition, String json) {
        ResourceLocation id = ResourceLocation.parse(definition);
        AbstractSubsystemStaticAttr staticAttr = AbstractSubsystemStaticAttr.CODEC.parse(
                JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(id, staticAttr);
        EXTRA_PROBE_DEFINITIONS.add(id);
        return id;
    }

    private static void clearProbeDefinitions() {
        for (ResourceLocation definition : EXTRA_PROBE_DEFINITIONS) {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(definition);
        }
        EXTRA_PROBE_DEFINITIONS.clear();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(PROBE_DEFINITION);
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(BURST_PROBE_DEFINITION);
    }

    private static void clearCorridor(GameTestHelper helper, Vec3 origin) {
        for (int dx = 1; dx <= 10; dx++) {
            helper.getLevel().setBlockAndUpdate(
                    BlockPos.containing(origin.x + dx, origin.y, origin.z), Blocks.AIR.defaultBlockState());
        }
    }

    private static PlayerTeam team(GameTestHelper helper, String name) {
        Scoreboard scoreboard = helper.getLevel().getScoreboard();
        PlayerTeam existing = scoreboard.getPlayerTeam(name);
        if (existing != null) scoreboard.removePlayerTeam(existing);
        return scoreboard.addPlayerTeam(name);
    }

    private static void joinTeam(GameTestHelper helper, LivingEntity entity, PlayerTeam team) {
        helper.assertTrue(helper.getLevel().getScoreboard().addPlayerToTeam(entity.getScoreboardName(), team),
                "目标活物应加入测试队伍 " + team.getName());
    }

    private static void removeTeam(GameTestHelper helper, PlayerTeam team) {
        helper.getLevel().getScoreboard().removePlayerTeam(team);
    }

    private static Player addPlayer(GameTestHelper helper, GameType gameType, Vec3 position) {
        Player player = helper.makeMockPlayer(gameType);
        player.moveTo(position.x, position.y, position.z, 0, 0);
        helper.assertTrue(helper.getLevel().addFreshEntity(player), "模拟玩家应成功加入测试世界");
        return player;
    }

    private static Mob addMob(GameTestHelper helper, EntityType<? extends Mob> type, Vec3 position) {
        Mob mob = type.create(helper.getLevel());
        helper.assertTrue(mob != null, "测试活物应能创建");
        mob.moveTo(position.x, position.y, position.z, 0, 0);
        helper.assertTrue(helper.getLevel().addFreshEntity(mob), "测试活物应成功加入测试世界");
        return mob;
    }

    private static void discard(@Nullable Entity entity) {
        if (entity != null) entity.discard();
    }

    private static void makeInvisible(LivingEntity entity) {
        entity.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, INVISIBILITY_TICKS, 0, false, false));
        entity.setInvisible(true);
    }

    private static void makeVisible(LivingEntity entity) {
        entity.removeEffect(MobEffects.INVISIBILITY);
        entity.setInvisible(false);
    }

    private static Vec3 position(SubPart subPart) {
        var point = subPart.getPosition();
        return new Vec3(point.x, point.y, point.z);
    }

    private static void assertAim(GameTestHelper helper, WeaponControllerSubsystem weapon, BasicAiSubsystem ai,
                                  LivingEntity expected, boolean expectedFiring, String message) {
        Object signal = delivered(weapon, CONTROL_CHANNEL, ai);
        helper.assertTrue(signal instanceof AimInputSignal, message + "（必须输出 AimInputSignal）");
        EntityTarget target = EntityTarget.of(expected);
        AimInputSignal aim = (AimInputSignal) signal;
        helper.assertTrue(aim.aimPoint.distanceToSqr(target.point(1)) < 1.0e-6, message + "（瞄准点应取包围盒中心）");
        helper.assertTrue(aim.firing == expectedFiring, message + "（扳机位不符）");
    }

    private static void assertNoAim(GameTestHelper helper, WeaponControllerSubsystem weapon,
                                    BasicAiSubsystem ai, String message) {
        Object signal = delivered(weapon, CONTROL_CHANNEL, ai);
        helper.assertTrue(signal == null || signal == EmptySignal.INSTANCE,
                message + "（不得输出瞄准信号，实际为 " + signal + "）");
    }

    private static void tickBoth(Fixture fixture) {
        fixture.ai().onTick();
        Objects.requireNonNull(fixture.secondary(), "本用例需要第二台 AI").onTick();
    }

    private static void assertBothAim(GameTestHelper helper, Fixture fixture, LivingEntity expected,
                                      boolean expectedFiring, String message) {
        assertAim(helper, fixture.weapon(), fixture.ai(), expected, expectedFiring, message + "（A）");
        assertAim(helper, fixture.weapon(), Objects.requireNonNull(fixture.secondary()), expected, expectedFiring, message + "（B）");
    }

    private static void assertBothNoAim(GameTestHelper helper, Fixture fixture, String message) {
        assertNoAim(helper, fixture.weapon(), fixture.ai(), message + "（A）");
        assertNoAim(helper, fixture.weapon(), Objects.requireNonNull(fixture.secondary()), message + "（B）");
    }

    private static Object delivered(ISignalReceiver receiver, String channel, ISignalSender sender) {
        SignalChannel slot = receiver.getSignalInputChannels().get(SignalPins.AIM_FIRE.slotKey(channel));
        return slot == null ? null : slot.get(sender);
    }

    @Nullable
    private static MoveInputSignal driveCommand(ISignalReceiver controller, ISignalSender ai) {
        SignalChannel slot = controller.getSignalInputChannels()
                .get(SignalPins.MOVE.slotKey(CarControllerSubsystem.AUTOPILOT_MOVE));
        Object signal = slot == null ? null : slot.get(ai);
        return signal instanceof MoveInputSignal command ? command : null;
    }

    private record Fixture(VehicleCore vehicle, SubPart host, BasicAiSubsystem ai,
                           @Nullable BasicAiSubsystem secondary,
                           WeaponControllerSubsystem weapon, SeatSubsystem seat, BasicAiSubsystemAttr attr) {
    }
}
