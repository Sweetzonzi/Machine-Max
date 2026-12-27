package io.github.sweetzonzi.machine_max.common.mech.part;

import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.*;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;

import cn.solarmoon.spark_core.animation.AnimResourceKey;
import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.anim.AnimGroups;
import cn.solarmoon.spark_core.animation.anim.AnimLayer;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.origin.Loop;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.molang.SparkMolangContext;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bounding.BoundingBox;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalBus;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalSlotKey;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.SubPartAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.ConnectorAlignmentHelper;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;

import io.github.sweetzonzi.machine_max.common.mech.part.data.SubPartData;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.InteractBox;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.util.TextUtil;
import io.github.sweetzonzi.machine_max.util.data.PosRotVelVel;
import jme3utilities.math.MyMath;
import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 部件实例的公共机械与动画基础。
 *
 * <p>一个部件拥有一组 {@link SubPart}、连接器、子系统以及一套模型、动画和 MoLang 上下文。
 * 材料进度、工作许可、维修上限及伤害折算由具体种类实现；装配体决定是否接受该种类以及是否创建
 * MM 子零件代理实体。公共基础不假设实例一定属于载具。</p>
 * <p><b>构造顺序：</b>基类构造器只保存公共字段；子类先初始化自身状态，按需绑定查询上下文，
 * 再调用一次 {@link #initializeStructure()}，恢复路径随后调用 {@link #restoreState(AbstractPartData, PartRestoreMode)}。
 * 结构构造会查询虚方法提供的耐久和工作策略，因此不能提前到子类字段初始化之前。</p>
 * <p><b>线程约定：</b>入世前的独占构造阶段可以直接设置刚体；入世后的刚体变更须在物理线程执行。
 * 宿主在主线程驱动 {@link #onTick()} 发布姿态，在物理线程驱动 {@link #onPrePhysicsTick()} 混合动画，
 * 每个相位只驱动一次。并发映射只保护其自身操作，不使整个部件状态成为线程安全事务。</p>
 *
 * @param <T> 本种类的静态定义类型
 */
@Getter
public abstract class AbstractPart<T extends AbstractPartType> implements IAnimatable<AbstractPart<?>>, ISignalBus {
    // 身份、归属与公共运行状态
    /**
     * 所属的装配体（VehicleCore、MechUnit 等）
     */
    public volatile IPartAssembly assembly;
    public String name;
    public final T type;
    public final Level level;
    public final String variantName;
    public final VariantAttr variant;
    public final UUID uuid;
    public SubPart rootSubPart;
    /**
     * 构造路径授予的撬棍拆卸权限，整个实例生命周期固定；不从定义或存档读取。
     * <p>权限只约束撬棍交互，不阻止伤害销毁或宿主主动拆离。</p>
     */
    public final boolean crowbarRemovable;
    public float totalMass;
    /**
     * 剩余摧毁倒计时，单位为 tick；仅在服务端推进，客户端读取根子零件的网络镜像。
     */
    protected int destroyTime;
    /**
     * 是否已经进入摧毁倒计时；首次进入时写初值并播放一次部件摧毁音效。
     */
    protected boolean destroyCountdownStarted;
    // 部件模型、动画、纹理与 MoLang 上下文
    public ModelController modelController;
    public AnimController animController;
    /** 变体选定的动画集键；{@code null} 表示本部件没有动画集。变体固定，构造期一次算定。 */
    private final AnimResourceKey animationSetKey;
    /** 变体选定的控制器集键；两个键各自独立解析，控制器集不从动画集推导。 */
    private final AnimResourceKey controllerSetKey;
    /**
     * 客户端自动播放的常驻片段：片段名 → 本部件自己启动的实例。
     * <p>本表是这些实例的唯一持有者，退出只经 {@link #autoPlayLoopAnimations()}；片段对象换了或
     * 片段不再归本方法播放时才退出。</p>
     */
    private final Map<String, AnimInstance> autoLoopInstances = new HashMap<>();
    /** {@link #autoLoopInstances} 建实例时所用的动画集；当前动画集与此不同即说明旧实例引用的片段已作废。 */
    private OAnimationSet autoLoopSet;
    /** 本部件是否因为存在被占用座椅而临时置位了 {@code animController.requireFullPose}。 */
    private boolean seatRequiredFullPose;
    /** 无约束子零件告警是否已发过；载具随区块反复入世时不重复刷日志。 */
    private boolean unconstrainedWarned;
    /** AbstractPart 级 Molang 求值上下文（同时供动画、HitBox 条件与 HUD 使用） */
    private MechMolangContext molangContext;
    /** 当前使用的纹理索引（用于切换纹理） */
    public String textureName;
    /** 服务端权威的连续做旧进度；客户端只在显示档位变化时接收更新。 */
    @Getter
    private float staleness;
    @Getter(AccessLevel.NONE)
    private boolean stalenessDirty;
    /** 部件级信号存储，同时作为 Molang 变量表（{@link #getVariables()}） */
    public final ConcurrentMap<String, Object> signalStorage = new ConcurrentHashMap<>();
    public final ConcurrentMap<SignalSlotKey, SignalChannel> signalInputChannels = new ConcurrentHashMap<>();
    /** 本部件的 local 总线订阅集合；构造期登记、子零件销毁期移除，与物理归属相互独立 */
    private final Set<ISignalReceiver> localSubscribers = ConcurrentHashMap.newKeySet();
    // 子零件、连接器与子系统索引
    /**
     * 子零件表。迭代序 = 内容包声明序（构造期写定），`createSubParts` 按定义顺序填充，
     * 因此"第几个子零件"、"子系统 tick 顺序"与座位枚举都可依赖这个序。
     */
    public final Map<String, SubPart> subParts = LinkedHashMap.newLinkedHashMap(1);
    public final Map<Pair<String, String>, AbstractConnector> externalConnectors = new ConcurrentHashMap<>();
    public final Map<Pair<String, String>, AbstractConnector> allConnectors = new ConcurrentHashMap<>();

    /**
     * 在本部件全域按名查子系统，遍历序 = 子零件声明序。
     * <p>名字在 Part 内唯一（解码期 {@code VariantAttr#validateUniqueNames} 保证），命中即返回，
     * 不保留常驻索引：解析只发生在建首跳表与 MoLang 查询，现场遍历的成本可以忽略。</p>
     *
     * @param name 子系统名
     * @return 本部件内该名字的子系统；不存在时返回 {@code null}
     */
    @Nullable
    public AbstractSubsystem findSubsystem(String name) {
        for (SubPart subPart : subParts.values()) {
            AbstractSubsystem subsystem = subPart.findOwnSubsystem(name);
            if (subsystem != null) return subsystem;
        }
        return null;
    }

    /**
     * 收集本部件内全部关联到指定子系统的命中箱。
     *
     * <p>命中箱的几何属于它自己的 SubPart，关联的子系统可以安装在同一变体的任意 SubPart 上，
     * 因此按子系统反查必须遍历整个 Part。返回顺序先按子零件声明序、同一子零件内按命中箱键排序，
     * 多块取平均或逐一处理时结果稳定。需要局部语义或热路径按名取箱时使用
     * {@link SubPart#findHitBox(AbstractSubsystem, String)}。</p>
     *
     * @param subsystem 关联的子系统实例，按对象身份比较
     * @return 不可变列表；没有关联命中箱时为空
     */
    public List<HitBox> findHitBoxes(AbstractSubsystem subsystem) {
        List<HitBox> boxes = new ArrayList<>();
        for (SubPart subPart : subParts.values()) {
            boxes.addAll(sortedHitBoxes(subPart, subsystem));
        }
        return List.copyOf(boxes);
    }

    /**
     * 收集本部件全部子零件的命中箱，顺序先按子零件声明序、同一子零件内按命中箱键排序。
     *
     * <p>发射器自排、维修标注等需要遍历整个零件几何的调用方使用本方法；只关心某一个子零件
     * 命中箱的调用方直接读该子零件的 {@code hitBoxes}。</p>
     *
     * @return 不可变列表；部件没有命中箱时为空
     */
    public List<HitBox> allHitBoxes() {
        List<HitBox> boxes = new ArrayList<>();
        for (SubPart subPart : subParts.values()) {
            boxes.addAll(sortedHitBoxes(subPart, null));
        }
        return List.copyOf(boxes);
    }

    /** 单个子零件的命中箱按骨骼键排序；{@code subsystem} 非空时只收关联到它的箱。 */
    private static List<HitBox> sortedHitBoxes(SubPart subPart, @Nullable AbstractSubsystem subsystem) {
        List<HitBox> boxes = new ArrayList<>();
        for (HitBox box : subPart.hitBoxes.values()) {
            if (subsystem != null && box.getSubsystem() != subsystem) continue;
            boxes.add(box);
        }
        boxes.sort(Comparator.comparing(HitBox::getHitBoxKey));
        return boxes;
    }

    /**
     * 在本部件全域按名查连接点，遍历序 = 子零件声明序 → 连接点声明序。
     *
     * @param name 连接点名
     * @return 本部件内该名字的连接点；不存在时返回 {@code null}
     */
    @Nullable
    public AbstractConnector findConnector(String name) {
        for (SubPart subPart : subParts.values()) {
            AbstractConnector connector = subPart.getConnector(name);
            if (connector != null) return connector;
        }
        return null;
    }

    /**
     * 在本部件全域按名查交互区，遍历序 = 子零件声明序。
     *
     * @param name 交互区名
     * @return 本部件内该名字的交互区；不存在时返回 {@code null}
     */
    @Nullable
    public InteractBox findInteractBox(String name) {
        for (SubPart subPart : subParts.values()) {
            if (subPart.interactBoxes == null) continue;
            InteractBox interactBox = subPart.interactBoxes.get(name);
            if (interactBox != null) return interactBox;
        }
        return null;
    }

    /**
     * 绑定当前定义、变体、身份和实例权限，建立默认 MoLang 上下文。
     *
     * <p>此时尚未创建模型控制器、子零件或连接器；子类必须在自身字段初始化后显式构造结构。</p>
     *
     * @param type 当前逻辑端已发布的定义，过期引用会被拒绝
     * @param variantName 变体名；{@code null} 使用 {@code default}
     * @param level 所在世界
     * @param uuid 本实例身份；新建路径随机生成，恢复路径使用存档 UUID
     * @param name 本实例显示名称
     * @param context 构造路径授予的权限
     */
    protected AbstractPart(T type, String variantName, Level level, UUID uuid, String name,
                           PartCreationContext context) {
        this.type = PartDefinitions.requireCurrent(level.isClientSide(), Objects.requireNonNull(type));
        this.variantName = variantName == null ? "default" : variantName;
        this.variant = Objects.requireNonNull(type.getVariant(this.variantName), "Unknown variant: " + this.variantName);
        this.level = level;
        this.uuid = uuid;
        this.name = name;
        this.crowbarRemovable = context.crowbarRemovable();
        this.molangContext = new MechMolangContext(this);
        this.textureName = variant.getTextures().keySet().iterator().next();
        this.animationSetKey = variant.hasAnimationSet()
                ? new AnimResourceKey("part", variant.getAnimationSet()) : null;
        this.controllerSetKey = VariantAttr.EMPTY_ANIM.equals(variant.getControllerSet())
                ? null : new AnimResourceKey("part", variant.getControllerSet());
    }

    /**
     * 在子类字段就绪后构造一次模型、动画、子零件及内部连接。
     *
     * <p>只能在尚未入世的独占构造阶段调用。子零件创建期间可能读取种类提供的虚方法，
     * 因此本方法不能由基类构造器提前执行。创建过程中发生运行时异常或错误时，会清理已记录的子零件后重抛。</p>
     *
     * @throws IllegalStateException 模型控制器已经初始化时抛出
     */
    protected final void initializeStructure() {
        if (modelController != null) throw new IllegalStateException("Structure already initialized");
        try {
            modelController = new ModelController(this);
            animController = new AnimController(this);
            modelController.setModel(new ModelIndex("part", variant.getModel()));
            modelController.setTextureLocation(variant.getTexture(textureName));
            rootSubPart = createSubParts(variant.getSubParts());
            updateMass();
        } catch (RuntimeException | Error failure) {
            abortConstruction();
            throw failure;
        }
    }

    /**
     * 在结构构造前绑定扩展查询上下文。
     *
     * <p>命中框等表达式在结构构造时取得上下文，子类必须先完成所需字段初始化，再绑定上下文，
     * 最后调用 {@link #initializeStructure()}。本方法不负责把基类默认上下文中的值迁移到新上下文。</p>
     *
     * @param context 面向当前部件的非空查询上下文
     * @throws IllegalStateException 子零件结构已经开始建立时抛出
     */
    protected final void bindMolangContext(MechMolangContext context) {
        if (rootSubPart != null || !subParts.isEmpty()) throw new IllegalStateException("Structure already initialized");
        molangContext = Objects.requireNonNull(context);
    }

    /**
     * 向已经构造的结构应用公共存档状态；仅在刚体尚未入世时调用。
     *
     * <p>两种模式均恢复子零件位姿、速度及客户端同步 ID，缺少存档的子零件会执行销毁流程。
     * 完整模式还恢复有效涂装、耐久、连接点 NBT 与子系统 NBT；骨架模式保留新建时的默认运行状态。
     * 普通部件的制造与材料进度由子类构造器单独按模式处理。</p>
     * <p>NBT 先复制后加载，不改变输入 DTO。独立耐久逐子零件恢复；共享耐久在全部加载后统一按比例写入，
     * 避免逐个子零件覆盖同一耐久池。调用失败后的清理由具体构造器负责。</p>
     *
     * @param data 已通过工厂预检的存档
     * @param mode 显式恢复策略；调用者必须保证非空
     */
    protected final void restoreState(AbstractPartData data, PartRestoreMode mode) {
        staleness = mode == PartRestoreMode.FULL_STATE ? PartStaleness.requireValid(data.staleness) : 0f;
        if (mode == PartRestoreMode.FULL_STATE && variant.getTextures().containsKey(data.textureName)) {
            textureName = data.textureName;
            modelController.setTextureLocation(variant.getTexture(textureName));
        }
        //遍历零件，录入基本数据
        for (Map.Entry<String, SubPart> entry : subParts.entrySet()) {
            String subPartName = entry.getKey();
            SubPart subPart = entry.getValue();
            if (data.subParts.containsKey(subPartName)) {
                SubPartData subPartData = data.subParts.get(subPartName);
                // 骨架与完整恢复都先构造孔位，后续按名解析完整度和配对。
                subPartData.customConnectors.forEach(subPart::addCustomConnector);
                if (level.isClientSide()) subPart.setId(subPartData.id);//仅客户端接收应用服务端发送的id
                PosRotVelVel posRotVelVel = subPartData.posRotVelVel;
                subPart.setPosition(posRotVelVel.position());
                subPart.setRotation(SparkMathKt.toBQuaternion(posRotVelVel.rotation()));
                subPart.setLinearVelocity(posRotVelVel.linearVel());
                subPart.setAngularVelocity(posRotVelVel.angularVel());
                subPart.transform = posRotVelVel.toTransform();
                subPart.oldTransform = posRotVelVel.toTransform();
                subPart.body.setPhysicsLocation(posRotVelVel.position());
                subPart.body.setPhysicsRotation(SparkMathKt.toBQuaternion(posRotVelVel.rotation()));
                subPart.body.setLinearVelocity(posRotVelVel.linearVel());
                subPart.body.setAngularVelocity(posRotVelVel.angularVel());
                PhysicsBodyExtensionKt.stateOf(subPart.body).setTransform(posRotVelVel.toTransform());
                PhysicsBodyExtensionKt.stateOf(subPart.body).setLastTransform(posRotVelVel.toTransform());
            } else {
                subPart.destroy();
            }
        }
        if (mode == PartRestoreMode.FULL_STATE) {
            //加载子系统储存的数据
            for (Map.Entry<String, SubPartData> entry : data.subParts.entrySet()) {
                SubPart subPart = subParts.get(entry.getKey());
                if (subPart == null) continue;
                // 共享耐久的部件在循环结束后按 AbstractPart 级比例统一恢复，避免逐个写入相互覆盖
                if (!type.shareDurability) {
                    subPart.setDurability(entry.getValue().durabilityRatio * subPart.getMaxDurability());
                }
                for (Map.Entry<String, CompoundTag> connectorData : entry.getValue().connectorData.entrySet()) {
                    String connectorName = connectorData.getKey();
                    CompoundTag connectorTagData = connectorData.getValue();
                    AbstractConnector connector = subPart.getConnector(connectorName);
                    if (connector != null)
                        connector.loadData(connectorTagData.copy());
                }
                for (Map.Entry<String, CompoundTag> subsystemData : entry.getValue().subsystemData.entrySet()) {
                    String subSystemName = subsystemData.getKey();
                    CompoundTag subsystemTagData = subsystemData.getValue();
                    AbstractSubsystem subsystem = subPart.findOwnSubsystem(subSystemName);
                    if (subsystem != null)
                        subsystem.loadData(subsystemTagData.copy());
                }
            }
            // 共享耐久：按 AbstractPart 级比例一次性写入全部 SubPart
            if (type.shareDurability) {
                setSharedDurability(data.sharedDurabilityRatio * getSharedMaxDurability());
            }
        }
    }

    /**
     * 导出本种类的动态存档，返回值必须匹配注册的存档类和 Codec。
     * <p>调用者负责安排一致的存档阶段；实现不得把构造权限当作可从存档恢复的状态。</p>
     */
    public abstract AbstractPartData save();
    /**
     * 判断当前实例是否允许子系统工作。
     * <p>由子系统工作判据读取，适合表达组装进度、身体状态等种类规则，不应在查询中改变状态。</p>
     */
    public abstract boolean permitsSubsystemWork();
    /**
     * 返回写入耐久时相对于设计上限的许可比例。
     * <p>子零件原始耐久和共享耐久写入均使用此值钳制上限；具体种类应返回非负、有限的比例。</p>
     */
    public abstract float durabilityLimitRatio();
    /**
     * 返回维修目标相对于设计耐久上限的最大比例。
     * <p>它决定本次维修最多能恢复到哪里，与所有耐久写入均受约束的 {@link #durabilityLimitRatio()} 分开。
     * 材料进度可以限制维修，但不必成为其他种类的公共状态。</p>
     */
    public abstract float repairLimitRatio();
    /**
     * 判断 MM 子零件维修入口能否作用于本部件；拒绝时也跳过子系统维修和连接点加固。
     */
    public abstract boolean permitsRepair();
    /**
     * 把子零件本次结算伤害折算为上报装配体的数值，不在此直接扣除装配体 HP。
     *
     * @param amount 本次经过零件伤害处理后的有效伤害量
     * @param remaining 本次扣除前的剩余耐久，用于区分可吸收部分与溢出部分
     * @param destroyed 结算时子零件是否已处于摧毁状态
     * @return 向装配体上报的非负伤害量；返回零表示本次不传递
     */
    public abstract float assemblyDamage(float amount, float remaining, boolean destroyed);
    /**
     * 判断本部件是否使用折减重力；公共基础默认不使用，具体种类提供自身状态位。
     * <p>该查询本身不修改刚体，由 {@link #applyGravity()} 统一写入。</p>
     */
    public boolean usesReducedGravity() {
        return false;
    }

    /**
     * 把当前应得的重力写入全部子零件，并让未折减重力的刚体重回激活状态。
     *
     * <p>重力等于物理空间世界重力乘类型定义的重力倍率，再乘状态折减系数（需要折减时为 0.1）。
     * 倍率不钳制数值区间，0 为失重，大于 1 放大重力。子零件在构造时关闭了世界重力来源
     * （{@code setProtectGravity(true)}），因此每个分支都必须显式写入，不存在「不写」的路径。
     * 构造期（尚未入世）可直接调用；入世后的调用必须经 {@link #submitGravityUpdate()} 提交到物理线程。</p>
     */
    public final void applyGravity() {
        boolean reduced = usesReducedGravity();
        float scale = type.getGravityFactor() * (reduced ? 0.1f : 1f);
        for (SubPart subPart : subParts.values()) {
            subPart.body.setGravity(SparkLevel.getPhysicsLevel(level).getWorld().getGravity(null).mult(scale));
            if (!reduced) subPart.body.activate();
        }
    }

    /**
     * 在 PRE 物理阶段应用一次重力更新，并顺带刷新设计质量。
     * <p>按部件 UUID 合并同一阶段的多次请求，因此子零件可以各自盲目提交。</p>
     */
    public final void submitGravityUpdate() {
        SparkLevel.getPhysicsLevel(level).submitDeduplicatedTask("applyGravity_" + uuid, PPhase.PRE, () -> {
            applyGravity();
            updateMass();
            return null;
        });
    }

    /**
     * 判断本部件是否已摧毁，即全部子零件都已摧毁。
     * <p>子零件被逐个打掉时部件仍然存活；空子零件集合返回 {@code false}，避免构造期空表被读成已摧毁。</p>
     */
    public boolean isDestroyed() {
        return allSubPartsDestroyed();
    }

    /**
     * 判断是否全部子零件都已摧毁；空集合返回 {@code false}。
     */
    public boolean allSubPartsDestroyed() {
        if (subParts.isEmpty()) return false;
        for (SubPart subPart : subParts.values()) {
            if (!subPart.isDestroyed()) return false;
        }
        return true;
    }

    /**
     * 返回剩余摧毁倒计时，单位为 tick。
     * <p>服务端返回权威字段；客户端不推进计时，读取根子零件上的网络镜像，两者由同一套写入保持相等。</p>
     */
    public int getDestroyTime() {
        if (level.isClientSide()) return rootSubPart == null ? 0 : rootSubPart.getDestroyTime();
        return destroyTime;
    }

    /**
     * 汇总全部子零件对共享耐久上限的贡献，作为摧毁倒计时初值的设计上限。
     * <p>共享耐久的部件下该值等于 {@link #getSharedMaxDurability()}；非共享耐久的部件同样有确定口径。</p>
     */
    public float getTotalMaxDurability() {
        float total = 0f;
        for (SubPart subPart : subParts.values()) {
            total += subPart.getSharedMaxDurability();
        }
        return total;
    }

    /**
     * 按设计耐久上限换算摧毁倒计时初值，不低于配置的最小 tick 数。
     */
    protected int getInitialDestroyTicks() {
        int ticksByDurability = Math.round(getTotalMaxDurability() * MMServerConfig.getSubPartDestroyTicksPerDurability());
        return Math.max(ticksByDurability, MMServerConfig.getSubPartDestroyMinTicks());
    }

    /**
     * 服务端每 tick 推进摧毁倒计时（主线程，由装配体在部件循环里调用）。
     *
     * <p>首次调用只写入初值、播放一次音效并把剩余时间镜像给全部子零件，当 tick 不扣减；此后每 tick 减一。
     * 本方法不负责移除部件：归零后由装配体决定何时把它摘出拓扑。</p>
     */
    public void tickDestroyState() {
        if (level.isClientSide() || !isDestroyed()) return;
        if (!destroyCountdownStarted) {
            startDestroyCountdown();
            return;
        }
        if (destroyTime > 0) destroyTime--;
        mirrorDestroyTime();
    }

    /**
     * 服务端启动摧毁倒计时：写初值、播一次部件摧毁音效并把剩余时间镜像给全部子零件。
     * <p>已启动或未摧毁时不做任何事。在部件刚被整件标记摧毁的同一 tick 调用，可让首个同步包就带上倒计时。</p>
     */
    public void startDestroyCountdown() {
        if (level.isClientSide() || destroyCountdownStarted || !isDestroyed()) return;
        destroyCountdownStarted = true;
        destroyTime = getInitialDestroyTicks();
        playDestroySound();
        mirrorDestroyTime();
    }

    /**
     * 服务端按追加伤害推进倒计时，但不低于全局配置的销毁倒计时下限。
     *
     * @param ticks 期望推进的 tick 数；非正值忽略
     */
    public void advanceDestroyTimer(int ticks) {
        if (level.isClientSide() || ticks <= 0 || !destroyCountdownStarted) return;
        int floor = MMServerConfig.getSubPartDestroyAdvanceFloorTicks();
        // 已在下限或以下时保持原值，避免 Math.max 把倒计时反向拉高
        if (destroyTime <= floor) return;
        destroyTime = Math.max(floor, destroyTime - ticks);
        mirrorDestroyTime();
    }

    /**
     * 把服务端权威倒计时写入全部子零件的网络镜像。
     */
    private void mirrorDestroyTime() {
        for (SubPart subPart : subParts.values()) {
            subPart.setDestroyTime(destroyTime);
        }
    }

    /**
     * 播放一次部件摧毁音效；只应由服务端倒计时启动分支调用。
     */
    private void playDestroySound() {
        if (rootSubPart == null) return;
        SoundEvent sound = SoundEvent.createFixedRangeEvent(
                ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "part.destroyed"), 64f);
        Vector3f position = rootSubPart.getPosition();
        level.playSound(null, position.x, position.y, position.z, sound, SoundSource.NEUTRAL,
                1f, 1f + 0.2f * (float) (Math.random() - 0.5f));
    }

    /**
     * 应用存档中的摧毁状态：标记全部子零件、写入剩余倒计时并镜像给子零件。
     *
     * <p>只在完整恢复路径调用，且必须在 {@link #restoreState(AbstractPartData, PartRestoreMode)} 之后，
     * 因为初值上限依赖已经写好的耐久上限；停用子系统依赖结构已经构造（子系统在结构构造期创建）。
     * 剩余值钳制到 {@code [0, getInitialDestroyTicks()]}，倒计时恰好归零时保存的存档会在载入后的第一次
     * {@link #tickDestroyState()} 里被移除。</p>
     *
     * @param destroyed 存档记录的摧毁标记
     * @param remainingTicks 存档记录的剩余 tick
     */
    protected final void applyRestoredDestroyState(boolean destroyed, int remainingTicks) {
        destroyCountdownStarted = false;
        destroyTime = 0;
        if (!destroyed) return;
        destroyCountdownStarted = true;
        destroyTime = Math.clamp(remainingTicks, 0, getInitialDestroyTicks());
        for (SubPart subPart : subParts.values()) {
            if (!subPart.isDestroyed()) subPart.setDestroyed();
            subPart.setDestroyTime(destroyTime);
        }
    }

    /**
     * 清理已创建子零件的物理与连接资源，跳过子系统正常拆离通知。
     * <p>仅用于构造失败；跳过拆离通知可避免将尚未正式投入使用的库存作为掉落返还。
     * 清理同时释放本部件的 local 订阅与两份临时信号容器，已移除对象不会被缓存引用继续通知。</p>
     */
    protected final void abortConstruction() {
        subParts.values().forEach(SubPart::abortConstruction);
        localSubscribers.clear();
        signalInputChannels.clear();
        signalStorage.clear();
    }

    /**
     * 在批量恢复中清理尚未加入物理世界的部件。
     *
     * <p>调用者须先解除装配体引用并处理自己的注册项。本方法只释放构造资源，不走正常拆卸或掉落流程。</p>
     *
     * @throws IllegalStateException 任一子零件刚体已入世时抛出，防止误用构造期清理路径
     */
    public final void discardUnattached() {
        if (subParts.values().stream().anyMatch(child -> child.body.isInWorld())) {
            throw new IllegalStateException("Cannot discard an attached part");
        }
        abortConstruction();
    }

    /**
     * 子零件伤害或维修结算后的种类回调，默认无操作。
     * <p>由主线程结算路径调用；普通部件在这里重算制造进度，其他种类可更新自身派生状态。</p>
     */
    public void onDurabilityChanged() {
    }

    /**
     * 服务端进入允许的维修分支时调用，即使实际维修量为零也可能触发；默认无操作。
     */
    public void onRepairAttempt() {
    }

    /**
     * 判断本部件是否仍处于组装形态（骨架）；公共基础默认不是，具体种类提供自身状态位。
     * <p>渲染器据此决定是否画线框，重力策略据此决定是否使用折减重力。</p>
     */
    public boolean isAssembling() {
        return false;
    }

    /**
     * 主线程每 tick 调用（由 VehicleCore 在区块加载时驱动）。
     * <p>发布共享动画姿态（唯一发布者），并在客户端自动播放循环动画。</p>
     */
    public void onTick() {
        if (!level.isClientSide() && staleness < 1f) {
            setStaleness(PartStaleness.advance(staleness, MMServerConfig.getPartFullWeatheringTicks()));
        }
        // 发布共享 pose（唯一 setChanged 调用点）
        animController.tick();
        boolean occupiedSeat = hasOccupiedSeat();
        if (level.isClientSide() || occupiedSeat) {
            autoPlayLoopAnimations();
        } else if (!autoLoopInstances.isEmpty()) {
            autoLoopInstances.values().forEach(AnimInstance::exit);
            autoLoopInstances.clear();
        }
        if (occupiedSeat && !animController.getRequireFullPose()) {
            animController.setRequireFullPose(true);
            seatRequiredFullPose = true;
        } else if (!occupiedSeat && seatRequiredFullPose) {
            animController.setRequireFullPose(false);
            seatRequiredFullPose = false;
        }
    }

    /** 检查本部件任一子零件上是否存在被占用的座椅子系统。 */
    private boolean hasOccupiedSeat() {
        for (SubPart subPart : subParts.values()) {
            for (var subsystem : subPart.ownSubsystems()) {
                if (subsystem instanceof io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem seat
                        && seat.isOccupied()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 物理线程每物理刻调用（由 VehicleCore 在区块加载时驱动）。
     * <p>推进动画时间并将骨骼混合到共享 pose。</p>
     */
    public void onPrePhysicsTick() {
        animController.physTick();
    }

    /**
     * 客户端自动播放常驻循环片段（{@code loop:true}）。
     *
     * <p><b>归属按片段名划分，与是否绑定控制器集无关：</b>被本部件控制器集任一状态的
     * {@code animations} 引用的片段归控制器，由状态进入与退出启动和结束，本方法不碰；
     * 其余 {@code loop:true} 片段一律由本方法持续播放。因此绑定了控制器集的部件照样能跑常驻片段——
     * 例如桑塔纳的 {@code parallel0}（方向盘与踏板）与六台门/盖控制器各播各的，互不影响。
     *
     * <p><b>幂等：</b>按名字记住自己启动的实例，已在播就不再进入，不会每 tick 叠一层。
     * 片段被删、改成非循环、或改由控制器引用时退出并移除；动画集整表替换（资源重载）后按新集合重建。
     *
     * <p>一次性动画由 {@link #playAnim(String)} 按名触发，不在本方法范围内。
     */
    private void autoPlayLoopAnimations() {
        OAnimationSet animSet = animController.getOriginAnimations();
        if (animSet != autoLoopSet) {
            // 资源整表替换或改绑到别的集合：旧实例手里的片段对象已作废，先全部退出再按新集合重建
            autoLoopSet = animSet;
            autoLoopInstances.values().forEach(AnimInstance::exit);
            autoLoopInstances.clear();
        }
        Map<String, OAnimation> animations = animSet.getAnimations();
        Set<String> controllerAnimations = animController.getControllerAnimations();
        // 回收不再归本方法播放的实例：片段被删、改成非循环、或改由控制器状态引用（含资源重载后同名换对象）
        autoLoopInstances.entrySet().removeIf(tracked -> {
            OAnimation target = animations.get(tracked.getKey());
            boolean stillMine = target != null
                    && target.getLoop() == Loop.TRUE
                    && !controllerAnimations.contains(tracked.getKey());
            if (!stillMine) tracked.getValue().exit();
            return !stillMine;
        });
        // 补上还没在播的：同名的片段对象换了（重载前后各一份定义）也重建
        for (Map.Entry<String, OAnimation> entry : animations.entrySet()) {
            OAnimation target = entry.getValue();
            if (target.getLoop() != Loop.TRUE || controllerAnimations.contains(entry.getKey())) continue;
            AnimInstance current = autoLoopInstances.get(entry.getKey());
            if (current != null && current.getOrigin() == target) continue;
            if (current != null) current.exit();
            AnimInstance instance = new AnimInstance(this, target);
            autoLoopInstances.put(entry.getKey(), instance);
            instance.enter();
        }
    }

    /**
     * 播放指定名称的动画（仅客户端）。
     * <p>片段取自本部件当前绑定的动画集（{@link AnimController#getOriginAnimations()}），播放于
     * {@link AnimGroups#ACTION} 动作覆盖层。</p>
     * <p><b>重触发粒度：</b>仅退出 ACTION 层中<b>同名</b>的旧实例后再进入，
     * 而非清空整层。这样同一零件上的多个事件动画（如一门机炮 + 一挺机枪共用同一 AbstractPart）
     * 只要动画名不同即可同时播放、互不打断；同名则从 0 重启。</p>
     * <p><b>用途是一次性动画</b>（开火、后座、命中反馈），片段不写 {@code loop} 即 ONCE，播完自停。
     * 常驻片段不走这里：{@code loop:true} 且未被控制器状态引用的片段已由
     * {@link #autoPlayLoopAnimations()} 常驻播放，在这里再触发一次只会在 ACTION 层多出一份；
     * 被控制器状态引用的片段由状态进入与退出负责启停。</p>
     *
     * @param animName 动画名（对应绑定动画集里的键）
     */
    public void playAnim(String animName) {
        if (!level.isClientSide()) return;
        OAnimationSet set = animController.getOriginAnimations();
        OAnimation target = set.getAnimation(animName);
        if (target == null) {
            MachineMax.LOGGER.warn("[AbstractPart {}-{}] 未找到动画 {}", name, uuid, animName);
            return;
        }
        // 按名精确退出：只打断同一动画的旧实例，保留同层其他事件动画
        AnimLayer layer = animController.getLayers().get(AnimGroups.ACTION);
        if (layer != null) {
            // 与 Spark 对动画集合的增删共用锁，退出回调放在锁外。
            var animations = layer.getAnimations();
            List<AnimInstance> snapshot;
            synchronized (animations) {
                snapshot = new ArrayList<>(animations);
            }
            for (AnimInstance old : snapshot) {
                if (old.getOrigin() == target) old.exit();
            }
        }
        AnimInstance instance = new AnimInstance(this, target);
        instance.setGroup(AnimGroups.ACTION);
        // 事件动画（开火/后座）需要即时响应：AnimInstance 默认 inTransitionTime = 0.15s，
        // 权重从 0 线性爬升会导致后坐位移缓慢淡入，高射速重触发时永远爬不满权重。
        // 置 0 使实例进入后第一个物理子步即达满权重。
        instance.setInTransitionTime(0f);
        instance.enter();
    }

    /**
     * 服务端交互向本部件动画状态机投递一次性事件。
     * <p>这与信号总线的 {@link #broadcast(String, Object, ISignalSender)} 分开，避免普通持续信号
     * 每次广播时都被误认为一次玩家交互。</p>
     */
    public void triggerInteractionEvent(String eventName) {
        animController.triggerEvent(eventName);
    }

    /**
     * 判断本零件的动画集中是否存在指定名称的动画（不产生日志）。
     * <p>供高频事件触发方在进入前校验，避免动画缺失时按射速刷屏告警。</p>
     *
     * @param animName 动画名
     * @return true 表示动画存在
     */
    public boolean hasAnim(String animName) {
        return animController.getOriginAnimations().hasAnimation(animName);
    }

    /**
     * 应用指定纹理（纯本地状态变更，不广播；广播由调用方负责）。
     *
     * @param name 纹理名
     */
    public void applyTexture(String name) {
        if (variant.getTextures().size() == 1) return;
        this.textureName = name;
        this.getModelController().setTextureLocation(variant.getTexture(name));
    }

    /** 更新连续做旧进度，服务端仅在显示档位变化时标记根子件的做旧字段。 */
    public void setStaleness(float staleness) {
        int previousStage = PartStaleness.stage(this.staleness);
        this.staleness = PartStaleness.clamp(staleness);
        if (!level.isClientSide() && previousStage != PartStaleness.stage(this.staleness)) {
            stalenessDirty = true;
        }
    }

    /** 服务端主线程收集整组增量时读取并清空做旧标记。单个观察者的快照直接读取当前值。 */
    public boolean consumeStalenessDirty() {
        boolean dirty = stalenessDirty;
        stalenessDirty = false;
        return dirty;
    }

    /**
     * 物理步结束后的扩展钩子；公共基础默认无操作，由装配体按物理生命周期调用。
     */
    public void onPostPhysicsTick() {
    }

    /**
     * 汇总所有子零件当前持有的子系统，返回独立的去重集合。
     *
     * <p>顺序是装配数据的一部分：先按 {@link #subParts} 的声明序，同一子零件内按子系统安装序展开。
     * 汇总结果用 {@link LinkedHashSet} 承载该顺序并保留 Set 的去重语义，因此装配体按本集合的
     * 迭代序注册子系统时，执行序由安装／声明序决定，而不由哈希决定。</p>
     *
     * @return 集合结构与内部索引分离；其中的子系统对象仍为运行时实例
     */
    public Set<AbstractSubsystem> getAllSubsystems() {
        LinkedHashSet<AbstractSubsystem> subsystems = LinkedHashSet.newLinkedHashSet(subParts.size());
        for (SubPart subPart : subParts.values()) {
            subsystems.addAll(subPart.ownSubsystems());
        }
        return subsystems;
    }

    /**
     * 汇总各子零件对共享耐久上限的贡献；未启用共享耐久或没有子零件时返回零。
     */
    public float getSharedMaxDurability() {
        float result = 0;
        if (type.shareDurability && !subParts.isEmpty()) {
            for (SubPart subPart : subParts.values()) {
                result += subPart.getSharedMaxDurability();
            }
        }
        return result;
    }

    /**
     * <p>获取共享耐久值。</p>
     * <p>共享耐久语义：同一部件下所有 SubPart 共用同一个耐久值，上限为各 SubPart 耐久上限之和；
     * 该值以任意一个 SubPart 的原始耐久值为权威来源，其余 SubPart 由
     * {@link #setSharedDurability(float)} 同步写入。</p>
     *
     * @return 共享耐久值；非共享部件返回 0
     */
    public float getSharedDurability() {
        if (!type.shareDurability || subParts.isEmpty()) return 0f;
        return subParts.values().iterator().next().getRawDurability();
    }

    /**
     * <p>设置共享耐久值：写入本部件全部 SubPart 的原始耐久值。</p>
     * <p>统一钳制到 [0, 共享上限 × 类型提供的耐久许可比例]，与
     * {@link SubPart#setRawDurability(float)} 的钳制口径保持一致。</p>
     *
     * @param durability 目标共享耐久值
     */
    public void setSharedDurability(float durability) {
        if (!type.shareDurability || subParts.isEmpty()) return;
        float cap = getSharedMaxDurability() * durabilityLimitRatio();
        float value = Math.clamp(durability, 0f, cap);
        for (SubPart subPart : subParts.values()) {
            subPart.setRawDurability(value);
        }
    }


    /**
     * 按定位器构造连接器，填充子零件表、部件全量表与外部表。
     * <p>缺少配置要求的定位器时立即抛出异常，由结构构造入口清理已分配资源。</p>
     */
    private void createConnectors(
            SubPart subPart,
            SubPartAttr subPartAttr
    ) {
        for (Map.Entry<String, ConnectorAttr> connectorEntry : subPartAttr.connectors.entrySet()) {
            String connectorName = connectorEntry.getKey();
            ConnectorAttr connectorAttr = connectorEntry.getValue();
            if (subPartAttr.getLocatorTransforms().containsKey(connectorAttr.locatorName)) {//若找到了对应的零件连接点Locator
                AbstractConnector connector;
                if (connectorAttr.isSimpleConnector()) {
                    connector = new SimpleConnector(
                            connectorName,
                            connectorAttr,
                            subPart,
                            subPartAttr.getLocatorTransforms().get(connectorAttr.locatorName)
                    );
                } else {
                    connector = new AdvancedConnector(
                            connectorName,
                            connectorAttr,
                            subPart,
                            subPartAttr.getLocatorTransforms().get(connectorAttr.locatorName)
                    );
                }
                subPart.connectors.put(connectorName, connector);
                this.allConnectors.put(Pair.of(subPart.name, connectorName), connector);
                if (!connector.internal) this.externalConnectors.put(Pair.of(subPart.name, connectorName), connector);
            } else
                throw new IllegalArgumentException(
                        MMLanguageRegistry.ERROR_PART_CONNECTOR_LOCATOR_NOT_FOUND
                                .component(variant.getModel().toString(),
                                        TextUtil.getTranslation(connectorName),
                                        TextUtil.getTranslation(connectorAttr.locatorName))
                                .getString());
        }
    }

    /**
     * 在同一个 {@code Part} 内建立一条运行时动态连接（两个不同 {@code SubPart} 之间）。
     *
     * <p>两端都必须不是内部连接点：内部连接点在部件构造期按模型自动配对，是永久结构。
     * 这条配对由装配体在 {@code partNet} 里写成自环边，因此能随存档持久化；本方法只建立
     * Connector 配对与物理关节。</p>
     *
     * @param advancedConnector 主动高级连接点
     * @param simpleConnector   被动简单连接点
     * @return 连接是否成功建立
     * @throws IllegalStateException 两端不属于本部件或位于同一个子零件时抛出
     */
    public boolean attachSamePartDynamic(AbstractConnector advancedConnector, SimpleConnector simpleConnector) {
        if (advancedConnector.subPart.part != this || simpleConnector.subPart.part != this) {
            throw new IllegalStateException("同件动态连接的两端必须属于同一个部件");
        }
        if (advancedConnector.subPart == simpleConnector.subPart) {
            throw new IllegalStateException("同件动态连接的两端必须位于不同子零件");
        }
        return advancedConnector.attach(simpleConnector);
    }

    /**
     * 计算子零件沿三轴的投影面积，供阻力等计算使用。
     *
     * <p>逐轴优先使用配置的正数面积；缺省轴由碰撞形状的轴对齐包围盒估算。</p>
     *
     * @param subPart 要测量的子零件
     * @return X、Y、Z 三个方向的投影面积，单位为平方米
     */
    public Vec3 calculateProjectedArea(SubPart subPart) {
        //计算零件三轴投影面积，用于阻力计算
        BoundingBox boundingBox = subPart.collisionShape.boundingBox(new Vector3f(), Quaternion.IDENTITY, null);
        double xArea, yArea, zArea;
        if (subPart.attr.projectedArea.x <= 0)
            xArea = 4 * boundingBox.getYExtent() * boundingBox.getZExtent();//半长相乘，还需乘4才能获得真正的面积
        else xArea = subPart.attr.projectedArea.x;
        if (subPart.attr.projectedArea.y <= 0)
            yArea = 4 * boundingBox.getXExtent() * boundingBox.getZExtent();
        else yArea = subPart.attr.projectedArea.y;
        if (subPart.attr.projectedArea.z <= 0)
            zArea = 4 * boundingBox.getXExtent() * boundingBox.getYExtent();
        else zArea = subPart.attr.projectedArea.z;
        return new Vec3(xArea, yArea, zArea);
    }

    /**
     * 生成包含子零件名和连接点名的诊断键，供内部连接失败日志定位。
     */
    private static String toConnectorKey(AbstractConnector connector) {
        return connector.subPart.name + "." + connector.name;
    }

    /**
     * 在尚未入世的结构中匹配并连接内部连接点。
     * <p>候选必须是一对高级与简单连接器，来自不同子零件，且双向条件和几何对齐均通过。
     * 一个连接点命中多个候选时跳过所有涉及它的配对，并记录冲突；无匹配与连接失败也记日志。</p>
     */
    private void autoAttachInternalConnectors() {
        List<AbstractConnector> internalConnectors = new ArrayList<>();
        for (SubPart subPart : subParts.values()) {
            for (AbstractConnector connector : subPart.orderedConnectors()) {
                if (connector.internal && !connector.hasPart()) {
                    internalConnectors.add(connector);
                }
            }
        }
        if (internalConnectors.isEmpty()) return;

        Map<AbstractConnector, Integer> matchCount = new HashMap<>();
        for (AbstractConnector connector : internalConnectors) {
            matchCount.put(connector, 0);
        }
        List<Pair<AbstractConnector, SimpleConnector>> feasiblePairs = new ArrayList<>();

        for (int i = 0; i < internalConnectors.size(); i++) {
            AbstractConnector connector1 = internalConnectors.get(i);
            for (int j = i + 1; j < internalConnectors.size(); j++) {
                AbstractConnector connector2 = internalConnectors.get(j);
                AbstractConnector advancedConnector;
                SimpleConnector simpleConnector;
                if (connector1 instanceof AdvancedConnector && connector2 instanceof SimpleConnector) {
                    advancedConnector = connector1;
                    simpleConnector = (SimpleConnector) connector2;
                } else if (connector2 instanceof AdvancedConnector && connector1 instanceof SimpleConnector) {
                    advancedConnector = connector2;
                    simpleConnector = (SimpleConnector) connector1;
                } else {
                    continue;
                }
                // 跳过条件不符或位于同一个子零件内的连接点
                if (!advancedConnector.conditionCheck(simpleConnector.subPart.part)
                        || !simpleConnector.conditionCheck(advancedConnector.subPart.part)
                        || simpleConnector.subPart == advancedConnector.subPart) {
                    continue;
                }
                // 跳过几何位置或方向不匹配的连接点
                if (!ConnectorAlignmentHelper.isAlignedForAttach(
                        advancedConnector,
                        simpleConnector,
                        ConnectorAlignmentHelper.DEFAULT_MAX_POS_ERROR,
                        ConnectorAlignmentHelper.DEFAULT_MAX_DIRECTION_ERROR
                )) {
                    continue;
                }

                feasiblePairs.add(Pair.of(advancedConnector, simpleConnector));
                matchCount.put(advancedConnector, matchCount.get(advancedConnector) + 1);
                matchCount.put(simpleConnector, matchCount.get(simpleConnector) + 1);
            }
        }

        Set<AbstractConnector> conflictedConnectors = new HashSet<>();
        List<String> conflictNames = new ArrayList<>();
        List<String> unmatchedNames = new ArrayList<>();
        for (AbstractConnector connector : internalConnectors) {
            int count = matchCount.getOrDefault(connector, 0);
            if (count > 1) {
                conflictedConnectors.add(connector);
                conflictNames.add(toConnectorKey(connector) + "(" + count + ")");
            } else if (count == 0) {
                unmatchedNames.add(toConnectorKey(connector));
            }
        }

        if (!conflictNames.isEmpty()) {
            MachineMax.LOGGER.warn(
                    "部件{}({})内部连接点存在多个可行候选，已跳过冲突连接点: {}",
                    this.name,
                    this.uuid,
                    String.join(", ", conflictNames)
            );
        }
        if (!unmatchedNames.isEmpty()) {
            MachineMax.LOGGER.warn(
                    "部件{}({})内部连接点未找到可行候选: {}",
                    this.name,
                    this.uuid,
                    String.join(", ", unmatchedNames)
            );
        }

        for (Pair<AbstractConnector, SimpleConnector> pair : feasiblePairs) {
            AbstractConnector advancedConnector = pair.getFirst();
            SimpleConnector simpleConnector = pair.getSecond();
            if (conflictedConnectors.contains(advancedConnector) || conflictedConnectors.contains(simpleConnector)) {
                continue;
            }
            if (advancedConnector.hasPart() || simpleConnector.hasPart()) {
                continue;
            }
            advancedConnector.alignActualTransformForJoint(simpleConnector);
            boolean attached = advancedConnector.attach(simpleConnector);
            if (!attached) {
                MachineMax.LOGGER.warn(
                        "部件{}({})内部连接点连接失败: {} <-> {}",
                        this.name,
                        this.uuid,
                        toConnectorKey(advancedConnector),
                        toConnectorKey(simpleConnector)
                );
            }
        }
    }

    /**
     * 检查非根子零件是否被至少一条连接约束住。
     *
     * <p>构造期唯一会建立的约束是内部连接点的自动配对。一个没有任何已连接连接点的非根
     * 子零件在入世后是自由刚体，会直接掉出载具；这里只告警，内容检查负责在构建期拦下。</p>
     */
    private void warnUnconstrainedSubParts(@Nullable SubPart rootSubPart) {
        if (unconstrainedWarned) return;
        List<String> loose = new ArrayList<>();
        for (SubPart subPart : subParts.values()) {
            if (subPart == rootSubPart) continue;
            boolean constrained = false;
            for (AbstractConnector connector : subPart.orderedConnectors()) {
                if (connector.hasPart()) {
                    constrained = true;
                    break;
                }
            }
            if (!constrained) loose.add(subPart.name);
        }
        if (loose.isEmpty()) return;
        unconstrainedWarned = true;
        MachineMax.LOGGER.warn(
                "部件{}({})的子零件没有任何内部连接点约束，入世后会作为自由刚体掉落: {}；"
                        + "可开件用 internal 铰链 + 非 internal 锁扣，可分离件自成 Part",
                this.name, this.uuid, String.join(", ", loose));
    }

    /**
     * 构造子零件、连接器、子系统和命中框，再布放并连接内部关节。
     * <p>依赖有效且非空的变体定义。先选根子零件作为相对布放锚点，初始化根耐久，再设置其他子零件耐久；
     * 这期间会调用具体种类的耐久策略，子类字段必须已经就绪。</p>
     *
     * @param subPartAttrMap 所选变体中的子零件属性表，至少包含一个子零件
     * @return 建成结构的根子零件
     */
    private SubPart createSubParts(Map<String, SubPartAttr> subPartAttrMap) {
        // 阶段一：按声明序建立全部子零件、连接点和子系统。命中箱按名在本零件全域解析子系统，
        // 所以必须等所有 SubPart 的子系统都安装完再构造命中箱。
        for (Map.Entry<String, SubPartAttr> subPartEntry : subPartAttrMap.entrySet()) {//遍历部件的零件属性
            String name = subPartEntry.getKey();
            SubPartAttr subPartAttr = subPartEntry.getValue();
            SubPart subPart = new SubPart(name, this, subPartAttr);//创建零件
            subParts.put(name, subPart);//将零件放入部件的零件表

            subPart.body.setMass(subPartAttr.mass > 0 ? subPartAttr.mass : 20);//设置质量

            subPart.body.setCcdSweptSphereRadius(subPart.collisionShape.maxRadius());//设置CCD半径
            subPart.projectedArea = calculateProjectedArea(subPart);
            //创建零件连接点
            createConnectors(subPart, subPartAttr);
            //创建部件内子系统，赋予部件实际功能（按声明序安装，容器序即声明序）
            for (Map.Entry<String, AbstractSubsystemAttr> subsystemEntry : subPartAttr.subsystems.entrySet()) {
                subPart.installSubsystem(subsystemEntry.getKey(),
                        subsystemEntry.getValue().createSubsystem(subPart, subsystemEntry.getKey()));
            }
        }
        // 阶段二：全部子系统就绪后，按声明序构造命中箱并完成依赖命中箱的轮形惯量处理。
        // 任一命中箱解析或条件编译失败都由 initializeStructure 的清理路径回收已建子零件。
        for (SubPart subPart : subParts.values()) {
            SubPartAttr subPartAttr = subPart.attr;
            Map<String, OBone> bones = subPartAttr.getBones(variant);//获取属于该零件的骨骼
            //创建命中判定区属性并匹配对应子系统(内部实现)
            String wheelHitBoxName = null;
            for (Map.Entry<String, HitBoxAttr> entry : subPart.attr.hitBoxes.entrySet()) {
                String boneName = entry.getKey();
                HitBoxAttr hitBoxAttr = entry.getValue();
                // 局部形心由 SubPartAttr 在碰撞形状构建阶段按 cube 体积加权缓存；此时 SubPart 构造已完成该构建
                subPart.hitBoxes.put(boneName, new HitBox(subPart, hitBoxAttr, boneName, subPartAttr.getHitBoxLocalCenter(boneName)));
                if (hitBoxAttr.shapeType.equals("wheel") && bones.containsKey(boneName)) {
                    wheelHitBoxName = boneName;
                }
            }
            if (wheelHitBoxName != null) { // 若此刚体包含轮胎类型的碰撞体积，则根据其数据修正转动惯量，确保行驶平稳
                float mass = subPart.body.getMass();
                // 轮径与全宽取轮形碰撞体构建时缓存的实际尺寸：它已含变体倍率，且是地形接触与
                // TrackEnvelope2D 使用的那一份。改读原模型首个 cube 会让缩放后的轮子按未缩放
                // 半径滚动，也会把非轮形的邻居立方体算进来。
                long wheelShapeId = 0L;
                float radius = 0f;
                for (Map.Entry<Long, Float> entry : subPartAttr.getWheelRadius().entrySet()) {
                    if (!wheelHitBoxName.equals(subPartAttr.getHitBoxName(entry.getKey()))) continue;
                    if (entry.getValue() > radius) {
                        radius = entry.getValue();
                        wheelShapeId = entry.getKey();
                    }
                }
                if (radius > 0f) {
                    float width = 2f * subPartAttr.getWheelHalfWidths().getOrDefault(wheelShapeId, 0f);
                    float Ix = 0.5f * mass * radius * radius;
                    float Iyz = (1.0f / 12.0f) * mass * (3 * radius * radius + width * width);
                    subPart.body.setInverseInertiaLocal(new Vector3f(1.0f / Ix, 1.0f / Iyz, 1.0f / Iyz));
                }
            }
        }

        // 提前选出 rootSubPart（质量最大者），作为其余 SubPart 布放的基准
        SubPart rootSubPart = selectRootSubPart();
        rootSubPart.setDurability(rootSubPart.getMaxDurability());

        positionSubPartsForInternalAttach(rootSubPart);
        autoAttachInternalConnectors();

        // 设置其余 SubPart 的初始耐久度
        for (SubPart subPart : subParts.values()) {
            if (subPart != rootSubPart) {
                subPart.setDurability(subPart.getMaxDurability());
            }
        }
        return rootSubPart;
    }

    /**
     * <p>选出根子部件（质量最大者）。</p>
     * <p>与预览动画体 {@link io.github.sweetzonzi.machine_max.common.visual.PartAnimatable} 共用
     * {@link VariantAttr#getRootSubPartName()} 的判定结果，确保布放/预览锚点一致。</p>
     */
    private SubPart selectRootSubPart() {
        SubPart root = subParts.get(variant.getRootSubPartName());
        // 理论上不会为 null；兜底取第一个，避免空指针
        return root != null ? root : subParts.values().iterator().next();
    }

    /**
     * 在主线程构造期以根刚体为锚布放其余刚体，写入位置、方向和插值初值。
     * 此时刚体尚未入世；布放后才会配对内部关节。
     *
     * @param rootSubPart 本部件的根子零件，其位姿保持不变
     */
    private void positionSubPartsForInternalAttach(SubPart rootSubPart) {
        Transform rootPose = rootSubPart.body.getTransform(null);
        for (SubPart subPart : subParts.values()) {
            if (subPart == rootSubPart) continue;
            Transform relative = subPart.attr.initialTransformRelativeTo(variant, rootSubPart.attr);
            Transform transform = MyMath.combine(relative, rootPose, null);
            transform.setScale(Vector3f.UNIT_XYZ);
            // 刚体尚未入世，可以直接设置初始位姿。
            subPart.body.setPhysicsTransform(transform);
            subPart.transform = transform.clone();
            subPart.oldTransform = transform.clone();
        }
    }

    /**
     * 按所选变体的子零件配置汇总部件设计质量。
     *
     * <p>结果写入 {@link #totalMass}；本方法不修改刚体质量，也不按制造进度缩放质量。
     * 装配体总质量需要由宿主自己的汇总流程更新。</p>
     */
    public void updateMass() {
        float totalMass = 0;
        for (SubPartAttr subPart : type.getVariants().get(variantName).getSubParts().values()) {
            totalMass += subPart.mass;
        }
        this.totalMass = totalMass;
    }

    /**
     * 将各子零件加入世界，开始参与物理运算。
     *
     * <p>由主线程的宿主入世流程调用；要求结构已初始化并已设置装配体归属，具体物理任务由子零件入世流程安排。</p>
     */
    public void addToLevel() {
        if (assembly instanceof VehicleCore vehicle && ObjectManager.isVehicleRegistered(vehicle)) {
            subParts.values().forEach(ObjectManager::addDestroyableObject);
            // 与整车摘挂同相位。若请求已失效，下一次整车挂入按当时的结构补齐。
            SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
                if (assembly instanceof VehicleCore current && current == vehicle && !current.isRemoved
                        && (level.isClientSide() ? ObjectManager.isVehicleRegistered(current) && current.isPhysicsAttached()
                        : ObjectManager.canInteractWithVehicle(current)) && current.findPart(uuid) == this) {
                    for (SubPart subPart : subParts.values()) if (!subPart.isRemoved()) subPart.attachToWorld();
                }
                return null;
            });
        } else {
            for (SubPart subPart : subParts.values()) subPart.addToLevel();
        }
        warnUnconstrainedSubParts(subParts.get(variant.getRootSubPartName()));
    }

    /**
     * 物理线程。挂入本部件已有的所有子零件及物理附属对象，不修改登记索引或结构。
     */
    public void attachToWorld() {
        subParts.values().forEach(SubPart::attachToWorld);
    }

    /**
     * 物理线程。可逆摘除子零件和其物理附属资源，保留部件与结构关系。
     * 宿主须先解除履带及外部约束。
     */
    public void detachFromWorld() {
        subParts.values().forEach(SubPart::detachFromWorld);
    }

    /**
     * 执行全部子零件的正常销毁流程，处理子系统拆离与关联资源。
     *
     * <p>由主线程生命周期调用。构造失败应使用 {@link #discardUnattached()}，避免触发正常拆离的库存掉落等副作用。
     * 装配体注册表及部件拓扑的移除由宿主管理。</p>
     */
    public void destroy() {
        for (SubPart subPart : subParts.values()) subPart.destroy();
        clearDestroyedSignals();
    }

    /** 主线程：整车已收集约束清理；注销子零件并将刚体清理加入同一批次。 */
    public void destroyAfterConstraints(List<Runnable> cleanup) {
        for (SubPart subPart : subParts.values()) subPart.destroyAfterConstraints(cleanup);
        clearDestroyedSignals();
    }

    /** 主线程：清除终止部件的本地信号引用。 */
    private void clearDestroyedSignals() {
        localSubscribers.clear();
        signalInputChannels.clear();
        signalStorage.clear();
    }

    /**
     * 以目标根位姿整体移动部件，保留各子零件相对根的布局。
     * <p>尚未归属装配体或装配体未入世时直接执行；入世后提交到 PRE 物理阶段。
     * 该方法更新物理位姿及插值缓存，不负责改变线速度或角速度。</p>
     */
    public void setTransform(Transform transform) {
        // 整车遍历会复用传入的姿态，排队的任务应持有本部件自己的快照。
        Transform target = transform.clone();
        if (assembly == null || !assembly.isPhysicsAttached()) {
            setTransformRaw(target);
        } else SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            setTransformRaw(target);
            return null;
        });
    }

    /**
     * 在独占构造期或物理线程应用根位姿，按根的相对变换更新其他子零件。
     * <p>物理变换强制单位缩放，避免复合碰撞形状拒绝浮点运算产生的非单位比例。</p>
     */
    private void setTransformRaw(Transform transform) {
        Transform rootTransform = rootSubPart.body.getTransform(null).invert();
        rootSubPart.setPosition(transform.getTranslation());
        rootSubPart.setRotation(transform.getRotation());
        // 碰撞形状（CompoundCollisionShape）不支持缩放，矩阵运算产生的浮点误差（如 0.9999998）会导致 setPhysicsTransform 抛异常，故物理变换强制 scale=1
        Transform rootPhysics = transform.clone();
        rootPhysics.setScale(Vector3f.UNIT_XYZ);
        rootSubPart.transform = rootPhysics.clone();
        rootSubPart.oldTransform = rootPhysics.clone();
        rootSubPart.body.setPhysicsTransform(rootPhysics);
        PhysicsBodyExtensionKt.stateOf(rootSubPart.body).setTransform(rootPhysics);
        PhysicsBodyExtensionKt.stateOf(rootSubPart.body).setLastTransform(rootPhysics);
        for (SubPart subPart : subParts.values()) {
            if (subPart == rootSubPart) continue;
            // 位姿写入任务和物理插值缓存都会持有引用，每个子件需要独立的变换。
            Transform subPartTransform = subPart.body.getTransform(null);
            MyMath.combine(subPartTransform, rootTransform, subPartTransform);
            MyMath.combine(subPartTransform, transform, subPartTransform);
            subPartTransform.setScale(Vector3f.UNIT_XYZ);
            subPart.setPosition(subPartTransform.getTranslation());
            subPart.setRotation(subPartTransform.getRotation());
            subPart.transform = subPartTransform.clone();
            subPart.oldTransform = subPartTransform.clone();
            subPart.body.setPhysicsTransform(subPartTransform);
            PhysicsBodyExtensionKt.stateOf(subPart.body).setTransform(subPartTransform);
            PhysicsBodyExtensionKt.stateOf(subPart.body).setLastTransform(subPartTransform);
        }
    }

    // ======================== IAnimatable<AbstractPart<?>> 实现 ========================

    /**
     * 返回当前部件自身，作为模型与动画控制器共同持有的动画对象。
     */
    @Override
    public AbstractPart<?> getAnimatable() {
        return this;
    }

    /**
     * 返回动画与物理实例共用的所属世界。
     */
    @Override
    public Level getAnimLevel() {
        return level;
    }

    /**
     * 按当前变体模型资源名构造动画引擎使用的模型索引，固定属于 part 模型类型。
     */
    @Override
    public final ModelIndex getDefaultModelIndex() {
        return new ModelIndex("part", variant.getModel());
    }

    /**
     * 变体选定的动画集键：显式值与「与模型同名」的缺省都映射成 {@code part} 类型；显式
     * {@code machine_max:empty} 表示没有动画集，返回 {@code null}。
     * <p>键在构造期算定。部件的模型由变体固定、运行期不换模，因此它与 Spark-Core 从当前模型索引
     * 派生的结果相同，同时省掉每 tick 重新分配键。</p>
     */
    @Override
    public @Nullable AnimResourceKey getAnimationSetKey() {
        return animationSetKey;
    }

    /**
     * 变体选定的控制器集键：显式值与「与模型同名」的缺省都映射成 {@code part} 类型；
     * {@code machine_max:empty} 表示没有控制器集，返回 {@code null}。
     */
    @Override
    public @Nullable AnimResourceKey getControllerSetKey() {
        return controllerSetKey;
    }

    /**
     * 获取本部件整模型的全部骨骼（供后续关节采样等使用）。
     * <p>注意：渲染所需的骨骼子树过滤仍由 {@link SubPart#getBones()} 提供。</p>
     */
    public Map<String, OBone> getBones() {
        return OModel.getOrEmpty(new ModelIndex("part", variant.getModel())).getBones();
    }

    /**
     * 获取 AbstractPart 级 Molang 上下文（不做 reset，供编译器获取原型）。
     */
    @Override
    public @NotNull MechMolangContext getMolangContext() {
        return molangContext;
    }

    /**
     * 获取已 reset 到当前 AbstractPart 状态的 Molang 上下文，用于表达式求值。
     */
    public SparkMolangContext<IAnimatable<AbstractPart<?>>> getSparkMolangContext() {
        molangContext.reset(this, 0);
        return molangContext;
    }

    /**
     * 返回部件级信号存储作为动画变量表；与信号接收入口共用同一个并发映射。
     */
    @Override
    public @NotNull Map<@NotNull String, @NotNull Object> getVariables() {
        return signalStorage;
    }

    /**
     * 以根子零件的插值位姿作为整个部件的世界矩阵；要求结构已初始化。
     */
    @Override
    public Matrix4f getWorldPositionMatrix(@NotNull Number partialTicks) {
        return rootSubPart.getWorldPositionMatrix(partialTicks);
    }

    /**
     * 返回根子零件在给定插值时刻的渲染位置；要求结构已初始化。
     */
    @Override
    public Vec3 getRenderPosition(Number partialTicks) {
        return rootSubPart.getRenderPosition(partialTicks);
    }

    // ======================== ISignalBus 实现 ========================

    /** AbstractPart 在信号路由中的保留地址：{@code "local"} 表示当前动画体（AbstractPart） */
    @Override
    public String getSignalAddress() {
        return "local";
    }

    /**
     * 返回部件级信号值映射，与动画变量表共享存储。
     */
    @Override
    public ConcurrentMap<String, Object> getSignalStorage() {
        return signalStorage;
    }

    /**
     * 本部件的 local 总线订阅集合。
     * <p>广播与只读发现都读取这里的当前内容。物理归属与订阅是两种状态：子系统仍属于本部件时也可以
     * 已经退订，因此查询不能改用 {@link #getAllSubsystems()} 把全部物理成员重新填回。</p>
     */
    @Override
    public Set<ISignalReceiver> getAllSubscribers() {
        return localSubscribers;
    }

    /**
     * 主线程：把接收者加入本部件的 local 总线；重复调用按集合语义幂等。
     */
    @Override
    public void subscribe(ISignalReceiver subscriber) {
        localSubscribers.add(subscriber);
    }

    /**
     * 主线程：把接收者移出本部件的 local 总线。
     * <p>不改变该对象在装配体总线中的订阅，也不改变它的物理归属。</p>
     */
    @Override
    public void unsubscribe(ISignalReceiver subscriber) {
        localSubscribers.remove(subscriber);
    }

    /**
     * 本部件作为 {@code local} 目标收到值车道信号时：
     * {@link SignalPins#STORAGE} 仅写入部件级 MoLang 存储表，不向业务子系统广播；
     * 其余业务引脚仅向声明接受该 {@code (频道, 引脚)} 的订阅者广播，不写入 {@code signalStorage}。
     */
    @Override
    public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
        SignalChannel channel = signalInputChannels.get(pin.slotKey(channelName));
        if (channel == null) return SignalResult.PASS;
        Object value = channel.get(sender);
        if (value == null) return SignalResult.PASS;
        if (pin == SignalPins.STORAGE) {
            signalStorage.put(channelName, value);
            return SignalResult.PASS;
        }
        broadcast(channelName, pin, value, sender, channel.priorityOf(sender));
        return SignalResult.PASS;
    }

    /**
     * 本部件作为 {@code local} 目标收到事件时：只有 {@link SignalPins#ANIM_EVENT} 触发部件动画状态机事件；
     * 业务事件不触碰动画状态机，仅由 {@link ISignalBus#broadcastEvent} 分发给匹配订阅者。
     */
    @Override
    public void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                              @Nullable Object payload, int priority) {
        if (pin == SignalPins.ANIM_EVENT) {
            triggerInteractionEvent(channelName);
        }
    }

    /**
     * 允许经过连接器的频道进入本部件：{@code local} 作为端口目标时按到达频道交给本部件，
     * 再由各订阅者自己的接收声明筛选。
     */
    @Override
    public boolean acceptAllRoutingInput() {
        return true;
    }

    /**
     * 主线程：清空本部件的输入频道与部件级键值存储，保留订阅集合。
     * <p>装配体结构变化时由宿主调用。显式退订由 {@link #unsubscribe(ISignalReceiver)} 表达，
     * 线路变化不会把它恢复。</p>
     */
    public void clearSignalStorage() {
        signalInputChannels.clear();
        signalStorage.clear();
    }

}
