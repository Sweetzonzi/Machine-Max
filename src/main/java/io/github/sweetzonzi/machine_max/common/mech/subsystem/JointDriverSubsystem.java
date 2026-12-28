package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimLayer;
import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OLocator;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.joints.JointEnd;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.ServoControl;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.JointDriverSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.JointDriverAxisAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Function;

/** 以连接点 locator 的动画姿态为目标，逐轴驱动高级连接器的伺服或弹簧。 */
public class JointDriverSubsystem extends BasicSubsystem {
    public final JointDriverSubsystemAttr attr;
    @Nullable
    public final AdvancedConnector connector;
    /** 纯平动驱动不接管旋转顺序，关节上的旋转限位和弹簧继续使用自身的参考轴。 */
    @Nullable
    private final RotationOrder rotationOrder;

    private New6Dof drivenJoint;
    @Nullable
    private RotationOrder previousRotationOrder;
    private final MotorState[] previousMotorStates = new MotorState[6];
    private int drivenAxes;
    final int configuredAxes;
    final int ikAxes;
    private final int servoAxes;
    @Nullable
    private final JointFeedforward feedforward;
    /** 写入目标时记录可出力的自由度，宿主提交本步合力后清空。 */
    private int feedforwardAxes;
    private OLocator sampledLocator;
    private List<OBone> sampledBones = List.of();
    private New6Dof sampledJoint;
    private Quaternion frameRotation;

    /**
     * 主线程绑定声明的受控轴。仅为允许前馈的驱动器分配物理步工作区。
     *
     * @param owner 安装执行器的子零件宿主
     * @param name 子系统在本宿主上的名称
     * @param attr 受控连接点和驱动型号
     */
    public JointDriverSubsystem(ISubsystemHost owner, String name, JointDriverSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        int mask = 0;
        int writable = 0;
        int servos = 0;
        boolean hasFeedforward = false;
        for (var entry : attr.staticAttribute.axes.entrySet()) {
            int bit = 1 << entry.getKey().getValue();
            mask |= bit;
            if (entry.getValue().ik()) writable |= bit;
            if (entry.getValue().maxForce() > 0f) servos |= bit;
            hasFeedforward |= entry.getValue().maxFeedforward() > 0f;
        }
        configuredAxes = mask;
        ikAxes = writable;
        servoAxes = servos;
        feedforward = hasFeedforward ? new JointFeedforward(attr.staticAttribute.axes) : null;
        this.rotationOrder = attr.staticAttribute.axes.keySet().stream().anyMatch(Axis::isRotational)
                ? RotationOrder.valueOf(attr.staticAttribute.rotationOrder) : null;
        if (owner.getSubPart() != null
                && owner.getSubPart().connectors.get(attr.controlledConnector) instanceof AdvancedConnector advanced) {
            this.connector = advanced;
        } else {
            this.connector = null;
            MachineMax.LOGGER.error("动画关节执行器 {} 找不到高级连接点 {}", name, attr.controlledConnector);
        }
    }

    /**
     * 物理线程在动画或 IK 采样后写入本步关节目标，并为本步前馈确定可出力的轴。
     * 片段退出或关节更换时释放接管。
     */
    @Override
    public void onPostAnimationPhysicsTick() {
        feedforwardAxes = 0;
        New6Dof joint = connector == null ? null : connector.joint;
        if (!isActive() || joint == null || joint.getPhysicsSpace() == null) {
            releaseDrive();
            return;
        }

        var assembly = connector.subPart.part.assembly;
        var solved = assembly == null ? null : assembly.getSubsystemController().jointTarget(this, joint);
        JointTargetSampler.Target animation = solved == null ? sampleAnimation(joint) : null;
        int axes = solved != null ? solved.targetAxes : animation == null ? 0 : configuredAxes;
        if (drivenJoint != joint || axes == 0) releaseDrive();
        if (axes == 0) return;

        if (drivenJoint == null) {
            drivenJoint = joint;
            if (rotationOrder != null) {
                previousRotationOrder = joint.getRotationOrder();
                joint.setRotationOrder(rotationOrder);
            }
        }
        // 两步均接管的伺服轴共用一次求解器参数读取。纯弹簧和首次接管不需要速度前馈。
        float dt = 0f;
        float leadSteps = 0f;
        if ((drivenAxes & axes & servoAxes) != 0) {
            var physics = getPhysicsLevel();
            dt = 1f / physics.getTps();
            leadSteps = ServoControl.leadSteps(physics.getWorld().getSolverInfo().jointErp());
        }
        for (var entry : attr.staticAttribute.axes.entrySet()) {
            int axis = entry.getKey().getValue();
            int bit = 1 << axis;
            var config = entry.getValue();
            if ((axes & bit) == 0) {
                if ((drivenAxes & bit) != 0) releaseAxis(joint, axis, config);
                continue;
            }
            float maxSpeed = axis < 3 ? config.maxSpeed() : (float) Math.toRadians(config.maxSpeed());
            if ((drivenAxes & bit) == 0) {
                previousMotorStates[axis] = new MotorState(joint.isMotorEnabled(axis), joint.isServoEnabled(axis),
                        joint.get(MotorParam.MaxMotorForce, axis), joint.get(MotorParam.TargetVelocity, axis),
                        joint.get(MotorParam.ServoTarget, axis));
                configureAxis(joint, axis, config, maxSpeed);
            }
            float target = solved != null ? solved.targets[axis] : JointTargetSampler.servoTarget(animation, entry.getKey());
            applyTarget(joint, axis, target, config, maxSpeed * dt, leadSteps);
        }
        drivenAxes = axes;
        joint.getBodyA().activate();
        joint.getBodyB().activate();
    }

