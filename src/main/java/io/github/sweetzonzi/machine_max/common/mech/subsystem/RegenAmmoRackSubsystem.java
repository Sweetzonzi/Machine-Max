package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import io.github.sweetzonzi.machine_max.common.mech.explosion.CookoffComposition;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.RegenAmmoRackSubsystemAttr;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 再生弹药架。服务端按作业对象预留，交付时才扣实际库存。可申请量扣除未交付的预留。
 * 客户端只外推进度条，实际库存和可申请量由服务器在本刻末分别采样。
 */
public class RegenAmmoRackSubsystem extends BasicSubsystem implements IAmmoSupplier {

    public final RegenAmmoRackSubsystemAttr attr;

    /** 当前弹药计数（网络同步） */
    private static final EntityDataAccessor<Integer> AMMO_COUNT_ID =
            SynchedEntityData.defineId(RegenAmmoRackSubsystem.class, EntityDataSerializers.INT);

    private static final EntityDataAccessor<Integer> AVAILABLE_ID =
            SynchedEntityData.defineId(RegenAmmoRackSubsystem.class, EntityDataSerializers.INT);
    /** 免费再生进度（0~1），只在离散点与完整基线下发。 */
    private static final EntityDataAccessor<Float> REGEN_PROGRESS_ID =
            SynchedEntityData.defineId(RegenAmmoRackSubsystem.class, EntityDataSerializers.FLOAT);

    /** 整批再生的已消耗 tick 数，只在离散点与完整基线下发。 */
    private static final EntityDataAccessor<Integer> BATCH_ELAPSED_ID =
            SynchedEntityData.defineId(RegenAmmoRackSubsystem.class, EntityDataSerializers.INT);

    /** 是否正在整批再生。 */
    private static final EntityDataAccessor<Boolean> BATCH_ACTIVE_ID =
            SynchedEntityData.defineId(RegenAmmoRackSubsystem.class, EntityDataSerializers.BOOLEAN);

    /** 再生延迟剩余 tick。 */
    private static final EntityDataAccessor<Integer> REGEN_DELAY_ID =
            SynchedEntityData.defineId(RegenAmmoRackSubsystem.class, EntityDataSerializers.INT);

    /** 服务端每条在途作业一份，交付或取消时整笔移除。 */
    private final Map<ReloadJob, Integer> reservations = new LinkedHashMap<>();

    /** 服务端工作量，客户端取最近一次库存快照。 */
    private int runtimeAmmoCount;

    /** 逐发再生的进度（0.0 ~ 1.0+，累积超过 1.0 时产出一发） */
    private float regenProgress = 0f;

    /**
     * 批量再生的已消耗 tick 数（{@code regen_round_by_round=false} 时使用）。<br>
     * 按<b>已消耗量</b>记：进度与总时长都由 {@link #batchTotalTicks()} 按当前再生速率现算，
     * 因此速率中途变化对进行中的这一批同样生效。停摆期间不自增，存档直接存这个数。
     */
    private int batchElapsedTicks = 0;

    /** 是否正在批量冷却中 */
    private boolean isBatchReloading = false;

    /** 再生延迟剩余 tick，上次交付后需等待此时间才恢复再生 */
    private int regenDelayRemainingTicks = 0;

    public RegenAmmoRackSubsystem(ISubsystemHost owner, String name, RegenAmmoRackSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(AMMO_COUNT_ID, 0);
        builder.define(AVAILABLE_ID, 0);
        builder.define(REGEN_PROGRESS_ID, 0f);
        builder.define(BATCH_ELAPSED_ID, 0);
        builder.define(BATCH_ACTIVE_ID, false);
        builder.define(REGEN_DELAY_ID, 0);
    }

    // ==================== 库存 ====================

    /** 架上实际库存，包含已预留的发数。 */
    public int getAmmoCount() {
        return runtimeAmmoCount;
    }

