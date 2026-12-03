package io.github.sweetzonzi.machine_max.common.entity;

import cn.solarmoon.spark_core.EntityPatch;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.registry.MMEntities;
import io.github.sweetzonzi.machine_max.mixin_interface.IProjectileMixin;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.entity.IEntityWithComplexSpawn;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * {@link VehicleCore} 在 Minecraft 实体系统中的 LivingEntity 身份代理；载具耐久与物理状态仍由核心持有。
 */
public final class MMVehicleEntity extends LivingEntity implements IEntityWithComplexSpawn, EntityPatch {
    private record ResolvedSourceHit(SubPartRayHit hit, Vec3 direction) {
    }

    @Nullable
    private UUID vehicleUuid;
    @Nullable
    private VehicleCore vehicleCore;

    public MMVehicleEntity(EntityType<? extends LivingEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
        // 原版方块放置检查直接读取该标记；载具的大包围盒不应阻止放置。
        this.blocksBuilding = false;
    }

    public MMVehicleEntity(Level level, VehicleCore vehicleCore) {
        this(MMEntities.MM_VEHICLE_ENTITY.get(), level);
        this.vehicleUuid = vehicleCore.uuid;
        this.vehicleCore = vehicleCore;
        syncVehicleState();
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
    }

    @Override
    public void tick() {
        super.tick();
        if (vehicleCore == null) tryBindVehicle();
        if (vehicleCore == null) return;
        if (vehicleCore.isRemoved || !ObjectManager.isVehicleRegistered(vehicleCore)) {
            discard();
            return;
        }
        syncVehicleState();
    }

    /** 将代理位置、生命值和生命上限直接同步为载具核心的当前状态。 */
    private void syncVehicleState() {
        VehicleCore core = vehicleCore;
        if (core == null || core.isRemoved) return;
        setPos(core.getPosition());
        setDeltaMovement(Vec3.ZERO);
        setNoGravity(true);
        noPhysics = true;
        float maxHealth = core.getMaxHp();
        var maxHealthAttribute = getAttribute(Attributes.MAX_HEALTH);
        if (maxHealthAttribute != null && maxHealthAttribute.getBaseValue() != maxHealth) {
            maxHealthAttribute.setBaseValue(maxHealth);
        }
        setHealth(core.getHp());
    }

    /** 按载具 UUID 将本代理绑定到对应核心；拒绝跨世界或 UUID 不匹配的绑定。 */
    public boolean bindVehicle(VehicleCore vehicleCore) {
        if (vehicleCore == null || vehicleCore.level != level()
                || (vehicleUuid != null && !vehicleUuid.equals(vehicleCore.uuid))) return false;
        if (!vehicleCore.bindActorEntity(this)) return false;
        this.vehicleUuid = vehicleCore.uuid;
        this.vehicleCore = vehicleCore;
        syncVehicleState();
        return true;
    }

    /** 供载具生命周期维护器在主线程推进代理状态。 */
    public void syncFromVehicle() {
        syncVehicleState();
    }

    /** 使用生成数据中的 UUID 在 ObjectManager 中查找核心并尝试绑定。 */
    private void tryBindVehicle() {
        if (vehicleUuid == null) return;
        VehicleCore core = ObjectManager.getVehicle(level(), vehicleUuid);
        if (core != null) bindVehicle(core);
    }

    /** 获取当前绑定的载具核心；客户端尚未收到核心时返回 null。 */
    @Nullable
    public VehicleCore getVehicleCore() {
        return vehicleCore;
    }

    /** 获取代理对应的稳定载具 UUID。 */
    @Nullable
    public UUID getVehicleUuid() {
        return vehicleUuid;
    }

    @Override
    public void remove(RemovalReason reason) {
        VehicleCore core = vehicleCore;
        vehicleCore = null;
        if (core != null) core.clearActorEntity(this);
        super.remove(reason);
    }

