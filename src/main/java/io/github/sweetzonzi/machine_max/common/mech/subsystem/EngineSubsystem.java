package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.sound.IMultiChannelSoundSpreader;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.FmodSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.energy.IMechPowerConsumer;
import io.github.sweetzonzi.machine_max.common.mech.energy.IMechPowerProducer;
import io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.SourceShaft;
import net.minecraft.nbt.CompoundTag;
import io.github.sweetzonzi.machine_max.common.mech.energy.MechPower;
import io.github.sweetzonzi.machine_max.common.mech.signal.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.WorkingState;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.EngineSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.EngineSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.control.PDController;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

public class EngineSubsystem extends BasicSubsystem implements IMultiChannelSoundSpreader, IMechPowerProducer, ITorqueProvider {
    public final EngineSubsystemAttr attr;
    public final SourceShaft shaft = new SourceShaft();

    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        shaft.load(data);
    }

    @Override
    public CompoundTag saveData(CompoundTag data) {
        shaft.save(data);
        return super.saveData(data);
    }
    public final double RED_LINE_SPEED;//红线转速(rad/s)
    public final double MAX_TORQUE_SPEED;//最大扭矩转速(rad/s)
    public final double IDLE_SPEED;//怠速转速(rad/s)
    public final double MAX_TORQUE;//最大扭矩(N·m)
    public final double MIN_IDLE_THROTTLE;//怠速转速下的最小油门
    protected static final EntityDataAccessor<Float> ROT_SPEED_ID = SynchedEntityData.defineId(EngineSubsystem.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> SOUND_THROTTLE_ID =
            SynchedEntityData.defineId(EngineSubsystem.class, EntityDataSerializers.FLOAT);
    public double throttleInput;//当前油门输入（0~1）
    /** 服务端物理线程发布已限幅的开度，主线程再同步给所有客户端。 */
    private volatile float soundThrottle;
    /**
     * 物理线程发布的表现负载：本步实际施加到这台引擎上的油门开度，两端只读。
     * <p>
     * 与 FMOD 工况音的 {@code load} 参数同源（{@link #SOUND_THROTTLE_ID} 就是它的同步副本），
     * 因此内容侧读到的"负载"与声音听到的负载是同一个量；{@link #throttleInput} 是物理线程的
     * 可变字段，不能直接从主线程读，这里发布一份快照。
     */
    private volatile double presentationLoad;
    private final @Nullable FmodSoundAttr fmodSound;
    private @Nullable UUID fmodVoice;
    private boolean fmodAttempted;
    private static final int RETRIGGER_TICKS = 20;
    private static final double SHUTDOWN_STOP_SPEED = 5.0 * Math.PI / 30.0;

    /** 启停用的 FMOD 单次事件，未配置的用途为空。 */
    private final @Nullable FmodSoundAttr fmodStartSound;
    private final @Nullable FmodSoundAttr fmodStopSound;

    /** 客户端上一次观察到的运行状态。引擎第一次以运行状态出现在客户端时算一次启动。 */
    private boolean engineRunning;

    /**
     * 声音通道缓存：每个转速档位一个通道。
     */
    private final Map<String, SoundChannel> soundChannels = new LinkedHashMap<>();

    /**
     * 通道键到工况状态的映射，用于按通道计算音高。
     */
    private final Map<String, WorkingState> channelStates = new LinkedHashMap<>();

    private final PDController coupleTorquePD;

    //能量输出目标：子系统名或连接点名 -> 消费者
    private final Map<String, IMechPowerConsumer> energyTargets = new HashMap<>();

    //TODO: 引擎输出功率随曲轴转角周期性变化，气缸数越多输出扭矩越平稳
    public EngineSubsystem(ISubsystemHost owner, String name, EngineSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        var fmodSounds = attr.getStaticAttribute().getSounds().fmod();
        this.fmodSound = fmodSounds
                .flatMap(sounds -> sounds.drive().map(path -> new FmodSoundAttr(sounds.bank(), path)))
                .orElse(null);
        this.fmodStartSound = fmodSounds
                .flatMap(sounds -> sounds.start().map(path -> new FmodSoundAttr(sounds.bank(), path)))
                .orElse(null);
        this.fmodStopSound = fmodSounds
                .flatMap(sounds -> sounds.stop().map(path -> new FmodSoundAttr(sounds.bank(), path)))
                .orElse(null);
        RED_LINE_SPEED = attr.staticAttribute.redLineRpm * Math.PI / 30.0;//红线转速(rad/s)
        MAX_TORQUE_SPEED = attr.staticAttribute.maxTorqueRpm * Math.PI / 30.0;//最大扭矩转速(rad/s)
        IDLE_SPEED = attr.staticAttribute.idleRpm * Math.PI / 30.0;//怠速转速(rad/s)
        MAX_TORQUE = attr.staticAttribute.maxTorque;
        setRotSpeed((float) (IDLE_SPEED + 1));
        double minThrottle = 1.005 * getDampingTorque(IDLE_SPEED) / getTorqueAtSpeed(IDLE_SPEED);
        MIN_IDLE_THROTTLE = Math.min(minThrottle, 1f);
        coupleTorquePD = new PDController(
                1.5 * attr.getStaticAttribute().getInertia(),
                0.5 * attr.getStaticAttribute().getInertia(),
                1.0 / getPhysicsLevel().getTps()
        );
        if (fmodSound == null && attr.getStaticAttribute().workingStates.isEmpty() && getLevel().isClientSide()) {
            attr.getStaticAttribute().createSounds();
        }
    }

    @Override
    public void onTick() {
        super.onTick();
        if (getLevel().isClientSide()) {
            tickClientSound();
        } else if (fmodSound != null) {
            getSynchedData().set(SOUND_THROTTLE_ID, soundThrottle);
        }
        for (String target : attr.rpmOutputTargets.keySet()) {
            sendSignalToAllTargets(target, SignalPins.STORAGE, getRotSpeed());
        }
    }

    /** 客户端主线程更新持续工况音，每台活跃引擎只选择一条播放路径。 */
    private void tickClientSound() {
        updateEngineRunEdge();
        if (!isActive()) {
            if (fmodVoice != null) fadeFmodSound(fmodVoice);
            fmodVoice = null;
            fmodAttempted = false;
            clearChannelWeights();
            return;
        }
        double rpm = rpm();
        if (fmodSound != null && tickFmodSound(fmodSound, rpm)) return;

        // FMOD 不可用时才为已配置 FMOD 的引擎准备旧采样或合成工况音。
        EngineSubsystemStaticAttr staticAttr = attr.getStaticAttribute();
        if (soundChannels.isEmpty()) {
            if (fmodSound != null && staticAttr.workingStates.isEmpty()) staticAttr.createSounds();
            initSoundChannels();
        }
        EngineSubsystemStaticAttr.RpmWorkingStates candidates = staticAttr.getAdjacentWorkingStates(rpm);
        if (candidates.center() != EngineSubsystemStaticAttr.EMPTY_WORKING_STATE) {
            updateTwoChannelWeightsByRpm(rpm, candidates);
            tickSoundChannels(SoundSource.PLAYERS, tickCount, 8, 8);
        } else {
            clearChannelWeights();
        }
    }

    /**
     * 运行边沿：客户端每次看到运行状态翻转，播放一次启停音。
     * <p>
     * 引擎的“运行”就是 {@link #isActive()}，组装进度跨过工作阈值、子系统失活与摧毁都会翻转它。
     * 状态默认按未运行起算，因此引擎第一次以运行状态出现在客户端（例如载具入世）也算一次启动。
     * <p>
     * <b>调用线程：</b>客户端主线程（{@link #tickClientSound()}）。
     */
    private void updateEngineRunEdge() {
        boolean running = isActive();
        if (running == engineRunning) return;
        engineRunning = running;
        playEngineRunSound(running);
    }

    /**
     * 播放一次启停音：FMOD 单次事件优先，未配置、bank 未加载或实例启动失败时播放原版启停样本。
     * <p>
     * <b>调用线程：</b>客户端主线程（{@link #tickClientSound()}）。
     */
    private void playEngineRunSound(boolean starting) {
        FmodSoundAttr fmod = starting ? fmodStartSound : fmodStopSound;
        if (fmod != null && tryPlayFmodSound(fmod.bank(), fmod.event(), SoundSource.PLAYERS, Map.of()) != null) {
            return;
        }
        EngineSubsystemStaticAttr.EngineSoundAttr sounds = attr.getStaticAttribute().getSounds();
        playLifecycleSound(starting ? sounds.basicSounds().onActivated() : sounds.basicSounds().onDeactivated());
    }

    /** 将实际转速映射到 Studio 的 0–100，以服务端同步的油门开度驱动 load。 */
    private boolean tickFmodSound(FmodSoundAttr sound, double rpm) {
        EngineSubsystemStaticAttr staticAttr = attr.getStaticAttribute();
        double rpmSpan = staticAttr.redLineRpm - staticAttr.idleRpm;
        if (!(rpmSpan > 0) || !Double.isFinite(rpm)) return fmodVoice != null;
        float soundRpm = (float) (100.0 * Math.clamp((rpm - staticAttr.idleRpm) / rpmSpan, 0.0, 1.0));
        float load = getSynchedData().get(SOUND_THROTTLE_ID);

        // 一次激活只尝试启动一次。已结束或失效的实例直接交回原有工况音路径。
        if (!fmodAttempted) {
            fmodAttempted = true;
            fmodVoice = tryPlayFmodSound(sound.bank(), sound.event(), SoundSource.PLAYERS,
                    Map.of("rpm", soundRpm, "load", load));
        } else if (fmodVoice != null && (!setFmodParameter(fmodVoice, "rpm", soundRpm)
                || !setFmodParameter(fmodVoice, "load", load))) {
            stopFmodSound(fmodVoice);
            fmodVoice = null;
        }
        return fmodVoice != null;
    }

    /** 工况音沿用 Launcher 的车内混音判定，由播放端读取当前听者。 */
    @Override
    public boolean shouldApplyInteriorEffect(@Nullable Entity listener, boolean firstPerson) {
        return isInteriorListener(listener, firstPerson);
    }

    /** 主线程移除部件时，先停止仍在播放的 FMOD 工况音。 */
    @Override
    public void onDetach() {
        stopClientFmodSound();
        super.onDetach();
    }

    /**
     * 引擎的启停音由运行边沿播放，基类的 active 边沿不再出声。
     * <p>
     * 引擎默认就是 active，而 {@link BasicSubsystem} 只在 {@code setActive} 的边沿播放启停样本：
     * 组装进度跨过工作阈值时不会调用它，摧毁时又会在 {@code setActive(false)} 上放一次停机音，
     * 与运行边沿的那一次叠在一起。启停样本因此统一交给 {@link #playEngineRunSound(boolean)}。
     */
    @Override
    public void onActive() {
    }

    @Override
    public void onDisabled() {
    }

    /** 客户端主线程停止 FMOD 工况音，重新载入区块时可再尝试启动。 */
    public void stopClientFmodSound() {
        if (fmodVoice != null) stopFmodSound(fmodVoice);
        fmodVoice = null;
        fmodAttempted = false;
    }

    @Override
    public void onPrePhysicsTick() {
        Map<String, Float> feedbacks = collectFeedbackSpeeds();
        boolean engineActive = isActive();
        // 油门按驾驶输入取：离合器分离时没有反馈，但油门照样有效，否则空挡轰不到转速。
        updateThrottleInput();
        if (!engineActive) {
            throttleInput = 0;
        } else if (throttleInput < 0) {
            // 没有任何油门信号（没人驾驶、控制器没接管）时保持怠速
            throttleInput = MIN_IDLE_THROTTLE;
        } else if (isShifting()) {
            // 换挡的无动力窗口里主动断油，与变速箱的 switch_time 对齐
            throttleInput = MIN_IDLE_THROTTLE;
        }
        double rotSpeed = getRotSpeed();
        if (engineActive) {
            if (rotSpeed / IDLE_SPEED < 1.05) throttleInput = Math.clamp(throttleInput, MIN_IDLE_THROTTLE, 1);
            else throttleInput = Math.clamp(throttleInput, 0, 1);
        }
        if (fmodSound != null && !getLevel().isClientSide()) {
            soundThrottle = Double.isFinite(throttleInput) ? (float) throttleInput : 0f;
        }
        presentationLoad = Math.clamp(Math.abs(throttleInput), 0, 1);
        double engineTorque = engineActive ? throttleInput * getTorqueAtSpeed(rotSpeed) : 0.0;
        double dampingTorque = engineActive ? getDampingTorque(rotSpeed) : calculateDampingTorque(rotSpeed);
        double netTorque = engineTorque - dampingTorque;
        if (feedbacks.isEmpty()) {
            PowertrainTrace.log(getLevel(), physicsTickCount, 1, "engine",
                    "free rot={} thr={} tqmax={} tqeng={} damp={} net={} active={}",
                    rotSpeed, throttleInput, getTorqueAtSpeed(rotSpeed), engineTorque, dampingTorque, netTorque, engineActive);
            if (!getSubPart().level.isClientSide()) {
                rotSpeed += netTorque / attr.staticAttribute.inertia / getPhysicsLevel().getTps();
                if (engineActive) {
                    rotSpeed = 0.995 * Math.clamp(rotSpeed, 0.5 * IDLE_SPEED, RED_LINE_SPEED * 1.05) + 0.005 * IDLE_SPEED;
                } else {
                    rotSpeed = clampShutdownSpeed(rotSpeed, RED_LINE_SPEED * 1.05);
                }
                setRotSpeed((float) rotSpeed);
            }
            pushMechPower(MechPower.ZERO);
        } else {
            float avgFeedback = 0;
            int count = 0;
            for (float speed : feedbacks.values()) {
                avgFeedback += speed;
                count++;
            }
            if (count > 0) avgFeedback /= count;
            double speedDiff = rotSpeed - avgFeedback;
            double coupleTorque = Math.abs(speedDiff) < 5 ? Math.clamp(
                    engineActive ? this.coupleTorquePD.step(0, Math.abs(speedDiff) < 10 ? speedDiff * speedDiff / 10 : speedDiff) : 0,
                    -0.25 * attr.getStaticAttribute().maxTorque,
                    0.25 * attr.getStaticAttribute().maxTorque
            ) : 0;
            if (!getSubPart().level.isClientSide()) {
                rotSpeed += (netTorque - coupleTorque) / attr.staticAttribute.inertia / getPhysicsLevel().getTps();
                PowertrainTrace.log(getLevel(), physicsTickCount, 1, "engine",
                        "load rot={} thr={} tqmax={} tqeng={} damp={} net={} fb={} nfb={} diff={} couple={} active={}",
                        rotSpeed, throttleInput, getTorqueAtSpeed(rotSpeed), engineTorque, dampingTorque, netTorque,
                        avgFeedback, count, speedDiff, coupleTorque, engineActive);
                if (engineActive) {
                    rotSpeed = Math.clamp(rotSpeed, 0.1 * IDLE_SPEED, RED_LINE_SPEED * 2);
                    rotSpeed = 0.95 * Math.clamp(rotSpeed, 0.5 * IDLE_SPEED, RED_LINE_SPEED * 1.05) + 0.05 * avgFeedback;
                } else {
                    if (avgFeedback > 0) {
                        rotSpeed = 0.95 * Math.clamp(rotSpeed, 0, RED_LINE_SPEED * 1.05) + 0.05 * avgFeedback;
                    }
                    rotSpeed = clampShutdownSpeed(rotSpeed, RED_LINE_SPEED * 2);
                }
                setRotSpeed((float) rotSpeed);
            }
            pushMechPower(new MechPower((float) ((netTorque + coupleTorque) * rotSpeed), (float) rotSpeed));
        }
    }

    @Override
    public Map<String, IMechPowerConsumer> getMechPowerTargets() {
        return energyTargets;
    }

    @Override
    public void rebuildMechPowerTargets() {
        energyTargets.clear();
        String target = attr.getPowerOutputTarget();
        if (target == null || target.isEmpty()) return;
        IMechPowerConsumer consumer = resolveEnergyTarget(target);
        if (consumer != null) {
            energyTargets.put(target, consumer);
        }
    }

    private IMechPowerConsumer resolveEnergyTarget(String targetName) {
        var sub = getOwner().findOwnSubsystem(targetName);
        if (sub instanceof IMechPowerConsumer consumer) return consumer;
        if (getSubPart().connectors.containsKey(targetName)) {
            return getSubPart().connectors.get(targetName).mechanicalEnergyPort;
        }
        return null;
    }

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

    private void updateTwoChannelWeightsByRpm(double rpm, EngineSubsystemStaticAttr.RpmWorkingStates candidates) {
        clearChannelWeights();
        WorkingState center = candidates.center();
        if (center == EngineSubsystemStaticAttr.EMPTY_WORKING_STATE) return;
        WorkingState left = candidates.left();
        WorkingState right = candidates.right();
        WorkingState neighbor = rpm >= center.rpm() ? right : left;
        String centerKey = findChannelKeyByState(center);
        if (centerKey == null) return;
        if (neighbor == EngineSubsystemStaticAttr.EMPTY_WORKING_STATE) {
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
     * 计算给定转速下的最大扭矩
     *
     * @param rotSpeed 转速(rad/s)
     * @return 当前转速下的最大扭矩(N · m)
     */
    public double getTorqueAtSpeed(double rotSpeed) {
        double result = 0;
        if (rotSpeed <= 0) return result;
        else if (rotSpeed <= IDLE_SPEED) {
            result = rotSpeed / IDLE_SPEED * MAX_TORQUE * attr.getStaticAttribute().getIdleRpmTorqueRatio();
        } else if (rotSpeed <= MAX_TORQUE_SPEED) {//线性上升段：怠速 -> 最大扭矩转速，在怠速扭矩和最大扭矩之间线性插值
            double k = (rotSpeed - IDLE_SPEED) / (MAX_TORQUE_SPEED - IDLE_SPEED);
            result = k * MAX_TORQUE + (1 - k) * MAX_TORQUE * attr.getStaticAttribute().getIdleRpmTorqueRatio();
        } else if (rotSpeed <= RED_LINE_SPEED) {//平台段：最大扭矩转速 -> 红线转速，在最大扭矩和全功率扭矩之间线性插值
            double k = (rotSpeed - MAX_TORQUE_SPEED) / (RED_LINE_SPEED - MAX_TORQUE_SPEED);
            result = k * MAX_TORQUE * attr.getStaticAttribute().getRedLineRpmTorqueRatio() + (1 - k) * MAX_TORQUE;
        } else { //超速时动力大幅衰减
            result = Math.pow(5, -10 * (rotSpeed - RED_LINE_SPEED) / RED_LINE_SPEED)
                    * Math.min(MAX_TORQUE * attr.getStaticAttribute().getRedLineRpmTorqueRatio(), attr.staticAttribute.maxPower / rotSpeed);
        }
        result = Math.min(result, attr.getStaticAttribute().getMaxPower() / rotSpeed);//限制最大输出功率
        result *= 0.3 + 0.7 * Math.sqrt(getDurability() / getMaxDurability());//耐久度影响
        //TODO:扭矩输出根据转速和气缸数周期性变化
        return result;
    }

    /**
     * 计算给定转速下的内部阻力矩
     *
     * @param rotSpeed 转速(rad/s)
     * @return 当前转速下的内部阻力矩(N · m)
     */
    public double getDampingTorque(double rotSpeed) {
        if (Math.abs(rotSpeed) <= IDLE_SPEED) return 0;
        return calculateDampingTorque(rotSpeed);
    }

    private double calculateDampingTorque(double rotSpeed) {
        double result = 0;
        for (int i = 0; i < attr.staticAttribute.dampingFactors.size(); i++) {
            result += attr.staticAttribute.dampingFactors.get(i) * Math.pow(Math.abs(rotSpeed), i);
        }
        return Math.signum(rotSpeed) * result;
    }

    private double clampShutdownSpeed(double rotSpeed, double maxSpeed) {
        double clampedSpeed = Math.clamp(rotSpeed, 0, maxSpeed);
        return clampedSpeed <= SHUTDOWN_STOP_SPEED ? 0 : clampedSpeed;
    }

    /**
     * 获取油门信号，控制油门开度进而控制发动机输出功率
     */
    private void updateThrottleInput() {
        double powerControlInput = -1;
        for (String inputKey : attr.staticAttribute.throttleInputKeys) {
            SignalChannel throttleChannel = getSignalInputChannels().get(SignalPins.THROTTLE.slotKey(inputKey));
            if (throttleChannel != null && throttleChannel.getFirstSignal() instanceof Float throttle) {
                powerControlInput = throttle;
                break;
            }
            SignalChannel moveChannel = getSignalInputChannels().get(SignalPins.MOVE.slotKey(inputKey));
            if (moveChannel != null && moveChannel.getFirstSignal() instanceof MoveInputSignal move) {
                powerControlInput = Math.abs(move.getMoveInput()[2] / 100f);
                break;
            }
        }
        throttleInput = powerControlInput;
    }

    /**
     * 相连的变速箱里是否有正在换挡的。
     *
     * <p>换挡窗口内动力链被主动断开、也没有反馈，油门应当切到怠速；司机自己踩下离合器
     * 则不属于换挡，油门保持有效。</p>
     */
    private boolean isShifting() {
        for (IMechPowerConsumer consumer : getMechPowerTargets().values()) {
            if (consumer instanceof GearboxSubsystem gearbox && gearbox.isShifting()) {
                return true;
            }
        }
        return false;
    }

    public double getRotSpeed() {
        return getSynchedData().get(ROT_SPEED_ID);
    }

    /**
     * 本端转速的仪表口径：每分钟转数，取绝对值。
     * <p>
     * 转速以 rad/s 存于同步值，而内容作者要的是转速表上的量，换算只在这里做一次。取绝对值是因为
     * 被倒拖（车轮反过来带着曲轴转）时同步值为负，指针与音高仍按大小走；本端读到的就是本端已有的
     * 同步值，服务端是物理步刚写入的，客户端是最近一次同步落地的，允许停机后继续滑转。
     *
     * @return 转速绝对值（rev/min），恒不小于 0
     */
    private double rpm() {
        return Math.abs(30 * getRotSpeed() / Math.PI);
    }

    /**
     * 公开引擎转速与负载读数，供 MoLang {@code local.subsystem_value} 按本件实例读取。
     * <p>
     * 字段 {@code rpm} 是本端已有同步转速（{@link #getRotSpeed()}）换算出的每分钟转数绝对值，
     * 电动机公开同一个字段名与同一套口径，作者不必为两种动力源记两套字段名。
     * <p>
     * 字段 {@code load} 是本步施加到这台引擎上的油门开度（{@code [0, 1]}），与 FMOD 工况音的
     * {@code load} 参数同源：断油与换挡窗口降到 0，失效时为 0，踏板踩满为 1。它表达"这台机器
     * 此刻有多吃力"，与转速分开——低转速满油门（拖挡）与高转速满油门都是 1，抖振幅度再按
     * 转速叠加由内容决定。
     * <p>
     * 全车共享的 {@code engine_speed} 频道仍是独立仪表与其他零件的输入，本读数不经过它，
     * 也不替代它。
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

    public void setRotSpeed(float rotSpeed) {
        getSynchedData().set(ROT_SPEED_ID, rotSpeed);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(ROT_SPEED_ID, 0f);
        builder.define(SOUND_THROTTLE_ID, 0f);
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
        return 0.5f + 0.5f * (float) Math.clamp(Math.abs(throttleInput), 0, 1);
    }

    @Override
    public float getPitch(UUID uuid) {
        SoundChannel channel = getChannel(uuid);
        if (channel == null) return 1f;
        WorkingState state = channelStates.get(channel.getChannelKey());
        if (state == null) return 1f;
        double rpm = Math.max(rpm(), 0.5 * attr.getStaticAttribute().getIdleRpm());
        return (float) Math.clamp(rpm / state.rpm(), 0.5, 2);
    }

    @Override
    public @NotNull Map<String, SoundChannel> getSoundChannels() {
        return soundChannels;
    }
}
