package io.github.sweetzonzi.machine_max.client.compat.jade;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.EntityHitResult;
import snownee.jade.api.EntityAccessor;
import snownee.jade.api.IWailaClientRegistration;
import snownee.jade.api.IWailaPlugin;
import snownee.jade.api.WailaPlugin;

@WailaPlugin(MachineMax.MOD_ID)
public class MMJadePlugin implements IWailaPlugin {

    @Override
    public void registerClient(IWailaClientRegistration registration) {
        // 载具代理是唯一实体目标；具体零件信息由其精确 HitBox 命中确定。
        registration.registerEntityComponent(MMVehicleEntityStatusProvider.INSTANCE, MMVehicleEntity.class);

        // 注册射线追踪回调：当玩家乘坐座椅子系统时，隐藏整个 Jade 叠加层，
        // 避免驾驶载具时屏幕顶部的实体/方块信息造成干扰。
        registration.addRayTraceCallback((hitResult, accessor, originalAccessor) -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null &&
                    ((IEntityMixin) mc.player).machine_Max$getControllingSubsystem() instanceof SeatSubsystem) {
                return null; // 返回 null 可完全取消 Jade 叠加层的显示
            }
            if (hitResult instanceof EntityHitResult entityHit
                    && entityHit.getEntity() instanceof MMVehicleEntity vehicle
                    && (!(accessor instanceof EntityAccessor entityAccessor)
                    || MMVehicleEntityStatusProvider.resolveHit(entityAccessor, vehicle) == null)) {
                return null;
            }
            return accessor;
        });
    }
}
