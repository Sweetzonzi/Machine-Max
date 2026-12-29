package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OLocator;
import cn.solarmoon.spark_core.particle.common.IParticleAnchor;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.sound.ISoundSpreader;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBeltSpec;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.explosion.CookoffComposition;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.ray.ConnectorRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.InteractBoxRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.Signal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.LauncherSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.BarrelModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.BreechModuleAttr;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.common.registry.MMEntityDataSerializers;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileTablePayload;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import lombok.Getter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;

/** 管负责瞄准、射速预算与扣弹提交，供弹、库存和客户端表现分别持有自己的状态。 */
public class LauncherSubsystem extends ModularSubsystem implements IAmmoConsumer, ISoundSpreader, IParticleAnchor {

    public final LauncherSubsystemAttr attr;

    /** 仅由物理线程维护、相对当前 locator 朝向记录的修正偏角。 */
    private final LauncherAimCorrection aimCorrection = new LauncherAimCorrection();

    /** 物理线程在动画混合后单点采样的炮口局部位姿（相对宿主 SubPart 刚体）；后代无动画增量时为 null。 */
    @Getter(lombok.AccessLevel.NONE)
    @Nullable
    private volatile Transform animatedMuzzleLocal;
    /** 物理线程私有缓存：上次解析到的炮口定位器与从定位器到 start_bone 的骨骼链。 */
    @Getter(lombok.AccessLevel.NONE)
    @Nullable
    private OLocator sampledMuzzleLocator;
    @Getter(lombok.AccessLevel.NONE)
    private List<OBone> sampledMuzzleBones = List.of();

    /** 最近一次物理步发布的世界空间出射方向，供射线查询、落点判定与主线程取样。 */
    @Nullable
    private volatile MuzzlePose publishedPose;
    /** 主线程完成各站仲裁后，一次发布连续跟瞄来源。外部直连只提供固定世界点。 */
    private record AimSource(@Nullable WeaponControllerSubsystem station, @Nullable Vec3 direct, boolean logical) {
        Vec3 point() {
            return station == null ? direct : station.getExecutionTarget();
        }
    }

    @Getter(lombok.AccessLevel.NONE)
    private volatile AimSource aimSource;
    /** 客户端主线程按物理快照周期保存的上一/当前出射方向，仅用于渲染插值。 */
    @Nullable
    private volatile FireDirectionSample fireDirectionSample;

    private record FireDirectionSample(Vec3 previous, Vec3 current) {}

    /**
     * 服务端最近一次真实出膛的只读记录，便于对照散布前中心线与扣弹时的指令。
     * 坐标单位为格，方向为世界单位向量，射手 ID 为 -1 时无归属。
     */
    public record Discharge(Vec3 muzzle, Vec3 direction, Vec3 target, Vec3 execution, int shooterId, long physicsTick) {}

    @Nullable private volatile Discharge lastDischarge;

    /** 主线程读取物理步已完成的最近一次发射，未开火时为空。 */
    @Nullable
    public Discharge getLastDischarge() {
        return lastDischarge;
    }

    // ——— 射速相位（整数子 tick 单位） ———

    /**
     * 本管的射速相位与防连点冷却。
     * <p>
     * 调度只依赖实际执行的业务 tick，不含绝对时刻；周期来自炮闩射速，随模块受损或升级按新周期
     * 结算当轮。相位、冷却与连射标记各自独立，见 {@link FirePhase}。
     * <p>
     * <b>调用线程：</b>仅主线程（{@link #tickFiring()} 内部推进）。
     */
    private final FirePhase firePhase = new FirePhase();
    @Nullable private final LauncherRecoil recoil;

    /** 主线程读取逻辑后坐的整发序号。客户端返回已确认值，未配置逻辑后坐的管返回 0。 */
    public long getShotIndex() {
        return recoil == null ? 0 : recoil.shotIndex();
    }

    /**
     * 待物理线程发射的弹药类型队列。
     * <p>
     * <b>生产者：</b>主线程 tickFiring（弹药消费循环）。<br>
     * <b>消费者：</b>物理线程 {@link #onPrePhysicsTick()}（{@link #fireSingle(PendingFire)}）。<br>
     * 使用 {@link ConcurrentLinkedQueue} 保证无锁安全。
     */
    private final ConcurrentLinkedQueue<PendingFire> pendingFires = new ConcurrentLinkedQueue<>();
    /** 仅保留物理步需要的引用。方向在逻辑模式是退化时的世界方向，否则是已到达的局部角。 */
    private record PendingFire(BallisticProjectileType round, Entity shooter, Vec3 target, Vec3 execution,
                               Vec3 direction, boolean logical, @Nullable WeaponRecoil station, Vec2 kick,
                               @Nullable Target tracked, @Nullable Vec3 initialPoint, long targetBatch) {}

    // ——— 指令制导弹的目标推送（物理线程内闭环） ———

    /**
     * 本发射器打出的制导弹 objId 列表。
     * <p>
     * <b>仅物理线程访问</b>：{@link #fireSingle} 登记，{@link #updateGuidedTargets()} 剔除消亡条目；
     * 两处都在本管的物理步内执行，故用普通 ArrayList 即可，无需加锁。
     */
    private final List<Integer> guidedObjIds = new ArrayList<>();

