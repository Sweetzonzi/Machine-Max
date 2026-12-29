package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.ItemDisplaySubsystemAttr;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/** 无菜单的单槽物品展示。服务端只用同步字段持有展示的整叠物品，客户端读取展示位快照。 */
public final class ItemDisplaySubsystem extends BasicSubsystem {
    private static final String TAG_ITEM = "Item";
    private static final EntityDataAccessor<ItemStack> ITEM =
            SynchedEntityData.defineId(ItemDisplaySubsystem.class, EntityDataSerializers.ITEM_STACK);

    public final ItemDisplaySubsystemAttr attr;

    /**
     * 主线程按安装项创建空展示位，存档内容由 {@link #loadData} 恢复。
     *
     * @param owner 宿主子零件
     * @param name 子系统实例名
     * @param attr 模型挂点和型号配置
     */
    public ItemDisplaySubsystem(ISubsystemHost owner, String name, ItemDisplaySubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
    }

    /**
     * 主线程登记唯一的展示物品槽。全量同步和变化包使用同一份物品数据。
     *
     * @param builder 本实例的同步字段构造器
     */
    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(ITEM, ItemStack.EMPTY);
    }

    /**
     * 主线程和渲染线程只读。整叠替换才能使同步字段标脏，调用方禁止原地修改。
     *
     * @return 当前展示的物品，空槽为 {@link ItemStack#EMPTY}
     */
    public ItemStack getDisplayedItem() {
        return synchedData.get(ITEM);
    }

    /**
     * 主线程构建交互连线时查询型号接受的频道。
     *
     * @return 只读的交互频道列表
     */
    @Override
    public List<String> getAcceptedChannels() {
        return attr.getStaticAttribute().interactInputs;
    }

    /**
     * 两端主线程据此选择交互目标，实际取放由服务端复核玩家和距离。
     *
     * @return 展示位处于工作状态时为真
     */
    @Override
    public boolean isInteractable() {
        return isActive();
    }

    /**
     * 两端主线程或客户端渲染线程检查当前空展示位是否满足放置交互的全部前提。
     * 与 {@link #onInteract} 共用同一套可用性、挂载与距离判据，不修改任何状态。
     *
     * @param player 当前瞄准交互区的本地玩家
     * @return 展示位为空且玩家此刻交互能够放入主手物品时为真
     */
    public boolean canPreviewPlacement(Player player) {
        return getDisplayedItem().isEmpty()
                && isInteractable()
                && isAttached()
                && player.isAlive()
                && !player.isSpectator()
                && player.level() == getLevel()
                && SeatSubsystem.canUseItems(player)
                && ObjectManager.canInteractWithObject(getSubPart())
                && isWithinReach(player);
    }

    /**
     * 服务端主线程处理通用交互键。玩家主手和单槽整叠互换，副手与背包其他槽保持原状。
     * 客户端收到的交互回放只消费事件，手持和展示位由各自的权威同步更新。
     *
     * @param entity 交互区选中的操作者
     * @return 非玩家或双方皆空时放行，资格失效时拒绝，交换成功时消费本次交互
     */
    @Override
    public SignalResult onInteract(LivingEntity entity) {
        if (!(entity instanceof Player player)) return SignalResult.PASS;
        if (!isInteractable() || !player.isAlive() || player.isSpectator() || player.level() != getLevel()
                || !SeatSubsystem.canUseItems(player)) return SignalResult.FAIL;
        if (getLevel().isClientSide()) return SignalResult.CONSUME;
        if (!isAttached() || !ObjectManager.canInteractWithObject(getSubPart()) || !isWithinReach(player)) {
            return SignalResult.FAIL;
        }

        if (player.isUsingItem() && player.getUsedItemHand() == InteractionHand.MAIN_HAND) player.stopUsingItem();
        ItemStack held = player.getMainHandItem();
        ItemStack displayed = getDisplayedItem();
        if (held.isEmpty() && displayed.isEmpty()) return SignalResult.PASS;
        synchedData.set(ITEM, held.copy());
        player.setItemInHand(InteractionHand.MAIN_HAND, displayed);
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        return SignalResult.CONSUME;
    }

    /** 检查玩家眼位到宿主物理包围盒的距离是否不超过交互距离上限。 */
    private boolean isWithinReach(Player player) {
        var bounds = getSubPart().getPhysicsBoundingBox();
        double reach = player.entityInteractionRange();
        return bounds != null && bounds.distanceToSqr(player.getEyePosition()) <= reach * reach;
    }

    /**
     * 主线程响应耐久耗尽。服务端将展示位上的物品交给世界，修复后从空展示位开始。
     */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        dropDisplayedItem();
    }

    /**
     * 主线程结束挂接。服务端只掉落尚未随整车快照收纳的物品。
     */
    @Override
    public void onDetach() {
        super.onDetach();
        dropDisplayedItem();
    }

    /** 主线程，整车收纳已将展示物品写入快照，清空现场副本以免拆离时重复掉落。 */
    void discardDisplayedItem() {
        synchedData.set(ITEM, ItemStack.EMPTY);
    }

    /** 服务端主线程先清空展示位再生成掉落实体，保证摧毁与拆离连续发生时只掉落一次。 */
    private void dropDisplayedItem() {
        if (getLevel().isClientSide()) return;
        ItemStack displayed = getDisplayedItem();
        if (displayed.isEmpty()) return;
        discardDisplayedItem();
        var pos = SparkMathKt.toVec3(getSubPart().getPosition());
        getLevel().addFreshEntity(new ItemEntity(getLevel(), pos.x, pos.y, pos.z, displayed));
    }

    /**
     * 主线程恢复完整物品组件，空标签对应空槽。
     *
     * @param data 子系统存档
     */
    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        synchedData.set(ITEM, ItemStack.parseOptional(getLevel().registryAccess(), data.getCompound(TAG_ITEM)));
    }

    /**
     * 主线程保存整叠物品及其组件，空槽写入空标签。
     *
     * @param data 子系统存档
     * @return 填入当前状态的存档
     */
    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        data.put(TAG_ITEM, getDisplayedItem().saveOptional(getLevel().registryAccess()));
        return data;
    }
}
