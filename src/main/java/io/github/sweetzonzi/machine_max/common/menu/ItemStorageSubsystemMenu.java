package io.github.sweetzonzi.machine_max.common.menu;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ItemStorageSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.registry.MMMenus;
import lombok.Getter;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 槽位顺序固定为储物、主背包、快捷栏；滚动只影响客户端显示。 */
public class ItemStorageSubsystemMenu extends AbstractContainerMenu {
    private final Player opener;
    @Getter private final Container container;
    @Getter private final int containerRows;
    @Getter private final int containerColumns;
    private final int subPartId;
    private final int subsystemIndex;
    @Nullable private final ItemStorageSubsystem storage;

    /**
     * 按打开数据构造客户端镜像，物品由原版菜单同步。
     * @param id 菜单编号
     * @param inventory 本地玩家背包
     * @param data 依次为行、列、宿主编号和安装序号
     */
    public ItemStorageSubsystemMenu(int id, Inventory inventory, RegistryFriendlyByteBuf data) {
        this(id, inventory, data.readVarInt(), data.readVarInt(), data.readVarInt(), data.readVarInt(), null);
    }

    /**
     * 服务端绑定被打开的储物实例，不复制库存。
     * @param id 菜单编号
     * @param inventory 打开者的背包
     * @param storage 被打开的储物实例
     */
    public ItemStorageSubsystemMenu(int id, Inventory inventory, ItemStorageSubsystem storage) {
        this(id, inventory, storage.attr.staticAttribute.rows, storage.attr.staticAttribute.columns,
                storage.getSubPart().getId(), storage.getSubPart().subsystemIndex(storage), storage);
    }

    /**
     * 双端按相同顺序建立槽位，显示坐标由客户端屏幕填写。
     * @param id 菜单编号
     * @param inventory 本端玩家背包
     * @param rows 储物行数
     * @param columns 储物列数
     * @param subPartId 宿主运行时编号
     * @param subsystemIndex 安装序号
     * @param storage 服务端实例，客户端传 null
     */
    private ItemStorageSubsystemMenu(int id, Inventory inventory, int rows, int columns,
                                     int subPartId, int subsystemIndex, @Nullable ItemStorageSubsystem storage) {
        super(MMMenus.ITEM_STORAGE_SUBSYSTEM_MENU.get(), id);
        int capacity = checkedCapacity(rows, columns);
        this.opener = inventory.player;
        this.storage = storage;
        this.container = storage == null ? new SimpleContainer(capacity) : storage.container;
        if (container.getContainerSize() != capacity) throw new IllegalArgumentException("储物容量与行列数不一致");
        this.containerRows = rows;
        this.containerColumns = columns;
        this.subPartId = subPartId;
        this.subsystemIndex = subsystemIndex;
        container.startOpen(opener);
        for (int i = 0; i < capacity; i++) addSlot(new Slot(container, i, 0, 0));
        for (int i = 9; i < 36; i++) addSlot(new Slot(inventory, i, 0, 0));
        for (int i = 0; i < 9; i++) addSlot(new Slot(inventory, i, 0, 0));
    }

    /**
     * 检查全部槽位可由原版点击包的有符号 short 槽号表示。
     * @param rows 正的储物行数
     * @param columns 正的储物列数
     * @return 不含玩家背包的储物槽数
     */
    public static int checkedCapacity(int rows, int columns) {
        long count = (long) rows * columns;
        if (rows <= 0 || columns <= 0 || count + 35 > Short.MAX_VALUE) {
            throw new IllegalArgumentException("储物行列超出容器协议范围：" + rows + " × " + columns);
        }
        return (int) count;
    }

    /**
     * 在客户端主线程解析预览对象，未跟踪宿主时可稍后重试。
     * @return 当前安装位置上的储物实例，未同步时为 null
     */
    @Nullable
    public ItemStorageSubsystem clientTarget() {
        return ObjectManager.getDestroyableObject(opener.level(), subPartId) instanceof SubPart part
                && part.subsystemAt(subsystemIndex) instanceof ItemStorageSubsystem target && !target.isDestroyed()
                ? target : null;
    }

    /**
     * 确认仍持有同一安装项，拆下、销毁或换维度后关闭。
     * @param player 正在使用菜单的玩家
     * @return 玩家能否继续操作库存
     */
    @Override
    public boolean stillValid(@NotNull Player player) {
        return player == opener && container.stillValid(player) && (player.level().isClientSide()
                || storage != null && player.level() == storage.getLevel() && !storage.isDestroyed()
                && storage.getSubPart().subsystemAt(subsystemIndex) == storage);
    }

    /**
     * 在玩家背包和全部真实储物槽之间快移，范围与客户端视区无关。
     * @param player 执行快移的玩家
     * @param index 源槽的菜单编号
     * @return 成功时的源堆叠副本，否则为空
     */
    @Override
    public @NotNull ItemStack quickMoveStack(@NotNull Player player, int index) {
        if (index < 0 || index >= slots.size()) return ItemStack.EMPTY;
        Slot slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack original = stack.copy();
        int capacity = container.getContainerSize();
        boolean moved = index < capacity ? moveItemStackTo(stack, capacity, slots.size(), true)
                : moveItemStackTo(stack, 0, capacity, false);
        if (!moved) return ItemStack.EMPTY;
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        return original;
    }

    /**
     * 按原版结算光标物品，再通知库存关闭。
     * @param player 关闭菜单的玩家
     */
    @Override
    public void removed(@NotNull Player player) {
        super.removed(player);
        container.stopOpen(player);
    }
}
