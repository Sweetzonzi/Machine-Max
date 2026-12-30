package io.github.sweetzonzi.machine_max.mixin_native;

import io.github.sweetzonzi.machine_max.common.mech.physics_test.PhysicsTestBus;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在物理线程进入带步长的载具回调时先运行物理测试，再由载具处理子系统与零件。
 * 无参入口也转入同一实现，注入点只绑定实际执行步进的方法。
 */
@Mixin(VehicleCore.class)
public abstract class VehicleCoreMixin {

    @Inject(method = "prePhysicsTick(D)V", at = @At("HEAD"))
    private void native$prePhysicsTick(double dt, CallbackInfo ci) {
        if (!(dt > 0) || !Double.isFinite(dt)) return;
        VehicleCore self = (VehicleCore) (Object) this;
        PhysicsTestBus.vehicle_core$prePhysicsTick(self);
    }
}
