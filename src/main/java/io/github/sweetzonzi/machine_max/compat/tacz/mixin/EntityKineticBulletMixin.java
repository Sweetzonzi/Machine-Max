package io.github.sweetzonzi.machine_max.compat.tacz.mixin;

import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.tacz.guns.entity.EntityKineticBullet;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ExternalPenetration;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.apache.commons.lang3.tuple.Pair;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * TaCZ 枪击事件确定目标和单颗伤害后，在普通伤害与穿甲伤害拆分处接管 MM 载具直击。
 * 每个目标使用本次射线段独立求交，子弹上不保存跨命中的伤害或几何。
 */
@Mixin(value = EntityKineticBullet.class, remap = false)
public abstract class EntityKineticBulletMixin {

    @Shadow private float armorIgnore;

    /**
     * 服务端主线程只替换直击投递。TaCZ 负责距离衰减、霰弹分摊、枪击事件和独立爆炸。
     * 在整条截断到地形的射线段上求交，与候选判定使用相同的几何。沿载具代理投递 BF
     * 上下文，让代理检查免疫、载具状态和命中箱归属，再由部件结算一次。
     *
     * @param bullet 执行本次直击的 TaCZ 子弹
     * @param target 枪击事件选定的目标与实际承伤实体
     * @param damage 单颗弹丸的完整直击伤害，单位为生命值
     * @param sources 普通和穿甲伤害源，载具用普通伤害源记录归属
     * @param original TaCZ 对非载具目标的伤害投递
     * @param start 本次射线起点，世界坐标（格）
     * @param end 本次射线终点，世界坐标（格）
     */
    @WrapOperation(
            method = "onHitEntity(Lcom/tacz/guns/util/TacHitResult;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At(value = "INVOKE", target = "Lcom/tacz/guns/entity/EntityKineticBullet;tacAttackEntity(Lcom/tacz/guns/entity/EntityKineticBullet$MaybeMultipartEntity;FLorg/apache/commons/lang3/tuple/Pair;)V")
    )
    private void machine_Max$hitVehicle(EntityKineticBullet bullet,
                                        EntityKineticBullet.MaybeMultipartEntity target,
                                        float damage, Pair<DamageSource, DamageSource> sources,
                                        Operation<Void> original,
                                        @Local(argsOnly = true, ordinal = 0) Vec3 start,
                                        @Local(argsOnly = true, ordinal = 1) Vec3 end) {
        if (!(target.hitPart() instanceof MMVehicleEntity actor)) {
            original.call(bullet, target, damage, sources);
            return;
        }
        if (!(damage > 0f) || !Float.isFinite(damage) || !actor.canBeHitByProjectile()) return;
        VehicleCore vehicle = actor.getVehicleCore();
        if (vehicle == null || start.distanceToSqr(end) < 1.0e-8) return;
        SubPartRayHit hit = RayQueryContext.begin(bullet.level(), bullet, start, end, null)
                .nearestSubPartHitForVehicle(vehicle, null);
        if (hit == null) return;

        BFDamageContext context = BFDamageApi.getContextFor(actor);
        if (context == null) {
            Vec3 velocity = SparkMathKt.toVec3(PhysicsHelperKt.toBVector3f(bullet.getDeltaMovement().scale(20))
                    .subtract(hit.subPart().body.getLinearVelocity(null)));
            context = BFDamageContext.builder()
                    .source(sources.getLeft())
                    .baseDamage(damage)
                    .penetration(ExternalPenetration.estimate(damage, armorIgnore))
                    .hitPoint(hit.point()).hitNormal(hit.normal()).hitVelocity(velocity)
                    .build();
        }
        if (context.extensions().get(MMDamageExtensions.HIT_BOX) == null) {
            context.extensions().set(MMDamageExtensions.HIT_BOX, hit.hitBox());
        }
        BFDamageApi.hurt(actor, context);
    }

    /**
     * 服务端主线程让 TaCZ 对载具代理发送受击事件。击杀由载具耐久结算确认。
     *
     * <p>TaCZ 在 {@code onHitEntity} 末尾用 {@code LivingEntity#isDeadOrDying()} 在
     * {@code EntityKillByGunEvent} 与 {@code EntityHurtByGunEvent.Post} 之间分流，并给前者附一条
     * {@code ServerMessageGunKill}。载具伤害入队后统一结算，受击返回时读取 HP 会漏报致命一发，
     * 补枪击中残骸时又会重复报击杀。因此由 {@code TaczGunKill#postVehicleKill} 在载具耐久
     * 跨零时发送一次击杀事件和消息。重定向只影响 TaCZ 本次分流。</p>
     *
     * @param living 本次命中的核心实体（TaCZ 从多部件实体解出的 core）
     * @return 是否把本次命中报告为击杀
     */
    @Redirect(
            method = "onHitEntity(Lcom/tacz/guns/util/TacHitResult;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;isDeadOrDying()Z")
    )
    private boolean machine_Max$treatVehicleHitAsHurt(LivingEntity living) {
        if (living instanceof MMVehicleEntity) return false;
        return living.isDeadOrDying();
    }
}
