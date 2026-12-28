package io.github.sweetzonzi.machine_max.common.mech.part.connector;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;

import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PhysicsHost;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsBody;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.energy.MechPowerPort;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPort;

import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.JointAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.event.connector.ConnectorAttachEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.event.connector.ConnectorDetachEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.event.connector.ConnectorTickEvent;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.common.visual.VisualEffectHelper;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import jme3utilities.math.MyMath;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SyncedDataHolder;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.List;


@Getter
public abstract class AbstractConnector implements PhysicsHost, SyncedDataHolder {
    public final String name;//连接点名称
    public final SubPart subPart;//连接点所属的零件
    public final boolean internal;//是否为内部连接点
    public final ConnectorAttr attr;//连接点属性
    public volatile New6Dof joint;//主线程发布和解扣，物理线程按单次操作捕获共享关节
    // HUD 动画与部件动画可能交替在同一物理线程上执行，各自保留最近一次采样。
    @Getter(AccessLevel.NONE)
    private final ThreadLocal<PivotSample> animationPivot = ThreadLocal.withInitial(PivotSample::new);
    @Getter(AccessLevel.NONE)
    private final ThreadLocal<PivotSample> hudPivot = ThreadLocal.withInitial(PivotSample::new);
    public final SignalPort signalPort;//连接点资源/信号传输端口
    public final MechPowerPort mechanicalEnergyPort;//连接点机械能传输端口
    protected static final EntityDataAccessor<Float> DATA_INTEGRITY_ID = SynchedEntityData.defineId(AbstractConnector.class, EntityDataSerializers.FLOAT);
    /**
     * 持久化的结构完整度比例键，取值 {@code [0, 1]}。
     * <p>公开给结构生成的磨损写入方复用：写连接点状态时必须与 {@link #saveData} 用同一个键，
     * 否则载入时按缺失处理、直接回到满完整度。
     */
    public static final String TAG_INTEGRITY_RATIO = "integrity_ratio";
    protected final SynchedEntityData synchedData;
    @Setter
    public volatile AbstractConnector attachedConnector;//与本连接点对接的连接点
    public final Transform offsetFromMassCenter;//被安装零件的连接点相对本部件质心的位置与姿态
    @Setter
    public Transform actualTransform;//本安装点为确保法线方向和连接点方向一致所需的实际变换
    /** 空闲连接点的选取框半边长，钻孔预览共用此尺寸。 */
    public static final float PICK_HALF_EXTENT = 0.125f;
    public final CollisionShape shape = new BoxCollisionShape(PICK_HALF_EXTENT);//连接点碰撞形状
    public volatile PhysicsRigidBody body;//部件连接点安装判定区
    private final HashMap<String, PhysicsCollisionObject> allPhysicsBodies = new HashMap<>();

    /** 返回连接点的显示名称，自定义连接点统一显示翻译后的通用名称。 */
    public Component getDisplayName() {
        return name.startsWith("custom.")
                ? MMLanguageRegistry.HUD_ASSEMBLY_CUSTOM_CONNECTOR.translated()
                : Component.translatable(name);
    }

    protected AbstractConnector(String name, ConnectorAttr attr, SubPart subPart, Transform offsetFromMassCenter) {
        this.name = name;
        this.subPart = subPart;
        this.offsetFromMassCenter = offsetFromMassCenter;
        this.actualTransform = offsetFromMassCenter.clone();
        this.signalPort = new SignalPort(this, attr.getSignalTargets(), attr.getSignalTranslations());
        this.mechanicalEnergyPort = new MechPowerPort(this, attr.getPowerTarget());
        this.internal = attr.isInternal();
        this.attr = attr;
        SynchedEntityData.Builder syncheddata$builder = new SynchedEntityData.Builder(this);
        syncheddata$builder.define(DATA_INTEGRITY_ID, attr.getIntegrity());
        this.defineSyncedData(syncheddata$builder);
        this.synchedData = syncheddata$builder.build();
    }

    public void prePhysicsTick() {
        NeoForge.EVENT_BUS.post(new ConnectorTickEvent.PrePhys(this));
        updateAttachPointBody();
    }

    public void postPhysicsTick() {
        NeoForge.EVENT_BUS.post(new ConnectorTickEvent.PostPhys(this));
    }

