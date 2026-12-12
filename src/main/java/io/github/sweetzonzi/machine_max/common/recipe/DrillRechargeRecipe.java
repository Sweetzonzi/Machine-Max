package io.github.sweetzonzi.machine_max.common.recipe;

import io.github.sweetzonzi.machine_max.common.registry.MMItems;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
import net.minecraft.world.level.Level;

/** 在背包或工作台中用一个初级能源组件为非满电电钻换电。 */
public final class DrillRechargeRecipe extends CustomRecipe {
    public static final SimpleCraftingRecipeSerializer<DrillRechargeRecipe> SERIALIZER =
            new SimpleCraftingRecipeSerializer<>(DrillRechargeRecipe::new);

    public DrillRechargeRecipe(CraftingBookCategory category) {
        super(category);
    }

    /** 两个非空格必须分别是未满电的电钻和能源组件，允许组件堆叠。 */
    private static ItemStack findDrill(CraftingInput input) {
        if (input.ingredientCount() != 2) return ItemStack.EMPTY;
        ItemStack drill = ItemStack.EMPTY;
        boolean power = false;
        for (int i = 0; i < input.size(); i++) {
            var stack = input.getItem(i);
            if (stack.is(MMItems.getDRILL().get()) && stack.getDamageValue() > 0) drill = stack;
            if (stack.is(MMItems.getPOWER_COMPONENT_1_ITEM().get())) power = true;
        }
        return power ? drill : ItemStack.EMPTY;
    }

    /** 拒绝满电电钻及任何多余材料。 */
    @Override
    public boolean matches(CraftingInput input, Level level) {
        return !findDrill(input).isEmpty();
    }

    /** 只重置副本的损耗，保留名称、附魔及其他数据组件。 */
    @Override
    public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) {
        var drill = findDrill(input);
        if (drill.isEmpty()) return ItemStack.EMPTY;
        var result = drill.copyWithCount(1);
        result.setDamageValue(0);
        return result;
    }

    /** 支持裁剪后仅剩一行或一列的合成区域。 */
    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return width * height >= 2;
    }

    /** 使用原版特殊合成配方的序列化器。 */
    @Override
    public SimpleCraftingRecipeSerializer<DrillRechargeRecipe> getSerializer() {
        return SERIALIZER;
    }
}
