package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CarControllerSubsystemStaticAttr.HandBrakeSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import jme3utilities.math.MyQuaternion;
import lombok.Getter;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 地面载具控制器的共享部分。
 *
 * <p>承载驾驶输入、发动机/电动机/变速箱发现、自动换挡与共享输出；
 * 轮式转向/漂移/ABS 留在 {@link CarControllerSubsystem}，履带的差速分配留在
 * {@code TrackControllerSubsystem}。本类不假设执行器与控制器位于同一个
 * {@code SubPart}：local 名、连接点端口和 {@code global} 广播都是合法目标。</p>
 */
@Getter
public abstract class AbstractGroundControllerSubsystem extends BasicSubsystem {

    private static final List<SignalPin<?>> SIGNAL_PINS = List.of(
            SignalPins.MOVE,
            SignalPins.CLUTCH,
            SignalPins.HAND_BRAKE,
            SignalPins.TOGGLE_HAND_BRAKE,
            SignalPins.SHIFT_UP,
            SignalPins.SHIFT_DOWN,
            SignalPins.TOGGLE_ENGINE
    );

    /** 当前由 MOVE 引脚裁决出的唯一驾驶归属者与越级量。 */
    private record DriveOwner(ISignalSender sender, int priority) {
    }

    /** MOVE 引脚三键选主结果。 */
    private record MoveSelection(ISignalSender sender, int priority, MoveInputSignal signal) {
    }

    /** 当前采纳的移动信号所对应的实体：座位乘员、无人驾驶的载具代理，或没有可用实体时的空值。 */
    @Nullable
    public volatile LivingEntity controller;
    /** 当前 MOVE 归属者快照；无有效移动发送者时为 {@code null}。 */
    @Nullable
    private volatile DriveOwner currentOwner;
    public byte[] moveInput;
    public byte[] moveInputConflict;
    /**
     * 车身纵向速度（格/秒，正为前进），物理线程在每个物理步开头写入。<br>
     * 读方不止物理线程：无人驾驶的驾驶环在主线程每 tick 把它喂给跟踪器，它是那个环唯一的车速来源。
     * 因此这一格是 {@code volatile}——主线程读到相邻两步混起来的组合没有意义，读到上一步的完整值才有。
     */
    public volatile float speed = 0.0f;

    /** 有效手刹状态（{@code heldHandBrake || latchedHandBrake}）。 */
    public boolean handBrake = false;
    /** 按住型手刹（{@link SignalPins#HAND_BRAKE}）的当前状态；仅物理线程写。 */
    private boolean heldHandBrake = false;
    /** 驻车/切换型手刹（{@link SignalPins#TOGGLE_HAND_BRAKE} 与自动手刹）的当前状态；仅物理线程写。 */
    private boolean latchedHandBrake = false;
    /** 离合踏板按住状态，用于精确捕获松开边沿恢复接合而不永久阻塞自动换挡。 */
    private boolean clutchPedalHeld = false;
    private byte requestedDirection;
    private boolean autoShiftAllowed;

    /** 最近一次驾驶输入的车体方向，供物理线程旁路评估。 */
    public byte requestedDirection() { return requestedDirection; }

    public boolean controlsSource(ITorqueProvider source) {
        return engines.containsKey(source) || motors.containsKey(source);
    }

    public boolean permitsShift(GearboxSubsystem box) {
        Float manual = overrideCountDown.get(box);
        return !clutchPedalHeld && gearboxes.containsKey(box)
                && (manual == null || manual <= 0) && autoShiftAllowed;
    }

    /** 只在原选挡点读取驾驶偏好，旁路沿用本步的决定。 */
    protected final boolean sampleAutoShiftPermission() {
        autoShiftAllowed = ControlPreference.shouldAutoSwitchGear(this);
        return autoShiftAllowed;
    }

    public volatile float actualThrottle = 0f;
    public volatile float actualBrake = 0f;
    public volatile float actualHandBrake = 0f;
    public volatile float actualSteering = 0f;

    /**
     * 表现样本：物理线程在本步控制计算之后冻结一份、主线程与物理线程都只读这一份。<br>
     * 三个控制量必须同属一物理步——分别读 {@link #actualSteering} 等字段时，主线程（交互区门控
     * 表达式每 tick 求值一次）可能读到相邻两步混起来的组合。{@code null} 表示本端还没有样本。
     */
    @Nullable
    private volatile ControlSample presentationSample;

    /**
     * 一物理步内的车控表现读数。
     * <p>
     * 转向与油门沿用发给仪表的表现口径：没有驾驶输入时归零（方向盘回中、踏板抬起），不把
     * 最后一次驾驶值留在读数里。制动是平滑后的行车制动力，离座后按车控已有行为逐步衰减；
     * 控制器失效时三者一并归零。车速不随驾驶输入归零——它是车身此刻的实际纵向速度，
     * 与发给仪表的 {@code vehicle_speed} 频道同源同号，离座后仍按物理步递减到停。
     *
     * @param steering 表现转向量，范围 [-1, 1]，正值为右转
     * @param throttle 踏板开度绝对值，范围 [0, 1]，不表示倒车方向
     * @param brake    行车制动量，范围 [0, 1]，与手刹分开
     * @param speed    车身纵向速度，单位格/秒，正为前进、负为倒车
     */
    protected record ControlSample(double steering, double throttle, double brake, double speed) {
    }

    /** 主线程：停用后已按配置线路复位过一次输出，避免每 tick 重复投递空信号。 */
    private boolean outputsReset;
    /** 客户端主线程的手刹声基线，首次 tick 和区块恢复后的首次 tick 只记录状态。 */
    private long lastHandBrakeSoundTick = Long.MIN_VALUE;
    private boolean lastHandBrakeSound;

    protected final ConcurrentMap<ISignalReceiver, Float> overrideCountDown = new ConcurrentHashMap<>();

    /** 自动手刹拉起条件里的油门上限：抬到这个量以下才算“脚离开踏板”。 */
    private static final float HAND_BRAKE_ENGAGE_THROTTLE = 0.01f;
    /** 自动手刹松开条件里的油门下限：踩到这个量以上才算“要起步”。 */
    private static final float HAND_BRAKE_RELEASE_THROTTLE = 0.05f;
    /** 自动手刹拉起条件里的制动上限：踩着刹车不算停车请求，由脚刹自己保持。 */
    private static final float HAND_BRAKE_ENGAGE_BRAKE = 0.01f;
    /** 自动手刹拉起条件里的车速上限（格/秒）：车还在爬的时候不拉起。 */
    private static final float HAND_BRAKE_ENGAGE_SPEED = 1f;
    /** 自动拉起后压住再次切换的时长（秒），与 {@link #overrideCountDown} 每 tick 减 0.05 同尺。 */
    private static final float HAND_BRAKE_ENGAGE_COOLDOWN = 0.5f;
    /** 自动松开后压住再次切换的时长（秒）：油门来回点动时手刹不跟着抖。 */
    private static final float HAND_BRAKE_RELEASE_COOLDOWN = 2f;

    /** 服务端行车记录仪；null = 未录制。主线程开闭，物理线程只提交采样。 */
    @Nullable
    private volatile DriveTelemetry telemetry;
    /** 上一物理步的车速，用于算纵向加速度；仅物理线程读写。 */
    private float telemetryPreviousSpeed = Float.NaN;
    /**
     * 行车记录仪取姿态用的缓存：机身旋转、一个中转轴、三根机身轴（前/上/右）、线速度与角速度。
     * 仅物理线程读写。
     */
    private final Quaternion telemetryRotation = new Quaternion();
    private final Vector3f telemetryAxis = new Vector3f();
    private final Vector3f telemetryForward = new Vector3f();
    private final Vector3f telemetryUp = new Vector3f();
    private final Vector3f telemetryRight = new Vector3f();
    private final Vector3f telemetryVelocity = new Vector3f();
    private final Vector3f telemetryAngular = new Vector3f();