    /**
     * 本管在物理步开始时从获得控制权的武器站读取制导目标。
     * <p>
     * 目标是一个<b>世界坐标点</b>而非实体，可能每物理步移动；{@code null} = 无目标，
     * 此时在飞制导弹交回纯弹道。volatile 保证跨线程可见性。
     */
    @Nullable
    private volatile Vec3 guidanceTarget = null;
    final LauncherAmmo ammo = new LauncherAmmo(this);
    final LauncherFeed feed;
    final List<Map.Entry<String, SoundEvent>> humanMarkers;
    private volatile BallisticProjectileType readyRound;
    private LauncherEffects effects;
    private int soundPhase, validatedCycle, validatedShots, playedCycle;
    private float soundRpm;
    private boolean clientLocked;
    private int progressTick;
    private boolean charging;
    private static final EntityDataAccessor<Float> CHARGE =
            SynchedEntityData.defineId(LauncherSubsystem.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> CHARGE_DELAY =
            SynchedEntityData.defineId(LauncherSubsystem.class, EntityDataSerializers.INT);
    private AmmoBeltSpec sampledTarget, sampledLoaded;
    private IAmmoSupplier sampledProvider;
    private boolean dirtyDefinitions = true;

    private static final EntityDataAccessor<LauncherAmmo.Display> TARGET =
            SynchedEntityData.defineId(LauncherSubsystem.class, MMEntityDataSerializers.getBELT_DISPLAY());
    private static final EntityDataAccessor<LauncherAmmo.Display> LOADED =
            SynchedEntityData.defineId(LauncherSubsystem.class, MMEntityDataSerializers.getBELT_DISPLAY());
    private static final EntityDataAccessor<AmmoRef> PROVIDER =
            SynchedEntityData.defineId(LauncherSubsystem.class, MMEntityDataSerializers.getAMMO_REF());
    private static final EntityDataAccessor<LauncherAmmo.State> INVENTORY =
            SynchedEntityData.defineId(LauncherSubsystem.class, MMEntityDataSerializers.getAMMO_STATE());
    private static final EntityDataAccessor<Optional<ReloadJobProgress>> PROGRESS =
            SynchedEntityData.defineId(LauncherSubsystem.class, MMEntityDataSerializers.getOPTIONAL_RELOAD_JOB_PROGRESS());
    private static final EntityDataAccessor<Integer> SOUND =
            SynchedEntityData.defineId(LauncherSubsystem.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Long> SHOT_INDEX =
            SynchedEntityData.defineId(LauncherSubsystem.class, EntityDataSerializers.LONG);
    private static final EntityDataAccessor<Float> SOUND_RPM =
            SynchedEntityData.defineId(LauncherSubsystem.class, EntityDataSerializers.FLOAT);

    // ——— 信号化瞄准与开火控制 ———

    /**
     * 单个控制器对本管的瞄准点与持续开火意图。<br>
     * 火控以信号值写入本发射器的控制输入槽，发射器先按信号优先级、controlInputs 档位和发送者身份
     * 仲裁，再把胜出请求同时用于瞄准与开火，避免两个控制器分别控制这两项。
     * <p>
     * {@code shooter} 是这次开火的归属者，最终成为每发弹丸的 owner（见
     * {@link #fireSingle(PendingFire)}）。它随"开火权"一起下发：谁点的火与谁允许开火
     * 是同一份记录，不另建一条并行的归属通道。发射器与火控同处一辆载具，因此这里的引用只在
     * 服务端有值——客户端没有乘客实体，也不需要归属。
     */
    public static final class FireCommand extends Signal<Vec3> {
        private final boolean firing;
        @Nullable
        private final Entity shooter;
        @Nullable
        private final WeaponControllerSubsystem.ShotRequest request;

        /** 创建无显式越级优先级的瞄准与开火请求。 */
        public FireCommand(Vec3 aimPoint, boolean firing, @Nullable Entity shooter) {
            this(aimPoint, firing, shooter, 0);
        }

        /**
         * 创建带显式越级优先级的手动瞄准与开火请求。
         *
         * @param aimPoint 本步世界瞄准点，单位为格
         * @param firing 是否请求开火
         * @param shooter 射击归属者，无实体归属时为空
         * @param priority 控制频道的越级量
         */
        public FireCommand(Vec3 aimPoint, boolean firing, @Nullable Entity shooter, int priority) {
            this(aimPoint, firing, shooter, priority, null);
        }

        /**
         * 主线程将本刻执行的解与请求一同发送，发射器可按引用区分不同控制器的结算。
         *
         * @param aimPoint 本步实际执行点，单位为格
         * @param firing 是否请求开火
         * @param shooter 射击归属者，无实体归属时为空
         * @param priority 控制频道的越级量
         * @param request 本步武器站指令，外部直连时为空
         */
        FireCommand(Vec3 aimPoint, boolean firing, @Nullable Entity shooter, int priority,
                    @Nullable WeaponControllerSubsystem.ShotRequest request) {
            super(aimPoint, priority);
            this.firing = firing;
            this.shooter = shooter;
            this.request = request;
        }

        /** 返回该控制器请求的世界空间瞄准点。 */
        public Vec3 aimPoint() {
            return value;
        }

        /** 返回该请求是否同时要求开火。 */
        public boolean firing() {
            return firing;
        }

        /** 返回本请求所关联的射手；无实体归属时为 {@code null}。 */
        @Nullable
        public Entity shooter() {
            return shooter;
        }

        /**
         * 物理线程为同一请求调整转发优先级，保留射手和已执行的解。
         *
         * @param priority 转发使用的越级量
         * @return 优先级相同则返回本请求，否则返回携带指定优先级的副本
         */
        @Override
        public FireCommand withPriority(int priority) {
            return priority == this.priority ? this : new FireCommand(value, firing, shooter, priority, request);
        }
    }

    public LauncherSubsystem(ISubsystemHost owner, String name, LauncherSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        this.feed = new LauncherFeed(this);
        humanMarkers = ReloadSoundMarkers.ordered(attr.staticAttribute.getHumanProgressSounds());
        this.recoil = attr.getStaticAttribute().getRecoil().map(profile ->
                new LauncherRecoil(profile, getSubPart().part.uuid, getSubPart().name, name)).orElse(null);
        if (attr.locator == null || attr.locator.isEmpty()) {
            MachineMax.LOGGER.error("发射器子系统 {} 未配置发射点locator", name);
        }
    }

    // ==================== 模块化子系统 ====================

    @Override
    protected Map<String, ? extends AbstractModuleAttr> defineModules() {
        // 从显式字段构建模块映射，与 LauncherSubsystemStaticAttr 的结构保持一致
        Map<String, AbstractModuleAttr> modules = new LinkedHashMap<>();
        modules.put("barrel", attr.staticAttribute.getBarrel());
        modules.put("breech", attr.staticAttribute.getBreech());
        if (attr.staticAttribute.getCapacitor() != null) {
            modules.put("capacitor", attr.staticAttribute.getCapacitor());
        }
        return modules;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(TARGET, LauncherAmmo.Display.EMPTY);
        builder.define(LOADED, LauncherAmmo.Display.EMPTY);
        builder.define(PROVIDER, AmmoRef.NONE);
        builder.define(INVENTORY, LauncherAmmo.State.EMPTY);
        builder.define(PROGRESS, Optional.empty());
        builder.define(CHARGE, 0f);
        builder.define(CHARGE_DELAY, 0);
        builder.define(SOUND, 0);
        builder.define(SHOT_INDEX, 0L);
        builder.define(SOUND_RPM, 0f);
    }

    private static int typeId(@Nullable ProjectileType type) {
        return type == null ? 0 : ProjectileTablePayload.id(type.getRegistryKey());
    }

    private BallisticProjectileType resolveRound(int id) {
        if (id == 0) return null;
        if (ProjectileType.get(getLevel(), ProjectileTablePayload.key(id)) instanceof BallisticProjectileType round)
            return round;
        throw new IllegalArgumentException("未知弹种 " + id);
    }

    boolean validField(SynchedEntityData.DataValue<?> field, SubsystemController controller) {
        if (field.value() instanceof LauncherAmmo.State state) {
            resolveRound(state.chamber());
            resolveRound(state.ready());
        }
        if (field.value() instanceof LauncherAmmo.Display value)
            return value == LauncherAmmo.Display.EMPTY || value.resolve(controller) != null;
        if (field.id() == PROVIDER.id() && field.value() instanceof AmmoRef ref && !ref.isNone())
            return controller.resolve(ref.subPartId(), ref.subsystemIndex()) instanceof IAmmoSupplier;
        return true;
    }

    /** assignValues 完成整组字段写入才解析，余量与定义可以一起变化。 */
    @Override
    public void onSyncedDataUpdated(@NotNull List<SynchedEntityData.DataValue<?>> values) {
        super.onSyncedDataUpdated(values);
        var data = getSynchedData();
        boolean inventory = false;
        for (var value : values) {
            int id = value.id();
            if (id == PROGRESS.id()) progressTick = tickCount;
            if (id == INVENTORY.id() || id == LOADED.id() || id == TARGET.id()
                    || id == CHARGE.id() || id == CHARGE_DELAY.id()) inventory = true;
        }
        if (!inventory) return;
        var controller = getSubPart().part.assembly.getSubsystemController();
        feed.target = data.get(TARGET).resolve(controller);
        var state = data.get(INVENTORY);
        clientLocked = state.locked();
        ammo.chamberedType = resolveRound(state.chamber());
        var spec = data.get(LOADED).resolve(controller);
        if (!state.loaded() || spec == null) ammo.loadedBelt = null;
        else {
            if (ammo.loadedBelt == null || !spec.equals(ammo.loadedBelt.spec()))
                ammo.loadedBelt = new AmmoBelt(spec, state.remaining());
            ammo.loadedBelt.applySnapshot(state.remaining(), data.get(CHARGE_DELAY), data.get(CHARGE));
        }
        readyRound = resolveRound(state.ready());
    }

    /** 每刻最多采样一次，普通连射不复制定义，不发布中间库存。 */
    @Override
    public void onPostTick() {
        super.onPostTick();
        if (!getLevel().isClientSide()) sampleInventory();
    }

    private void sampleInventory() {
        var data = getSynchedData();
        var belt = ammo.loadedBelt;
        var loaded = belt == null ? null : belt.spec();
        if (dirtyDefinitions || sampledTarget != feed.target) {
            data.set(TARGET, feed.display(feed.target));
            sampledTarget = feed.target;
        }
        if (dirtyDefinitions || sampledLoaded != loaded) {
            data.set(LOADED, feed.display(loaded));
            sampledLoaded = loaded;
        }
        var provider = feed.route == null ? null : feed.route.provider();
        if (dirtyDefinitions || sampledProvider != provider) {
            sampledProvider = provider;
            data.set(PROVIDER, AmmoRef.ofProvider(provider));
        }
        dirtyDefinitions = false;
        var old = data.get(INVENTORY);
        int remaining = belt == null ? 0 : belt.remaining();
        int chamber = typeId(ammo.chamberedType), ready = typeId(readyRound);
        if (old.loaded() != (belt != null) || old.locked() != isSwapping() || old.remaining() != remaining
                || old.chamber() != chamber || old.ready() != ready)
            data.set(INVENTORY, new LauncherAmmo.State(belt != null, isSwapping(), remaining, chamber, ready));
        boolean running = belt != null && belt.hasRecharge() && loaded.equals(feed.target) && !isSwapping()
                && isActive() && !isDestroyed() && remaining < belt.length();
        if (charging != running || belt != null && belt.hasRecharge() && (remaining != old.remaining()
                || (belt.rechargeProgress() >= 1) != (data.get(CHARGE) >= 1))) {
            data.set(CHARGE, belt == null ? 0f : belt.rechargeProgress());
            data.set(CHARGE_DELAY, belt == null ? 0 : belt.rechargeDelayTicks());
        }
        charging = running;
        var sample = data.get(PROGRESS).orElse(null);
        var job = feed.job;
        if (job == null) {
            if (sample != null) data.set(PROGRESS, Optional.empty());
        } else if (sample == null || sample.round() != job.round() || sample.stage() != job.stage()
                || sample.total() != job.totalTicks() || sample.paused() != (job.pausedTicks() > 0)
                || displayedElapsed(sample) != job.elapsedTicks()) {
            progressTick = tickCount;
            data.set(PROGRESS, Optional.of(ReloadJobProgress.of(job)));
        }
    }

    /** 全量读取真实进度及声段。旁观者加入不会改脏其他人的增量。 */
    @Override
    public void forEachSyncedValue(java.util.function.Consumer<SynchedEntityData.DataValue<?>> consumer) {
        super.forEachSyncedValue(value -> {
            var belt = ammo.loadedBelt;
            if (value.id() == CHARGE.id()) consumer.accept(SynchedEntityData.DataValue.create(CHARGE,
                    belt == null ? 0f : belt.rechargeProgress()));
            else if (value.id() == CHARGE_DELAY.id()) consumer.accept(SynchedEntityData.DataValue.create(CHARGE_DELAY,
                    belt == null ? 0 : belt.rechargeDelayTicks()));
            else if (value.id() == INVENTORY.id()) consumer.accept(SynchedEntityData.DataValue.create(INVENTORY,
                    new LauncherAmmo.State(belt != null, isSwapping(), belt == null ? 0 : belt.remaining(),
                            typeId(ammo.chamberedType), typeId(readyRound))));
            else if (value.id() == LOADED.id()) consumer.accept(SynchedEntityData.DataValue.create(LOADED,
                    feed.display(belt == null ? null : belt.spec())));
            else if (value.id() == TARGET.id()) consumer.accept(SynchedEntityData.DataValue.create(TARGET, feed.display(feed.target)));
            else if (value.id() == PROVIDER.id()) consumer.accept(SynchedEntityData.DataValue.create(PROVIDER,
                    AmmoRef.ofProvider(currentProvider())));
            else if (value.id() == SOUND.id()) consumer.accept(SynchedEntityData.DataValue.create(SOUND, soundPhase));
            else if (value.id() == SOUND_RPM.id()) consumer.accept(SynchedEntityData.DataValue.create(SOUND_RPM, soundRpm));
            else if (value.id() == SHOT_INDEX.id()) consumer.accept(SynchedEntityData.DataValue.create(SHOT_INDEX, getShotIndex()));
            else if (value.id() == PROGRESS.id()) consumer.accept(SynchedEntityData.DataValue.create(PROGRESS,
                    feed.job == null ? Optional.empty() : Optional.of(ReloadJobProgress.of(feed.job))));
            else consumer.accept(value);
        });
    }

    private int displayedElapsed(ReloadJobProgress sample) {
        return sample.paused() ? sample.elapsed() : Math.min(sample.total(), sample.elapsed() + tickCount - progressTick);
    }

    public Optional<ReloadJobProgress> getReloadProgressSample() {
        if (!getLevel().isClientSide()) return getSynchedData().get(PROGRESS);
        return getSynchedData().get(PROGRESS).map(s -> s.withElapsed(displayedElapsed(s)));
    }

    public AmmoBelt getLoadedBelt() { return ammo.loadedBelt; }
    public BallisticProjectileType getChamberedType() { return ammo.chamberedType; }
    public AmmoBeltSpec getTargetSpec() { return feed.target; }
    public ReloadJob getReloadJob() { return feed.job; }
    public boolean isSwapping() { return getLevel().isClientSide() ? clientLocked : feed.locked; }
    boolean hasRecoil() { return recoil != null; }

    public IAmmoSupplier currentProvider() {
        if (!getLevel().isClientSide()) return feed.route == null ? null : feed.route.provider();
        return resolveProvider(getSynchedData().get(PROVIDER));
    }

    void applyBaseline() {
        if (recoil != null) recoil.baseline(getSynchedData().get(SHOT_INDEX));
        int phase = getSynchedData().get(SOUND);
        if (phase != 0 || effects != null) effects().restore(phase, getSynchedData().get(SOUND_RPM));
    }

    private LauncherEffects effects() {
        if (effects == null) effects = new LauncherEffects(this);
        return effects;
    }

    boolean validateFire(WeaponEvent.Fire fire, SubsystemController controller, int cycle) {
        if (validatedCycle != cycle) {
            validatedCycle = cycle;
            validatedShots = 0;
        }
        if (!fire.valid(this, controller, validatedShots)) return false;
        validatedShots = fire.stop ? -1 : validatedShots + fire.count;
        return true;
    }

    /** 只由客户端事件消费调用，既不扣库存也不推进射速相位。 */
    void playConfirmed(WeaponEvent.Fire fire, SubsystemController controller, int cycle) {
        var station = fire.stationPart < 0 ? null :
                (WeaponControllerSubsystem) controller.resolve(fire.stationPart, fire.stationIndex);
        for (int i = 0; i < fire.count; i++) {
            effects().fire(resolveRound(fire.type(i)), playedCycle != cycle,
                    fire.rpm == 0 ? attr.staticAttribute.getBreech().fireRate() : fire.rpm);
            playedCycle = cycle;
            if (station != null && recoil != null) {
                station.confirmedRecoil(recoil.sample(fire.firstShot + i, fire.burst + i));
            }
        }
        if (fire.count > 0 && WeaponTrace.isEnabled())
            WeaponTrace.log(getLevel(), "fx-fire launcher={} n={} ammo={}", traceId(), fire.count, fire.firstType);
        if (fire.stop && effects != null) {
            effects.handleCeaseFire();
            WeaponTrace.log(getLevel(), "fx-end launcher={}", traceId());
        }
    }

    // ——— IAmmoConsumer 实现 ———

    /**
     * 单发装填：一次拉取只把一发推进膛室，不建立持久的已装 Belt。<br>
     * 取值来自发射器定义，不由供给者类型或它的配置推导。
     */
    public boolean singleRoundLoading() {
        return attr.staticAttribute.isSingleRoundLoading();
    }

    /**
     * 这一份交付能不能被本管接收。<br>
     * 单发装填要求恰好 1 发；整份装填要求至少 1 发，不设长度上限。两种模式都要求模式里每个弹种
     * 都能解码、且炮闩接受它。校验发生在拉到交付之后——供给者不判断消费者收不收。
     */
    public boolean canAcceptBelt(AmmoBelt belt) {
        if (belt.length() <= 0 || (singleRoundLoading() && belt.length() != 1)) return false;
        for (AmmoBelt.PatternEntry entry : belt.pattern()) {
            ProjectileType type = AmmoBelt.resolve(getLevel(), entry.ammo());
            if (!(type instanceof BallisticProjectileType)) return false;
            if (!canAccept(type)) return false;
        }
        return true;
    }

    public AmmoPath getCurrentRoute() { return feed.route; }
    public List<AmmoPath> getRoutes() { return feed.routes(); }
    public void addTransporter(IAmmoTransporter transporter, String channelName) { feed.add(transporter); }
    public void addProvider(IAmmoSupplier provider, String channelName) { feed.add(provider); }

    @Override
    @Nullable
    public IAmmoSupplier resolveProvider(AmmoRef ref) {
        if (ref == null || ref.isNone()) return null;
        for (AmmoPath route : getRoutes()) {
            IAmmoSupplier provider = route.provider();
            if (AmmoRef.ofProvider(provider).equals(ref)) return provider;
        }
        return null;
    }

    @Override
    public void onVehicleStructurePreChanged() {
        aimSource = null;
        publishedPose = null;
        clearAnimatedMuzzleState();
        dirtyDefinitions = true;
        feed.invalidate();
    }

    @Override
    public void onAttach() {
        super.onAttach();
        discoverRoutes();
        feed.loaders.discover(getHumanReloadTimeTicks());
    }

    @Override
    public void onVehicleStructureChanged() {
        super.onVehicleStructureChanged();
        discoverRoutes();
        feed.loaders.discover(getHumanReloadTimeTicks());
    }

    /**
     * 按 {@code ammo_discovery_targets} 做只读发现并登记；结果已在结构变化的第一阶段清空。<br>
     * 装弹机与弹药架是两类对象，登记后由 {@link #getRoutes()} 合成路：机械运输者配它的喂弹线，人力运输者
     * 配本管自己发现到的架。
     */
    private void discoverRoutes() {
        for (String channel : attr.ammoDiscoveryTargets.keySet()) {
            for (Map.Entry<String, List<ISignalReceiver>> arrival : resolveTargets(channel).entrySet()) {
                for (ISignalReceiver terminal : arrival.getValue()) {
                    if (terminal == this) continue;
                    if (!(terminal instanceof AbstractSubsystem sub)) continue;
                    if (sub.getOwner().getSubPart().getPart().assembly
                            != getOwner().getSubPart().getPart().assembly) {
                        continue;
                    }
                    if (terminal instanceof IAmmoTransporter transporter) {
                        addTransporter(transporter, arrival.getKey());
                    } else if (terminal instanceof IAmmoSupplier provider && getHumanReloadTimeTicks() > 0) {
                        addProvider(provider, arrival.getKey());
                    }
                }
            }
        }
    }

    @Override
    public boolean canAccept(ProjectileType type) {
        return attr.staticAttribute.getBreech().isAmmoCompatible(type);
    }

    /**
     * 主线程直接把一发弹药压进膛室，绕过取弹链，并发布可用弹种。<br>
     * 人工装填、调试工具与测试用它表达"膛内已有一发实弹"；正常供弹走 {@link #tickReload()}。
     *
     * @param type 需要装填的弹种，须为本管可接受的弹道投射物
     * @return 装填成功时为真，本管不可用、已有膛内弹或弹种不匹配时为假
     */
    public boolean loadRound(ProjectileType type) {
        if (!(type instanceof BallisticProjectileType kinetic)) return false;
        if (getLevel().isClientSide() || ammo.chamberedType != null || !isActive()) return false;
        if (!canAccept(type)) return false;
        ammo.chamberedType = kinetic;
        publishReadyRound();
        return true;
    }

    /**
     * 主线程退膛，返回膛内弹药、清空膛室并刷新待发弹种。<br>
     * 退出的一发先交给当前路的提供者，再按 {@link #getRoutes()} 询问本装配体的其它提供者；
     * 收不收由提供者自己判。两级都不收时丢弃并记一条警告——掉落物品的落地位置与物品映射尚未实现。
     *
     * @return 退出的弹药类型，空膛返回 null
     */
    @Nullable
    public ProjectileType ejectRound() {
        if (getLevel().isClientSide()) return null;
        var round = ammo.eject(feed.route == null ? null : feed.route.provider());
        publishReadyRound();
        return round;
    }

    // ==================== 殉爆 ====================

    /**
     * 摧毁边沿：本管持有的膛内弹与已装 Belt 随炮闩一起殉爆。
     * <p>
     * 触发点是框架的子系统摧毁边沿（{@link AbstractSubsystem#onTick()}）。炮闩是发射器唯一的关键模块
     * （{@link BreechModuleAttr}），因此"摧毁"总意味着炮闩归零：两者按
     * {@link CookoffComposition#addStoredRound} 计入各自的发射药与各战斗部贡献，合成一次普通爆炸。
     * 这与装弹机库存殉爆是同一条口径——残骸上的炮闩照样起爆，宿主零件整体移除后子系统不再 tick，
     * 自然不起爆。
     * <p>
     * 服务端先释放本管的执行资源和预留，再结算实际库存。
     * <p>
     * <b>调用线程：</b>主线程。
     */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        feed.finish();
        if (getLevel().isClientSide()) return;
        detonateStoredAmmo();
    }

    /**
     * 本管库存殉爆：按膛内那一发与已装 Belt 的实际贡献合成一次普通爆炸。
     * <p>
     * 合成范围是本管持有的全部弹药——膛内至多一发，已装 Belt 按余量逐弹种计入；两者都已经从供给者的
     * 弹仓扣掉（{@link IAmmoSupplier#deliverReserved}），所以炮闩殉爆与装弹机库存殉爆不会把同一份
     * 算两次。
     * <p>
     * {@code P、D、J} 全为零时没有可生成爆炸的贡献，不消耗这些弹药、不起爆；发射器已毁，弹药也
     * 打不出去，修好炮闩后仍在原处。
     * <p>
     * <b>调用线程：</b>主线程（子系统摧毁边沿）。
     */
    private void detonateStoredAmmo() {
        CookoffComposition composition = new CookoffComposition();
        composition.addStoredRound(ammo.chamberedType, 1);
        AmmoBelt belt = ammo.loadedBelt;
        if (belt != null) {
            for (Map.Entry<ResourceLocation, Integer> entry : belt.countRemaining().entrySet()) {
                composition.addStoredRound(AmmoBelt.resolve(getLevel(), entry.getKey()), entry.getValue());
            }
        }
        if (composition.isEmpty()) return;

        // 起爆位置：炮闩模块最近一次有效受击的 HitBox 局部形心；无来源回退宿主质心
        Vec3 origin = getLastDamageOrigin();
        // 爆点落在自身命中箱内部，该命中箱必须豁免，否则近距离满值穿深会吃掉整发爆炸
        Set<PenetrationKey> ignoredKeys = getCookoffIgnoredKeys();
        // 归属：打坏炮闩的那一击的 causing entity，殉爆继续算在同一个射手头上
        Entity attacker = getLastDamageAttacker();
        // 先消耗本管的弹药再交给普通爆炸服务：本次起爆后本管不再持有这些内容
        ammo.chamberedType = null;
        ammo.loadedBelt = null;
        publishReadyRound();
        ExplosionManager.get(getLevel()).detonate(
                origin, composition.toExplosionParams(), getLevel().random.nextLong(), ignoredKeys, attacker);
    }

    /**
     * 起爆定位、豁免与归属只看炮闩模块自己的最近有效受击。
     * <p>
     * 膛内那发躺在炮闩里，而炮闩正是发射器唯一的关键模块，因此"打到本子系统"与"打到这发弹药"
     * 在本管上是同一件事；按模块读与装弹机按 {@code magazine} 模块读是同一套口径。模块记录只在
     * 炮闩自己的耐久下降时更新，未标注模块的命中按比例分摊时同样会记到炮闩上。
     * <p>
     * 定位（{@link #getLastHitBox()}）、豁免（{@link #getCookoffIgnoredKeys()}）与归属
     * （{@link #getLastDamageAttacker()}）都由基类经本方法取事件，因此殉爆记的是"打坏炮闩的那一击"。
     *
     * @return 炮闩的最近有效受击；没受过有效击、或已从摧毁中恢复时为 {@code null}，
     *         此时起爆点回退宿主质心、不豁免任何命中箱、且本次殉爆无归属
     */
    @Override
    @Nullable
    protected SubPartDamageEvent.Pre getCookoffDamageEvent() {
        SubModule breech = getModule("breech");
        return breech == null ? null : breech.getLastHitEvent();
    }

    /**
     * 插桩用的身份：宿主零件名 ＋ 本子系统名。<br>
     * 两端同名、且不随会话分配的 int ID 变化，因此可直接用来对齐客户端与服务端的两份记录。
     */
    private String traceId() {
        SubPart host = getSubPart();
        return (host == null ? "?" : host.name) + "/" + name;
    }

    /** 服务端主线程在全体站提交选弹后调用一次。 */
    public void prepareFeed() {
        feed.prepare();
        publishReadyRound();
    }

    /** 所有站完成调度后，由服务端结算。客户端保留连续瞄准。 */
    boolean readyThisTick(float targetRpm) {
        float rated = attr.staticAttribute.getBreech().fireRate();
        return firePhase.readyThisTick(FirePhase.intervalUFor(targetRpm == 0 ? rated : Math.min(rated, targetRpm)));
    }

    void tickFiring() {
        FireCommand winner = getWinningFireCommand();
        aimSource = winner == null ? null : winner.request == null
                ? new AimSource(null, winner.aimPoint(), false)
                : new AimSource(winner.request.controller(), null, logical(winner.request));
        if (getLevel().isClientSide()) {
            if (effects != null) effects.tickFmodTail();
            var belt = ammo.loadedBelt;
            if (belt != null && belt.hasRecharge() && belt.spec().equals(feed.target) && !isSwapping()
                    && isActive() && !isDestroyed()) belt.advanceRechargeDisplay();
            return;
        }
        float rated = attr.staticAttribute.getBreech().fireRate();
        float target = winner == null || winner.request == null ? 0 : winner.request.targetRpm;
        float rpm = target == 0 ? rated : Math.min(rated, target);
        // 没有胜出请求时只递减冷却，避免松手或失权时暂时套用另一档周期。
        long interval = winner == null ? 0 : FirePhase.intervalUFor(rpm);
        boolean firing = winner != null && winner.firing() && isActive() && !isDestroyed() && !isSwapping();
        int limit = firing && winner.request != null ? winner.request.limit(this) : Integer.MAX_VALUE;
        int fired = firePhase.tick(interval, firing, limit, () -> commitShot(winner, rpm == rated ? 0 : rpm));
        if (fired > 0) {
            soundRpm = rpm;
            soundPhase = Math.min(2, soundPhase + 1);
            if (WeaponTrace.isEnabled()) WeaponTrace.log(getLevel(), "fire-shot launcher={} n={} intervalU={}",
                    traceId(), fired, interval);
        }
        if (soundPhase != 0 && (!firePhase.isBurstActive() || firePhase.starved() || isSwapping())) {
            soundPhase = 0;
            soundRpm = 0;
            getSubPart().part.assembly.getSubsystemController().fireSegment(this).stop = true;
            WeaponTrace.log(getLevel(), "fire-end launcher={}", traceId());
        }
        publishReadyRound();
    }

    /** 一个成功回调恰好对应一份库存、一项物理工作和一次确认。 */
    private boolean commitShot(FireCommand trigger, float rpmOverride) {
        if (isSwapping()) return false;
        MuzzlePose approved = approve(trigger);
        if (approved == null) return false;
        var round = ammo.takeRoundForShot();
        if (round == null) return false;
        var request = trigger.request;
        var station = request == null || recoil == null ? null : request.station;
        long burst = firePhase.roundsInBurst();
        Vec2 kick = recoil == null ? Vec2.ZERO : recoil.commit(burst);
        seedTrajectoryTerrain(round, approved);
        boolean logical = logical(request);
        // 扣弹结果决定目标来源，跨线程队列只接收本发已经冻结的分配。
        boolean assignIdealSeeker = round.getSeeker() == BallisticProjectileType.Seeker.IDEAL && request != null;
        if (assignIdealSeeker) request.assignSeeker(this);
        pendingFires.add(new PendingFire(round, trigger.shooter(), request == null ? trigger.aimPoint() : request.target,
                trigger.aimPoint(), logical ? approved.direction : approved.local, logical, station, kick,
                assignIdealSeeker ? request.seekerTarget() : null, assignIdealSeeker ? request.seekerPoint() : null,
                assignIdealSeeker ? ObjectManager.getOrCreateProjectileManager(getLevel()).targetBatch() : 0));
        if (request != null) request.committed(this);
        var segment = getSubPart().part.assembly.getSubsystemController().fireSegment(this);
        segment.rpm = rpmOverride;
        if (segment.count == 0 && station != null) {
            var owner = request.controller();
            segment.stationPart = owner.getSubPart().getId();
            segment.stationIndex = owner.getSubPart().subsystemIndex(owner);
            segment.firstShot = recoil.shotIndex();
            segment.burst = burst;
        }
        segment.append(typeId(round));
        ammo.refillChamberFromBelt();
        feed.afterShot();
        publishReadyRound();
        return true;
    }

    private void publishReadyRound() {
        readyRound = isActive() && !isDestroyed() && !isSwapping() ? ammo.peekRoundForShot() : null;
    }

    public boolean hasRoundToFire() { return ammo.peekRoundForShot() != null; }
    public boolean isFireReady() { return readyRound != null; }
    public BallisticProjectileType readyRound() { return readyRound; }

    @Override
    protected double readPresentationValue(String field) {
        if ("ready".equals(field)) return isFireReady() ? 1.0 : 0.0;
        return super.readPresentationValue(field);
    }

    public int ticksToNextRound(@Nullable AmmoPath route) {
        if (route == null) return Integer.MAX_VALUE;
        return route.transporter().estimateTicks(this, route.provider());
    }

    public int getHumanReloadTimeTicks() {
        float seconds = attr.staticAttribute.getHumanReloadTime();
        if (seconds <= 0f) return 0;
        return Math.max(1, (int) (seconds * 20f));
    }
    /**
     * 物理线程 pre-tick：从 {@link #pendingFires} 逐发出队并执行发射。
     * <p>
     * <b>调用线程：</b>物理线程（Bullet 物理步进前）。
     * <p>
     * 每发调用 {@link #fireSingle(PendingFire)}，在该方法内完成：
     * <ul>
     *   <li>读取刚体实时枪口位姿（物理线程，与物理体同步无延迟）</li>
     *   <li>散布 + 初速计算</li>
     *   <li>投射物 SoA 写入 + 刚体注册</li>
     *   <li>后坐力 applyImpulse（直接操作物理体）</li>
     * </ul>
     */
    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        if (getOwner() == null) return;

        var source = aimSource;
        setGuidanceTarget(source == null || source.station == null ? null : source.station.guidancePoint());
        updateGuidedTargets();
        updateAimCorrection(source);
        PendingFire pending;
        while ((pending = pendingFires.poll()) != null) {
            fireSingle(pending);
            if (pending.station != null) pending.station.queue(pending.kick);
        }
    }

