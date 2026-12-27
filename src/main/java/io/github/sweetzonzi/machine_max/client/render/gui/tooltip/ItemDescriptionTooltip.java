package io.github.sweetzonzi.machine_max.client.render.gui.tooltip;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.KeyBinding;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

import java.util.ArrayList;
import java.util.List;

import static io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry.*;
import static net.minecraft.ChatFormatting.*;

/** 客户端为工具追加可展开的原生提示，保留物品耐久、属性与模组信息。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class ItemDescriptionTooltip {
    /** 空电提示和展开说明共用本地化的换电合成式。 */
    public static net.minecraft.network.chat.MutableComponent rechargeHint() {
        return Component.literal("< 100% + ").append(ITEM_POWER_COMPONENT_1.component()).append(" → 100%");
    }

    private ItemDescriptionTooltip() {}

    /**
     * 客户端主线程为有操作说明的工具追加提示，按本次悬停时的按键和语言生成内容。
     *
     * @param event 携带目标物品和可追加提示行的物品悬停事件
     */
    @SubscribeEvent
    public static void onTooltip(ItemTooltipEvent event) {
        var id = BuiltInRegistries.ITEM.getKey(event.getItemStack().getItem());
        if (id == null || !MachineMax.MOD_ID.equals(id.getNamespace())) return;
        var summary = switch (id.getPath()) {
            case "drill" -> GUIDE_DRILL;
            case "putty" -> GUIDE_PUTTY;
            case "crowbar" -> GUIDE_CROWBAR;
            case "welding_torch" -> GUIDE_TORCH;
            case "spray_can" -> GUIDE_PAINT;
            case "empty_blueprint" -> GUIDE_BLUEPRINT;
            case "ender_gk_resin" -> GUIDE_RESIN;
            case "pda" -> GUIDE_PDA;
            default -> null;
        };
        if (summary == null) return;
        var tooltip = event.getToolTip();
        boolean expanded = Screen.hasShiftDown();
        var shift = Component.translatable("key.keyboard.left.shift").withStyle(expanded ? WHITE : GRAY);
        int index = Math.min(1, tooltip.size());
        tooltip.add(index, GUIDE_HINT.component(shift).withStyle(DARK_GRAY));
        if (!expanded) return;
        List<Component> lines = new ArrayList<>();
        lines.add(Component.empty());
        line(lines, summary.component(), GOLD);
        lines.add(Component.empty());
        switch (summary) {
            case GUIDE_DRILL -> {
                section(lines, GUIDE_USE, GUIDE_DRILL_USE);
                key(lines, KeyBinding.assemblyCycleConnectorKey, GUIDE_DRILL_STEP);
                key(lines, KeyBinding.assemblyCycleVariantKey, GUIDE_DRILL_MODE);
                line(lines, rechargeHint(), GOLD);
                line(lines, GUIDE_DRILL_LIMIT.component(), RED);
            }
            case GUIDE_PUTTY -> {
                section(lines, GUIDE_USE, GUIDE_PUTTY_USE);
                line(lines, GUIDE_PUTTY_LIMIT.component(), RED);
            }
            case GUIDE_CROWBAR -> {
                section(lines, GUIDE_USE, GUIDE_RECOVER);
                line(lines, GUIDE_RISK.component(), RED);
                section(lines, GUIDE_JOINT, GUIDE_DETACH);
                section(lines, GUIDE_WHEEL, GUIDE_TRACK);
            }
            case GUIDE_TORCH -> {
                section(lines, GUIDE_HOLD, GUIDE_ASSEMBLE);
                section(lines, GUIDE_HOLD_WHEEL, GUIDE_REPAIR_TRACK);
                section(lines, GUIDE_HOLD_SNEAK, GUIDE_SALVAGE);
            }
            case GUIDE_PAINT -> {
                section(lines, GUIDE_USE, GUIDE_EDIT_PAINT);
                line(lines, GUIDE_PAINT_LIMIT.component(), GRAY);
            }
            case GUIDE_BLUEPRINT -> {
                section(lines, GUIDE_VEHICLE_USE, GUIDE_BLUEPRINT_USE);
                line(lines, GUIDE_SAVED_DESIGN.component(), GRAY);
                line(lines, GUIDE_RESEARCH_TABLE.component(GUIDE_REUSE_DESIGN.component().withStyle(AQUA)), YELLOW);
            }
            case GUIDE_RESIN -> {
                section(lines, GUIDE_VEHICLE_USE, GUIDE_RESIN_USE);
                line(lines, GUIDE_RESIN_WARNING.component(), RED);
            }
            case GUIDE_PDA -> {
                section(lines, GUIDE_OPEN, GUIDE_MANAGE);
                section(lines, GUIDE_SNEAK, GUIDE_TOGGLE);
                section(lines, GUIDE_DESIGN, GUIDE_PLACE);
            }
        }
        tooltip.addAll(index + 1, lines);
    }

    /** 分开显示操作条件与效果。 */
    private static void section(List<Component> lines, MMLanguageRegistry condition, MMLanguageRegistry action) {
        line(lines, condition.component(), GRAY);
        line(lines, action.component(), YELLOW);
    }

    /** 每次展开读取真实绑定，包括鼠标键和未绑定状态，不修改按键自身的文本组件。 */
    private static void key(List<Component> lines, KeyMapping binding, MMLanguageRegistry action) {
        line(lines, GUIDE_KEY.component(binding.getTranslatedKeyMessage().copy().withStyle(AQUA)), GRAY);
        line(lines, action.component(), YELLOW);
    }

    /** 按当前字体宽度折行，逐段保留按键颜色，避免将格式控制码写入翻译。 */
    private static void line(List<Component> lines, Component text, ChatFormatting color) {
        var mc = Minecraft.getInstance();
        int width = Math.clamp(mc.getWindow().getGuiScaledWidth() / 2, 140, 240);
        var style = Style.EMPTY.withColor(color);
        for (var part : mc.font.getSplitter().splitLines(text, width, style)) {
            var row = Component.empty();
            part.visit((segment, value) -> {
                row.append(Component.literal(value).setStyle(segment));
                return java.util.Optional.empty();
            }, style);
            lines.add(row);
        }
    }
}
