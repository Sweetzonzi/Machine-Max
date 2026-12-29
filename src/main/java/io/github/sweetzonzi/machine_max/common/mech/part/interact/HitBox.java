package io.github.sweetzonzi.machine_max.common.mech.part.interact;

import cn.solarmoon.spark_core.molang.MolangContextRegistry;
import cn.solarmoon.spark_core.molang.runtime.MolangExpression;
import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.shapes.infos.ChildCollisionShape;
import com.jme3.math.Quaternion;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IModularSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubModule;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetType;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetTypes;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

@Getter
public class HitBox implements Target {
    public final SubPart subPart;
    public final HitBoxAttr attr;
    public final AbstractSubsystem subsystem;
    /**
     * 宿主子部件 {@code hitBoxes} 表中的键，即命中框对应的骨骼名。
     * <p>
     * 与 {@link HitBoxAttr#id} 不同：后者是「同一次攻击不重复命中」的伤害分组键，可以重复、可以缺省；
     * 本字段在一个子部件内唯一，因此是碰撞箱的会话内身份。
     */
    private final String hitBoxKey;
    private boolean active = true;
    private final boolean alwaysActive;
    /**
     * 预编译的 HitBox condition MoLang 表达式
     */
    private final MolangExpression hitBoxCondition;

    /**
     * 本碰撞箱的几何代表中心，位于<b>宿主 SubPart 刚体质心坐标系</b>，不是世界坐标。
     * <p>
     * 由 {@code SubPartAttr#getCollisionShape} 在模型几何构建阶段按 cube 体积加权求出、
     * 经完整质心逆变换（含旋转）后缓存，构造时拷入本实例。起爆定位时按宿主发布位姿
     * {@code worldOrigin = hostPosition + hostRotation × localCenter} 转成世界坐标。
     * <p>
     * 单 cube 直接取中心、多 cube 按绝对体积加权并经质心逆变换；同一 HitBox 的多个物理代理
     * （{@code wheel} 的球体与圆柱体）只计一次。取不到几何来源时为零向量，此时定位应回退到宿主质心。
     * <p>
     * <b>只读：</b>本向量是本实例自己的副本，调用方不得修改。
     */
    private final Vector3f localCenter;
    @Getter(AccessLevel.NONE) private long targetBatch;

    /**
     * 主线程就绪时复核模块和命中框条件。宿主刚体在子零件生存期内固定。
     * @param batch 本世界此次刷新编号
     */
    public void captureTargetSample(long batch) {
        targetBatch = isLockable() ? batch : 0;
    }

    /** {@inheritDoc} */
    @Override
    public boolean sample(float partialTick, TargetSample out) {
        return subPart.samplePoint(localCenter, partialTick, out);
    }

    /** {@inheritDoc} */
    @Override
    public boolean samplePhysics(TargetSample out) {
        return out.matches(targetBatch) && out.rigid(subPart.body, localCenter);
    }

    /**
     * 本命中框全部物理子形状在宿主刚体局部轴上的包围尺寸，单位为格。
     * <p>构造期由所属子零件已换基到质心坐标系的碰撞形状量取一次；形状与变体倍率
     * 在生命周期内不变，世界朝向则在读取投影时取宿主当前呈现位姿。退化时三项为 {@code 0}，
     * 由公共求值器退回基准尺寸。</p>
     */
    @Getter(AccessLevel.NONE)
    private final double localSizeX;
    @Getter(AccessLevel.NONE)
    private final double localSizeY;
    @Getter(AccessLevel.NONE)
    private final double localSizeZ;

