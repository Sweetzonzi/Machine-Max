package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.PositionTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.network.payload.TargetLockClearPayload;
import io.github.sweetzonzi.machine_max.network.payload.TargetLockPayload;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 一个子系统持有一份锁。服务端管理获取和保持，客户端按同步身份解析目标。
 * 只有本地操作的宿主需要发布观测。所有方法都在所属世界的主线程执行。
 */
public final class TargetLock {
    private static volatile Consumer<ResourceLocation> targetSoundPlayer;
    private static final int REQUEST_INTERVAL_TICKS = 2;
    private static final int AUTO_RETRY_TICKS = 10;
    private final ITargetLockHost host;
    private final TargetLockSensor sensor;
    private final TargetSample sample = new TargetSample();
    private long lastRequestTick = Long.MIN_VALUE;
    // 两端分别限频。手动选择不受尚在往返的自动请求阻塞。
    private long lastAutoRequestTick = Long.MIN_VALUE;
    private boolean manuallyCleared;

    @Nullable private TargetIdentity identity;
    @Nullable private Target target;
    // 服务端持锁时，空设备代表获取时使用宿主自身的虚拟观察者。
    @Nullable private AbstractViewpointSubsystem owner;
    private double holdRange;

    // 只给实际参与本地观测的宿主分配列表。渲染和按键共享只读视图，不能跨轮保存。
    @Nullable private ViewpointTargeting observedTargeting;
    @Nullable private AbstractViewpointSubsystem observedSource;
    @Nullable private Preview preview;
    private List<Target> contacts;
    private List<Target> lockCandidates;
    private List<Target> identified;
    private List<Target> contactView = List.of();
    private List<Target> lockView = List.of();

    /**
     * 创建宿主的锁定对象。构造时不查询装配关系和同步字段。
     *
     * @param host 安装在子零件上的持锁子系统
     * @param <H> 同时具备子系统地址和锁定能力的宿主类型
     */
    public <H extends AbstractSubsystem & ITargetLockHost> TargetLock(H host) {
        this.host = host;
        this.sensor = new TargetLockSensor(host);
    }

    /**
     * 主线程读取本端确认的目标。
     *
     * @return 未持锁、目标失效或本端尚未追踪到目标时为空
     */
    @Nullable
    public Target target() {
        return target != null && target.isLockable() ? target : null;
    }

    /**
     * 主线程按使用时刻采样世界点，交给姿态或武器时保留世界坐标和距离。
     *
     * @param partialTick 刻内插值比例，范围 0 到 1，逻辑刻取 1
     * @return 单位为格的双精度世界点，缺目标或坐标非有限时为空
     */
    @Nullable
    public Vec3 point(float partialTick) {
        Target current = target();
        if (current == null || !current.sample(partialTick, sample)) return null;
        return new Vec3(sample.x, sample.y, sample.z);
    }

    /**
     * 主线程读取服务端取得锁定的设备。
     *
     * @return 虚拟来源、无锁或客户端返回空
     */
    @Nullable
    public AbstractViewpointSubsystem getOwner() {
        return owner;
    }

    /**
     * 主线程读取获取瞬间冻结的保持距离。
     *
     * @return 服务端保持距离，单位为格，无锁或客户端为零
     */
    public double getHoldRange() {
        return holdRange;
    }

    /**
     * 服务端主线程复核已获授权的请求。失败不破坏有效锁定。
     * 同一目标重新获取也会刷新设备和半径，只有身份变化才通知宿主同步。
     *
     * @param requested 需要在本端重新发现并通过锁定门的目标身份
     */
    public void lockTarget(TargetIdentity requested) {
        lockTarget(requested, false);
    }

    /**
     * 服务端主线程在重新采样前检查空锁条件。自动请求不能替换玩家已指定的目标。
     *
     * @param requested 通过本端传感器复核的目标身份
     * @param onlyIfEmpty 是否仅在当前无锁时获取
     */
    public void lockTarget(TargetIdentity requested, boolean onlyIfEmpty) {
        if (requested instanceof PositionTarget || host.getLevel().isClientSide() || !host.canHoldTargetLock()
                || (onlyIfEmpty && identity != null) || !beginRequest(onlyIfEmpty)) return;
        TargetLockSensor.Candidate match = sensor.findLockCandidate(requested);
        if (match == null || !(match.holdRange() > 0.0) || !Double.isFinite(match.holdRange())) return;
        if (onlyIfEmpty && !host.canAutoAcquireTarget(match.target())) return;
        target = match.target();
        owner = host.currentEntityViewpoint();
        holdRange = match.holdRange();
        if (!requested.equals(identity)) {
            identity = requested;
            host.onTargetLockChanged(identity);
        }
    }