    private void setAmmoCount(int count) {
        int clamped = Math.clamp(count, 0, getCapacity());
        runtimeAmmoCount = clamped;
    }

    /** 客户端按同批库存差值显示，无须接收每条作业的预留明细。 */
    public int getReservedTotal() {
        return getLevel().isClientSide() ? runtimeAmmoCount - getSynchedData().get(AVAILABLE_ID) : localReservedTotal();
    }

    /** 本端预留表的份额之和。 */
    private int localReservedTotal() {
        int total = 0;
        for (int granted : reservations.values()) total += granted;
        return total;
    }

    /** 可分配库存 {@code N - R}：可供尚未受理的作业申请的份数 */
    public int getAvailableCount() {
        return getLevel().isClientSide() ? getSynchedData().get(AVAILABLE_ID)
                : Math.max(0, getAmmoCount() - localReservedTotal());
    }

    public int reservedFor(ReloadJob key) {
        return reservations.getOrDefault(key, 0);
    }

    /** 重入时沿用已承诺的数量。 */
    private int reserveCount(ReloadJob key, int wanted) {
        if (key == null || wanted <= 0) return 0;
        int existing = reservedFor(key);
        if (existing > 0) return existing;
        int granted = Math.min(getAvailableCount(), wanted);
        if (granted <= 0) return 0;
        reservations.put(key, granted);
        return granted;
    }

    @Override
    public int reserve(ReloadJob key) {
        if (getLevel().isClientSide() || key == null || !isOperational()
                || !key.spec.equals(attr.beltDefinition.spec())) return 0;
        return reserveCount(key, key.spec.length());
    }

    public void releaseReservation(ReloadJob key) {
        if (getLevel().isClientSide()) return;
        reservations.remove(key);
    }

    public int deliverReserved(ReloadJob key) {
        if (getLevel().isClientSide() || key == null) return 0;
        Integer granted = reservations.remove(key);
        if (granted == null || granted <= 0) return 0;
        setAmmoCount(runtimeAmmoCount - granted);
        applyDeliveryDelay();
        return granted;
    }

    /** 存量上限，来自型号的 {@code capacity} */
    @Override
    public int getCapacity() {
        return attr.staticAttribute.getCapacity();
    }

    /**
     * 此刻是否有可供<b>新作业</b>申请的弹药：本架可工作且可分配库存（{@code N - R}）大于零。<br>
     * 已有预留的作业不看这个值——那一份已经记在它名下（见 {@link #getAdvanceTicks(IAmmoConsumer)}）。
     */
    @Override
    public boolean hasAmmo() {
        return isOperational() && getAvailableCount() > 0;
    }

    /**
     * 本架此刻能否供货：自已启用、未摧毁（含 0%—30% 的恢复锁存）。<br>
     * 这是"能不能交"的实时判断，与"有没有弹"是两件事：空架但健康照常再生。
     */
    public boolean isOperational() {
        return isActive() && !isDestroyed();
    }

    /** 下一份交付的规格：{@code belt_definition} 本身，满额、回充运行态为零。调用方不得原地推进它。 */
    @Override
    public AmmoBelt getDeliverySpec() {
        return attr.beltDefinition;
    }

    /** 交付规格的弹链名（HUD 弹链选项卡用），不读库存，因此同一份规格的返回值恒定。 */
    @Override
    public String getLabel() {
        return attr.beltDefinition.displayLabel();
    }

    /** 下一发的弹种，{@code null} 表示无交付规格 */
    @Override
    @Nullable
    public ProjectileType getSuppliedType() {
        return AmmoBelt.resolve(getLevel(), attr.beltDefinition.nextRoundId());
    }

