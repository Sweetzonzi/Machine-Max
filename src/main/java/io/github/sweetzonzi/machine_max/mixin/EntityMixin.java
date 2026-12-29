package io.github.sweetzonzi.machine_max.mixin;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.PhysicsSweepTestResult;
import com.jme3.bullet.collision.shapes.CapsuleCollisionShape;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.entity.SeatedPassengerBounds;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetManager;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.util.MMMath;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.BlockAttachedEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.attachment.AttachmentHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

@Mixin(Entity.class)
abstract public class EntityMixin extends AttachmentHolder implements IEntityMixin, EntityTarget {
    // 仅就绪事件写，整个物理批次内只读。移动和改速会换掉原版对象，不会改动这些引用。
    @Unique private AABB machineMax$targetBounds;
    @Unique private Vec3 machineMax$targetMovement;
    @Unique private long machineMax$targetBatch;

    /** {@inheritDoc} */
    @Override
    public void captureTargetSample(long previous, long batch) {
        // 跨维度传送可复用同一玩家实例。原世界还在读时延迟交接，不阻塞主线程。
        long last = machineMax$targetBatch;
        if (last != 0 && last != previous && TargetManager.isBatchCurrent(last)) return;
        Entity entity = (Entity) (Object) this;
        boolean valid = isLockable();
        machineMax$targetBounds = valid ? entity.getBoundingBox() : null;
        machineMax$targetMovement = valid ? entity.getKnownMovement() : null;
        machineMax$targetBatch = batch;
    }

    /** {@inheritDoc} */
    @Override
    public boolean samplePhysics(TargetSample out) {
        return out.matches(machineMax$targetBatch) && machineMax$targetBounds != null
                && out.entity(machineMax$targetBounds, machineMax$targetMovement);
    }

    @Shadow
    public abstract Level level();

    @Shadow
    private boolean onGround;
    @Shadow
    public boolean verticalCollision;
    @Shadow
    public boolean verticalCollisionBelow;

    @Shadow
    protected abstract void checkSupportingBlock(boolean onGround, @Nullable Vec3 movement);

    @Shadow
    public abstract void resetFallDistance();

    @Shadow
    public abstract void setDeltaMovement(Vec3 deltaMovement);

    @Shadow
    protected abstract AABB makeBoundingBox();

    @Shadow
    public abstract void setBoundingBox(AABB bb);

    @Unique
    private boolean machine_Max$seatBoxActive;

    /**
     * 在座乘员按座椅锚点无状态派生坐姿碰撞箱；不修改 {@code Entity.dimensions} 或 {@code eyeHeight}。
     */
    @Inject(method = "makeBoundingBox", at = @At("HEAD"), cancellable = true)
    private void machine_Max$useSeatedPassengerBounds(CallbackInfoReturnable<AABB> cir) {
        AABB seatBox = SeatedPassengerBounds.computeWorldBox((Entity) (Object) this);
        if (seatBox != null) {
            machine_Max$seatBoxActive = true;
            cir.setReturnValue(seatBox);
        } else {
            machine_Max$seatBoxActive = false;
        }
    }

    /**
     * 兜底自愈：若上次派生了坐姿盒而当前已不满足活态门控，至多 1 tick 内复位原版包围盒。
     */
    @Inject(method = "baseTick", at = @At("TAIL"))
    private void machine_Max$healSeatBoundingBox(CallbackInfo ci) {
        if (machine_Max$seatBoxActive && !SeatedPassengerBounds.isEligible((Entity) (Object) this)) {
            this.setBoundingBox(this.makeBoundingBox());
        }
    }

