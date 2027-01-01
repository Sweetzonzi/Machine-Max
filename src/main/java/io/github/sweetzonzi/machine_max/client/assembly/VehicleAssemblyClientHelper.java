package io.github.sweetzonzi.machine_max.client.assembly;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.origin.OLocator;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.item.prop.PartAssemblyItem;
import io.github.sweetzonzi.machine_max.common.item.prop.PartItem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleAssemblyHelper;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.ray.PlatformRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.recipe.PartFabricatingRecipe;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.visual.PartAnimatable;
import io.github.sweetzonzi.machine_max.common.visual.VisualEffectHelper;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import lombok.Getter;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Objects;

/**
 * 手动零件装配的客户端输入门禁、预览姿态与瞄准提示。
 */
@Getter
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
@OnlyIn(Dist.CLIENT)
public class VehicleAssemblyClientHelper {
    private static final VehicleAssemblyClientHelper INSTANCE = new VehicleAssemblyClientHelper();
    private final VehicleAssemblyHelper state = VehicleAssemblyHelper.getInstance();

    /** 客户端装配选择状态的唯一实例（客户端仅有本地玩家参与预览） */
    public static VehicleAssemblyClientHelper getInstance() {
        return INSTANCE;
    }

    /** 当前手持来源仍有效、且玩家可以操作装配控件。 */
    public boolean canUseAssemblyInput(LocalPlayer player) {
        if (Minecraft.getInstance().screen != null || !SeatSubsystem.canUseItems(player)
                || state.getPartType() == null || state.getVariantName() == null) {
            return false;
        }
        ItemStack stack = player.getItemInHand(state.getHand());
        if (!(stack.getItem() instanceof PartAssemblyItem)) return false;
        RegularPartType heldPartType = PartAssemblyItem.partTypeOf(stack, player.level());
        return heldPartType != null && heldPartType.getRegistryKey().equals(state.getPartType().getRegistryKey());
    }

    private VehicleAssemblyClientHelper() {
    }

    /** 预览用：待安装连接点相对本部件质心的位置 */
    private Vector3f offset = new Vector3f();
    /** 预览用：待安装连接点相对本部件质心的姿态 */
    private Quaternionf quaternion = new Quaternionf();
    private String lastFailedAutoVariantKey;

    /** 同一 tick 的目标和操作一起交给 HUD，绘制时不重复查询视线和物理快照。 */
    public record PreviewHint(Component status, MMLanguageRegistry action) {}

    @Nullable
    private PreviewHint previewHint;