    /**
     * 服务端主线程主动清锁或释放宿主。清锁不受获取请求间隔限制。
     * 客户端只在宿主销毁时调用此方法清理本地引用，不写同步字段。
     */
    public void clear() {
        boolean hadLock = identity != null;
        identity = null;
        target = null;
        owner = null;
        holdRange = 0.0;
        if (host.getLevel().isClientSide()) invalidateContacts();
        else if (hadLock) host.onTargetLockChanged(null);
    }

    /**
     * 客户端初始化时安装提示音播放器，播放请求由客户端主线程发出。
     *
     * @param playback 按事件资源 ID 播放无距离衰减的本地提示音
     */
    public static void installTargetSoundPlayer(Consumer<ResourceLocation> playback) {
        targetSoundPlayer = playback;
    }

    /**
     * 客户端主线程应用增量。同步回调更新锁定身份，整批写入前后均由本地玩家控制时才播放提示音。
     *
     * @param data 宿主的同步数据
     * @param values 本轮合并并校验过的字段，乘员与锁定身份可按任意顺序到达
     */
    void applyClientDelta(SynchedEntityData data, List<SynchedEntityData.DataValue<?>> values) {
        var sounds = host.localTargetSounds();
        TargetIdentity before = identity;
        data.assignValues(values);
        if (sounds != null && host.localTargetSounds() != null) {
            sounds.targetCue(before, identity).ifPresent(targetSoundPlayer);
        }
    }

    /**
     * 客户端主线程接收宿主同步字段，立即尝试在本地世界解析。
     *
     * @param synced 服务端确认的身份，空值表示清锁并停止解析
     */
    public void acceptSyncedIdentity(@Nullable TargetIdentity synced) {
        if (!host.getLevel().isClientSide()) return;
        // 身份可能在显示预览和短按释放之间同步。下次观测前不能擅自把请求转到另一候选。
        if (!Objects.equals(identity, synced)) preview = null;
        identity = synced;
        if (synced != null) lastAutoRequestTick = Long.MIN_VALUE;
        target = null;
        tick();
    }

    /**
     * 宿主每个主线程游戏刻调用一次。客户端允许目标晚于身份到达或中途离开追踪。
     * 服务端只校验持锁来源和冻结距离，保持过程无需搜索候选。
     */
    public void tick() {
        if (identity == null) return;
        if (host.getLevel().isClientSide()) {
            Target resolved = identity.resolve(host.getLevel());
            target = resolved != null && resolved.isLockable() ? resolved : null;
            return;
        }
        if (!host.canHoldTargetLock() || !host.isTargetLockOwnerValid(owner)
                || identity.resolve(host.getLevel()) != target || !withinHoldRange()) {
            // 上一次获取已成功。连续击毁时，下一目标不必等上一份请求的重试间隔。
            lastAutoRequestTick = Long.MIN_VALUE;
            clear();
        }
    }

    /**
     * 服务端主线程从获取设备的实时位置量距，设备与当前画面的观察源可以不同。
     *
     * @return 目标可用且位于冻结半径以内时为真
     */
    private boolean withinHoldRange() {
        Target current = target();
        if (current == null || !current.sample(1f, sample)) return false;
        Vec3 origin;
        if (owner == null) {
            origin = host.targetLockAnchor();
        } else {
            AimPose pose = owner.samplePose(1);
            origin = pose == null ? null : pose.position();
        }
        return TargetLockSensor.finite(origin) && origin.distanceToSqr(sample.x, sample.y, sample.z) <= holdRange * holdRange;
    }

