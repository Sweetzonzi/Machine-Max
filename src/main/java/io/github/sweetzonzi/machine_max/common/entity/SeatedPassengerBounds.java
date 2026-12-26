package io.github.sweetzonzi.machine_max.common.entity;

import cn.solarmoon.spark_core.physics.PhysicsHost;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

/** 乘员回放与战果共用的在座判定和渲染枢轴。 */
public final class SeatedPassengerBounds {
    /** 与 {@code LivingEntityRendererMixin#onRenderStart} 保持一致的旋转/缩放枢轴高度（m）。 */
    public static final double RENDER_PIVOT_Y = 0.5;

    private SeatedPassengerBounds() {
    }

    /**
     * 解析实体当前满足全部活态与物理归属门控的座位；任一门控不满足时返回 {@code null}。
     */
    @Nullable
    public static SeatSubsystem resolveActiveSeat(@Nullable Entity entity) {
        if (!(entity instanceof LivingEntity) || entity instanceof MMVehicleEntity) return null;
        if (!(entity instanceof IEntityMixin mixin)
                || !(mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat)) {
            return null;
        }
        SubPart host = seat.getSubPart();
        VehicleCore vehicle = seat.getVehicleCore();
        MMVehicleEntity actor = vehicle == null ? null : vehicle.getActorEntity();
        if (host == null || host.isRemoved || actor == null || actor.isRemoved() || entity.getVehicle() != actor) {
            return null;
        }
        if (entity instanceof PhysicsHost physicsHost && !physicsHost.shouldCreateDefaultPhysicsBody()) {
            return null;
        }
        return seat;
    }
}
