package io.github.sweetzonzi.machine_max.common.mech.energy;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import lombok.Getter;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 全载具共享的电力能量网——总线模式
 *
 * <p>各子系统将自己挂载到电网上：生产者向电网供电，消费者从电网取电，储存者双向参与。
 * 整个电网的供需在一个 tick 内自动平衡，UGC 作者无需手动配置任何传播路径。</p>
 */
public class EnergyGrid {

    // ── 注册管理 ──
    private final java.util.concurrent.locks.ReentrantLock storageWrites = new java.util.concurrent.locks.ReentrantLock();

    /**
     * 主线程的整笔即时支付。物理步正在结算时本刻不支付，下一业务刻再尝试。
     * 在同一写入边界内先核实余额，避免部分扣电或两管同时花掉同一份电。
     */
    public boolean tryPay(float amount) {
        if (amount == 0) return true;
        if (!(amount > 0) || !Float.isFinite(amount) || !storageWrites.tryLock()) return false;
        try {
            return payLocked(amount, null, true);
        } finally {
            storageWrites.unlock();
        }
    }

    /**
     * 权威物理线程在连续负载结算前预付一次固定出力。等待正在进行的写入完成后按余额判定。
     *
     * @param amount 预付能量，J。零能耗无须储能器
     * @return 整笔成功时为真，失败时不改变任何余额
     */
    public boolean tryPayPhysics(float amount) {
        return tryPayPhysics(amount, null);
    }

    /**
     * 物理线程预扣一次点火所需的能量，记录各储能器的实际扣款，供交付失败时原路退回。
     *
     * @param amount 单次能量，J
     * @param receipt 本设备独占的付款凭据，传 null 表示即时结清
     * @return 已整付时为真，余额不足时零扣款
     */
    public boolean tryPayPhysics(float amount, Prepayment receipt) {
        if (receipt != null && receipt.grid != null) throw new IllegalStateException("Unsettled prepayment");
        if (amount == 0) return true;
        if (!(amount > 0) || !Float.isFinite(amount)) return false;
        storageWrites.lock();
        try {
            return payLocked(amount, receipt, true);
        } finally {
            storageWrites.unlock();
        }
    }

    /**
     * 物理线程按即时支付的储能器顺序核对余额，不扣款或预留。其他设备可以在正式支付前消费余额。
     *
     * @param amount 单次用能，J，有限非负值
     * @return 当前可以整付时为真，非法输入返回假
     */
    public boolean canPayPhysics(float amount) {
        if (amount == 0) return true;
        if (!(amount > 0) || !Float.isFinite(amount)) return false;
        storageWrites.lock();
        try {
            return payLocked(amount, null, false);
        } finally {
            storageWrites.unlock();
        }
    }

    /** 储能写锁内只保留待确认的预付，防止同一步充电占用退款所需的容量。 */
    private final List<Prepayment> pendingPayments = new ArrayList<>();

    /**
     * 主线程与物理线程在储能写锁内查询可充空间。
     *
     * @param cell 目标储能器
     * @return 扣除待确认预付后，可用于充电的容量，J
     */
    private float chargeRoom(IEnergyStorage cell) {
        float room = cell.getMaxStoredEnergy() - cell.getStoredEnergy();
        for (int i = 0; i < pendingPayments.size(); i++) {
            var payment = pendingPayments.get(i);
            for (int k = 0; k < payment.count; k++) {
                if (payment.banks.cells[k] == cell) {
                    room -= payment.debits[k];
                    break;
                }
            }
        }
        return Math.max(0, room);
    }

    /** 物理线程复用的本步预付明细。储能器即使在步中被拆下，退款也只交还实际付款者。 */
    public static final class Prepayment {
        private EnergyGrid grid;
        private Banks banks;
        private float[] debits = new float[0];
        private int count;

        /**
         * 物理线程按实际交付结果结清一次付款，空凭据没有副作用。
         *
         * @param delivered 交付成功保留扣款，交付失败退回每个储能器的实扣电量
         */
        public void settle(boolean delivered) {
            if (grid == null) return;
            grid.storageWrites.lock();
            try {
                grid.pendingPayments.remove(this);
                if (!delivered) {
                    for (int i = 0; i < count; i++) {
                        if (debits[i] > 0) banks.cells[i].onEnergyStored(debits[i]);
                    }
                    grid.updateStoredSnapshot();
                }
            } finally {
                grid.storageWrites.unlock();
                grid = null;
                banks = null;
            }
        }
    }