    /**
     * 主线程记录本宿主最近一次上行或受理锁定请求的时刻。
     *
     * @param automatic 自动请求留出等待同步身份的时间，失败后允许重试
     * @return 本次请求满足同类请求间隔时为真
     */
    private boolean beginRequest(boolean automatic) {
        long now = host.getLevel().getGameTime();
        long last = automatic ? lastAutoRequestTick : lastRequestTick;
        if (last != Long.MIN_VALUE && now - last < (automatic ? AUTO_RETRY_TICKS : REQUEST_INTERVAL_TICKS)) return false;
        if (automatic) lastAutoRequestTick = now;
        else lastRequestTick = now;
        return true;
    }

    /**
     * 客户端主线程发送带宿主地址的锁定请求。服务端独立复核目标。
     *
     * @param candidate 本轮通过锁定门的目标，空值不发送
     * @return 请求成功发出时为真
     */
    public boolean requestTargetLock(@Nullable Target candidate) {
        return requestTargetLock(candidate, false);
    }

    /**
     * 客户端主线程判断锁定键是否有可用操作。纯观察时让出按键，已有锁时仍允许长按清除。
     *
     * @return 有可清除的锁定身份或当前观察源支持锁定时为真
     */
    public boolean canUseLockKey() {
        if (identity != null) return true;
        ViewpointTargeting targeting = host.currentTargeting();
        return targeting != null && targeting.canLock();
    }

    /**
     * 客户端主线程检查是否可以自动选敌。身份已同步但目标尚未在本地解析时仍视为持锁。
     *
     * @return 本地没有锁定身份且操作者没有主动清锁时为真
     */
    public boolean canAutoAcquire() {
        return identity == null && !manuallyCleared;
    }

    /**
     * 客户端主线程进入新的战斗操作周期时恢复自动获取，不影响已有目标。
     */
    public void resumeAutoAcquisition() {
        manuallyCleared = false;
        lastAutoRequestTick = Long.MIN_VALUE;
    }

    /**
     * 客户端主线程提交本轮观测。手动指定目标恢复自动获取，自动请求只填补空锁。
     *
     * @param candidate 本轮可锁目标，空值不发送
     * @param onlyIfEmpty 自动获取时为真
     * @return 请求成功发出时为真
     */
    public boolean requestTargetLock(@Nullable Target candidate, boolean onlyIfEmpty) {
        if (onlyIfEmpty && !canAutoAcquire()) return false;
        if (!host.getLevel().isClientSide() || candidate == null || !candidate.isLockable()
                || !hasCurrentContacts() || !contains(lockView, candidate)) return false;
        SubPart part = host.getSubPart();
        int index = part.subsystemIndex((AbstractSubsystem) host);
        if (index < 0 || !beginRequest(onlyIfEmpty)) return false;
        if (!onlyIfEmpty) {
            manuallyCleared = false;
            lastAutoRequestTick = host.getLevel().getGameTime();
        }
        PacketDistributor.sendToServer(new TargetLockPayload(part.getId(), index, TargetIdentity.of(candidate), onlyIfEmpty));
        return true;
    }

    /**
     * 客户端主线程请求清除本宿主的锁。纯观察设备也能释放其他设备取得的锁。
     */
    public void requestClear() {
        if (!host.getLevel().isClientSide() || !host.canHoldTargetLock()) return;
        SubPart part = host.getSubPart();
        int index = part.subsystemIndex((AbstractSubsystem) host);
        if (index < 0) return;
        manuallyCleared = true;
        PacketDistributor.sendToServer(new TargetLockClearPayload(part.getId(), index));
    }

    /**
     * 主线程按观察意图生成一轮本地观测。客户端仅调度本地生效宿主，整轮求值完成后才发布来源。
     *
     * @param position 渲染相机世界坐标，单位为格，空值表示按观察源排序
     * @param direction 从相机指向准星的世界方向，空值或零向量表示按观察源排序
     */
    public void updateContacts(@Nullable Vec3 position, @Nullable Vec3 direction) {
        ViewpointTargeting targeting = host.canHoldTargetLock() ? host.currentTargeting() : null;
        if (targeting == null) {
            invalidateContacts();
            return;
        }
        if (contacts == null) {
            contacts = new ArrayList<>();
            lockCandidates = new ArrayList<>();
            identified = new ArrayList<>();
            contactView = Collections.unmodifiableList(contacts);
            lockView = Collections.unmodifiableList(lockCandidates);
        }
        observedTargeting = null;
        observedSource = host.currentEntityViewpoint();
        var next = sensor.collect(position, direction, contacts, lockCandidates, identified, identity);
        preview = next == null ? null : new Preview(next.target(), next.distance(),
                next.ranges().search(), next.ranges().lock());
        observedTargeting = targeting;
    }