    /**
     * 物理线程在本步所有动画和 IK 目标写入后、Bullet 求解前调用一次。宿主先合并各项负载，
     * 本方法只在当前接管的自由度上施加限幅后的前馈，两端互为反作用。未调用时本步无前馈。
     * 旋转约束轴接近共面时跳过本步力矩，平动前馈独立生效。
     *
     * @param joint 宿主计算负载时绑定的关节，换装后旧关节的请求无效
     * @param forceWorld 施加于 B 端枢轴的世界空间合力（N），无平动需求传零向量
     * @param torqueWorld 施加于 B 端的世界空间力矩（N·m），以 B 端枢轴为参考，无转动需求传零向量
     */
    public void applyFeedforward(New6Dof joint, Vector3f forceWorld, Vector3f torqueWorld) {
        if (feedforwardAxes == 0 || feedforward == null || drivenJoint == null || joint != drivenJoint
                || connector == null || connector.joint != joint || joint.getPhysicsSpace() == null
                || !joint.isEnabled() || !isActive()) return;
        int axes = feedforwardAxes;
        feedforwardAxes = 0;
        feedforward.apply(joint, axes, forceWorld, torqueWorld);
    }

    RotationOrder effectiveOrder(New6Dof joint) {
        return rotationOrder == null ? joint.getRotationOrder() : rotationOrder;
    }

    /** 物理线程读取驱动端本步混合姿态。基础动画和 IK 共用挂点换基。 */
    @Nullable
    JointTargetSampler.Target sampleAnimation(New6Dof joint) {
        return sampleAnimation(joint, null);
    }

    @Nullable
    JointTargetSampler.Target sampleAnimation(New6Dof joint, @Nullable Function<String, KeyAnimData> pose) {
        Transform animated = sampleAnimatedLocator(pose);
        if (animated == null) return null;
        Transform rest = connector.subPart.getLocatorLocalTransform(connector.attr.locatorName);
        if (sampledJoint != joint) {
            sampledJoint = joint;
            frameRotation = joint.getFrameTransform(JointEnd.A, null).getRotation();
        }
        return JointTargetSampler.sample(rest, animated, frameRotation, rotationOrder);
    }

    /**
     * 物理线程接管单轴。动画弹簧在 Bullet 求解时按本步有效质量和步长限制刚度及阻尼。
     *
     * @param joint 当前安装的关节
     * @param axis 自由度序号，范围 0～5
     * @param config 执行器的单轴配置，缺省的弹簧系数沿用安装值
     * @param maxSpeed 伺服速度上限（m/s 或 rad/s），纯弹簧轴为零
     */
    private static void configureAxis(New6Dof joint, int axis, JointDriverAxisAttr config, float maxSpeed) {
        boolean servo = config.maxForce() > 0f;
        setMotorEnabled(joint, axis, servo);
        setServoEnabled(joint, axis, servo);
        if (servo) {
            joint.set(MotorParam.MaxMotorForce, axis, config.maxForce());
            joint.set(MotorParam.TargetVelocity, axis, maxSpeed);
        }
        if (config.spring()) {
            config.stiffness().ifPresent(k -> joint.setStiffness(axis, AdvancedConnector.springCoefficient(axis, k), true));
            config.damping().ifPresent(d -> joint.setDamping(axis, AdvancedConnector.springCoefficient(axis, d), true));
            joint.enableSpring(axis, true);
        }
    }

    /**
     * 物理线程在覆盖连接点目标前取上一步的动画或 IK 位置。只有伺服使用提前量，
     * 弹簧平衡点和支撑几何始终使用本步限位后的目标。
     * 复用本步限位排除锁定轴，避免施加前馈时再次跨 JNI 查询。
     *
     * @param joint 当前安装的关节
     * @param axis 自由度序号，范围 0～5
     * @param requestedTarget 动画采样目标（m 或 rad）
     * @param config 本轴驱动配置
     * @param maxStep 伺服每步最大位移（m 或 rad），无需前馈时为零
     * @param leadSteps 从步首起算的提前步数
     */
    private void applyTarget(New6Dof joint, int axis, float requestedTarget, JointDriverAxisAttr config,
                             float maxStep, float leadSteps) {
        float lower = joint.get(MotorParam.LowerLimit, axis);
        float upper = joint.get(MotorParam.UpperLimit, axis);
        float target = lower <= upper ? Math.clamp(requestedTarget, lower, upper) : requestedTarget;
        if (config.maxFeedforward() > 0f && lower != upper) feedforwardAxes |= 1 << axis;
        if (config.maxForce() > 0f) {
            float previous = (drivenAxes & (1 << axis)) != 0 ? connector.animationTarget(axis) : Float.NaN;
            float servo = ServoControl.sampledTarget(previous, target, axis >= 3, maxStep, leadSteps, lower, upper);
            joint.set(MotorParam.ServoTarget, axis, servo);
        }
        connector.setAnimationTarget(axis, target);
        if (config.spring()) joint.setEquilibriumPoint(axis, target);
    }