    /**
     * 两端共用储能写锁。先在同一份储能器名单上列出扣款，余额充足才提交，避免二次查询时状态漂移。
     *
     * @param amount 有限正能量，J
     * @param receipt 物理线程的可撤销预付凭据，立即支付时为空
     * @param commit 为真时提交扣款，为假时只核对余额
     * @return 余额足够整付时为真
     */
    private boolean payLocked(float amount, Prepayment receipt, boolean commit) {
        Banks banks = installed;
        double remaining = amount;
        int count = 0;
        while (count < banks.cells.length && remaining > 0) {
            IEnergyStorage cell = banks.cells[count];
            float balance = cell.isElectricActive() ? cell.getStoredEnergy() : 0;
            float debit = balance > 0 && Float.isFinite(balance) ? (float) Math.min(remaining, balance) : 0;
            if (commit) banks.debits[count] = debit;
            count++;
            if (balance >= remaining && debit > 0) remaining = 0;
            else remaining -= debit;
        }
        if (remaining > 0) return false;
        if (!commit) return true;
        if (receipt != null) {
            if (receipt.debits.length < count) receipt.debits = new float[count];
            System.arraycopy(banks.debits, 0, receipt.debits, 0, count);
            receipt.grid = this;
            receipt.banks = banks;
            receipt.count = count;
            pendingPayments.add(receipt);
        }
        for (int i = 0; i < count; i++) {
            if (banks.debits[i] > 0) banks.cells[i].onEnergyStored(-banks.debits[i]);
        }
        return true;
    }

    private final Set<IEnergyProducer> producers = new CopyOnWriteArraySet<>();
    private final Set<IEnergyConsumer> consumers = new CopyOnWriteArraySet<>();

    // ── 电网当前状态 ──
    @Getter
    private float totalProduction = 0;       // 当前总发电功率 (W)
    @Getter
    private float totalConsumption = 0;      // 当前总耗电功率 (W)
    @Getter
    private float totalStoredEnergy = 0;     // 电网总储能 (J)
    @Getter
    private float maxStoredEnergy = 0;       // 电网总储能上限 (J)

    // ── 各消费者满足率 ──
    private final ConcurrentMap<IEnergyConsumer, Float> supplyRatios = new ConcurrentHashMap<>();

    // 主线程发布储能器名单。本步的预留和退回始终落在同一组实例上。
    private static final class Banks {
        final IEnergyStorage[] cells;
        final double[] drawn, charged, held;
        final float[] debits;
        Banks(Set<IEnergyConsumer> members) {
            cells = members.stream().filter(IEnergyStorage.class::isInstance).toArray(IEnergyStorage[]::new);
            debits = new float[cells.length];
            drawn = new double[cells.length];
            charged = new double[cells.length];
            held = new double[cells.length];
        }
    }

    private volatile Banks installed = new Banks(consumers);
    private Banks stepBanks;
    private double requested, reserved, used, recovery;

    /** @return 装配体是否安装了储能器，断电和停用的电池也计入。 */
    public boolean hasStorage() { return installed.cells.length > 0; }

    /**
     * 物理线程汇总同一子步所有驱动器的功率请求。
     * @param watts 有限非负功率，W
     */
    public void requestTraction(double watts) {
        if (watts > 0 && Double.isFinite(watts)) requested += watts;
    }

    /**
     * 物理线程在常规负载结算后锁定本步可用电量。锁只覆盖账务操作，求解期间可支付其他负载。
     * @param dt 本步秒数
     */
    public void reserveTraction(double dt) {
        if (requested <= 0) return;
        storageWrites.lock();
        try {
            Banks b = stepBanks == null ? installed : stepBanks;
            stepBanks = b;
            requested *= dt;
            for (int i = 0; i < b.cells.length; ++i) {
                IEnergyStorage cell = b.cells[i];
                b.held[i] = 0;
                if (!cell.isElectricActive()) continue;
                double budget = Math.min(requested - reserved, cell.getMaxDischargeRate() * dt - b.drawn[i]);
                float draw = (float) Math.min(budget, cell.getStoredEnergy());
                if (!(draw > 0)) continue;
                cell.onEnergyStored(-draw);
                b.held[i] = draw;
                reserved += draw;
            }
        } finally {
            storageWrites.unlock();
        }
    }