    /** 执行器绑定快照：整体替换发布，物理线程只读。键为到达频道。 */
    protected volatile Map<EngineSubsystem, String> engines = Map.of();
    protected volatile Map<MotorSubsystem, String> motors = Map.of();
    protected volatile Map<GearboxSubsystem, String> gearboxes = Map.of();
    /** 物理线程/主线程事件投递的一次性请求，引擎启停留在主线程处理，换挡与驻车手刹切回物理步消费。 */
    private final AtomicBoolean engineTogglePending = new AtomicBoolean();
    private final AtomicInteger pendingHandBrakeToggles = new AtomicInteger();
    private final ConcurrentLinkedQueue<Boolean> pendingShifts = new ConcurrentLinkedQueue<>();

    protected float avgEngineMaxSpeed = 0f;
    protected float avgEngineMinSpeed = 0f;
    protected float avgEngineMaxTorqueSpeed = 0f;
    protected int engineCount = 0;
    protected int motorCount = 0;

    protected AbstractGroundControllerSubsystem(ISubsystemHost owner, String name, BasicSubsystemDynamicAttr attr) {
        super(owner, name, attr);
    }

    // ===== 子类提供的属性/执行器差异 =====

    protected abstract List<String> getControlInputKeys();

    protected abstract Map<String, List<String>> getControlOutputTargets();

    protected abstract Map<String, List<String>> getSpeedOutputTargets();

    protected abstract Map<String, List<String>> getThrottleOutputTargets();

    protected Map<String, List<String>> getSteeringOutputTargets() {
        return Map.of();
    }

    protected abstract Map<String, List<String>> getBrakeOutputTargets();

    protected abstract Map<String, List<String>> getHandbrakeOutputTargets();

    /** 返回此类车控使用的生命周期与手刹操作音配置。 */
    protected abstract HandBrakeSoundAttr getHandBrakeSounds();

    public abstract boolean isAutoHandBrakeEnabled();

    public abstract boolean isManualGearShift();

    /**
     * 转向输入平滑系数。默认沿用轮式控制器的 0.1。
     */
    protected float getSteeringSmoothing() {
        return 0.1f;
    }

    /**
     * 油门/刹车输入平滑系数。默认沿用轮式控制器的 0.2。
     */
    protected float getBrakeSmoothing() {
        return 0.2f;
    }

    /**
     * 把当前控制量分发给本类的执行器。
     * 调用点在 {@link #onPrePhysicsTick()} 内，已经完成输入平滑、自动换挡与发动机/电机油门发送。
     */
    protected abstract void distributeDriveControl();

    /**
     * 处理发动机/电机/变速箱之外的同类执行器（车轮、履带等）。
     *
     * @param sender  已解析的执行器实例
     * @param channel 到达频道
     */
    protected void onActuatorDiscovered(ISignalSender sender, String channel) {
    }

    /**
     * 通用握手发送完成后的钩子，用于重建子类自己的执行器绑定。
     */
    protected void onHandShakeComplete() {
    }

    /**
     * 物理 tick 开始、输入平滑之前的钩子。轮式在这里计算漂移状态，摩托车在这里读取倾角。
     */
    protected void onGroundControlBegin() {
    }

    /**
     * 输入平滑之后的钩子。摩托车在这里施加平衡力矩。
     */
    protected void onGroundControlAfterInput() {
    }

    /** 意图模式的纵向动力请求；履带可把转向输入计入动力需求。物理线程调用。 */
    protected float resolveDriveIntent(float longitudinalInput) {
        return longitudinalInput;
    }

    /**
     * 意图模式的制动请求。默认与纵向输入一致；履带可把转向从制动请求中分离，
     * 避免 A/D 在倒车或制动时被当成油门/刹车。物理线程调用。
     */
    protected float resolveBrakeIntent(float longitudinalInput) {
        return longitudinalInput;
    }

    // ===== 生命周期 =====

    @Override
    public void onTick() {
        super.onTick();
        if (!getLevel().isClientSide() && engineTogglePending.getAndSet(false)) {
            toggleEngines();
        }
        flushTelemetry();
        for (Map.Entry<String, List<String>> entry : getSpeedOutputTargets().entrySet()) {
            String signalChannel = entry.getKey();
            for (String targetName : entry.getValue()) {
                sendSignalToTarget(signalChannel, SignalPins.STORAGE, targetName, this.speed);
            }
        }
        updateMoveInputs();
        if (isActive()) {
            outputsReset = false;
            sendControlOutputs();
            for (Map.Entry<ISignalReceiver, Float> entry : overrideCountDown.entrySet()) {
                if (entry.getValue() > 0) {
                    entry.setValue(entry.getValue() - 0.05f);
                }
            }
        } else if (!outputsReset) {
            outputsReset = true;
            resetSignalOutputs();
        }
        if (getLevel().isClientSide()) tickHandBrakeSound();
    }

    /**
     * 客户端主线程：按各机车控计算出的有效手刹状态播放一次操作声。
     * 物理线程通过 volatile 的 actualHandBrake 发布制动量，阈值为 0.1。
     * 连续持有手刹不重复发声；FMOD 配置不可用时静音，未配置 FMOD 时使用 OGG。
     */
    private void tickHandBrakeSound() {
        long now = getLevel().getGameTime();
        boolean engaged = actualHandBrake >= 0.1f;
        boolean changed = now == lastHandBrakeSoundTick + 1 && engaged != lastHandBrakeSound;
        lastHandBrakeSoundTick = now;
        lastHandBrakeSound = engaged;
        if (!changed) return;

        HandBrakeSoundAttr sounds = getHandBrakeSounds();
        if (sounds.fmod().isPresent()) {
            var fmod = sounds.fmod().orElseThrow();
            tryPlayFmodSound(fmod.bank(), fmod.handbrake(), SoundSource.NEUTRAL, Map.of());
        } else {
            var position = getSubPart().getPosition();
            getLevel().playLocalSound(position.x, position.y, position.z,
                    engaged ? sounds.handBrakeOn() : sounds.handBrakeOff(), SoundSource.NEUTRAL, 1f, 1f, false);
        }
    }

    /** 主线程：把上一物理步算出的控制量按配置线路投递。 */
    private void sendControlOutputs() {
        // 油门内部已归一化，负号仅表示倒车；离座后则不能继续发送最后一次驾驶值。
        boolean driving = moveInput != null;
        float throttleFeedback = driving ? Math.abs(actualThrottle) : 0f;
        float steeringFeedback = driving ? actualSteering : 0f;
        for (Map.Entry<String, List<String>> entry : getThrottleOutputTargets().entrySet()) {
            String signalChannel = entry.getKey();
            for (String targetName : entry.getValue()) {
                sendSignalToTarget(signalChannel, SignalPins.STORAGE, targetName, throttleFeedback);
            }
        }
        for (Map.Entry<String, List<String>> entry : getSteeringOutputTargets().entrySet()) {
            String signalChannel = entry.getKey();
            for (String targetName : entry.getValue()) {
                sendSignalToTarget(signalChannel, SignalPins.STORAGE, targetName, steeringFeedback);
            }
        }
        for (Map.Entry<String, List<String>> entry : getBrakeOutputTargets().entrySet()) {
            String signalChannel = entry.getKey();
            for (String targetName : entry.getValue()) {
                sendSignalToTarget(signalChannel, SignalPins.STORAGE, targetName, actualBrake);
            }
        }
        for (Map.Entry<String, List<String>> entry : getHandbrakeOutputTargets().entrySet()) {
            String signalChannel = entry.getKey();
            for (String targetName : entry.getValue()) {
                sendSignalToTarget(signalChannel, SignalPins.STORAGE, targetName, actualHandBrake);
            }
        }
    }

    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        this.speed = -getOwner().getSubPart().getLinearVelocityLocal().z;
        onGroundControlBegin();

