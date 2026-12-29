package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LightingSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;


@RequiredArgsConstructor
@Accessors(chain=true)
@Data
public class RegularInputPayload implements CustomPacketPayload {
    /** 主副武器同时中止，区别于正常松开后允许打完本轮。 */
    public static final int ABORT_WEAPONS = -1;
    Integer executingPlayerId = null;
    final int key;
    final int tick_count;

    public static final Type<RegularInputPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "regular_input_payload"));
    public static final StreamCodec<FriendlyByteBuf, RegularInputPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull RegularInputPayload decode(FriendlyByteBuf buffer) {
            return new RegularInputPayload(buffer.readInt(), buffer.readInt())
                    .setExecutingPlayerId(buffer.readBoolean() ? null : buffer.readInt());
        }

        @Override
        public void encode(FriendlyByteBuf buffer, @NotNull RegularInputPayload value) {
            buffer.writeInt(value.getKey());
            buffer.writeInt(value.getTick_count());
            boolean playerIdIsNull = value.getExecutingPlayerId() == null;
            buffer.writeBoolean(playerIdIsNull);
            if (!playerIdIsNull) buffer.writeInt(value.getExecutingPlayerId());
        }
    };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    //将其他玩家的输入同步至本机，以在客户端模拟其他玩家的操作
    public static void clientHandler(final RegularInputPayload payload, final IPayloadContext context) {
        handle(payload, context);
    }

    /**
     * 服务端主线程：执行输入；被拒的输入不转发给其他客户端。
     * @param payload 控制输入
     * @param context 网络上下文
     */
    public static void serverHandler(final RegularInputPayload payload, final IPayloadContext context) {
        if (payload.getExecutingPlayerId() != null || !handle(payload, context)) return;
        //将玩家输入转发给其他玩家，以在其他玩家客户端模拟自己的操作 TODO: 这可行吗？
        Player player = context.player();
        PacketDistributor.sendToPlayersInDimension((ServerLevel) player.level(), payload.setExecutingPlayerId(player.getId()));
    }

    /**
     * 双端主线程：找到触发者并执行控制输入。
     * @param payload 控制输入
     * @param context 网络上下文
     * @return 是否接受输入；触发者不存在或其载具不能交互时返回 false
     */
    public static boolean handle(final RegularInputPayload payload, final IPayloadContext context) {
        //todo 重复的代码 后期建议在需要这种按角色分界的情形直接继承特定FL功能即可（或者其他更好的封装设计）
        Level level = context.player().level();
        String envStr = level.isClientSide() ? "客户端" : "服务端";
        final Player executingPlayer;
        if (payload.getExecutingPlayerId() == null) {
            //为空，说明是服务端在调用接收
            executingPlayer = context.player();
        } else if (level.getEntity(payload.getExecutingPlayerId()) instanceof Player ep) {
            executingPlayer = ep;
        } else {
            executingPlayer = null;
        }
        if (executingPlayer == null) {
            MachineMax.LOGGER.warn("实体id 为 {} 的触发者在该{}未被发现, handle发送终止", payload.getExecutingPlayerId(), envStr);
            return false;
        }


        var controlling = ((IEntityMixin) executingPlayer).machine_Max$getControllingSubsystem();
        if (!level.isClientSide() && controlling != null && controlling.getSubPart() != null
                && !ObjectManager.canInteractWithObject(controlling.getSubPart())) return false;

        switch (KeyInputMapping.fromValue(payload.getKey())) {
            /*
             *  通用功能
             */
            case FREE_CAM://自由相机模式

                break;
            case INTERACT:

                break;
            case LEAVE_VEHICLE://与载具等交互
                if ((executingPlayer.getVehicle() != null || ((IEntityMixin) executingPlayer).machine_Max$getControllingSubsystem() != null) && payload.getTick_count() >= 10) {
                    //处于骑乘状态，且长按互动键1秒，则尝试脱离载具
                    if (((IEntityMixin) executingPlayer).machine_Max$getControllingSubsystem() instanceof SeatSubsystem seatSubSystem) {
                        if (level.isClientSide()) seatSubSystem.clientPredictLeave(executingPlayer);
                        else seatSubSystem.removePassenger();
                    } else executingPlayer.stopRiding();//一般载具实体的处理方式
                }
                break;
            case TOGGLE_LIGHT://灯光开关
                if (!level.isClientSide()) {
                    handleToggleLight(executingPlayer, payload.getTick_count() == 1);
                }
                break;
            /*
             * 地面载具
             */
            case CLUTCH, UP_SHIFT, DOWN_SHIFT, HAND_BRAKE, TOGGLE_HAND_BRAKE, TOGGLE_ENGINE:
                handleRegularInputForSeatSubsystem(executingPlayer, KeyInputMapping.fromValue(payload.getKey()), payload.getTick_count());
                break;
            /*
             *  武器控制 — 扳机按下/松开交给座位的扳机状态，由它按控制组三张表补发复合信号；
             *  弹种切换走控制器的专用线 ammo_switch。两者都不改写控制频道的槽位，
             *  因此按住扳机时切弹种不会把这一路信号顶掉。
             */
            case MAIN_FIRE, NEXT_AMMO_TYPE, PREV_AMMO_TYPE,
                    SELECT_AMMO_TYPE_1, SELECT_AMMO_TYPE_2, SELECT_AMMO_TYPE_3, SELECT_AMMO_TYPE_4:
                handleWeaponInputForSeatSubsystem(executingPlayer, KeyInputMapping.fromValue(payload.getKey()), payload.getTick_count(), true);
                break;
            case SECONDARY_FIRE:
                handleWeaponInputForSeatSubsystem(executingPlayer, KeyInputMapping.fromValue(payload.getKey()), payload.getTick_count(), false);
                break;
        }
        return true;
    }

    private static void handleRegularInputForSeatSubsystem(Player player, KeyInputMapping key, int tickCount) {
        AbstractControllableSubsystem subsystem = ((IEntityMixin) player).machine_Max$getControllingSubsystem();
        if (AbstractControllableSubsystem.isControlledBy(subsystem, player)) {
            subsystem.setRegularInputSignal(key, tickCount);
        }
    }

    /** 将武器控制按键路由到控制组的主武器或副武器目标频道 */
    private static void handleWeaponInputForSeatSubsystem(Player player, KeyInputMapping key, int tickCount, boolean isMain) {
        AbstractControllableSubsystem subsystem = ((IEntityMixin) player).machine_Max$getControllingSubsystem();
        if (AbstractControllableSubsystem.isControlledBy(subsystem, player)) {
            if ((key == KeyInputMapping.MAIN_FIRE || key == KeyInputMapping.SECONDARY_FIRE)
                    && tickCount == ABORT_WEAPONS) {
                subsystem.abortWeaponInput();
            } else if (isMain) {
                subsystem.setMainWeaponInputSignal(key, tickCount);
            } else {
                subsystem.setSecondaryWeaponInputSignal(key, tickCount);
            }
        }
    }

    private static void handleToggleLight(Player player, boolean on) {
        AbstractControllableSubsystem subsystem = ((IEntityMixin) player).machine_Max$getControllingSubsystem();
        if (AbstractControllableSubsystem.isControlledBy(subsystem, player)) {
            ISubsystemHost host = subsystem.getOwner();
            SubsystemController controller = host.getSubsystemController();
            for (AbstractSubsystem sub : controller.getAllSubsystems()) {
                if (sub instanceof LightingSubsystem light) {
                    light.setActive(on);
                }
            }
        }
    }

}
