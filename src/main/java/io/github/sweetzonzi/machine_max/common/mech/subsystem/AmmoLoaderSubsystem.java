package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.sound.ISoundSpreader;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AmmoLoaderSubsystemAttr;
import net.minecraft.sounds.SoundEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 服务端装弹机。人工准备阶段只认领乘员，进入机械阶段才按并发配置占槽。
 * 进度与预留由接收者管理，客户端按确认的声音标记读取本机配置。
 */
public class AmmoLoaderSubsystem extends BasicSubsystem implements IAmmoTransporter, ISoundSpreader {

    public final AmmoLoaderSubsystemAttr attr;

    /** 机械槽按作业实例释放，避免旧作业回调误删新占用。 */
    private final Map<IAmmoConsumer, ReloadJob> claimedJobs = new LinkedHashMap<>();

    private final List<Map.Entry<String, SoundEvent>> humanMarkers, machineMarkers;

    List<Map.Entry<String, SoundEvent>> markers(ReloadJob.Stage stage) {
        return stage == ReloadJob.Stage.HUMAN ? humanMarkers : machineMarkers;
    }

    /**
     * 本机查询得到的上游弹药架，按到达顺序保存；结构变化时整体重建。<br>
     * 只含库存持有者，且不含本机自身。
     */
    private final List<RegenAmmoRackSubsystem> upstreams = new ArrayList<>();

    /** {@link #upstreams} 的只读视图：喂弹线每 tick 被路由枚举，避免每次复制 */
    private final List<IAmmoSupplier> feedSources = Collections.unmodifiableList(upstreams);

    /**
     * 人工段的用人：座位发现、执行者认领与岗位倍率。<br>
     * 发射器在人力直取路径上需要同一份东西，因此选人口径只有 {@link LoaderRoster} 一处。
     */
    private final LoaderRoster loaders;

    public AmmoLoaderSubsystem(ISubsystemHost owner, String name, AmmoLoaderSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        humanMarkers = ReloadSoundMarkers.ordered(attr.staticAttribute.getHumanProgressSounds());
        machineMarkers = ReloadSoundMarkers.ordered(attr.staticAttribute.getProgressSounds());
        this.loaders = new LoaderRoster(this, attr.loaderDiscoveryTargets,
                attr.loaderTimeMultipliers);
    }

    // ==================== 上游与人员发现 ====================

    @Override
    public void onAttach() {
        super.onAttach();
        discoverUpstreams();
        loaders.discover(getHumanReloadTimeTicks());
    }

    @Override
    public void onVehicleStructureChanged() {
        super.onVehicleStructureChanged();
        discoverUpstreams();
        loaders.discover(getHumanReloadTimeTicks());
    }

    /**
     * 按 {@code ammo_discovery_targets} 的每个频道做只读查询，收集可达的库存持有者。<br>
     * 查询结果按对象身份去重，且只保留与宿主同一装配体内的架；机构本身不是库存持有者，因此不会被
     * 收进来，机械链不会成环。
     * <p><b>调用线程：</b>主线程（挂载与结构变化）。
     */
    private void discoverUpstreams() {
        List<RegenAmmoRackSubsystem> found = new ArrayList<>();
        for (String channel : attr.ammoDiscoveryTargets.keySet()) {
            for (Map.Entry<String, List<ISignalReceiver>> arrival : resolveTargets(channel).entrySet()) {
                for (ISignalReceiver terminal : arrival.getValue()) {
                    if (!(terminal instanceof RegenAmmoRackSubsystem rack)) continue;
                    if (!sameAssembly(rack)) continue;
                    if (!found.contains(rack)) found.add(rack);
                }
            }
        }
        upstreams.clear();
        upstreams.addAll(found);
    }

    /** 该子系统是否与本机挂在同一个装配体上。 */
    private boolean sameAssembly(AbstractSubsystem other) {
        return other.getOwner().getSubPart().getPart().assembly == getOwner().getSubPart().getPart().assembly;
    }

    // ==================== IAmmoTransporter 实现 ====================

