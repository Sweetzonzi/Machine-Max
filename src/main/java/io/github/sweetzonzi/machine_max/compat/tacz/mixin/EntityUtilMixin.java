package io.github.sweetzonzi.machine_max.compat.tacz.mixin;

import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.EntityUtil;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 把 TaCZ 对载具代理的「包围盒命中」改写成本模组的「部件命中」。
 *
 * <p>注入点是 {@code EntityUtil#getHitResult} 的 RETURN：该方法是逐候选判定，TaCZ 的忽略名单、
 * 队友判定与包围盒外扩都在它内部、在 RETURN 之前完成。只改写这一个候选的结论，同一 tick 里排在其后
 * 的其它目标不受影响；返回 null 在 TaCZ 里的语义正好是「该候选未命中」——不消耗穿透、不丢弃子弹。</p>
 *
 * <p>只收窄、不放宽：原返回值为 null 时不做补救，因为载具代理包围盒是整车外接盒、包含全部部件几何，
 * 射线能打到部件时 TaCZ 的包围盒求交必然已经选中了它。</p>
 *
 * <p>另一项职责是候选准入：TaCZ 在收集命中时还要求候选 {@code Entity#isAlive()}，而载具被摧毁后代理血量
 * 归 0，残骸会整片掉出候选。本混入只在这一层把残骸放回来，不改动 {@code isAlive()} 本身的语义
 * （生物敌对目标、原版碰撞等仍按原样判断），见 {@link #machine_Max$isAliveForBullet}。</p>
 *
 * <p>TaCZ 缺席时本混入不会应用（目标类从不加载）；配置以 {@code required: false} 与
 * {@code defaultRequire: 0} 注册，TaCZ 版本漂移只退化为兼容关闭，不中断启动。</p>
 */
@Mixin(value = EntityUtil.class, remap = false)
public abstract class EntityUtilMixin {

    /**
     * 载具代理的候选判定改写。
     *
     * @param bulletEntity 发起判定的子弹
     * @param entity       TaCZ 交来的候选实体
     * @param startVec     本 tick 射线段起点
     * @param endVec       本 tick 射线段终点（已截断到方块命中点）
     * @param cir          原返回值回调：null 表示未命中，非 null 表示命中该实体
     */
    @Inject(
            method = "getHitResult(Lnet/minecraft/world/entity/projectile/Projectile;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)Lcom/tacz/guns/entity/EntityKineticBullet$EntityResult;",
            at = @At("RETURN"),
            cancellable = true
    )
    private static void machine_Max$routeVehicleHit(Projectile bulletEntity,
                                                    Entity entity,
                                                    Vec3 startVec,
                                                    Vec3 endVec,
                                                    CallbackInfoReturnable<EntityKineticBullet.EntityResult> cir) {
        EntityKineticBullet.EntityResult original = cir.getReturnValue();
        if (original == null || !machine_Max$canRoute(entity)) return;

        SubPartRayHit hit = machine_Max$traceSegment(
                bulletEntity.level(), bulletEntity, (MMVehicleEntity) entity, startVec, endVec);
        // 只命中包围盒：视为未命中，子弹继续飞，穿透数不变
        if (hit == null) {
            cir.setReturnValue(null);
            return;
        }
        // 替换而不是追加：同一个实体出现两条结果会让 TaCZ 对同一目标结算两次、多扣一次穿透
        cir.setReturnValue(new EntityKineticBullet.EntityResult(entity, hit.point(), false));
    }

    /**
     * 单目标路径（穿透 &lt;= 1 或爆炸弹）的候选准入改写。
     *
     * <p>TaCZ 在 {@code findEntityOnPath} 里用 {@code entity.isAlive()} 决定是否接受这个候选，
     * 本方法把该次调用换成本模组的判据。</p>
     *
     * @param entity TaCZ 交来的候选实体
     * @return TaCZ 应当把它当作存活目标时为 true
     */
    @Redirect(
            method = "findEntityOnPath(Lnet/minecraft/world/entity/projectile/Projectile;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)Lcom/tacz/guns/entity/EntityKineticBullet$EntityResult;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;isAlive()Z")
    )
    private static boolean machine_Max$acceptWreckForSingleHit(Entity entity) {
        return machine_Max$isAliveForBullet(entity);
    }

    /**
     * 多目标路径（穿透 &gt; 1）的候选准入改写。
     *
     * <p>与 {@code findEntityOnPath} 同一处判定，两个方法各自独立注入，TaCZ 只改其一也不会漏。</p>
     *
     * @param entity TaCZ 交来的候选实体
     * @return TaCZ 应当把它当作存活目标时为 true
     */
    @Redirect(
            method = "findEntitiesOnPath(Lnet/minecraft/world/entity/projectile/Projectile;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;)Ljava/util/List;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;isAlive()Z")
    )
    private static boolean machine_Max$acceptWreckForMultiHit(Entity entity) {
        return machine_Max$isAliveForBullet(entity);
    }

    /**
     * 载具代理的「可被子弹选中」判据。
     *
     * <p>{@code Entity#isAlive()} 对 {@link net.minecraft.world.entity.LivingEntity} 是「未移除且血量 &gt; 0」，
     * 而代理的血量镜像载具核心的 HP：载具被摧毁时核心把 HP 置 0，于是整车连残骸一起不再是候选，
     * 子弹直接从残骸上飞过去。残骸期零件几何仍在场、零件耐久也没有被清零，因此它既能继续挡弹、
     * 也仍应继续吃命中（{@code MMVehicleEntity#hurtProjectile} → {@code SubPart} 结算：耐久继续下降，
     * 部件级销毁倒计时按 {@code subPartDestroyAdvanceTicksPerDamage} 加速）。</p>
     *
     * <p>判据复用 {@link MMVehicleEntity#canBeHitByProjectile()}——它正是原版箭矢走
     * {@code Projectile#canHitEntity} 时的入口，残骸在原版投射物下本来就通过。放宽只发生在 TaCZ 的候选
     * 收集这一层，{@code isAlive()} 本身保持原版语义，生物的敌对目标筛选、原版碰撞与按 {@code isDeadOrDying}
     * 分流的功能不受影响。</p>
     *
     * @param entity TaCZ 交来的候选实体
     * @return 原版语义下存活，或是仍可被命中的载具代理
     */
    @Unique
    private static boolean machine_Max$isAliveForBullet(Entity entity) {
        return entity.isAlive() || entity instanceof MMVehicleEntity actor && actor.canBeHitByProjectile();
    }

    /**
     * 是否需要本模组接管该候选的判定。
     *
     * <p>只接受绑定到活跃载具的代理实体：载具资格、代理存活与
     * {@code ObjectManager#canInteractWithVehicle} 都收敛在
     * {@link MMVehicleEntity#canBeHitByProjectile()} 里，与 {@code PartHitHandler} 的原版投射物
     * 候选条件同源。</p>
     *
     * @param entity TaCZ 交付的候选实体，可为 null
     * @return 需要接管时为 true
     */
    @Unique
    private static boolean machine_Max$canRoute(@Nullable Entity entity) {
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
     * <p>线程：只在服务端主线程调用；快照射线走
     * {@code SparkLevel.getPhysicsLevel(level).getWorld().getWorldSnapshot().rayTestDp}，
     * 该接口正是为主线程只读物理快照设计的。</p>
     *
     * @param level  射线所在维度
     * @param source 发起射线的实体（子弹），可为 null；用于排除射线命中自身
     * @param actor  载具代理实体
     * @param start  线段起点（世界坐标）
     * @param end    线段终点（世界坐标）
     * @return 最近有效命中；没有命中或载具已失效时为 null
     */
    @Unique
    @Nullable
    private static SubPartRayHit machine_Max$traceSegment(Level level,
                                                          @Nullable Entity source,
                                                          MMVehicleEntity actor,
                                                          Vec3 start,
                                                          Vec3 end) {
        VehicleCore vehicle = actor.getVehicleCore();
        if (vehicle == null || start.distanceToSqr(end) < 1.0e-8) return null;
        return RayQueryContext.begin(level, source, start, end, null)
                .nearestSubPartHitForVehicle(vehicle, null);
    }
}
