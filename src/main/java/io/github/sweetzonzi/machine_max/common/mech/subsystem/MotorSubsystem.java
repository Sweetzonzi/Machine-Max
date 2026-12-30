package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.sound.IMultiChannelSoundSpreader;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.energy.EnergyGrid;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.Shaft;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.SourceShaft;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.WorkingState;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.MotorSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.MotorSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import lombok.Getter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;

import java.util.*;

public class MotorSubsystem extends BasicSubsystem implements IMultiChannelSoundSpreader, ITorqueProvider {
    public final double RED_LINE_SPEED;//红线转速(rad/s)
    private final ThrottleInput throttle;
    @Getter
    public final MotorSubsystemAttr attr;
    public final SourceShaft shaft;

    /**
     * 主线程在装图前恢复轴速，向同步字段发布初始读数。
     * @param data 本动力源的子系统数据
     */
    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        shaft.load(data);
        getSynchedData().set(ROT_SPEED_ID, (float) shaft.speed());
        gridPowered = data.getBoolean("requires_traction_grid");
        double due = data.getDouble("traction_debt");
        debt = Double.isFinite(due) ? Math.max(0, due) : 0;
    }

    /**
     * 主线程保存动力源状态，轴速使用完整的物理精度。
     * @param data 接收本次快照的子系统数据
     * @return 写入状态后的数据
     */
    @Override
    public CompoundTag saveData(CompoundTag data) {
        shaft.save(data);
        if (gridPowered) data.putBoolean("requires_traction_grid", true);
        if (debt > 0) data.putDouble("traction_debt", debt);
        else data.remove("traction_debt");
        return super.saveData(data);
    }
    protected static final EntityDataAccessor<Float> ROT_SPEED_ID = SynchedEntityData.defineId(MotorSubsystem.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> LOAD_ID =
            SynchedEntityData.defineId(MotorSubsystem.class, EntityDataSerializers.FLOAT);
    /** 物理线程在申报用电时采样的有符号电门，提交扭矩时使用同一份输入。 */
    private double throttleInput;
    /** 提供给音效和仪表的电门开度绝对值。 */
    private volatile double presentationLoad;
    private static final int RETRIGGER_TICKS = 30;

    /**
     * 声音通道缓存：每个转速档位一个通道。
     */
    private final Map<String, SoundChannel> soundChannels = new LinkedHashMap<>();

    /**
     * 通道键到工况状态的映射，用于按通道计算音高。
     */
    private final Map<String, WorkingState> channelStates = new LinkedHashMap<>();

    public MotorSubsystem(ISubsystemHost owner, String name, MotorSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        shaft = new SourceShaft(attr.staticAttribute.inertia, 0);
        throttle = new ThrottleInput(attr.staticAttribute.throttleInputKeys);
        RED_LINE_SPEED = attr.staticAttribute.redLineRpm * Math.PI / 30.0;//红线转速(rad/s)
        if (attr.getStaticAttribute().workingStates.isEmpty() && getLevel().isClientSide()) {
            attr.getStaticAttribute().createSounds();
        }
        initSoundChannels();
    }

    @Override
    public void onTick() {
        super.onTick();
        // 根据转速和油门播放声音
        Level level = getSubPart().getLevel();
        if (level.isClientSide()) {
            presentationLoad = getSynchedData().get(LOAD_ID);
        } else {
            getSynchedData().set(ROT_SPEED_ID, (float) shaft.speed());
            getSynchedData().set(LOAD_ID, (float) presentationLoad);
        }
        if (level.isClientSide() && this.isActive()) {
            if (soundChannels.isEmpty()) {
                initSoundChannels();
            }
            double rpm = rpm();
            MotorSubsystemStaticAttr.RpmWorkingStates candidates = attr.getStaticAttribute().getAdjacentWorkingStates(rpm);
            if (candidates.center() != MotorSubsystemStaticAttr.EMPTY_WORKING_STATE) {
                updateTwoChannelWeightsByRpm(rpm, candidates);
                tickSoundChannels(SoundSource.PLAYERS, tickCount, 8, 8);
            } else {
                clearChannelWeights();
            }
        } else {
            clearChannelWeights();
        }
        for (String target : attr.rpmOutputTargets.keySet()) {
            sendSignalToAllTargets(target, SignalPins.STORAGE, getRotSpeed());
        }
    }

    private double electromagneticTorque;
    private double startSpeed;
    private volatile double debt;
    private volatile double shaftWork;
    private volatile boolean gridPowered;

    /**
     * 物理线程采样电门并向本车直流母线申报功率。接过储能器的电机在电池脱落后保持限电。
     * @param grid 本步所属装配体的电网
     */
    public void requestTraction(EnergyGrid grid, boolean cut) {
        throttleInput = isActive() && !cut ? throttle.read(this, true) : 0;
        presentationLoad = Math.abs(throttleInput);
        gridPowered |= grid.hasStorage();
        if (gridPowered && (throttleInput != 0 || debt > 0)) grid.requestTraction(attr.staticAttribute.maxPower);
    }

    /**
     * 物理线程提交电磁矩与机械阻力。用本步功率上限约束起步和高速驱动，不在零速除以轴速。
     * @param port 本步源轴
     * @param grid 本步的电网
     * @param dt 物理步长，秒
     */
    public void driveShaft(Shaft port, EnergyGrid grid, double dt) {
        double speed = startSpeed = shaft.speed();
        shaftWork = 0;
        double available = attr.staticAttribute.maxPower * dt;
        if (gridPowered) {
            available *= grid.tractionRatio();
            double paid = Math.min(available, debt);
            grid.useTraction(paid);
            available -= paid;
            debt -= paid;
        }
        double clutch = clutchCapacity();
        double drag = shaft.limitDrag(getDampingTorque(speed), dt);
        electromagneticTorque = driveTorque(speed, throttleInput, dt, available, clutch, drag);
        port.drive(electromagneticTorque - drag, clutch, throttleInput, available);
    }

    public double clutchCapacity() { return isActive() ? 1.5 * attr.staticAttribute.maxTorque : 0; }

    /** 在本机扣除欠账后的供电份额内试算，不触碰电网和本步功记录。 */
    public double torqueAt(double speed, double opening, double dt, double available) {
        double drag = shaft.limitDrag(speed, getDampingTorque(speed), dt);
        return driveTorque(speed, opening, dt, available, clutchCapacity(), drag) - drag;
    }

    private double driveTorque(double speed, double opening, double dt, double available, double clutch, double drag) {
        double drive = opening * getTorqueAtSpeed(speed);
        double inertia = attr.staticAttribute.inertia;
        // 轴速投到电磁矩方向。反拖时只有跨零后的正功需要供电，微小的反向滚动也允许正常起步。
        double direction = Math.signum(drive);
        double speedBound = speed * direction + .5 * dt * (Math.abs(drive) + clutch - drag * direction) / inertia;
        if (speedBound > 0) {
            drive = Math.copySign(Math.min(Math.abs(drive), available / (dt * speedBound)), drive);
        }
        return drive;
    }

    /**
     * 物理线程按电磁矩与绝对角速度的步内均值结算。机械阻尼与离合滑磨不计作回充。
     * @param grid 本步预留电量的电网
     * @param dt 求解器实际步长，秒
     */
    public void settleTraction(EnergyGrid grid, double dt) {
        shaftWork = electromagneticTorque * (startSpeed + shaft.speed()) * .5 * dt;
        if (gridPowered) {
            double joules = shaftWork < 0 ? shaftWork * Math.clamp(attr.staticAttribute.generatorEfficiency, 0, 1)
                    : shaftWork;
            debt += grid.useTraction(joules);
        }
    }

    /** @return 最近求解子步的电磁做功，J。负值代表反拖发电。 */
    public double shaftWork() { return shaftWork; }

    /**
     * 物理线程处理未装车的电机。散件没有牵引电网，只靠内阻减速，保留待偿电量。
     */
    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        if (getLevel().isClientSide() || getSubPart().part.assembly instanceof VehicleCore) return;
        throttleInput = presentationLoad = shaftWork = 0;
        double dt = 1.0 / getPhysicsLevel().getTps();
        shaft.advanceFree(-shaft.limitDrag(getDampingTorque(shaft.speed()), dt), dt);
    }

    /**
     * 根据当前 workingStates 重建多声音通道。
     */
    private void initSoundChannels() {
        soundChannels.clear();
        channelStates.clear();
        for (int i = 0; i < attr.getStaticAttribute().workingStates.size(); i++) {
            List<WorkingState> states = attr.getStaticAttribute().workingStates.get(i);
            if (states == null || states.isEmpty()) continue;
            WorkingState state = states.getFirst();
            String key = "rpm_" + i;
            soundChannels.put(key, new SoundChannel(key, state.sound(), RETRIGGER_TICKS));
            channelStates.put(key, state);
        }
    }

    /**
     * 左右两通道平方插值（等功率思路）：
     * 1. 只给 center 和邻近方向通道分配权重；
     * 2. 其它通道权重强制为 0。
     */
    private void updateTwoChannelWeightsByRpm(double rpm, MotorSubsystemStaticAttr.RpmWorkingStates candidates) {
        // 先清零，确保“除左右两通道外全部为0”。
        clearChannelWeights();

        WorkingState center = candidates.center();
        if (center == MotorSubsystemStaticAttr.EMPTY_WORKING_STATE) return;

        WorkingState left = candidates.left();
        WorkingState right = candidates.right();
        WorkingState neighbor = rpm >= center.rpm() ? right : left;

        String centerKey = findChannelKeyByState(center);
        if (centerKey == null) return;

        if (neighbor == MotorSubsystemStaticAttr.EMPTY_WORKING_STATE) {
            // 无邻近通道时，中心通道独占。
            setChannelWeight(centerKey, 1.0f);
            return;
        }

        String neighborKey = findChannelKeyByState(neighbor);
        if (neighborKey == null) {
            setChannelWeight(centerKey, 1.0f);
            return;
        }

        double minRpm = Math.min(center.rpm(), neighbor.rpm());
        double maxRpm = Math.max(center.rpm(), neighbor.rpm());
        if (maxRpm - minRpm < 1e-4) {
            setChannelWeight(centerKey, 1.0f);
            return;
        }

        double t = Math.clamp((rpm - minRpm) / (maxRpm - minRpm), 0, 1);

        // 平方插值：center 与 neighbor 仅两者有权重。
        float centerWeight;
        float neighborWeight;
        if (neighbor.rpm() > center.rpm()) {
            centerWeight = (float) ((1 - t) * (1 - t));
            neighborWeight = (float) (t * t);
        } else {
            centerWeight = (float) (t * t);
            neighborWeight = (float) ((1 - t) * (1 - t));
        }

        setChannelWeight(centerKey, centerWeight);
        setChannelWeight(neighborKey, neighborWeight);
    }

    private void setChannelWeight(String channelKey, float weight) {
        SoundChannel channel = soundChannels.get(channelKey);
        if (channel != null) {
            channel.setWeight(weight);
        }
    }

    private String findChannelKeyByState(WorkingState target) {
        for (Map.Entry<String, WorkingState> entry : channelStates.entrySet()) {
            if (entry.getValue().equals(target)) return entry.getKey();
        }
        return null;
    }

    private void clearChannelWeights() {
        for (SoundChannel channel : soundChannels.values()) {
            channel.setWeight(0.0f);
        }
    }

    /**
     * 计算给定转速下的扭矩（基于红线功率比模型）。<p>
     * 1. 恒扭矩区（|转速| ≤ 基速）：受电流限制，输出 maxTorque。<br>
     * 2. 功率衰减区（基速 < |转速| ≤ 红线）：功率从 maxPower 线性衰减到
     *    redLinePowerRatio × maxPower，扭矩 = P(ω) / ω。<br>
     * 3. 红线外：扭矩快速衰减。<br>
     * 功率衰减使变速箱在高转速区仍有效益。
     *
     * @param rotSpeed 转速(rad/s)
     * @return 当前转速下的最大扭矩(N · m)
     */
    public double getTorqueAtSpeed(double rotSpeed) {
        double result = 0;
        if (!isActive()) return result;
        double absSpeed = Math.abs(rotSpeed);
        // 基速：恒扭矩区到功率衰减区的转折点 (rad/s)，P = T × ω
        double baseSpeed = attr.staticAttribute.maxPower / Math.max(attr.staticAttribute.maxTorque, 0.01f);
        if (absSpeed <= baseSpeed) {
            // 恒扭矩区
            result = attr.staticAttribute.maxTorque;
        } else if (absSpeed <= RED_LINE_SPEED) {
            // 功率衰减区：功率从 maxPower 线性衰减到 redLinePowerRatio × maxPower
            double k = (absSpeed - baseSpeed) / (RED_LINE_SPEED - baseSpeed);
            double power = attr.staticAttribute.maxPower * (1 - k * (1 - attr.staticAttribute.redLinePowerRatio));
            result = power / absSpeed;
        } else {
            // 红线外：功率指数级快速衰减
            double redLinePower = attr.staticAttribute.maxPower * attr.staticAttribute.redLinePowerRatio;
            result = redLinePower / absSpeed * Math.pow(0.5, (absSpeed - RED_LINE_SPEED) / (RED_LINE_SPEED * 0.1));
        }
        result *= 0.3 + 0.7 * Math.sqrt(getDurability() / getMaxDurability());
        return result;
    }

    /**
     * 计算给定转速下的内部阻力矩
     *
     * @param rotSpeed 转速(rad/s)
     * @return 当前转速下的内部阻力矩(N · m)
     */
    public double getDampingTorque(double rotSpeed) {
        // 在零速附近平滑引入库仑阻力，避免正反转切换时从静止产生冲量。
        double blend = Math.min(1, Math.abs(rotSpeed) / (200 * Math.PI / 30));
        return blend * ITorqueProvider.dragTorque(attr.staticAttribute.dampingFactors, rotSpeed);
    }

    /**
     * 主线程或物理线程读取本端轴速。服务端读取物理快照，客户端读取同步值。
     * @return 带符号的绝对角速度，单位 rad/s
     */
    public double getRotSpeed() {
        return getLevel().isClientSide() ? getSynchedData().get(ROT_SPEED_ID) : shaft.speed();
    }

    /**
     * 主线程和物理线程为仪表及音高换算轴速，反拖时指针按转速大小显示。
     * @return 非负转速，单位 rev/min
     */
    private double rpm() {
        return Math.abs(30 * getRotSpeed() / Math.PI);
    }

    /**
     * 公开电动机转速与负载读数，供 MoLang {@code local.subsystem_value} 按本件实例读取。
     * <p>
     * 字段 {@code rpm} 与引擎同名同口径，按本端轴速换算为每分钟转数的绝对值。
     * 服务端读取物理快照，客户端读取最近一次同步值。
     * <p>
     * 字段 {@code load} 是本步施加到这台电动机上的电门开度绝对值（范围 {@code [0, 1]}），与引擎的
     * {@code load} 同口径。电门松开或电机失效时为 0，正向与反向满电门均为 1。
     * <p>
     * <b>调用线程：</b>主线程或物理线程，只读同步值或已发布快照。
     *
     * @param field 精确小写字段键：{@code rpm}／{@code load}
     * @return 转速（rev/min，≥ 0）或负载（范围 {@code [0, 1]}）；不是这两个字段时交给父类按无读数处理
     */
    @Override
    protected double readPresentationValue(String field) {
        return switch (field) {
            case "rpm" -> rpm();
            case "load" -> presentationLoad;
            default -> super.readPresentationValue(field);
        };
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(ROT_SPEED_ID, 0f);
        builder.define(LOAD_ID, 0f);
    }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getThrottleInputKeys();
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return List.of(SignalPins.THROTTLE, SignalPins.MOVE);
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> result = new HashMap<>(2);
        result.putAll(attr.rpmOutputTargets);
        return result;
    }

    @Override
    public @NotNull Vec3 getPosition(UUID uuid) {
        return SparkMathKt.toVec3(getSubPart().getPosition());
    }

    @Override
    public @NotNull Vec3 getSpeed(UUID uuid) {
        return SparkMathKt.toVec3(getSubPart().getLinearVelocity());
    }

    @Override
    public float getMasterVolume(UUID uuid) {
        if (getSubPart().isRemoved() || !isActive()) return 0f;
        float throttleFactor = 0.3f + 0.7f * (float) presentationLoad;
        double rpm = rpm();
        float lowRpmFactor = rpm < MotorSubsystemStaticAttr.baseRPM
                ? (float) Math.sin(Math.PI * (rpm / MotorSubsystemStaticAttr.baseRPM))
                : 1f;
        return throttleFactor * lowRpmFactor;
    }

    @Override
    public float getPitch(UUID uuid) {
        SoundChannel channel = getChannel(uuid);
        if (channel == null) return 1f;
        WorkingState state = channelStates.get(channel.getChannelKey());
        if (state == null) return 1f;
        double rpm = Math.max(rpm(), 0.5 * MotorSubsystemStaticAttr.baseRPM);
        return (float) Math.clamp(rpm / state.rpm(), 0.5, 2);
    }

    @Override
    public @NotNull Map<String, SoundChannel> getSoundChannels() {
        return soundChannels;
    }
}
