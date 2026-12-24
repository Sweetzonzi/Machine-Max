package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.joints.motors.RotationMotor;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import cn.solarmoon.spark_core.sound.IMultiChannelSoundSpreader;
import io.github.sweetzonzi.machine_max.MachineMax;

import io.github.sweetzonzi.machine_max.common.control.ServoControl;
import io.github.sweetzonzi.machine_max.common.mech.FmodSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.RotationSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TurretDriverSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TurretDriverSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import jme3utilities.math.MyMath;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import jme3utilities.math.MyQuaternion;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 炮塔驱动子系统。<br>
 * 控制炮塔的方向机(Yaw，偏航)和/或高低机(Pitch，俯仰)旋转到目标角度，均采用伺服模式。<br>
 * 旋转顺序固定为 YXZ（Yaw 先于 Pitch），保证两轴解耦，控制器可独立求解两个角度。<br>
 * 无控制器目标时，伺服锁定在进入空闲时采样出的固定锁止角上，抵抗重力与外力。<br>
 * 输入输出使用统一的 RotationSignal（x=pitch, y=yaw, z=roll）。<br>
 * <br>
 * <b>内容包布置约定：</b><br>
 * 本子系统应<b>安装在炮塔 SubPart 上</b>（即 AdvancedConnector 所在端），
 * 由此 bodyA = 炮塔刚体，bodyB = 对方刚体。<br>
 * <ul>
 *   <li><b>纯方向机</b>（仅偏航，hasYaw=true, hasPitch=false）：
 *       对方应为车体，bodyB=车体。偏航角在 bodyB 空间中计算。</li>
 *   <li><b>纯高低机</b>（仅俯仰，hasPitch=true, hasYaw=false）：
 *       对方应为炮管，bodyB=炮管。俯仰角在 bodyA（炮塔）空间中计算，
 *       因为炮塔是俯仰的不动参考体，炮管是绕炮塔旋转的从动体。</li>
 *   <li><b>双轴一体</b>（偏航+俯仰，hasYaw=true, hasPitch=true）：
 *       对方应为车体，bodyB=车体。偏航和俯仰均在 bodyB 空间中计算。
 *       适用于航向机枪塔等不区分方向机/高低机两个独立关节的场景。</li>
 * </ul>
 * 遵守本约定可确保 {@link #computeAimAngles(Vec3)} 在各场景下均返回正确的绝对角度。
 * <br>
 * <b>双机运转音：</b><br>
 * 客户端每 tick 按两条轴各自的实际角速度（由关节角差分得到，按该轴的 {@code max_speed} 归一化）驱动声音。
 * 配置了 {@code sounds.fmod} 的轴优先用 FMOD 持续事件，把归一化角速度写进 {@code turn_speed}；
 * 该轴没有可用事件、或实例启动失败时回落到 {@code sounds.turn} 的 OGG 通道，
 * 音量按归一化角速度、音高随角速度升高。停转即淡出；被摧毁、失活或部件移除时收声。
 * <br>
 * TODO: 后续可引入是否耗电的可配置项
 */
public class TurretDriverSubsystem extends BasicSubsystem implements IMultiChannelSoundSpreader {

    /** 双机运转音的通道键，与 {@link #AXIS_CHANNEL} 的下标一一对应。 */
    private static final String HORIZONTAL_CHANNEL = "horizontal";
    private static final String VERTICAL_CHANNEL = "vertical";
    private static final String[] AXIS_CHANNEL = {HORIZONTAL_CHANNEL, VERTICAL_CHANNEL};
    private static final int HORIZONTAL = 0;
    private static final int VERTICAL = 1;
    private static final int RETRIGGER_TICKS = 20;
    private static final int SOUND_FADE_TICKS = 8;
    /** 归一化角速度低于此值按静止处理，伺服微抖不会持续发响。 */
    private static final float TURN_DEADZONE = 0.05f;
    /** 归一化角速度 0 与 1 处的音高倍数。 */
    private static final float PITCH_AT_CRAWL = 0.8f;
    private static final float PITCH_AT_FULL = 1.25f;
    /** 物理线程每个步向当步读数靠拢的比例，用于平滑角速度。 */
    private static final float TURN_SMOOTHING = 0.25f;

    public final TurretDriverSubsystemAttr attr;
    public final AdvancedConnector connector;
    private final boolean hasYaw;
    private final boolean hasPitch;
    private final float yawMaxForce;
    private final float yawMaxSpeed;
    private final float pitchMaxForce;
    private final float pitchMaxSpeed;

    /** 双机 OGG 通道，按轴各一条；两条轴共用同一段兜底运转音。 */
    private final Map<String, SoundChannel> soundChannels = new LinkedHashMap<>();
    /** 内容包给出的 FMOD 事件，按 {@link #HORIZONTAL} / {@link #VERTICAL} 索引，缺省为 null。 */
    private final FmodSoundAttr[] axisFmodSound = new FmodSoundAttr[AXIS_CHANNEL.length];
    /** 双机 FMOD 实例与"本会话已试过"标记，只在客户端主线程读写。 */
    private final UUID[] fmodVoice = new UUID[AXIS_CHANNEL.length];
    private final boolean[] fmodAttempted = new boolean[AXIS_CHANNEL.length];
    /** 本 tick 归一化的角速度，客户端主线程在 {@link #tickClientSound()} 写入，供音量与音高共用。 */
    private float horizontalTurn;
    private float verticalTurn;
    /** 物理线程写、客户端主线程读的平滑角速度，按轴各一份。 */
    private volatile float horizontalTurnSpeed;
    private volatile float verticalTurnSpeed;
    /** 物理线程的差分基准，用于把关节角的一步增量换成角速度。 */
    private float lastYawAngle;
    private float lastPitchAngle;
    private boolean hasAngleSample;

    /**
     * 空闲锁止角 (pitch, yaw, roll)，单位弧度。<br>
     * 失去控制器目标时作为伺服的持续目标，使炮塔在无输入时锁止并抵抗重力与外力。<br>
     * 来源有两种：载具重建时由 {@link #loadData(CompoundTag)} 从存档写入退出游戏时的刹车角（主线程、任何物理刻之前）；
     * 无存档值时在进入空闲的那一刻采样当前关节角（物理线程）。<br>
     * 锁止角一经确定便固定不变：若每物理刻都刷新为当前关节角，伺服误差恒为 0，Bullet 伺服不会输出力矩，炮塔会退化为只受约束阻尼的自由关节。<br>
     * 有控制器接管时清空，下一次失去目标时重新确定。
     */
    @Nullable
    private Vector3f lockedAngle;

    public TurretDriverSubsystem(ISubsystemHost owner, String name, TurretDriverSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        // 从静态属性中读取各轴硬件参数
        var yawAttr = attr.staticAttribute.getYawAxis();
        var pitchAttr = attr.staticAttribute.getPitchAxis();
        this.hasYaw = yawAttr != null;
        this.hasPitch = pitchAttr != null;
        this.yawMaxForce = hasYaw ? yawAttr.maxForce() : 0f;
        this.yawMaxSpeed = hasYaw ? yawAttr.maxSpeed() * (float) Math.PI / 180f : 0f;
        this.pitchMaxForce = hasPitch ? pitchAttr.maxForce() : 0f;
        this.pitchMaxSpeed = hasPitch ? pitchAttr.maxSpeed() * (float) Math.PI / 180f : 0f;
        // 查找受控的高级连接器
        if (owner.getSubPart() != null &&
                owner.getSubPart().connectors.get(this.attr.controlledConnector) instanceof AdvancedConnector advancedConnector) {
            this.connector = advancedConnector;
        } else {
            this.connector = null;
            MachineMax.LOGGER.error("炮塔驱动子系统 {} 无法找到高级连接点 {}", name, this.attr.controlledConnector);
        }
        initSoundChannels();
        initAxisFmodSounds();
    }

    /** 按已配置的轴建立双机通道；两条轴共用静态属性里的兜底运转音。 */
    private void initSoundChannels() {
        soundChannels.clear();
        var turnSound = attr.staticAttribute.getSounds().turn();
        if (hasYaw) soundChannels.put(HORIZONTAL_CHANNEL, new SoundChannel(HORIZONTAL_CHANNEL, turnSound, RETRIGGER_TICKS));
        if (hasPitch) soundChannels.put(VERTICAL_CHANNEL, new SoundChannel(VERTICAL_CHANNEL, turnSound, RETRIGGER_TICKS));
    }

    /** 把内容包的 FMOD 事件按轴摊成可直接播放的引用，未配置的轴留空。 */
    private void initAxisFmodSounds() {
        var fmod = attr.staticAttribute.getSounds().fmod().orElse(null);
        if (fmod == null) return;
        axisFmodSound[HORIZONTAL] = toFmodSound(fmod, fmod.horizontal());
        axisFmodSound[VERTICAL] = toFmodSound(fmod, fmod.vertical());
    }

    @Nullable
    private static FmodSoundAttr toFmodSound(TurretDriverSubsystemStaticAttr.TurretFmodSoundAttr fmod, Optional<String> event) {
        return event.map(path -> new FmodSoundAttr(fmod.bank(), path)).orElse(null);
    }

    public boolean hasYawAxis() { return hasYaw; }
    public boolean hasPitchAxis() { return hasPitch; }

    @Override
    public void onTick() {
        super.onTick();
        if (getLevel().isClientSide()) tickClientSound();
    }

    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        applyServoTarget();
    }

    @Override
    public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
        SignalResult result = super.onSignalUpdated(channelName, pin, sender);
        if (pin == SignalPins.TARGET_ROTATION
                && getAcceptedChannels().contains(channelName)
                && SubsystemController.isPrePhysicsTick(getLevel())) {
            applyServoTarget();
        }
        return result;
    }

    /**
     * 物理线程在求解前按输入优先级应用伺服目标或空闲锁止角。
     * 火控以步首几何角为基准，预测的角速度使用完整的提前步数。
     */
    private void applyServoTarget() {
        if (this.connector == null || !(this.connector.joint instanceof New6Dof joint)) return;
        if (joint.getRotationOrder() != RotationOrder.YXZ) joint.setRotationOrder(RotationOrder.YXZ);

        if (this.isActive() && !isDestroyed()) {
            // 物理关节轴映射：
            //   rotationMotor[0] = XR = 俯仰(Pitch)
            //   rotationMotor[1] = YR = 偏航(Yaw)
            // 旋转顺序 YXZ 保证 Yaw 先于 Pitch 应用，两轴解耦

            RotationSignal target = getTarget();

            if (target != null) {
                // 有控制器接管：解除锁止，跟随其下发的目标角
                lockedAngle = null;
            } else if (lockedAngle == null) {
                // 进入空闲：锁定当前关节角，并在空闲期间保持不变，伺服才能持续输出力矩抵抗外力
                lockedAngle = getRelativeAngle();
            }

            // 伺服目标：有控制器时跟随其目标角，空闲时锁定在固定的锁止角上
            Vector3f servoAngle = target != null ? target.getValue() : lockedAngle;
            float pitchRate = target != null ? target.pitchFeedforward : 0f;
            float yawRate = target != null ? target.yawFeedforward : 0f;
            float dt = 0f;
            float leadSteps = 0f;
            if (pitchRate != 0f || yawRate != 0f) {
                var physics = getPhysicsLevel();
                dt = 1f / physics.getTps();
                leadSteps = ServoControl.leadSteps(physics.getWorld().getSolverInfo().jointErp());
            }

            // 每刻都显式使能马达与伺服：关节重载后为新建对象，马达默认关闭时伺服完全无效
            if (hasYaw) {
                applyAxis(joint.getRotationMotor(1), servoAngle.y, yawRate, dt, leadSteps, yawMaxSpeed, yawMaxForce);
            }

            if (hasPitch) {
                applyAxis(joint.getRotationMotor(0), servoAngle.x, pitchRate, dt, leadSteps, pitchMaxSpeed, pitchMaxForce);
            }
        }
    }

    /**
     * 物理线程将几何角归到有限行程所在圈，再叠加稳像前馈。空闲锁止时直接使用锁止角。
     *
     * @param motor 受控的俯仰或偏航电机
     * @param angle 步首目标角（rad）
     * @param rate 预测的目标角速度（rad/s）
     * @param dt 物理步长（s），无前馈时可为零
     * @param leadSteps 从步首起算的提前步数
     * @param maxSpeed 型号允许的最大角速度（rad/s）
     * @param maxForce 型号允许的最大力矩（N·m）
     */
    private static void applyAxis(RotationMotor motor, float angle, float rate, float dt, float leadSteps,
                                  float maxSpeed, float maxForce) {
        if (rate != 0f && Float.isFinite(rate) && leadSteps > 0f && maxSpeed > 0f) {
            float lower = motor.get(MotorParam.LowerLimit);
            float upper = motor.get(MotorParam.UpperLimit);
            if (lower <= upper) {
                float center = (lower + upper) * 0.5f;
                angle = center + (float) Math.IEEEremainder(angle - center, 2 * Math.PI);
            }
            angle = ServoControl.advance(angle, rate * dt, maxSpeed * dt, leadSteps, lower, upper);
        }
        motor.setMotorEnabled(true);
        motor.setServoEnabled(true);
        motor.set(MotorParam.ServoTarget, angle);
        motor.set(MotorParam.TargetVelocity, maxSpeed);
        motor.set(MotorParam.MaxMotorForce, maxForce);
    }

    @Override
    public void onPostPhysicsTick() {
        super.onPostPhysicsTick();
        if (this.connector != null && this.connector.joint instanceof New6Dof joint) {
            Vector3f relativeAngle = getRelativeAngle();
            updateTurnSpeed(relativeAngle.x, relativeAngle.y);
            // 反馈当前三轴角度（弧度）: x=pitch, y=yaw, z=roll
            // pitch 取自 XR，yaw 取自 YR（取负以与输入符号约定一致）
            Vector3f feedbackAngle = new Vector3f(
                    relativeAngle.x,     // pitch = XR 直接读数
                    relativeAngle.y,    // yaw = YR
                    0f                   // roll 暂不使用
            );
            for (String signalKey : attr.rotationAngleOutputs.keySet()) {
                publishFeedback(signalKey, feedbackAngle);
            }
        }
    }

    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        //读取退出游戏时的刹车角度，作为重载后的初始锁止角，使炮塔停在退出时的位置而非被伺服驱向 0 位
        if (data.contains("brake_pitch") && data.contains("brake_yaw")) {
            this.lockedAngle = new Vector3f(
                    data.getFloat("brake_pitch"),
                    data.getFloat("brake_yaw"),
                    0f
            );
        }
    }

    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        //保存当前关节角作为刹车位置，确保重新进入世界后炮塔停在退出时的角度
        Vector3f angle = getRelativeAngle();
        data.putFloat("brake_pitch", angle.x);
        data.putFloat("brake_yaw", angle.y);
        return data;
    }

    /**
     * 物理线程将操作者累计的语义角转换为本机绝对伺服角。<br>
     * 偏航原生符号与向右的输入相反；双轴一体与独立高低机的俯仰原生符号相反。
     * 连续偏航只在电机边界归约圈数，输入状态保留累计值。
     *
     * @param relativeAim 绝对相对目标，弧度，x=俯仰、y=偏航
     * @return 本机原生 (pitch, yaw, roll) 目标，roll 固定为零
     */
    public Vector3f computeAimAngles(Vec2 relativeAim) {
        return new Vector3f(hasYaw && hasPitch ? -relativeAim.x : relativeAim.x,
                (float) Math.IEEEremainder(-relativeAim.y, 2 * Math.PI), 0);
    }

    /**
     * 根据目标世界坐标计算炮塔需要的偏航/俯仰角。<br>
     * 计算步骤：<br>
     * ① 获取关节枢轴（旋转中心）的世界位置；<br>
     * ② 计算目标方向 = (targetWorldPos - pivotWorld).normalize()；<br>
     * ③ 偏航角 yaw：始终在 bodyB 局部空间中计算（bodyB 是偏航的不动参考体）；<br>
     * ④ 俯仰角 pitch：<br>
     * &nbsp;&nbsp;- 纯高低机(hasPitch &amp;&amp; !hasYaw)：在 bodyA 局部空间中计算，
     * 因为 bodyA(炮塔) 是俯仰的不动参考体，bodyB(炮管) 是被驱动的旋转体；<br>
     * &nbsp;&nbsp;- 双轴一体或纯方向机：在 bodyB 局部空间中计算，因为 bodyB 是偏航/俯仰的不动参考体。<br>
     * 返回 Vector3f(pitch, yaw, 0)，可直接用于构造 RotationSignal。
     *
     * @param targetWorldPos 目标世界坐标
     * @return Vector3f(pitch, yaw, 0) 单位弧度
     */
    public Vector3f computeAimAngles(Vec3 targetWorldPos) {
        return computeAimAngles(targetWorldPos, 0f);
    }

    /**
     * 物理线程把一次瞄准决策换算为本机目标角与角速度前馈。
     * <p>
     * 目标模式下 {@code relativeAim} 是操作者相对锁定目标的角偏移：先解算目标 tick 末世界坐标的当前与下一步几何角，
     * 再把稳定角偏移叠加到目标角上，前馈只跟随目标方向的变化。普通模式下差分只包含机构运动，
     * 适用于独立方向机、独立高低机和双轴一体，且无稳轴的相对角指令取零前馈。
     *
     * @param input 本次瞄准决策
     * @param dt 预测与差分步长，单位为秒，须大于零
     * @return 本机原生俯仰／偏航目标角及对应前馈角速度
     */
    RotationSignal computeAimCommand(WeaponAim input, float dt) {
        if (input.tracking()) {
            // 目标分支先解算目标真值点，再叠加操作者累计的角偏移。
            // 前馈只跟随目标方向的变化，偏移本身是稳定角度状态。
            Vector3f offset = computeAimAngles(input.relativeAim());
            Vector3f current = computeAimAngles(input.aimPoint());
            Vector3f next = computeAimAngles(input.aimPoint(), dt);
            Vector3f angle = current.add(offset);
            return new RotationSignal(angle, (next.x - current.x) / dt,
                    (float) (Math.IEEEremainder(next.y - current.y, 2 * Math.PI) / dt));
        }
        boolean stabilizePitch = hasPitch && input.mode().pitchStable;
        boolean stabilizeYaw = hasYaw && input.mode().yawStable;
        Vector3f angle = computeAimAngles(input.relativeAim());
        if (!stabilizePitch && !stabilizeYaw) return new RotationSignal(angle);

        Vector3f current = computeAimAngles(input.aimPoint());
        Vector3f next = computeAimAngles(input.aimPoint(), dt);
        if (stabilizePitch) angle.x = current.x;
        if (stabilizeYaw) angle.y = current.y;
        return new RotationSignal(angle, stabilizePitch ? (next.x - current.x) / dt : 0f,
                stabilizeYaw ? (float) (Math.IEEEremainder(next.y - current.y, 2 * Math.PI) / dt) : 0f);
    }

    private Vector3f computeAimAngles(Vec3 targetWorldPos, float predictionTime) {
        if (connector == null || connector.joint == null) {
            return new Vector3f();
        }
        var joint = connector.joint;
        // ① 关节枢轴在 bodyA 局部空间的位置 → 转换到世界空间
        Transform bodyATf = joint.getBodyA().getTransform(null);
        Transform bodyBTf = joint.getBodyB().getTransform(null);
        if (predictionTime > 0f) {
            // 枢轴跟随 bodyA 的平移和旋转。独立高低机参考 A，其余轴参考 B。
            predictPose(joint.getBodyA(), bodyATf, predictionTime);
            if (hasYaw) predictPose(joint.getBodyB(), bodyBTf, predictionTime);
        }
        Vector3f pivotWorld = MyMath.transform(bodyATf, joint.getPivotA(null), null);

        // ② 世界方向 = 目标 - 枢轴
        Vector3f worldDir = new Vector3f(
                (float) (targetWorldPos.x - pivotWorld.x),
                (float) (targetWorldPos.y - pivotWorld.y),
                (float) (targetWorldPos.z - pivotWorld.z)
        ).normalize();

        // ③ 转换到 bodyB 局部空间，用于偏航（yaw）计算
        //    bodyB 在偏航轴上是不动参考体（车体），偏航角始终在 bodyB 空间中度量
        Quaternion bodyBRot = bodyBTf.getRotation();
        Vector3f localDirB = new Vector3f();
        try {
            MyQuaternion.rotate(bodyBRot.inverse(), worldDir, localDirB);
        } catch (Exception e) {
            MachineMax.LOGGER.error("炮塔驱动子系统 {} 无法计算目标方向，请检查输入信号 {}", name, attr.staticAttribute.getControlInputs());
        }

        // ④ 偏航角 yaw：始终在 bodyB 空间中计算（bodyB 是偏航不动的参考体）
        float yaw = (float) (Math.atan2(localDirB.x, localDirB.z) + Math.PI);

        // ⑤ 俯仰角 pitch
        float pitch;
        if (hasPitch && !hasYaw) {
            // 纯高低机：bodyA(炮塔)是俯仰不动参考体，在 bodyA 空间计算绝对俯仰角
            // 若在 bodyB(炮管)空间计算，会得到相对于当前炮管朝向的增量角，导致俯仰不足
            Quaternion bodyARot = bodyATf.getRotation();
            Vector3f localDirA = new Vector3f();
            try {
                MyQuaternion.rotate(bodyARot.inverse(), worldDir, localDirA);
            } catch (Exception e) {
                MachineMax.LOGGER.error("炮塔驱动子系统 {} 无法计算目标方向（bodyA空间），请检查输入信号 {}", name, attr.staticAttribute.getControlInputs());
            }
            pitch = (float) Math.asin(Math.clamp(localDirA.y, -1.0f, 1.0f));
        } else {
            // 双轴一体或纯方向机：bodyB 是不动参考体，在 bodyB 空间计算俯仰
            pitch = (float) Math.asin(Math.clamp(localDirB.y, -1.0f, 1.0f));
        }

        return new Vector3f(pitch, yaw, 0f);
    }

    private static void predictPose(PhysicsRigidBody body, Transform pose, float dt) {
        pose.getTranslation().addLocal(body.getLinearVelocity(null).multLocal(dt));
        Vector3f omega = body.getAngularVelocity(null);
        float speed = omega.length();
        if (speed > 0f) {
            // 刚体角速度在世界系，所以增量旋转从左侧乘到现有姿态。
            Quaternion delta = new Quaternion().fromAngleNormalAxis(speed * dt, omega.multLocal(1f / speed));
            pose.setRotation(delta.mult(pose.getRotation()));
        }
    }

    /**
     * 获取关节枢轴（旋转中心）在世界空间中的位置。
     */
    public Vec3 getJointPivotWorld() {
        if (connector == null || connector.joint == null) {
            return Vec3.ZERO;
        }
        Vector3f pivotLocal = new Vector3f();
        connector.joint.getPivotA(pivotLocal);
        Transform bodyATf = connector.joint.getBodyA().getTransform(null);
        Vector3f world = MyMath.transform(bodyATf, pivotLocal, null);
        return new Vec3(world.x, world.y, world.z);
    }

    /**
     * 按 controlInputs 声明的频道顺序（优先级从高到低）读取当前信号容器里的目标角。<br>
     * 请求由火控以 {@link RotationSignal} 写入本子系统的输入槽；{@link io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal}
     * 表示该来源已释放。结构变化后输入槽被清空，无需逐个目标调用释放。
     *
     * @return 物理线程本步胜出的发送者与指令，没有控制器持有控制权时为空
     */
    @Nullable
    private Map.Entry<ISignalSender, Object> winningAimSlot() {
        for (String channel : attr.staticAttribute.getControlInputs()) {
            SignalChannel values = getSignalInputChannels().get(SignalPins.TARGET_ROTATION.slotKey(channel));
            if (values == null) continue;
            for (var entry : values.entrySet()) {
                if (entry.getValue() instanceof RotationSignal) return entry;
            }
        }
        return null;
    }

    /**
     * 物理线程取胜出指令驱动伺服。
     *
     * @return 当前控制器的旋转请求，空闲锁止时为空
     */
    @Nullable
    private RotationSignal getTarget() {
        var slot = winningAimSlot();
        return slot == null ? null : (RotationSignal) slot.getValue();
    }

    /**
     * 物理线程按伺服消费顺序核对驱动器的实际来源，防止并列武器借用其他控制器持有的轴。
     *
     * @param controller 需要执行自动补偿的武器控制器
     * @return 机构工作且本步优先接受该控制器的旋转请求时为真
     */
    boolean controlledBy(WeaponControllerSubsystem controller) {
        if (!isActive() || isDestroyed() || connector == null || !(connector.joint instanceof New6Dof)) return false;
        var slot = winningAimSlot();
        return slot != null && slot.getKey() == controller;
    }

    /**
     * 获取关节的相对角度（弧度），返回值为局部坐标系下的角度。
     */
    public Vector3f getRelativeAngle() {
        if (connector == null || connector.joint == null) {
            return new Vector3f();
        }
        Vector3f result = new Vector3f();
        connector.joint.getAngles(result);
        return result;
    }

    /**
     * <b>调用线程：</b>物理线程。把关节角的一步增量换成角速度、按该轴的
     * {@code max_speed} 归一化，再做一阶平滑，写进供客户端主线程读取的快照。
     *
     * <p>用实际关节角的差分而不是控制器下发的前馈转速：没有稳轴时前馈为 0，
     * 而炮塔照样在转，取前馈会让双机在动却不发响。</p>
     */
    private void updateTurnSpeed(float pitchAngle, float yawAngle) {
        if (!hasAngleSample) {
            lastPitchAngle = pitchAngle;
            lastYawAngle = yawAngle;
            hasAngleSample = true;
            return;
        }
        float dt = 1f / Math.max(getPhysicsLevel().getTps(), 1f);
        float yawRate = (float) (Math.IEEEremainder(yawAngle - lastYawAngle, 2 * Math.PI) / dt);
        float pitchRate = (pitchAngle - lastPitchAngle) / dt;
        lastPitchAngle = pitchAngle;
        lastYawAngle = yawAngle;
        horizontalTurnSpeed = smoothTurnSpeed(horizontalTurnSpeed, normalizeTurnSpeed(yawRate, yawMaxSpeed));
        verticalTurnSpeed = smoothTurnSpeed(verticalTurnSpeed, normalizeTurnSpeed(pitchRate, pitchMaxSpeed));
    }

    /** 角速度（rad/s）按该轴最大角速度归一化到 [0, 1]；未配置或读数非有限时按静止处理。 */
    private static float normalizeTurnSpeed(float rate, float maxSpeed) {
        if (maxSpeed <= 0f || !Float.isFinite(rate)) return 0f;
        return Math.clamp(Math.abs(rate) / maxSpeed, 0f, 1f);
    }

    private static float smoothTurnSpeed(float previous, float current) {
        return previous + (current - previous) * TURN_SMOOTHING;
    }

    /**
     * <b>调用线程：</b>客户端主线程。按两条轴的角速度驱动双机音：优先 FMOD，
     * 该轴没有可用事件或实例启动失败时回落到 OGG 通道。
     *
     * <p>子系统不再是工作状态（被摧毁、失活、组装进度未达工作阈值）时直接收声：
     * 此时伺服不再施加力矩，关节变成自由关节，会被车体带着转，按角速度发声等于
     * 给一台已经打坏的机器配运转音。</p>
     */
    private void tickClientSound() {
        if (!isActive()) {
            stopClientSound();
            return;
        }
        horizontalTurn = aboveDeadzone(horizontalTurnSpeed);
        verticalTurn = aboveDeadzone(verticalTurnSpeed);
        boolean horizontalFmod = tickAxisFmod(HORIZONTAL, hasYaw, horizontalTurn);
        boolean verticalFmod = tickAxisFmod(VERTICAL, hasPitch, verticalTurn);
        // FMOD 已在发声的轴把 OGG 通道压低，避免两路同时响
        setChannelWeight(HORIZONTAL_CHANNEL, horizontalFmod ? 0f : turnWeight(horizontalTurn));
        setChannelWeight(VERTICAL_CHANNEL, verticalFmod ? 0f : turnWeight(verticalTurn));
        if (horizontalFmod && verticalFmod) return;
        tickSoundChannels(SoundSource.NEUTRAL, tickCount, SOUND_FADE_TICKS, SOUND_FADE_TICKS);
    }

    /**
     * <b>调用线程：</b>客户端主线程。停掉两条轴的 FMOD 实例并清空 OGG 通道权重。
     * 摧毁、失活与部件移除都走这里；载具离开已加载区块时由
     * {@link io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore#setInLoadedChunk} 调用。
     */
    public void stopClientSound() {
        for (int axis = 0; axis < AXIS_CHANNEL.length; axis++) {
            if (fmodVoice[axis] != null) stopFmodSound(fmodVoice[axis]);
            fmodVoice[axis] = null;
            fmodAttempted[axis] = false;
        }
        horizontalTurn = 0f;
        verticalTurn = 0f;
        for (String channelKey : AXIS_CHANNEL) setChannelWeight(channelKey, 0f);
    }

    /** 主线程移除部件时，先停止两条轴的运转音。 */
    @Override
    public void onDetach() {
        stopClientSound();
        super.onDetach();
    }

    /** 死区内的读数按静止处理：伺服保持力矩时的微小抖动不该持续发响。 */
    private static float aboveDeadzone(float normalized) {
        return normalized < TURN_DEADZONE ? 0f : normalized;
    }

    /**
     * <b>调用线程：</b>客户端主线程。按一根轴的归一化角速度驱动它的 FMOD 实例：
     * 起转时播放并写入初值，运转中每 tick 更新 {@code turn_speed}，停转时淡出。
     *
     * @return true 表示这一 tick 该轴由 FMOD 发声
     */
    private boolean tickAxisFmod(int axis, boolean present, float normalized) {
        UUID voice = fmodVoice[axis];
        if (!present || normalized <= 0f) {
            if (voice != null) fadeFmodSound(voice);
            fmodVoice[axis] = null;
            fmodAttempted[axis] = false;
            return false;
        }
        FmodSoundAttr fmod = axisFmodSound[axis];
        if (fmod == null) return false;
        if (voice == null) {
            if (fmodAttempted[axis]) return false;
            fmodAttempted[axis] = true;
            fmodVoice[axis] = tryPlayFmodSound(fmod.bank(), fmod.event(), SoundSource.NEUTRAL,
                    Map.of("turn_speed", normalized));
            return fmodVoice[axis] != null;
        }
        if (!setFmodParameter(voice, "turn_speed", normalized)) {
            stopFmodSound(voice);
            fmodVoice[axis] = null;
            fmodAttempted[axis] = false;
            return false;
        }
        return true;
    }

    private void setChannelWeight(String channelKey, float weight) {
        SoundChannel channel = soundChannels.get(channelKey);
        if (channel != null) channel.setWeight(weight);
    }

    /** 归一化角速度 → 通道音量权重。取平方根，低速回转也听得到。 */
    private static float turnWeight(float normalized) {
        return (float) Math.sqrt(Math.clamp(normalized, 0f, 1f));
    }

    /** 归一化角速度 → 音高倍数。低速压到 {@link #PITCH_AT_CRAWL}，满速升到 {@link #PITCH_AT_FULL}。 */
    private static float turnPitch(float normalized) {
        float t = Math.clamp(normalized, 0f, 1f);
        return PITCH_AT_CRAWL + (PITCH_AT_FULL - PITCH_AT_CRAWL) * t;
    }

    @Override
    public float getPitch(UUID uuid) {
        SoundChannel channel = getChannel(uuid);
        if (channel == null) return 1f;
        return turnPitch(HORIZONTAL_CHANNEL.equals(channel.getChannelKey()) ? horizontalTurn : verticalTurn);
    }

    @Override
    public @NotNull Map<String, SoundChannel> getSoundChannels() {
        return soundChannels;
    }

    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getControlInputs();
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return List.of(SignalPins.TARGET_ROTATION);
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> result = new HashMap<>(2);
        result.putAll(attr.rotationAngleOutputs);
        return result;
    }
}