    /** @return 物理线程本步各驱动器共用的供电比例，范围 0 到 1。 */
    public double tractionRatio() { return requested > 0 ? Math.min(1, reserved / requested) : 0; }

    /**
     * 物理线程按实际转角记账。外部冲击造成的超额做功由电机带到下一步优先支付。
     * @param joules 电机实际用电，负数表示已经扣除发电损耗的回充
     * @return 超出预留电量的欠额，J
     */
    public double useTraction(double joules) {
        if (joules < 0) {
            recovery -= joules;
            return 0;
        }
        double paid = Math.min(reserved - used, joules);
        used += paid;
        return joules - paid;
    }

    /**
     * 物理线程退回未用预留并限功率回充，未求解的分量全额退款。
     * @param dt 本步秒数
     */
    public void settleTraction(double dt) {
        if (requested == 0 && recovery == 0) return;
        storageWrites.lock();
        try {
            Banks b = stepBanks;
            double keep = used;
            double accepted = 0;
            for (int i = 0; b != null && i < b.cells.length; ++i) {
                IEnergyStorage cell = b.cells[i];
                double debit = Math.min(b.held[i], keep);
                keep -= debit;
                double refund = b.held[i] - debit;
                if (refund > 0) cell.onEnergyStored((float) refund);
                if (!cell.isElectricActive()) continue;
                double room = Math.min(chargeRoom(cell),
                        cell.getMaxChargeRate() * dt - b.charged[i]);
                double regen = Math.min(room, recovery - accepted);
                if (regen > 0) {
                    cell.onEnergyStored((float) regen);
                    accepted += regen;
                }
                b.held[i] = 0;
            }
            totalConsumption += (float) (used / dt);
            totalProduction += (float) (accepted / dt);
            updateStoredSnapshot();
        } finally {
            requested = reserved = used = recovery = 0;
            storageWrites.unlock();
        }
    }

    // ── 注册与注销 ──

    public void registerProducer(IEnergyProducer producer) {
        if (!(producer instanceof IEnergyStorage)) producers.add(producer);
    }

    public void registerConsumer(IEnergyConsumer consumer) {
        if (!(consumer instanceof IEnergyStorage) && !consumer.requiresPowerConnection()) return;
        if (consumers.add(consumer) && consumer instanceof IEnergyStorage) installed = new Banks(consumers);
    }

    public void unregisterProducer(IEnergyProducer producer) {
        producers.remove(producer);
    }

    public void unregisterConsumer(IEnergyConsumer consumer) {
        if (consumers.remove(consumer) && consumer instanceof IEnergyStorage) installed = new Banks(consumers);
        supplyRatios.remove(consumer);
    }

    public void rebuildFrom(Collection<AbstractSubsystem> subsystems) {
        producers.clear();
        consumers.clear();
        supplyRatios.clear();

        for (AbstractSubsystem sub : subsystems) {
            if (sub instanceof IEnergyProducer p && !(p instanceof IEnergyStorage) && p.isElectricActive()) {
                producers.add(p);
            }
            if (sub instanceof IEnergyConsumer c
                    && (c instanceof IEnergyStorage || c.requiresPowerConnection() && c.isElectricActive())) {
                consumers.add(c);
            }
        }
        installed = new Banks(consumers);
    }

    // ── 电网状态查询 ──

    /** 电力是否充足（总产能 >= 总需求） */
    public boolean isPowerSufficient() {
        return totalProduction >= totalConsumption;
    }

    /**
     * 查询某个消费者的电力满足率
     *
     * @return 0.0~1.0，表示需求被满足的比例
     */
    public float getSupplyRatio(IEnergyConsumer consumer) {
        return supplyRatios.getOrDefault(consumer, 0f);
    }

    /**
     * 查询某个消费者的当前剩余储能比例
     *
     * @return 0.0~1.0
     */
    public float getStoredRatio(IEnergyStorage storage) {
        float max = storage.getMaxStoredEnergy();
        if (max <= 0) return 0;
        return storage.getStoredEnergy() / max;
    }

    /**
     * 查询当前立即可用的储能总量 (J)，用于瞬时用电（如武器开火）
     *
     * @return 所有储存者当前储能之和
     */
    public float getAvailableEnergy() {
        float total = 0;
        for (IEnergyConsumer c : consumers) {
            if (c instanceof IEnergyStorage s && s.isElectricActive()) {
                total += s.getStoredEnergy();
            }
        }
        return total;
    }

