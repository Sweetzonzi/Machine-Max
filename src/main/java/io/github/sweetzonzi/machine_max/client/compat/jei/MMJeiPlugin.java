package io.github.sweetzonzi.machine_max.client.compat.jei;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.compat.jei.category.BlueprintResearchRecipeCategory;
import io.github.sweetzonzi.machine_max.client.compat.jei.category.FabricatingRecipeCategory;
import io.github.sweetzonzi.machine_max.common.item.prop.FittingItem;
import io.github.sweetzonzi.machine_max.common.recipe.BlueprintResearchRecipe;
import io.github.sweetzonzi.machine_max.common.recipe.DrillRechargeRecipe;
import io.github.sweetzonzi.machine_max.common.recipe.FabricatingRecipe;
import io.github.sweetzonzi.machine_max.common.registry.MMBlocks;
import io.github.sweetzonzi.machine_max.common.registry.MMDataComponents;
import io.github.sweetzonzi.machine_max.common.registry.MMItems;
import io.github.sweetzonzi.machine_max.common.registry.MMResources;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.AssemblyData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.BlueprintData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.ingredient.ICraftingGridHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.category.extensions.vanilla.crafting.ICraftingCategoryExtension;
import mezz.jei.api.registration.IVanillaCategoryExtensionRegistration;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.ISubtypeRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

