package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.EffectContext;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.WarheadSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WarheadSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.ChargeModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.FuzeModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.collision.CollisionImpactModel;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.util.MMMath;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 零件弹头——让一个零件在绑定的引信面上被撞到时起爆一次。
 *
 * <p>地雷、挂载炸弹、自杀式无人车的共同能力：爆炸由<b>载体自身的碰撞</b>产生，而不是由某一发
 * 飞行中的弹丸产生。本类型只负责"什么时候、在哪里执行一次效果"，效果本身交给既有的
 * {@code WorldEffect} 与 {@code ExplosionManager}，不引入第二套爆炸求解或参数表。</p>
 *
 * <h2>两个关键模块</h2>
 * <ul>
 *   <li>{@value #FUZE_MODULE}：触发门槛（{@link FuzeModuleAttr}）。归零 → 哑弹：装药完好但不再有触发。</li>
 *   <li>{@value #CHARGE_MODULE}：引爆时执行的效果（{@link ChargeModuleAttr}）。归零 → 失效：引信完好但没东西可炸。</li>
 * </ul>
 * <p>两者都 {@code critical}，任一归零即子系统摧毁；伤害按命中箱的 {@code HitBoxAttr#module}
 * 精确路由到对应模块，本类型不写一行路由代码。</p>
 *
 * <h2>触发与执行</h2>
 * <p>触发只从三个物理碰撞回调进入，且只认 {@code module} 为 {@value #FUZE_MODULE} 的命中箱——
 * 装药体上的撞击照常掉装药耐久，但不起爆。资格判据复用碰撞侧已有的算术（2 mm 侵入深度、
 * 接近速度门），另加一条按自身重量倍数的压力门供碾压起爆。物理线程只算起爆点并提交一条
 * 去重主线程任务；受理、置零、自毁与执行效果都在主线程完成，因此起爆比撞击最多晚一个游戏 tick。</p>
 *
 * <h2>消耗</h2>
 * <p>受理时子系统耐久置 0（两个模块一起归零），宿主零件耐久同时置 0——自毁是一条独立规则，
 * 不指望爆炸射线来结算。{@link #shouldRecover()} 恒为 {@code false}：弹头是消耗品，
 * 一旦归零就永久失效，修理只恢复零件与其它子系统。</p>
 *
 * <p>设计出处：《武器系统-零件内置碰炸弹头设计备忘》。</p>
 */
public class WarheadSubsystem extends ModularSubsystem {

    /** 引信模块名，同时是命中箱 {@code module} 字段里表示触发面的取值。 */
    public static final String FUZE_MODULE = "fuze";

    /** 装药模块名，同时是命中箱 {@code module} 字段里表示装药体的取值。 */
    public static final String CHARGE_MODULE = "charge";

    /** 标准重力加速度（m/s²），把压力门从力换算成"自身重量的倍数"。 */
    private static final float STANDARD_GRAVITY = 9.81f;

    /** 本类型的安装属性；静态属性从中窄化后取出两个模块。 */
    public final WarheadSubsystemAttr attr;

    private final FuzeModuleAttr fuzeAttr;
    private final ChargeModuleAttr chargeAttr;

    /** 缺引信框的 WARN 只打一次：这条诊断服务的是不跑 {@code checkContent} 的第三方内容包。 */
    private boolean fuzeBindingWarned;

    public WarheadSubsystem(ISubsystemHost owner, String name, WarheadSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        WarheadSubsystemStaticAttr staticAttr = attr.getStaticAttribute();
        this.fuzeAttr = staticAttr.getFuze();
        this.chargeAttr = staticAttr.getCharge();
    }

    // ==================== 模块声明 ====================

    /**
     * 按名声明两个关键模块。用 {@link LinkedHashMap} 而不是 {@code Map.of}：模块表的迭代序
     * 决定耐久分摊时的累加顺序，声明序固定才能让同一份存档在两端算出同一个结果。
     */
    @Override
    protected Map<String, ? extends AbstractModuleAttr> defineModules() {
        Map<String, AbstractModuleAttr> defs = new LinkedHashMap<>(2);
        defs.put(FUZE_MODULE, fuzeAttr);
        defs.put(CHARGE_MODULE, chargeAttr);
        return defs;
    }

    /**
     * 弹头归零后永久失效。
     *
     * <p>这是对模块框架默认行为的有意偏离：框架的语义是"关键模块修到
     * {@code RECOVERY_RATIO} 就脱离摧毁，子系统随之恢复"，而弹头是消耗品，不是可修设备。
     * 修理只恢复零件与其它子系统的耐久。</p>
     */
    @Override
    protected boolean shouldRecover() {
        return false;
    }

    // ==================== 生命周期 ====================

    /**
     * 挂上宿主时补一条"缺引信框"的 WARN。
     *
     * <p>引信框靠命中箱的 {@code module} 字段声明，缺了它本类型永远不会被触发，而运行期没有任何
     * 现象可看——这正是 {@code checkContent} 要拦的那类静默失效。第三方内容包不跑那条检查，
     * 因此在这里兜底一次；第一方内容由 {@code checkContent} 在构建期拦下，不会走到这条日志。</p>
     */
    @Override
    public void onAttach() {
        super.onAttach();
        warnIfNoFuzeBinding();
    }

    private void warnIfNoFuzeBinding() {
        if (fuzeBindingWarned) return;
        SubPart host = getSubPart();
        // 命中框在本类型挂上宿主之前就已建好；读不到任何命中框时无从判断，保持静默
        if (host == null || host.hitBoxes.isEmpty()) return;
        for (HitBox box : host.hitBoxes.values()) {
            if (box.getSubsystem() == this && FUZE_MODULE.equals(box.getAttr().getModule())) return;
        }
        fuzeBindingWarned = true;
        MachineMax.LOGGER.warn(
                "弹头子系统 '{}-{}-{}' 没有任何 module 为 '{}' 的命中箱，永远不会被触发；"
                        + "请在命中箱上同时写 subsystem 与 module",
                host.part.name, host.name, getName(), FUZE_MODULE);
    }

    // ==================== 触发入口（物理线程） ====================

    /**
     * {@inheritDoc}
     * <p>撞到方块时起爆，目标记为该方块坐标。</p>
     */
    @Override
    public void onCollideWithBlock(PhysicsRigidBody subPartBody, PhysicsRigidBody blockBody, BlockPos blockPos,
                                   BlockState blockState, Vector3f relativeVelocity, Vector3f normal,
                                   Vector3f contactPoint, float impartAngle, HitBox hitBox, long manifoldPointId) {
        if (!isFuzeBox(hitBox)) return;
        if (!isTriggered(subPartBody, relativeVelocity, normal, manifoldPointId)) return;
        submitDetonation(subPartBody, hitBox, null, null, blockPos);
    }

    /**
     * {@inheritDoc}
     * <p>撞到另一个零件时起爆，目标记为该零件。</p>
     */
    @Override
    public void onCollideWithPart(PhysicsRigidBody subPartBody, PhysicsRigidBody otherSubPartBody,
                                  Vector3f relativeVelocity, Vector3f normal, Vector3f contactPoint,
                                  float impartAngle, HitBox hitBox, HitBox otherHitBox, long manifoldPointId) {
        if (!isFuzeBox(hitBox)) return;
        if (!isTriggered(subPartBody, relativeVelocity, normal, manifoldPointId)) return;
        // 对方刚体未必是载具零件（也可能是投射物触发体一类的物理宿主），解析不到就只记空目标
        var otherOwner = PhysicsBodyExtensionKt.getOwner(otherSubPartBody);
        submitDetonation(subPartBody, hitBox, null,
                otherOwner instanceof DestroyableObject obj ? obj : null, null);
    }

    /**
     * {@inheritDoc}
     * <p>撞到生物实体时起爆，目标记为该实体。</p>
     */
    @Override
    public void onCollideWithEntity(PhysicsRigidBody subPartBody, PhysicsRigidBody entityBody,
                                    Vector3f relativeVelocity, Vector3f normal, Vector3f contactPoint,
                                    float impartAngle, HitBox hitBox, long manifoldPointId) {
        if (!isFuzeBox(hitBox)) return;
        if (!isTriggered(subPartBody, relativeVelocity, normal, manifoldPointId)) return;
        var entityOwner = PhysicsBodyExtensionKt.getOwner(entityBody);
        submitDetonation(subPartBody, hitBox, entityOwner instanceof Entity entity ? entity : null, null, null);
    }

    /** 只有引信面能触发：装药体上的撞击只掉装药耐久。 */
    private static boolean isFuzeBox(HitBox hitBox) {
        return FUZE_MODULE.equals(hitBox.getAttr().getModule());
    }

    /**
     * 两条资格判据取或：撞击门关心"撞得多狠"，压力门关心"压得多重"，互不替代。
     *
     * <p>碰撞回调发生在碰撞侧的资格判定之前（{@code onCollideWithBlock} 早于
     * {@code isImpactContact} 与速度门），所以弹头必须自己判一次。判据本身不新造：
     * 深度门槛取 {@link CollisionImpactModel#reachesImpactDepth(float)}，接近速度取
     * {@link CollisionImpactModel#approachSpeed(Vector3f, Vector3f)}，两者与地形/零件/实体
     * 三条碰撞路径用的是同一份定义。</p>
     *
     * <p><b>调用线程：</b>物理线程。本方法只读刚体与接触点的原生读数，不做世界写入。</p>
     *
     * @param subPartBody     宿主子零件刚体，压力门按它的质量折算自身重量
     * @param relativeVelocity 零件表面速度减去对方表面速度（世界坐标，m/s）
     * @param normal          由对方指向零件的单位法线
     * @param manifoldPointId 原生接触点 ID
     * @return 任一判据成立时 {@code true}
     */
    private boolean isTriggered(PhysicsRigidBody subPartBody, Vector3f relativeVelocity,
                                Vector3f normal, long manifoldPointId) {
        if (CollisionImpactModel.reachesImpactDepth(ManifoldPoints.getDistance1(manifoldPointId))) {
            float gate = CollisionImpactModel.impactGate(
                    MMServerConfig.collisionApproachEpsilon(), fuzeAttr.minImpactSpeed());
            if (CollisionImpactModel.reachesGate(
                    CollisionImpactModel.approachSpeed(relativeVelocity, normal), gate)) return true;
        }
        return passesPressureGate(subPartBody, manifoldPointId);
    }

    /**
     * 压力门：{@code F = J/dt ≥ trigger_load × m × g}。
     *
     * <p>单位取自身重量的倍数，同一份型号配置在不同质量的地雷上含义一致，不需要按件标定。
     * 自重不构成误触发：引信框通常是顶面一小块，地面支撑走的是零件上别的命中箱；即使引信框真的
     * 压在别的物体上，一倍以上自重的阈值也过不了。</p>
     *
     * <p>{@code appliedImpulse} 是求解器上一次写入的值，新接触点读 0，因此压力门要求接触至少
     * 持续一个物理子步——它是"滞后一步"的载荷读数：碾压能响，高速掠过不一定。</p>
     *
     * @param subPartBody     宿主子零件刚体
     * @param manifoldPointId 原生接触点 ID
     * @return 载荷达到门槛时 {@code true}；压力门关闭时恒为 {@code false}
     */
    private boolean passesPressureGate(PhysicsRigidBody subPartBody, long manifoldPointId) {
        float threshold = fuzeAttr.triggerLoad();
        if (threshold <= 0f) return false;
        PhysicsLevel physicsLevel = getPhysicsLevel();
        float tps = physicsLevel.getTps();
        if (!Float.isFinite(tps) || tps <= 0f) return false;
        // dt = 1/tps，故 J/dt = J × tps
        float force = ManifoldPoints.getAppliedImpulse(manifoldPointId) * tps;
        float weight = subPartBody.getMass() * STANDARD_GRAVITY;
        return force >= threshold * weight;
    }

    // ==================== 起爆请求（物理线程 → 主线程） ====================

    /**
     * 在撞击瞬间算好起爆点，把"执行一次"提交给主线程。
     *
     * <p><b>起爆点必须在回调里算。</b>世界坐标取"撞击瞬间的安装点"：若只把命中箱带过去、到主线程
     * 再按当时位姿求，一 tick 的延迟会让爆点沿速度方向漂 {@code v/20} 米——30 m/s 的挂载炸弹漂
     * 1.5 m，100 m/s 的自杀车漂 5 m，爆点会落到目标内部或身后。</p>
     *
     * <p><b>不需要自己维护待处理队列。</b>{@link SparkLevel#submitDeduplicatedTask} 就是物理线程到
     * 主线程的既有通道，同一个 {@code (phase, key)} 只会执行一次，lambda 捕获的局部量本身已是定值；
     * 一 tick 内多条接触因此收敛成一次执行。</p>
     *
     * <p><b>调用线程：</b>物理线程。本方法不建实例、不发包、不写世界。</p>
     *
     * @param subPartBody     宿主子零件刚体，用于取撞击瞬间的位姿
     * @param triggerBox      触发本次起爆的引信框，其局部形心是起爆点
     * @param targetEntity    撞到的生物（撞方块/零件时为 {@code null}）
     * @param targetObject    撞到的载具零件（其它情况为 {@code null}）
     * @param targetBlockPos  撞到的方块坐标（其它情况为 {@code null}）
     */
    private void submitDetonation(PhysicsRigidBody subPartBody, HitBox triggerBox,
                                  @Nullable Entity targetEntity, @Nullable DestroyableObject targetObject,
                                  @Nullable BlockPos targetBlockPos) {
        Level level = getLevel();
        if (level.isClientSide()) return;
        Vector3f origin = subPartBody.getPhysicsLocation(null)
                .add(MMMath.localVectorToWorldVector(triggerBox.getLocalCenter(), subPartBody.getPhysicsRotation(null)));
        SparkLevel.submitDeduplicatedTask(level, detonationTaskKey(), PPhase.PRE,
                () -> acceptDetonation(origin, triggerBox, targetEntity, targetObject, targetBlockPos));
    }

    /** 去重键按弹头实例唯一：零件 UUID + 子零件名 + 子系统名。 */
    private String detonationTaskKey() {
        SubPart host = getSubPart();
        if (host == null) return "mm_warhead_" + getName();
        return "mm_warhead_" + host.part.uuid + "_" + host.name + "_" + getName();
    }

    // ==================== 受理与执行（主线程） ====================

    /**
     * 受理一次起爆请求，按固定顺序执行：复核 → 弹头置零 → 宿主自毁 → 执行效果。
     *
     * <p>先置零再执行：效果执行可能同步触发更多伤害结算，先落"已消耗"让整段执行期间任何重入路径
     * 都不会二次起爆。</p>
     *
     * <p><b>调用线程：</b>主线程（{@code ExplosionManager#detonate} 内含发包与非线程安全的活跃表）。</p>
     *
     * @param origin          撞击瞬间算好的起爆点（世界坐标）
     * @param triggerBox      触发本次起爆的引信框
     * @param targetEntity    撞到的生物
     * @param targetObject    撞到的载具零件
     * @param targetBlockPos  撞到的方块坐标
     */
    private void acceptDetonation(Vector3f origin, HitBox triggerBox,
                                  @Nullable Entity targetEntity, @Nullable DestroyableObject targetObject,
                                  @Nullable BlockPos targetBlockPos) {
        Level level = getLevel();
        if (level.isClientSide()) return;
        SubPart host = getSubPart();
        if (host == null || host.isRemoved || host.isDestroyed()) return;
        if (!isChargeIntact()) return;
        if (isDestroyed() || getDurability() <= 0f) return;

        // 弹头置零：模块化子系统的耐久写入按现有耐久分摊，两个模块一起归零，shouldDestroy() 因此成立
        setDurability(0f);
        // 宿主自毁：交给既有的 postTick → checkDestroyed → 倒计时 → destroy 链路，不在当帧撕裂结构
        host.setDurability(0f);

        EffectContext context = new EffectContext(
                level, SparkMathKt.toVec3(origin), Vec3.ZERO,
                null, null, host,
                targetEntity, targetObject, targetBlockPos,
                collectIgnoredKeys(host, triggerBox));
        chargeAttr.warhead().apply(context);
    }

    /**
     * 两个关键模块是否都还完好。
     *
     * <p>必须单独查模块而不是只看 {@link #isDestroyed()}：关键模块归零到子系统摧毁位翻转之间
     * 隔一个 tick 边沿，那段时间里子系统读起来仍是"未摧毁"，而弹头已经不该再响了。</p>
     */
    private boolean isChargeIntact() {
        SubModule fuze = getModule(FUZE_MODULE);
        SubModule charge = getModule(CHARGE_MODULE);
        return fuze != null && charge != null && !fuze.isDestroyed() && !charge.isDestroyed();
    }

    /**
     * 本次爆炸要跳过的穿透键：触发引信框与装药模块的全部框。
     *
     * <p>起爆点取的是引信框的几何代表中心，几何上必然落在它内部：不豁免的话，爆炸射线自该点出发后
     * 第一次命中的就是引信那块壳，近场满值穿深要么把射线拦死、要么按 η 吃掉相当一部分能量；
     * 起点落在凸体内部时快照 {@code rayTest} 本身还是未定义行为。装药体同理——装药就是炸药，
     * 让它的壳对这次爆炸透明是合理的。</p>
     *
     * <p>零件上的其余命中箱（结构、装甲、其它子系统）照常参与穿透与伤害结算：整件放行等于让
     * 这块装甲对爆炸透明，与殉爆给弹药架的结论一致。</p>
     *
     * @param host       宿主子零件，作为穿透键的 owner
     * @param triggerBox 触发本次起爆的引信框
     * @return 非空豁免键集合
     */
    private Set<PenetrationKey> collectIgnoredKeys(SubPart host, HitBox triggerBox) {
        Set<PenetrationKey> ignored = new HashSet<>();
        ignored.add(new PenetrationKey(host, triggerBox.getAttr().getId()));
        for (HitBox box : host.hitBoxes.values()) {
            if (box.getSubsystem() == this && CHARGE_MODULE.equals(box.getAttr().getModule())) {
                ignored.add(new PenetrationKey(host, box.getAttr().getId()));
            }
        }
        return ignored;
    }
}
