package io.github.sweetzonzi.machine_max.common.score_reward;

import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;

/** 服务端战果入口：即时入账，并在服务器 tick 结束时按受奖玩家合批下行。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class RewardManager {
    private static final Map<MinecraftServer, RewardManager> SERVERS = new IdentityHashMap<>();
    private Map<UUID, Pending> pending = new LinkedHashMap<>();

    private RewardManager() {}

    /**
     * 从一次命中提取战斗归属，不读玩家世界或在线状态；可在入队线程调用。
     *
     * @param ctx 当次命中的上下文
     * @return 伤害源的责任玩家；碰撞或没有可归因的玩家时为 {@code null}
     */
    @Nullable
    public static ServerPlayer damagePlayer(BFDamageContext ctx) {
        return ctx.source().getEntity() instanceof ServerPlayer player
                && !Boolean.TRUE.equals(ctx.extensions().get(MMDamageExtensions.COLLISION_IMPACT)) ? player : null;
    }

    /**
     * 在服务端主线程上报一笔已确认的战果，先入账，再合并本 tick 的个人播报。
     *
     * @param recipient 负责这笔战果且仍在线的玩家
     * @param reward 一笔已计分、尚未合并且类型已注册的奖励；允许零分
     */
    public static void report(ServerPlayer recipient, PlayerReward reward) {
        if (!isCurrentPlayer(recipient)) return;
        RewardType.requireRegistered(reward);
        recipient.getData(MMAttachments.getBLUEPRINT()).creditScore(recipient, reward.score());
        pendingFor(recipient).add(reward);
    }

    /**
     * 预约在本 tick 末同步绝对余额，不产生任何播报条目。
     *
     * @param player 服务端余额已经发生变化的玩家
     */
    public static void balanceChanged(ServerPlayer player) {
        if (isCurrentPlayer(player)) pendingFor(player).balanceDirty = true;
    }

    private static boolean isCurrentPlayer(ServerPlayer player) {
        MinecraftServer server = player.serverLevel().getServer();
        if (!server.isSameThread()) throw new IllegalStateException("Rewards require the server thread");
        return server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    private static Pending pendingFor(ServerPlayer player) {
        var manager = SERVERS.computeIfAbsent(player.serverLevel().getServer(), server -> new RewardManager());
        return manager.pending.computeIfAbsent(player.getUUID(), id -> new Pending());
    }

    @SubscribeEvent
    public static void flush(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        RewardManager manager = SERVERS.get(server);
        if (manager == null || manager.pending.isEmpty()) return;
        var sending = manager.pending;
        manager.pending = new LinkedHashMap<>();
        sending.forEach((id, batch) -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) return;
            var balance = batch.balanceDirty
                    ? OptionalInt.of(player.getData(MMAttachments.getBLUEPRINT()).getFreeResearchPoint())
                    : OptionalInt.empty();
            PacketDistributor.sendToPlayer(player, batch.freeze(balance));
        });
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        clearPlayer(event, false);
    }

    @SubscribeEvent
    public static void onDimensionChange(PlayerEvent.PlayerChangedDimensionEvent event) {
        clearPlayer(event, true);
    }

    private static void clearPlayer(PlayerEvent event, boolean keepBalance) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var manager = SERVERS.get(player.serverLevel().getServer());
        if (manager == null) return;
        var removed = manager.pending.remove(player.getUUID());
        if (keepBalance && removed != null && removed.balanceDirty) pendingFor(player).balanceDirty = true;
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent event) {
        SERVERS.remove(event.getServer());
    }

    static final class Pending {
        private final Map<Object, RewardBatchEntry> merged = new LinkedHashMap<>();
        private final List<RewardBatchEntry> individual = new ArrayList<>();
        private boolean balanceDirty;

        void add(PlayerReward reward) {
            Object key = switch (reward) {
                case HitReward hit -> hit.outcome;
                // 一批破片可能击中多名乘员，逐个保留座位地址。横幅在客户端汇总。
                case EntityHitReward hit -> hit.entityId;
                case SubsystemHitReward ignored -> SubsystemHitReward.class;
                case TrackHitReward ignored -> TrackHitReward.class;
                case RepairReward ignored -> RepairReward.class;
                case ExperienceReward ignored -> ExperienceReward.class;
                default -> null;
            };
            if (key != null) {
                var previous = merged.get(key);
                if (previous == null) merged.put(key, new RewardBatchEntry(reward, 1, reward.score()));
                else merged.put(key, new RewardBatchEntry(reward,
                        Math.incrementExact(previous.count()), previous.totalScore() + reward.score()));
            } else {
                individual.add(new RewardBatchEntry(reward, 1, reward.score()));
            }
        }

        PlayerRewardBatchPayload freeze(OptionalInt balance) {
            var entries = new ArrayList<RewardBatchEntry>(merged.size() + individual.size());
            entries.addAll(merged.values());
            entries.addAll(individual);
            return new PlayerRewardBatchPayload(balance, entries);
        }
    }
}