    /**
     * 物理线程单发发射。
     * <p>
     * <b>调用线程：</b>物理线程（由 {@link #onPrePhysicsTick()} 调用）。
     * <p>
     * 逻辑：
     * <ol>
     *   <li>经 {@link #computeMuzzleState} 读刚体实时 {@link #getMuzzleWorldTransform()}，
     *       取枪口位姿、发射方向与出膛速率（与物理体同步）</li>
     *   <li>散布 + 最终初速计算</li>
     *   <li>继承发射平台速度</li>
     *   <li>调用 {@link ProjectileType#create} 创建投射物（内部进入 SoA 写入）</li>
     *   <li>把持有开火权那一方的 {@code shooter} 记进每发弹丸，作为伤害与殉爆的归属来源</li>
     *   <li>后坐力 {@code applyImpulse} 直接作用到发射平台刚体</li>
     * </ol>
     *
     * @param pending 主线程已扣取并排队的弹种、请求和局部角
     */
    private void fireSingle(PendingFire pending) {

        // ① 客户端音效由主线程处理，弹丸由服务端创建
        if (getLevel().isClientSide()) {
            return;
        }

        // ② 服务端：开火——ProjectileType 内部处理 bullet_num、散布、速度
        BallisticProjectileType type = pending.round;
        MuzzleState muzzle = computeMuzzleState(dischargePose(pending));
        Entity shooter = pending.shooter;
        List<BallisticProjectile> projectiles = type.fire(
            getLevel(), muzzle.position(), muzzle.direction(),
            muzzle.velocityMultiplier(),
            attr.staticAttribute.getBarrel().velocityBonus(),
            attr.staticAttribute.getBarrel().horizontalAccuracyMultiplier() * muzzle.spreadMultiplier(),
            attr.staticAttribute.getBarrel().verticalAccuracyMultiplier() * muzzle.spreadMultiplier(),
            getSubPart().getLinearVelocity(),
            shooter
        );
        if (pendingFires.isEmpty()) lastDischarge = new Discharge(SparkMathKt.toVec3(muzzle.position),
                SparkMathKt.toVec3(muzzle.direction), pending.target, pending.execution,
                shooter == null ? -1 : shooter.getId(), getPhysicsLevel().getTickCount());
        float finalSpeed = muzzleSpeed(type, muzzle.velocityMultiplier());
        WeaponTrace.log(getLevel(), "projectile launcher={} ammo={} n={} speed={} muzzle={}", traceId(),
                type.getRegistryKey(), projectiles.size(), finalSpeed, muzzle.position());

        // ③ 自主弹各自接收本发目标。只有指令弹需要发射器持续推送。
        if (type.getSeeker() == BallisticProjectileType.Seeker.IDEAL) {
            for (BallisticProjectile p : projectiles) {
                p.bindIdealSeeker(pending.tracked, pending.initialPoint, pending.targetBatch);
            }
        } else if (type.getSeeker() == BallisticProjectileType.Seeker.COMMAND) {
            ProjectileManager pm = ObjectManager.getOrCreateProjectileManager(getLevel());
            Vec3 target = this.guidanceTarget;
            boolean hasTarget = target != null;
            float tx = hasTarget ? (float) target.x : Float.NaN;
            float ty = hasTarget ? (float) target.y : Float.NaN;
            float tz = hasTarget ? (float) target.z : Float.NaN;
            for (BallisticProjectile p : projectiles) {
                int id = ((DestroyableObject) p).getId();
                guidedObjIds.add(id);
                pm.setGuidanceTarget(id, tx, ty, tz);
            }
        }

        // ④ 自身排除：把本发射器零件的命中框预先登记为"已穿透"，使新弹从出膛起忽略本零件
        registerSelfExclusion(projectiles);

        // ⑤ 后坐力——总弹丸动量 × 后坐力倍率（默认 1.5≈弹丸+火药燃气贡献）
        //    按实际出膛速率计入炮管耐久衰减。
        float totalMass = type.getMass() * projectiles.size();
        float recoilImpulse = SimulationScale.current().momentum(totalMass, finalSpeed)
                * attr.staticAttribute.getBarrel().recoilMultiplier();
        if (recoilImpulse > 1e-6f) {
            Vector3f impulseWorld = muzzle.direction().mult(-recoilImpulse);
            var body = getSubPart().getBody();
            Vector3f bodyWorldPos = body.getPhysicsLocation(new Vector3f());
            body.applyImpulse(impulseWorld, muzzle.position().subtract(bodyWorldPos));
        }
    }

