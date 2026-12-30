package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;
import io.github.sweetzonzi.machine_max.common.mech.energy.IEnergyConsumer;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.ThrusterSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.visual.ThrusterPresentation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 一台独立寻址、推力轴随主定位器运动的推进器。信号线程只存请求，物理线程在宿主求解前统一支付、积分、施力。
 * 主线程从已交付的结果同步表现。生命周期与存档读取同一份不可变状态，跨线程点火由原子标志交接。
 */
public final class ThrusterSubsystem extends BasicSubsystem implements IEnergyConsumer {
    private static final List<SignalPin<?>> PINS = List.of(SignalPins.THROTTLE, SignalPins.IGNITE);
    private static final EntityDataAccessor<Float> THRUST =
            SynchedEntityData.defineId(ThrusterSubsystem.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Boolean> IGNITING =
            SynchedEntityData.defineId(ThrusterSubsystem.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Long> SEQUENCE =
            SynchedEntityData.defineId(ThrusterSubsystem.class, EntityDataSerializers.LONG);
    private static volatile ThrusterPresentation presentation;

    private boolean baseline;
    private final ThrusterSubsystemAttr install;
    private final ThrusterSubsystemStaticAttr model;
    private final ThrusterInputs inputs;
    private final ThrusterMount mount = new ThrusterMount();
    private final ThrusterCycle cycle;
    private volatile AssemblyDynamics step;
    private boolean accepting;
    private boolean prepared;
    private boolean submitted;
    private float demand;
    private float supplied;

    /**
     * 装配时为本安装位创建独立状态。方向、型号与频道配置保持只读。
     *
     * @param owner 设备宿主
     * @param name 本件内唯一的安装名
     * @param install 已通过型号与挂点校验的安装属性
     */
    public ThrusterSubsystem(ISubsystemHost owner, String name, ThrusterSubsystemAttr install) {
        super(owner, name, install);
        this.install = install;
        model = install.getStaticAttribute();
        inputs = new ThrusterInputs(model.getControlInputs());
        cycle = new ThrusterCycle(model);
    }

    /** @return 两端共享的只读安装几何和型号。 */
    public ThrusterSubsystemAttr installation() {
        return install;
    }

    @Override
    public List<String> getAcceptedChannels() {
        return model.getControlInputs();
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return PINS;
    }

    /**
     * 主线程和物理线程只投递合法点火脉冲。跨线程脉冲在下一步开始时领取。
     *
     * @param channel 来源频道
     * @param pin 事件引脚，设备只处理点火
     * @param sender 信号源
     * @param payload 点火脉冲必须为空
     * @param priority 事件不按优先级叠加
     */
    @Override
    public void onSignalEvent(String channel, SignalPin<?> pin, ISignalSender sender,
                              @Nullable Object payload, int priority) {
        if (pin != SignalPins.IGNITE || payload != null || !getAcceptedChannels().contains(channel)
                || model.getIgnition().isEmpty() || cycle.busy() || !isAttached() || getLevel().isClientSide()
                || !isActive()) return;
        var assembly = getSubPart().part.assembly;
        if (assembly == null || !assembly.isPhysicsAttached() || assembly instanceof VehicleCore vehicle
                && (!ObjectManager.isVehicleActive(vehicle) || vehicle.isWaitingForTerrain() || vehicle.isPhysicsFrozen())) return;
        var context = step;
        inputs.request(context != null && context.seconds() > 0 && accepting);
    }

    /**
     * 物理线程收取跨线程请求，命令只在当前宿主的本步有效。
     *
     * @param context 宿主的求解前作用域
     */
    void beginStep(AssemblyDynamics context) {
        step = context;
        accepting = true;
        inputs.begin();
        demand = supplied = 0;
        prepared = submitted = false;
        cycle.begin(context.seconds());
    }

    /** @return 物理线程在接受点火、申报用电和查询可用推力前共用的有效性检查。 */
    private boolean ready() {
        return step != null && step.seconds() > 0 && accepting && cycle.valid() && isAttached() && isActive()
                && mount.prepare(getSubPart(), install, step);
    }

    /**
     * 控制器在权威物理步内直接指定本台目标，显式零也优先于总线。步外调用无效。
     *
     * @param throttle 有限目标开度，钳制到 [0,1]
     */
    public void setThrottleForStep(float throttle) {
        if (step != null && step.seconds() > 0 && accepting && cycle.valid() && Float.isFinite(throttle)) {
            inputs.direct = Math.clamp(throttle, 0f, 1f);
        }
    }

    /**
     * 权威物理线程在机构收拢等连续推进失去许可时调用。仅本步有效，优先于直接油门和总线。
     * 清零可调开度，已获准的点火与固定燃烧照常结算。正常减速用 {@link #setThrottleForStep(float)}。
     */
    public void cutThrottleForStep() {
        if (accepting && cycle.valid()) inputs.cut = true;
    }

    /**
     * 权威物理线程读取本步可点火型号，不占用设备、不预留电量。其他请求可能影响随后提交的结果。
     *
     * @return 可点火时返回只读配置，impulse 为瞬时冲量（N·s），不含续燃。步外、忙碌、失效或余额不足时返回 null
     */
    @Nullable
    public ThrusterSubsystemStaticAttr.Ignition previewIgnition() {
        if (!cycle.canIgnite() || !ready()) return null;
        var ignition = model.getIgnition().orElseThrow();
        if (ignition.energy() == 0) return ignition;
        var grid = owner.getEnergyGrid();
        return grid != null && grid.canPayPhysics(ignition.energy()) ? ignition : null;
    }

    /**
     * 控制器在权威物理步内预检并一次性预付。直接请求优先，总线请求在申报功率前按安装序进入同一判定。
     *
     * @return 本台本步首次获准时为真，实际交付由宿主统一执行
     */
    public boolean tryIgnite() {
        return cycle.canIgnite() && ready() && cycle.tryIgnite(owner.getEnergyGrid());
    }

    /** @return 权威物理步内已知的沿轴冲量，N·s。重复读取不推进段进度，空闲时返回零且无需采样挂点。 */
    public double knownImpulse() {
        double impulse = cycle.knownImpulse();
        return impulse > 0 && ready() ? impulse : 0;
    }

    /** @return 权威物理步内按可控时长折算的连续满推上界，N。 */
    public float availableThrust() {
        return ready() ? cycle.availableThrust() : 0;
    }

    /**
     * 控制器在权威物理线程读取本步挂点动画与刚体旋转共同确定的推力轴。
     *
     * @param out 写入世界系单位向量，不可用时写零
     */
    public void worldAxis(Vector3f out) {
        if (ready()) out.set(mount.axis);
        else out.zero();
    }

    /**
     * 控制器在权威物理步内读取有效施力点相对整机质心的偏移。
     *
     * @param out 写入世界系力臂，m。整机中心施力或不可用时写零
     */
    public void leverArm(Vector3f out) {
        if (ready()) mount.leverArm(step, out);
        else out.zero();
    }

    /** @return 控制器在交付后读取的实际沿轴冲量，N·s。 */
    public double deliveredImpulse() {
        return cycle.state().impulse();
    }

    /** 物理线程在所有普通控制信号发布后冻结本步命令。空闲设备不查询刚体或整机惯量。 */
    void preparePower() {
        if (!accepting) return;
        if (inputs.requested) tryIgnite();
        float target = inputs.cut ? 0 : inputs.throttle(signalInputChannels);
        if (!isActive()) {
            if (cycle.busy() || cycle.opening() > 0) cycle.stop();
        } else if ((cycle.busy() || cycle.opening() > 0 || target > 0) && ready()) {
            prepared = true;
            if (inputs.cut) cycle.cutThrottle();
            else demand = cycle.requestPower(target);
        }
        if (!prepared) cycle.reject();
        accepting = false;
    }

    @Override
    public boolean requiresPowerConnection() {
        return model.getMaxPower() > 0;
    }

    @Override
    public float getPowerDemand() {
        return demand;
    }

    @Override
    public void onPowerSupplied(float watts) {
        supplied = watts;
    }

    /**
     * 物理线程在唯一一次供电结算之后交付。未收到实供回调的正需求按零实供处理。
     *
     * @param forces 宿主的本步整机冲量合计
     */
    void submit(ThrusterForces forces) {
        if (!prepared || !cycle.valid() || !isAttached() || !isActive() || !step.accepts(getSubPart())) return;
        submitted = mount.submit(forces, cycle.impulse(supplied));
    }

    /**
     * 物理线程在交付确认后发布读数，单体请求独立确认。
     *
     * @param delivered 整机合计是否交付成功
     */
    void publishStep(boolean delivered) {
        if (!prepared) return;
        if (submitted && (!mount.usesAssembly() || delivered)) cycle.commit(supplied);
        else cycle.reject();
    }

    /** 物理线程结束作用域，并撤销异常路径上未交付的预付。 */
    void endStep() {
        step = null;
        accepting = prepared = submitted = false;
        demand = supplied = 0;
        cycle.end();
        mount.clear();
    }

    /** 生命周期边界清理。正常休眠冻结付费进度，停用、拆离和损坏终止曲线。 */
    private void stopOutput(boolean terminate) {
        inputs.clear();
        if (terminate) cycle.stop();
        else cycle.pause();
        clearSignalStorage();
        if (getLevel().isClientSide() && presentation != null) presentation.stop(this);
    }

    /** 主线程跨宿主转移时，保留已挂接身份并撤销本宿主的出力许可。 */
    void transferred() {
        stopOutput(true);
    }

    @Override
    public void onDisabled() {
        stopOutput(true);
        super.onDisabled();
    }

    @Override
    public void onDestroyed() {
        stopOutput(true);
        super.onDestroyed();
    }

    @Override
    public void onDetach() {
        transferred();
        super.onDetach();
    }

    @Override
    public void onAssemblyDeactivating() {
        stopOutput(false);
        super.onAssemblyDeactivating();
    }

    @Override
    public void onVehicleStructurePreChanged() {
        super.onVehicleStructurePreChanged();
        inputs.clear();
        clearSignalStorage();
    }

    /**
     * 主线程保存已交付的固定段、开度和成功次数。
     *
     * @param data 当前安装实例的存档标签
     * @return 写入推进器进度后的标签
     */
    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        data.put("thruster", cycle.save());
        return data;
    }

    /**
     * 主线程恢复已付进度。客户端中途加装时以安装存档中的次数作为首个增量的起点。
     *
     * @param data 当前安装实例的存档标签，缺少推进器数据时空闲启动
     */
    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        transferred();
        if (!cycle.load(data.contains("thruster") ? data.getCompound("thruster") : null)) {
            MachineMax.LOGGER.warn("推进器 '{}' 型号 {} 的 thruster 进度无效，按空闲加载", name, install.getModelName());
        }
        if (!isActivationRequested() || isDestroyed()) cycle.stop();
        if (getLevel().isClientSide()) synchedData.set(SEQUENCE, cycle.sequence());
    }

