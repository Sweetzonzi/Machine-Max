package io.github.sweetzonzi.machine_max.common.menu;

import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.item.prop.SprayCanItem;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.common.registry.MMMenus;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.network.payload.assembly.PartPaintPayload;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/**
 * 无槽位的整车涂装会话。客户端按载具标识查找预览对象。
 * 服务端绑定开屏玩家、持罐手、载具实例和拓扑版本，并在提交时复核交互资格。
 */
public final class VehiclePaintMenu extends AbstractContainerMenu {
    /** 单次修改件数上限。每件含 UUID、两个最长 128 字节的 ASCII 键和长度前缀，整包小于 64 KiB。 */
    public static final int MAX_EDITS = 224;

    /**
     * 一个部件实例的涂装变化。服务端依据该件的变体把目标键解析为贴图。
     * @param part 本次会话所绑定载具内的部件实例标识
     * @param base 玩家为该件试色时看到的已确认键，用于检测并发修改
     * @param paint 希望应用的完整涂装键
     */
    public record Edit(UUID part, String base, String paint) {}

    /** 整批提交结果，依次为已应用、基准冲突、选择无效和会话失效。 */
    public enum Result { APPLIED, CONFLICT, INVALID, CLOSED }

    private final Player owner;
    public final UUID session;
    private final UUID vehicleId;
    @Nullable private final VehicleCore vehicle;
    private final InteractionHand hand;
    private final long revision;
    @Nullable private Result reply;

    /**
     * 客户端主线程读取服务端开屏数据，部件从本地载具索引取得。
     * @param id 容器编号
     * @param inventory 开屏玩家背包
     * @param data 会话和载具标识
     */
    public VehiclePaintMenu(int id, Inventory inventory, RegistryFriendlyByteBuf data) {
        this(id, inventory.player, data.readUUID(), data.readUUID(), null, InteractionHand.MAIN_HAND);
    }

    /**
     * 主线程创建一次编辑会话，拓扑序号只在服务端比较。
     * @param id 容器编号
     * @param owner 开屏玩家
     * @param session 随机会话标识
     * @param vehicleId 载具标识
     * @param vehicle 服务端目标实例，客户端为空
     * @param hand 服务端握持喷罐的手
     */
    private VehiclePaintMenu(int id, Player owner, UUID session, UUID vehicleId,
                             @Nullable VehicleCore vehicle, InteractionHand hand) {
        super(MMMenus.VEHICLE_PAINT_MENU.get(), id);
        this.owner = owner;
        this.session = session;
        this.vehicleId = vehicleId;
        this.vehicle = vehicle;
        this.hand = hand;
        revision = vehicle == null ? 0 : vehicle.getTopology().joints().revision();
    }

    /**
     * 服务端主线程按喷罐命中目标开屏。固定贴图的命中件也能打开所在载具的编辑器。
     * @param player 使用喷罐的玩家
     * @param hand 交互手
     * @param hit 服务端本次准星命中的子零件
     * @return 已开屏或已告知全车无可选项时为真
     */
    public static boolean open(ServerPlayer player, InteractionHand hand, SubPart hit) {
        if (hit.isRemoved || !(hit.part.assembly instanceof VehicleCore car)
                || car.findPart(hit.part.uuid) != hit.part || !available(player, hand, car)) return false;
        if (car.partMap.values().stream().noneMatch(p -> p.variant.textures.size() > 1)) {
            player.displayClientMessage(MMLanguageRegistry.PAINT_FIXED.translated(), true);
            return true;
        }
        UUID session = UUID.randomUUID();
        return player.openMenu(new SimpleMenuProvider(
                (id, inventory, owner) -> new VehiclePaintMenu(id, owner, session, car.uuid, car, hand),
                MMLanguageRegistry.PAINT_TITLE.translated()), buf -> {
            buf.writeUUID(session);
            buf.writeUUID(car.uuid);
        }).isPresent();
    }

