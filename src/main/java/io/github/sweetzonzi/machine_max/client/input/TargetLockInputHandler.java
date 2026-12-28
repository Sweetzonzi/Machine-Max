package io.github.sweetzonzi.machine_max.client.input;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.TargetDesignatorHud;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.client.target.TargetDesignatorHandler;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.network.payload.WeaponTrackingPayload;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/** 客户端主线程记录锁定键的物理边沿，按下与消费必须属于同一玩家、世界和宿主。 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class TargetLockInputHandler {
    private static final long LONG_PRESS_MILLIS = 500;
    private static LocalPlayer pressedPlayer;
    private static ITargetLockHost pressedHost;
    private static int pressedRevision;
    private static long pressedAt;
    private static long releasedAt;

    private TargetLockInputHandler() {
    }

    /**
     * 客户端主线程处理鼠标绑定，仅在有宿主接管时消费点击，避免同时触发原版选取方块。
     *
     * @param event 原版按键映射处理前的鼠标事件
     */
    @SubscribeEvent
    public static void onMouseButton(InputEvent.MouseButton.Pre event) {
        if ((KeyBinding.generalWeaponTrackingKey.matchesMouse(event.getButton()) && toggleTracking(event.getAction()))
                || (KeyBinding.generalTargetLockKey.matchesMouse(event.getButton()) && recordEdge(event.getAction()))) {
            event.setCanceled(true);
        }
    }

    /**
     * 客户端主线程接收键盘绑定。只以物理按下建立手势，换宿主或关闭界面时忽略系统自动重复。
     *
     * @param event 包含按键符号、扫描码与边沿类型的键盘事件
     */
    @SubscribeEvent
    public static void onKey(InputEvent.Key event) {
        if (KeyBinding.generalWeaponTrackingKey.matches(event.getKey(), event.getScanCode())) {
            toggleTracking(event.getAction());
        } else if (KeyBinding.generalTargetLockKey.matches(event.getKey(), event.getScanCode())) {
            recordEdge(event.getAction());
        }
    }

    /**
     * 客户端主线程按物理按下时的宿主立即寻址，不跨座位缓存按键或本地翻转同步值。
     *
     * @param action GLFW 输入动作，仅响应按下
     * @return 已向当前武器宿主发送请求时为真
     */
    private static boolean toggleTracking(int action) {
        Minecraft mc = Minecraft.getInstance();
        if (action != GLFW.GLFW_PRESS || mc.screen != null || mc.getOverlay() != null
                || WeaponSelectorOverlay.isOpen() || !KeyBinding.generalWeaponTrackingKey.isConflictContextAndModifierActive()
                || !(TargetDesignatorHandler.getActiveLockHost() instanceof IWeaponControlHost host)
                || !host.isWeaponControlAuthorized(mc.player)) return false;
        PacketDistributor.sendToServer(new WeaponTrackingPayload(host.getWeaponHostSubPartId(), host.getWeaponHostSubsystemIndex()));
        return true;
    }

    /**
     * 客户端主线程判断是否存在尚未消费的选敌手势，自动获取应让出操作权。
     *
     * @return 锁定键按下至短按或长按判定完成期间为真
     */
    public static boolean isSelectingTarget() {
        return pressedHost != null;
    }

    /**
     * 客户端主线程按事件时间记录手势，使两次 tick 之间完成的短按也能触发一次请求。
     *
     * @param action GLFW 按键动作
     * @return 宿主接管本次点击时为真
     */
    private static boolean recordEdge(int action) {
        Minecraft mc = Minecraft.getInstance();
        if (action == GLFW.GLFW_RELEASE) {
            if (pressedHost == null) return false;
            releasedAt = Util.getMillis();
            return mc.screen == null;
        }
        if (action != GLFW.GLFW_PRESS || mc.screen != null
                || !KeyBinding.generalTargetLockKey.isConflictContextAndModifierActive()) return false;
        ITargetLockHost host = TargetDesignatorHandler.getActiveLockHost();
        if (host == null || !host.targetLock().canUseLockKey()) return false;
        pressedHost = host;
        pressedPlayer = mc.player;
        pressedRevision = ((IEntityMixin) pressedPlayer).machine_Max$getLockHostRevision();
        pressedAt = Util.getMillis();
        releasedAt = Long.MIN_VALUE;
        return true;
    }

    /**
     * 客户端主线程在界面打开时立即作废手势，即使打开和关闭落在相邻两刻之间也不恢复。
     *
     * @param event 即将打开的界面
     */
    @SubscribeEvent
    public static void onScreenOpening(ScreenEvent.Opening event) {
        reset();
    }

    /**
     * 客户端主线程消费最近发布的预览。长按达到阈值即发一次清锁，松开时不追加切锁。
     *
     * @param event 客户端逻辑刻开始事件
     */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Pre event) {
        if (pressedHost == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || !mc.isWindowActive() || mc.player != pressedPlayer
                || pressedHost != TargetDesignatorHandler.getActiveLockHost()
                || !pressedHost.targetLock().canUseLockKey()
                || pressedRevision != ((IEntityMixin) pressedPlayer).machine_Max$getLockHostRevision()) {
            reset();
            return;
        }

        boolean released = releasedAt != Long.MIN_VALUE;
        if ((released ? releasedAt : Util.getMillis()) - pressedAt >= LONG_PRESS_MILLIS) {
            pressedHost.targetLock().requestClear();
        } else if (released) {
            var preview = pressedHost.targetLock().getNextPreview();
            if (preview != null && preview.shortfall() > 0 && preview.target().isLockable()) {
                TargetDesignatorHud.onOutOfRange(preview.target());
            } else {
                TargetDesignatorHandler.requestNextLockCandidate();
            }
        } else {
            return;
        }
        reset();
    }

    /**
     * 客户端主线程释放手势引用，后续必须收到物理按下才能建立新手势。
     */
    private static void reset() {
        pressedHost = null;
        pressedPlayer = null;
    }
}