    /** 机械运输者。 */
    @Override
    public boolean isHuman() {
        return false;
    }

    /**
     * 本机此刻能否工作：启用、未摧毁。<br>
     * 上游是否存在、是否可工作属于提供者的可用性，由接收者按作业上的提供者判定，不并入本方法——否则一台
     * 暂时没接弹药架的机构会被报成"机械故障"。
     */
    @Override
    public boolean isOperational() {
        return isActive() && !isDestroyed();
    }

    @Override
    public boolean canServeMultipleConsumers() {
        return attr.staticAttribute.isCanSupplyMultiple();
    }

    /**
     * 机械段的基准时长：型号的 {@code reload_time} 秒换算成 tick，0 表示没有机械段。<br>
     * 接收者的作业在进入机械段时读一次并定死，段内不再改读本方法。零时长不在这里抬成 1 tick：
     * 交付的节奏由上游弹药架的整批回充决定，机构本身没有可等的动作（弹链直接接在枪上的机枪）。
     */
    @Override
    public int getReloadTimeTicks() {
        return Math.max(0, (int) (attr.staticAttribute.getReloadTime() * 20f)); // 秒 → tick
    }

    /**
     * 人工段的基准时长：型号的 {@code human_reload_time} 秒换算成 tick；没有配置人工段时是 0。<br>
     * 这是标准人力下的秒数，岗位倍率与个人倍率折算进本阶段的实际时长。
     */
    @Override
    public int getHumanReloadTimeTicks() {
        float seconds = attr.staticAttribute.getHumanReloadTime();
        if (seconds <= 0f) return 0;
        return Math.max(1, (int) (seconds * 20f));
    }

    /** 喂弹线：本机自己发现到的上游弹药架。 */
    @Override
    public List<IAmmoSupplier> getFeedSources() {
        return feedSources;
    }

    /** 申请首段所需的资源。 */
    @Override
    public boolean claim(IAmmoConsumer consumer, ReloadJob key) {
        if (!isOperational()) return false;
        if (getHumanReloadTimeTicks() > 0) {
            // 人工段：只占人、不占槽
            return loaders.claim(consumer, key);
        }
        return takeSlot(consumer, key);
    }

    /**
     * 人工段结束：把乘员认领交还，再登记机械槽。<br>
     * 槽位一时拿不到时返回 false，接收者让作业停在人工段末端等（原库存预留保持），由暂停上限兜底。
     */
    @Override
    public boolean claimForMachineStage(IAmmoConsumer consumer, ReloadJob key) {
        if (!isOperational()) return false;
        loaders.release(key);
        return takeSlot(consumer, key);
    }

    /** 登记本机的机械槽（独占机构一次只接一条作业）。 */
    private boolean takeSlot(IAmmoConsumer consumer, ReloadJob key) {
        if (!canServeMultipleConsumers() && hasOtherClaim(consumer)) return false;
        claimedJobs.put(consumer, key);
        return true;
    }

    /** 乘员可用或机械槽仍在且预留有效时才能推进。 */
    @Override
    public int getAdvanceTicks(IAmmoConsumer consumer) {
        if (!isOperational()) return 0;
        ReloadJob job = consumer.getReloadJob();
        if (job == null) return 0;
        if (job.stage() == ReloadJob.Stage.HUMAN) return loaders.holds(consumer) ? 1 : 0;
        if (!ownsClaim(consumer, job)) return 0;
        return reservationStillThere(job) ? 1 : 0;
    }

    /**
     * 作业上那一台提供者是否仍承认这份预留。<br>
     * 只问作业指名的这一台，不退回"第一台可工作的架"：兜底会拿另一台架的库存回答本作业的份额。
     */
    private boolean reservationStillThere(ReloadJob job) {
        return job.path.provider().holdsReservation(job, job.reservedCount());
    }

