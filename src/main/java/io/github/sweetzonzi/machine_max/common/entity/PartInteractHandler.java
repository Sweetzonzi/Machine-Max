package io.github.sweetzonzi.machine_max.common.entity;

import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.machine_max.common.attachment.LivingEntityEyesightAttachment;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

import static io.github.sweetzonzi.machine_max.MachineMax.MOD_ID;

@EventBusSubscriber(modid = MOD_ID)
public class PartInteractHandler {
    @SubscribeEvent
    private static void join(EntityJoinLevelEvent event) {
        if (event.getEntity() instanceof Player player) {
            LivingEntityEyesightAttachment interactionSight = new LivingEntityEyesightAttachment(player);
            player.setData(MMAttachments.getENTITY_EYESIGHT(), interactionSight);
        }
    }

    @SubscribeEvent
    private static void leave(EntityLeaveLevelEvent event) {
        if (event.getEntity() instanceof Player player) {
            LivingEntityEyesightAttachment eyeSight;
            if (player.hasData(MMAttachments.getENTITY_EYESIGHT())) {
                eyeSight = player.getData(MMAttachments.getENTITY_EYESIGHT());
                eyeSight.getTargetBodies().clear();
                player.removeData(MMAttachments.getENTITY_EYESIGHT());
            }
        }
    }

    @SubscribeEvent
    private static void hurt(LivingIncomingDamageEvent event) {
        LivingEntity entity = event.getEntity();
        if (BFDamageApi.hasContextFor(entity)) return;
        SeatSubsystem seat = SeatedPassengerBounds.resolveActiveSeat(entity);
        if (seat == null) {
            // 兼容自定义物理乘员（如 shouldCreateDefaultPhysicsBody == false）仍按座位状态参与非本管线分流
            if (entity instanceof IEntityMixin mixin
                    && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem controlled
                    && controlled.getSubPart() != null && !controlled.getSubPart().isRemoved) {
                seat = controlled;
            } else {
                return;
            }
        }
        VehicleCore vehicle = seat.getVehicleCore();
        MMVehicleEntity actor = vehicle == null ? null : vehicle.getActorEntity();
        if (actor != null && !actor.isRemoved() && entity.getVehicle() == actor) {
            if (actor.shieldPassenger(entity, seat, event.getSource(), event.getAmount())) {
                event.setCanceled(true);
            }
        }
    }
}
