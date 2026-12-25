package io.github.sweetzonzi.machine_max.mixin;

import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatHumanoidPose;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec2;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 将座椅乘员姿态直接写入原版 {@link HumanoidModel} / {@link PlayerModel} 的标准 {@link ModelPart}。
 *
 * <p>由此原版盔甲、第三方 3D 模组盔甲（{@code copyPropertiesTo}）、Curios 饰品、鞘翅、背包、
 * 手持物、名牌与原版人形生物均原生自动生效，无需取消 {@code RenderPlayerEvent} 或维护第二套替身模型。</p>
 */
@Mixin(HumanoidModel.class)
public abstract class HumanoidModelMixin<T extends LivingEntity> {
    @Shadow @Final public ModelPart head;
    @Shadow @Final public ModelPart hat;
    @Shadow @Final public ModelPart body;
    @Shadow @Final public ModelPart rightArm;
    @Shadow @Final public ModelPart leftArm;
    @Shadow @Final public ModelPart rightLeg;
    @Shadow @Final public ModelPart leftLeg;

    @Unique
    private boolean machine_Max$seatPoseApplied;

    /**
     * 共享单例模型在下次 {@code setupAnim} 开始前必须清回初始位姿，
     * 避免坐姿平移与旋转泄漏给站立玩家、离座后或其它实体。
     */
    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("HEAD"))
    private void machine_Max$resetSeatPose(
            T entity, float limbSwing, float limbSwingAmount, float ageInTicks,
            float netHeadYaw, float headPitch, CallbackInfo ci
    ) {
        if (!machine_Max$seatPoseApplied) return;
        this.head.resetPose();
        this.hat.resetPose();
        this.body.resetPose();
        this.rightArm.resetPose();
        this.leftArm.resetPose();
        this.rightLeg.resetPose();
        this.leftLeg.resetPose();
        machine_Max$seatPoseApplied = false;
    }

    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void machine_Max$applySeatPose(
            T entity, float limbSwing, float limbSwingAmount, float ageInTicks,
            float netHeadYaw, float headPitch, CallbackInfo ci
    ) {
        if (!(entity instanceof IEntityMixin mixin)) return;
        if (!(mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat)) return;
        SeatHumanoidPose pose = SeatHumanoidPose.resolve(seat.getPassengerPose());
        if (pose == null) return;

        // 清除原版 riding / crouching 残留姿态
        this.head.resetPose();
        this.body.resetPose();
        this.rightArm.resetPose();
        this.leftArm.resetPose();
        this.rightLeg.resetPose();
        this.leftLeg.resetPose();

        float bodyX = pose.body() != null ? pose.body().xRot() : 0f;
        float bodyY = pose.body() != null ? pose.body().yRot() : 0f;
        float bodyZ = pose.body() != null ? pose.body().zRot() : 0f;

        applyPart(this.body, pose.body(), pose.rootDx(), pose.rootDy(), pose.rootDz(), bodyX, bodyY, bodyZ, true);
        applyPart(this.head, pose.head(), pose.rootDx(), pose.rootDy(), pose.rootDz(), bodyX, bodyY, bodyZ, true);
        applyPart(this.leftArm, pose.leftArm(), pose.rootDx(), pose.rootDy(), pose.rootDz(), bodyX, bodyY, bodyZ, true);
        applyPart(this.rightArm, pose.rightArm(), pose.rootDx(), pose.rootDy(), pose.rootDz(), bodyX, bodyY, bodyZ, true);
        applyPart(this.leftLeg, pose.leftLeg(), pose.rootDx(), pose.rootDy(), pose.rootDz(), bodyX, bodyY, bodyZ, false);
        applyPart(this.rightLeg, pose.rightLeg(), pose.rootDx(), pose.rootDy(), pose.rootDz(), bodyX, bodyY, bodyZ, false);

        // 在座椅局部系下叠加受视角限位裁剪的相对转头角
        float partialTick = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(true);
        Transform seatWorld = null;
        SubPart host = seat.getSubPart();
        if (host != null && !host.isRemoved) {
            seatWorld = host.getAnimatedLocatorWorldTransform(seat.attr.locator, partialTick);
        }
        if (seatWorld == null) {
            seatWorld = seat.getSeatPointWorldTransform();
        }
        var views = seat.attr.staticAttribute.views;
        float headYawDeg = Mth.rotLerp(partialTick, entity.yHeadRotO, entity.yHeadRot);
        float headPitchDeg = Mth.lerp(partialTick, entity.xRotO, entity.getXRot());
        Vec2 look = SeatHumanoidPose.computeHeadLookRadians(
                seatWorld != null ? seatWorld.getRotation() : null,
                headYawDeg,
                headPitchDeg,
                views.yawLimit(),
                views.minPitch(),
                views.maxPitch()
        );
        this.head.xRot -= look.x;
        this.head.yRot -= look.y;

        this.hat.copyFrom(this.head);
        if ((Object) this instanceof PlayerModel<?> pm) {
            pm.jacket.copyFrom(this.body);
            pm.leftSleeve.copyFrom(this.leftArm);
            pm.rightSleeve.copyFrom(this.rightArm);
            pm.leftPants.copyFrom(this.leftLeg);
            pm.rightPants.copyFrom(this.rightLeg);
        }
        machine_Max$seatPoseApplied = true;
    }

    @Unique
    private static void applyPart(
            ModelPart part,
            @Nullable SeatHumanoidPose.PartTransform target,
            float rootDx, float rootDy, float rootDz,
            float bodyX, float bodyY, float bodyZ,
            boolean followHipPivot
    ) {
        PartPose rest = part.getInitialPose();
        float x = rest.x + rootDx;
        float y = rest.y + rootDy;
        float z = rest.z + rootDz;
        if (followHipPivot && (bodyX != 0f || bodyY != 0f || bodyZ != 0f)) {
            Vector3f hip = SeatHumanoidPose.hipPivotDelta(rest.x, rest.y, rest.z, bodyX, bodyY, bodyZ);
            x += hip.x;
            y += hip.y;
            z += hip.z;
        }
        if (target != null) {
            x += target.dx();
            y += target.dy();
            z += target.dz();
            part.setRotation(target.xRot(), target.yRot(), target.zRot());
        }
        part.setPos(x, y, z);
    }
}