    /**
     * 创建命中箱并绑定到其引用的子系统。
     *
     * <p>子系统名在所属 Part 全域解析，因此本命中箱的几何留在 {@code subPart}，而关联的子系统可以
     * 安装在同一变体的任意 SubPart 上。子系统名跨 SubPart 在 Part 内唯一；留空表示普通命中箱。
     * 显式写了非空名字却解析不到时抛出内容错误，异常带上型号、命中箱所在子部件、命中箱名与引用名。
     * 子系统引用只在构建期解析一次并保存实例，构造后不再按名查找子系统。</p>
     *
     * @param subPart     命中箱几何所属的子部件
     * @param attr        命中箱属性
     * @param hitBoxKey   命中箱在本子部件内的骨骼名键
     * @param localCenter 本子部件刚体质心坐标系下的几何代表中心，可为 {@code null}
     */
    public HitBox(SubPart subPart, HitBoxAttr attr, String hitBoxKey, @Nullable Vector3f localCenter) {
        this.subPart = subPart;
        this.attr = attr;
        this.hitBoxKey = hitBoxKey;
        String declared = attr.subsystem;
        if (declared == null || declared.isEmpty()) {
            this.subsystem = null;
        } else {
            this.subsystem = subPart.part.findSubsystem(declared);
            if (this.subsystem == null) {
                throw new PackContentException(MMLanguageRegistry.ERROR_PART_HITBOX_SUBSYSTEM_NOT_FOUND.component(
                        subPart.part.variant.getModel().toString(), subPart.name, hitBoxKey, declared));
            }
        }
        this.localCenter = localCenter == null ? new Vector3f() : localCenter.clone();
        Vector3f localSize = measureLocalSize(subPart, hitBoxKey);
        this.localSizeX = localSize.x;
        this.localSizeY = localSize.y;
        this.localSizeZ = localSize.z;
        alwaysActive = attr.condition.isEmpty() || attr.condition.equalsIgnoreCase("true");
        this.hitBoxCondition = alwaysActive ? null : MolangContextRegistry.compile(attr.condition, subPart.part.getSparkMolangContext());
    }

    /**
     * 主线程从精确命中箱取得与物理线程碰撞检测相同的穿透分组。
     *
     * @return 由宿主子零件和区域 ID 组成的键，同一宿主内缺省 ID 的命中箱共享一组
     */
    public PenetrationKey penetrationKey() {
        return new PenetrationKey(subPart, attr.id);
    }

    /**
     * 根据condition脚本更新激活状态
     * 应在每物理刻（prePhysicsTick）调用
     */
    public void updateActive() {
        if (alwaysActive) {
            active = true;
            return;
        }
        try {
            active = hitBoxCondition.evaluate(subPart.part.getSparkMolangContext()) > 0;
        } catch (Exception e) {
            io.github.sweetzonzi.machine_max.MachineMax.LOGGER.warn(
                    "Failed to evaluate condition for HitBox '{}' in part '{}-{}': {}",
                    attr.id, subPart.part.name, subPart.name, e.getMessage()
            );
        }
    }

    // ==================== Target 接口实现 ====================

    /** 命中框使用宿主子部件 ID 和命中框键在接收端解析。 */
    @Override
    public TargetType<HitBox, TargetTypes.HitBoxIdentity> type() {
        return TargetTypes.HIT_BOX;
    }

    /**
     * 标签取耐久单元的名字：写了 {@code module} 时取模块名，否则取子系统名。
     * <p>
     * 子系统名是内容包里的寻址名（形如 {@code subsystem.machine_max.main_weapon}），
     * 这里去掉命名空间段后展示；没有子系统（纯结构碰撞箱）时退回骨骼名。
     */
    @Override
    public Component label() {
        if (!attr.module.isEmpty()) return Component.literal(attr.module);
        if (subsystem != null) {
            String name = subsystem.getName();
            int dot = name.lastIndexOf('.');
            return Component.literal(dot >= 0 ? name.substring(dot + 1) : name);
        }
        return Component.literal(hitBoxKey);
    }

    /**
     * 真值点：构建期缓存的代表中心按宿主刚体的位姿转到世界坐标，位姿按系数在上一步与当前步之间插值。
     * <p>
     * {@code localCenter} 位于刚体质心坐标系，{@code getWorldPositionMatrix(n)} 正是该坐标系到世界空间的变换。
     */
    @Override
    public Vec3 point(Number partialTick) {
        org.joml.Vector3f world = subPart.getWorldPositionMatrix(partialTick)
                .transformPosition(SparkMathKt.toVector3f(localCenter), new org.joml.Vector3f());
        return new Vec3(world.x, world.y, world.z);
    }

    /**
     * 按宿主当前位姿投影本命中框的有向包围盒。
     *
     * <p>局部尺寸来自本命中框实际碰撞子形状的并集包络；读取的是宿主主线程呈现位姿，
     * 不读取客户端渲染剔除盒。宿主旋转整体改变时，固定的相对观察方向得到同一尺寸。</p>
     *
     * @param toViewer 从目标指向观察视点的世界方向，允许未归一化
     * @return 投影轮廓面积的平方根，单位为格；无有效几何或方向时为 {@code 0}
     */
    @Override
    public double visualExtent(Vec3 toViewer) {
        return TargetAcquisition.orientedBoxExtent(
                localSizeX, localSizeY, localSizeZ, toViewer, subPart.getPresentationRotation());
    }