    /**
     * 服务端主线程按缓存的子件包围盒核对触及距离，允许玩家站在长车的一端操作整车。
     * @param player 开屏者
     * @param hand 交互手
     * @param car 已绑定的目标实例
     * @return 玩家能使用喷罐且能接近任意存活子件时为真
     */
    private static boolean available(Player player, InteractionHand hand, VehicleCore car) {
        if (!player.isAlive() || player.isSpectator() || player.level() != car.level || car.isRemoved
                || !(player.getItemInHand(hand).getItem() instanceof SprayCanItem)
                || !SeatSubsystem.canUseItems(player) || !ObjectManager.canInteractWithVehicle(car)) return false;
        var eye = player.getEyePosition();
        double reach = player.entityInteractionRange();
        for (var part : car.partMap.values()) {
            for (var sub : part.subParts.values()) {
                if (sub.isRemoved) continue;
                var box = sub.getPhysicsBoundingBox();
                if (box != null && box.distanceToSqr(eye) <= reach * reach) return true;
            }
        }
        return false;
    }

    /**
     * 主线程检查菜单归属。玩家移出距离或拆装导致会话失效时由服务端关闭窗口。
     * @param player 请求玩家
     * @return 会话可继续使用时为真
     */
    @Override public boolean stillValid(Player player) {
        return player == owner && (player.level().isClientSide() || vehicle != null
                && available(player, hand, vehicle) && vehicle.getTopology().joints().revision() == revision);
    }

    /**
     * 主线程忽略无槽位菜单的物品移动。
     * @param player 操作者
     * @param index 槽位编号
     * @return 空物品
     */
    @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }

    /**
     * 客户端主线程查找当前维度内的目标。
     * @return 尚未同步或已卸载时为空
     */
    @Nullable public VehicleCore target() { return ObjectManager.getVehicle(owner.level(), vehicleId); }

    /**
     * 服务端主线程先验证整批变化，再改写并通知本维度。每次提交只播放一次喷涂音效。
     * @param player 发包者
     * @param edits 去重前的非空变化集
     * @return 拒绝原因或成功。拒绝时没有任何一件被修改
     */
    public Result submit(ServerPlayer player, List<Edit> edits) {
        if (vehicle == null || player.containerMenu != this || !stillValid(player)) return Result.CLOSED;
        if (edits.isEmpty() || edits.size() > MAX_EDITS) return Result.INVALID;
        // 先核对整批。若最后一件已被他人喷涂，前面的件也不能变色或发出广播。
        var seen = new HashSet<UUID>();
        for (Edit edit : edits) {
            var part = vehicle.findPart(edit.part());
            if (part == null || part.assembly != vehicle || !seen.add(edit.part())
                    || !ObjectManager.canInteractWithObject(part.rootSubPart)
                    || part.variant.textures.size() < 2 || !part.variant.textures.containsKey(edit.paint())
                    || edit.paint().equals(edit.base())) return Result.INVALID;
            if (!part.textureName.equals(edit.base())) return Result.CONFLICT;
        }
        for (Edit edit : edits) {
            var part = vehicle.findPart(edit.part());
            part.applyTexture(edit.paint());
            PacketDistributor.sendToPlayersInDimension(player.serverLevel(),
                    new PartPaintPayload(part.rootSubPart.getId(), edit.paint()));
        }
        // 在本次主线程提交内刷新存档附件，玩家随即退出世界也能保存整批配色。
        ObjectManager.saveVehicle(vehicle);
        SoundEvent sound = SoundEvent.createFixedRangeEvent(
                ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "item.part.painted"), 32f);
        SpreadingSoundHelper.playSpreadingSound(player.level(), sound, SoundSource.PLAYERS,
                player.getPosition(1), player.getDeltaMovement().scale(20),
                0.9f + player.getRandom().nextFloat() * 0.2f, 1.0f, SimulationScale.current().soundSpeed());
        return Result.APPLIED;
    }

    /**
     * 客户端主线程暂存本会话的提交回执。
     * @param result 服务端处理结果
     */
    public void receive(Result result) { reply = result; }

    /**
     * 客户端主线程消费一次回执。
     * @return 未收到结果时为空
     */
    @Nullable public Result takeResult() {
        Result result = reply;
        reply = null;
        return result;
    }
}