    /**
     * 交付后的暂停：{@code regen_delay} 作用于本架备用额度的继续生产，
     * 与已装 Belt 自身的 {@code recharge.regen_delay} 是两处独立状态。
     */
    private void applyDeliveryDelay() {
        float delay = attr.staticAttribute.getRegenDelay();
        if (delay <= 0f) return;
        regenDelayRemainingTicks = (int) (delay * 20f); // 秒 → tick
        // 延迟刷新时重置再生进度；库存已归零时保留已有进度（避免空仓丢进度）
        if (getAmmoCount() > 0) regenProgress = 0f;
    }

    @Override
    public boolean returnBelt(AmmoBelt belt) {
        return attr.beltDefinition.spec().equals(belt.spec()) && restore(belt.remaining());
    }

    @Override
    public boolean returnRound(ProjectileType round) {
        return attr.beltDefinition.ammoTypes().contains(round.getRegistryKey()) && restore(1);
    }

    /** 直接退膛的一发没有容器。成链退回先校验完整规格，避免在不同弹序之间转换库存。 */
    private boolean restore(int amount) {
        if (getLevel().isClientSide() || !isOperational() || amount < 0 || amount > getCapacity() - runtimeAmmoCount)
            return false;
        setAmmoCount(runtimeAmmoCount + amount);
        return true;
    }

    // ==================== 供弹（提供者） ====================

    /**
     * 交付能力：本架启用且未摧毁，与 {@link #isOperational()} 同一判据。<br>
     * 库存持有者没有独立的机构条件，"有没有可分配的弹"由 {@link #hasAmmo()} 表达。
     */
    @Override
    public boolean isSupplyOperational() {
        return isOperational();
    }

    /** 可申请的数量：{@code N - R}，已按身份预留的那一份不计入。 */
    @Override
    public int getRemainingCount() {
        return getAvailableCount();
    }

    @Override
    public boolean holdsReservation(ReloadJob key, int reservedCount) {
        return reservedCount > 0 && reservedFor(key) == reservedCount;
    }

    /** 没有作业时本架在忙哪一段：再生／回充阶段直接透了给显示层。 */
    @Override
    public IAmmoSupplier.ReloadPhase getRefillPhase() {
        return isOperational() ? getRegenPhase() : IAmmoSupplier.ReloadPhase.IDLE;
    }

    @Override
    public float getRefillProgress() {
        return getRegenProgress();
    }

    @Override
    public int getRefillRemainingTicks() {
        return getRemainingRegenTicks();
    }

    // ==================== 再生显示 ====================

    /**
     * 当前再生阶段：整批回充、逐发再生或空闲。给显示与机构的状态读取用，不表达"有没有被排上"。
     */
    public IAmmoSupplier.ReloadPhase getRegenPhase() {
        if (isBatchReloading) return IAmmoSupplier.ReloadPhase.REFILLING;
        if (isRegenerating()) return IAmmoSupplier.ReloadPhase.REGENERATING;
        return IAmmoSupplier.ReloadPhase.IDLE;
    }

    /** 当前再生阶段的剩余 tick。 */
    public int getRemainingRegenTicks() {
        return switch (getRegenPhase()) {
            case REFILLING -> Math.max(0, batchTotalTicks() - batchElapsedTicks);
            case REGENERATING -> regeneratingRemainingTicks();
            default -> 0;
        };
    }

    /**
     * 逐发再生还差多少 tick：再生延迟 + 按当前速率补完这一发。<br>
     * 速率中途变化时按新速率折算剩余。
     */
    private int regeneratingRemainingTicks() {
        float perMinute = attr.staticAttribute.getRegenPerMinute();
        if (perMinute <= 0f) return 0;
        int roundTicks = Math.max(1, (int) Math.ceil(1200f / perMinute));
        float remaining = Math.clamp(1f - regenProgress, 0f, 1f);
        return regenDelayRemainingTicks + (int) Math.ceil(remaining * roundTicks);
    }

