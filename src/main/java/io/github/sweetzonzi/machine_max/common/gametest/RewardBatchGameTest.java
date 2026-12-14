package io.github.sweetzonzi.machine_max.common.gametest;

import com.mojang.authlib.GameProfile;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ModularSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPartHitDamage;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.score_reward.ConnectorDetachReward;
import io.github.sweetzonzi.machine_max.common.score_reward.EntityKillReward;
import io.github.sweetzonzi.machine_max.common.score_reward.HitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PartDestroyReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardBatchEntry;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardScoring;
import io.github.sweetzonzi.machine_max.common.score_reward.SubsystemDisableReward;
import io.github.sweetzonzi.machine_max.common.score_reward.SubsystemHitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.TrackBreakReward;
import io.github.sweetzonzi.machine_max.common.score_reward.TrackHitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.VehicleDestroyReward;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.OptionalInt;
import java.util.UUID;

/** 使用真实服务端验证战果批次和战果结算入口。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RewardBatchGameTest {
    private RewardBatchGameTest() {}

    @GameTest(template = "part_foundation", batch = "mmRewardBatch")
    public static void rewardBatchPreservesFullList(GameTestHelper helper) {
        var entries = new ArrayList<RewardBatchEntry>();
        var hit = new HitReward(0, HitReward.Outcome.PENETRATED, PlayerReward.NO_TARGET);
        entries.add(new RewardBatchEntry(hit, 3, 30));
        for (int id = 0; id < 128; id++) entries.add(new RewardBatchEntry(new EntityKillReward(10, id), 1, 10));

        var copy = roundTrip(helper, new PlayerRewardBatchPayload(OptionalInt.of(42), entries));
        helper.assertTrue(copy.balance().orElseThrow() == 42, "应保留绝对余额");
        helper.assertTrue(copy.entries().size() == 129, "大批次必须包含全部条目");
        var merged = copy.entries().getFirst();
        helper.assertTrue(merged.reward() instanceof HitReward decoded && decoded.outcome == hit.outcome
                        && decoded.subPartId == PlayerReward.NO_TARGET && merged.count() == 3 && merged.totalScore() == 30,
                "合并命中应保留档位、次数和总分，而不是重新按代表条目计分");
        for (int id = 0; id < 128; id++) {
            var entry = copy.entries().get(id + 1);
            helper.assertTrue(entry.reward() instanceof EntityKillReward kill && kill.entityId == id
                    && entry.count() == 1 && entry.totalScore() == 10, "独立条目必须保持原顺序和分数");
        }
        var balanceOnly = new PlayerRewardBatchPayload(OptionalInt.of(0), List.of());
        helper.assertTrue(balanceOnly.equals(roundTrip(helper, balanceOnly)), "仅余额的包也应可往返");
        helper.succeed();
    }

    /**
     * 验证连接点数字地址可以与其他战果混批，缺省地址不消耗后续条目的字节。
     *
     * @param helper 提供真实注册表和断言
     */
    @GameTest(template = "part_foundation", batch = "mmRewardBatch")
    public static void connectorDetachAddressRoundTrips(GameTestHelper helper) {
        int score = RewardScoring.connectorDetach();
        var known = new ConnectorDetachReward(score, 418, 3);
        var unknown = new ConnectorDetachReward(score, PlayerReward.NO_TARGET, PlayerReward.NO_TARGET);
        var kill = new EntityKillReward(10, 16);
        var batch = new PlayerRewardBatchPayload(OptionalInt.empty(), List.of(
                new RewardBatchEntry(known, 1, score), new RewardBatchEntry(unknown, 1, score),
                new RewardBatchEntry(kill, 1, kill.score())));
        var entries = roundTrip(helper, batch).entries();
        helper.assertTrue(entries.get(0).reward() instanceof ConnectorDetachReward detach
                        && detach.subPartId == known.subPartId && detach.connectorIndex == known.connectorIndex
                        && detach.score() == score && entries.get(0).totalScore() == score,
                "连接断开条目应保留所属子零件 ID、声明序号和得分");
        helper.assertTrue(entries.get(1).reward() instanceof ConnectorDetachReward detach
                        && detach.subPartId == PlayerReward.NO_TARGET && detach.connectorIndex == PlayerReward.NO_TARGET,
                "查不到目标时应保留通用断开战果");
        helper.assertTrue(entries.get(2).reward() instanceof EntityKillReward decoded && decoded.entityId == kill.entityId,
                "缺省目标不得影响后续条目");
        helper.succeed();
    }

    /**
     * 子系统保留声明序号，部件、整车、断带各自保留数字目标，能同包解码。
     *
     * @param helper 真服务端注册表与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmRewardBatch")
    public static void remainingBattleRewardsRoundTrip(GameTestHelper helper) {
        var entries = List.of(
                new RewardBatchEntry(new SubsystemDisableReward(100, 300, 4), 1, 100),
                new RewardBatchEntry(new PartDestroyReward(150, 301), 1, 150),
                new RewardBatchEntry(new VehicleDestroyReward(500, 302), 1, 500),
                new RewardBatchEntry(new TrackBreakReward(100, 303), 1, 100),
                new RewardBatchEntry(new SubsystemHitReward(12, 300, 4), 2, 32),
                new RewardBatchEntry(new SubsystemHitReward(5, PlayerReward.NO_TARGET, PlayerReward.NO_TARGET), 1, 5),
                new RewardBatchEntry(new TrackHitReward(15), 2, 25));
        var decoded = roundTrip(helper, new PlayerRewardBatchPayload(OptionalInt.empty(), entries)).entries();
        helper.assertTrue(decoded.get(0).reward() instanceof SubsystemDisableReward subsystem
                && subsystem.subPartId == 300 && subsystem.subsystemIndex == 4, "瘫痪保留宿主和声明序");
        helper.assertTrue(decoded.get(1).reward() instanceof PartDestroyReward part && part.subPartId == 301, "部件保留根地址");
        helper.assertTrue(decoded.get(2).reward() instanceof VehicleDestroyReward vehicle && vehicle.subPartId == 302, "整车保留代表地址");
        helper.assertTrue(decoded.get(3).reward() instanceof TrackBreakReward track && track.subPartId == 303, "断带保留受击成员地址");
        helper.assertTrue(decoded.get(4).reward() instanceof SubsystemHitReward hit && hit.subPartId == 300
                && hit.subsystemIndex == 4 && hit.score() == 12 && decoded.get(4).count() == 2
                && decoded.get(4).totalScore() == 32, "子系统命中独立编码地址、分数和合并信息");
        helper.assertTrue(decoded.get(5).reward() instanceof SubsystemHitReward hit
                && hit.subPartId == PlayerReward.NO_TARGET && hit.subsystemIndex == PlayerReward.NO_TARGET,
                "缺省子系统地址不影响后继条目");
        helper.assertTrue(decoded.get(6).reward() instanceof TrackHitReward hit && hit.score() == 15
                && decoded.get(6).count() == 2 && decoded.get(6).totalScore() == 25, "履带命中只需分数，不传名称或成员地址");
        helper.succeed();
    }

    /**
     * 部分损伤按实际扣除量计分；关键模块与非关键模块分别被两人击中，瘫痪只归跨阈值者。
     *
     * @param helper 真服务端夹具与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmRewardBatch")
    public static void subsystemDisableCreditsCriticalHit(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:santana_hull"));
        var part = PartFactory.createRegular(type, type.getVariants().keySet().iterator().next(), helper.getLevel());
        var host = part.rootSubPart;
        var definition = ResourceLocation.parse("machine_max:gametest_critical_reward");
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(definition, new BasicSubsystemStaticAttr(
                new BasicSubsystemStaticAttr.BasicAttr(20f, false, false, true,
                        BasicSubsystemStaticAttr.BasicParticleAttr.DEFAULT),
                BasicSubsystemStaticAttr.BasicSoundAttr.DEFAULT));
        try (var first = new RewardTestPlayer(helper); var second = new RewardTestPlayer(helper)) {
            var subsystem = new ModularSubsystem(host, "reward_probe", new BasicSubsystemDynamicAttr(definition)) {
                @Override
                protected Map<String, ? extends AbstractModuleAttr> defineModules() {
                    return Map.of("critical", new AbstractModuleAttr(1f, true) {},
                            "auxiliary", new AbstractModuleAttr(1f, false) {});
                }
            };
            subsystem.setActive(false);
            int oldFirst = first.rp(), oldSecond = second.rp(), gain = RewardScoring.subsystemDisable() / RewardScoring.SCORE_PER_RP;
            for (int pass = 1; pass <= 2; pass++) {
                strikeModule(subsystem, "critical", 2f, first);
                helper.assertTrue(!subsystem.isDestroyed() && first.rp() == oldFirst + (gain + 10) * (pass - 1) + 2,
                        "尚未瘫痪的子系统损伤也应计分，即使不向部件传播");
                strikeModule(subsystem, "critical", 100f, first);
                strikeModule(subsystem, "critical", 100f, second);
                strikeModule(subsystem, "auxiliary", 100f, second);
                subsystem.onTick();
                helper.assertTrue(subsystem.isDestroyed() && first.rp() == oldFirst + (gain + 10) * pass
                        && second.rp() == oldSecond + 10 * pass,
                        "两人只按各自实扣耐久计分，过量伤害不计分，瘫痪奖只归打坏关键模块者");
                subsystem.routeRepair("critical", 10f);
                subsystem.routeRepair("auxiliary", 10f);
                subsystem.onTick();
                helper.assertFalse(subsystem.isDestroyed(), "修复后瘫痪状态应恢复");
            }
            helper.succeed();
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(definition);
            part.discardUnattached();
        }
    }

    /**
     * 朝测试子系统的指定模块施加伤害。
     *
     * @param subsystem 待测子系统
     * @param name 模块名
     * @param amount 请求伤害量
     * @param attacker 责任玩家
     */
    private static void strikeModule(ModularSubsystem subsystem, String name, float amount, RewardTestPlayer attacker) {
        var host = subsystem.getSubPart();
        var box = new HitBox(host, new HitBoxAttr("reward_probe", "box", "", name,
                MaterialAttr.DEFAULT_ID, 0f, "true", false, null), "reward_probe", new Vector3f());
        var ctx = attacker.hit();
        ctx.extensions().set(MMDamageExtensions.HIT_BOX, box);
        subsystem.settleHit(new SubPartDamageEvent.Pre(host, ctx, amount));
    }

    /**
     * 第一块子零件被毁不奖整件，最后一块归实际打过线的人；同批后续伤害不得领摧毁奖。
     *
     * @param helper 真服务端夹具与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmRewardBatch")
    public static void partDestroyCreditsLastSubPartHit(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("type59:type59_hull"));
        var variant = type.getVariants().entrySet().stream().filter(e -> e.getValue().subParts.size() > 1)
                .map(Map.Entry::getKey).sorted().findFirst().orElseThrow();
        var part = PartFactory.createRegular(type, variant, helper.getLevel());
        try (var first = new RewardTestPlayer(helper); var second = new RewardTestPlayer(helper)) {
            var root = part.rootSubPart;
            var child = part.subParts.values().stream().filter(sub -> sub != root).findFirst().orElseThrow();
            part.subParts.values().stream().filter(sub -> sub != root && sub != child).forEach(sub -> sub.setDestroyed());
            var a = helper.getLevel().damageSources().playerAttack(first.player);
            var b = helper.getLevel().damageSources().playerAttack(second.player);
            int oldFirst = first.rp(), oldSecond = second.rp();
            child.setDurability(1f);
            child.hurt(a, 1f);
            child.postTick();
            helper.assertTrue(child.isDestroyed() && !part.isDestroyed() && first.rp() == oldFirst + 1,
                    "第一块子零件归零只赚普通命中分");

            root.setDurability(2f);
            root.hurt(a, 1f);
            root.hurt(b, 1f);
            root.hurt(a, 1f);
            root.postTick();
            int partRp = RewardScoring.partDestroy() / RewardScoring.SCORE_PER_RP;
            helper.assertTrue(part.isDestroyed() && first.rp() == oldFirst + 2 && second.rp() == oldSecond + 1 + partRp,
                    "同批最后一块子零件归零归中间那击，后续命中不得拿到摧毁奖励");
            helper.succeed();
        } finally {
            part.discardUnattached();
        }
    }

    /**
     * 同一伤害批次内，断带和整车摧毁分别归第一个真正跨阈值的玩家。
     *
     * @param helper 真服务端夹具与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmRewardBatch")
    public static void trackAndVehicleCreditThresholdHits(GameTestHelper helper) {
        var data = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("type59:type59"));
        var vehicle = new VehicleCore(helper.getLevel(), data, PartRestoreMode.FULL_STATE);
        try (var first = new RewardTestPlayer(helper); var second = new RewardTestPlayer(helper)) {
            var track = vehicle.getTrackLinks().getFirst();
            helper.assertTrue(track.isBuilt() && !track.isBroken(), "夹具必须有完整履带");
            int oldFirst = first.rp(), oldSecond = second.rp();
            float sectorMax = track.attr().durabilityPerLink() * track.linkCount() / track.sectors().size();
            helper.assertTrue(track.sectors().fill(0) * sectorMax > 1f, "夹具的扇区应足够承受一次非致命损伤");
            track.damage(0, 1f, track.members().get(0).getId(), first.player);
            track.serverTick();
            helper.assertTrue(!track.isBroken() && first.rp() == oldFirst + 1, "未断开的履带损伤也应按实际损失计分");
            int firstDamageScore = RewardScoring.hit(track.sectors().fill(0) * sectorMax);
            int secondDamageScore = RewardScoring.hit(track.sectors().fill(1) * sectorMax);
            track.damage(0, 1e6f, track.members().get(0).getId(), first.player);
            track.damage(0, 1e6f, track.members().get(0).getId(), second.player);
            track.damage(1, 1e6f, track.members().get(1).getId(), second.player);
            track.serverTick();
            int trackRp = RewardScoring.trackBreak() / RewardScoring.SCORE_PER_RP;
            int firstTrackRp = 1 + firstDamageScore / RewardScoring.SCORE_PER_RP + trackRp;
            int secondTrackRp = secondDamageScore / RewardScoring.SCORE_PER_RP;
            helper.assertTrue(track.isBroken() && first.rp() == oldFirst + firstTrackRp && second.rp() == oldSecond + secondTrackRp,
                    "过量伤害及已撕开的扇区不额外计分，同批第二个断口只产生耐久损失奖励");

            var part = track.members().getFirst().part;
            vehicle.setHp(10f);
            vehicle.onPartDamage(part, List.of(new SubPartHitDamage(6, 6, first.hit(), part),
                    new SubPartHitDamage(5, 5, second.hit(), part), new SubPartHitDamage(2, 2, first.hit(), part)));
            int vehicleRp = RewardScoring.vehicleDestroy() / RewardScoring.SCORE_PER_RP;
            helper.assertTrue(vehicle.getHp() == 0f && first.rp() == oldFirst + firstTrackRp && second.rp() == oldSecond + secondTrackRp + vehicleRp,
                    "车体 HP 归零归第二笔，不归批次首尾的攻击者");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /**
     * 分裂残件被打到零耐久时不再发一份整车摧毁；同一入口对整车仍然计分（上一条用例）。
     *
     * @param helper 真服务端夹具与断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmRewardBatch")
    public static void splitFragmentDestroyDoesNotCreditVehicleKill(GameTestHelper helper) {
        var template = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("type59:type59"));
        var fragmentData = new VehicleData(template.name, UUID.randomUUID(), template.pos, template.min,
                template.max, template.hpRatio, template.parts, template.connections, template.trackLinks,
                template.meta, true);
        var fragment = new VehicleCore(helper.getLevel(), fragmentData, PartRestoreMode.FULL_STATE);
        try (var player = new RewardTestPlayer(helper)) {
            helper.assertTrue(fragment.isSplitFragment(), "夹具应为分裂残件");
            var part = fragment.getPartMap().values().iterator().next();
            int before = player.rp();
            fragment.setHp(10f);
            fragment.onPartDamage(part, List.of(new SubPartHitDamage(20f, 20f, player.hit(), part)));
            helper.assertTrue(fragment.getHp() == 0f && player.rp() == before,
                    "残件被摧毁只结算命中与部件，不应再发整车摧毁");
            helper.succeed();
        } finally {
            fragment.onRemoveFromLevel();
        }
    }

    /** 绑定真实服务器玩家表，便于观察奖励入账；不启动外部客户端。 */
    private static final class RewardTestPlayer implements AutoCloseable {
        final ServerPlayer player;
        final EmbeddedChannel channel;

        RewardTestPlayer(GameTestHelper helper) {
            var level = helper.getLevel();
            UUID id = UUID.randomUUID();
            var cookie = CommonListenerCookie.createInitial(new GameProfile(id, "reward-" + id.toString().substring(0, 8)), false);
            player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
            var connection = new Connection(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel(connection);
            NetworkRegistry.configureMockConnection(connection);
            level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        }

        int rp() {
            return player.getData(MMAttachments.getBLUEPRINT()).getFreeResearchPoint();
        }

        BFDamageContext hit() {
            return BFDamageContext.builder().source(player.level().damageSources().playerAttack(player))
                    .baseDamage(10f).hitPoint(Vec3.ZERO).build();
        }

        @Override
        public void close() {
            player.serverLevel().getServer().getPlayerList().remove(player);
            channel.finishAndReleaseAll();
        }
    }

    /** 已取消及正常的死亡事件均为责任玩家各结算一次。 */
    @GameTest(template = "part_foundation", batch = "mmRewardBatch")
    public static void canceledDeathStillCreditsShooter(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "reward-test"), false);
        var player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        // 登录监听器会发送模组数据；模拟玩家也必须拥有协商后的频道。
        NetworkRegistry.configureMockConnection(connection);
        var canceled = helper.spawn(EntityType.ZOMBIE, new BlockPos(1, 2, 1));
        var confirmed = helper.spawn(EntityType.ZOMBIE, new BlockPos(2, 2, 1));
        var listener = new Object() {
            @SubscribeEvent(priority = EventPriority.HIGHEST)
            public void onDeath(LivingDeathEvent event) {
                if (event.getEntity() == canceled) event.setCanceled(true);
            }
        };
        NeoForge.EVENT_BUS.register(listener);
        try {
            server.getPlayerList().placeNewPlayer(connection, player, cookie);
            var blueprint = player.getData(MMAttachments.getBLUEPRINT());
            int oldBalance = blueprint.getFreeResearchPoint();
            int rewardRp = RewardScoring.entityKill() / RewardScoring.SCORE_PER_RP;
            var damage = helper.getLevel().damageSources().playerAttack(player);
            canceled.hurt(damage, 100);
            helper.assertTrue(canceled.getPose() != Pose.DYING, "事件确实应阻止死亡提交");
            helper.assertTrue(blueprint.getFreeResearchPoint() == oldBalance + rewardRp, "已取消的死亡仍应计一次击杀");
            confirmed.hurt(damage, 100);
            helper.assertTrue(blueprint.getFreeResearchPoint() == oldBalance + 2 * rewardRp, "普通击杀也只计一次");
            helper.succeed();
        } finally {
            NeoForge.EVENT_BUS.unregister(listener);
            canceled.discard();
            confirmed.discard();
            if (server.getPlayerList().getPlayer(player.getUUID()) == player) server.getPlayerList().remove(player);
            channel.finishAndReleaseAll();
        }
    }

    private static PlayerRewardBatchPayload roundTrip(GameTestHelper helper, PlayerRewardBatchPayload batch) {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            PlayerRewardBatchPayload.STREAM_CODEC.encode(buf, batch);
            var result = PlayerRewardBatchPayload.STREAM_CODEC.decode(buf);
            helper.assertTrue(!buf.isReadable(), "解码应消费整个战果批次");
            return result;
        } finally {
            buf.release();
        }
    }
}
