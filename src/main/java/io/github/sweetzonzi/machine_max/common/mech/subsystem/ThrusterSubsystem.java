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

import java.util.ArrayList;
import java.util.List;

/**
 * 一台独立寻址的固定轴推进器。信号线程只存请求，物理线程在宿主求解前统一支付、积分、施力。
 * 主线程从已交付的结果同步表现。设备锁保护生命周期、跨线程点火请求与存档采样。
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

    private record Pulse(long sequence, float impulse, float thrust) {}
    private List<Pulse> pulses = List.of();
    private final IgnitionCursor cursor = new IgnitionCursor();
    private final ThrusterSubsystemAttr install;
    private final ThrusterSubsystemStaticAttr model;
    private final ThrusterInputs inputs;
    private final ThrusterMount mount = new ThrusterMount();
    private final ThrusterCycle cycle;
    private AssemblyDynamics.Step step;
    private boolean accepting;
    private boolean prepared;
    private boolean submitted;
    private float demand;
    private float supplied;
    private double impulse;

    /** 只发布已完成的物理步。控制器读取实际冲量，表现读取同一时刻的瞬时推力。 */
    private record Sample(double impulse, float thrust, boolean igniting, long sequence) {}
    private volatile Sample sample = new Sample(0, 0, false, 0);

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

    @Override
    public synchronized void onSignalEvent(String channel, SignalPin<?> pin, ISignalSender sender,
                                           @Nullable Object payload, int priority) {
        if (pin != SignalPins.IGNITE || payload != null || !getAcceptedChannels().contains(channel)
                || model.getIgnition().isEmpty() || cycle.busy() || !isAttached() || getLevel().isClientSide()
                || !isActive()) return;
        var assembly = getSubPart().part.assembly;
        if (assembly == null || !assembly.isPhysicsAttached() || assembly instanceof VehicleCore vehicle
                && (!ObjectManager.isVehicleActive(vehicle) || vehicle.isWaitingForTerrain() || vehicle.isPhysicsFrozen())) return;
        inputs.request(accepting && step != null && step.seconds() > 0);
    }

    /**
     * 物理线程收取跨线程请求，命令只在当前宿主的本步有效。
     *
     * @param context 宿主的求解前作用域
     */
    synchronized void beginStep(AssemblyDynamics.Step context) {
        step = context;
        accepting = true;
        inputs.begin();
        demand = supplied = 0;
        prepared = submitted = false;
        cycle.begin(context.seconds());
    }

    /** @return 物理线程在接受点火、申报用电和查询可用推力前共用的有效性检查。 */
    private boolean ready() {
        return accepting && step != null && step.seconds() > 0 && isAttached() && isActive()
                && mount.prepare(getSubPart(), install, step);
    }

    /**
     * 控制器在权威物理步内直接指定本台目标，显式零也优先于总线。步外调用无效。
     *
     * @param throttle 有限目标开度，钳制到 [0,1]
     */
    public synchronized void setThrottleForStep(float throttle) {
        if (accepting && step != null && step.seconds() > 0 && Float.isFinite(throttle)) {
            inputs.direct = Math.clamp(throttle, 0f, 1f);
        }
    }

    /**
     * 控制器在权威物理步内预检并一次性预付。直接请求优先，总线请求在申报功率前按安装序进入同一判定。
     *
     * @return 本台本步首次获准时为真，实际交付由宿主统一执行
     */
    public synchronized boolean tryIgnite() {
        return model.getIgnition().isPresent() && !cycle.busy() && ready() && cycle.tryIgnite(owner.getEnergyGrid());
    }

    /** @return 权威物理步内已知的沿轴冲量，N·s。重复读取不推进段进度。 */
    public synchronized double knownImpulse() {
        return ready() ? cycle.knownImpulse() : 0;
    }

    /** @return 权威物理步内按可控时长折算的连续满推上界，N。 */
    public synchronized float availableThrust() {
        return ready() ? cycle.availableThrust() : 0;
    }

    /**
     * 控制器在权威物理步内读取绑定姿态推力轴。
     *
     * @param out 写入世界系单位向量，不可用时写零
     */
    public synchronized void worldAxis(Vector3f out) {
        if (ready()) out.set(mount.axis);
        else out.zero();
    }

    /**
     * 控制器在权威物理步内读取有效施力点相对本组质心的偏移。
     *
     * @param out 写入世界系力臂，m。整机中心施力或不可用时写零
     */
    public synchronized void leverArm(Vector3f out) {
        if (ready()) out.set(mount.lever);
        else out.zero();
    }

    /** @return 控制器在交付后读取的实际沿轴冲量，N·s。 */
    public double deliveredImpulse() {
        return sample.impulse;
    }

    /** 物理线程在所有普通控制信号发布后冻结本步命令。空闲设备不查询刚体或组惯量。 */
    synchronized void preparePower() {
        if (!accepting) return;
        if (inputs.requested) tryIgnite();
        float target = inputs.throttle(signalInputChannels);
        if (!isActive()) cycle.stop();
        else if ((cycle.busy() || cycle.opening() > 0 || target > 0) && ready()) {
            prepared = true;
            demand = cycle.requestPower(target);
        }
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
    synchronized void submit(ThrusterForces forces) {
        if (!prepared || !isAttached() || !isActive()) return;
        impulse = cycle.commit(supplied);
        submitted = mount.submit(forces, impulse);
    }

    /** 物理线程只发布成功交付的瞬时读数，失效或停机显式发布零。 */
    synchronized void publishStep() {
        if (submitted && mount.delivered()) {
            if (cycle.accepted()) {
                var ignition = model.getIgnition().orElseThrow();
                if (pulses.isEmpty()) pulses = new ArrayList<>(2);
                pulses.add(new Pulse(cycle.sequence(), ignition.impulse(), firstThrust(ignition)));
            }
            publish(impulse, cycle.thrust(), cycle.stage() >= 0);
        } else publish(0, 0, false);
    }

    private void publish(double delivered, float thrust, boolean igniting) {
        Sample old = sample;
        if (old.impulse != delivered || old.thrust != thrust || old.igniting != igniting || old.sequence != cycle.sequence()) {
            sample = new Sample(delivered, thrust, igniting, cycle.sequence());
        }
    }

    /** 物理线程结束作用域，主线程停机时也可在设备锁内撤销未消费指令。 */
    synchronized void endStep() {
        step = null;
        accepting = prepared = submitted = false;
        demand = supplied = 0;
        cycle.end();
        mount.clear();
    }

    /** 生命周期边界清理。正常休眠冻结付费进度，停用、拆离和损坏终止曲线。 */
    private synchronized void stopOutput(boolean terminate) {
        endStep();
        inputs.clear();
        if (terminate) cycle.stop();
        clearSignalStorage();
        publish(0, 0, false);
        if (getLevel().isClientSide() && presentation != null) presentation.stop(this);
    }

    /** 主线程跨宿主转移时，保留已挂接身份并撤销本宿主的出力许可。 */
    synchronized void transferred() {
        stopOutput(true);
        pulses = List.of();
        if (getLevel().isClientSide()) stopPresentation();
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
    public synchronized void onDetach() {
        transferred();
        super.onDetach();
    }

    @Override
    public void onAssemblyDeactivating() {
        stopOutput(false);
        if (getLevel().isClientSide()) stopPresentation();
        super.onAssemblyDeactivating();
    }

    @Override
    public synchronized void onVehicleStructurePreChanged() {
        super.onVehicleStructurePreChanged();
        inputs.clear();
        clearSignalStorage();
    }

    @Override
    public synchronized CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        data.put("thruster", cycle.save());
        return data;
    }

    @Override
    public synchronized void loadData(CompoundTag data) {
        super.loadData(data);
        transferred();
        if (!cycle.load(data.contains("thruster") ? data.getCompound("thruster") : null)) {
            MachineMax.LOGGER.warn("推进器 '{}' 型号 {} 的 thruster 进度无效，按空闲加载", name, install.getModelName());
        }
        if (!isActivationRequested() || isDestroyed()) cycle.stop();
        publish(0, 0, false);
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
        Sample current = sample;
        return switch (field) {
            case "thrust" -> current.thrust;
            case "load" -> model.load(current.thrust);
            case "igniting" -> current.igniting ? 1 : 0;
            default -> super.readPresentationValue(field);
        };
    }

    /** 服务端主线程刷新当前读数供全量或脏字段采集，保留尚未交给已有跟踪者的事件。 */
    @Override
    public void refreshSyncBaseline() {
        if (getLevel().isClientSide()) return;
        Sample current = sample;
        synchedData.set(THRUST, current.thrust);
        synchedData.set(IGNITING, current.igniting);
        synchedData.set(SEQUENCE, current.sequence);
    }

    /**
     * 服务端主线程在同一设备锁内采样读数并取走截至此刻的全部点火。运行时地址只在主线程解析。
     *
     * @param events 本批按设备安装序、设备内按接受顺序排列的事件表
     */
    synchronized void collectSync(List<IgnitionEvent> events) {
        refreshSyncBaseline();
        if (pulses.isEmpty()) return;
        var host = getSubPart();
        int index = host.subsystemIndex(this);
        if (index >= 0 && host.part.assembly != null) {
            for (Pulse pulse : pulses) {
                events.add(new IgnitionEvent(host.getId(), index, pulse.sequence, pulse.impulse, pulse.thrust));
            }
        }
        pulses = List.of();
    }

    /** @return 客户端主线程检查专属读数的数值范围，字段类型已由批次入口校验。 */
    boolean validField(SynchedEntityData.DataValue<?> field) {
        if (field.id() == THRUST.id()) return field.value() instanceof Float f && f >= 0 && Float.isFinite(f);
        if (field.id() == SEQUENCE.id()) return field.value() instanceof Long n && n >= 0;
        return true;
    }

    /** 客户端主线程在本批事件之后合入序号，防止批内末值遮住同一周期的多次点火。 */
    void mergeSequence(List<SynchedEntityData.DataValue<?>> fields, boolean full) {
        for (var field : fields) {
            if (field.id() == SEQUENCE.id()) cursor.merge((Long) field.value(), full);
        }
    }

    /** 客户端主线程仅消费当前安装实例、当前型号的未播放事件。 */
    void receiveIgnition(IgnitionEvent event) {
        var ignition = model.getIgnition().orElse(null);
        if (ignition == null || ignition.impulse() != event.impulse()
                || firstThrust(ignition) != event.thrust() || !cursor.accept(event.sequence())) return;
        ThrusterPresentation sink = presentation;
        if (sink != null) sink.ignite(this, event);
    }

    private static float firstThrust(ThrusterSubsystemStaticAttr.Ignition ignition) {
        return ignition.stages().isEmpty() ? 0 : ignition.stages().getFirst().thrust();
    }

    @Override
    public void onSyncedDataUpdated(@NotNull List<SynchedEntityData.DataValue<?>> values) {
        super.onSyncedDataUpdated(values);
        if (getLevel().isClientSide()) {
            sample = new Sample(0, synchedData.get(THRUST), synchedData.get(IGNITING), synchedData.get(SEQUENCE));
        }
    }

    @Override
    public void onPostTick() {
        super.onPostTick();
        ThrusterPresentation sink = presentation;
        if (sink == null || !getLevel().isClientSide()) return;
        Sample current = sample;
        if (isAttached() && isActive() && current.thrust > 0) {
            sink.update(this, current.thrust, model.load(current.thrust), current.igniting);
        } else sink.stop(this);
    }

    /** 客户端主线程退出跟踪时断开工作声和粒子，等待当前安装的下一份全量。 */
    void stopPresentation() {
        cursor.reset();
        sample = new Sample(0, 0, false, 0);
        if (presentation != null) presentation.stop(this);
    }
}