    /** 将载具代理收到的原版伤害解析为部件命中并交给现有结算。 */
    @Override
    public boolean hurt(@NotNull DamageSource source, float amount) {
        VehicleCore vehicle = vehicleCore;
        if (vehicle == null || !ObjectManager.canInteractWithVehicle(vehicle)) return false;

        BFDamageContext context = BFDamageApi.getContextFor(this);
        HitBox contextualHitBox = context == null ? null : context.extensions().get(MMDamageExtensions.HIT_BOX);
        if (contextualHitBox != null) {
            SubPart contextSubPart = contextualHitBox.subPart;
            if (belongsTo(vehicle, contextSubPart)) {
                return BFDamageApi.hurt(contextSubPart, context) > 0;
            }
        }

        if (isExplosion(source) && context == null) {
            Vec3 origin = explosionOrigin(source);
            if (origin != null) return hurtExplosion(vehicle, source, amount, origin);
        }

        if (source.getDirectEntity() instanceof Projectile projectile) {
            return hurtProjectile(vehicle, source, amount, projectile);
        }

        if (source.getSourcePosition() != null && source.getDirectEntity() instanceof Entity attacker) {
            ResolvedSourceHit resolved = findSourceHit(vehicle, source, attacker);
            return resolved != null && hurtHit(source, amount, resolved.hit(), resolved.direction());
        }

        return hurtWithoutRayTest(null, source, amount);
    }

    /**
     * 将没有可用射线几何的伤害落到指定部件；未指定时按载具结构顺序选择首个可交互子零件。
     *
     * @param preferredSubPart 调用方明确指定的部件，可为 null
     * @param source 原版伤害来源
     * @param amount 本次伤害金额
     * @return 伤害被现有结算接受时为 true
     */
    public boolean hurtWithoutRayTest(@Nullable SubPart preferredSubPart,
                                      @NotNull DamageSource source,
                                      float amount) {
        VehicleCore vehicle = vehicleCore;
        if (vehicle == null || !ObjectManager.canInteractWithVehicle(vehicle)) return false;

        BFDamageContext context = BFDamageApi.getContextFor(this);
        HitBox contextualHitBox = context == null ? null : context.extensions().get(MMDamageExtensions.HIT_BOX);
        SubPart subPart = contextualHitBox == null ? preferredSubPart : contextualHitBox.subPart;
        if (subPart == null) subPart = firstInteractableSubPart(vehicle);
        if (!belongsTo(vehicle, subPart)) return false;
        if (context == null) context = subPart.createContextFromVanilla(source, amount);
        return context != null && BFDamageApi.hurt(subPart, context) > 0;
    }

    /** 消费投射物碰撞阶段记录的精确 SubPart、HitBox 与命中几何。 */
    private boolean hurtProjectile(VehicleCore vehicle,
                                  DamageSource source,
                                  float amount,
                                  Projectile projectile) {
        if (!(projectile instanceof IProjectileMixin projectileHit)) return false;
        SubPart subPart = projectileHit.machine_Max$getHitSubPart();
        if (!belongsTo(vehicle, subPart)) return false;

        HitBox hitBox = projectileHit.machine_Max$getHitBox();
        Vec3 point = toVec3(projectileHit.machine_Max$getHitPoint());
        Vec3 normal = toVec3(projectileHit.machine_Max$getHitNormal());
        BFDamageContext context = BFDamageApi.getContextFor(this);
        if (context != null) {
            if (context.extensions().get(MMDamageExtensions.HIT_BOX) == null && hitBox != null) {
                context.extensions().set(MMDamageExtensions.HIT_BOX, hitBox);
            }
        } else {
            if (hitBox == null || point == null || normal == null) return false;
            Vec3 relativeVelocity = SparkMathKt.toVec3(
                    PhysicsHelperKt.toBVector3f(projectile.getDeltaMovement().scale(20))
                            .subtract(subPart.body.getLinearVelocity(null)));
            context = createContext(source, amount, amount, relativeVelocity, point, normal);
            context.extensions().set(MMDamageExtensions.HIT_BOX, hitBox);
        }
        return BFDamageApi.hurt(subPart, context) > 0;
    }

    /** 对每个有效 HitBox 中心做带地形遮挡的射线，只保留直接命中的框，并均分本次伤害预算。 */
    private boolean hurtExplosion(VehicleCore vehicle,
                                  DamageSource source,
                                  float amount,
                                  Vec3 origin) {
        List<SubPartRayHit> directHits = new ArrayList<>();
        Entity sourceEntity = source.getDirectEntity();
        for (SubPart subPart : orderedSubParts(vehicle)) {
            for (HitBox hitBox : subPart.hitBoxes.values().stream()
                    .sorted(Comparator.comparing(HitBox::getHitBoxKey)).toList()) {
                if (!hitBox.isActive()) continue;
                Vec3 destination = hitBox.point(1);
                if (origin.distanceToSqr(destination) < 1.0e-8) continue;

                RayHit firstHit = RayQueryContext.begin(level(), sourceEntity, origin, destination, null)
                        .withTerrain()
                        .nearestHit();
                if (firstHit instanceof SubPartRayHit partHit
                        && partHit.subPart() == subPart && partHit.hitBox() == hitBox) {
                    directHits.add(partHit);
                }
            }
        }
        if (directHits.isEmpty()) return false;

        float perHitBoxDamage = amount / directHits.size();
        boolean damaged = false;
        for (SubPartRayHit hit : directHits) {
            if (!belongsTo(vehicle, hit.subPart())) continue;
            Vec3 direction = hit.point().subtract(origin).normalize();
            Vec3 normal = hit.normal();
            if (normal.dot(direction) > 0) normal = normal.scale(-1);
            BFDamageContext hitContext = createContext(source, perHitBoxDamage, perHitBoxDamage,
                    direction, hit.point(), normal);
            hitContext.extensions().set(MMDamageExtensions.HIT_BOX, hit.hitBox());
            damaged |= BFDamageApi.hurt(hit.subPart(), hitContext) > 0;
        }
        return damaged;
    }

