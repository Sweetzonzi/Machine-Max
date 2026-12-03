package io.github.sweetzonzi.machine_max.common.entity;

import cn.solarmoon.spark_core.EntityPatch;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.registry.MMEntities;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.entity.IEntityWithComplexSpawn;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * {@link VehicleCore} 在 Minecraft 实体系统中的 LivingEntity 身份代理；载具耐久与物理状态仍由核心持有。
 */
public final class MMVehicleEntity extends LivingEntity implements IEntityWithComplexSpawn, EntityPatch {
    @Nullable
    private UUID vehicleUuid;
    @Nullable
    private VehicleCore vehicleCore;

    public MMVehicleEntity(EntityType<? extends LivingEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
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

    @Override
    public boolean hurt(@NotNull net.minecraft.world.damagesource.DamageSource source, float amount) {
        // 载具级伤害路由将在后续迁移阶段接入。
        return false;
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean canBeHitByProjectile() {
        return false;
    }

    @Override
    public boolean isAttackable() {
        return false;
    }

    @Override
    public boolean canBeSeenAsEnemy() {
        return false;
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