    /**
     * 立即从储能中扣减指定能量，用于瞬时用电（如武器开火）
     *
     * <p>按各储存者当前储能比例分摊扣减。此方法可在任意时候调用（如 {@code onTick}），
     * 不依赖每 tick 的电网结算。</p>
     *
     * @param requested 请求消耗的能量 (J)
     * @return 实际消耗的能量 (J)，可能少于请求值（储能不足时）
     */
    public float consumeEnergy(float requested) {
        storageWrites.lock();
        try {
            return consumeEnergyLocked(requested);
        } finally {
            storageWrites.unlock();
        }
    }

    private float consumeEnergyLocked(float requested) {
        if (requested <= 0) return 0;

        // 收集所有激活且有储能的储存者
        List<IEnergyStorage> storages = new ArrayList<>();
        float totalStored = 0;
        for (IEnergyConsumer c : consumers) {
            if (c instanceof IEnergyStorage s && s.isElectricActive()) {
                float stored = s.getStoredEnergy();
                if (stored > 0) {
                    storages.add(s);
                    totalStored += stored;
                }
            }
        }

        if (totalStored <= 0) return 0;

        float remaining = requested;
        for (int i = 0; i < storages.size(); i++) {
            IEnergyStorage s = storages.get(i);
            float stored = s.getStoredEnergy();
            if (stored <= 0) continue;

            // 按储能比例分摊，最后一个储存者承担所有余量
            float take;
            if (i == storages.size() - 1) {
                take = Math.min(stored, remaining);
            } else {
                float proportion = stored / totalStored;
                take = Math.min(stored, remaining * proportion);
            }
            s.onEnergyStored(-take);
            remaining -= take;
            if (remaining <= 0) break;
        }

        return requested - remaining;
    }

    /**
     * 为电网补充指定焦耳的能量，按各储存者剩余容量比例分配
     *
     * <p>用于外部能量源（如太阳能板、创造模式调试），不依赖每 tick 的电网结算。
     * 补充能量不受储存者充电功率限制，但受最大容量限制。</p>
     *
     * @param energy 要补充的能量 (J)
     * @return 实际补充的能量 (J)，可能少于请求值（所有储存者都满时）
     */
    public float addEnergy(float energy) {
        storageWrites.lock();
        try {
            return addEnergyLocked(energy);
        } finally {
            storageWrites.unlock();
        }
    }

    private float addEnergyLocked(float energy) {
        if (energy <= 0) return 0;

        // 收集所有激活的储存者，计算剩余可充容量
        List<IEnergyStorage> storages = new ArrayList<>();
        float totalRemainingCapacity = 0;
        for (IEnergyConsumer c : consumers) {
            if (c instanceof IEnergyStorage s && s.isElectricActive()) {
                float remaining = chargeRoom(s);
                if (remaining > 0) {
                    storages.add(s);
                    totalRemainingCapacity += remaining;
                }
            }
        }

        if (totalRemainingCapacity <= 0) return 0;

        float remaining = Math.min(energy, totalRemainingCapacity);
        float added = 0;
        for (int i = 0; i < storages.size(); i++) {
            IEnergyStorage s = storages.get(i);
            float capacityRemaining = chargeRoom(s);
            if (capacityRemaining <= 0) continue;

            float take;
            if (i == storages.size() - 1) {
                take = Math.min(capacityRemaining, remaining);
            } else {
                float proportion = capacityRemaining / totalRemainingCapacity;
                take = Math.min(capacityRemaining, remaining * proportion);
            }
            s.onEnergyStored(take);
            added += take;
            remaining -= take;
            if (remaining <= 0) break;
        }

        return added;
    }

    // ── 每 tick 结算 ──

    /**
     * 每物理 tick 结算一次电力供需
     *
     * @param tps 每秒物理 tick 数
     */
    public void prePhysicsTick(float tps) {
        storageWrites.lock();
        try {
            Banks b = stepBanks = installed;
            if (consumers.size() == b.cells.length && producers.isEmpty()) {
                // 纯储能母线只需更新电量。电驱预留在各电机申报需求后统一执行。
                totalProduction = totalConsumption = 0;
                for (int i = 0; i < b.cells.length; ++i) b.drawn[i] = b.charged[i] = 0;
                updateStoredSnapshot();
                return;
            }
            for (int i = 0; i < b.cells.length; ++i) b.drawn[i] = b.cells[i].getStoredEnergy();
            prePhysicsTickLocked(tps);
            for (int i = 0; i < b.cells.length; ++i) {
                double debit = b.drawn[i] - b.cells[i].getStoredEnergy();
                b.drawn[i] = Math.max(0, debit);
                b.charged[i] = Math.max(0, -debit);
            }
        } finally {
            storageWrites.unlock();
        }
    }