    /**
     * 枪口位姿与出膛状态，包括位置、方向和炮管两项乘子。
     * <p>
     * 开火（物理线程）与首段预约（主线程）共用这一份读法，两边因此读到同一套
     * “刚体实时变换 + 火控修正 + 炮管状态”，不会各自复制一份口径。
     *
     * @param position           枪口世界坐标（JME），是刚体变换里的实时值
     * @param direction          出膛方向（JME 单位向量，未含散布）
     * @param velocityMultiplier 炮管对初速的乘子（含耐久衰减）
     * @param spreadMultiplier   炮管对散布的乘子（含耐久衰减）
     */
    private record MuzzleState(Vector3f position, Vector3f direction,
                               float velocityMultiplier, float spreadMultiplier) {
    }

    /**
     * 主线程和物理线程共用弹种与炮管的初速口径。初速加成固定在本管的不可变型号中。
     *
     * @param type 本发弹种
     * @param multiplier 物理步采样的炮管初速倍率，含耐久衰减
     * @return 不含平台运动与散布的出膛速率，单位为格每秒
     */
    float muzzleSpeed(BallisticProjectileType type, float multiplier) {
        return type.muzzleSpeed(multiplier, attr.staticAttribute.getBarrel().velocityBonus());
    }

    /**
     * 同一物理步的炮口与平台运动。弹种由主线程完成本轮扣弹后配对，交替弹链只共享炮口几何和倍率。
     *
     * @param origin 炮口世界位置，单位为格
     * @param direction 含炮口角速度限制的世界单位方向
     * @param velocityMultiplier 含耐久衰减的炮管初速倍率
     * @param platformVelocity 发射器所在子零件的世界线速度，单位为格每秒
     */
    record LaunchSample(Vec3 origin, Vec3 direction, float velocityMultiplier, Vec3 platformVelocity) {}

