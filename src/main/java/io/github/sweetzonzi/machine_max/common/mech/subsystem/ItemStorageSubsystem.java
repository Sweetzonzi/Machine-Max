package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.ItemStorageSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.menu.ItemStorageSubsystemMenu;
import lombok.Getter;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;

@Getter
public class ItemStorageSubsystem extends BasicSubsystem implements MenuProvider {
    public final ItemStorageSubsystemAttr attr;
    public final SimpleContainer container;

    public ItemStorageSubsystem(ISubsystemHost owner, String name, ItemStorageSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        container = new SimpleContainer(ItemStorageSubsystemMenu.checkedCapacity(attr.staticAttribute.rows, attr.staticAttribute.columns)) {
            /** 主线程：已经打开的库存也不能在装配体停用后继续读写。 */
            @Override
            public boolean stillValid(Player player) {
                return getLevel().isClientSide() || ObjectManager.canInteractWithObject(getSubPart());
            }
        };
    }

    @Override
    public void onDestroyed() {
        super.onDestroyed();
        //被摧毁时爆出物品
        popItems();
    }

    @Override
    public void onDetach() {
        super.onDetach();
        //拆卸时爆出物品
        popItems();
    }

    /**
     * 储物箱只要还在工作就能被打开：{@link #onInteract(LivingEntity)} 的判据也是
     * {@link #isActive()}（另加服务端玩家这一条，那是"谁在点"而不是"能不能点"）。
     */
    @Override
    public boolean isInteractable() {
        return isActive();
    }

    /**
     * 通过现有交互打开此实例，只下发布局和只读定位信息。
     * @param entity 触发交互的实体
     * @return 菜单成功打开时消费交互，否则保留基类结果
     */
    @Override
    public SignalResult onInteract(LivingEntity entity) {
        SignalResult result = super.onInteract(entity);
        if (entity instanceof ServerPlayer player && isActive()) {
            int index = getSubPart().subsystemIndex(this);
            if (index >= 0 && player.openMenu(this, buf -> {
                buf.writeVarInt(attr.staticAttribute.rows);
                buf.writeVarInt(attr.staticAttribute.columns);
                buf.writeVarInt(getSubPart().getId());
                buf.writeVarInt(index);
            }).isPresent()) return SignalResult.CONSUME;
        }
        return result;
    }

    /** 主线程服务端：先取出物品再生成掉落，不在客户端生成实体，也不会重复掉落。 */
    public void popItems() {
        if (getLevel().isClientSide()) return;
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.removeItemNoUpdate(i);
            if (!stack.isEmpty()) {
                Vec3 pos = SparkMathKt.toVec3(getOwner().getSubPart().getPosition());
                ItemEntity item = new ItemEntity(getOwner().getLevel(), pos.x, pos.y, pos.z, stack);
                getOwner().getLevel().addFreshEntity(item);
            }
        }
    }

    /** 主线程：终止清理时丢弃库存的本地副本，不生成掉落。 */
    void discardStoredItems() {
        container.clearContent();
    }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getAcceptedChannels();
    }

    /**
     * 在此填入各个信号名对应的接收者名列表，用于自动组织信号传输关系。<p>
     * Return a map of signal names to a list of receiver names here, to automatically organize signal transfer.
     *
     * @return 信号名称->接收者名称列表 Map of signal names to a list of receiver names.
     */
    @Override
    public Map<String, List<String>> getTargetNames() {
        return Map.of();
    }

    @Override
    public @NotNull Component getDisplayName() {
        return Component.translatable(name);
    }

    /**
     * 服务端为当前实例建立原版菜单。
     * @param containerId 菜单编号
     * @param playerInventory 打开者的背包
     * @param player 打开菜单的玩家
     * @return 绑定真实库存的菜单
     */
    @Override
    public AbstractContainerMenu createMenu(int containerId, @NotNull Inventory playerInventory, @NotNull Player player) {
        return new ItemStorageSubsystemMenu(containerId, playerInventory, this);
    }

    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        NonNullList<ItemStack> items = NonNullList.withSize(this.container.getContainerSize(), ItemStack.EMPTY);
        ContainerHelper.loadAllItems(data, items, getOwner().getLevel().registryAccess());
        for (int i = 0; i < items.size(); i++) {
            if (i < container.getContainerSize())
                container.setItem(i, items.get(i));
            else {
                MachineMax.LOGGER.error("ItemStorageSubsystem: loadData: item count of {} exceeds max capacity, some items will be lost.", name);
                break;
            }
        }
    }

    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        ContainerHelper.saveAllItems(data, this.container.getItems(), true, getOwner().getLevel().registryAccess());
        return data;
    }
}


