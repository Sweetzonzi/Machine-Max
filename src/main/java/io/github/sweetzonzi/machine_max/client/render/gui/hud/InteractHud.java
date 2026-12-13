package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import io.github.sweetzonzi.machine_max.client.assembly.VehicleAssemblyClientHelper;
import io.github.sweetzonzi.machine_max.client.input.KeyBinding;
import io.github.sweetzonzi.machine_max.common.attachment.LivingEntityEyesightAttachment;
import io.github.sweetzonzi.machine_max.common.item.prop.BaseVehicleItem;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillItem;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillSnap;
import io.github.sweetzonzi.machine_max.common.item.prop.PuttyItem;
import net.minecraft.ChatFormatting;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.registry.MMVisualEffects;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.InteractBox;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.LayeredDraw;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public class InteractHud implements LayeredDraw.Layer {
    Minecraft minecraft = Minecraft.getInstance();
    @Override
    public void render(@NotNull GuiGraphics guiGraphics, @NotNull DeltaTracker deltaTracker) {
        if (minecraft.options.hideGui || minecraft.screen != null) return;
        LocalPlayer localPlayer = minecraft.player;
        if (localPlayer == null) return;

        List<Component> hints = new ArrayList<>();
        if (localPlayer.getMainHandItem().getItem() instanceof DrillItem drill) {
            var preview = MMVisualEffects.getPART_ASSEMBLY();
            var coordinates = preview.drillCoordinates();
            if (coordinates != null) {
                var snap = drill.clientSnap();
                String format = snap.step() == DrillSnap.Step.PIXEL ? "%.4f" : "%.3f";
                hints.add(coordinateHint(coordinates, format));
                hints.add(drillHint(preview.drillStatus()));
                var mode = switch (snap.mode()) {
                    case FREE -> MMLanguageRegistry.HUD_DRILL_FREE;
                    case SURFACE -> preview.curvedFallback() ? MMLanguageRegistry.HUD_DRILL_CURVED : MMLanguageRegistry.HUD_DRILL_SURFACE;
                    case SPACE -> MMLanguageRegistry.HUD_DRILL_SPACE;
                };
                hints.add(MMLanguageRegistry.HUD_DRILL_STEP.component(
                        KeyBinding.assemblyCycleConnectorKey.getTranslatedKeyMessage(), snap.step().label)
                        .withStyle(ChatFormatting.WHITE));
                hints.add(MMLanguageRegistry.HUD_DRILL_MODE.component(
                        KeyBinding.assemblyCycleVariantKey.getTranslatedKeyMessage(), mode.translated())
                        .withStyle(ChatFormatting.WHITE));
            }
        } else if (localPlayer.getMainHandItem().getItem() instanceof PuttyItem) {
            var target = MMVisualEffects.getPART_ASSEMBLY().puttyTarget();
            if (target != null) {
                hints.add(coordinateHint(target.coordinates(), "%.4f"));
                hints.add(puttyHint(target.status()));
            }
        }
        LivingEntityEyesightAttachment eyesight = localPlayer.getData(MMAttachments.getENTITY_EYESIGHT().get());
        InteractBox interactBox = eyesight.getAccurateInteractBox();
        if (interactBox == null) interactBox = eyesight.getFastInteractBox();
        if (interactBox != null) {
            hints.add(Component.translatable(MMLanguageRegistry.MESSAGE_WATCH_INTERACT_BOX_INFO.tag,
                            KeyBinding.generalInteractKey.getTranslatedKeyMessage())
                    .append(Component.translatable(interactBox.name)));
        }

        if (SeatSubsystem.canUseItems(localPlayer) && hasVehiclePlacementItem(localPlayer)) {
            addBoundHint(hints, minecraft.options.keyUse, MMLanguageRegistry.HUD_KEY_VEHICLE_PLACE);
            addBoundHint(hints, KeyBinding.assemblyAddAttachAngleKey,
                    MMLanguageRegistry.HUD_KEY_VEHICLE_ROTATE_FORWARD);
            addBoundHint(hints, KeyBinding.assemblySubAttachAngleKey,
                    MMLanguageRegistry.HUD_KEY_VEHICLE_ROTATE_BACKWARD);
        }

        var client = VehicleAssemblyClientHelper.getInstance();
        var preview = client.getPreviewHint();
        if (preview != null && client.canUseAssemblyInput(localPlayer)) {
            hints.add(preview.status());
            addBoundHint(hints, minecraft.options.keyUse, preview.action());
            var assembly = client.getState();
            var variantKey = KeyBinding.assemblyCycleVariantKey;
            if (!variantKey.isUnbound() && assembly.getPartType().getVariants().size() > 1) {
                Component variant = Component.translatable(assembly.getVariantName());
                hints.add(MMLanguageRegistry.HUD_KEY_ASSEMBLY_CYCLE_VARIANT.component(
                        variantKey.getTranslatedKeyMessage(), variant));
            }
            var connectorKey = KeyBinding.assemblyCycleConnectorKey;
            var connector = assembly.getConnectorName();
            if (!connectorKey.isUnbound() && connector != null && assembly.getVariant().getPartOutwardConnectors().size() > 1) {
                Component connectorDisplayName = Component.translatable(connector.getSecond());
                hints.add(MMLanguageRegistry.HUD_KEY_ASSEMBLY_CYCLE_CONNECTOR.component(
                        connectorKey.getTranslatedKeyMessage(), connectorDisplayName));
            }
            addBoundHint(hints, KeyBinding.assemblyAddAttachAngleKey, MMLanguageRegistry.HUD_KEY_ASSEMBLY_ADD_ANGLE);
            addBoundHint(hints, KeyBinding.assemblySubAttachAngleKey, MMLanguageRegistry.HUD_KEY_ASSEMBLY_SUB_ANGLE);
        }

        int x = guiGraphics.guiWidth() / 2 + 3;
        int y = guiGraphics.guiHeight() / 2 + 2;
        for (Component hint : hints) {
            guiGraphics.drawString(minecraft.font, hint, x, y, 0xFFFFFFFF);
            y += minecraft.font.lineHeight + 1;
        }
    }


    /** 只在瞄准空闲连接点时说明填孔操作或不可用原因。 */
    private Component puttyHint(PuttyItem.Status status) {
        var text = switch (status) {
            case READY -> MMLanguageRegistry.HUD_PUTTY_READY.component(minecraft.options.keyUse.getTranslatedKeyMessage());
            case PRESET -> MMLanguageRegistry.HUD_PUTTY_PRESET.translated();
            case LOCKED -> MMLanguageRegistry.HUD_DRILL_LOCKED.translated();
            case COOLDOWN -> MMLanguageRegistry.HUD_PUTTY_COOLDOWN.translated();
        };
        return text.withStyle(status == PuttyItem.Status.READY ? ChatFormatting.WHITE : ChatFormatting.RED);
    }

    /** 两种工具共用子零件原点坐标行，补土保留完整的 1/16 米精度。 */
    private static Component coordinateHint(net.minecraft.world.phys.Vec3 point, String format) {
        return MMLanguageRegistry.HUD_DRILL_COORDINATES.component(
                String.format(java.util.Locale.ROOT, format, point.x),
                String.format(java.util.Locale.ROOT, format, point.y),
                String.format(java.util.Locale.ROOT, format, point.z)).withStyle(ChatFormatting.WHITE);
    }

    /** 只在主手电钻命中零件时提示，按键名称跟随玩家绑定。 */
    private Component drillHint(DrillItem.Status status) {
        var text = switch (status) {
            case READY -> MMLanguageRegistry.HUD_DRILL_READY.component(minecraft.options.keyUse.getTranslatedKeyMessage());
            case NO_SURFACE -> MMLanguageRegistry.HUD_DRILL_NO_SURFACE.translated();
            case EMPTY -> io.github.sweetzonzi.machine_max.client.render.gui.tooltip.ItemDescriptionTooltip.rechargeHint();
            case COOLDOWN -> MMLanguageRegistry.HUD_DRILL_COOLDOWN.translated();
            case FULL -> MMLanguageRegistry.HUD_DRILL_FULL.translated();
            case INVALID -> MMLanguageRegistry.HUD_DRILL_INVALID.translated();
            case LOCKED -> MMLanguageRegistry.HUD_DRILL_LOCKED.translated();
            case MATERIAL -> MMLanguageRegistry.HUD_DRILL_MATERIAL.translated();
            case TOO_CLOSE -> MMLanguageRegistry.HUD_DRILL_TOO_CLOSE.translated();
        };
        return text.withStyle(status == DrillItem.Status.READY ? ChatFormatting.WHITE : ChatFormatting.RED);
    }

    /** 检查任一只手是否持有可放置载具的物品。 */
    private static boolean hasVehiclePlacementItem(LocalPlayer player) {
        return player.getMainHandItem().getItem() instanceof BaseVehicleItem
                || player.getOffhandItem().getItem() instanceof BaseVehicleItem;
    }

    private static void addBoundHint(List<Component> hints, KeyMapping key, MMLanguageRegistry text) {
        if (!key.isUnbound()) {
            hints.add(Component.translatable(text.tag, key.getTranslatedKeyMessage()));
        }
    }
}