    /**
     * 物理线程使用与实弹相同的炮口状态，冻结不可变向量供主线程消费。
     *
     * @return 本物理步的参考管采样，不查询弹药库存
     */
    LaunchSample sampleLaunch(MuzzlePose pose) {
        MuzzleState muzzle = computeMuzzleState(pose);
        return new LaunchSample(SparkMathKt.toVec3(muzzle.position), SparkMathKt.toVec3(muzzle.direction),
                muzzle.velocityMultiplier, SparkMathKt.toVec3(getSubPart().getLinearVelocity()));
    }

    /** 物理步末按刚体实际位置采集位姿，不推进局部修正。 */
    MuzzlePose samplePose() {
        var source = aimSource;
        return pose(getMuzzleWorldTransform(), source != null && source.logical ? source.point() : null,
                aimCorrection.localDirection());
    }

    /** 物理线程核对已发布的跟瞄归属，不扫描主线程正在结算的信号槽。 */
    boolean following(WeaponControllerSubsystem station) {
        var source = aimSource;
        return source != null && source.station == station;
    }

    /** 同步保留局部机构的世界射向，输入切换到无起点的请求时可直接用它核对容差。 */
    record MuzzlePose(Vec3 position, Vec3 local, Vec3 localWorld, Vec3 direction) {
        MuzzlePose withDirection(Vec3 value) {
            return direction == value ? this : new MuzzlePose(position, local, localWorld, value);
        }
    }

