package io.github.sweetzonzi.machine_max.client.input;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.target.TargetDesignatorHandler;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.network.payload.TargetLockClearPayload;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

/** 读取座位中的目标锁定键（鼠标或键盘绑定）：短按切换候选，按住达到阈值清除。 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class TargetLockInputHandler {
    private static final long LONG_PRESS_MILLIS = 500;
    private static boolean wasDown;
    private static boolean clearSent;
    private static boolean mouseButtonDown;
    private static long pressedAt;

    private TargetLockInputHandler() {
    }

    /** 座位中按下锁定鼠标键时消费该点击，避免同一次中键同时触发原版选取方块。 */
    @SubscribeEvent
    public static void onMouseButton(InputEvent.MouseButton.Pre event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!isSeatControlled(minecraft)) {
            mouseButtonDown = false;
            return;
        }
        var key = KeyBinding.generalTargetLockKey.getKey();
        if (key.getType() != InputConstants.Type.MOUSE || event.getButton() != key.getValue()) return;
        event.setCanceled(true);
        if (event.getAction() == GLFW.GLFW_PRESS) {
            mouseButtonDown = true;
        } else if (event.getAction() == GLFW.GLFW_RELEASE) {
            mouseButtonDown = false;
        }
    }

    /** 主线程按住超过阈值即清除，较短的按压在松开时发送锁定或切锁请求。 */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Pre event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!isSeatControlled(minecraft)) {
            wasDown = false;
            clearSent = false;
            mouseButtonDown = false;
            return;
        }

        boolean mouseBinding = KeyBinding.generalTargetLockKey.getKey().getType() == InputConstants.Type.MOUSE;
        boolean down = mouseBinding ? mouseButtonDown : KeyBinding.generalTargetLockKey.isDown();
        long now = System.currentTimeMillis();
        if (down && !wasDown) {
            pressedAt = now;
            clearSent = false;
        } else if (down && !clearSent && now - pressedAt >= LONG_PRESS_MILLIS) {
            PacketDistributor.sendToServer(TargetLockClearPayload.INSTANCE);
            clearSent = true;
        } else if (!down && wasDown && !clearSent) {
            // 松开事件可能落在两次 tick 之间：达到长按阈值时仍按清除处理，不误判为短按切锁。
            if (now - pressedAt >= LONG_PRESS_MILLIS) {
                PacketDistributor.sendToServer(TargetLockClearPayload.INSTANCE);
            } else {
                TargetDesignatorHandler.requestNextLockCandidate();
            }
        }
        wasDown = down;
    }

    /** 无界面打开、玩家存在且当前控制对象是座位时，才由本处理器消费锁定键。 */
    private static boolean isSeatControlled(Minecraft minecraft) {
        return minecraft.screen == null && minecraft.player instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem;
    }
}