    private void prePhysicsTickLocked(float tps) {
        if (!(tps > 0) || !Float.isFinite(tps)) return;

        // 第一步：收集所有有效参与者的需求与产能
        List<IEnergyConsumer> activeConsumers = new ArrayList<>();
        float totalContinuousDemand = 0;

        List<IEnergyProducer> activeProducers = new ArrayList<>();
        float totalProdCapacity = 0;

        // 储存者单独分组：作为消费者（充电）和生产者（放电）
        List<IEnergyStorage> chargingStorages = new ArrayList<>();
        float totalChargeDemand = 0;
        List<IEnergyStorage> dischargingStorages = new ArrayList<>();
        float totalDischargeCapacity = 0;

        for (IEnergyConsumer c : consumers) {
            if (!c.isElectricActive()) continue;

            if (c instanceof IEnergyStorage storage) {
                // 储存者根据当前储能状态决定充放电
                float ratio = storage.getStoredEnergy() / Math.max(storage.getMaxStoredEnergy(), 1f);
                if (ratio < 0.99f) {
                    // 需要充电，作为消费者参与
                    float chargeCapacity = Math.min(storage.getMaxChargeRate(), chargeRoom(storage) * tps);
                    if (chargeCapacity > 0) {
                        chargingStorages.add(storage);
                        totalChargeDemand += chargeCapacity;
                    }
                }
                // 本步实际可供功率同时受余额和额定放电速率限制。
                float dischargeRate = Math.min(storage.getMaxDischargeRate(), storage.getStoredEnergy() * tps);
                if (dischargeRate > 0 && Float.isFinite(dischargeRate)) {
                    dischargingStorages.add(storage);
                    totalDischargeCapacity += dischargeRate;
                }
            } else {
                float demand = c.getPowerDemand();
                if (demand > 0) {
                    activeConsumers.add(c);
                    totalContinuousDemand += demand;
                }
            }
        }

        for (IEnergyProducer p : producers) {
            if (!p.isElectricActive()) continue;
            float capacity = p.getProductionCapacity();
            if (capacity > 0) {
                activeProducers.add(p);
                totalProdCapacity += capacity;
            }
        }

        // 第二步：分配电力
        // 确定生产者需要产出多少——恰好满足消费者 + 尽可能充电，但不超过自身产能
        float productionNeeded = Math.min(totalProdCapacity, totalContinuousDemand + totalChargeDemand);
        float productionDelivered = 0;

        if (totalProdCapacity > 0) {
            // 按产能比例分摊生产量
            float remainingProduction = productionNeeded;
            for (int i = 0; i < activeProducers.size(); i++) {
                IEnergyProducer p = activeProducers.get(i);
                float capacity = p.getProductionCapacity();
                float actual;
                if (i == activeProducers.size() - 1) {
                    actual = Math.min(capacity, remainingProduction);
                } else {
                    float proportion = capacity / totalProdCapacity;
                    actual = Math.min(capacity, productionNeeded * proportion);
                }
                p.onPowerProduced(actual);
                productionDelivered += actual;
                remainingProduction -= actual;
            }
        }

        // 先满足消费者（持续需求），电力可能来自生产者，不足部分由储能补充
        float consumerFulfillable = productionDelivered + totalDischargeCapacity;
        float consumerDemand = totalContinuousDemand;

        if (consumerFulfillable >= consumerDemand) {
            // ── 消费者需求可完全满足 ──
            for (IEnergyConsumer c : activeConsumers) {
                float demand = c.getPowerDemand();
                c.onPowerSupplied(demand);
                supplyRatios.put(c, 1f);
            }
            // 不足部分从储能放电
            float shortfall = Math.max(0, consumerDemand - productionDelivered);
            distributeDischarge(shortfall, dischargingStorages, totalDischargeCapacity, tps);
            // 剩余产能给电池充电
            float chargeAvailable = Math.max(0, productionDelivered - consumerDemand);
            distributeCharge(chargeAvailable, chargingStorages, totalChargeDemand, tps);

            this.totalProduction = productionDelivered;
            this.totalConsumption = consumerDemand + Math.min(chargeAvailable, totalChargeDemand);
        } else {
            // ── 消费者需求无法完全满足 ──
            // 储能全力放电
            float dischargeUsed = distributeDischarge(totalDischargeCapacity, dischargingStorages, totalDischargeCapacity, tps);
            float totalAvailable = productionDelivered + dischargeUsed;

            // 按优先级削减
            activeConsumers.sort((a, b) -> Float.compare(b.getPriority(), a.getPriority()));
            float remaining = totalAvailable;
            for (int i = 0; i < activeConsumers.size(); i++) {
                IEnergyConsumer c = activeConsumers.get(i);
                float demand = c.getPowerDemand();
                if (remaining <= 0) {
                    c.onPowerSupplied(0);
                    supplyRatios.put(c, 0f);
                } else if (i == activeConsumers.size() - 1) {
                    float allocated = Math.min(demand, remaining);
                    c.onPowerSupplied(allocated);
                    supplyRatios.put(c, demand > 0 ? allocated / demand : 1f);
                    remaining -= allocated;
                } else {
                    float allocated = Math.min(demand, remaining * 0.5f);
                    c.onPowerSupplied(allocated);
                    supplyRatios.put(c, demand > 0 ? allocated / demand : 1f);
                    remaining -= allocated;
                }
            }

            // 电力不足，无法充电
            for (IEnergyStorage s : chargingStorages) {
                s.onEnergyStored(0);
            }

            this.totalProduction = productionDelivered + dischargeUsed;
            this.totalConsumption = this.totalProduction;
        }

        // 更新电网状态快照
        updateStoredSnapshot();
    }