    /**
     * 再生进度（0~1）。逐发再生时报这一发的积累比例，批量回充时报这一批的已完成比例；
     * 两种都不在时按"余量 / 容量"报储备水平。
     */
    public float getRegenProgress() {
        int cap = getCapacity();
        if (cap <= 0) return 0f;
        if (isBatchReloading) return progressOf(batchElapsedTicks, batchTotalTicks());
        if (isRegenerating()) return Math.clamp(regenProgress, 0f, 1f);
        return (float) getAmmoCount() / cap;
    }

    /** 动画查询与 HUD 共用实际库存及再生进度。 */
    @Override
    protected double readPresentationValue(String field) {
        if ("ammo".equals(field)) return getAmmoCount();
        if ("regen_progress".equals(field)) return regenerationProgress();
        return super.readPresentationValue(field);
    }

    /**
     * 当前再生动作的完成比例，空闲为 0。
     * <p>
     * 逐发与整批的判据与 {@link #getRegenPhase()} 同一套，但输入全部换成同步值：整批用的是同步的
     * 已消耗量与按型号现算的总时长，逐发用的是同步的这一发进度与同步库存。
     */
    private float regenerationProgress() {
        return isBatchReloading || isRegenerating() ? getRegenProgress() : 0f;
    }

    private boolean isRegenerating() {
        return attr.staticAttribute.isRegenRoundByRound()
                && attr.staticAttribute.getRegenPerMinute() > 0f
                && getAmmoCount() < getCapacity();
    }

    /** 经过 tick 数与总 tick 数折算成 0~1 的进度，并钳到区间内。 */
    private static float progressOf(int elapsedTicks, int totalTicks) {
        if (totalTicks <= 0) return 0f;
        return Math.clamp((float) elapsedTicks / totalTicks, 0f, 1f);
    }

    // ==================== 殉爆 ====================