    /**
     * 连接点的每 tick 事件与客户端表现。装配体在子零件结算后统一采集连接点同步表。
     *
     * <p>结构冲击与完整性变更不在这里结算——它们已经由主线程入口
     * {@link #applyImpact(float)} 与 {@link #changeIntegrity(float)} 即时应用，
     * 连接点不维护待处理队列。</p>
     *
     * <p><b>调用线程：</b>主线程（服务端与客户端）。</p>
     */
    public void mcTick() {
        NeoForge.EVENT_BUS.post(new ConnectorTickEvent.Pre(this));
        if (subPart.level.isClientSide()) {
            var point = body;
            if (!hasPart() && point != null) {
                VisualEffectHelper.attachPoints.put(this, point);
            } else {
                VisualEffectHelper.attachPoints.remove(this);
            }
        }
        NeoForge.EVENT_BUS.post(new ConnectorTickEvent.Post(this));
    }

    /**
     * 主线程即时改变连接点结构完整性（维修 / 加固）。
     *
     * <p>跨线程投递由零件命中记录承担；需要从其它线程变更完整性时，应先把数据交给主线程。</p>
     *
     * <p><b>调用线程：</b>主线程。非主线程调用会被拒绝并记录错误。</p>
     *
     * @param delta 结构完整性改变量，可小于 0
     */
    public void changeIntegrity(float delta) {
        if (subPart.level.isClientSide() || delta == 0f) return;
        if (!checkMainThread("changeIntegrity")) return;
        setIntegrityInternal(Math.clamp(getIntegrity() + delta, 0f, getBasicIntegrity()));
    }

    /**
     * 主线程即时应用一次命中分配到的结构冲击。
     *
     * <p>每次应用都独立完成减免、倍率、完整性更新与断开判定（逐次命中规则），
     * 不按 tick 合并多笔冲击。冲击量达到当前完整性且连接有效时走
     * {@link IPartAssembly#disconnect} 的正常拆分流程；失效物理关节的移除由
     * {@link #detachJoint()} 投递的 {@code PPhase.ALL} 任务落地，主线程不直接操作关节。</p>
     *
     * <p><b>调用线程：</b>主线程。非主线程调用会被拒绝并记录错误。</p>
     *
     * @param impact 本次命中分配到本连接点的结构冲击量（尚未减免与乘倍率）
     * @return 实际生效的冲击量（减免与倍率之后）；未应用时为 0
     */
    public float applyImpact(float impact) {
        if (subPart.level.isClientSide() || internal || impact <= 0f) return 0f;
        if (!checkMainThread("applyImpact")) return 0f;
        // 与冲击分配表一致：倍率必须为正，倍率为 0 或负的连接点不参与结构损伤
        if (attr.getImpactMultiplier() < 0f) return 0f;
        float applied = (impact - attr.getImpactReduction()) * attr.getImpactMultiplier();
        if (applied <= 0f) return 0f;
        if (applied >= getIntegrity() && hasPart()) {
            // 强冲击：立即击落部件，走正常拆分流程（拓扑分裂、HP 分配、信号与网络同步都由装配体负责）
            subPart.part.assembly.disconnect(this);
            playTornApartSound(impactAbsorption() * applied);
        }
        // 削减连接的完整性，使用对应状态下的冲击吸收比例
        setIntegrityInternal(Math.clamp(getIntegrity() - impactAbsorption() * applied, 0f, getBasicIntegrity()));
        return applied;
    }

    /** 当前状态下有效冲击的吸收比例（零件已摧毁时用摧毁态配置）。 */
    private float impactAbsorption() {
        return subPart.isDestroyed() ? attr.getImpactAbsorptionDestroyed() : attr.getImpactAbsorption();
    }