    // ── 内部辅助 ──

    private void updateStoredSnapshot() {
        totalStoredEnergy = 0;
        maxStoredEnergy = 0;
        for (IEnergyStorage s : installed.cells) {
            totalStoredEnergy += s.getStoredEnergy();
            maxStoredEnergy += s.getMaxStoredEnergy();
        }
    }

    /**
     * 按比例从储存者放电
     *
     * @param requested  请求的放电功率 (W)
     * @param storages   放电候选储存者
     * @return 实际放电功率
     */
    private float distributeDischarge(float requested, List<IEnergyStorage> storages, float totalCapacity, float tps) {
        if (requested <= 0 || storages.isEmpty() || totalCapacity <= 0) return 0;
        float remaining = requested;
        for (int i = 0; i < storages.size(); i++) {
            IEnergyStorage s = storages.get(i);
            float rate = Math.min(s.getMaxDischargeRate(), s.getStoredEnergy() * tps);
            if (rate <= 0) continue;
            // 每份比例都以原请求为基数，末台吸收舍入误差。
            float share = i == storages.size() - 1 ? remaining : requested * (rate / totalCapacity);
            float actual = Math.min(rate, Math.min(remaining, share));
            float deltaEnergy = -actual / tps;
            if (-deltaEnergy > s.getStoredEnergy()) {
                deltaEnergy = -s.getStoredEnergy();
                actual = s.getStoredEnergy() * tps;
            }
            s.onEnergyStored(deltaEnergy);
            remaining -= actual;
            if (remaining <= 0) break;
        }
        return requested - remaining;
    }

    /**
     * 按比例给储存者充电
     *
     * @param available 可用于充电的功率 (W)
     * @param storages  充电候选储存者
     */
    private void distributeCharge(float available, List<IEnergyStorage> storages, float totalDemand, float tps) {
        if (available <= 0 || storages.isEmpty() || totalDemand <= 0) return;
        float remaining = available;
        for (int i = 0; i < storages.size(); i++) {
            IEnergyStorage s = storages.get(i);
            float wanted = s.getMaxChargeRate();
            float ratio = totalDemand > 0 ? wanted / totalDemand : 0;
            float actual = Math.min(wanted, remaining * ratio);
            float deltaEnergy = actual / tps;
            float maxDelta = chargeRoom(s);
            deltaEnergy = Math.min(deltaEnergy, maxDelta);
            if (deltaEnergy > 0) {
                s.onEnergyStored(deltaEnergy);
                remaining -= actual;
            }
            if (remaining <= 0) break;
        }
    }
}