    /**
     * 摧毁边沿：先作废进行中的再生，再按<b>实际库存</b>合成一次殉爆。
     * <p>
     * 触发点是框架的子系统摧毁边沿（{@link AbstractSubsystem#onTick()}），此时同步数据有效、
     * 弹药计数尚未被本次起爆消耗。该边沿不看宿主状态：残骸上的架归零照常起爆
     * （{@link #detonateStoredAmmo()} 只判库存与合成贡献），零件整体移除后子系统不再 tick，自然不会起爆。
     * <p>
     * <b>调用线程：</b>主线程。
     */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        clearRegenState();
        if (getLevel().isClientSide()) return;
        detonateStoredAmmo();
    }

    /**
     * 库存殉爆：按交付模板的配弹比例折算实际库存、合成贡献、清空库存并提交一次普通爆炸。
     * <p>
     * 合成范围是这一个库存单元：架只记数量不记弹序，因此按 {@code belt_definition} 的模式
     * 从模式起点统计实际发数（完整循环乘算，尾段逐发取型），混装弹种全部合成一次。
     * 每发弹药计入发射药贡献与各战斗部的被诱爆贡献；零贡献弹种照样计入库存总数，但不改变 D、S、W。
     * <p>
     * {@code P、D、J} 全为零时没有可生成爆炸的贡献，不消耗库存、不起爆。
     * 一旦判定需要起爆，本次快照的全部剩余弹药都被消耗（含零贡献弹种），计数归零且不产生掉落物。
     * <p>
     * <b>调用线程：</b>主线程（子系统摧毁边沿）。
     */
    private void detonateStoredAmmo() {
        int ammoCount = getAmmoCount();
        if (ammoCount <= 0) return;

        Map<ResourceLocation, Integer> roundsByType = AmmoBelt.countRounds(
                attr.beltDefinition.pattern(), 0, ammoCount);

        CookoffComposition composition = new CookoffComposition();
        for (Map.Entry<ResourceLocation, Integer> entry : roundsByType.entrySet()) {
            ProjectileType type = ProjectileType.get(getLevel(), entry.getKey());
            composition.addStoredRound(type, entry.getValue());
        }
        if (composition.isEmpty()) return;

        // 起爆位置：最近一次有效受击指认的 HitBox 局部形心；无来源回退宿主质心
        Vec3 origin = getLastDamageOrigin();
        // 爆点落在自身命中箱内部，该命中箱必须豁免，否则近距离满值穿深会吃掉整发爆炸
        Set<PenetrationKey> ignoredKeys = getCookoffIgnoredKeys();
        // 归属：打坏本架的那一击的 causing entity，殉爆继续算在同一个射手头上
        Entity attacker = getLastDamageAttacker();
        // 先消耗库存再交给普通爆炸服务：本次起爆后该单元不再有弹药可供
        setAmmoCount(0);
        // 库存归零之后，架内已预留的份额也没有弹可兑现：按身份整笔撤销，不留 R > N
        reservations.clear();
        ExplosionManager.get(getLevel()).detonate(
                origin, composition.toExplosionParams(), getLevel().random.nextLong(), ignoredKeys, attacker);
    }

    // ==================== 核心逻辑 ====================

    @Override
    public void onTick() {
        super.onTick();
        if (!isActive() || isDestroyed()) return;

        // ① 推进再生延迟计时器
        if (regenDelayRemainingTicks > 0) regenDelayRemainingTicks--;

        if (getLevel().isClientSide()) {
            if (regenDelayRemainingTicks > 0) return;
            if (isBatchReloading) batchElapsedTicks = Math.min(batchTotalTicks(), batchElapsedTicks + 1);
            else if (isRegenerating()) regenProgress = Math.min(1f, regenProgress + attr.staticAttribute.getRegenPerMinute() / 1200f);
            return;
        }

        // ② 弹药再生（延迟计时未结束时暂停再生）
        if (regenDelayRemainingTicks <= 0) {
            if (attr.staticAttribute.isRegenRoundByRound()) {
                tickRegenRoundByRound();
            } else {
                tickBatchReload();
            }
        }
    }

    /**
     * 作废进行中的那一批产出：清零逐发进度、批量冷却与再生延迟。<br>
     * 三个字段都表示"架内正在做的一批弹药"，架归零后它们不再有意义——留着会让修复后的
     * 第一个 tick 直接完成受损前那一批。批量模式已预扣的能量不退款，修复后按新批次重新计费。
     * <p>
     * <b>调用线程：</b>主线程。
     */
    private void clearRegenState() {
        regenProgress = 0f;
        batchElapsedTicks = 0;
        isBatchReloading = false;
        regenDelayRemainingTicks = 0;
    }

    /** 服务端按整发支付，缺电最多保留一发就绪进度。 */
    private void tickRegenRoundByRound() {
        float perMinute = attr.staticAttribute.getRegenPerMinute();
        if (perMinute <= 0f) return;
        if (getAmmoCount() >= getCapacity()) return;

        // 20 tick/s × 60 s = 1200 tick/min
        regenProgress += perMinute / 1200f;

        while (regenProgress >= 1.0f && getAmmoCount() < getCapacity()) {
            if (!payForOneRound()) {
                regenProgress = 1f;
                break;
            }
            produceRounds(1);
            regenProgress -= 1.0f;
        }
        if (runtimeAmmoCount >= getCapacity()) regenProgress = 0f;
    }

    private boolean payForOneRound() {
        float energyCost = attr.staticAttribute.getEnergyCostPerRound();
        if (energyCost <= 0f) return true;
        return tryConsumeEnergy(energyCost);
    }

    private void produceRounds(int rounds) {
        if (rounds <= 0) return;
        setAmmoCount(runtimeAmmoCount + rounds);
    }

    /**
     * 批量再生的总 tick 数：按<b>当前</b>再生速率与容量现算。<br>
     * 现算而不是在触发时记下，是为了让速率变化对进行中的这一批同样生效；
     * 公式为 容量 ÷ 每分钟再生次数 × 1200 tick（1200 = 20 tick/s × 60 s）。
     */
    private int batchTotalTicks() {
        float perMinute = attr.staticAttribute.getRegenPerMinute();
        if (perMinute <= 0f) return 1;
        return Math.max(1, (int) (getCapacity() / perMinute * 1200));
    }

    /** 整批回充开始前一次性支付，进度结束后才入库。 */
    private void tickBatchReload() {
        if (getAmmoCount() == 0 && !isBatchReloading) {
            float perMinute = attr.staticAttribute.getRegenPerMinute();
            if (perMinute <= 0f) return;

            // 扣除整批能量（客户端不扣，也不自建这一批）
            float totalEnergy = getCapacity() * attr.staticAttribute.getEnergyCostPerRound();
            if (totalEnergy > 0f) {
                if (!tryConsumeEnergy(totalEnergy)) return; // 能量不够整批，等下一 tick 再试
            }

            // 冷却时长由 batchTotalTicks() 现算，这里只把已消耗量归零；
            // 本次 tick 随即计入一格，因此"触发那一 tick 本身算作冷却的第一 tick"
            batchElapsedTicks = 0;
            isBatchReloading = true;
        }

        if (isBatchReloading) {
            batchElapsedTicks++;
            if (batchElapsedTicks >= batchTotalTicks()) {
                isBatchReloading = false;
                batchElapsedTicks = 0;
                produceRounds(getCapacity() - runtimeAmmoCount);
            }
        }
    }

    /**
     * 尝试从 EnergyGrid 消耗能量。
     *
     * @param amount 请求消耗的能量 (J)
     * @return true 表示实际消耗到了指定能量
     */
    private boolean tryConsumeEnergy(float amount) {
        EnergyGrid grid = getOwner().getEnergyGrid();
        if (grid == null) return false;
        return grid.tryPay(amount);
    }

    // ==================== 发现 ====================

    /**
     * 本架接受的供弹频道。<br>
     * 上游查询有两种到达方式：机构按名字直接指向本架（第一跳直连，不经频道筛选），或经 Part 总线
     * 广播到本架。后者按这张表筛选，因此型号里写下的 {@code ammo_discovery_inputs} 必须在这里生效。
     */
    @Override
    public List<String> getAcceptedChannels() {
        return attr.ammoDiscoveryInputs;
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        return Map.of();
    }

    /** 发布离散边界。中间帧允许显示进度前进，发数和可分配量只能由服务端写入。 */
    private void publishRegenState() {
        if (getLevel().isClientSide()) return;
        var data = getSynchedData();
        data.set(REGEN_PROGRESS_ID, regenProgress);
        data.set(BATCH_ELAPSED_ID, batchElapsedTicks);
        data.set(BATCH_ACTIVE_ID, isBatchReloading);
        data.set(REGEN_DELAY_ID, regenDelayRemainingTicks);
    }

    @Override
    public void forEachSyncedValue(java.util.function.Consumer<SynchedEntityData.DataValue<?>> consumer) {
        super.forEachSyncedValue(value -> {
            int id = value.id();
            if (id == AMMO_COUNT_ID.id()) consumer.accept(SynchedEntityData.DataValue.create(AMMO_COUNT_ID, runtimeAmmoCount));
            else if (id == AVAILABLE_ID.id()) consumer.accept(SynchedEntityData.DataValue.create(AVAILABLE_ID, getAvailableCount()));
            else if (id == REGEN_PROGRESS_ID.id()) consumer.accept(SynchedEntityData.DataValue.create(REGEN_PROGRESS_ID, regenProgress));
            else if (id == BATCH_ELAPSED_ID.id()) consumer.accept(SynchedEntityData.DataValue.create(BATCH_ELAPSED_ID, batchElapsedTicks));
            else if (id == BATCH_ACTIVE_ID.id()) consumer.accept(SynchedEntityData.DataValue.create(BATCH_ACTIVE_ID, isBatchReloading));
            else if (id == REGEN_DELAY_ID.id()) consumer.accept(SynchedEntityData.DataValue.create(REGEN_DELAY_ID, regenDelayRemainingTicks));
            else consumer.accept(value);
        });
    }

    private boolean regenerating;

    @Override
    public void onPostTick() {
        super.onPostTick();
        if (getLevel().isClientSide()) return;
        var data = getSynchedData();
        boolean running = isActive() && !isDestroyed() && (isRegenerating() || isBatchReloading);
        if (running != regenerating || runtimeAmmoCount != data.get(AMMO_COUNT_ID)
                || isBatchReloading != data.get(BATCH_ACTIVE_ID)
                || (regenDelayRemainingTicks > 0) != (data.get(REGEN_DELAY_ID) > 0)
                || (regenProgress >= 1f) != (data.get(REGEN_PROGRESS_ID) >= 1f))
            publishRegenState();
        regenerating = running;
        data.set(AMMO_COUNT_ID, runtimeAmmoCount);
        data.set(AVAILABLE_ID, getAvailableCount());
    }

    @Override
    public void onSyncedDataUpdated(List<SynchedEntityData.DataValue<?>> values) {
        super.onSyncedDataUpdated(values);
        if (!getLevel().isClientSide()) return;
        var data = getSynchedData();
        for (var value : values) {
            int id = value.id();
            if (id != AMMO_COUNT_ID.id() && id != REGEN_PROGRESS_ID.id() && id != BATCH_ELAPSED_ID.id()
                    && id != BATCH_ACTIVE_ID.id() && id != REGEN_DELAY_ID.id()) continue;
            runtimeAmmoCount = data.get(AMMO_COUNT_ID);
            regenProgress = data.get(REGEN_PROGRESS_ID);
            batchElapsedTicks = data.get(BATCH_ELAPSED_ID);
            isBatchReloading = data.get(BATCH_ACTIVE_ID);
            regenDelayRemainingTicks = data.get(REGEN_DELAY_ID);
            break;
        }
    }

    @Override
    public void loadData(net.minecraft.nbt.CompoundTag data) {
        super.loadData(data);
        if (data.contains("ammo_count")) setAmmoCount(data.getInt("ammo_count"));
        if (data.contains("regen_progress")) regenProgress = data.getFloat("regen_progress");
        if (data.contains("batch_elapsed")) batchElapsedTicks = data.getInt("batch_elapsed");
        if (data.contains("is_batch_reloading")) isBatchReloading = data.getBoolean("is_batch_reloading");
        if (data.contains("regen_delay_remaining")) regenDelayRemainingTicks = data.getInt("regen_delay_remaining");
        // 在途作业不入存档，读档后重新受理。
        reservations.clear();
        publishRegenState();
        // 恢复锁存下不把上一段生命周期的那批产出带进来：存档可能写在归零的同一 tick
        // （那时摧毁边沿还没走，onDestroyed 的清理来不及发生），读档也不会补发摧毁回调
        if (isDestroyed()) clearRegenState();
    }

    @Override
    public net.minecraft.nbt.CompoundTag saveData(net.minecraft.nbt.CompoundTag data) {
        super.saveData(data);
        data.putInt("ammo_count", getAmmoCount());
        data.putFloat("regen_progress", regenProgress);
        data.putInt("batch_elapsed", isBatchReloading ? batchElapsedTicks : 0);
        data.putBoolean("is_batch_reloading", isBatchReloading);
        data.putInt("regen_delay_remaining", regenDelayRemainingTicks);
        return data;
    }

    // ==================== 声源位置 ====================

    @Override
    public Vec3 getPosition(java.util.UUID uuid) {
        return SparkMathKt.toVec3(getSubPart().getPosition());
    }

    @Override
    public Vec3 getSpeed(java.util.UUID uuid) {
        return SparkMathKt.toVec3(getSubPart().getLinearVelocity());
    }
}