    private boolean hasAnimationContribution(List<OBone> boneChain) {
        for (AnimLayer layer : getSubPart().part.animController.getLayers().values()) {
            // 层集合由物理线程持有。在混合结束后遍历，不需要为每个关节复制播放列表。
            for (AnimInstance animation : layer.getAnimations()) {
                if (!JointTargetSampler.hasDriveTarget(animation.getOrigin().getLoop(), animation.getTime(),
                        animation.getMaxLength(), animation.getCurrentWeight())) continue;
                for (OBone bone : boneChain) {
                    if (animation.getOrigin().hasTransform(bone.getName())) return true;
                }
            }
        }
        return false;
    }

    @Nullable
    private Transform sampleAnimatedLocator(@Nullable Function<String, KeyAnimData> pose) {
        SubPart subPart = connector.subPart;
        ModelInstance model = subPart.part.modelController.getModel();
        if (model == null) return null;
        OLocator locator = model.getOrigin().getLocators().get(connector.attr.locatorName);
        if (locator == null) return null;

        if (sampledLocator != locator) {
            sampledLocator = locator;
            sampledBones = JointTargetSampler.locatorBoneChain(locator, subPart.attr.startBone);
        }
        if (sampledBones.isEmpty() || (pose == null && !hasAnimationContribution(sampledBones))) return null;
        return JointTargetSampler.animatedLocator(locator, sampledBones, pose != null ? pose : model.getPose()::getPhysicsLocalTransform,
                subPart.attr.getScale(), subPart.getLocalMassCenterTransform());
    }

    /**
     * 物理线程释放本驱动实际接管的轴并清空前馈掩码。
     * 换装后只清理本地状态，避免向新关节写入旧电机参数。
     */
    private void releaseDrive() {
        feedforwardAxes = 0;
        sampledJoint = null;
        New6Dof joint = drivenJoint;
        if (joint == null) return;
        boolean installed = joint == connector.joint;
        if (installed && previousRotationOrder != null) joint.setRotationOrder(previousRotationOrder);
        for (var entry : attr.staticAttribute.axes.entrySet()) {
            int axis = entry.getKey().getValue();
            if ((drivenAxes & (1 << axis)) != 0) releaseAxis(joint, axis, entry.getValue());
        }
        if (installed) {
            joint.getBodyA().activate();
            joint.getBodyB().activate();
        }
        drivenJoint = null;
        previousRotationOrder = null;
        drivenAxes = 0;
    }

    private void releaseAxis(New6Dof joint, int axis, JointDriverAxisAttr config) {
        connector.setAnimationTarget(axis, Float.NaN);
        if (joint == connector.joint) {
            if (config.spring()) connector.restoreSpring(joint, axis);
            restoreAxis(joint, axis, previousMotorStates[axis]);
        }
        previousMotorStates[axis] = null;
    }

    private static void restoreAxis(New6Dof joint, int axis, MotorState state) {
        setMotorEnabled(joint, axis, state.motorEnabled());
        setServoEnabled(joint, axis, state.servoEnabled());
        joint.set(MotorParam.MaxMotorForce, axis, state.maxMotorForce());
        joint.set(MotorParam.TargetVelocity, axis, state.targetVelocity());
        joint.set(MotorParam.ServoTarget, axis, state.servoTarget());
    }

    private static void setMotorEnabled(New6Dof joint, int axis, boolean enabled) {
        if (axis < 3) joint.getTranslationMotor().setMotorEnabled(axis, enabled);
        else joint.getRotationMotor(axis - 3).setMotorEnabled(enabled);
    }

    private static void setServoEnabled(New6Dof joint, int axis, boolean enabled) {
        if (axis < 3) joint.getTranslationMotor().setServoEnabled(axis, enabled);
        else joint.getRotationMotor(axis - 3).setServoEnabled(enabled);
    }

    /** 主线程：脱离子系统；整车销毁不恢复即将被移除的关节电机。 */
    @Override
    public void onDetach() {
        // 整车销毁会移除关节，不必为即将销毁的关节恢复旧的电机参数。
        if (getSubPart() == null || !(getSubPart().part.assembly instanceof VehicleCore vehicle)
                || !vehicle.isRemoved) {
            getPhysicsLevel().submitImmediateTask(PPhase.ALL, () -> {
                releaseDrive();
                return null;
            });
        }
        super.onDetach();
    }

    private record MotorState(
            boolean motorEnabled,
            boolean servoEnabled,
            float maxMotorForce,
            float targetVelocity,
            float servoTarget) {
    }
}