    /**
     * 客户端主线程在切换玩家、世界或宿主时丢弃本地观测。锁定身份由同步字段独立维护。
     */
    public void invalidateContacts() {
        observedTargeting = null;
        observedSource = null;
        preview = null;
        if (contacts != null) {
            contacts.clear();
            lockCandidates.clear();
            identified.clear();
        }
    }

    /**
     * 主线程在绘制一组标记或消费按键前核对观测来源，不为每个标记重复查询设备。
     *
     * @return 已完成观测且宿主、来源和能力有效时为真，合法的空发现表也算一轮观测
     */
    public boolean hasCurrentContacts() {
        return observedTargeting != null && host.canHoldTargetLock()
                && observedTargeting.equals(host.currentTargeting())
                && observedSource == host.currentEntityViewpoint();
    }

    /**
     * 主线程读取本轮按准星方向排序的发现结果。
     *
     * @return 只读列表，有效期到下一轮观测或主动失效
     */
    public List<Target> getContacts() {
        return contactView;
    }

    /**
     * 主线程读取本轮发现结果中可锁定的子集。
     *
     * @return 保持发现顺序的只读列表，有效期到下一轮观测或主动失效
     */
    public List<Target> getLockCandidates() {
        return lockView;
    }

    /**
     * 主线程检查本轮识别状态，即使持锁也需要通过识别门才能显示名称。
     *
     * @param candidate 需要显示名称的目标
     * @return 本轮识别出该身份时为真
     */
    public boolean isIdentified(@Nullable Target candidate) {
        return observedTargeting != null && candidate != null && contains(identified, candidate);
    }

    /**
     * 主线程给标记与短按提供同一预览。发现表首项已锁时展示第二项，超距项也参与预览。
     *
     * @return 下一候选，当前设备无法锁定或没有其他候选时为空
     */
    @Nullable
    public Target getNextCandidate() {
        return preview == null ? null : preview.target();
    }

    /** @return 主线程当前预览及同一轮观测的有效距离，来源失效时为空 */
    @Nullable
    public Preview getNextPreview() {
        return hasCurrentContacts() ? preview : null;
    }

    /** 观察源到目标的实际距离及有效发现、锁定距离，单位为格。 */
    public record Preview(Target target, double distance, double searchRange, double lockRange) {
        /** @return 在本轮投影和光照下还需接近的距离，已可锁定时为零 */
        public double shortfall() {
            return Math.max(0, distance - lockRange);
        }
    }

    /**
     * 主线程判断预览是否需要超距标记。
     *
     * @param candidate 本轮发现表中的预览项，空值表示无预览
     * @return 设备具备锁定能力但预览项未通过锁定距离门时为真
     */
    public boolean isOutOfLockRange(@Nullable Target candidate) {
        return candidate != null && observedTargeting != null && observedTargeting.canLock()
                && !contains(lockView, candidate);
    }

    /**
     * 主线程按稳定身份匹配本地目标，即使目标包装实例不同也能匹配。
     *
     * @param results 本轮观测中的某类结果
     * @param candidate 待匹配的目标
     * @return 列表中存在该目标时为真
     */
    private static boolean contains(List<Target> results, Target candidate) {
        if (results.contains(candidate)) return true;
        TargetIdentity wanted = TargetIdentity.of(candidate);
        for (Target result : results) {
            if (wanted.equals(TargetIdentity.of(result))) return true;
        }
        return false;
    }

    /**
     * 主线程即时求值，供宿主对外的查询入口使用，不影响按键和 HUD 共用的观测表。
     *
     * @param position 排序相机世界坐标，单位为格，可为空
     * @param direction 排序方向，可为空
     * @param search 发现结果，写入前清空
     * @param lock 可锁子集，写入前清空
     * @param recognizable 可识别子集，写入前清空
     */
    void collect(@Nullable Vec3 position, @Nullable Vec3 direction, List<Target> search,
                 List<Target> lock, List<Target> recognizable) {
        sensor.collect(position, direction, search, lock, recognizable, null);
    }
}
