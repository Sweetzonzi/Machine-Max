package io.github.sweetzonzi.machine_max.common.entity;

import cn.solarmoon.spark_core.EntityPatch;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.collision.PhysicsCollisionListener;
import com.jme3.bullet.objects.PhysicsGhostObject;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageHandler;
import io.github.sweetzonzi.ballistics_framework.api.BFHurtTarget;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ExternalPenetration;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSwitchHelper;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.registry.MMEntities;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.mixin_interface.IProjectileMixin;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.util.mechanic.MassUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.entity.vehicle.DismountHelper;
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
 * <p>
 * 位置权威只有一处：载具核心的物理模拟。代理每 tick 把核心位置、当前血量与上限、以及由核心速度换算到
 * 原版单位的速度发布到同步状态上，除此之外不接受任何位移来源——{@link #move} 对所有移动类型都不积分，
 * {@link #lerpTo} 在已绑定时不登记原版插值目标。这两条一起保证代理不会被原版移动、追踪包或插值摆离核心。
 * 代理速度只是供原版读取的镜像（格/游戏 tick），第三方写入不会写回核心；要推动真实载具，应调用载具的
 * 物理力或冲量入口。
 */
public final class MMVehicleEntity extends LivingEntity implements IEntityWithComplexSpawn, EntityPatch, IPhysicalEntity {
    private static final float ARROW_PENETRATION_BONUS_PER_LEVEL = 0.15f;

    private record ResolvedSourceHit(SubPartRayHit hit, Vec3 direction) {
    }

    /** 一条下车搜索通道。 */
    private record SearchPass(String name, String locator, Vec3 center, List<Vec3> ring,
                              boolean useFloorY, boolean tolerant, boolean allowNoFloor,
                              boolean snapToBlockCenterXZ) {
    }

    private static final List<Vec3> RING_NARROW = buildRingOffsets(0.5);
    private static final List<Vec3> RING_MEDIUM = buildRingOffsets(0.5, 1.0);
    private static final List<Vec3> RING_WIDE = buildRingOffsets(0.5, 1.0, 1.5, 2.0);
    private static final float PENETRATION_EPSILON = 0.02f;
    private static final double CANDIDATE_DEDUP_DISTANCE = 0.25;
    private static final int MAX_LIFT = 2;
    private static final int RING_DIRECTIONS = 8;

    @Nullable
    private UUID vehicleUuid;
    @Nullable
    private volatile VehicleCore vehicleCore;
    @Nullable
    private SeatSubsystem pendingMountSeat;
    @Nullable
    private LivingEntity pendingMountPassenger;
    @Nullable
    private PhysicsGhostObject testGhost;
    @Nullable
    private String lastDismountRejectReason;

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

    /**
     * 双端主线程。浮箱载具的水线由客户端采样，代理仅保留入水游戏事件，
     * 避免按整车包围盒重复播放落水声和粒子。其余实体使用原版入水行为。
     */
    @Override
    protected void doWaterSplashEffect() {
        if (vehicleCore != null) {
            for (RegularPart part : vehicleCore.partMap.values()) {
                for (SubPart sub : part.subParts.values()) {
                    if (sub.attr.getBuoyancyGeometry().pointCount() == 0) continue;
                    gameEvent(GameEvent.SPLASH);
                    return;
                }
            }
        }
        super.doWaterSplashEffect();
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

    /**
     * 阻止耐久为 0 的载具代理进入原版死亡倒计时。
     * <p>
     * 载具耐久归零时 {@link VehicleCore} 仍然登记在 {@link ObjectManager} 中，代理也按核心状态继续存在；
     * 但 {@link #syncVehicleState()} 每 tick 把核心的 0 血量写进实体生命值，使
     * {@link LivingEntity#isDeadOrDying()} 恒为 true。原版 {@link LivingEntity#tickDeath()} 会在
     * {@code deathTime} 到 20 时广播实体事件 60（客户端生成 20 个 {@code ParticleTypes.POOF}）并
     * {@code remove(KILLED)} 移除代理；{@link VehicleCore#maintainActorEntity()} 下一 tick 又会补建一个
     * 同样 0 血的代理，于是形成每 20 tick 一次的烟雾循环，并顺带在每次移除时把乘员弹出。
     * 代理的生命周期由载具核心维护：代理已绑定且核心未移除时不推进原版死亡倒计时；代理尚未绑定或
     * 核心已被移除时，直接以 {@code KILLED} 移除代理，交由原版移除流程清理。
     */
    @Override
    protected void tickDeath() {
        if (vehicleCore == null || vehicleCore.isRemoved()) this.remove(RemovalReason.KILLED);
    }

    /**
     * 阻止载具代理把所有原版位移积分进坐标。
     * <p>
     * 位置权威是 {@link VehicleCore} 的物理模拟：代理的坐标只由 {@link #syncVehicleState()} 经 {@code setPos}
     * 写入，不从这里反向影响核心。{@code noPhysics} 只跳过碰撞、{@code setNoGravity} 只关闭重力，两者都不禁止
     * 位移积分，因此这一层必须显式拦下。速度镜像仍照常发布，原版读取速度的路径（追踪、声音、渲染插值）不受影响。
     *
     * @param type 原版移动类型；本方法不区分，全部忽略
     * @param movement 本次请求的位移量，单位格；本方法不读取也不保留
     */
    @Override
    public void move(@NotNull MoverType type, @NotNull Vec3 movement) {
        // 有意为空：任何 MoverType 都不改变代理坐标，也不向核心转发位移。
    }

    /**
     * 阻止绑定后的原版位置插值。
     * <p>
     * 1.21.1 的 {@code LivingEntity#lerpTo} 只保存目标与步数，随后由原版 tick 里的
     * {@code lerpPositionAndRotationStep} 直接 {@code setPos}，绕过 {@link #move}。因此已绑定的代理既不登记
     * 新的插值目标，也清掉绑定前可能积压的步数；未绑定时保留原版行为，生成位置仍按原版铺开。
     *
     * @param x 目标 X 坐标
     * @param y 目标 Y 坐标
     * @param z 目标 Z 坐标
     * @param yRot 目标偏航角（度）
     * @param xRot 目标俯仰角（度）
     * @param steps 原版插值步数；绑定后不再使用
     */
    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
        if (vehicleCore != null) {
            lerpSteps = 0;
            lerpHeadSteps = 0;
            return;
        }
        super.lerpTo(x, y, z, yRot, xRot, steps);
    }

    /** 将代理位置、生命值和生命上限直接同步为载具核心的当前状态。 */
    private void syncVehicleState() {
        VehicleCore core = vehicleCore;
        if (core == null || core.isRemoved) return;
        setPos(core.getPosition());
        // 发布原版单位（格/游戏 tick）的速度镜像；非有限的核心速度镜像为零，避免把 NaN 灌进原版。
        Vec3 velocity = core.getVelocity();
        setDeltaMovement(Double.isFinite(velocity.x) && Double.isFinite(velocity.y) && Double.isFinite(velocity.z)
                ? velocity.scale(1.0 / 20.0) : Vec3.ZERO);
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
        // 绑定前由原版追踪包积压的插值必须在这里丢掉，否则第一次 tick 会把代理摆到旧目标上。
        lerpSteps = 0;
        lerpHeadSteps = 0;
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

    /** 座位指定挂载入口：让原版挂载回调在骑乘关系建立时提交该座位。 */
    public boolean mountPassenger(LivingEntity passenger, SeatSubsystem seat) {
        VehicleCore core = vehicleCore;
        if (core == null || seat == null || !core.getAllSeats().contains(seat)
                || (seat.passenger != passenger && !seat.isAvailable())) return false;
        if (passenger.getVehicle() == this) return seat.passenger == passenger;

        pendingMountPassenger = passenger;
        pendingMountSeat = seat;
        try {
            boolean mounted = passenger.startRiding(this, true);
            return mounted && passenger.getVehicle() == this && seat.passenger == passenger;
        } finally {
            pendingMountPassenger = null;
            pendingMountSeat = null;
        }
    }

    /** 代理只接受能映射到空闲 Machine-Max 座位的 LivingEntity 乘客。 */
    @Override
    public boolean canAddPassenger(@NotNull Entity passenger) {
        if (!(passenger instanceof LivingEntity living) || isRemoved()) return false;
        if (level().isClientSide()) return true;
        if (vehicleCore == null) return false;
        if (pendingMountPassenger == living && pendingMountSeat != null) {
            return vehicleCore.getAllSeats().contains(pendingMountSeat)
                    && (pendingMountSeat.passenger == living || pendingMountSeat.isAvailable());
        }
        return vehicleCore.getAllSeats().stream().anyMatch(SeatSubsystem::isAvailable);
    }

    /** 原版实体直接尝试骑乘时占用结构顺序中的首个空座。 */
    @Override
    protected void addPassenger(@NotNull Entity passenger) {
        if (!(passenger instanceof LivingEntity living)) return;
        if (level().isClientSide()) {
            super.addPassenger(passenger);
            return;
        }
        if (vehicleCore == null) return;
        SeatSubsystem seat = pendingMountPassenger == living ? pendingMountSeat
                : vehicleCore.getAllSeats().stream().filter(SeatSubsystem::isAvailable).findFirst().orElse(null);
        if (seat == null || (seat.passenger != living && !seat.isAvailable())) return;

        super.addPassenger(passenger);
        if (!seat.attachFromVehicle(living)) living.stopRiding();
    }

    /** 原版下车或换乘完成后，按乘员身份清理对应座位。 */
    @Override
    protected void removePassenger(@NotNull Entity passenger) {
        super.removePassenger(passenger);
        if (!(passenger instanceof LivingEntity living) || vehicleCore == null) return;
        SeatSubsystem seat = findOccupiedSeat(living);
        // 服务端 LivingEntity 会在此回调之后查询下车点；保留座位身份直到查询完成。
        // 客户端由座位在乘员列表重建后确认离座。服务端已离开世界的实体无需等待下车点查询。
        if (seat != null && (level().isClientSide() || living.isRemoved())) {
            seat.onVehiclePassengerRemoved(living);
        }
    }

    @Override
    protected Vec3 getPassengerAttachmentPoint(@NotNull Entity entity, @NotNull EntityDimensions dimensions,
                                               float partialTick) {
        if (entity instanceof LivingEntity living) {
            SeatSubsystem seat = null;
            if (living instanceof IEntityMixin mixin
                    && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem controlledSeat
                    && controlledSeat.getVehicleCore() == vehicleCore) {
                seat = controlledSeat;
            }
            if (seat == null) seat = findOccupiedSeat(living);
            if (seat == null || seat.getSubPart() == null) return Vec3.ZERO;
            Vec3 seatWorldPosition = SparkMathKt.toVec3(seat.getSeatPointWorldTransform().getTranslation());
            return seatWorldPosition.subtract(position());
        }
        return Vec3.ZERO;
    }

    @Override
    public void onPassengerTurned(@NotNull Entity entityToUpdate) {
        if (entityToUpdate instanceof LivingEntity living && living instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem) {
            float bodyRotation = Mth.wrapDegrees(living.getYRot() - getYRot() + 180.0f);
            living.setYBodyRot(bodyRotation);
            living.yHeadRotO = bodyRotation;
            living.setYHeadRot(bodyRotation);
        }
    }

    /** 按当前座位的 locator、上车点缓存和盲撒通道寻找可站立的下车位置。 */
    @Override
    public @NotNull Vec3 getDismountLocationForPassenger(@NotNull LivingEntity passenger) {
        SeatSubsystem seat = findOccupiedSeat(passenger);
        if (SeatSwitchHelper.isSwitching(passenger)) {
            finishPassengerDismount(passenger, seat);
            return passenger.position();
        }
        if (vehicleCore == null) return super.getDismountLocationForPassenger(passenger);

        List<Pose> poses = passenger.getDismountPoses();
        List<Vec3> tried = new ArrayList<>();
        for (SearchPass pass : buildDismountPasses(passenger, seat)) {
            for (int lift = 0; lift <= MAX_LIFT; lift++) {
                String rejectReason = null;
                for (Vec3 ringOffset : pass.ring()) {
                    Vec3 candidate = resolveDismountPoint(pass, ringOffset, lift);
                    if (candidate == null) {
                        rejectReason = "no_floor";
                        continue;
                    }
                    if (isDuplicateCandidate(tried, candidate)) continue;
                    tried.add(candidate);
                    for (Pose pose : poses) {
                        if (isDismountLocationValid(candidate, passenger, pose, pass.tolerant())) {
                            finishPassengerDismount(passenger, seat);
                            return candidate;
                        }
                    }
                    rejectReason = lastDismountRejectReason;
                }
                if (rejectReason != null) {
                    MachineMax.LOGGER.debug("dismount pass={} locator={} lift={} reason={}",
                            pass.name(), pass.locator() == null ? "" : pass.locator(), lift, rejectReason);
                }
            }
        }
        Vec3 fallback = super.getDismountLocationForPassenger(passenger);
        finishPassengerDismount(passenger, seat);
        return fallback;
    }

    /** 按结构顺序生成各座位的下车搜索通道。 */
    private List<SearchPass> buildDismountPasses(LivingEntity passenger, @Nullable SeatSubsystem seat) {
        List<SearchPass> passes = new ArrayList<>();
        SubPart host = seat == null ? null : seat.getSubPart();
        if (host != null) {
            for (String locatorName : seat.getAttr().getDismountLocators()) {
                if (!host.hasLocator(locatorName)) {
                    MachineMax.LOGGER.warn("零件 {} 的座位 {} 声明了下车 locator {}，但模型中不存在该 locator，已跳过",
                            host.name, seat.getName(), locatorName);
                    continue;
                }
                Vec3 center = SparkMathKt.toVec3(host.getLocatorWorldPos(locatorName));
                passes.add(new SearchPass("P1", locatorName, center, RING_NARROW, false, true, false, false));
                passes.add(new SearchPass("P2", locatorName, center, RING_NARROW, true, true, false, false));
            }
            Vector3f boardingOffset = seat.getBoardingLocalOffset();
            if (boardingOffset != null && host.body != null) {
                Vec3 center = SparkMathKt.toVec3(MMMath.relPointWorldPos(boardingOffset, host.body));
                passes.add(new SearchPass("P3", null, center, RING_MEDIUM, false, true, false, false));
            }
        }
        passes.add(new SearchPass("P4", null, passenger.getPosition(1), RING_WIDE, true, false, true, true));
        return passes;
    }

    /** 将水平偏移与抬升量解析为下车候选点。 */
    private Vec3 resolveDismountPoint(SearchPass pass, Vec3 ringOffset, int lift) {
        double x = pass.center().x + ringOffset.x;
        double z = pass.center().z + ringOffset.z;
        if (!pass.useFloorY()) return new Vec3(x, pass.center().y + lift, z);
        BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos(x, pass.center().y, z);
        double floorHeight = level().getBlockFloorHeight(mutablePos);
        if (!DismountHelper.isBlockFloorValid(floorHeight)) {
            return pass.allowNoFloor() ? new Vec3(x, pass.center().y + lift, z) : null;
        }
        if (pass.snapToBlockCenterXZ()) return Vec3.upFromBottomCenterOf(mutablePos, floorHeight).add(0, lift, 0);
        return new Vec3(x, mutablePos.getY() + floorHeight + lift, z);
    }

    /** 检查候选位置是否可通行且不与任何载具刚体深度重叠。 */
    private boolean isDismountLocationValid(Vec3 position, LivingEntity passenger, Pose pose, boolean tolerant) {
        AABB aabb = passenger.getLocalBoundsForPose(pose);
        if (!DismountHelper.canDismountTo(level(), passenger, aabb.move(position))) {
            lastDismountRejectReason = "terrain_blocked";
            return false;
        }
        PhysicsGhostObject ghost = getOrCreateTestGhost(aabb);
        Vec3 center = position.add(0, aabb.getYsize() * 0.5, 0);
        ghost.setPhysicsLocation(PhysicsHelperKt.toBVector3f(center));
        boolean blocked = tolerant ? hasDeeperThan(ghost, PENETRATION_EPSILON)
                : snapshotContactTest(ghost, null) != 0;
        if (blocked) lastDismountRejectReason = "body_contact";
        return !blocked;
    }

    /**
     * 按乘客包围盒配置接触查询探针。探针不入世，避免被其他快照查询命中。
     *
     * @param aabb 乘客当前姿势的局部包围盒，单位为方块
     * @return 可复用的探针，调用方在查询前设置其位置
     */
    private PhysicsGhostObject getOrCreateTestGhost(AABB aabb) {
        if (testGhost == null) {
            testGhost = new PhysicsGhostObject(new BoxCollisionShape(1, 1, 1));
            testGhost.setCollisionGroup(CollisionGroups.PAWN);
            testGhost.setCollideWithGroups(CollisionGroups.PHYSICS_BODY);
        }
        testGhost.setCollisionShape(new BoxCollisionShape((float) (aabb.getXsize() * 0.5),
                (float) (aabb.getYsize() * 0.5), (float) (aabb.getZsize() * 0.5)));
        return testGhost;
    }

    private int snapshotContactTest(PhysicsGhostObject ghost, @Nullable PhysicsCollisionListener listener) {
        return getPhysicsLevel().getWorld().getWorldSnapshot().contactTest(ghost, listener);
    }

    private boolean hasDeeperThan(PhysicsGhostObject ghost, float threshold) {
        boolean[] deep = {false};
        snapshotContactTest(ghost, event -> {
            if (event.getDistance1() < -threshold) deep[0] = true;
        });
        return deep[0];
    }

    private boolean isDuplicateCandidate(List<Vec3> tried, Vec3 candidate) {
        double thresholdSqr = CANDIDATE_DEDUP_DISTANCE * CANDIDATE_DEDUP_DISTANCE;
        return tried.stream().anyMatch(previous -> previous.distanceToSqr(candidate) < thresholdSqr);
    }

    /** 下车位置已确定后再清除座位，避免提前丢失 locator 锚点。 */
    private void finishPassengerDismount(LivingEntity passenger, @Nullable SeatSubsystem seat) {
        if (passenger.getVehicle() != this && seat != null) seat.onVehiclePassengerRemoved(passenger);
    }

    /** 下车回调中按乘员身份查找座位，不依赖可能已清除的控制器绑定。 */
    @Nullable
    private SeatSubsystem findOccupiedSeat(LivingEntity passenger) {
        VehicleCore core = vehicleCore;
        if (core == null) return null;
        if (passenger instanceof IEntityMixin mixin
                && mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem controlledSeat
                && controlledSeat.getVehicleCore() == core
                && (controlledSeat.passenger == passenger || controlledSeat.getPassengerId() == passenger.getId())) {
            return controlledSeat;
        }
        for (SeatSubsystem seat : core.getAllSeats()) {
            if (seat.passenger == passenger) return seat;
        }
        for (SeatSubsystem seat : core.getAllSeats()) {
            if (seat.getPassengerId() == passenger.getId()) return seat;
        }
        return null;
    }

    private static List<Vec3> buildRingOffsets(double... radii) {
        List<Vec3> offsets = new ArrayList<>();
        offsets.add(Vec3.ZERO);
        for (double radius : radii) {
            for (int i = 0; i < RING_DIRECTIONS; i++) {
                double angle = 2 * Math.PI * i / RING_DIRECTIONS;
                offsets.add(new Vec3(radius * Math.cos(angle), 0, radius * Math.sin(angle)));
            }
        }
        return List.copyOf(offsets);
    }

    /**
     * 移除载具实体并解除与装配体的绑定，释放缓存的下车探针引用。
     *
     * @param reason 原版实体移除原因
     */
    @Override
    public void remove(RemovalReason reason) {
        VehicleCore core = vehicleCore;
        vehicleCore = null;
        if (core != null) core.clearActorEntity(this);
        super.remove(reason);
        testGhost = null;
    }

    /** 将载具代理收到的原版伤害解析为部件命中并交给现有结算。 */
    @Override
    public boolean hurt(@NotNull DamageSource source, float amount) {
        if (isInvulnerableTo(source)) return false;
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

    /**
     * 主线程消费碰撞阶段记录的精确命中几何。仅在从伤害推算穿深时应用箭矢穿透等级，
     * 外部弹道上下文保留自身穿深。原版穿透箭只在装甲击穿且伤害被接受时继续飞行。
     *
     * @param vehicle 当前载具
     * @param source 投射物伤害来源
     * @param amount 原版伤害量，单位为生命值
     * @param projectile 实际发起命中的投射物
     * @return 几何失效或未造成伤害时返回 false，穿透箭被装甲阻挡或跳弹时也返回 false
     */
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
            int pierceLevel = projectile instanceof AbstractArrow arrow ? arrow.getPierceLevel() : 0;
            // 穿透附魔只放大本次折算的穿深，伤害和冲量取原始伤害量。
            float penetration = ExternalPenetration.fromSource(source, amount);
            if (pierceLevel > 0) penetration *= 1f + ARROW_PENETRATION_BONUS_PER_LEVEL * pierceLevel;
            context = createContext(source, amount, penetration, relativeVelocity, point, normal);
            context.extensions().set(MMDamageExtensions.HIT_BOX, hitBox);
            if (pierceLevel > 0) {
                // 未击穿也可能造成钝伤。复用本次结算结果，避免重掷跳弹概率。
                var impact = new BFDamageHandler() {
                    boolean penetrated;

                    /** {@inheritDoc} */
                    @Override
                    public void onPenetrated(BFHurtTarget target, BFDamageContext ctx) {
                        penetrated = true;
                    }
                };
                return BFDamageApi.hurt(subPart, context.withHandler(impact)) > 0 && impact.penetrated;
            }
        }
        return BFDamageApi.hurt(subPart, context) > 0;
    }

    /**
     * 主线程按对爆心可见的命中框均分原版爆炸伤害，再用每框的伤害份额折算穿深。
     *
     * @param vehicle 受击载具
     * @param source 原版爆炸伤害来源
     * @param amount 分配给整车的基础伤害，单位为生命值
     * @param origin 爆心世界坐标，单位为格
     * @return 至少一个命中框接受伤害时返回 true
     */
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
        float penetration = ExternalPenetration.fromSource(source, perHitBoxDamage);
        boolean damaged = false;
        for (SubPartRayHit hit : directHits) {
            if (!belongsTo(vehicle, hit.subPart())) continue;
            Vec3 direction = hit.point().subtract(origin).normalize();
            Vec3 normal = hit.normal();
            if (normal.dot(direction) > 0) normal = normal.scale(-1);
            BFDamageContext hitContext = createContext(source, perHitBoxDamage, penetration,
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

    /**
     * 主线程将来源射线的命中送入 BF 管线。已有上下文只补齐缺少的命中框。
     *
     * @param source 本次伤害来源
     * @param amount 外部命中的基础伤害，单位为生命值
     * @param hit 射线命中的子零件及接触几何
     * @param direction 从来源指向目标的单位向量
     * @return 命中产生正伤害时返回 true
     */
    private boolean hurtHit(DamageSource source, float amount, SubPartRayHit hit, Vec3 direction) {
        BFDamageContext context = BFDamageApi.getContextFor(this);
        if (context != null) {
            if (context.extensions().get(MMDamageExtensions.HIT_BOX) == null) {
                context.extensions().set(MMDamageExtensions.HIT_BOX, hit.hitBox());
            }
        } else {
            context = createContext(source, amount, ExternalPenetration.fromSource(source, amount),
                    direction, hit.point(), hit.normal());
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

    /**
     * 主线程分流缺少弹道上下文的乘员伤害。遮挡部件按本次转入的伤害和来源标签折算穿深。
     *
     * <ul>
     *   <li>同车乘员互伤直接放行（返回 {@code false}）；</li>
     *   <li>无方向来源（溺水、饥饿、效果跳伤、虚空、摔落、火焰等）不路由（返回 {@code false}）；</li>
     *   <li>密闭座（{@code block_damage = true}）将整笔伤害无条件转嫁给座位所在子零件并返回 {@code true}；</li>
     *   <li>敞篷座（{@code block_damage = false}）从来源位置向 {@link SeatedPassengerBounds#occlusionTargetPoint}
     *       发射仅查物理刚体的射线，跳过非本车与绑定在本座位上的命中箱；首个挡路命中箱吃下伤害并返回 {@code true}，
     *       否则返回 {@code false} 由乘员承受。</li>
     * </ul>
     *
     * @param passenger 受击乘员
     * @param seat 乘员所在座位，未找到时为 null
     * @param source 外部伤害来源
     * @param amount 乘员收到的基础伤害，单位为生命值
     * @return 由本车遮挡时返回 true 并阻止乘员受伤，包括装甲完全挡住伤害的情况
     */
    public boolean shieldPassenger(@NotNull LivingEntity passenger,
                                   @Nullable SeatSubsystem seat,
                                   @NotNull DamageSource source,
                                   float amount) {
        VehicleCore vehicle = vehicleCore;
        if (vehicle == null || !ObjectManager.canInteractWithVehicle(vehicle)) return false;
        SubPart seatSubPart = seat == null ? null : seat.getSubPart();
        if (!belongsTo(vehicle, seatSubPart)) return false;
        if (source.getEntity() != null && source.getEntity().getVehicle() == this) return false;

        Vec3 origin = damageOrigin(source);
        if (origin == null) return false;

        if (seat.attr.staticAttribute.blockDamage) {
            hurtWithoutRayTest(seatSubPart, source, amount);
            return true;
        }

        Vec3 targetPoint = SeatedPassengerBounds.occlusionTargetPoint(passenger, seat);
        if (targetPoint == null) targetPoint = passenger.getBoundingBox().getCenter();
        if (origin.distanceToSqr(targetPoint) < 1.0e-8) return false;

        RayQueryContext query = RayQueryContext.begin(level(), source.getDirectEntity(), origin, targetPoint, null);
        SubPartRayHit blocker = null;
        for (RayHit hit : query.hits()) {
            if (hit instanceof SubPartRayHit partHit
                    && belongsTo(vehicle, partHit.subPart())
                    && partHit.hitBox().isActive()
                    && partHit.hitBox().getSubsystem() != seat) {
                blocker = partHit;
                break;
            }
        }
        if (blocker == null) return false;

        Vec3 direction = targetPoint.subtract(origin).normalize();
        Vec3 normal = blocker.normal();
        if (normal.dot(direction) > 0) normal = normal.scale(-1);
        BFDamageContext context = createContext(source, amount, ExternalPenetration.fromSource(source, amount),
                direction, blocker.point(), normal);
        context.extensions().set(MMDamageExtensions.HIT_BOX, blocker.hitBox());
        BFDamageApi.hurt(blocker.subPart(), context);
        return true;
    }

    /** 读取伤害来源位置；未显式携带时按 directEntity → causingEntity 取位置（生物取眼位）。 */
    @Nullable
    private static Vec3 damageOrigin(DamageSource source) {
        Vec3 sourcePosition = source.getSourcePosition();
        if (sourcePosition != null) return sourcePosition;
        Entity directEntity = source.getDirectEntity();
        if (directEntity != null) {
            return directEntity instanceof LivingEntity living ? living.getEyePosition() : directEntity.position();
        }
        Entity causingEntity = source.getEntity();
        if (causingEntity != null) {
            return causingEntity instanceof LivingEntity living ? living.getEyePosition() : causingEntity.position();
        }
        return null;
    }

    /** 读取爆炸专用位置；普通 DamageSource 未显式携带位置时退回直接实体或来源实体位置。 */
    @Nullable
    private Vec3 explosionOrigin(DamageSource source) {
        return damageOrigin(source);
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
    public AABB makeBoundingBox() {
        VehicleCore core = vehicleCore;
        AABB bounds = core == null ? null : core.getActorBounds();
        return bounds == null ? super.makeBoundingBox() : bounds;
    }

    /**
     * 返回载具核心位置的 Y 坐标，作为代理的“眼位”。
     * <p>
     * 代理没有真实头部；原版 AI 的观察目标与视线检测读取目标的 {@code getEyeY()}，生物近战的
     * 伤害射线又沿其头部朝向，因此也间接受这里影响。实体类型上的固定眼高落在车顶之上，生物贴近
     * 车体挥击时射线会从车体上方掠过，无法命中任何 {@code HitBox}。这里改用载具核心位置的高度，
     * 使观察目标与伤害射线落回车体内部。
     * <p>
     * 原版把 {@code getEyeHeight()} 与 {@code getEyePosition(float)} 声明为 final，代理只能覆写
     * 本方法；AI 观察与视线检测读取的正是这里。该值同时参与原版的眼位流体判定：眼位降低后，
     * 半潜水载具的代理眼位可能进入水中，溺水 tick 会经 {@link #hurt} 作用于零件。
     * <p>
     * 调用线程：主线程（与实体 tick 同线程）。核心位置由 {@link #syncVehicleState()} 每 tick
     * 刷新，这里只读缓存值，不遍历子零件。
     *
     * @return 核心位置的 Y 坐标；核心尚未绑定时退回原版眼位
     */
    @Override
    public double getEyeY() {
        return vehicleCenterY();
    }

    /**
     * 计算代理眼位的 Y 坐标；未绑定核心时保持原版眼高。
     *
     * @return 已绑定时为核心位置 Y，否则为 {@code getY() + 原版眼高}
     */
    private double vehicleCenterY() {
        VehicleCore core = vehicleCore;
        if (core == null) return getY() + super.getEyeHeight();
        return core.getPosition().y;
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
    public @NotNull Iterable<ItemStack> getArmorSlots() {
        return List.of();
    }

    @Override
    public @NotNull ItemStack getItemBySlot(@NotNull EquipmentSlot slot) {
        return ItemStack.EMPTY;
    }

    @Override
    public void setItemSlot(@NotNull EquipmentSlot slot, @NotNull ItemStack stack) {
    }

    @Override
    public @NotNull HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
    }

    @Override
    public double getPhysicalMass() {
        VehicleCore core = this.vehicleCore;
        if (core != null) {
            float totalMass = core.getTotalMass();
            if (Float.isFinite(totalMass) && totalMass > 0f) {
                return totalMass;
            }
        }
        return MassUtil.estimateMassFromBounds(this);
    }

    @Override
    public double getSeatExtraMass() {
        return 0.0;
    }

    @Override
    public boolean handlePhysicalImpulse(double impulse, Vec3 direction) {
        return true;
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
