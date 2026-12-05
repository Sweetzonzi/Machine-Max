package io.github.sweetzonzi.machine_max.common.gametest;

import com.mojang.authlib.GameProfile;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.score_reward.EntityKillReward;
import io.github.sweetzonzi.machine_max.common.score_reward.HitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardBatchEntry;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardScoring;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.ArrayList;
import java.util.List;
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
