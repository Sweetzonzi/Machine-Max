package io.github.sweetzonzi.machine_max.client.input;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.network.payload.ControlGroupSetEditPayload;
import io.github.sweetzonzi.machine_max.network.payload.RegularInputPayload;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * {@code Tab} 键的短按/长按分流状态机与武器快切叠层打开期间的输入兜底拦截。
 *
 * <p>仿照 {@link SeatSwitchClient#tickChord()} 通过 {@code isDown()} 轮询实现自愈（窗口失焦由原版
 * {@code releaseAll} 自动复位）：
 * <ul>
 *   <li>短按（小于 {@link #HOLD_THRESHOLD_NS} 即松开）：顺次轮换当前座位的第一层子控制组；</li>
 *   <li>长按（持续达到 {@link #HOLD_THRESHOLD_NS}）：打开无边框 AUI 武器快切叠层，松开时提交第二层变更。</li>
 * </ul>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class WeaponSelectorClient {
    /** 长按判定阈值：180 ms。 */
    private static final long HOLD_THRESHOLD_NS = 180_000_000L;

    private static boolean armed;
    private static boolean openedOverlay;
    private static long pressStartNs;
    /** 仅当叠层由本载具座椅状态机打开时为真，避免在未乘车时干扰 ARMS-Core 等外部宿主打开的快切叠层。 */
    private static boolean ownsOverlay;

    private WeaponSelectorClient() {
    }

    /** 每个客户端 tick 在武器输入采集之前调用，推进短按/长按状态机。 */
    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        AbstractControllableSubsystem controllable = activeControllable(mc);
        boolean eligible = controllable != null
                && mc.screen == null
                && mc.getOverlay() == null
                && mc.isWindowActive();

        if (!eligible) {
            if (ownsOverlay && WeaponSelectorOverlay.isOpen()) {
                WeaponSelectorOverlay.close(false);
            }
            ownsOverlay = false;
            armed = false;
            openedOverlay = false;
            return;
        }

        if (WeaponSelectorOverlay.isOpen() && WeaponSelectorOverlay.activeSource() != controllable) {
            WeaponSelectorOverlay.close(false);
            ownsOverlay = false;
            openedOverlay = false;
        }

        if (KeyBinding.generalCycleControlGroupKey.isDown()) {
            long now = System.nanoTime();
            if (!armed) {
                armed = true;
                openedOverlay = false;
                pressStartNs = now;
            } else if (!openedOverlay && now - pressStartNs >= HOLD_THRESHOLD_NS) {
                if (controllable.hasAnyCandidateWeapon()) {
                    releaseHeldTriggers();
                }
                openedOverlay = WeaponSelectorOverlay.open(controllable);
                ownsOverlay = openedOverlay;
            }
            if (ownsOverlay && WeaponSelectorOverlay.isOpen()) {
                WeaponSelectorOverlay.tickOpen();
            }
            return;
        }

        if (!armed) {
            if (ownsOverlay && WeaponSelectorOverlay.isOpen()) {
                WeaponSelectorOverlay.close(true);
            }
            ownsOverlay = false;
            return;
        }

        boolean wasOverlayOpen = openedOverlay;
        armed = false;
        openedOverlay = false;
        ownsOverlay = false;
        if (wasOverlayOpen) {
            WeaponSelectorOverlay.close(true);
        } else {
            cycleControlGroup(controllable);
        }
    }

    /**
     * 叠层打开期间在 AUI（NORMAL 优先级）之后拦截未命中左右交互区（点到中心空白）的裸鼠标点击，
     * 防止点击透传给原版攻击/交互。
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onMouseButtonFallback(InputEvent.MouseButton.Pre event) {
        if (WeaponSelectorOverlay.isOpen() && Minecraft.getInstance().screen == null) {
            if (event.getAction() == GLFW.GLFW_PRESS) WeaponSelectorOverlay.collapseRates();
            event.setCanceled(true);
        }
    }

    /**
     * 叠层打开期间在 AUI（NORMAL 优先级）之后拦截未被右侧 3D 缩放消费的滚轮事件，
     * 防止滚轮穿透切换原版快捷栏或触发镜头变焦。
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onMouseScrollFallback(InputEvent.MouseScrollingEvent event) {
        if (WeaponSelectorOverlay.isOpen() && Minecraft.getInstance().screen == null) {
            event.setCanceled(true);
        }
    }

    /** 打开快切叠层瞬间主动向服务端补发一次主/副扳机松手包，避免带扳机入场导致卡死连射。 */
    private static void releaseHeldTriggers() {
        PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.MAIN_FIRE.getValue(), 1));
        PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.SECONDARY_FIRE.getValue(), 1));
    }

    private static void cycleControlGroup(AbstractControllableSubsystem sub) {
        Minecraft mc = Minecraft.getInstance();
        ControlGroupSet current = sub.getControlGroupSet();
        if (current == null || current == ControlGroupSet.EMPTY || current.groups.isEmpty()) return;

        int currentIdx = current.getActiveIndex();
        int nextIdx = currentIdx >= current.groups.size() - 1 ? -1 : currentIdx + 1;
        ControlGroupSet modified = new ControlGroupSet(
                current.baseGroup,
                current.groups,
                current.getGuiActions(),
                nextIdx
        );
        sub.setControlGroupSet(modified);
        PacketDistributor.sendToServer(new ControlGroupSetEditPayload(
                sub.getSubPart().getId(),
                sub.getSubPart().subsystemIndex(sub),
                modified
        ));
        if (mc.player != null) {
            String activeGroupName = nextIdx >= 0
                    ? current.groups.get(nextIdx).name
                    : current.baseGroup.name;
            mc.player.displayClientMessage(
                    Component.translatable(MMLanguageRegistry.MESSAGE_CONTROL_GROUP_SWITCHED.tag,
                            Component.translatable(activeGroupName)),
                    true
            );
        }
    }

    @Nullable
    private static AbstractControllableSubsystem activeControllable(Minecraft mc) {
        if (mc.player == null) return null;
        return ((IEntityMixin) mc.player).machine_Max$getControllingSubsystem() instanceof AbstractControllableSubsystem sub
                && sub.isActive() && !sub.isDestroyed() ? sub : null;
    }
}