    private boolean logical(@Nullable WeaponControllerSubsystem.ShotRequest request) {
        return request != null && request.origin != null
                && attr.staticAttribute.getFireDirection() == LauncherSubsystemStaticAttr.FireDirection.LOGICAL;
    }

    private static Vector3f vector(Vec3 v) {
        return new Vector3f((float) v.x, (float) v.y, (float) v.z);
    }

    /** 物理步从实时枪口重建方向。局部机构只映射已到达的局部角，逻辑管只做视差转换。 */
    private MuzzlePose pose(Transform transform, @Nullable Vec3 logicalPoint, Vec3 local) {
        Vec3 muzzle = SparkMathKt.toVec3(transform.getTranslation());
        Vec3 localWorld = SparkMathKt.toVec3(MyQuaternion.rotate(transform.getRotation(), vector(local), null).normalize());
        Vec3 direction = logicalPoint == null ? null : LauncherAimCorrection.toward(muzzle, logicalPoint);
        return new MuzzlePose(muzzle, local, localWorld, direction == null ? localWorld : direction);
    }

    /** 主线程按同一步的采样试选。判定和扣弹均使用本刻请求绑定的位姿。 */
    boolean canAim(WeaponControllerSubsystem.ShotRequest request) {
        var pose = request.pose(this);
        return pose != null && controlledBy(request.controller()) && permits(pose, request, request.tolerance);
    }

    private boolean permits(MuzzlePose pose, WeaponControllerSubsystem.ShotRequest request, float tolerance) {
        if (tolerance < 0) return false;
        Vec3 actual = logical(request) ? LauncherAimCorrection.toward(pose.position, request.execution) : pose.localWorld;
        Vec3 desired = LauncherAimCorrection.toward(pose.position, request.target);
        return LauncherAimCorrection.within(actual, desired, tolerance);
    }

    /** 主线程在扣弹前复核来源、总偏角与弹种。预约和排队共用这一份读数。 */
    @Nullable
    private MuzzlePose approve(FireCommand command) {
        var request = command.request;
        var pose = request == null ? publishedPose : request.pose(this);
        if (pose == null) return null;
        if (request != null) {
            if (!controlledBy(request.controller()) || !permits(pose, request, request.liveTolerance())) return null;
            var solution = request.correction;
            if (solution != null && (solution.frame().launcher() != this || solution.round() != getCurrentAmmoType())) {
                return null;
            }
        }
        if (!logical(request)) return pose.withDirection(pose.localWorld);
        Vec3 direction = LauncherAimCorrection.toward(pose.position, command.aimPoint());
        return direction == null ? null : pose.withDirection(direction);
    }

    /** 物理步从真实枪口出膛。仅当枪口与执行点重合、方向无定义时，沿用扣弹时的方向。 */
    private MuzzlePose dischargePose(PendingFire pending) {
        if (!pending.logical) return pose(getMuzzleWorldTransform(), null, pending.direction);
        var current = pose(getMuzzleWorldTransform(), null, new Vec3(0, 0, 1));
        Vec3 direction = LauncherAimCorrection.toward(current.position, pending.execution);
        return current.withDirection(direction == null ? pending.direction : direction);
    }

    /** 两线程分别用扣弹快照和实时姿态计算同一发的出膛状态，不引入额外伺服步。 */
    private MuzzleState computeMuzzleState(MuzzlePose pose) {
        Vector3f jmePos = vector(pose.position);
        Vector3f direction = vector(pose.direction);

        float spreadMult = 1.0f;
        float velMult = attr.staticAttribute.getBarrel().velocityMultiplier();
        SubModule barrelModule = getModule("barrel");
        if (barrelModule != null) {
            BarrelModuleAttr barrelAttr = (BarrelModuleAttr) barrelModule.getAttr();
            spreadMult = barrelAttr.getSpreadMultiplier(barrelModule.getDurabilityRatio());
            velMult *= barrelAttr.getMuzzleVelocityMultiplier(barrelModule.getDurabilityRatio());
        }

        return new MuzzleState(jmePos, direction, velMult, spreadMult);
    }

    /**
     * 开火瞬间的地形首段预约。
     * <p>
     * 深度与每 tick 的视界行走相同（{@code Δ = 1/20 s} 时 {@code W₀ = W}），差别只在时刻：
     * 这里赶在同一个游戏 tick 的即时队列消费之前登记，比投射物自己的第一次 {@code preTick}
     * 早整整一个 tick。少了这一段，开火后第一个 tick 的飞段永远进不了预约。
     * <p>
     * <b>调用线程：</b>主线程（{@link #tickFiring()} 的服务端分支）。
     *
     * @param type 即将出膛的弹种
     * @param approved 扣弹时已复核的枪口位姿
     */
    private void seedTrajectoryTerrain(BallisticProjectileType type, MuzzlePose approved) {
        if (getOwner() == null) return;

        MuzzleState muzzle = computeMuzzleState(approved);
        Vector3f muzzlePos = muzzle.position();
        Vector3f dir = muzzle.direction();
        float speed = muzzleSpeed(type, muzzle.velocityMultiplier());
        // 平台速度按既有出膛口径叠加：真实初速是“方向 × 出膛速率 + 载具速度”
        Vector3f platformVelocity = getSubPart().getLinearVelocity();

        ObjectManager.getOrCreateProjectileManager(getLevel()).seedTerrainPreload(type,
                muzzlePos.x, muzzlePos.y, muzzlePos.z,
                dir.x * speed + platformVelocity.x,
                dir.y * speed + platformVelocity.y,
                dir.z * speed + platformVelocity.z);
    }

    /**
     * 把本发射器所在零件的全部命中框登记为"已穿透"，令新弹从出膛起忽略该零件。
     * <p>
     * 复用投射物自身的穿透去重表：质点弹的射线检测与刚体弹的接触判定都会先查该表，
     * 因此登记一次即可同时覆盖两种运动模型；刚体弹的预碰撞回调还会据此取消接触响应，
     * 使弹体不被自身挂架弹开。
     * <p>
     * <b>调用线程：</b>物理线程（{@link #fireSingle} 内）。
     *
     * @param projectiles 本次出膛的投射物
     */
    private void registerSelfExclusion(List<BallisticProjectile> projectiles) {
        SubPart self = getSubPart();
        ProjectileManager pm = ObjectManager.getOrCreateProjectileManager(getLevel());
        for (BallisticProjectile p : projectiles) {
            int id = ((DestroyableObject) p).getId();
            for (HitBox hitBox : self.part.allHitBoxes()) {
                pm.markPenetrated(id, new PenetrationKey(hitBox.getSubPart(), hitBox.getAttr().getId()));
            }
        }
    }

    // ——— 制导目标更新（本管每物理步调用） ———

    /**
     * 设置本发射器的制导目标点。
     * <p>
     * <b>调用线程：</b>物理线程。{@link #onPrePhysicsTick()} 在更新在飞弹和处理待发弹前设置目标。
     *
     * @param target 目标世界坐标点，{@code null} 表示无目标
     */
    public void setGuidanceTarget(@Nullable Vec3 target) {
        this.guidanceTarget = target;
    }