    /** 按原版来源位置规则选出本载具射线最近的有效部件命中。 */
    @Nullable
    private ResolvedSourceHit findSourceHit(VehicleCore vehicle, DamageSource source, Entity attacker) {
        Vec3 start;
        Vec3 end;
        if (attacker instanceof LivingEntity living && living.isAlive() && !living.isRemoved()) {
            start = living.getEyePosition();
            end = start.add(living.getViewVector(1).normalize().scale(5));
        } else {
            start = source.getSourcePosition();
            end = position();
        }
        if (start == null || end == null || start.distanceToSqr(end) < 1.0e-8) {
            MachineMax.LOGGER.error("伤害来源 {} 距离载具代理过近，导致射线长度为0。", attacker);
            return null;
        }
        RayQueryContext query = RayQueryContext.begin(level(), attacker, start, end, null);
        SubPartRayHit hit = query.nearestSubPartHitForVehicle(vehicle, null);
        return hit == null ? null : new ResolvedSourceHit(hit, end.subtract(start).normalize());
    }

    /** 将已解析命中送入 BF 管线，并仅在外部上下文缺少命中框时补入精确结果。 */
    private boolean hurtHit(DamageSource source, float amount, SubPartRayHit hit, Vec3 direction) {
        BFDamageContext context = BFDamageApi.getContextFor(this);
        if (context != null) {
            if (context.extensions().get(MMDamageExtensions.HIT_BOX) == null) {
                context.extensions().set(MMDamageExtensions.HIT_BOX, hit.hitBox());
            }
        } else {
            context = createContext(source, amount, amount, direction, hit.point(), hit.normal());
            context.extensions().set(MMDamageExtensions.HIT_BOX, hit.hitBox());
        }
        return BFDamageApi.hurt(hit.subPart(), context) > 0;
    }

    /** 创建部件伤害所需的通用 BF 上下文。 */
    private BFDamageContext createContext(DamageSource source,
                                         float damage,
                                         float penetration,
                                         Vec3 velocity,
                                         Vec3 point,
                                         Vec3 normal) {
        return BFDamageContext.builder()
                .source(source)
                .baseDamage(damage)
                .hitVelocity(velocity)
                .hitPoint(point)
                .hitNormal(normal)
                .penetration(penetration)
                .build();
    }

    /** 获取按稳定身份排序的当前可交互子零件。 */
    private List<SubPart> orderedSubParts(VehicleCore vehicle) {
        return vehicle.partMap.values().stream()
                .flatMap(part -> part.subParts.values().stream())
                .filter(ObjectManager::canInteractWithObject)
                .sorted(Comparator.comparing((SubPart subPart) -> subPart.part.uuid)
                        .thenComparing(subPart -> subPart.name))
                .toList();
    }

