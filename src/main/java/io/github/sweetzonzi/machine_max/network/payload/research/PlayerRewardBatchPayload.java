package io.github.sweetzonzi.machine_max.network.payload.research;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardBatchEntry;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardType;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/**
 * 一个 tick 内发给单个玩家的战果，条目按同步注册表中的类型编号解码。
 *
 * @param balance 该玩家最终的绝对研发点余额；不变时省略
 * @param entries 服务端合并后的完整明细；仅余额变更时为空
 */
public record PlayerRewardBatchPayload(OptionalInt balance, List<RewardBatchEntry> entries) implements CustomPacketPayload {
    private static final int HAS_BALANCE = 1;
    public static final Type<PlayerRewardBatchPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "player_reward_batch"));
    public static final StreamCodec<RegistryFriendlyByteBuf, PlayerRewardBatchPayload> STREAM_CODEC =
            StreamCodec.of(PlayerRewardBatchPayload::write, PlayerRewardBatchPayload::read);

    public PlayerRewardBatchPayload {
        entries = List.copyOf(entries);
        if (balance.orElse(0) < 0) {
            throw new IllegalArgumentException("Invalid reward batch");
        }
    }

    private static PlayerRewardBatchPayload read(RegistryFriendlyByteBuf buf) {
        int flags = buf.readUnsignedByte();
        if ((flags & ~HAS_BALANCE) != 0) {
            throw new DecoderException("Invalid reward batch flags");
        }
        var balance = (flags & HAS_BALANCE) != 0 ? OptionalInt.of(buf.readVarInt()) : OptionalInt.empty();
        int size = buf.readVarInt();
        // 即便是零字段的下游奖励，每条也至少需要类型和次数各一字节。
        if (size < 0 || size > buf.readableBytes() / 2) {
            throw new DecoderException("Invalid reward batch size: " + size);
        }
        var entries = new ArrayList<RewardBatchEntry>(size);
        try {
            for (int i = 0; i < size; i++) {
                RewardType<?> type = RewardType.readType(buf);
                int count = buf.readVarInt();
                if (count < 1) throw new DecoderException("Invalid reward count: " + count);
                PlayerReward reward = type.codec().decode(buf);
                entries.add(new RewardBatchEntry(reward, count, count == 1 ? reward.score() : buf.readVarLong()));
            }
            return new PlayerRewardBatchPayload(balance, entries);
        } catch (IllegalArgumentException e) {
            throw new DecoderException("Invalid reward batch", e);
        }
    }

    private static void write(RegistryFriendlyByteBuf buf, PlayerRewardBatchPayload payload) {
        buf.writeByte(payload.balance.isPresent() ? HAS_BALANCE : 0);
        payload.balance.ifPresent(buf::writeVarInt);
        buf.writeVarInt(payload.entries.size());
        for (var entry : payload.entries) {
            var type = RewardType.requireRegistered(entry.reward());
            type.writeType(buf);
            buf.writeVarInt(entry.count());
            type.encodeReward(buf, entry.reward());
            if (entry.count() > 1) buf.writeVarLong(entry.totalScore());
        }
    }

    @Override
    public Type<PlayerRewardBatchPayload> type() {
        return TYPE;
    }
}