    /**
     * 把当前目标推送给本发射器打出的所有存活制导弹，并剔除已消亡的条目。
     * <p>
     * 无可推送目标时写入 {@code NaN}——制导弹本步交回纯弹道。
     * <p>
     * <b>调用线程：</b>物理线程（由本管的 {@link #onPrePhysicsTick()} 调用）。
     */
    public void updateGuidedTargets() {
        if (guidedObjIds.isEmpty()) return;
        ProjectileManager pm = ObjectManager.getOrCreateProjectileManager(getLevel());
        Vec3 target = this.guidanceTarget;
        boolean hasTarget = target != null;
        float tx = hasTarget ? (float) target.x : Float.NaN;
        float ty = hasTarget ? (float) target.y : Float.NaN;
        float tz = hasTarget ? (float) target.z : Float.NaN;

        for (Iterator<Integer> it = guidedObjIds.iterator(); it.hasNext(); ) {
            int id = it.next();
            if (!pm.containsProjectile(id) || !pm.setGuidanceTarget(id, tx, ty, tz)) {
                it.remove();
            }
        }
    }

    // ——— 信号化开火控制（火控写入输入槽） ———

    /**
     * 按信号越级优先级、controlInputs 频道顺序和发送者身份，从当前信号容器选出唯一胜出请求。<br>
     * 火控把 {@link FireCommand} 作为信号值写入本发射器的到达频道；
     * {@link io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal} 表示该来源已释放。
     * 结构变化后输入槽被清空，无需逐个来源调用释放。
     *
     * @return 主线程选出的发送者及发射请求，没有有效请求时为空
     */
    @Nullable
    private Map.Entry<ISignalSender, Object> winningFireSlot() {
        List<String> channels = attr.staticAttribute.getControlInputs();
        FireCommand winner = null;
        Map.Entry<ISignalSender, Object> winningSlot = null;
        int winnerTier = Integer.MIN_VALUE;
        for (int index = 0; index < channels.size(); index++) {
            SignalChannel values = getSignalInputChannels().get(SignalPins.FIRE_COMMAND.slotKey(channels.get(index)));
            if (values == null) continue;
            int tier = channels.size() - index;
            for (Map.Entry<ISignalSender, Object> entry : values.entrySet()) {
                if (!(entry.getValue() instanceof FireCommand candidate)) continue;
                ISignalSender sender = entry.getKey();
                if (winner == null
                        || candidate.priority > winner.priority
                        || candidate.priority == winner.priority && tier > winnerTier
                        || candidate.priority == winner.priority && tier == winnerTier
                                && ISignalSender.compareSenders(sender, winningSlot.getKey()) < 0) {
                    winner = candidate;
                    winningSlot = entry;
                    winnerTier = tier;
                }
            }
        }
        return winningSlot;
    }

    /**
     * 主线程取胜出请求推进射击相位，连续跟瞄只发布胜出的来源。
     *
     * @return 当前控制器的完整请求，没有胜出来源时为空
     */
    @Nullable
    private FireCommand getWinningFireCommand() {
        var slot = winningFireSlot();
        return slot == null ? null : (FireCommand) slot.getValue();
    }

    /**
     * 主线程读取本管的胜出来源。跟瞄指令与开火指令使用同一仲裁结果。
     *
     * @return 当前胜出的发送者，无有效请求时为空，可区分指令空档与被其他来源接管
     */
    @Nullable
    public ISignalSender fireCommandSource() {
        var slot = winningFireSlot();
        return slot == null ? null : slot.getKey();
    }

    /**
     * 主线程在试选和扣弹前核对本管的控制来源。
     *
     * @param controller 申请执行自动补偿的控制器
     * @return 胜出请求来自该控制器时为真
     */
    boolean controlledBy(WeaponControllerSubsystem controller) {
        return controller != null && fireCommandSource() == controller;
    }

    /** 物理步只消费主线程发布的连续来源，局部伺服每步推进一次。 */
    private void updateAimCorrection(@Nullable AimSource source) {
        Transform muzzleTransform = getMuzzleWorldTransform();
        Vec3 execution = source == null ? null : source.point();
        boolean logical = source != null && source.logical;
        if (logical || attr.staticAttribute.getFireCorrectionMaxAngle() == 0) {
            publishedPose = pose(muzzleTransform, logical ? execution : null, aimCorrection.localDirection());
            return;
        }
        Quaternion rotation = muzzleTransform.getRotation();
        Vector3f desiredLocal = new Vector3f(0, 0, -1);
        if (execution != null) {
            Vector3f muzzlePosition = muzzleTransform.getTranslation();
            Vec3 target = execution;
            Vector3f desiredWorld = new Vector3f(
                    (float) target.x - muzzlePosition.x,
                    (float) target.y - muzzlePosition.y,
                    (float) target.z - muzzlePosition.z);
            if (desiredWorld.lengthSquared() > 1e-10f) {
                desiredWorld = desiredWorld.normalize();
                desiredLocal = MyQuaternion.rotate(rotation.inverse(), desiredWorld, null).normalize();
            }
        }

        float dt = 1f / getPhysicsLevel().getTps();
        Vector3f localDirection = aimCorrection.update(
                desiredLocal,
                attr.staticAttribute.getFireCorrectionMaxAngle(),
                attr.staticAttribute.getFireCorrectionMaxAngularVelocity(),
                dt);
        publishedPose = pose(muzzleTransform, null, SparkMathKt.toVec3(localDirection));
    }

    @Override
    public void onPostAnimationPhysicsTick() {
        SubPart host = getSubPart();
        if (host == null || host.isRemoved || attr.locator == null || attr.locator.isEmpty()) {
            animatedMuzzleLocal = null;
            return;
        }
        ModelInstance model = host.part.modelController.getModel();
        if (model == null) {
            animatedMuzzleLocal = null;
            return;
        }
        OLocator locator = model.getOrigin().getLocators().get(attr.locator);
        if (locator == null) {
            animatedMuzzleLocal = null;
            return;
        }
        if (sampledMuzzleLocator != locator) {
            sampledMuzzleLocator = locator;
            sampledMuzzleBones = JointTargetSampler.locatorBoneChain(locator, host.attr.startBone);
        }
        animatedMuzzleLocal = JointTargetSampler.animatedSubPartLocator(
                locator,
                sampledMuzzleBones,
                host.attr.startBone,
                model.getPose()::getPhysicsLocalTransform,
                host.attr.getScale(),
                host.getLocalMassCenterTransform()
        );
    }

    private void clearAnimatedMuzzleState() {
        animatedMuzzleLocal = null;
        sampledMuzzleLocator = null;
        sampledMuzzleBones = List.of();
    }

    // ——— 开火动画（仅客户端 onTick 中调用） ———

    public void stopClientFmodFire() {
        if (effects != null) effects.stop();
    }

    @Override
    public void onAssemblyDeactivating() {
        feed.finish();
        stopClientFmodFire();
        clearAnimatedMuzzleState();
        super.onAssemblyDeactivating();
    }

    @Override
    public void onDetach() {
        feed.finish();
        stopClientFmodFire();
        clearAnimatedMuzzleState();
        super.onDetach();
    }

    // ——— ISoundSpreader 实现 ———

    @Override
    @NotNull
    public Vec3 getPosition(UUID uuid) {
        return SparkMathKt.toVec3(getVisualMuzzleWorldTransform().getTranslation());
    }

    @Override
    @NotNull
    public Vec3 getSpeed(UUID uuid) {
        return SparkMathKt.toVec3(getSubPart().getLinearVelocity());
    }

    @Override
    public float getPitch(UUID uuid) {
        return effects == null ? 1f : effects.getPitch(uuid);
    }

    /** 使用子系统共用的第一人称车内音判定。 */
    @Override
    public boolean shouldApplyInteriorEffect(@Nullable Entity listener, boolean isFirstPerson) {
        return isInteriorListener(listener, isFirstPerson);
    }

    /**
     * 获取当前弹药类型（按优先级）。<br>
     * 依次取膛内那一发、已装 Belt 的下一发、当前路提供者即将交付的弹种。
     *
     * @return 当前弹药类型，完全无弹药信息时返回 null
     */
    @Nullable
    public ProjectileType getCurrentAmmoType() {
        return readyRound;
    }

    /**
     * 获取发射点在世界空间中的实时物理位姿。
     * <p>
     * 若宿主子部件内存在后代骨骼动画增量，返回刚体实时位姿叠加本步采样的动画局部位姿；
     * 否则返回静态绑定定位器的世界位姿。
     */
    public Transform getMuzzleWorldTransform() {
        SubPart host = getOwner().getSubPart();
        Transform animated = animatedMuzzleLocal;
        if (animated != null && host != null && host.body != null) {
            return MyMath.combine(animated, host.body.getTransform(null), null);
        }
        return host.getLocatorWorldTransform(attr.locator);
    }

