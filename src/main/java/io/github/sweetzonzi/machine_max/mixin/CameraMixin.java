package io.github.sweetzonzi.machine_max.mixin;

import io.github.sweetzonzi.machine_max.client.event.ComputeCameraPosEvent;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class CameraMixin {

    @Unique
    private final Camera machine_Max$camera = (Camera) (Object) this;

    @Shadow(remap = false)
    protected abstract void setRotation(float yaw, float pitch, float roll);

    @Shadow
    protected abstract void setPosition(double x, double y, double z);

    /**
     * 客户端主线程先用基础姿态定位，再应用本帧武器后坐。接管机位的宿主自行处理避障并将原版后退距离置零。
     *
     * @param level 当前世界
     * @param entity 观察实体
     * @param detached 是否为脱离眼位的第三人称
     * @param thirdPersonReverse 是否为前置第三人称
     * @param partialTick 刻间插值比例，范围 [0, 1]
     * @param ci 相机设置回调
     */
    @Inject(method = "setup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setPosition(DDD)V", shift = At.Shift.AFTER))
    private void setup(BlockGetter level, Entity entity, boolean detached, boolean thirdPersonReverse, float partialTick, CallbackInfo ci) {
        var cameraPosSetup = NeoForge.EVENT_BUS.post(new ComputeCameraPosEvent(machine_Max$camera, partialTick));
        Vec3 modifiedPos = cameraPosSetup.getCameraPos();
        setPosition(modifiedPos.x, modifiedPos.y, modifiedPos.z);
        var angles = CameraController.recoilAngles(cameraPosSetup);
        if (angles != null) setRotation(angles.yaw(), angles.pitch(), angles.roll());
    }

}
