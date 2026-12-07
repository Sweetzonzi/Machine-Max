package io.github.sweetzonzi.machine_max.common.score_reward;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.sounds.SoundEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/** 一次已结算的部件命中，穿甲结果与实际扣除的耐久量分别决定档位和分数。 */
public final class HitReward extends PlayerReward {
    public enum Outcome {
        HIT(0), RICOCHET(1), BLOCKED(2), PENETRATED(3), TRACK_ABSORBED(4);

        private final int wireId;

        Outcome(int wireId) {
            this.wireId = wireId;
        }

        private static Outcome decode(int id) {
            for (Outcome outcome : values()) {
                if (outcome.wireId == id) return outcome;
            }
            throw new DecoderException("Unknown hit outcome: " + id);
        }
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, HitReward> STREAM_CODEC = StreamCodec.of(
            (buf, reward) -> {
                buf.writeVarInt(reward.score());
                buf.writeByte(reward.outcome.wireId);
                RewardType.writeTarget(buf, reward.subPartId);
            },
            buf -> new HitReward(buf.readVarInt(), Outcome.decode(buf.readUnsignedByte()), RewardType.readTarget(buf)));

    public final Outcome outcome;
    public final int subPartId;

    /**
     * @param score 本次命中分数，允许零分
     * @param outcome 服务端确认的命中档位
     * @param subPartId 收件人所在世界中的子零件 ID，或 {@link #NO_TARGET}
     */
    public HitReward(int score, Outcome outcome, int subPartId) {
        super(score);
        this.outcome = Objects.requireNonNull(outcome);
        this.subPartId = subPartId;
    }

    /**
     * 命中类战果播 {@link RewardSounds#HIT}。
     *
     * @return 命中类战果的提示音事件
     */
    @Override
    @Nullable
    public SoundEvent getSoundEvent() {
        return RewardSounds.HIT;
    }
}
