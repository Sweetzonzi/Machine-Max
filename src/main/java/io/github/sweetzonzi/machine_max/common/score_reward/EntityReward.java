package io.github.sweetzonzi.machine_max.common.score_reward;

import com.mojang.datafixers.util.Function3;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.entity.SeatedPassengerBounds;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import org.jetbrains.annotations.Nullable;

/** 生物命中与击杀共用的归属、目标和乘员回放信息。 */
public abstract sealed class EntityReward extends PlayerReward permits EntityHitReward, EntityKillReward {
    public final int entityId;
    @Nullable public final CrewSeat crew;

    /**
     * 乘员受击时的座椅地址。即使死亡事件之后座椅已空，客户端也能按声明序号定位。
     *
     * @param subPartId 宿主子零件的非负运行时编号
     * @param seatIndex 宿主上的座椅子系统声明序号，外观模式为 {@link #NO_TARGET}
     */
    public record CrewSeat(int subPartId, int seatIndex) {
        public CrewSeat {
            if (subPartId < 0 || seatIndex < NO_TARGET) throw new IllegalArgumentException("Invalid replay seat");
        }

        /** @return 是否允许展开内构和显示乘员 */
        public boolean interior() {
            return seatIndex >= 0;
        }
    }

    /**
     * 服务端结算和网络解码共用同一份目标信息。
     *
     * @param score 单次非负分数
     * @param entityId 同维度的目标编号，跨维度为 {@link #NO_TARGET}
     * @param crew 乘员回放地址，未在座或关闭回放时为空
     */
    EntityReward(int score, int entityId, @Nullable CrewSeat crew) {
        super(score);
        if (entityId < NO_TARGET || entityId == NO_TARGET && crew != null) {
            throw new IllegalArgumentException("Invalid entity reward target");
        }
        this.entityId = entityId;
        this.crew = crew;
    }

    /**
     * 服务端主线程排除自伤、载具代理以及已进入死亡流程的重复事件。
     *
     * @param target 受伤生物
     * @param source 本次伤害来源
     * @return 归属玩家，无法记功时为空
     */
    @Nullable
    static ServerPlayer attacker(LivingEntity target, DamageSource source) {
        if (!(source.getEntity() instanceof ServerPlayer player) || target == player
                || target instanceof MMVehicleEntity || target.level().isClientSide()
                || target.isRemoved() || target.getPose() == Pose.DYING) return null;
        return player;
    }

    /**
     * 服务端主线程在乘员离座前记录座位地址。直击乘员也为射手申请整车同步，
     * 外观模式仅提供宿主，关闭回放时不附带地址。
     *
     * @param target 实际受伤的生物
     * @param player 战果接收者
     * @return 同维度射手获准展示的回放目标，无有效座位或关闭回放时为空
     */
    @Nullable
    static CrewSeat capture(LivingEntity target, ServerPlayer player) {
        int mode = MMServerConfig.HIT_REPLAY.get();
        if (target.level() != player.level() || mode == 0) return null;
        var seat = SeatedPassengerBounds.resolveActiveSeat(target);
        if (seat == null) return null;
        var host = seat.getSubPart();
        VehicleRoiManager.hit(player, seat.getVehicleCore());
        return new CrewSeat(host.getId(), mode == 2 ? host.subsystemIndex(seat) : NO_TARGET);
    }

    /**
     * 按目标、宿主、座椅三级存在位编解码。外观模式不发送座位序号。
     *
     * @param factory 从单次分数、实体编号和可选座位地址构造战果
     * @param <T> 生物战果的具体类型
     * @return 供战果批次使用的双端编解码器
     */
    static <T extends EntityReward> StreamCodec<RegistryFriendlyByteBuf, T> codec(Function3<Integer, Integer, CrewSeat, T> factory) {
        return StreamCodec.of((buf, reward) -> {
            buf.writeVarInt(reward.score());
            RewardType.writeTarget(buf, reward.entityId);
            if (reward.entityId == NO_TARGET) return;
            var crew = reward.crew;
            RewardType.writeTarget(buf, crew == null ? NO_TARGET : crew.subPartId);
            if (crew != null) RewardType.writeTarget(buf, crew.seatIndex);
        }, buf -> {
            int score = buf.readVarInt(), id = RewardType.readTarget(buf);
            int host = id == NO_TARGET ? NO_TARGET : RewardType.readTarget(buf);
            return factory.apply(score, id, host == NO_TARGET ? null : new CrewSeat(host, RewardType.readTarget(buf)));
        });
    }
}
