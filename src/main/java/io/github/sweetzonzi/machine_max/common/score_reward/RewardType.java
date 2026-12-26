package io.github.sweetzonzi.machine_max.common.score_reward;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.registry.MMDataRegistries;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.registries.RegisterEvent;

import java.util.Objects;
import java.util.function.ToIntFunction;

/**
 * 一种战果的下行编码定义。在两端向同步注册表注册，同一具体类只能注册一次。
 *
 * @param rewardClass 要精确匹配的具体奖励类，不包含其子类
 * @param codec 单次奖励的编解码，须保留 {@link PlayerReward#score()}；次数和合计由外层处理
 * @param <T> 奖励的具体类型
 */
public record RewardType<T extends PlayerReward>(Class<T> rewardClass, StreamCodec<RegistryFriendlyByteBuf, T> codec) {
    public RewardType {
        Objects.requireNonNull(rewardClass);
        Objects.requireNonNull(codec);
    }

    /**
     * 注册内置战果及其下行编码。
     *
     * @param register 战果类型同步注册表的注册入口
     */
    public static void registerBuiltins(RegisterEvent.RegisterHelper<RewardType<?>> register) {
        register.register(id("hit"), new RewardType<>(HitReward.class, HitReward.STREAM_CODEC));
        register.register(id("repair"), new RewardType<>(RepairReward.class, RepairReward.STREAM_CODEC));
        register.register(id("experience"), new RewardType<>(ExperienceReward.class, ExperienceReward.STREAM_CODEC));
        register.register(id("entity_kill"), new RewardType<>(EntityKillReward.class, EntityKillReward.STREAM_CODEC));
        register.register(id("connector_detach"), new RewardType<>(ConnectorDetachReward.class, ConnectorDetachReward.STREAM_CODEC));
        register.register(id("subsystem_disable"), new RewardType<>(SubsystemDisableReward.class, SubsystemDisableReward.STREAM_CODEC));
        register.register(id("part_destroy"), new RewardType<>(PartDestroyReward.class, PartDestroyReward.STREAM_CODEC));
        register.register(id("vehicle_destroy"), new RewardType<>(VehicleDestroyReward.class, VehicleDestroyReward.STREAM_CODEC));
        register.register(id("track_break"), new RewardType<>(TrackBreakReward.class, TrackBreakReward.STREAM_CODEC));
        register.register(id("subsystem_hit"), new RewardType<>(SubsystemHitReward.class, SubsystemHitReward.STREAM_CODEC));
        register.register(id("track_hit"), new RewardType<>(TrackHitReward.class, TrackHitReward.STREAM_CODEC));
        register.register(id("entity_hit"), new RewardType<>(EntityHitReward.class, EntityHitReward.STREAM_CODEC));
    }

    /**
     * 找到奖励的唯一注册项；未注册或注册多次属于接入错误。
     *
     * @param reward 要查找编码定义的奖励实例
     * @return 与实例具体类匹配的类型
     */
    public static RewardType<?> requireRegistered(PlayerReward reward) {
        RewardType<?> found = null;
        for (RewardType<?> entry : MMDataRegistries.getREWARD_TYPE()) {
            if (entry.rewardClass() != reward.getClass()) continue;
            if (found != null) throw new IllegalArgumentException("Duplicate reward registration: " + reward.getClass());
            found = entry;
        }
        if (found == null) throw new IllegalArgumentException("Unregistered reward: " + reward.getClass());
        return found;
    }

    /**
     * 从同步注册表的线上编号解析类型。
     *
     * @param buf 读位置指向条目的类型编号
     * @return 已注册的奖励类型
     */
    public static RewardType<?> readType(RegistryFriendlyByteBuf buf) {
        int id = buf.readVarInt();
        RewardType<?> type = id < 0 ? null : MMDataRegistries.getREWARD_TYPE().byId(id);
        if (type == null) throw new DecoderException("Unknown reward type: " + id);
        return type;
    }

    /**
     * 写入同步注册表的类型编号。
     *
     * @param buf 目标批次缓冲区
     */
    public void writeType(RegistryFriendlyByteBuf buf) {
        int id = MMDataRegistries.getREWARD_TYPE().getId(this);
        if (id < 0) throw new IllegalArgumentException("Unmapped reward type: " + rewardClass);
        buf.writeVarInt(id);
    }

    /**
     * 编码单次奖励，不重复写入类型编号和合并信息。
     *
     * @param buf 目标批次缓冲区
     * @param reward 与此注册项匹配的奖励实例
     */
    public void encodeReward(RegistryFriendlyByteBuf buf, PlayerReward reward) {
        codec.encode(buf, rewardClass.cast(reward));
    }

    static void writeTarget(RegistryFriendlyByteBuf buf, int target) {
        buf.writeBoolean(target >= 0);
        if (target >= 0) buf.writeVarInt(target);
    }

    static int readTarget(RegistryFriendlyByteBuf buf) {
        if (!buf.readBoolean()) return PlayerReward.NO_TARGET;
        int id = buf.readVarInt();
        if (id < 0) throw new DecoderException("Invalid reward target: " + id);
        return id;
    }

    static <T extends PlayerReward> StreamCodec<RegistryFriendlyByteBuf, T> targetCodec(
            TargetRewardFactory<T> factory, ToIntFunction<T> target) {
        return StreamCodec.of((buf, reward) -> {
            buf.writeVarInt(reward.score());
            writeTarget(buf, target.applyAsInt(reward));
        }, buf -> factory.create(buf.readVarInt(), readTarget(buf)));
    }

    /**
     * 编码数字结构地址；目标缺省时不写序号。
     *
     * @param factory 从分数、子零件 ID 和声明序号构造奖励
     * @param target 提取子零件 ID
     * @param index 提取声明序号
     * @param <T> 奖励的具体类型
     * @return 两种参数均缺省或均存在的结构目标编解码器
     */
    static <T extends PlayerReward> StreamCodec<RegistryFriendlyByteBuf, T> indexedTargetCodec(
            IndexedRewardFactory<T> factory, ToIntFunction<T> target, ToIntFunction<T> index) {
        return StreamCodec.of((buf, reward) -> {
            buf.writeVarInt(reward.score());
            int id = target.applyAsInt(reward);
            writeTarget(buf, id);
            if (id >= 0) buf.writeVarInt(index.applyAsInt(reward));
        }, buf -> {
            int score = buf.readVarInt();
            int id = readTarget(buf);
            if (id < 0) return factory.create(score, PlayerReward.NO_TARGET, PlayerReward.NO_TARGET);
            int position = buf.readVarInt();
            if (position < 0) throw new DecoderException("Invalid reward declaration index: " + position);
            return factory.create(score, id, position);
        });
    }

    /**
     * 校验数字结构地址，拒绝只给其中一项或使用其他负数。
     *
     * @param target 子零件 ID
     * @param index 声明序号
     */
    static void checkIndexedTarget(int target, int index) {
        if (!(target >= 0 && index >= 0) && !(target == PlayerReward.NO_TARGET && index == PlayerReward.NO_TARGET)) {
            throw new IllegalArgumentException("Reward requires a complete structure address or no target");
        }
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, path);
    }

    @FunctionalInterface
    interface TargetRewardFactory<T> {
        T create(int score, int target);
    }

    @FunctionalInterface
    interface IndexedRewardFactory<T> {
        T create(int score, int target, int index);
    }
}