@JeiPlugin
public class MMJeiPlugin implements IModPlugin {
    // JEI 插件唯一 ID，仅在安装 JEI 时由 JEI 侧扫描并加载。
    private static final ResourceLocation PLUGIN_UID =
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "jei_plugin");

    @Override
    public @NotNull ResourceLocation getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void registerItemSubtypes(ISubtypeRegistration registration) {
        // 为“同物品不同 DataComponent”的场景注册子类型解释器，避免 JEI 把所有变体视为同一物品。
        registration.registerSubtypeInterpreter(
                MMItems.getPART_ITEM().get(),
                interpreter(MMJeiPlugin::buildPartSubtypeKey)
        );
        // 配件（当前只有履带）与零件同构：一个物品注册项、型号在 machine_max:fitting_type 里。
        // 新增配件种类时，把它对应的物品也登记进来。
        registration.registerSubtypeInterpreter(
                MMItems.getTRACK().get(),
                interpreter(MMJeiPlugin::buildTrackSubtypeKey)
        );
        registration.registerSubtypeInterpreter(
                MMItems.getPART_FABRICATING_BLUEPRINT().get(),
                interpreter(MMJeiPlugin::buildFabricatingBlueprintSubtypeKey)
        );
        registration.registerSubtypeInterpreter(
                MMItems.getFABRICATING_BLUEPRINT().get(),
                interpreter(MMJeiPlugin::buildFabricatingBlueprintSubtypeKey)
        );
        registration.registerSubtypeInterpreter(
                MMItems.getASSEMBLY_ITEM().get(),
                interpreter(MMJeiPlugin::buildAssemblySubtypeKey)
        );
        registration.registerSubtypeInterpreter(
                MMItems.getVEHICLE_BLUEPRINT().get(),
                interpreter(MMJeiPlugin::buildVehicleBlueprintSubtypeKey)
        );
    }

    /** 将换电配方接入原版工作台页，不单独创建分类。 */
    @Override
    public void registerVanillaCategoryExtensions(IVanillaCategoryExtensionRegistration registration) {
        registration.getCraftingCategory().addExtension(DrillRechargeRecipe.class, new ICraftingCategoryExtension<DrillRechargeRecipe>() {
            /** 半电仅作示例，实际合成允许任意非满电状态。 */
            @Override
            public void setRecipe(RecipeHolder<DrillRechargeRecipe> recipe, IRecipeLayoutBuilder builder,
                                  ICraftingGridHelper grid, IFocusGroup focuses) {
                var drill = new ItemStack(MMItems.getDRILL().get());
                drill.setDamageValue(drill.getMaxDamage() / 2);
                grid.createAndSetInputs(builder, List.of(List.of(drill),
                        List.of(new ItemStack(MMItems.getPOWER_COMPONENT_1_ITEM().get()))), 0, 0);
                grid.createAndSetOutputs(builder, List.of(new ItemStack(MMItems.getDRILL().get())));
                builder.setShapeless();
            }
        });
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        var guiHelper = registration.getJeiHelpers().getGuiHelper();
        registration.addRecipeCategories(
                new FabricatingRecipeCategory(guiHelper),
                new BlueprintResearchRecipeCategory(guiHelper)
        );
    }

    @Override
    public void registerRecipes(IRecipeRegistration registration) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            // 世界尚未建立：客户端索引还没建好，此时只登记研发配方
            registration.addRecipes(
                    MMJeiRecipeTypes.FABRICATING,
                    new ArrayList<>(MMDynamicRes.ALL_FABRICATING_RECIPES.values())
            );
            registration.addRecipes(
                    MMJeiRecipeTypes.BLUEPRINT_RESEARCH,
                    new ArrayList<>(MMDynamicRes.BLUEPRINT_RESEARCH_RECIPES.values())
            );
            return;
        }

        // 制造配方取本侧全配方索引（通用制造配方 + 通过校验的零件配方）
        List<RecipeHolder<FabricatingRecipe>> fabricatingRecipes =
                new ArrayList<>(MMDynamicRes.getAllFabricating(minecraft.level).values());
        List<RecipeHolder<BlueprintResearchRecipe>> blueprintResearchRecipes =
                minecraft.level.getRecipeManager().getAllRecipesFor(
                        MMResources.getBLUEPRINT_RESEARCH_RECIPE_TYPE().get());

        registration.addRecipes(MMJeiRecipeTypes.FABRICATING, fabricatingRecipes);
        registration.addRecipes(MMJeiRecipeTypes.BLUEPRINT_RESEARCH, blueprintResearchRecipes);
    }

    @Override
    public void registerRecipeCatalysts(IRecipeCatalystRegistration registration) {
        ItemStack fabricatorCatalyst = new ItemStack(MMBlocks.getFABRICATOR_BLOCK().get());
        if (isValidJeiIngredient(fabricatorCatalyst)) {
            registration.addRecipeCatalyst(fabricatorCatalyst, MMJeiRecipeTypes.FABRICATING);
        }

        ItemStack researchCatalyst = new ItemStack(MMItems.getRESEARCH_TABLE_BLOCK_ITEM().get());
        if (isValidJeiIngredient(researchCatalyst)) {
            registration.addRecipeCatalyst(researchCatalyst, MMJeiRecipeTypes.BLUEPRINT_RESEARCH);
        }
    }

    private static boolean isValidJeiIngredient(ItemStack stack) {
        return !stack.isEmpty() && stack.getItem() != Items.AIR;
    }

    private static Object buildPartSubtypeKey(ItemStack stack, UidContext context) {
        StringBuilder key = new StringBuilder(64);
        ResourceLocation partType = stack.get(MMDataComponents.getPART_TYPE());
        ResourceLocation recipeType = stack.get(MMDataComponents.getRECIPE_TYPE());

        // 配方匹配优先按 part_type 聚合，缺失时回退 recipe_type。
        appendLocation(key, "part_type", partType);
        if (context == UidContext.Ingredient || partType == null) {
            appendLocation(key, "recipe_type", recipeType);
        }
        return finishKey(key);
    }

    /**
     * 履带在 JEI 里的身份：型号 id。
     *
     * <p>履带只有一个物品 {@code machine_max:track}，型号全在
     * {@code machine_max:fitting_type} 组件里。取 id 用
     * {@link FittingItem#idOf}，与名称、图标同一条口径：缺组件的栈等同于
     * {@code machine_max:default}，不会在 JEI 里多出一个没型号的条目。</p>
     */
    private static Object buildTrackSubtypeKey(ItemStack stack, UidContext context) {
        StringBuilder key = new StringBuilder(48);
        appendLocation(key, "fitting_type", FittingItem.idOf(stack));
        return finishKey(key);
    }

    private static Object buildFabricatingBlueprintSubtypeKey(ItemStack stack, UidContext context) {
        StringBuilder key = new StringBuilder(96);
        ResourceLocation partType = stack.get(MMDataComponents.getPART_TYPE());
        ResourceLocation recipeType = stack.get(MMDataComponents.getRECIPE_TYPE());

        // 蓝图与部件相同：优先按 part_type 匹配，避免一个蓝图命中所有部件配方。
        appendLocation(key, "part_type", partType);
        if (context == UidContext.Ingredient || partType == null) {
            appendLocation(key, "recipe_type", recipeType);
        }
        return finishKey(key);
    }

    private static Object buildAssemblySubtypeKey(ItemStack stack, UidContext context) {
        StringBuilder key = new StringBuilder(96);
        appendLocation(key, "assembly_path", stack.get(MMDataComponents.getASSEMBLY_PATH()));

        // assembly_data 主要使用 template 作为身份锚点，避免把整结构体全部纳入 key。
        AssemblyData assemblyData = stack.get(MMDataComponents.getASSEMBLY_DATA());
        if (assemblyData != null) {
            appendLocation(key, "assembly_template", assemblyData.getTemplate());
        }

        appendVehicleDataIfNeeded(key, stack, context);
        return finishKey(key);
    }

    private static Object buildVehicleBlueprintSubtypeKey(ItemStack stack, UidContext context) {
        StringBuilder key = new StringBuilder(96);
        appendLocation(key, "blueprint_path", stack.get(MMDataComponents.getVEHICLE_BLUEPRINT_PATH()));

        // blueprint_data 同理只取 template，保证区分度和稳定性。
        BlueprintData blueprintData = stack.get(MMDataComponents.getBLUEPRINT_DATA());
        if (blueprintData != null) {
            appendLocation(key, "blueprint_template", blueprintData.getTemplate());
        }

        appendVehicleDataIfNeeded(key, stack, context);
        return finishKey(key);
    }

    private static void appendVehicleDataIfNeeded(StringBuilder key, ItemStack stack, UidContext context) {
        // VehicleData 常包含大量动态信息，仅在物品列表中以 UUID 做最小区分。
        if (context != UidContext.Ingredient) {
            return;
        }
        VehicleData vehicleData = stack.get(MMDataComponents.getVEHICLE_DATA());
        if (vehicleData != null) {
            appendString(key, "vehicle_uuid", vehicleData.getUuid().toString());
        }
    }

    private static void appendLocation(StringBuilder key, String name, ResourceLocation value) {
        if (value != null) {
            appendString(key, name, value.toString());
        }
    }

    private static void appendString(StringBuilder key, String name, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        if (!key.isEmpty()) {
            key.append('|');
        }
        key.append(name).append('=').append(value);
    }

    private static Object finishKey(StringBuilder key) {
        return key.isEmpty() ? null : key.toString();
    }

    private interface SubtypeKeyBuilder {
        Object build(ItemStack stack, UidContext context);
    }

    private static ISubtypeInterpreter<ItemStack> interpreter(SubtypeKeyBuilder builder) {
        return new ISubtypeInterpreter<>() {
            @Override
            public Object getSubtypeData(ItemStack ingredient, UidContext context) {
                return builder.build(ingredient, context);
            }

            // 接口仍要求实现此抽象方法，即使已被废弃
            @SuppressWarnings("DeprecatedIsStillUsed")
            @Override
            public @NotNull String getLegacyStringSubtypeInfo(ItemStack ingredient, UidContext context) {
                Object data = builder.build(ingredient, context);
                return data == null ? "" : data.toString();
            }
        };
    }
}