    /**
     * 客户端每 tick 状态演化：解析手持装配物品 → 更新 partType/hand，清理失效状态，
     * 并在视线对准接口时自动过滤到可用变体。
     */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Pre event) {
        LocalPlayer player = Minecraft.getInstance().player;
        VehicleAssemblyClientHelper helper = INSTANCE;
        helper.previewHint = null;
        if (player == null) {
            helper.resetAutoVariantFailure();
            helper.updateSelection(null, InteractionHand.MAIN_HAND);
            return;
        }
        if (!SeatSubsystem.canUseItems(player)) {
            helper.resetAutoVariantFailure();
            helper.updateSelection(null, InteractionHand.MAIN_HAND);
            return;
        }
        // 主手优先解析可用于组装的物品
        ItemStack stack = null;
        InteractionHand hand = InteractionHand.MAIN_HAND;
        if (player.getMainHandItem().getItem() instanceof PartAssemblyItem) {
            stack = player.getMainHandItem();
        } else if (player.getOffhandItem().getItem() instanceof PartAssemblyItem) {
            stack = player.getOffhandItem();
            hand = InteractionHand.OFF_HAND;
        }
        if (stack == null) {
            helper.resetAutoVariantFailure();
            helper.updateSelection(null, InteractionHand.MAIN_HAND);
            return;
        }
        RegularPartType newPartType = PartAssemblyItem.partTypeOf(stack, player.level());
        helper.updateSelection(newPartType, hand);
        if (newPartType == null) {
            helper.resetAutoVariantFailure();
            return;
        }
        // 填充优先于吸附，避免附近的连接点自动切换掉可填充的变体。
        var eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT());
        SubPart target = eyesight.getSubPart();
        boolean fill = target != null && helper.canFillAssemblyProgress(player.level(), stack, target);
        AbstractConnector targetConnector = fill ? null : eyesight.getEmptyConnector();
        if (targetConnector != null && !targetConnector.hasPart()) {
            if (helper.isCurrentSelectionCompatible(targetConnector)) {
                helper.resetAutoVariantFailure();
            } else {
                RegularPartType partType = helper.state.getPartType();
                if (partType != null) {
                    String autoKey = helper.autoVariantAttemptKey(partType, targetConnector);
                    if (!Objects.equals(helper.lastFailedAutoVariantKey, autoKey)) {
                        helper.state.selectCompatibleCombination(targetConnector);
                        helper.reCalculateOffset();
                        boolean compatible = helper.isCurrentSelectionCompatible(targetConnector);
                        helper.lastFailedAutoVariantKey = compatible ? null : autoKey;
                    }
                }
            }
        } else {
            helper.resetAutoVariantFailure();
        }
        // 预览姿态与瞄准提示：跟随本次解析出的手持物品（主手优先、副手兜底）
        try {
            helper.updatePreview(player, fill ? target : null, target, targetConnector);
        } catch (NullPointerException e) {
            VisualEffectHelper.partToPlace = null;
            // 数据未装载完全（部件名 / 连接点名缺失）时跳过本 tick，避免刷屏
            if (player.tickCount % 100 == 0)
                MachineMax.LOGGER.error("Invalid data: {}", stack.getDisplayName(), e);
        }
    }

    /** 主线程按填充、安装、自由放置的顺序确定模型位姿和准星提示。 */
    private void updatePreview(LocalPlayer player, @Nullable SubPart fillTarget, @Nullable SubPart aimedPart,
                               @Nullable AbstractConnector target) {
        VariantAttr variant = state.getVariant();
        if (variant == null) {
            VisualEffectHelper.partToPlace = null;
            return;
        }
        PartAnimatable preview = VisualEffectHelper.partToPlace;
        if (preview == null || preview.level != player.level() || preview.partType != state.getPartType()
                || preview.variantAttr != variant) {
            preview = new PartAnimatable(player.level(), state.getPartType(), state.getVariantName());
            VisualEffectHelper.partToPlace = preview;
        }
        if (fillTarget != null) {
            var root = fillTarget.part.rootSubPart;
            preview.setPlacementCheckEnabled(false);
            preview.updateTransform(new Transform(root.getPosition(), root.getRotation()));
            previewHint = new PreviewHint(Component.translatable(fillTarget.part.name),
                    MMLanguageRegistry.HUD_KEY_ASSEMBLY_FILL);
        } else if (target != null && !target.hasPart() && isCurrentSelectionCompatible(target)) {
            var source = state.getConnector();
            preview.setPlacementCheckEnabled(false);
            preview.updateTransform(target.mergeTransform(target.calculateExtraTransform(
                    source.getDirection(), PhysicsHelperKt.toBVector3f(offset),
                    SparkMathKt.toBQuaternion(quaternion), state.getAttachRotation()).invert()),
                    state.getConnectorName().getFirst());
            previewHint = new PreviewHint(MMLanguageRegistry.HUD_ASSEMBLY_TARGET.component(
                    Component.translatable(target.subPart.part.name), target.getDisplayName()),
                    MMLanguageRegistry.HUD_KEY_ASSEMBLY_INSTALL);
        } else {
            var eye = player.getEyePosition();
            var end = eye.add(player.getViewVector(1).scale(player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE)));
            RayHit hit = PlatformRayHit.clipTerrain(player.level(), player, eye, end,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, false);
            float yaw = (float) Math.toRadians(state.getAttachRotation() - player.getYRot());
            preview.updateTransform(new Transform(PhysicsHelperKt.toBVector3f(hit != null ? hit.point() : end),
                    SparkMathKt.toBQuaternion(new Quaternionf().rotationY(yaw))));
            preview.setPlacementCheckEnabled(true);
            preview.updatePlacementValidity();
            Component status;
            if (!preview.isPlacementValid()) {
                status = MMLanguageRegistry.HUD_ASSEMBLY_NO_SPACE.translated().withStyle(ChatFormatting.RED);
            } else if (aimedPart != null) {
                status = Component.translatable(aimedPart.part.name);
            } else {
                status = MMLanguageRegistry.HUD_ASSEMBLY_FREE.translated();
            }
            previewHint = new PreviewHint(status, MMLanguageRegistry.HUD_KEY_ASSEMBLY_PLACE);
        }
    }

    /**
     * 手持零件物品能否直接补全目标部件的组装进度。
     *
     * <p>需同时满足：目标部件与手持零件同类型、同变体、尚未开始组装；手持零件自身携带非零进度
     * （由耐久差值反推，成品零件从满耐久起算）；目标部件存在可手动组装的配方。该判据与服务端
     * {@link VehicleAssemblyServerHelper} 的填进度分支一致，避免出现"客户端提示可补全、服务端不补全"
     * 的偏差。</p>
     *
     * @param level          用于查零件配方索引
     * @param stack          手持装配物品
     * @param targetSubPart  视线命中的零件
     * @return 是否可以补全组装进度
     */
    private boolean canFillAssemblyProgress(Level level, ItemStack stack, SubPart targetSubPart) {
        if (!(stack.getItem() instanceof PartItem)) return false;
        RegularPartType partType = state.getPartType();
        if (partType == null) return false;
        if (!(targetSubPart.part instanceof RegularPart targetPart)) return false;
        if (!targetPart.type.getRegistryKey().equals(partType.getRegistryKey())) return false;
        if (!Objects.equals(state.getVariantName(), targetPart.variantName)) return false;
        if (targetPart.getAssemblingProgress() != 0 || targetPart.getMaterialProgress() != 0) return false;
        // 手持零件须携带进度，否则服务端不会走填进度分支
        if (!stack.has(DataComponents.MAX_DAMAGE)) return false;
        int capacity = stack.getMaxDamage();
        if (capacity <= 0 || stack.getDamageValue() >= capacity) return false;
        RecipeHolder<PartFabricatingRecipe> holder = MMDynamicRes.getPartRecipe(level, partType.getRegistryKey());
        return holder != null && !holder.value().getManualAssembleIngredientList().isEmpty();
    }

    /**
     * 设置当前手持部件类型；类型变化时重置变体 / 连接点选择并重算预览姿态。
     *
     * @param newPartType 新的部件类型，{@code null} 表示清空状态
     */
    private void updateSelection(@Nullable RegularPartType newPartType, InteractionHand hand) {
        if (newPartType == null) VisualEffectHelper.partToPlace = null;
        boolean changed = state.setPartType(newPartType);
        state.setHand(hand);
        if (changed) reCalculateOffset();
    }

    /**
     * 本地旋转安装角（+/- 90°），归一化到 [0,360)。
     *
     * @param add 增加还是减少安装角
     */
    public void cycleAttachAngle(boolean add) {
        state.cycleAttachAngle(add);
    }

    /**
     * 循环选择部件对外连接点，直到找到与视线目标接口配对成功的连接点或达到迭代次数上限。
     * <p>未瞄准可用接口时仅轮换到下一个连接点。</p>
     */
    public void cycleConnectors() {
        state.cycleConnectors(getClientEmptyConnector(Minecraft.getInstance().player));
        resetAutoVariantFailure();
        reCalculateOffset();
    }

    /**
     * 循环选择变体，直到找到目标接口可接受的变体或达到迭代次数上限，随后再寻找可行的连接点。
     */
    public void cycleVariants() {
        LocalPlayer player = Minecraft.getInstance().player;
        AbstractConnector targetConnector = getClientEmptyConnector(player);
        state.cycleVariants(targetConnector);
        reCalculateOffset();
        resetAutoVariantFailure();
    }

    private void resetAutoVariantFailure() {
        lastFailedAutoVariantKey = null;
    }

    private String autoVariantAttemptKey(RegularPartType partType, AbstractConnector targetConnector) {
        SubPart targetSubPart = targetConnector.getSubPart();
        return partType.getRegistryKey() + "/" + targetSubPart.part.uuid + "/"
                + targetSubPart.name + "#" + targetSubPart.getId() + "/" + targetConnector.getName();
    }

    private boolean isCurrentSelectionCompatible(AbstractConnector targetConnector) {
        RegularPartType partType = state.getPartType();
        String variantName = state.getVariantName();
        ConnectorAttr connector = state.getConnector();
        return partType != null && variantName != null && connector != null
                && VehicleAssemblyHelper.partConnectorMatches(connector, targetConnector, partType, variantName);
    }

    /**
     * 从模型 locator 本地重算预览所需的 offset / quaternion（等价于原服务端 attachment 的重算逻辑）。
     */
    public void reCalculateOffset() {
        VariantAttr variant = state.getVariant();
        ConnectorAttr connector = state.getConnector();
        if (variant == null || connector == null) {
            this.offset = new Vector3f();
            this.quaternion = new Quaternionf();
            return;
        }
        OModel model = OModel.getOrEmpty(new ModelIndex("part", variant.getModel()));
        OLocator partConnectorLocator = model.getLocators().get(connector.getLocatorName());
        if (partConnectorLocator != null) {
            Transform transform = variant.getSubParts().get(state.getConnectorName().getFirst())
                    .getLocatorTransforms().getOrDefault(connector.getLocatorName(), new Transform());
            this.offset = SparkMathKt.toVector3f(transform.getTranslation());
            this.quaternion = SparkMathKt.toQuaternionf(transform.getRotation());
        } else {
            this.offset = new Vector3f();
            this.quaternion = new Quaternionf();
        }
    }

    /** 获取客户端玩家视线命中的最近可用连接点。 */
    @Nullable
    private static AbstractConnector getClientEmptyConnector(@Nullable LocalPlayer player) {
        if (player == null || !player.hasData(MMAttachments.getENTITY_EYESIGHT())) return null;
        return player.getData(MMAttachments.getENTITY_EYESIGHT()).getEmptyConnector();
    }
}