    /**
     * 客户端初始化时安装表现接收端。设备本身不依赖客户端类型。
     *
     * @param sink 客户端主线程的声画实现
     */
    public static void installPresentation(ThrusterPresentation sink) {
        presentation = sink;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(THRUST, 0f);
        builder.define(IGNITING, false);
        builder.define(SEQUENCE, 0L);
    }

    @Override
    protected double readPresentationValue(String field) {
        var current = cycle.state();
        return switch (field) {
            case "thrust" -> current.thrust();
            case "load" -> model.load(current.thrust());
            case "igniting" -> current.igniting() ? 1 : 0;
            default -> super.readPresentationValue(field);
        };
    }

    /** 服务端主线程刷新当前读数供全量或脏字段采集，全量采样不消费脏标记。 */
    @Override
    public void refreshSyncBaseline() {
        if (getLevel().isClientSide()) return;
        var current = cycle.state();
        synchedData.set(THRUST, current.thrust());
        synchedData.set(IGNITING, current.igniting());
        synchedData.set(SEQUENCE, current.sequence());
    }

    /** 服务端主线程在装配体打包时刷新步末样本。 */
    @Override
    public List<SynchedEntityData.DataValue<?>> packDirtyValues() {
        refreshSyncBaseline();
        return super.packDirtyValues();
    }