    /**
     * 本机是否仍为这条作业保留执行资源。<br>
     * 人工段恒为 true：乘员离场只让推进量变成 0，人可以在下一 tick 换一个，不构成承诺消失。机械段读本端
     * 占用表。承诺里属于"提供者预留"的那一半由接收者直接向提供者判。
     */
    @Override
    public boolean holdsCommitment(IAmmoConsumer consumer) {
        ReloadJob job = consumer.getReloadJob();
        if (job == null) return false;
        if (job.stage() == ReloadJob.Stage.HUMAN) return true;
        return ownsClaim(consumer, job);
    }

    /** 该消费者是否正持有本机这一条占用。 */
    private boolean ownsClaim(IAmmoConsumer consumer, ReloadJob key) {
        ReloadJob held = claimedJobs.get(consumer);
        return held == key;
    }

    /** 本机是否已被属于别人的作业占着。 */
    private boolean hasOtherClaim(IAmmoConsumer consumer) {
        for (IAmmoConsumer holder : claimedJobs.keySet()) {
            if (holder != consumer) return true;
        }
        return false;
    }

    @Override
    public boolean isClaimedByOther(IAmmoConsumer consumer) {
        if (canServeMultipleConsumers()) return false;
        return hasOtherClaim(consumer);
    }

    @Override
    public void releaseClaim(IAmmoConsumer consumer, ReloadJob key) {
        if (key == null) return;
        loaders.release(key);
        if (ownsClaim(consumer, key)) {
            claimedJobs.remove(consumer);
        }
    }

    /** 已认领乘员的人工段时间倍率（岗位倍率 × 个人倍率）；没有人工段时按标准人力 1。 */
    @Override
    public double getOperatorTimeScale(IAmmoConsumer consumer) {
        return loaders.timeScale(consumer.getReloadJob());
    }

    /**
     * 沿这条路，接收者还要多久拿到下一份交付。<br>
     * 作业已在本路上就报本阶段剩余（人工段再加整段机械时长）；否则按人工段标准剩余乘岗位倍率与个人倍率、
     * 加整段机械时长。缺弹等待只按本 tick 的可分配库存判定——0 即等价于不可达，再生时间不折算。
     */
    @Override
    public int estimateTicks(IAmmoConsumer consumer, IAmmoSupplier provider) {
        if (!isOperational()) return Integer.MAX_VALUE;
        if (provider == null || !provider.isSupplyOperational()) return Integer.MAX_VALUE;
        ReloadJob job = consumer.getReloadJob();
        boolean onThisRoute = job != null && job.path.transporter() == this && job.path.provider() == provider;
        if (onThisRoute) {
            int remaining = job.remainingTicks();
            if (job.stage() == ReloadJob.Stage.HUMAN) remaining += getReloadTimeTicks();
            return remaining;
        }
        if (provider.getRemainingCount() == 0 || getHumanReloadTimeTicks() == 0
                && getReloadTimeTicks() > 0 && isClaimedByOther(consumer)) return Integer.MAX_VALUE;
        int human = getHumanReloadTimeTicks();
        if (human > 0) {
            double rate = loaders.estimateTimeScale(consumer);
            if (!Double.isFinite(rate) || rate <= 0) return Integer.MAX_VALUE;
            human = Math.max(1, (int) Math.round(human * rate));
        }
        return human + getReloadTimeTicks();
    }

    // ==================== 信号 ====================

    /** 本机接受的供弹服务频道：下游 Launcher 的发现查询按它到达本机。 */
    @Override
    public List<String> getAcceptedChannels() {
        return attr.ammoDiscoveryInputs;
    }

    /**
     * 本机的查询表：上游弹药架与人工段座位。<br>
     * 两者都是只读发现的入口，因此都进首跳表；装填人员频道只用于握手，本机不往座位发业务信号。
     */
    @Override
    public Map<String, List<String>> getTargetNames() {
        if (attr.loaderDiscoveryTargets.isEmpty()) return attr.ammoDiscoveryTargets;
        Map<String, List<String>> merged = new LinkedHashMap<>(attr.ammoDiscoveryTargets);
        merged.putAll(attr.loaderDiscoveryTargets);
        return merged;
    }
}