    /**
     * 量取属于本命中框的全部物理子形状在宿主刚体坐标系中的轴对齐包围尺寸。
     *
     * @param host       命中框所属宿主子零件
     * @param hitBoxKey  命中框在宿主子零件内的键
     * @return 三轴包围尺寸；未找到有效形状时为零向量
     */
    private static Vector3f measureLocalSize(SubPart host, String hitBoxKey) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        Vector3f offset = new Vector3f();
        Vector3f min = new Vector3f();
        Vector3f max = new Vector3f();
        Quaternion rotation = new Quaternion();
        for (ChildCollisionShape child : host.collisionShape.listChildren()) {
            if (!hitBoxKey.equals(host.attr.hitBoxNames.get(child.getShape().nativeId()))) continue;
            BoundingBox local = new BoundingBox();
            child.copyOffset(offset);
            child.copyRotation(rotation);
            child.getShape().boundingBoxWithoutRecalculate(offset, rotation.toRotationMatrix(), local);
            local.getMin(min);
            local.getMax(max);
            minX = Math.min(minX, min.x);
            minY = Math.min(minY, min.y);
            minZ = Math.min(minZ, min.z);
            maxX = Math.max(maxX, max.x);
            maxY = Math.max(maxY, max.y);
            maxZ = Math.max(maxZ, max.z);
        }
        if (!(maxX > minX) || !(maxY > minY) || !(maxZ > minZ)) return new Vector3f();
        double sizeX = maxX - minX;
        double sizeY = maxY - minY;
        double sizeZ = maxZ - minZ;
        if (!Double.isFinite(sizeX) || !Double.isFinite(sizeY) || !Double.isFinite(sizeZ)) {
            return new Vector3f();
        }
        return new Vector3f((float) sizeX, (float) sizeY, (float) sizeZ);
    }

    /**
     * 内容包显式声明可锁、条件激活、宿主存活、且所属耐久单元未摧毁时可锁。
     * <p>
     * {@code lockable} 默认 {@code false}：不是每个碰撞箱都值得标，由作者逐块标注。
     * 模块优先于子系统：炮管打坏后，即使发射器整体还在，炮管那个框也不再是候选。
     * 模块名在子系统里查不到时按「没有可摧毁的模块」处理，即仍然可锁。
     */
    @Override
    public boolean isLockable() {
        if (!attr.lockable) return false;
        if (!active || subPart.isRemoved || subPart.isDestroyed()) return false;
        if (subsystem == null) return false;
        if (attr.module.isEmpty()) return !subsystem.isDestroyed();
        SubModule module = resolveModule();
        return module == null || !module.isDestroyed();
    }

    @Nullable
    private SubModule resolveModule() {
        return subsystem instanceof IModularSubsystem modular ? modular.getModule(attr.module) : null;
    }

    /**
     * 殉爆把爆炸伤害换算成结构冲击的倍率。
     *
     * <p>殉爆的起爆点位于自身几何内部，材质 {@code impact_modifiers} 里按"外向内"标定的折减
     * （如 {@code rha} 的 0.55）描述的是装甲挡住多少冲击，这个场景不适用；但也不能直接用原始
     * 伤害，否则抬高连接点完整性后真实弹仓就掀不动挂载件。取 10 的依据是最小一线弹仓
     * （14 发 125mm，合成伤害约 420）在 {@code rha} 下仍有 {@code 420 × 0.55 × 10 ≈ 2310}，
     * 与主战座圈 2400 同一量级，近场耦合更好时直接过线；单发被击毁的战斗部（约 40）只有约 220，
     * 不会凭空掀炮塔。</p>
     */
    public static final float COOKOFF_IMPACT_MULTIPLIER = 10f;

    /**
     * 本次命中对该碰撞箱的结构冲击。
     *
     * <p>先走材质与命中箱条件化的 {@code impact_modifiers}。殉爆（{@code machine_max:cookoff}）
     * 在此之上再乘 {@link #COOKOFF_IMPACT_MULTIPLIER}，使内部起爆不按装甲的外向内折减结算。</p>
     *
     * @param source 伤害来源
     * @param amount 穿甲前原始伤害
     * @return 冲击量
     */
    public float modifyImpact(DamageSource source, float amount) {
        float impact = attr.impactModifiers().apply(source, amount);
        return source.is(MMDamageTypes.COOKOFF)
                ? impact * COOKOFF_IMPACT_MULTIPLIER
                : impact;
    }

    public float modifyPiercing(DamageSource source, float amount) {
        return attr.piercingModifiers().apply(source, amount);
    }

    /**
     * 完整伤害修正管线：条件化修正 → 线性减伤 → 百分比乘算。
     *
     * @param source 伤害来源
     * @param amount 原始伤害量
     * @return 修正后的伤害量
     */
    public float modifyDamage(DamageSource source, float amount) {
        // ① 条件化伤害修正（类型/实体特定调整）
        float dmg = attr.damageModifiers().apply(source, amount);
        // ② 全局线性减伤（材料硬度阈值）
        dmg = Math.max(0, dmg - getEffectiveDmgResist(subPart));
        // ③ 全局百分比减伤（材料能量耗散效率）
        dmg *= getEffectiveDmgMult(subPart);
        return dmg;
    }

    /**
     * 计算等效护甲厚度（RHA 毫米数），根据零部件当前耐久度动态衰减。
     * <p>
     * 公式：thickness × [decay_rha + (rha - decay_rha) × (durabilityRatio)^decay_power]
     * </p>
     *
     * @param subPart 所属零部件
     * @return 等效护甲厚度
     */
    public float getRHA(SubPart subPart) {
        return ArmorUtil.rha(attr.getEffectiveMaterial().armor(), attr.thickness, durabilityRatio(subPart));
    }

    /**
     * 计算考虑耐久衰减后的有效线性减伤值。
     * <p>
     * 公式：decay_dmg_resist + (dmg_resist - decay_dmg_resist) × durability^decay_power
     * </p>
     *
     * @param subPart 所属零部件
     * @return 有效线性减伤值
     */
    public float getEffectiveDmgResist(SubPart subPart) {
        return ArmorUtil.resist(attr.getEffectiveMaterial().armor(), durabilityRatio(subPart));
    }

    /**
     * 计算考虑耐久衰减后的有效伤害乘数。
     * <p>
     * 公式：decay_dmg_mult + (dmg_mult - decay_dmg_mult) × durability^decay_power
     * </p>
     *
     * @param subPart 所属零部件
     * @return 有效伤害乘数（1.0=无变化，0.5=一半伤害）
     */
    public float getEffectiveDmgMult(SubPart subPart) {
        return ArmorUtil.mult(attr.getEffectiveMaterial().armor(), durabilityRatio(subPart));
    }

    private static float durabilityRatio(SubPart subPart) {
        float maxDurability = subPart.getMaxDurability();
        return maxDurability > 0f ? Math.clamp(subPart.getDurability() / maxDurability, 0f, 1f) : 1f;
    }

    /**
     * 是否启用入射角导致的等效厚度效应。
     * <p>
     * 由 {@code SubPart.getRHA(BFDamageContext)} 读取：启用时等效厚度为
     * {@code 垂直厚度 / |cosθ|}，并受 {@code ArmorUtil.MIN_ANGLE_COS} 钳制。
     */
    public boolean hasAngleEffect() {
        return attr.angleEffect();
    }

    /**
     * 是否有未穿透钝伤效果
     *
     * @return true 表示未穿透时仍可造成部分伤害
     */
    public boolean hasUnpenDamage() {
        return attr.unpen_power() > 0.0f;
    }

    /**
     * 获取未穿透伤害指数（幂次）
     *
     * @return 未穿透伤害指数
     */
    public float getUnpenPower() {
        return attr.unpen_power();
    }

    /**
     * 获取碰撞箱的前向摩擦系数
     *
     * @return 前向摩擦系数
     */
    public double getMuFront() {
        return attr.friction().y();
    }

    /**
     * 获取碰撞箱的侧向摩擦系数
     *
     * @return 侧向摩擦系数
     */
    public double getMuSide() {
        return attr.friction().x();
    }

    public SoundEvent getHitPenSound() {
        return attr.sounds().onHitPen();
    }

    public SoundEvent getHitUnPenSound() {
        return attr.sounds().onHitUnPen();
    }

}