    /**
     * 客户端表现层（粒子锚点、枪口火光、声音）使用的炮口世界位姿：优先读取呈现位姿叠当前骨骼动画，
     * 使特效贴合画面枪口；服务端或模型尚未发布时回退到 {@link #getMuzzleWorldTransform()}。
     */
    Transform getVisualMuzzleWorldTransform() {
        if (getLevel().isClientSide() && attr.locator != null && !attr.locator.isEmpty()) {
            Transform animated = getOwner().getSubPart().getAnimatedLocatorWorldTransform(attr.locator, 1f);
            if (animated != null) return animated;
        }
        return getMuzzleWorldTransform();
    }

    // ——— IParticleAnchor 实现 ———

    @Override
    @Nullable
    public Transform getLocatorTransform(@NotNull UUID instanceId, @NotNull String locatorName) {
        // 自己的 locator 给动画后的表现炮口位姿，其余交给基类（保留名 hitbox_center 交出命中箱中心）
        if (locatorName.equals(attr.locator)) return getVisualMuzzleWorldTransform();
        return super.getLocatorTransform(instanceId, locatorName);
    }

    @Override
    @Nullable
    public Vec3 getAnchorVelocity(@NotNull UUID instanceId, @NotNull String locatorName) {
        return SparkMathKt.toVec3(getSubPart().getLinearVelocity());
    }

    /**
     * 获取发射点在世界空间中的位置。
     */
    public Vec3 getMuzzleWorldPosition() {
        Vector3f pos = getMuzzleWorldTransform().getTranslation();
        return new Vec3(pos.x, pos.y, pos.z);
    }

    /**
     * 获取发射方向在世界空间中的单位向量（JME前方为-Z方向）。
     */
    public Vec3 getMuzzleDirection() {
        Transform tf = getMuzzleWorldTransform();
        Quaternion rot = tf.getRotation();
        Vector3f forward = MyQuaternion.rotate(rot, new Vector3f(0, 0, -1), null);
        return new Vec3(forward.x, forward.y, forward.z).normalize();
    }

    /**
     * 沿本管的发射点与管轴打一条射线，取最近的、不属于本装配体的命中。
     *
     * <p>地形与载具一并参与，调用方拿到的是「这一管此刻会打到什么」，而不是管轴上的某个远点；
     * 命中点由结果自己的 {@code point()} 给出，距离等于 {@code fraction() × maxDistance}。</p>
     *
     * <p>本装配体的几何跳过：内容把发射点放进炮管或导弹管的命中箱内部时，下一格就是自己的盒壁，
     * 不跳过会让落点贴在炮口上。开火归属（谁打的这一发）是武器控制器的职责，本方法不做投射物归属判定。</p>
     *
     * <p>线程：主线程。地形判定读区块数据；物理快照与地形必须在同一线程解析。</p>
     *
     * @param maxDistance 射线长度，米；必须为正
     * @return 最近的一条有效命中；没有命中或长度非正时返回 null
     */
    @Nullable
    public RayHit findAimHit(double maxDistance) {
        if (!(maxDistance > 0)) return null;
        Vec3 from = getMuzzleWorldPosition();
        Vec3 to = from.add(getEffectiveFireDirection().scale(maxDistance));
        IPartAssembly assembly = getSubPart().part.assembly;
        for (RayHit hit : RayQueryContext.begin(getLevel(), null, from, to, null).withTerrain().hits()) {
            if (belongsTo(hit, assembly)) continue;
            return hit;
        }
        return null;
    }

    /**
     * 主线程为炮管瞄准和手动测距排除本装配体的几何命中。
     *
     * @param hit 待检查的射线命中
     * @param assembly 发起查询的装配体，未装配时为空
     * @return 命中本装配体的子零件、连接器或交互框时为真
     */
    static boolean belongsTo(RayHit hit, @Nullable IPartAssembly assembly) {
        if (assembly == null) return false;
        SubPart hitPart = switch (hit) {
            case SubPartRayHit part -> part.subPart();
            case ConnectorRayHit connector -> connector.connector().subPart;
            case InteractBoxRayHit box -> box.interactBox().subPart;
            default -> null;
        };
        return hitPart != null && hitPart.part.assembly == assembly;
    }

    /**
     * 获取当前有效的发射方向（包含火控修正后的实际弹道方向）。<br>
     * 返回物理线程最近发布的有效出射方向；首次物理更新前回退到 locator 朝向。<br>
     * <b>用途：</b>HUD 准星绘制，体现火控修正量对实际弹道的影响。<br>
     * <b>调用线程：</b>渲染线程。
     *
     * @return 世界空间单位方向向量
     */
    public Vec3 getEffectiveFireDirection() {
        var snapshot = publishedPose;
        if (snapshot != null) return snapshot.direction;
        Transform tf = getMuzzleWorldTransform();
        Quaternion rot = tf.getRotation();
        Vector3f locatorForward = MyQuaternion.rotate(rot, new Vector3f(0, 0, -1), null).normalize();
        return new Vec3(locatorForward.x, locatorForward.y, locatorForward.z);
    }

    /**
     * 获取按渲染插值比例平滑后的有效出射方向（包含火控修正）。
     * <p>
     * 渲染插值与物理快照对齐：主线程在每次物理快照刷新时保存上一帧与当前帧出射方向，
     * 本方法按相机使用的同一个 {@code partialTick} 在两者之间做球面插值。
     * 尚未采集到样本时回退到 {@link #getEffectiveFireDirection()}。
     * </p>
     *
     * @param partialTick 上一/当前物理快照之间的渲染插值比例，通常位于 {@code [0, 1]}
     * @return 世界空间单位方向向量
     */
    public Vec3 getInterpolatedEffectiveFireDirection(float partialTick) {
        FireDirectionSample sample = fireDirectionSample;
        if (sample == null) return getEffectiveFireDirection();
        Vector3f from = new Vector3f((float) sample.previous.x, (float) sample.previous.y, (float) sample.previous.z);
        Vector3f to = new Vector3f((float) sample.current.x, (float) sample.current.y, (float) sample.current.z);
        Vector3f blended = LauncherAimCorrection.interpolateDirection(from, to, partialTick);
        return new Vec3(blended.x, blended.y, blended.z);
    }

    /**
     * 客户端主线程在物理快照刷新时采集下一份出射方向样本，与刚体位姿插值同一节拍。
     */
    void captureEffectiveFireDirectionSample() {
        Vec3 latest = getEffectiveFireDirection();
        FireDirectionSample old = fireDirectionSample;
        fireDirectionSample = new FireDirectionSample(old == null ? latest : old.current, latest);
    }

    /**
     * 判断发射器当前是否已对准目标（使用修正后的有效发射方向）。<br>
     * 内部调用 {@link #getEffectiveFireDirection()}，自动体现火控修正量。
     *
     * @param target       目标世界坐标
     * @param toleranceDeg 容差角度（度）
     * @return true 表示发射器已对准目标
     */
    public boolean isAimedAt(Vec3 target, float toleranceDeg) {
        return LauncherAimCorrection.within(getEffectiveFireDirection(),
                LauncherAimCorrection.toward(getMuzzleWorldPosition(), target), toleranceDeg);
    }

    // ==================== 持久化 ====================

    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        if (getLevel().isClientSide()) return;
        feed.finish();
        ProjectileType stored = data.contains("chambered_type")
                ? AmmoBelt.resolve(getLevel(), ResourceLocation.parse(data.getString("chambered_type"))) : null;
        ammo.chamberedType = stored instanceof BallisticProjectileType kinetic ? kinetic : null;
        ammo.loadedBelt = data.contains("loaded_belt") ? AmmoBelt.load(data.getCompound("loaded_belt")) : null;
        publishReadyRound();
    }

    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        if (ammo.chamberedType != null) data.putString("chambered_type", ammo.chamberedType.getRegistryKey().toString());
        if (ammo.loadedBelt != null) data.put("loaded_belt", ammo.loadedBelt.save());
        return data;
    }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getControlInputs();
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return List.of(SignalPins.FIRE_COMMAND);
    }

    @Override
    public boolean acceptAllBroadcastInput() {
        return acceptAllRoutingInput();
    }

    /**
     * 宽接收只由控制频道列表决定：{@code control_inputs} 为空表示接受任意路由与广播，
     * 非空则按所列频道筛选。供弹来源的发现表属于发送侧查询，不参与接收声明。
     */
    @Override
    public boolean acceptAllRoutingInput() {
        return attr.staticAttribute.getControlInputs().isEmpty();
    }

    /**
     * 本机的查询表：弹药反馈输出、供弹来源与人工段座位。<br>
     * 三者都是只读发现的入口，因此都进首跳表；装填人员频道只用于握手，本机不往座位发业务信号。
     */
    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> result = new HashMap<>(4);
        result.putAll(attr.ammoCountOutputs);
        result.putAll(attr.ammoDiscoveryTargets);
        result.putAll(attr.loaderDiscoveryTargets);
        return result;
    }
}
