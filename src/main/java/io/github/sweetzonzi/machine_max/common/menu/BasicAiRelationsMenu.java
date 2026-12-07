package io.github.sweetzonzi.machine_max.common.menu;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem.Settings;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.registry.MMMenus;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** 无槽位的现场配置会话。目标由服务端固定，客户端提交不携带目标地址。 */
public final class BasicAiRelationsMenu extends AbstractContainerMenu {
    private final Player opener;
    private final UUID session;
    private final int partId;
    private final int subsystemIndex;
    private final Settings initialOverride;
    @Nullable private final BasicAiSubsystem ai;
    @Nullable private Result pendingResult;

    public enum Result { APPLIED, ACTIVATION_CHANGED, INVALID_RULES, INVALID_ENGAGEMENT, CLOSED, INVALID_TARGETING }

    /** 客户端从服务端打开数据建立无槽位镜像。 */
    public BasicAiRelationsMenu(int id, Inventory inventory, RegistryFriendlyByteBuf data) {
        this(id, inventory.player, data.readUUID(), data.readVarInt(), data.readVarInt(),
                Settings.STREAM_CODEC.decode(data), null);
    }

    private BasicAiRelationsMenu(int id, Player opener, UUID session, int partId, int subsystemIndex,
                                 Settings initialOverride, @Nullable BasicAiSubsystem ai) {
        super(MMMenus.BASIC_AI_RELATIONS_MENU.get(), id);
        this.opener = opener;
        this.session = session;
        this.partId = partId;
        this.subsystemIndex = subsystemIndex;
        this.initialOverride = initialOverride;
        this.ai = ai;
    }

    /** 服务端主线程确认当前瞄准的准确交互区连到这台 AI，再打开菜单。 */
    public static boolean open(ServerPlayer player, BasicAiSubsystem ai) {
        if (!available(player, ai)) return false;
        var sight = MMAttachments.getENTITY_EYESIGHT();
        if (!player.hasData(sight)) return false;
        var port = player.getData(sight).getAccurateInteractBox();
        if (port == null || !port.getInteractTargets().contains(ai)) return false;
        int index = ai.getSubPart().subsystemIndex(ai);
        if (index < 0) return false;
        int partId = ai.getSubPart().getId();
        UUID session = UUID.randomUUID();
        Settings snapshot = ai.getSettings();
        return player.openMenu(new SimpleMenuProvider(
                (id, inventory, opener) -> new BasicAiRelationsMenu(id, opener, session, partId, index, snapshot, ai),
                MMLanguageRegistry.GUI_AI_RELATIONS_TITLE.translated()), data -> {
            data.writeUUID(session);
            data.writeVarInt(partId);
            data.writeVarInt(index);
            Settings.STREAM_CODEC.encode(data, snapshot);
        }).isPresent();
    }

    private static boolean available(Player player, BasicAiSubsystem ai) {
        return player.isAlive() && !player.isSpectator() && player.level() == ai.getLevel()
                && ObjectManager.canInteractWithObject(ai.getSubPart()) && ai.isInteractable();
    }

    @Override
    public boolean stillValid(Player player) {
        return player == opener && (player.level().isClientSide()
                || ai != null && available(player, ai)
                && ai.getSubPart().subsystemAt(subsystemIndex) == ai);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    public UUID session() { return session; }

    public Settings initialOverride() { return initialOverride; }

    /** 客户端主线程定位已跟踪的安装项；未到达时由界面等待。 */
    @Nullable
    public BasicAiSubsystem clientTarget() {
        return ObjectManager.getDestroyableObject(opener.level(), partId) instanceof SubPart part
                && part.subsystemAt(subsystemIndex) instanceof BasicAiSubsystem target ? target : null;
    }

    /** 服务端主线程复核会话和完整草稿，通过后一次提交。 */
    public Result submit(ServerPlayer player, Settings settings) {
        if (ai == null || player.containerMenu != this || !stillValid(player)) return Result.CLOSED;
        if (!settings.rules().fitsEditLimits()) return Result.INVALID_RULES;
        if (!settings.fitsEngagement(ai.getScanRange())) return Result.INVALID_ENGAGEMENT;
        if (!settings.fitsTargeting()) return Result.INVALID_TARGETING;
        ai.applySettings(settings);
        return Result.APPLIED;
    }

    /** 服务端主线程只改变启用请求，不读取或提交配置草稿。 */
    public Result setActivation(ServerPlayer player, boolean enabled) {
        if (ai == null || player.containerMenu != this || !stillValid(player)) return Result.CLOSED;
        ai.setActive(enabled);
        return Result.ACTIVATION_CHANGED;
    }

    /** 客户端回执只写入仍匹配的会话，由界面在 tick 消费。 */
    public void receiveResult(Result result) { pendingResult = result; }

    @Nullable
    public Result takeResult() {
        Result result = pendingResult;
        pendingResult = null;
        return result;
    }
}
