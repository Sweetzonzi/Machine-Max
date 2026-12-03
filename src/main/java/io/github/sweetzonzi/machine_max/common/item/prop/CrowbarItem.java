package io.github.sweetzonzi.machine_max.common.item.prop;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.ItemAnimatable;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
import cn.solarmoon.spark_core.util.PPhase;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.common.attachment.LivingEntityEyesightAttachment;
import io.github.sweetzonzi.machine_max.common.item.ICustomModelItem;
import io.github.sweetzonzi.machine_max.common.recipe.PartFabricatingRecipe;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.registry.MMDataComponents;
import io.github.sweetzonzi.machine_max.common.registry.MMItems;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.fitting.FittingType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.joml.Vector3f;


public class CrowbarItem extends Item implements ICustomModelItem {
    public CrowbarItem() {
        super(new Properties()
                .stacksTo(1)
                .durability(1000)
                .attributes(CrowbarItem.createAttributes(Tiers.IRON, 1f, 0f)));
    }

    @Override
    public @NotNull InteractionResultHolder<ItemStack> use(@NotNull Level level, Player player, @NotNull InteractionHand usedHand) {
        if (!player.level().isClientSide) {
            ItemStack crowbar = player.getItemInHand(usedHand);
            LivingEntityEyesightAttachment eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT());
            SubPart subPart = eyesight.getSubPart();
            if (ObjectManager.canInteractWithObject(subPart)) {
                // This must precede track, connector, and part paths; each can mutate vehicle structure.
                if (isBlockedByOccupiedVehicle(player, subPart)) {
                    player.displayClientMessage(Component.translatable(MMLanguageRegistry.MESSAGE_CROWBAR_OCCUPIED_VEHICLE.tag), true);
                    return InteractionResultHolder.fail(player.getItemInHand(usedHand));
                }
                // 履带包在轮子外面：撬棍对准任一履带成员时先拆整条带，早于零件的撬棍许可检查。
                // 带拆掉后该轮 trackLink 为 null，同一次右键再落到轮上时走的是轮子自身的处理
                TrackLink track = subPart.trackLink;
                if (track != null && !track.isDisposed() && track.vehicle() == subPart.part.assembly) {
                    track.dissolve(player, subPart.getPresentationPosition());
                    SoundEvent sound = SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "item.part.removed"), 32f);
                    SpreadingSoundHelper.playSpreadingSound(level, sound, SoundSource.PLAYERS, player.getPosition(1), player.getDeltaMovement().scale(20), (float) (1f + 0.2f * (Math.random() - 0.5f)), 1.0f);
                    player.resetAttackStrengthTicker();
                    crowbar.hurtAndBreak(1, player, EquipmentSlot.MAINHAND);
                    return InteractionResultHolder.success(player.getItemInHand(usedHand));
                }
                if (!(subPart.part instanceof RegularPart part) || !part.crowbarRemovable)
                    return InteractionResultHolder.pass(player.getItemInHand(usedHand));
                RegularPartType partType = part.type;
                boolean hasConnection = false;
                for (AbstractConnector connector : part.externalConnectors.values()) {
                    if (connector.hasPart()) {
                        hasConnection = true;
                        break;
                    }
                }
                if (hasConnection && (player.isCrouching() || !player.isCreative())) {
                    AbstractConnector targetConnector = eyesight.getAttachedConnector();
                    if (player.isCrouching() && targetConnector != null && targetConnector.hasPart() && !targetConnector.isInternal()) {
                        part.assembly.disconnect(targetConnector);
                    } else if (subPart.entity != null) {
                        MMVehicleEntity vehicleActor = part.assembly instanceof VehicleCore vehicle
                                ? vehicle.getActorEntity() : null;
                        Entity damageTarget = vehicleActor == null ? subPart.entity : vehicleActor;
                        float damage = (float) player.getAttributeValue(Attributes.ATTACK_DAMAGE);
                        float scale = player.getAttackStrengthScale(0.5f);
                        DamageSource damageSource = level.damageSources().playerAttack(player);
                        float finalDamage = EnchantmentHelper.modifyDamage((ServerLevel) level, player.getWeaponItem(), damageTarget, damageSource, damage);
                        for (AbstractConnector connector : part.externalConnectors.values()) {
                            if (connector.hasPart()) {
                                connector.applyImpact(finalDamage * scale * 2);
                            }
                        }
                        SparkLevel.getPhysicsLevel(level).submitDeduplicatedTask("disassembly_" + player.getStringUUID(), PPhase.PRE, () -> {
                            if (vehicleActor != null) {
                                vehicleActor.hurtWithoutRayTest(subPart, damageSource, finalDamage * scale * 2);
                            } else if (subPart.entity != null) {
                                subPart.entity.hurt(damageSource, finalDamage * scale * 2);
                            }
                            return null;
                        });
                    }
                } else {
                    // 零件内若含履带成员，先整条结算并掉落在零件位置：等 SubPart.destroy() 里的
                    // onMemberDestroyed 再处理，那条带只会静默解散、材料凭空消失
                    TrackLink.dissolveTracksIn(part.subParts.values(), player, player.position());
                    part.assembly.removePart(part);
                    if (!player.isCreative()) {//非创造模式，则尝试获取为物品
                        ItemStack itemStack = null;
                        float assemblingProgress = part.getAssemblingProgress();
                        PartFabricatingRecipe recipe = part.getRecipe();
                        if (assemblingProgress >= 1f) {
                            itemStack = createPartItemStack(partType);
                        } else if (recipe != null) {
                            int materialCap = recipe.getManualAssembleIngredientList().size();
                            if (materialCap > 0) {
                                int materialProvided = Math.clamp(part.getMaterialProgress(), 0, materialCap);
                                int materialGap = materialCap - materialProvided;
                                itemStack = createDamagedPartItemStack(partType, materialCap, materialGap);
                            } else {
                                itemStack = createPartItemStack(partType);
                            }
                        }
                        if (itemStack != null && !player.addItem(itemStack)) {//尝试直接放入物品栏，失败则掉落为实体
                            Entity itemStackEntity = new ItemEntity(level, player.getX(), player.getY(), player.getZ(), itemStack);
                            level.addFreshEntity(itemStackEntity);
                        }
                    }
                    SoundEvent sound = SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "item.part.removed"), 32f);
                    SpreadingSoundHelper.playSpreadingSound(level, sound, SoundSource.PLAYERS, player.getPosition(1), player.getDeltaMovement().scale(20), (float) (1f + 0.2f * (Math.random() - 0.5f)), 1.0f);
                }
                player.resetAttackStrengthTicker();
                crowbar.hurtAndBreak(1, player, EquipmentSlot.MAINHAND);
                return InteractionResultHolder.success(player.getItemInHand(usedHand));
            } else return InteractionResultHolder.pass(player.getItemInHand(usedHand));
        } else return InteractionResultHolder.pass(player.getItemInHand(usedHand));
    }

    @Override
    public void inventoryTick(@NotNull ItemStack stack, @NotNull Level level, @NotNull Entity entity, int portId, boolean isSelected) {
        super.inventoryTick(stack, level, entity, portId, isSelected);
        if (isSelected && level.isClientSide() && entity instanceof Player player) {
            // 座位上禁止使用物品时不给任何拆解提示：提示与右键行为同一判据
            if (!SeatSubsystem.canUseItems(player)) return;
            LivingEntityEyesightAttachment eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT());
            SubPart subPart = eyesight.getSubPart();
            if (subPart != null) {//提示信息
                if (isBlockedByOccupiedVehicle(player, subPart)) {
                    player.displayClientMessage(Component.translatable(MMLanguageRegistry.MESSAGE_CROWBAR_OCCUPIED_VEHICLE.tag), true);
                    return;
                }
                // 右键在带在位时先拆整条带，提示必须指向同一件事
                TrackLink track = subPart.trackLink;
                if (track != null && !track.isDisposed() && track.vehicle() == subPart.part.assembly) {
                    player.displayClientMessage(Component.translatable(MMLanguageRegistry.TOOLTIP_CROWBAR_DETACH_TRACK.tag,
                            Component.translatable(FittingType.nameKey(track.typeId()))), true);
                    return;
                }
                if (!(subPart.part instanceof RegularPart part) || !part.crowbarRemovable) return;
                boolean hasConnection = false;
                for (AbstractConnector connector : part.externalConnectors.values()) {
                    if (connector.hasPart()) {
                        hasConnection = true;
                        break;
                    }
                }
                if (hasConnection && (player.isCrouching() || !player.isCreative())) {
                    AbstractConnector targetConnector = eyesight.getAttachedConnector();
                    if (player.isCrouching() && targetConnector != null && targetConnector.hasPart() && !targetConnector.isInternal()) {
                        player.displayClientMessage(Component.translatable(MMLanguageRegistry.TOOLTIP_CROWBAR_DETACH_CONNECTOR.tag,
                                Component.translatable(targetConnector.getName()), Component.translatable(targetConnector.attachedConnector.getName())), true);
                    } else {
                        player.displayClientMessage(Component.translatable(MMLanguageRegistry.TOOLTIP_CROWBAR_UNSAFE_DISASSEMBLY.tag,
                                Component.translatable(part.type.getRegistryKey().toLanguageKey())), true);
                    }
                } else
                    player.displayClientMessage(Component.translatable(MMLanguageRegistry.TOOLTIP_CROWBAR_SAFE_DISASSEMBLY.tag,
                            Component.translatable(part.type.getRegistryKey().toLanguageKey())), true);
            } else player.displayClientMessage(Component.empty(), true);
        }
    }

    private static boolean isBlockedByOccupiedVehicle(Player player, SubPart subPart) {
        return !player.isCreative()
                && subPart.part.assembly instanceof VehicleCore vehicle
                && vehicle.hasOccupiedSeats();
    }

    public static ItemAttributeModifiers createAttributes(Tier tier, float attackDamage, float attackSpeed) {
        return ItemAttributeModifiers.builder()
                .add(
                        Attributes.ATTACK_DAMAGE,
                        new AttributeModifier(
                                BASE_ATTACK_DAMAGE_ID, attackDamage + tier.getAttackDamageBonus(), AttributeModifier.Operation.ADD_VALUE
                        ),
                        EquipmentSlotGroup.MAINHAND
                )
                .add(
                        Attributes.ATTACK_SPEED,
                        new AttributeModifier(BASE_ATTACK_SPEED_ID, attackSpeed, AttributeModifier.Operation.ADD_VALUE),
                        EquipmentSlotGroup.MAINHAND
                )
                .build();
    }

    @Override
    public void postHurtEnemy(ItemStack stack, @NotNull LivingEntity target, @NotNull LivingEntity attacker) {
        stack.hurtAndBreak(1, attacker, EquipmentSlot.MAINHAND);
    }

    public IAnimatable<?> createItemAnimatable(ItemStack itemStack, Level level, ItemDisplayContext context) {
        var animatable = new ItemAnimatable(itemStack, level);
        if (context.firstPerson()) {
            animatable.getModelController().setModel(new ModelIndex(
                    "item", ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "crowbar_first_person")));
            animatable.getModelController().setTextureLocation(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "textures/item/crowbar_first_person.png"));
        } else {
            animatable.getModelController().setModel(new ModelIndex(
                    "item", ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "crowbar")));
            animatable.getModelController().setTextureLocation(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "textures/item/crowbar.png"));
        }
        cacheAnimatable(itemStack, context, animatable);
        return animatable;
    }

    @Override
    public Vector3f getRenderOffset(ItemStack itemStack, Level level, ItemDisplayContext displayContext) {
        if (displayContext == ItemDisplayContext.GUI
                || displayContext == ItemDisplayContext.FIXED
                || displayContext == ItemDisplayContext.GROUND)
            return new Vector3f(-0.1f, -0.05f, 0);
        return ICustomModelItem.super.getRenderOffset(itemStack, level, displayContext);
    }

    @Override
    public Vector3f getRenderRotation(ItemStack itemStack, Level level, ItemDisplayContext displayContext) {
        if (displayContext == ItemDisplayContext.GUI
                || displayContext == ItemDisplayContext.FIXED
                || displayContext == ItemDisplayContext.GROUND)
            return new Vector3f(0, -85f, -45f).mul((float) (Math.PI / 180));
        return ICustomModelItem.super.getRenderRotation(itemStack, level, displayContext);
    }

    /** 生成零件物品：只带 {@code part_type} 与堆叠上限，不写配方组件（配方由装配侧索引按零件 id 求出） */
    private static ItemStack createPartItemStack(RegularPartType partType) {
        ItemStack stack = new ItemStack(MMItems.getPART_ITEM());
        stack.set(MMDataComponents.getPART_TYPE(), partType.getRegistryKey());
        stack.set(DataComponents.MAX_STACK_SIZE, partType.getMaxStackSize());
        return stack;
    }

    private static ItemStack createDamagedPartItemStack(RegularPartType partType, int materialCap, int materialGap) {
        ItemStack stack = createPartItemStack(partType);
        int clampedCap = Math.max(materialCap, 0);
        int clampedGap = Math.clamp(materialGap, 0, clampedCap);
        if (clampedGap > 0) {
            stack.set(DataComponents.MAX_STACK_SIZE, 1);
            stack.set(DataComponents.MAX_DAMAGE, clampedCap);
            stack.setDamageValue(clampedGap);
        }
        return stack;
    }
}