    /** 取载具结构顺序中的首个可交互子零件，供无几何来源伤害使用。 */
    @Nullable
    private SubPart firstInteractableSubPart(VehicleCore vehicle) {
        for (RegularPart part : vehicle.partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                if (ObjectManager.canInteractWithObject(subPart)) return subPart;
            }
        }
        return null;
    }

    /** 校验子零件确属当前载具且仍允许受击。 */
    private boolean belongsTo(VehicleCore vehicle, @Nullable SubPart subPart) {
        return subPart != null && subPart.part.assembly == vehicle
                && ObjectManager.canInteractWithObject(subPart);
    }

    /** 判断是否为原版爆炸伤害类型。 */
    private boolean isExplosion(DamageSource source) {
        return source.is(DamageTypes.EXPLOSION) || source.is(DamageTypes.PLAYER_EXPLOSION);
    }

    /** 读取爆炸专用位置；普通 DamageSource 未显式携带位置时退回直接实体或来源实体位置。 */
    @Nullable
    private Vec3 explosionOrigin(DamageSource source) {
        Vec3 sourcePosition = source.getSourcePosition();
        if (sourcePosition != null) return sourcePosition;
        Entity directEntity = source.getDirectEntity();
        if (directEntity != null) return directEntity.position();
        Entity causingEntity = source.getEntity();
        return causingEntity == null ? null : causingEntity.position();
    }

    /** 把可能为空的 JME 向量转换为 Minecraft 向量。 */
    @Nullable
    private Vec3 toVec3(@Nullable com.jme3.math.Vector3f value) {
        return value == null ? null : SparkMathKt.toVec3(value);
    }

    /**
     * 从一次共享射线结果中解析本载具的最近有效 HitBox，供实体准星与投射物候选共用。
     * 载具 AABB 只用于候选粗筛，不能代替这里的部件几何命中。
     */
    @Nullable
    public SubPartRayHit findSubPartHit(RayQueryContext query) {
        VehicleCore core = vehicleCore;
        if (query == null || core == null || !isPickable()) return null;
        return query.nearestSubPartHitForVehicle(core, query.filter());
    }

    /**
     * 检查指定线段是否无遮挡地直接命中本载具的有效 HitBox。
     * Jade 使用此判据，避免仅因载具粗筛 AABB 被选中就显示实体信息。
     */
    @Nullable
    public SubPartRayHit findDirectSubPartHit(@Nullable Entity source, Vec3 start, Vec3 end) {
        VehicleCore core = vehicleCore;
        Vec3 direction = end.subtract(start);
        if (core == null || !ObjectManager.canInteractWithVehicle(core)
                || direction.lengthSqr() < 1.0e-8) return null;

        Vec3 rayEnd = end.add(direction.normalize().scale(0.05));
        RayHit hit = RayQueryContext.begin(level(), source, start, rayEnd, null)
                .withTerrain()
                .nearestHit();
        if (!(hit instanceof SubPartRayHit subPartHit)
                || !belongsTo(core, subPartHit.subPart())
                || !subPartHit.hitBox().isActive()) return null;
        return subPartHit;
    }

    @Override
    public boolean isPickable() {
        VehicleCore core = vehicleCore;
        return core != null && !isRemoved() && ObjectManager.canInteractWithVehicle(core);
    }

    @Override
    public boolean canBeHitByProjectile() {
        return isPickable();
    }

    @Override
    public boolean canCollideWith(@NotNull net.minecraft.world.entity.Entity entity) {
        return false;
    }

    /** 仅允许活跃载具代理进入原版攻击目标判定。 */
    @Override
    public boolean isAttackable() {
        return isPickable();
    }

    /** 仅允许活跃载具代理成为原版生物的敌对目标候选。 */
    @Override
    public boolean canBeSeenAsEnemy() {
        return isPickable();
    }

    @Override
    public boolean isAlwaysTicking() {
        return vehicleCore != null && ObjectManager.isVehicleRegistered(vehicleCore);
    }

    @Override
    protected AABB makeBoundingBox() {
        VehicleCore core = vehicleCore;
        AABB bounds = core == null ? null : core.getActorBounds();
        return bounds == null ? super.makeBoundingBox() : bounds;
    }

    @Override
    public boolean shouldCreateDefaultPhysicsBody() {
        return false;
    }

    @Override
    public @NotNull PhysicsLevel getPhysicsLevel() {
        return SparkLevel.getPhysicsLevel(level());
    }

    @Override
    public Iterable<ItemStack> getArmorSlots() {
        return List.of();
    }

    @Override
    public ItemStack getItemBySlot(EquipmentSlot slot) {
        return ItemStack.EMPTY;
    }

    @Override
    public void setItemSlot(EquipmentSlot slot, ItemStack stack) {
    }

    @Override
    public HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
    }

    @Override
    public @NotNull Component getName() {
        return vehicleCore == null ? super.getName() : Component.literal(vehicleCore.getAssemblyName());
    }

    @Override
    public void writeSpawnData(RegistryFriendlyByteBuf buffer) {
        if (vehicleUuid == null) throw new IllegalStateException("MMVehicleEntity 缺少 VehicleCore UUID");
        buffer.writeUUID(vehicleUuid);
    }

    @Override
    public void readSpawnData(RegistryFriendlyByteBuf buffer) {
        vehicleUuid = buffer.readUUID();
        tryBindVehicle();
    }
}
