package io.github.sweetzonzi.machine_max.compat.tacz.mixin;

import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.TacHitResult;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IProjectileMixin;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在 TaCZ 真正结算伤害之前，把本次命中的部件几何写入投射物通道。
 *
 * <p>注入点是 {@code EntityKineticBullet#onHitEntity} 的 HEAD：此处已经选定目标、拿到了本 tick 的
 * 完整线段，且该目标的两次 {@code hurt}（非穿甲与穿甲）就在这次调用内部发生，因此通道里的值
 * 永远对应当前正在受击的载具。{@code pierce > 1} 时 TaCZ 逐个目标调用本方法，每次都会重写，
 * 不会跨目标串味。</p>
 *
 * <p>不在 {@code EntityUtil#getHitResult} 里写几何：那个方法对每个候选各调一次，调用顺序是
 * 实体遍历序而不是距离序，两辆车同时被粗筛选中时后写的那辆会覆盖前者，表现为静默 0 伤害。</p>
 *
 * <p>用整段 {@code [startVec, endVec]} 而不是缩到命中点：重新求交的输入与候选判定阶段完全一致，
 * 两处结论不会因为取点方式不同而分叉；代价是每次落弹多一条快照射线。</p>
 *
 * <p>同一处 HEAD 只做几何写入；击杀/受击的分流另见 {@link #machine_Max$treatVehicleHitAsHurt}。</p>
 */
@Mixin(value = EntityKineticBullet.class, remap = false)
public abstract class EntityKineticBulletMixin {

    /**
     * 落弹前写入部件几何。
     *
     * @param result   已选定的命中结果
     * @param startVec 本 tick 射线段起点
     * @param endVec   本 tick 射线段终点（已截断到方块命中点）
     * @param ci       原方法回调
     */
    @Inject(
            method = "onHitEntity(Lcom/tacz/guns/util/TacHitResult;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At("HEAD")
    )
    private void machine_Max$writeVehicleHitGeometry(TacHitResult result,
                                                     Vec3 startVec,
                                                     Vec3 endVec,
                                                     CallbackInfo ci) {
        Entity target = result.getEntity();
        if (!machine_Max$canRoute(target)) return;

        EntityKineticBullet bullet = (EntityKineticBullet) (Object) this;
        SubPartRayHit hit = machine_Max$traceSegment(
                bullet.level(), bullet, (MMVehicleEntity) target, startVec, endVec);
        // 求交为空时不写：既有伤害管线的 belongsTo 校验会挡住上一次落弹留下的几何，不会错伤
        if (hit != null) machine_Max$writeGeometry(bullet, hit);
    }

    /**
     * 载具代理的命中一律按受击结算，不按击杀结算。
     *
     * <p>TaCZ 在 {@code onHitEntity} 末尾用 {@code LivingEntity#isDeadOrDying()} 在
     * {@code EntityKillByGunEvent} 与 {@code EntityHurtByGunEvent.Post} 之间分流，并给前者附一条
     * {@code ServerMessageGunKill}。客户端收到后打击杀准星、翻击杀计数、播击杀音效。这个判据对载具不成立：
     * 本模组的伤害入队后统一结算，受击调用返回时 HP 还没变，所以致命那一发看不见死亡，之后补枪打残骸
     * 却每一发都看见「已经死了」——结果是真正的击杀没有反馈，补枪反而一直刷。载具的击杀事件因此改由
     * {@code TaczCompat#postVehicleGunKill} 在结算侧代发一次，这里对所有载具命中都返回 {@code false}。</p>
     *
     * <p>不改 {@code isDeadOrDying()} 本身：死亡动画、AI 目标失效、碰撞等都读它，原版语义保持原样，
     * 只在这一处调用点改判。</p>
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

    /**
     * 是否需要本模组接管该目标的几何写入。
     *
     * @param entity TaCZ 已选定的目标，可为 null
     * @return 需要接管时为 true
     */
    @Unique
    private boolean machine_Max$canRoute(@Nullable Entity entity) {
        return entity instanceof MMVehicleEntity actor && actor.canBeHitByProjectile();
    }

    /**
     * 沿一条线段在指定载具上求最近的有效部件命中。
     *
     * <p>过滤继承既有路径：载具资格、部件可交互性由
     * {@link RayQueryContext#nearestSubPartHitForVehicle} 判定，命中箱可拾取性由
     * {@code SubPart#findPickableHitBox} 判定，这里不额外加条件，避免与原版投射物路径分叉。
     * 不叠加地形：TaCZ 的 {@code BlockRayTrace} 已经把线段截在方块命中点上。</p>
     *
     * @param level  射线所在维度
     * @param source 发起射线的实体（子弹）
     * @param actor  载具代理实体
     * @param start  线段起点（世界坐标）
     * @param end    线段终点（世界坐标）
     * @return 最近有效命中；没有命中或载具已失效时为 null
     */
    @Unique
    @Nullable
    private SubPartRayHit machine_Max$traceSegment(Level level,
                                                   Entity source,
                                                   MMVehicleEntity actor,
                                                   Vec3 start,
                                                   Vec3 end) {
        VehicleCore vehicle = actor.getVehicleCore();
        if (vehicle == null || start.distanceToSqr(end) < 1.0e-8) return null;
        return RayQueryContext.begin(level, source, start, end, null)
                .nearestSubPartHitForVehicle(vehicle, null);
    }

    /**
     * 把一次部件命中写入投射物的几何通道。
     *
     * <p>四个字段是 {@code MMVehicleEntity#hurtProjectile} 唯一的输入：命中点决定伤害的相对速度与
     * 冲击方向，命中箱决定材质与穿透，SubPart 决定结算落到哪个零件。字段属于投射物实例，
     * 因此每次落弹都要按当前目标重写，不能跨目标复用。</p>
     *
     * @param bullet 命中载具的子弹
     * @param hit    本次命中
     */
    @Unique
    private void machine_Max$writeGeometry(EntityKineticBullet bullet, SubPartRayHit hit) {
        IProjectileMixin channel = (IProjectileMixin) (Object) bullet;
        channel.machine_Max$setHitPoint(PhysicsHelperKt.toBVector3f(hit.point()));
        channel.machine_Max$setHitNormal(PhysicsHelperKt.toBVector3f(hit.normal()));
        channel.machine_Max$setHitBox(hit.hitBox());
        channel.machine_Max$setHitSubPart(hit.subPart());
    }
}