        if (isActive()) {
            if (this.moveInput != null) {
                float smoothing = Math.clamp(getSteeringSmoothing(), 0f, 1f);
                actualSteering = actualSteering * (1f - smoothing) + (moveInput[4] / 100f) * smoothing;
            }
            updateRegularInputs();
            actualHandBrake = handBrake ? 1f : 0f;
            onGroundControlAfterInput();
            distributeControlSignals();
            if (PowertrainTrace.isEnabled()) {
                PowertrainTrace.log(getLevel(), physicsTickCount, 5, "controller",
                        "{} move={} thr={} brake={} hbrake={} steer={} speed={} hbrake_btn={}",
                        getName(), moveInput == null ? "none" : Arrays.toString(moveInput),
                        actualThrottle, actualBrake, actualHandBrake, actualSteering, speed, handBrake);
            }
        }
        publishPresentationSample();
        sampleTelemetry();
    }

    /**
     * 物理线程：在本步控制计算完成后冻结一份表现样本并整体发布。
     * <p>
     * 物理线程与主线程的读方因此看到同一组量：本步的转向、油门、制动与车速要么一起是新的，要么一起
     * 是上一次发布的。首次物理步之前、以及被销毁的控制器不再有后续步骤时，{@code null} 表示
     * 本端没有样本；停用与离座只把读数归零，样本本身仍然有效。
     */
    private void publishPresentationSample() {
        boolean active = isActive();
        boolean driving = active && moveInput != null;
        presentationSample = new ControlSample(
                driving ? actualSteering : 0.0,
                driving ? Math.abs(actualThrottle) : 0.0,
                active ? actualBrake : 0.0,
                speed);
    }

    /**
     * 读取已发布样本的转向量。
     *
     * <p><b>调用线程：</b>主线程或物理线程。</p>
     *
     * @return 表现转向量 [-1, 1]；还没有样本时为 {@link Double#NaN}
     */
    protected final double presentationSteering() {
        ControlSample sample = presentationSample;
        return sample != null ? sample.steering() : Double.NaN;
    }

    /**
     * 读取已发布样本的踏板开度绝对值。
     *
     * <p><b>调用线程：</b>主线程或物理线程。</p>
     *
     * @return 开度 [0, 1]；还没有样本时为 {@link Double#NaN}
     */
    protected final double presentationThrottle() {
        ControlSample sample = presentationSample;
        return sample != null ? sample.throttle() : Double.NaN;
    }

    /**
     * 读取已发布样本的行车制动量。
     *
     * <p><b>调用线程：</b>主线程或物理线程。</p>
     *
     * @return 制动量 [0, 1]；还没有样本时为 {@link Double#NaN}
     */
    protected final double presentationBrake() {
        ControlSample sample = presentationSample;
        return sample != null ? sample.brake() : Double.NaN;
    }

    /**
     * 读取已发布样本的车身纵向速度。
     *
     * <p>与发给仪表的 {@code vehicle_speed} 频道同源：都是本步开头从刚体局部线速度取的
     * {@code -vz}，因此读数的正负与大小和频道值一致。</p>
     *
     * <p><b>调用线程：</b>主线程或物理线程。</p>
     *
     * @return 纵向速度，单位格/秒，正为前进；还没有样本时为 {@link Double#NaN}
     */
    protected final double presentationSpeed() {
        ControlSample sample = presentationSample;
        return sample != null ? sample.speed() : Double.NaN;
    }

    @Override
    public void onAttach() {
        super.onAttach();
        handShake();
    }

    @Override
    public void onDetach() {
        controller = null;
        currentOwner = null;
        pendingHandBrakeToggles.set(0);
        pendingShifts.clear();
        engineTogglePending.set(false);
        heldHandBrake = false;
        clutchPedalHeld = false;
        super.onDetach();
        stopTelemetry();
    }

    // ===== 行车记录仪 =====

    /**
     * 主线程：在 {@code <gamedir>/logs/machine_max/} 创建整车 CSV 和可选的逐轮伴随表。
     *
     * <p>只在服务端开录：客户端调用直接返回 false，因此客户端既不建文件也不做逐 tick 采样。</p>
     *
     * @return 整份录制创建成功时返回 true；已在录制、当前是客户端或无法创建文件时返回 false
     */
    public boolean startTelemetry() {
        if (telemetry != null || getLevel().isClientSide()) {
            return false;
        }
        IPartAssembly assembly = getOwner().getSubPart().getPart().assembly;
        String subject = (assembly == null ? "vehicle" : assembly.getAssemblyName()) + "-" + getName();
        try {
            DriveTelemetry recorder = DriveTelemetry.open(subject, telemetryHeader(), telemetryWheelHeader());
            // 先开启所需的全部文件，再发布句柄，避免物理线程采到只准备好一半的录制。
            telemetryPreviousSpeed = Float.NaN;
            telemetry = recorder;
            MachineMax.LOGGER.info("行车记录仪开始: {}", recorder.path());
            return true;
        } catch (IOException e) {
            MachineMax.LOGGER.error("行车记录仪创建失败: {}", e.toString());
            return false;
        }
    }

    /**
     * 主线程：解除录制句柄的发布，排空并关闭整车表和可选的逐轮表。
     *
     * @return 本次录制的文件、入队行数及丢行或写入错误摘要；未在录制时返回 {@code null}
     */
    @Nullable
    public String stopTelemetry() {
        DriveTelemetry recorder = telemetry;
        if (recorder == null) {
            return null;
        }
        telemetry = null;
        recorder.close();
        String summary = recorder.description();
        MachineMax.LOGGER.info("行车记录仪结束: {}", summary);
        return summary;
    }

    public boolean isTelemetryActive() {
        return telemetry != null;
    }

    /** 主线程：排空物理线程攒下的行。未录制时只做一次空指针判断。 */
    private void flushTelemetry() {
        DriveTelemetry recorder = telemetry;
        if (recorder != null) {
            recorder.flush();
        }
    }

    /**
     * 物理线程：在求解前把本步的控制量与反馈量合成一行，并提交到整车表队列。
     *
     * <p>采样点在 {@code distributeControlSignals()} 之后，因此 {@code throttle}、挡位与履带指令
     * 都是本步实际下发的那一份；{@code rpm} 是引擎上一物理步算出的转速，滞后一步。
     * {@code accel} 由相邻两步的车速差按名义步长 {@code 1/tps} 折算，与 {@code wall_ms} 一起
     * 可以区分"仿真里的加速度"和"真实时间的加速度"（物理掉步时两者不同）。</p>
     */
    private void sampleTelemetry() {
        DriveTelemetry recorder = telemetry;
        if (recorder == null) {
            return;
        }
        float tps = getPhysicsLevel().getTps();
        float dt = tps > 0f ? 1f / tps : 0.05f;
        float accel = Float.isNaN(telemetryPreviousSpeed) ? 0f : (speed - telemetryPreviousSpeed) / dt;
        telemetryPreviousSpeed = speed;

        StringBuilder row = new StringBuilder(192);
        row.append(String.format(Locale.ROOT, "%.3f,%d,%.4f,%.3f,%.3f,%.3f,%.3f,%.3f,%.3f,%.1f,%d,%d,%d,%.0f",
                physicsTickCount * dt, recorder.elapsedMillis(), speed, speed * 3.6f, accel,
                actualThrottle, actualBrake, actualHandBrake, actualSteering,
                averagePowerRpm(), firstGear(), firstClutched(), isActive() ? 1 : 0, totalMass()));
        appendMotionSample(row);
        appendTelemetrySample(row, recorder, dt);
        recorder.offer(row.toString());
    }

    /**
     * 物理线程：追加姿态与合力取样列。
     *
     * <p>读的是刚体上的实时量，不是 {@code SynchedEntityData} 里 20 Hz 的快照：{@code speed_mps}
     * 来自同步值，每 5 个物理步才更新一次，用它分辨不出周期一秒量级的抖动；{@code b_vx/b_vy/b_vz}
     * 是同一步的实时值。</p>
     *
     * <p>气动与张力取的是装配体上一步的合计（见 {@code VehicleCore#prePhysicsTick()}），
     * 比其它列晚一个物理步；{@code aero_fwd} 按本零件机身前向投影，正值表示气动力推着车往前。</p>
     */
    private void appendMotionSample(StringBuilder row) {
        PhysicsRigidBody body = getOwner().getSubPart().body;
        body.getPhysicsRotation(telemetryRotation);
        body.getLinearVelocity(telemetryVelocity);
        MyQuaternion.rotateInverse(telemetryRotation, telemetryVelocity, telemetryVelocity);
        body.getAngularVelocityLocal(telemetryAngular);

        telemetryAxis.set(0f, 0f, -1f);
        MyQuaternion.rotate(telemetryRotation, telemetryAxis, telemetryForward);
        telemetryAxis.set(0f, 1f, 0f);
        MyQuaternion.rotate(telemetryRotation, telemetryAxis, telemetryUp);
        telemetryAxis.set(1f, 0f, 0f);
        MyQuaternion.rotate(telemetryRotation, telemetryAxis, telemetryRight);

        float pitch = (float) Math.toDegrees(Math.asin(Math.clamp(telemetryForward.y, -1f, 1f)));
        float roll = (float) -Math.toDegrees(Math.asin(Math.clamp(telemetryRight.y, -1f, 1f)));
        float pitchRate = (float) Math.toDegrees(telemetryAngular.x);
        float rollRate = (float) Math.toDegrees(telemetryAngular.z);

        float aeroForward = 0f;
        float aeroUp = 0f;
        float trackTension = 0f;
        IPartAssembly assembly = getOwner().getSubPart().getPart().assembly;
        if (assembly instanceof VehicleCore vehicle) {
            Vector3f aero = vehicle.getAeroForceLastStep();
            aeroForward = aero.dot(telemetryForward);
            aeroUp = aero.dot(telemetryUp);
            trackTension = vehicle.getTrackTensionLastStep();
        }

        row.append(String.format(Locale.ROOT, ",%.3f,%.3f,%.3f,%.2f,%.2f,%.1f,%.1f,%.1f,%.1f,%.1f",
                telemetryVelocity.x, telemetryVelocity.y, telemetryVelocity.z,
                pitch, roll, pitchRate, rollRate, aeroForward, aeroUp, trackTension));
    }

    /**
     * 主线程：生成整车表列名。子类列必须与 {@link #appendTelemetrySample(StringBuilder, DriveTelemetry, float)}
     * 追加的数值一一对应，且录制期间列数保持不变（起录后再改组拓扑可能让后续行错位）。
     *
     * @return 整车 CSV 的完整表头，不含换行
     */
    protected String telemetryHeader() {
        return "t_s,wall_ms,speed_mps,speed_kmh,accel_mps2,throttle,brake,handbrake,steering,"
                + "rpm,gear,clutched,active,mass_kg"
                + ",b_vx,b_vy,b_vz,pitch,roll,pitch_rate,roll_rate,aero_fwd,aero_up,tension_n"
                + telemetryExtraColumns();
    }

    /** 子类追加的列名，含前导逗号；默认无额外列。 */
    protected String telemetryExtraColumns() {
        return "";
    }

    /** 子类追加的数值，含前导逗号；默认无额外数值。 */
    protected void appendTelemetrySample(StringBuilder row) {
    }

    /**
     * 主线程：在开启录制时声明是否需要单独的逐轮伴随表。
     *
     * @return 逐轮 CSV 的完整表头，不含换行；返回 {@code null} 时只创建整车表
     */
    protected @Nullable String telemetryWheelHeader() {
        return null;
    }

    /**
     * 物理线程：在求解前追加车型专有的整车数据，列顺序必须与表头一致。
     * 默认委托给只需整车行的实现；需要跨求解阶段配对时，子类可用本次采样的句柄标记会话。
     *
     * @param row 正在构造的整车 CSV 行，追加列含前导逗号
     * @param recorder 本行将写入的录制句柄，调用方在采样开始时读取
     * @param dt 名义物理步长（s），须大于 0
     */
    protected void appendTelemetrySample(StringBuilder row, DriveTelemetry recorder, float dt) {
        appendTelemetrySample(row);
    }

    /**
     * 物理线程：读取主线程发布的录制句柄。不同采样相位的两次读取可能得到不同会话。
     *
     * @return 调用时已发布的录制句柄；未录制时返回 {@code null}
     */
    protected @Nullable DriveTelemetry currentTelemetry() {
        return telemetry;
    }

    /** 引擎与电动机的平均转速（rpm）；都没有时为 0。物理线程调用。 */
    private float averagePowerRpm() {
        float rpm = 0f;
        int count = 0;
        for (EngineSubsystem engine : engines.keySet()) {
            rpm += (float) (engine.getRotSpeed() * 30.0 / Math.PI);
            count++;
        }
        for (MotorSubsystem motor : motors.keySet()) {
            rpm += (float) (motor.getRotSpeed() * 30.0 / Math.PI);
            count++;
        }
        return count > 0 ? rpm / count : 0f;
    }

    /** 首个变速箱的挡位索引；没有变速箱时为 -1。多变速箱的车按遍历顺序取第一个。 */
    private int firstGear() {
        for (GearboxSubsystem gearbox : gearboxes.keySet()) {
            return gearbox.getCurrentGear();
        }
        return -1;
    }

    /** 首个变速箱的离合状态，1 = 接合；没有变速箱时为 -1。 */
    private int firstClutched() {
        for (GearboxSubsystem gearbox : gearboxes.keySet()) {
            return gearbox.isClutched() ? 1 : 0;
        }
        return -1;
    }

    /** 装配体总质量（kg），供把轮端扭矩折算成加速度；没有装配体时为 0。物理线程调用。 */
    private float totalMass() {
        IPartAssembly assembly = getOwner().getSubPart().getPart().assembly;
        return assembly != null ? assembly.getTotalMass() : 0f;
    }

    @Override
    public void onVehicleStructurePreChanged() {
        super.onVehicleStructurePreChanged();
        controller = null;
        currentOwner = null;
        pendingHandBrakeToggles.set(0);
        pendingShifts.clear();
        engineTogglePending.set(false);
    }

    @Override
    public void onVehicleStructureChanged() {
        super.onVehicleStructureChanged();
        handShake();
    }

    // ===== 发现与绑定 =====

    /**
     * 从 {@code control_outputs} 声明的频道解析执行器：按到达频道绑定发动机、电机与变速箱，
     * 其余同类终端交给 {@link #onActuatorDiscovered}。绑定表以不可变快照整体发布给物理线程。
     * <p><b>调用线程：</b>主线程。
     */
    protected void handShake() {
        clearActuatorBindings();
        Map<EngineSubsystem, String> foundEngines = new LinkedHashMap<>();
        Map<MotorSubsystem, String> foundMotors = new LinkedHashMap<>();
        Map<GearboxSubsystem, String> foundGearboxes = new LinkedHashMap<>();
        for (String signalChannel : getControlOutputTargets().keySet()) {
            for (Map.Entry<String, List<ISignalReceiver>> arrival : resolveTargets(signalChannel).entrySet()) {
                for (ISignalReceiver terminal : arrival.getValue()) {
                    if (!(terminal instanceof AbstractSubsystem actuator) || !belongsToSameAssembly(actuator)) continue;
                    if (actuator instanceof EngineSubsystem engine) {
                        foundEngines.putIfAbsent(engine, arrival.getKey());
                    } else if (actuator instanceof MotorSubsystem motor) {
                        foundMotors.putIfAbsent(motor, arrival.getKey());
                    } else if (actuator instanceof GearboxSubsystem gearbox) {
                        foundGearboxes.putIfAbsent(gearbox, arrival.getKey());
                    } else if (terminal instanceof ISignalSender sender) {
                        onActuatorDiscovered(sender, arrival.getKey());
                    }
                }
            }
        }
        this.engines = Collections.unmodifiableMap(foundEngines);
        this.motors = Collections.unmodifiableMap(foundMotors);
        this.gearboxes = Collections.unmodifiableMap(foundGearboxes);
        for (GearboxSubsystem gearbox : gearboxes.keySet()) {
            overrideCountDown.put(gearbox, 0f);
        }
        recalculateEngineAverages();
        recalculateMotorAverages();
        warnOnMotorWithReverseGear();
        onHandShakeComplete();
    }

    /**
     * 主线程：握手后检查“可反转的动力源与倒挡位同时存在”的配置，并按车控的符号口径打一条 WARN。
     * <p>
     * 车控按动力源的方向能力下发符号（见 {@link #calculateAvgSpeedAndControl()}）：发动机收幅值、
     * 电动机收带符号的油门。同一条动力链上方向只能由一级承担，而车控看不到动力链的接法，只能按
     * “本车既有电动机、又有带负比率的变速箱”判这个组合——真按它装出来时，变速箱会把电机的那次
     * 反转再翻一次，按倒车键车往前开，且没有别的地方会报错。电传动车型的变速箱只应配前进挡比率。
     */
    private void warnOnMotorWithReverseGear() {
        if (motors.isEmpty()) return;
        for (GearboxSubsystem gearbox : gearboxes.keySet()) {
            if (!hasReverseRatio(gearbox.gearRatios)) continue;
            MachineMax.LOGGER.warn(
                    "车控 {} 上既有电动机又有带倒挡位的变速箱 {}：倒车会由电动机的反转与变速箱的负比率各反向一次，"
                            + "按倒车键车会往前开。电传动车型的变速箱只应给前进挡比率，倒车交给电动机",
                    getName(), gearbox.getName());
            return;
        }
    }

    /**
     * 比率表里是否存在负比率，也就是是否存在倒挡位。
     * <p>
     * 不能拿 {@link GearboxSubsystem#minNegativeGear} 判断：它在没有负比率时停在初值 0，指向的是
     * 首个前进挡，两种情形无法区分。
     *
     * @param ratios 变速箱的总传动比（型号的 {@code ratios} 乘过主减速比），按挡位排列
     * @return 有任一负比率时返回 true
     */
    private static boolean hasReverseRatio(double[] ratios) {
        for (double ratio : ratios) {
            if (ratio < 0) return true;
        }
        return false;
    }

    /**
     * 发现前清空旧绑定。子类覆盖时必须调用 {@code super}。
     */
    protected void clearActuatorBindings() {
        this.engines = Map.of();
        this.motors = Map.of();
        this.gearboxes = Map.of();
        overrideCountDown.clear();
    }

    private boolean belongsToSameAssembly(AbstractSubsystem subsystem) {
        return subsystem.getOwner().getSubPart().getPart().assembly
                == this.getOwner().getSubPart().getPart().assembly;
    }

    private void recalculateEngineAverages() {
        avgEngineMinSpeed = 0;
        avgEngineMaxTorqueSpeed = 0;
        avgEngineMaxSpeed = 0;
        for (Map.Entry<EngineSubsystem, String> entry : engines.entrySet()) {
            avgEngineMinSpeed += entry.getKey().attr.staticAttribute.idleRpm;
            avgEngineMaxTorqueSpeed += entry.getKey().attr.staticAttribute.maxTorqueRpm;
            avgEngineMaxSpeed += entry.getKey().attr.staticAttribute.redLineRpm;
        }
        engineCount = engines.size();
        if (engineCount > 0) {
            avgEngineMinSpeed = (float) (avgEngineMinSpeed * Math.PI / engineCount / 30f);
            avgEngineMaxTorqueSpeed = (float) (avgEngineMaxTorqueSpeed * Math.PI / engineCount / 30f);
            avgEngineMaxSpeed = (float) (avgEngineMaxSpeed * Math.PI / engineCount / 30f);
        } else {
            avgEngineMinSpeed = 0f;
            avgEngineMaxTorqueSpeed = 0f;
            avgEngineMaxSpeed = 0f;
        }
    }

    private void recalculateMotorAverages() {
        avgEngineMinSpeed = 0;
        avgEngineMaxTorqueSpeed = 0;
        avgEngineMaxSpeed = 0;
        for (Map.Entry<MotorSubsystem, String> entry : motors.entrySet()) {
            float maxTorqueMinRpm = (float) (entry.getKey().attr.staticAttribute.maxPower
                    / entry.getKey().attr.staticAttribute.maxTorque * 30f / Math.PI);
            avgEngineMaxTorqueSpeed += 0.9f * maxTorqueMinRpm + 0.1f * entry.getKey().attr.staticAttribute.redLineRpm;
            avgEngineMaxSpeed += entry.getKey().attr.staticAttribute.redLineRpm;
        }
        motorCount = motors.size();
        if (motorCount > 0) {
            avgEngineMaxTorqueSpeed = (float) (avgEngineMaxTorqueSpeed * Math.PI / motorCount / 30f);
            avgEngineMaxSpeed = (float) (avgEngineMaxSpeed * Math.PI / motorCount / 30f);
        } else {
            avgEngineMaxTorqueSpeed = 0f;
            avgEngineMaxSpeed = 0f;
        }
    }

    // ===== 输入 =====

    /** 读取最近一次采纳的操作者；车控失活或实体失效后不再返回它。 */
    @Nullable
    public LivingEntity getController() {
        LivingEntity current = controller;
        return current != null && current.isAlive() && isActive() && !getSubPart().isRemoved ? current : null;
    }

    /**
     * 按三键排序（越级量降序 → 频道档位降序 → 发送者稳定身份升序）采纳 {@link SignalPins#MOVE}，
     * 刷新唯一驾驶归属者与操作者实体；输入归零不代表交出控制权。
     */
    protected void updateMoveInputs() {
        MoveSelection best = selectMoveInput();
        byte[] moveInput = best != null ? best.signal().getMoveInput() : null;
        byte[] moveInputConflict = best != null ? best.signal().getMoveInputConflict() : null;
        ISignalSender moveSender = best != null ? best.sender() : null;
        this.moveInput = moveInput;
        this.moveInputConflict = moveInputConflict;
        this.currentOwner = best != null ? new DriveOwner(best.sender(), best.priority()) : null;

        LivingEntity operator = null;
        if (moveSender != null && isActive()) {
            IPartAssembly assembly = getSubPart().part.assembly;
            boolean validSameAssembly = !(moveSender instanceof AbstractSubsystem sub)
                    || (sub.getSubPart() != null && !sub.getSubPart().isRemoved
                    && sub.getSubPart().part.assembly == assembly && sub.isActive());
            if (validSameAssembly) {
                operator = moveSender.getSignalOperator();
                if (operator == null && !(moveSender instanceof AbstractControllableSubsystem)
                        && assembly instanceof VehicleCore vehicle) {
                    operator = vehicle.getActorEntity();
                }
            }
        }
        if (operator != null && !operator.isAlive()) operator = null;
        if (controller != operator) controller = operator;
    }

    /** 扫描全部控制输入频道的 MOVE 引脚，按三键排序选出唯一胜出发送者。 */
    @Nullable
    private MoveSelection selectMoveInput() {
        List<String> keys = getControlInputKeys();
        MoveSelection best = null;
        int bestTier = Integer.MIN_VALUE;
        for (int i = 0; i < keys.size(); i++) {
            SignalChannel signalChannel = getSignalInputChannels().get(SignalPins.MOVE.slotKey(keys.get(i)));
            if (signalChannel == null || signalChannel.isEmpty()) continue;
            int tier = keys.size() - i;
            for (Map.Entry<ISignalSender, Object> entry : signalChannel.entrySet()) {
                ISignalSender sender = entry.getKey();
                if (!isSenderUsable(sender) || !(entry.getValue() instanceof MoveInputSignal moveSignal)) continue;
                int prio = signalChannel.priorityOf(sender);
                if (best == null
                        || prio > best.priority()
                        || prio == best.priority() && tier > bestTier
                        || prio == best.priority() && tier == bestTier
                                && ISignalSender.compareSenders(sender, best.sender()) < 0) {
                    best = new MoveSelection(sender, prio, moveSignal);
                    bestTier = tier;
                }
            }
        }
        return best;
    }

    /** 实时求当前有效驾驶归属者（先读实时 MOVE 槽，避免同 tick 尚未 onTick 时的 1 tick 延迟）。 */
    @Nullable
    private DriveOwner resolveLiveOwner() {
        MoveSelection live = selectMoveInput();
        return live != null ? new DriveOwner(live.sender(), live.priority()) : null;
    }

    private boolean isAuthorizedForAuxiliary(ISignalSender sender, int priority) {
        if (!isSenderUsable(sender)) return false;
        DriveOwner owner = resolveLiveOwner();
        return owner == null || sender == owner.sender() || priority > owner.priority();
    }

    private static boolean isSenderUsable(ISignalSender sender) {
        return !(sender instanceof AbstractSubsystem source
                && (!source.isActive() || source.isDestroyed() || source.getSubPart().isRemoved));
    }

    /**
     * 事件车道：接收驻车手刹切换、手动换挡与引擎启停事件。
     * 经当前 {@code MOVE} 归属门控校验后入队，避免同槽覆写持续型输入或低档位乘员越权干预。
     */
    @Override
    public void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                              @Nullable Object payload, int priority) {
        if (!isActive() || !getControlInputKeys().contains(channelName)) return;
        if (!isAuthorizedForAuxiliary(sender, priority)) return;
        if (pin == SignalPins.TOGGLE_HAND_BRAKE) {
            pendingHandBrakeToggles.incrementAndGet();
        } else if (pin == SignalPins.SHIFT_UP) {
            pendingShifts.add(Boolean.TRUE);
        } else if (pin == SignalPins.SHIFT_DOWN) {
            pendingShifts.add(Boolean.FALSE);
        } else if (pin == SignalPins.TOGGLE_ENGINE) {
            engineTogglePending.set(true);
        }
    }

    /**
     * 物理线程：消费已入队的换挡与驻车手刹切换事件，并按归属门控分别读取 {@link SignalPins#CLUTCH}
     * 与 {@link SignalPins#HAND_BRAKE} 两个独立值引脚（互不覆写）。
     */
    protected void updateRegularInputs() {
        DriveOwner owner = resolveLiveOwner();

        // 1. 消费换挡事件
        Boolean shiftUp;
        while ((shiftUp = pendingShifts.poll()) != null) {
            for (ISignalReceiver gearbox : gearboxes.keySet()) {
                overrideCountDown.put(gearbox, 3f);
            }
            for (GearboxSubsystem gearbox : gearboxes.keySet()) {
                if (shiftUp) gearbox.upShift();
                else gearbox.downShift();
            }
        }

        // 2. 消费驻车手刹切换事件
        int handBrakeToggles = pendingHandBrakeToggles.getAndSet(0);
        if ((handBrakeToggles & 1) != 0) {
            latchedHandBrake = !latchedHandBrake;
            overrideCountDown.put(this, 1f);
        }

        // 3. 读取离合按住引脚（Boolean.TRUE = 踩下分离，Boolean.FALSE / 空 = 松开接合）
        Boolean clutchValue = readAuthorizedBooleanPin(SignalPins.CLUTCH, owner);
        if (Boolean.TRUE.equals(clutchValue)) {
            clutchPedalHeld = true;
            for (ISignalReceiver gearbox : gearboxes.keySet()) {
                overrideCountDown.put(gearbox, Math.max(overrideCountDown.getOrDefault(gearbox, 0f), 1f));
            }
            for (GearboxSubsystem gearbox : gearboxes.keySet()) {
                gearbox.setClutched(false);
            }
        } else if (clutchPedalHeld) {
            clutchPedalHeld = false;
            for (GearboxSubsystem gearbox : gearboxes.keySet()) {
                gearbox.setClutched(true);
            }
        }

        // 4. 读取手刹按住引脚，并与驻车手刹取或合成有效手刹
        Boolean heldValue = readAuthorizedBooleanPin(SignalPins.HAND_BRAKE, owner);
        heldHandBrake = Boolean.TRUE.equals(heldValue);
        handBrake = heldHandBrake || latchedHandBrake;
    }

    @Nullable
    private Boolean readAuthorizedBooleanPin(SignalPin<Boolean> pin, @Nullable DriveOwner owner) {
        List<String> keys = getControlInputKeys();
        Boolean bestValue = null;
        int bestPriority = Integer.MIN_VALUE;
        int bestTier = Integer.MIN_VALUE;
        ISignalSender bestSender = null;
        for (int i = 0; i < keys.size(); i++) {
            SignalChannel channel = getSignalInputChannels().get(pin.slotKey(keys.get(i)));
            if (channel == null || channel.isEmpty()) continue;
            int tier = keys.size() - i;
            for (Map.Entry<ISignalSender, Object> entry : channel.entrySet()) {
                ISignalSender sender = entry.getKey();
                if (!isSenderUsable(sender) || !(entry.getValue() instanceof Boolean value)) continue;
                int prio = channel.priorityOf(sender);
                if (owner != null && sender != owner.sender() && prio <= owner.priority()) continue;
                if (bestSender == null
                        || prio > bestPriority
                        || prio == bestPriority && tier > bestTier
                        || prio == bestPriority && tier == bestTier
                                && ISignalSender.compareSenders(sender, bestSender) < 0) {
                    bestValue = value;
                    bestPriority = prio;
                    bestTier = tier;
                    bestSender = sender;
                }
            }
        }
        return bestValue;
    }

    /** 主线程：按组切换当前可工作的发动机。 */
    private void toggleEngines() {
        if (!isActive()) return;

        List<EngineSubsystem> switchableEngines = engines.keySet().stream()
                .filter(engine -> !engine.isDestroyed())
                .filter(engine -> !engine.getSubPart().isDestroyed())
                .filter(engine -> engine.getSubPart().part.permitsSubsystemWork())
                .toList();
        if (switchableEngines.isEmpty()) return;

        boolean activate = switchableEngines.stream().noneMatch(EngineSubsystem::isActive);
        switchableEngines.forEach(engine -> engine.setActive(activate));
    }

    // ===== 控制量分配 =====

    protected void distributeControlSignals() {
        requestedDirection = 0;
        autoShiftAllowed = false;
        if (this.moveInput != null && moveInputConflict != null) {
            byte[] moveInput = this.moveInput;
            byte[] moveInputConflict = this.moveInputConflict;
            // 驾驶者身份本拍只算一次：字节形状、方向推断、反向裁剪与换挡权都由它派生。
            boolean autonomous = !ControlPreference.hasHumanDriver(this);

            if (ControlPreference.shouldRawThrottleBrake(this)) {
                float targetThrottle = moveInput[2] / 100f;
                // 制动格是踏板幅度，符号与行进方向无关；写负值也按踩下去处理。
                float targetBrake = Math.abs(moveInputConflict[2] / 100f);
                byte direction = inferDirectionForAutoShift(targetThrottle, autonomous);
                // 反向裁剪只对无人驾驶：油门在那里是方向请求，推断没批准方向就不给动力。
                // 有人驾驶的油门是踏板幅度、方向由挡位持有，手动倒挡 + 正油门必须留得住。
                if (autonomous && targetThrottle * direction < 0) {
                    targetThrottle = 0f;
                }

                actualThrottle = actualThrottle * 0.2f + targetThrottle * 0.8f;
                float brakeSmoothing = Math.clamp(getBrakeSmoothing(), 0f, 1f);
                actualBrake = actualBrake * (1f - brakeSmoothing) + targetBrake * brakeSmoothing;

                float avgEngineSpeed = calculateAvgSpeedAndControl();
                autoShiftAll(avgEngineSpeed, direction, targetThrottle);
                applyAutoHandBrake(targetThrottle, targetBrake);
                distributeDriveControl();
            } else {
                float throttleInput = resolveDriveIntent(moveInput[2] / 100f);
                float brakeInput = resolveBrakeIntent(moveInputConflict[2] / 100f);

                float targetThrottle;
                float targetBrake;
                byte direction;

                if (Math.abs(speed) < 0.5f) {
                    targetThrottle = throttleInput;
                    targetBrake = 0;
                    direction = throttleInput > 0.01f ? (byte) 1 : (throttleInput < -0.01f ? (byte) -1 : 0);
                } else {
                    boolean forward = speed > 0;
                    targetThrottle = throttleInput;
                    targetBrake = forward ? Math.max(-brakeInput, 0f) : Math.max(brakeInput, 0f);
                    direction = targetThrottle > 0.01f
                            ? (byte) (forward ? 1 : -1)
                            : (byte) (speed >= 0 ? 1 : -1);
                    // 意图模式下纵向输入是方向意图而不是踏板幅度：推断出的行进方向与它相反时，
                    // 给动力会把车推向玩家没要的那一侧。分离踏板那一路不做这一步，见上面的裁剪。
                    if (targetThrottle * direction < 0) {
                        targetThrottle = 0;
                    }
                }

                actualThrottle = actualThrottle * 0.2f + targetThrottle * 0.8f;
                float brakeSmoothing = Math.clamp(getBrakeSmoothing(), 0f, 1f);
                actualBrake = actualBrake * (1f - brakeSmoothing) + targetBrake * brakeSmoothing;
                float avgEngineSpeed = calculateAvgSpeedAndControl();
                autoShiftAll(avgEngineSpeed, direction, targetThrottle);
                applyAutoHandBrake(targetThrottle, targetBrake);
                distributeDriveControl();
            }
        } else {
            // 动力源两路都要撤。只有发动机那一路时，纯电车型（没有发动机、只有电机）的最后一份油门
            // 会一直留在电机槽里：输入来源已经消失，车却按那一份功率继续爬，读数看起来像“指令没重设”。
            for (Map.Entry<EngineSubsystem, String> entry : engines.entrySet()) {
                sendSignalToTarget(entry.getValue(), SignalPins.THROTTLE, entry.getKey(), EmptySignal.INSTANCE);
            }
            for (Map.Entry<MotorSubsystem, String> entry : motors.entrySet()) {
                sendSignalToTarget(entry.getValue(), SignalPins.THROTTLE, entry.getKey(), EmptySignal.INSTANCE);
            }
            actualBrake = actualBrake * 0.8f;
            // 制动按踏板处理：抬脚就回位。转向不这样——方向盘没有回位弹簧，松手之后轮子停在原处，
            // 所以 actualSteering 在这一支里保持不动，每步重发的目标角就是最后一次指令；
            // 轮胎驱动的伺服在收不到信号时也是闩存 `ServoTarget`，两边是同一个语义。
            // 来源消失不等于停稳：交还输入的那一刻车可能还在跑。车速没到停车线时不许拉手刹，
            // 否则后轮当场抱死、车身被拖着横滑；滑动中轮速为零，手刹也就松不掉了。
            if (ControlPreference.shouldAutoHandBrake(this) && !latchedHandBrake
                    && Math.abs(speed) < HAND_BRAKE_ENGAGE_SPEED) {
                latchedHandBrake = true;
                handBrake = true;
                actualHandBrake = 1f;
                overrideCountDown.put(this, HAND_BRAKE_ENGAGE_COOLDOWN);
            }
            distributeDriveControl();
        }
    }

    /**
     * 物理线程：按本拍的踏板量与车速推进自动驻车手刹（作用于 {@link #latchedHandBrake}，不覆盖按住手刹）。
     */
    private void applyAutoHandBrake(float throttle, float brake) {
        if (!ControlPreference.shouldAutoHandBrake(this)) return;
        if (heldHandBrake) return;
        if (overrideCountDown.getOrDefault(this, 0f) > 0f) return;
        if (Math.abs(throttle) > HAND_BRAKE_RELEASE_THROTTLE) {
            if (latchedHandBrake) {
                latchedHandBrake = false;
                overrideCountDown.put(this, HAND_BRAKE_RELEASE_COOLDOWN);
            }
        } else if (Math.abs(throttle) < HAND_BRAKE_ENGAGE_THROTTLE
                && Math.abs(brake) < HAND_BRAKE_ENGAGE_BRAKE
                && Math.abs(speed) < HAND_BRAKE_ENGAGE_SPEED
                && !latchedHandBrake) {
            latchedHandBrake = true;
            overrideCountDown.put(this, HAND_BRAKE_ENGAGE_COOLDOWN);
        }
        handBrake = heldHandBrake || latchedHandBrake;
        actualHandBrake = handBrake ? 1f : 0f;
    }

    /**
     * 按同一方向与同一转速基准给全部变速箱选挡，并在低速踩下油门时补接离合。
     * <p>
     * 离合短路解决的是起步：{@link GearboxSubsystem#switchGear} 把离合置回分离并开始换挡窗口，
     * 窗口结束后停在原地只踩油门不会让车动起来。停车与爬行（车速 1 格/秒以内）有油门就当作要起步。
     * 被手动换挡压住的变速箱（{@code overrideCountDown} 未到期）整条跳过，玩家选定的挡位与离合保持原样。
     *
     * @param avgEngineSpeed 引擎与电机的平均转速（rpm），供选挡推算输出轴转速
     * @param direction      自动换挡方向，见 {@link ShiftDirection}
     * @param targetThrottle 本拍油门，范围 [-1, 1]；取绝对值判断有没有踩下去
     */
    private void autoShiftAll(float avgEngineSpeed, byte direction, float targetThrottle) {
        requestedDirection = Math.abs(targetThrottle) > 0.01f ? direction : 0;
        boolean wantsLaunch = Math.abs(speed) <= 1f && Math.abs(targetThrottle) > 0.01f;
        for (GearboxSubsystem gearbox : gearboxes.keySet()) {
            if (overrideCountDown.getOrDefault(gearbox, 0f) > 0) continue;
            gearbox.switchGear(autoGearShift(gearbox, avgEngineSpeed, direction));
            if (wantsLaunch) {
                gearbox.setClutched(true);
            }
        }
    }

    /**
     * 计算引擎/电动机平均转速，并向每个引擎/电动机单独发送油门控制信号。
     * <p>
     * 两种动力源的方向能力不同，下发的符号也不同。发动机只能正转——负油门在
     * {@code EngineSubsystem#onPrePhysicsTick()} 里被夹成怠速、转速下限是 0——方向必须由变速箱的
     * 负比率给出，所以收幅值；电动机可以反转，方向由它自己持有，所以收带符号的油门。纯电车型常常
     * 没有倒挡位、甚至没有变速箱，符号是那条动力链上唯一能表达倒车的东西。
     * <p>
     * 同一条动力链上方向只能由一级承担：变速箱带可用倒挡位时倒车已由负比率给出，电机再反转就会
     * 叠成两次反向。这个组合由 {@link #warnOnMotorWithReverseGear()} 在握手期提示。
     */
    protected float calculateAvgSpeedAndControl() {
        float avgEngineSpeed = 0f;
        int activeEngineCount = 0;
        int activeMotorCount = 0;
        for (Map.Entry<EngineSubsystem, String> entry : engines.entrySet()) {
            // 发动机不能反转，方向交给变速箱的负比率；这里送负值只会被夹成怠速。
            sendSignalToTarget(entry.getValue(), SignalPins.THROTTLE, entry.getKey(), Math.abs(actualThrottle));
            if (entry.getKey().isActive()) {
                avgEngineSpeed += (float) entry.getKey().getRotSpeed();
                activeEngineCount++;
            }
        }
        for (Map.Entry<MotorSubsystem, String> entry : motors.entrySet()) {
            // 电动机反转即是倒车，符号必须原样送到；没有倒挡位的电车只有这一条路。
            sendSignalToTarget(entry.getValue(), SignalPins.THROTTLE, entry.getKey(), actualThrottle);
            if (entry.getKey().isActive()) {
                avgEngineSpeed += entry.getKey().getRotSpeed();
                activeMotorCount++;
            }
        }
        if (activeEngineCount > 1) {
            avgEngineSpeed /= activeEngineCount;
        } else if (activeMotorCount > 1) {
            avgEngineSpeed /= activeMotorCount;
        }
        return avgEngineSpeed;
    }

    /**
     * 推断本拍自动换挡的方向，两张表见 {@link ShiftDirection}。
     *
     * @param targetThrottle 本拍油门，范围 [-1, 1]；无人驾驶停下时它的符号就是方向请求
     * @param autonomous     本拍是否无人驾驶
     * @return {@link ShiftDirection#FORWARD}、{@link ShiftDirection#REVERSE} 或 {@link ShiftDirection#HOLD}
     */
    private byte inferDirectionForAutoShift(float targetThrottle, boolean autonomous) {
        return ShiftDirection.infer(speed, targetThrottle, autonomous, isReverseGearEngaged());
    }

    /** 任一变速箱的当前挡位是否挂在倒挡一侧（比率为负）。多箱的车由同一份方向驱动，正常同侧。 */
    private boolean isReverseGearEngaged() {
        for (GearboxSubsystem gearbox : gearboxes.keySet()) {
            // 比率表由内容包给出，空表的型号没有挡位可挂，也就不存在倒挡一侧。
            if (gearbox.gearRatios.length == 0) continue;
            if (gearbox.gearRatios[gearbox.getCurrentGear()] < 0) return true;
        }
        return false;
    }

    /**
     * 基于最大输出轴扭矩的自动换挡。
     */
    protected int autoGearShift(GearboxSubsystem gearbox, float engineSpeed, byte direction) {
        int currentGear = gearbox.getCurrentGear();
        if (!sampleAutoShiftPermission()) {
            return currentGear;
        }

        boolean hasActiveEngine = engines.keySet().stream().anyMatch(EngineSubsystem::isActive);
        boolean hasActiveMotor = motors.keySet().stream().anyMatch(MotorSubsystem::isActive);
        if (!hasActiveEngine && !hasActiveMotor) return currentGear;

        byte actualDirection = direction;
        if (actualDirection == 0 && Math.abs(speed) > 0.5f) {
            actualDirection = (byte) (speed >= 0 ? 1 : -1);
        }

        if (Math.abs(speed) < 0.5f) {
            if (actualDirection == 0) return currentGear;
            return actualDirection > 0 ? gearbox.minPositiveGear : gearbox.minNegativeGear;
        }

        double currentRatio = gearbox.gearRatios[currentGear];
        if (currentRatio == 0) {
            // 空挡：输入轴与输出轴没有机械联系，由发动机转速推不出输出轴转速，按方向回到最低挡。
            return actualDirection > 0 ? gearbox.minPositiveGear : gearbox.minNegativeGear;
        }

        double outputShaftSpeed = engineSpeed / currentRatio;

        int bestGear = currentGear;
        double bestOutputTorque = -1;

        for (int i = 0; i < gearbox.gearRatios.length; i++) {
            double ratio = gearbox.gearRatios[i];

            boolean isPureElectric = !hasActiveEngine && hasActiveMotor;
            if (!isPureElectric && ratio * actualDirection <= 0) continue;

            double predictedSpeed = outputShaftSpeed * ratio;
            if (Math.abs(predictedSpeed) < 0.1) continue;

            double totalTorque = 0;
            for (EngineSubsystem engine : engines.keySet()) {
                if (!engine.isActive()) continue;
                totalTorque += engine.getTorqueAtSpeed(predictedSpeed)
                        - Math.abs(engine.getDampingTorque(predictedSpeed));
            }
            for (MotorSubsystem motor : motors.keySet()) {
                if (!motor.isActive()) continue;
                totalTorque += motor.getTorqueAtSpeed(predictedSpeed)
                        - Math.abs(motor.getDampingTorque(predictedSpeed));
            }

            double outputTorque = totalTorque * Math.abs(ratio);
            if (outputTorque > bestOutputTorque) {
                bestOutputTorque = outputTorque;
                bestGear = i;
            }
        }

        double currentOutputTorque = 0;
        double curPredictedSpeed = outputShaftSpeed * currentRatio;
        if (Math.abs(curPredictedSpeed) >= 0.1) {
            double curTotalTorque = 0;
            for (EngineSubsystem engine : engines.keySet()) {
                if (!engine.isActive()) continue;
                curTotalTorque += engine.getTorqueAtSpeed(curPredictedSpeed)
                        - Math.abs(engine.getDampingTorque(curPredictedSpeed));
            }
            for (MotorSubsystem motor : motors.keySet()) {
                if (!motor.isActive()) continue;
                curTotalTorque += motor.getTorqueAtSpeed(curPredictedSpeed)
                        - Math.abs(motor.getDampingTorque(curPredictedSpeed));
            }
            currentOutputTorque = curTotalTorque * Math.abs(currentRatio);
        }

        if (bestGear != currentGear && bestOutputTorque < currentOutputTorque * 1.05) {
            bestGear = currentGear;
        }

        if (bestGear > currentGear + 1) bestGear = currentGear + 1;
        if (bestGear < currentGear - 1) bestGear = currentGear - 1;

        if (bestGear != currentGear) {
            overrideCountDown.put(gearbox, Math.max(0.2f, gearbox.attr.staticAttribute.switchTime + 0.5f));
        }
        return bestGear;
    }

    @Override
    public List<String> getAcceptedChannels() {
        return getControlInputKeys();
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return SIGNAL_PINS;
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> result = new HashMap<>();
        mergeTargets(result, getControlOutputTargets());
        mergeTargets(result, getSpeedOutputTargets());
        mergeTargets(result, getThrottleOutputTargets());
        mergeTargets(result, getSteeringOutputTargets());
        mergeTargets(result, getBrakeOutputTargets());
        mergeTargets(result, getHandbrakeOutputTargets());
        return result;
    }

    /** 同一频道跨输出类别时取有序并集，后一类不能覆盖前一类的目标名。 */
    private static void mergeTargets(Map<String, List<String>> into, Map<String, List<String>> from) {
        from.forEach((channel, targets) -> into.merge(channel, targets, (first, second) -> {
            Set<String> union = new LinkedHashSet<>(first.size() + second.size());
            union.addAll(first);
            union.addAll(second);
            return List.copyOf(union);
        }));
    }
}