    /** @return 客户端主线程检查专属读数的数值范围，字段类型已由批次入口校验。 */
    boolean validField(SynchedEntityData.DataValue<?> field) {
        if (field.id() == THRUST.id()) return field.value() instanceof Float f && f >= 0 && Float.isFinite(f);
        if (field.id() == SEQUENCE.id()) return field.value() instanceof Long n && n >= 0;
        return true;
    }

    /**
     * 客户端主线程在应用一组同步字段前标明快照类型。
     *
     * @param full 全量只恢复当前读数，增量按成功次数差播放点火
     */
    void setBaseline(boolean full) {
        baseline = full;
    }

    /**
     * 客户端主线程在同一批字段落地后读取最新推力与点火次数。
     *
     * @param values 已通过装配体寻址与类型校验的字段
     */
    @Override
    public void onSyncedDataUpdated(@NotNull List<SynchedEntityData.DataValue<?>> values) {
        super.onSyncedDataUpdated(values);
        if (!getLevel().isClientSide()) return;
        int flashes = cycle.receive(synchedData.get(SEQUENCE), synchedData.get(THRUST), synchedData.get(IGNITING), baseline);
        baseline = false;
        ThrusterPresentation sink = presentation;
        if (sink != null && isAttached() && isActive()) {
            for (int i = 0; i < flashes; i++) sink.ignite(this);
        }
    }

    @Override
    public void onPostTick() {
        super.onPostTick();
        ThrusterPresentation sink = presentation;
        if (sink == null || !getLevel().isClientSide()) return;
        var current = cycle.state();
        if (isAttached() && isActive() && current.thrust() > 0) {
            sink.update(this, current.thrust(), model.load(current.thrust()), current.igniting());
        } else sink.stop(this);
    }

    /** 客户端主线程退出跟踪时断开工作声和粒子，等待当前安装的下一份全量。 */
    void stopPresentation() {
        cycle.pause();
        if (presentation != null) presentation.stop(this);
    }
}