    @Redirect(
            method = "getViewVector(F)Lnet/minecraft/world/phys/Vec3;",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/Entity;getViewYRot(F)F"
            )
    )
    private float machine_max$useWorldYawForSeatedPlayerView(Entity entity, float partialTicks) {
        if (entity instanceof Player
                && ((IEntityMixin) entity).machine_Max$getControllingSubsystem() instanceof SeatSubsystem) {
            return partialTicks == 1.0F
                    ? entity.getYRot()
                    : Mth.rotLerp(partialTicks, entity.yRotO, entity.getYRot());
        }
        return entity.getViewYRot(partialTicks);
    }

    @Unique
    private AbstractControllableSubsystem machine_Max$controllingSubSystem;
    @Unique
    private ITargetLockHost machine_Max$intrinsicLockHost;
    @Unique
    private int machine_Max$lockHostRevision;
    @Unique
    private CapsuleCollisionShape machine_Max$collideTestShape = null;
    @Unique
    private final Transform machine_Max$sweepTestStart = new Transform();
    @Unique
    private final Transform machine_Max$sweepTestEnd = new Transform();
    @Unique
    private Vec3 machine_Max$inheritedMovement = new Vec3(0, 0, 0);
    @Unique
    private final Vec3 AXIS_YP = new Vec3(0, 1, 0);
    @Unique
    private boolean machine_Max$groundedByPhysicsBody = false;
    @Unique
    private Vec3 machine_Max$physicsGroundNormal = null;

    /**
     * 在调用 maybeBackOffFromEdge 之前修改 pos 变量
     */
    @ModifyArg(
            method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/Entity;maybeBackOffFromEdge(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/entity/MoverType;)Lnet/minecraft/world/phys/Vec3;"
            ),
            index = 0
    )
    private Vec3 modifyMovePosBeforeEdgeBackoff(Vec3 originalPos, MoverType moverType) {
        Entity entity = (Entity) (Object) this;
        // 地面接触只用于本次移动，任何提前返回都不应沿用上次的判定。
        machine_Max$groundedByPhysicsBody = false;
        machine_Max$physicsGroundNormal = null;
        // 远端生物插值服务端位置；掉落物、经验球等非生物仍会在两次同步之间以 SELF 自行移动。
        // 本地控制实体与服务端不受这个限制，服务端仍校验玩家上报的位移。
        if (entity.level().isClientSide && !entity.isControlledByLocalInstance()
                && (entity instanceof LivingEntity || moverType != MoverType.SELF)) {
            machine_Max$inheritedMovement = Vec3.ZERO;
            return originalPos;
        }
        // 此时原版还未处理方块碰撞；静止阈值不能滤除重力产生的向下位移。
        if (originalPos.lengthSqr() < 1e-6f) {
            machine_Max$inheritedMovement = Vec3.ZERO;
            return originalPos; // 无运动时直接返回
        }
        AABB aabb = entity.getBoundingBox();
        // 跳过非必要的检测对象
        if (entity instanceof BlockAttachedEntity
                || entity instanceof MMVehicleEntity
                || (aabb.maxX - aabb.minX) * (aabb.maxY - aabb.minY) * (aabb.maxZ - aabb.minZ) < 0.001
                || (entity instanceof Player player && !player.isAffectedByFluids()) // 飞行模式无碰撞
                || ((IEntityMixin) entity).machine_Max$getControllingSubsystem() != null) {
            machine_Max$inheritedMovement = Vec3.ZERO;
            return originalPos;
        }
        // 调用物理引擎进行碰撞检测
        if (machine_Max$collideTestShape == null) {
            double x = (aabb.maxX - aabb.minX) / 2;
            double z = (aabb.maxZ - aabb.minZ) / 2;
            float radius = (float) Math.sqrt(x * x + z * z);
            float height = (float) (aabb.maxY - aabb.minY - radius * 2);
            machine_Max$collideTestShape = new CapsuleCollisionShape(radius, height > 0 ? height : 0.01f);
        }
        List<PhysicsSweepTestResult> results = new ArrayList<>();
        originalPos = originalPos.subtract(machine_Max$inheritedMovement);
        Vec3 delta = new Vec3(originalPos.x, originalPos.y, originalPos.z);
        Vec3 center = aabb.getCenter();
        double len = delta.length();
        if (len > 1e-6 && len < 0.5)
            delta = delta.normalize();
        else if (len < 1e-6) { // 无运动直接返回
            machine_Max$inheritedMovement = Vec3.ZERO;
            return originalPos;
        }
        machine_Max$sweepTestStart.setTranslation(PhysicsHelperKt.toBVector3f(center));
        machine_Max$sweepTestEnd.setTranslation(PhysicsHelperKt.toBVector3f(center.add(delta)));
        // 地形由原版处理；快照只查部件组，避免当前实体的 PAWN 代理令粗筛恒有候选。
        SparkLevel.getPhysicsLevel(entity.level()).getWorld().getWorldSnapshot().sweepTest(
                machine_Max$collideTestShape,
                machine_Max$sweepTestStart,
                machine_Max$sweepTestEnd, CollisionGroups.PHYSICS_BODY, results, 0.05f);
        if (results.isEmpty()) {
            machine_Max$inheritedMovement = Vec3.ZERO;
            return originalPos;// 无碰撞结果时直接返回
        }
        // === 多刚体顺序约束处理 ===
        Vec3 finalVec = originalPos;
        Vec3 groundNormal = null;
        double minGroundAngle = 90.0;
        Vec3 movement = Vec3.ZERO;

        for (PhysicsSweepTestResult result : results) {
            PhysicsCollisionObject pco = result.getCollisionObject();
            if (!(PhysicsBodyExtensionKt.getOwner(pco) instanceof SubPart subPart)) continue;
            if (subPart.part instanceof RegularPart regular && regular.getAssemblingProgress() <= 0.25f) continue; // 未组装时不检测碰撞
            HitBox hitBox = subPart.getHitBox(result.triangleIndex());
            if (hitBox == null || !hitBox.isActive())
                continue; // 无效碰撞或未激活时忽略
            Vec3 normal = SparkMathKt.toVec3(result.getHitNormalLocal(null)).normalize();

            // 当前运动方向未朝向该碰撞面，忽略
            double dot = finalVec.dot(normal);
            if (dot > 0) continue;

            // === 顺序投影：移除法线方向分量 ===
            Vec3 normalComponent = normal.scale(dot);
            finalVec = finalVec.subtract(normalComponent);

            // === 记录最接近“地面”的法线用于 grounded 判定 ===
            double angle = Math.acos(
                    Math.clamp(normal.dot(AXIS_YP), -1, 1)
            ) * 180 / Math.PI;

            if (angle < minGroundAngle) {
                minGroundAngle = angle;
                groundNormal = normal;
            }

            // === 记录最近一次接触刚体的运动，用于速度叠加 ===
            movement = SparkMathKt.toVec3(
                    MMMath.worldPointWorldVel(
                            PhysicsHelperKt.toBVector3f(center),
                            subPart.body
                    )
            );
        }

        // === 无有效约束，直接返回原始运动 ===
        if (finalVec == originalPos) {
            machine_Max$inheritedMovement = Vec3.ZERO;
            return originalPos;
        }

        // === 爬坡 / 地面判定 ===
        if (groundNormal != null && minGroundAngle < 45.0) {
            this.machine_Max$groundedByPhysicsBody = true;
            this.machine_Max$physicsGroundNormal = groundNormal;

            if (originalPos.horizontalDistanceSqr() > 1e-6f) {
                double originalLen = originalPos.horizontalDistance();
                double finalLen = finalVec.horizontalDistance();
                if (finalLen > 1e-4f) {
                    // A valid single-slope reprojection below 45 degrees needs at most ~2x scale.
                    // Edge/corner contacts can collapse horizontal movement close to zero; do not
                    // let that tiny denominator launch the entity vertically.
                    double maxSlopeScale = 1.0 / Math.max(groundNormal.y * groundNormal.y, 0.5);
                    finalVec = finalVec.scale(Math.min(originalLen / finalLen, maxSlopeScale));
                }
            } else {
                finalVec = Vec3.ZERO;
            }
        }

        // === 叠加刚体运动（使用最近约束的刚体） ===
        machine_Max$inheritedMovement = movement.scale(0.05);
        finalVec = finalVec.add(machine_Max$inheritedMovement);
//        movement = movement.scale(0.05); // 速度转为单 tick 位移
//        Vec3 deltaWithPart = movement.subtract(finalVec);
//        finalVec = finalVec.add(deltaWithPart.scale(machine_Max$groundedByPhysicsBody ? 0.1 : 0.05)); // 摩擦使得双方接近同速
        entity.setDeltaMovement(finalVec); // 防止速度无限积累
        return finalVec;
    }


    /**
     * <p>补充 setOnGroundWithMovement 的地面语义判定，使物理刚体斜面能够被识别为“地面”</p>
     * <p>Supplement ground semantics for physics bodies, allowing entities to be considered on-ground
     * when standing on physics-driven surfaces.</p>
     */
    @Inject(
            method = "setOnGroundWithMovement",
            at = @At("HEAD"),
            cancellable = true
    )
    private void machine_Max$setOnGroundWithMovementByPhysics(
            boolean onGround,
            Vec3 movement,
            CallbackInfo ci
    ) {
        Entity entity = (Entity) (Object) this;

        // 接地判定属于本次移动，无论是否覆盖原版结果都在此消费。
        boolean groundedByPhysicsBody = machine_Max$groundedByPhysicsBody && machine_Max$physicsGroundNormal != null;
        machine_Max$groundedByPhysicsBody = false;
        machine_Max$physicsGroundNormal = null;
        // 本次扫掠已决定是否解算，远端非生物也使用其接地结果。
        if (onGround || !groundedByPhysicsBody) {
            return;
        }

        // 跳过非必要的检测对象
        if (entity instanceof BlockAttachedEntity
                || entity instanceof MMVehicleEntity
                || (entity instanceof Player player && !player.isAffectedByFluids()) // 飞行模式无碰撞
                || ((IEntityMixin) entity).machine_Max$getControllingSubsystem() != null) {
            return;
        }

        /*
         * - 即使几何解算中未产生 verticalCollisionBelow
         * - 只要 collide 阶段确认是“可站立斜面”
         * - 即补充 onGround = true
         */
        this.onGround = true;
        this.verticalCollision = true;
        this.verticalCollisionBelow = true;

        // 调用原版支撑方块检测逻辑
        this.checkSupportingBlock(true, movement);

        // 接触物理地面时，视为安全着地，重置跌落距离
        this.resetFallDistance();

        // 阻止原版逻辑再次覆盖 onGround
        ci.cancel();
    }


    @Nullable
    @Override
    public AbstractControllableSubsystem machine_Max$getControllingSubsystem() {
        return machine_Max$controllingSubSystem;
    }

    /**
     * 主线程更新外部控制关系。本地玩家换座或离座时同步结束上一宿主的观测。
     *
     * @param subSystem 接管实体的控制子系统，解除控制时为 {@code null}
     */
    @Override
    public void machine_Max$setControllingSubsystem(@Nullable AbstractControllableSubsystem subSystem) {
        boolean involvedSeat = (this.machine_Max$controllingSubSystem instanceof SeatSubsystem)
                || (subSystem instanceof SeatSubsystem);
        ITargetLockHost previous = machine_Max$getActiveLockHost();
        this.machine_Max$controllingSubSystem = subSystem;
        if ((Object) this instanceof Player player && player.isLocalPlayer()) {
            machine_Max$finishLockHostChange(previous);
        }
        if (involvedSeat && level() != null) {
            this.setBoundingBox(this.makeBoundingBox());
        }
    }

    /** {@inheritDoc} */
    @Override
    public void machine_Max$bindIntrinsicLockHost(ITargetLockHost host) {
        if (!((Object) this instanceof Player player) || !player.isLocalPlayer() || host.getLevel() != level()) return;
        ITargetLockHost previous = machine_Max$getActiveLockHost();
        machine_Max$intrinsicLockHost = host;
        machine_Max$finishLockHostChange(previous);
    }

    /** {@inheritDoc} */
    @Override
    public void machine_Max$unbindIntrinsicLockHost(ITargetLockHost expected) {
        if (machine_Max$intrinsicLockHost != expected) return;
        ITargetLockHost previous = machine_Max$getActiveLockHost();
        machine_Max$intrinsicLockHost = null;
        machine_Max$finishLockHostChange(previous);
    }

    /** {@inheritDoc} */
    @Nullable
    @Override
    public ITargetLockHost machine_Max$getIntrinsicLockHost() {
        return machine_Max$intrinsicLockHost;
    }

    /** {@inheritDoc} */
    @Override
    public int machine_Max$getLockHostRevision() {
        return machine_Max$lockHostRevision;
    }

    /**
     * 客户端主线程只在生效宿主变化时使手势和观测失效，不写入服务端同步的锁定身份。
     *
     * @param previous 本次写入前生效的宿主，步行且无自身宿主时为 {@code null}
     */
    @Unique
    private void machine_Max$finishLockHostChange(@Nullable ITargetLockHost previous) {
        if (machine_Max$getActiveLockHost() == previous) return;
        machine_Max$lockHostRevision++;
        if (previous != null) previous.targetLock().invalidateContacts();
    }

}