    /** 击落部件的撕裂音效；只播放声音，不操作物理关节。 */
    private void playTornApartSound(float finalImpact) {
        float basic = getBasicIntegrity();
        if (basic <= 0f) return;
        float soundImpact = Math.min(basic, finalImpact);
        SparkLevel.submitImmediateTask(subPart.level, PPhase.ALL, () -> {
            SoundEvent sound = SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "part.torn_apart"), 64f);
            SpreadingSoundHelper.playSpreadingSound(subPart.level, sound, SoundSource.NEUTRAL, SparkMathKt.toVec3(subPart.getPosition()), Vec3.ZERO,
                    (float) ((2 - soundImpact / basic) * (1f + 0.2f * (Math.random() - 0.5f))),
                    0.2f + 0.8f * soundImpact / basic,
                    SimulationScale.current().soundSpeed());
        });
    }

    /**
     * 主线程入口检查：结构冲击与完整性变更只允许在主线程应用。
     *
     * <p>单线程物理模式下物理步进也在主线程执行，因此该检查放行；多线程物理模式下
     * 物理线程的调用会被拒绝，以免跨线程改动拓扑与同步数据。</p>
     *
     * @param operation 操作名，仅用于错误日志
     * @return true 表示当前线程可以安全应用
     */
    private boolean checkMainThread(String operation) {
        MinecraftServer server = subPart.level.getServer();
        if (server != null && !server.isSameThread()) {
            MachineMax.LOGGER.error("连接点 {}({}) 的 {} 被非主线程调用，已忽略；跨线程命中必须经零件命中记录",
                    getName(), subPart.name, operation);
            return false;
        }
        return true;
    }

    /**
     * 进行安装条件检查(可选)，尝试将对方连接点对接到本连接点上
     * 特别地，所有类型的连接点都仅可与连接点连接点连接
     *
     * @param targetConnector 要对接的连接点
     * @param force           是否跳过安装条件检查，强制安装
     * @return 是否成功安装
     */
    public boolean attach(SimpleConnector targetConnector, boolean force) {
        if (hasPart()) {
            MachineMax.LOGGER.error("零件安装失败，连接点{}已被占用！", this.getName());
            return false;
        }
        if (targetConnector.hasPart()) {
            MachineMax.LOGGER.error("零件安装失败，连接点{}已被占用！", targetConnector.getName());
            return false;
        }
        // 内部连接点是部件内部的永久结构：只能与同一部件内的内部连接点配对。
        // 与非内部端配对会让「永久」与「可解扣」两种语义同时落在一条关节上，从哪一侧解都不成立。
        if ((this.internal || targetConnector.internal)
                && !(this.internal && targetConnector.internal
                        && this.subPart.part == targetConnector.subPart.part)) {
            MachineMax.LOGGER.error("连接失败：内部连接点只能与同一部件内的内部连接点配对（{} <-> {}）",
                    getName(), targetConnector.getName());
            return false;
        }
        if ((!conditionCheck(targetConnector.subPart.part) || !targetConnector.conditionCheck(this.subPart.part) && !force)) {
            MachineMax.LOGGER.error("零件安装失败，零件不符合连接点安装条件！");
            return false;
        } else {
            if (!NeoForge.EVENT_BUS.post(new ConnectorAttachEvent.Pre(this, targetConnector)).isCanceled()) {
                this.attachedConnector = targetConnector;
                targetConnector.attachedConnector = this;
                this.attachJoint(targetConnector);
                if (this.mechanicalEnergyPort != null) {
                    this.mechanicalEnergyPort.onConnectorAttach();
                }
                if (targetConnector.mechanicalEnergyPort != null) {
                    targetConnector.mechanicalEnergyPort.onConnectorAttach();
                }
                NeoForge.EVENT_BUS.post(new ConnectorAttachEvent.Post(this, targetConnector));
                return true;
            } else return false;
        }
    }

    /**
     * 进行安装条件检查，尝试将对方连接点对接到本连接点上
     * 特别地，所有类型的连接点都仅可与一般连接点连接
     *
     * @param targetConnector 要对接的连接点
     */
    public boolean attach(SimpleConnector targetConnector) {
        return this.attach(targetConnector, false);
    }

    protected void attachJoint(SimpleConnector targetConnector) {
        this.joint = new New6Dof(this.subPart.body, targetConnector.subPart.body,
                this.actualTransform.getTranslation(),
                targetConnector.actualTransform.getTranslation(),
                // 旋转180°，以匹配blockbench的x+朝右，y+朝上，z+朝后的坐标系
                this.actualTransform.getRotation().mult(new Quaternion().fromAngles(0, (float) Math.PI, 0)).toRotationMatrix(),
                targetConnector.actualTransform.getRotation().mult(new Quaternion().fromAngles(0, (float) Math.PI, 0)).toRotationMatrix(),
                RotationOrder.XYZ);
        targetConnector.joint = this.joint;
        adjustJoint();//调整关节属性
    }

    /** 创建关节时初始化安装限位及被动弹簧。 */
    protected void adjustJoint() {
        // Bullet 的忽略列表会跨关节拆分保留。相连刚体的碰撞由 SubPart.onPreCollision 过滤。
        joint.setCollisionBetweenLinkedBodies(true);
        for (int i = 3; i < 6; i++) {
            joint.set(MotorParam.LowerLimit, i, 0);
            joint.set(MotorParam.UpperLimit, i, 0);
        }
        if (!(this instanceof AdvancedConnector)) return;
        attr.getJointAttrs().forEach((name, preset) -> {
            int axis = Axis.getValue(name);
            // 安装帧绕 Y 半圈，Bullet 又反向读取转角。X、Z 平移和 YR 取负时都要交换上下界，
            // 否则有行程的滑轨会被 Bullet 当作无约束轴。
            double scale = jointScale(axis);
            Float lower = scale < 0 ? preset.upperLimit() : preset.lowerLimit();
            Float upper = scale < 0 ? preset.lowerLimit() : preset.upperLimit();
            if (lower != null) joint.set(MotorParam.LowerLimit, axis, (float) (lower * scale));
            if (upper != null) joint.set(MotorParam.UpperLimit, axis, (float) (upper * scale));
            // CFM 只作用于电机和限位行，与 Spring2 的弹簧限幅独立。
            if (preset.damping() != null) {
                joint.set(MotorParam.MotorCfm, axis, 1e-5f);
                joint.set(MotorParam.StopCfm, axis, 1e-5f);
            }
            applySpringPreset(joint, axis, preset);
        });
    }

    /**
     * 将安装帧的米或度换算为 Bullet 关节读数。
     *
     * @param axis 自由度序号，0～2 为平动，3～5 为转动
     * @return 含轴方向的换算系数
     */
    private static double jointScale(int axis) {
        return switch (axis) {
            case 0, 2 -> -1;
            case 1 -> 1;
            case 4 -> -Math.PI / 180;
            default -> Math.PI / 180;
        };
    }

    /**
     * 物理线程释放动画接管的单轴弹簧。缺省项恢复为零，限位和其它轴保持当前设置。
     *
     * @param axis 自由度序号，0～2 为平动，3～5 为转动
     */
    public void restoreSpring(int axis) {
        restoreSpring(joint, axis);
    }

    /** 物理线程释放指定关节。主线程可能同时解扣，整次恢复只能写回原实例。 */
    public void restoreSpring(@Nullable New6Dof target, int axis) {
        if (target == null || target != joint) return;
        for (var entry : attr.getJointAttrs().entrySet()) {
            if (Axis.getValue(entry.getKey()) == axis) {
                applySpringPreset(target, axis, entry.getValue());
                return;
            }
        }
        applySpringPreset(target, axis, null);
    }

    /**
     * 物理线程应用连接点的自然平衡点和被动弹簧。缺省系数恢复为 Bullet 初值零。
     *
     * @param axis 自由度序号，范围 0～5
     * @param preset 安装帧下的关节参数，空值代表未配置该轴
     */
    private static void applySpringPreset(New6Dof joint, int axis, @Nullable JointAttr preset) {
        float equilibrium = preset == null || preset.equilibrium() == null ? 0f
                : (float) (preset.equilibrium() * jointScale(axis));
        joint.setEquilibriumPoint(axis, equilibrium);
        Float k = preset == null ? null : preset.stiffness();
        Float d = preset == null ? null : preset.damping();
        joint.setStiffness(axis, k == null ? 0f : springCoefficient(axis, k), true);
        joint.setDamping(axis, d == null ? 0f : springCoefficient(axis, d), true);
        joint.enableSpring(axis, k != null || d != null);
    }

    /**
     * 将内容包的弹簧系数换算到 Bullet 单位。转动轴按每度配置，求解器按每弧度计算。
     *
     * @param axis 自由度序号，范围 0～5
     * @param value 非负的刚度或阻尼
     * @return 平动轴原值，转动轴换算后的系数
     */
    public static float springCoefficient(int axis, float value) {
        return axis < 3 ? value : (float) Math.toDegrees(value);
    }

    /**
     * 将此连接点连接的零件从此连接点拆下
     * 特别地，部件内零件之间的内部连接点不允许被断开连接
     *
     * @param destroy 是否跳过解扣预事件与内部连接保护（部件销毁路径）
     * @return 连接是否真的被解除；内部连接、未连接、预事件否决时返回 {@code false}，
     *         此时双端引用、关节与调用方持有的拓扑都不应被改动
     */
    public boolean detach(boolean destroy) {
        return detach(destroy, null);
    }

    /**
     * 主线程：解除配对和端口；关节清理提交到现有队列或整车清理批次。
     * @param destroy 是否跳过解扣预事件及内部连接保护
     * @param cleanup 整车物理清理批次，普通解扣传 null
     * @return 是否解除了配对
     */
    private boolean detach(boolean destroy, @Nullable List<Runnable> cleanup) {
        if (!(destroy || !internal) || !hasPart()) return false;
        AbstractConnector attachedConnector = this.attachedConnector;
        AbstractConnector advancedConnector = this instanceof SimpleConnector ? attachedConnector : this;
        SimpleConnector simpleConnector = this == advancedConnector ? (SimpleConnector) attachedConnector : (SimpleConnector) this;
        if (!destroy && NeoForge.EVENT_BUS.post(new ConnectorDetachEvent.Pre(advancedConnector, simpleConnector)).isCanceled()) {
            return false;
        }
        if (this.mechanicalEnergyPort != null) {
            this.mechanicalEnergyPort.onConnectorDetach();
        }
        if (attachedConnector != null && attachedConnector.mechanicalEnergyPort != null) {
            attachedConnector.mechanicalEnergyPort.onConnectorDetach();
        }
        detachJoint(cleanup);
        //重置安装姿态变换
        this.actualTransform = this.offsetFromMassCenter.clone();
        this.attachedConnector.actualTransform = this.attachedConnector.offsetFromMassCenter.clone();
        //重置安装状态
        this.attachedConnector.attachedConnector = null;
        this.attachedConnector = null;
        NeoForge.EVENT_BUS.post(new ConnectorDetachEvent.Post(advancedConnector, simpleConnector));
        return true;
    }

    /**
     * 普通解扣的结果入口；语义与 {@link #detach(boolean) detach(false)} 相同。
     *
     * @return 连接是否真的被解除
     */
    public boolean tryDetach() {
        return detach(false);
    }

    protected void detachJoint() {
        detachJoint(null);
    }

    /** 主线程：成对释放共享关节；物理操作由队列或传入的整车清理批次执行。 */
    private void detachJoint(@Nullable List<Runnable> cleanup) {
        // 队列运行前同一挂点可能已经重新接合。旧任务只能移除本次解扣的关节。
        New6Dof detached = joint;
        joint = null;
        if (attachedConnector != null)
            attachedConnector.joint = null;
        if (detached == null) return;
        Runnable remove = () -> {
            if (detached.getPhysicsSpace() != null) getPhysicsLevel().getWorld().removeJoint(detached);
        };
        if (cleanup == null) getPhysicsLevel().submitImmediateTask(PPhase.ALL, () -> { remove.run(); return null; });
        else cleanup.add(remove);
    }

    /**
     * 计算使要安装的目标连接点的法线方向与本连接点的法线方向相反所需的实际旋转变换，并存储于 {@link #actualTransform} 中
     *
     * @param partConnector  将要安装的连接点
     * @param attachRotation 玩家输入的附加旋转角度
     * @return 旋转变换
     */
    public Transform calculateExtraTransform(
            AbstractConnector partConnector,
            float attachRotation
    ) {
        return calculateExtraTransform(
                partConnector.attr.getDirection(),
                partConnector.offsetFromMassCenter.getTranslation(),
                partConnector.offsetFromMassCenter.getRotation(),
                attachRotation);
    }

    /**
     * 计算使要安装的目标连接点的法线方向与本连接点的法线方向相反所需的实际旋转变换，并存储于 {@link #actualTransform} 中
     *
     * @param partConnectorDirection 将要安装的连接点方向
     * @param partConnectorOffset    将要安装的连接点位置
     * @param partConnectorRotation  将要安装的连接点姿态
     * @param attachRotation         玩家输入的附加旋转角度
     * @return 旋转变换
     */
    public Transform calculateExtraTransform(
            Axis partConnectorDirection,
            Vector3f partConnectorOffset,
            Quaternion partConnectorRotation,
            float attachRotation
    ) {
        // --- 1. 获取双方连接点的装配法线（局部空间） ---
        Axis targetNormalAxis = this.attr.getDirection();

        var partNormal = SparkMathKt.toVector3f(Axis.axisToVector(partConnectorDirection));
        var targetNormal = SparkMathKt.toVector3f(Axis.axisToVector(targetNormalAxis));

        // --- 2. 构造“法线对齐旋转”：targetNormal -> -partNormal ---
        Quaternionf alignNormal = new Quaternionf();
        alignNormal.rotationTo(targetNormal, partNormal.negate());

        // --- 3. 构造绕法线的离散旋转（玩家输入） ---
        Quaternionf twist = SparkMathKt.toQuaternionf(Axis.discreteTwist(targetNormalAxis, attachRotation));

        // --- 4. 合成最终局部旋转 ---
        // 顺序非常重要：先对齐法线，再绕法线旋转
        Quaternion finalRotation = SparkMathKt.toBQuaternion(alignNormal.mul(twist));

        // --- 5. 将旋转作用到待安装连接点的 offset ---
        return new Transform(partConnectorOffset, finalRotation.mult(partConnectorRotation));
    }

    public void adjustTransform(
            AbstractConnector partConnector,
            float attachRotation
    ) {
        // 计算待安装连接点的局部变换
        partConnector.actualTransform = calculateExtraTransform(partConnector, attachRotation);
        // 将相对刚体的局部变换与刚体的姿态合并
        Transform targetTransform = mergeTransform(partConnector.actualTransform.invert());

        Transform rootTransform = partConnector.subPart.body.getTransform(null).invert();

        // 设置根 SubPart 的物理变换
        partConnector.subPart.body.setPhysicsTransform(targetTransform);

        // 同步所有子部件
        for (SubPart subPart : partConnector.subPart.part.subParts.values()) {
            if (subPart == partConnector.subPart) continue;
            Transform transform = subPart.body.getTransform(null);
            MyMath.combine(transform, rootTransform, transform);
            MyMath.combine(transform, targetTransform, transform);
            subPart.body.setPhysicsTransform(transform);
        }
    }

    private Transform getConnectorWorldTransform() {
        Vector3f worldPos = MMMath.relPointWorldPos(this.offsetFromMassCenter.getTranslation(), this.subPart.body);
        Quaternion worldRotation = this.subPart.body.getPhysicsRotation(null).mult(this.offsetFromMassCenter.getRotation());
        return new Transform(worldPos, worldRotation);
    }

    private Transform worldTransformToConnectorLocal(Transform worldTransform) {
        Vector3f localPos = MMMath.worldPointLocalPos(worldTransform.getTranslation(), this.subPart.body);
        Quaternion localRotation = this.subPart.body.getPhysicsRotation(null).inverse().mult(worldTransform.getRotation());
        return new Transform(localPos, localRotation);
    }

    /**
     * 在不移动刚体的前提下，将两个连接点的 actualTransform 对齐到同一世界关节参考系
     * 用于已放置完成后的补连场景（如 ComboAttach），避免关节创建时出现过大的初始内力。
     *
     * @param targetConnector 目标连接点
     */
    public void alignActualTransformForJoint(AbstractConnector targetConnector) {
        Transform jointWorldFrame = this.getConnectorWorldTransform();
        this.actualTransform = this.worldTransformToConnectorLocal(jointWorldFrame);
        targetConnector.actualTransform = targetConnector.worldTransformToConnectorLocal(jointWorldFrame);
    }


    public Transform mergeTransform(Transform transform) {
        Transform result = subPart.body.getTransform(null);
        MyMath.combine(this.offsetFromMassCenter, result, result);
        return MyMath.combine(transform, result, result);
    }

    /**
     * 部件动画和交互条件在各自线程内按物理步复用枢轴读数。
     *
     * @param axis 轴号，XYZ 分别为 0～2
     * @param rotation 为 true 时读取旋转角，否则读取位移
     * @param physicsTick 所属物理世界的子步计数
     * @return 角度（度）或位移（米），未连接或轴号无效时返回零
     */
    public float sampleAnimationPivot(int axis, boolean rotation, int physicsTick) {
        New6Dof current = joint;
        if (axis < 0 || axis > 2 || current == null || attachedConnector == null) return 0f;
        return animationPivot.get().read(current, axis, rotation, physicsTick);
    }

    /**
     * HUD 主线程及其动画求值线程按发布时的游戏刻复用枢轴读数。
     *
     * @param axis 轴号，XYZ 分别为 0～2
     * @param rotation 为 true 时读取旋转角，否则读取位移
     * @param gameTime 客户端主线程发布的游戏刻
     * @return 角度（度）或位移（米），未连接或轴号无效时返回零
     */
    public float sampleHudPivot(int axis, boolean rotation, long gameTime) {
        New6Dof current = joint;
        if (axis < 0 || axis > 2 || current == null || attachedConnector == null) return 0f;
        return hudPivot.get().read(current, axis, rotation, gameTime);
    }

    /**
     * <p>获取当前帧关节的偏移，若当前连接点未被连接到另一连接点，则返回零向量</p>
     * <p>Get the frame offset of the joint, if the connector is not connected to another connector, return the zeros</p>
     *
     * @return 当前帧关节的偏移 (meter)
     */
    public Vector3f getPivotOffset() {
        var current = joint;
        if (attachedConnector != null && current != null) {
            return current.getPivotOffset(null);
        } else return Vector3f.ZERO;
    }

    /**
     * <p>获取当前帧关节的旋转，若当前连接点未被连接到另一连接点，则返回零向量</p>
     * <p>Get the frame rotation of the joint, if the connector is not connected to another connector, return the zeros</p>
     *
     * @return 按关节当前旋转顺序分解的 XR、YR、ZR 读数（度），未连接时为零向量
     */
    public Vector3f getPivotRotation() {
        var current = joint;
        if (attachedConnector != null && current != null) {
            return current.getAngles(null).mult((float) (180f / Math.PI));
        } else return Vector3f.ZERO;
    }

    /**
     * 检查给定零件是否符合本连接点的安装要求
     *
     * @param part 要检查的待安装部件
     * @return 给定零件是否满足当前连接点安装条件
     */
    public boolean conditionCheck(AbstractPart<?> part) {
        return conditionCheck(part.type, part.variantName);
    }

    /**
     * 检查给定零件是否符合本连接点的安装要求
     *
     * @param partType 要检查的待安装部件的类型
     * @param variant  要检查的待安装部件的变体类型
     * @return 给定零件是否满足当前连接点安装条件
     */
    public boolean conditionCheck(AbstractPartType partType, String variant) {
        if (!this.hasPart()) {
            return attr.conditionCheck(partType, variant);
        } else return false;
    }

    /**
     * 检查该连接点是否安装了零件
     *
     * @return 检查结果
     */
    public boolean hasPart() {
        return this.attachedConnector != null;
    }

    /** 主线程入口。提交物理任务，在连接两端刚体均已挂入后建立关节或空闲挂点。 */
    public void addToLevel() {
        var assembly = subPart.part.assembly;
        var peer = attachedConnector;
        boolean liveEdit = !subPart.level.isClientSide() && assembly instanceof VehicleCore vehicle
                && ObjectManager.isVehicleRegistered(vehicle);
        subPart.getPhysicsLevel().submitImmediateTask(liveEdit ? PPhase.ALL : PPhase.PRE, () -> {
            if (liveEdit && (subPart.part.assembly != assembly || attachedConnector != peer
                    || !ObjectManager.canInteractWithObject(subPart))) return null;
            attachToWorld();
            return null;
        });
    }

    /**
     * 物理线程。挂入已有连接约束或空闲挂点，不修改连接配对。
     * 约束两端必须已经挂入；批量挂入时由后挂入的那一端补齐共享约束。
     */
    public void attachToWorld() {
        if (subPart.isRemoved() || !subPart.body.isInWorld()) return;
        var connection = joint;
        if (hasPart() && connection != null && connection.getPhysicsSpace() == null
                && connection.getBodyA().isInWorld() && connection.getBodyB().isInWorld()
                && !getPhysicsLevel().getMcLevel().isClientSide()) {
            getPhysicsLevel().getWorld().addJoint(connection);
        }
        updateAttachPointBody();
    }

    /**
     * 物理线程。摘除连接约束及空闲挂点，保留原约束、连接配对和挂点的归属。
     */
    public void detachFromWorld() {
        var connection = joint;
        var world = getPhysicsLevel().getWorld();
        if (connection != null && world.contains(connection)) world.removeJoint(connection);
        var point = body;
        if (point != null) world.detachBody(point);
    }

    public void destroy() {
        detach(true);
        if (subPart.part.getLevel().isClientSide())
            VisualEffectHelper.attachPoints.remove(this);
        getPhysicsLevel().submitImmediateTask(PPhase.ALL, () -> {
            removeAttachPointBody();
            return null;
        });
    }

    /**
     * 主线程：终止连接关系，并在整车刚体摘除前清理本端关节和选取框。
     * @param cleanup 整车物理清理批次，供物理线程执行
     */
    public void destroyInBatch(List<Runnable> cleanup) {
        detach(true, cleanup);
        if (subPart.level.isClientSide()) VisualEffectHelper.attachPoints.remove(this);
        cleanup.add(this::removeAttachPointBody);
    }

    /**
     * 移除本连接点自己创建、已经没有任何配对引用的关节。
     *
     * <p>只用于稳定边界的巡检收尾：{@link #joint} 只在 {@link #attachJoint} 里被本连接点写入，
     * 因此它不可能指向铰链等别人的约束。正常解扣走 {@link #detach(boolean)}。</p>
     */
    public void discardOrphanJoint() {
        New6Dof orphan = this.joint;
        this.joint = null;
        if (orphan == null) return;
        getPhysicsLevel().submitImmediateTask(PPhase.ALL, () -> {
            if (orphan.getPhysicsSpace() != null) getPhysicsLevel().getWorld().removeJoint(orphan);
            return null;
        });
    }

    @Override
    public void onSyncedDataUpdated(@NotNull List<SynchedEntityData.DataValue<?>> newData) {
    }

    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> dataAccessor) {
    }

    protected void defineSyncedData(SynchedEntityData.Builder builder) {
    }

    public void loadData(CompoundTag data) {
        //加载连接点完整度（按比例持久化；旧数据缺失该键时视为满完整度）
        float ratio = data.contains(TAG_INTEGRITY_RATIO) ? data.getFloat(TAG_INTEGRITY_RATIO) : 1f;
        setIntegrityInternal(Math.clamp(ratio, 0f, 1f) * getBasicIntegrity());
    }

    public CompoundTag saveData(CompoundTag data) {
        //保存连接点完整度比例，避免内容包调整完整度上限后存档数值失真
        float basicIntegrity = getBasicIntegrity();
        data.putFloat(TAG_INTEGRITY_RATIO, basicIntegrity > 0f
                ? Math.clamp(getIntegrity() / basicIntegrity, 0f, 1f)
                : 1f);
        return data;
    }

    private void setIntegrityInternal(float integrity) {
        getSynchedData().set(DATA_INTEGRITY_ID, integrity);
    }

    public float getIntegrity() {
        return getSynchedData().get(DATA_INTEGRITY_ID);
    }

    public float getBasicIntegrity() {
        return attr.getIntegrity();
    }

    @NotNull
    @Override
    public PhysicsLevel getPhysicsLevel() {
        return subPart.getPhysicsLevel();
    }

    /**
     * 主线程每 tick 一次：把已有选取框的位姿摆到子零件的呈现位姿上。
     *
     * <p>位姿源是 {@code subPart.body}：客户端那个刚体是运动学镜像，由
     * {@link io.github.sweetzonzi.machine_max.common.mech.DestroyableRigidObject#onPresentationPoseAdvanced()}
     * 每客户端 tick 写成呈现位姿，因此选取框与模型同一条时间轴；服务端它则是模拟中的刚体本身。
     *
     * <p><b>为什么不在物理线程的 {@link #updateAttachPointBody()} 里顺手写</b>：那一步发生在
     * {@code PhysicsLevel#requestStep} 的 {@code stateOf(...)} 快照之后，于是这个刚体的
     * Spark 状态永远比子零件的刚体晚一 tick——渲染出来的选取框（以及它的调试框）因此落后模型。
     * 本方法的调用点在 {@code SubPart#preTick()}（{@code LevelTickEvent.Pre} HIGHEST），
     * 早于 HIGH 的那次快照，同一 tick 就能被渲染读到。
     *
     * <p>创建与移除仍留在物理线程（{@link #updateAttachPointBody()}）：那两步要动物理世界的
     * 对象表，不属于主线程。这里只写已存在刚体的位姿，重复写同一个值是无害的。
     *
     * <p><b>调用线程：</b>主线程（服务端与客户端）。
     */
    public void preTickAttachPose() {
        var point = body;
        if (point == null || internal || subPart.isRemoved() || !subPart.body.isInWorld()) return;
        if (hasPart()) return;
        var position = MMMath.relPointWorldPos(offsetFromMassCenter.getTranslation(), subPart.body);
        var rotation = subPart.body.getPhysicsRotation(null).mult(offsetFromMassCenter.getRotation());
        point.setPhysicsLocation(position);
        point.setPhysicsRotation(rotation);
    }

    /** 物理线程。空闲外部端点随子部件移动，拆下配对后恢复选取框。 */
    private void updateAttachPointBody() {
        // 物理步可能还持有填孔前的表，过期端点不能重新挂入选取体。
        if (subPart.getConnector(name) != this) return;
        if (internal || subPart.isRemoved() || !subPart.body.isInWorld()) return;
        if (hasPart()) {
            removeAttachPointBody();
            return;
        }
        var position = MMMath.relPointWorldPos(offsetFromMassCenter.getTranslation(), subPart.body);
        var rotation = subPart.body.getPhysicsRotation(null).mult(offsetFromMassCenter.getRotation());
        var point = body;
        if (point == null) {
            createAttachPointBody(position, rotation);
        } else {
            point.setPhysicsLocation(position);
            point.setPhysicsRotation(rotation);
            if (!point.isInWorld()) getPhysicsLevel().getWorld().attachBody(point);
        }
    }

    /** 物理线程。仅为已入世子部件的空闲外部端点创建选取框。 */
    private void createAttachPointBody(Vector3f position, Quaternion rotation) {
        var point = new PhysicsRigidBody(shape, PhysicsBody.massForStatic);
        PhysicsBodyExtensionKt.setOwner(point, this);
        point.setProtectGravity(true);
        point.setGravity(Vector3f.ZERO);
        point.setKinematic(true);
        point.setContactResponse(false);
        point.setCollisionGroup(CollisionGroups.TRIGGER);
        point.setCollideWithGroups(CollisionGroups.NONE);
        point.setPhysicsLocation(position);
        point.setPhysicsRotation(rotation);
        body = point;
        getPhysicsLevel().getWorld().attachBody(point);
    }

    /** 物理线程。撤销选取框及其宿主引用。 */
    private void removeAttachPointBody() {
        var point = body;
        if (point == null) return;
        body = null;
        PhysicsBodyExtensionKt.setOwner(point, null);
        if (point.isInWorld()) getPhysicsLevel().getWorld().removeCollisionObject(point);
    }
}
