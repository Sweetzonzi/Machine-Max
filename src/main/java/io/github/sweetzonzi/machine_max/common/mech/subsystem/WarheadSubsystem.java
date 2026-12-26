package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.api.SpreadingSoundHelper;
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
import io.github.sweetzonzi.machine_max.common.mech.explosion.CookoffComposition;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.EffectContext;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.WarheadSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.WarheadSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.ChargeModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.FuzeModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionImpactModel;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.util.MMMath;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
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
 *   <li>{@value #FUZE_MODULE}：触发门槛与触发后的倒计时（{@link FuzeModuleAttr}）。
 *       归零 → 哑弹：装药完好但不再有触发。</li>
 *   <li>{@value #CHARGE_MODULE}：引爆时执行的效果（{@link ChargeModuleAttr}）。归零 → 失效：
 *       引信完好但没东西可炸。</li>
 * </ul>
 * <p>两者都 {@code critical}，任一归零即子系统摧毁；伤害按命中箱的 {@code HitBoxAttr#module}
 * 精确路由到对应模块，本类型不写一行路由代码。</p>
 *
 * <h2>三条起爆途径</h2>
 * <ul>
 *   <li><b>碰撞</b>：只认 {@code module} 为 {@value #FUZE_MODULE} 的命中箱。装药体上的撞击照常掉
 *       装药耐久，但不起爆。资格判据复用碰撞侧已有的算术（2 mm 侵入深度、接近速度门），另加一条
 *       按自身重量倍数的压力门供碾压起爆。物理线程只提交一条去重主线程任务，锁存、置零、自毁与
 *       执行效果都在主线程完成。</li>
 *   <li><b>信号</b>：型号 JSON 的 {@code control_inputs} 里声明过的频道，提供 {@link SignalPins#ARMED}
 *       （值车道布尔保险，全部来源释放为 {@code EmptySignal} 时保持当前状态）与 {@link SignalPins#DETONATE}
 *       （事件车道手动引爆，仅在解保险时锁存）两个引脚——空表表示不接受任何信号控制。</li>
 *   <li><b>交互区直连</b>：交互区的 {@code signal_targets} 直接写本子系统名时，点击会调
 *       {@link #onInteract(LivingEntity)}，与频道无关（见该方法的说明）。</li>
 * </ul>
 *
 * <h2>倒计时</h2>
 * <p>触发只是<b>锁存</b>，起爆时间由 {@link FuzeModuleAttr#delay()} 决定：{@code delay = 0}
 * 时触发即炸，其余情况记一个绝对截止时间（{@code 触发时刻 + floor(delay × 20)}）交给
 * {@link #onTick()} 比较。<b>倒计时按主线程的游戏 tick 推进</b>，因此时间分辨率是 50 ms；
 * 不足一个 tick 的零头不做等待，改为按宿主当时的速度把起爆点沿速度方向外推那段零头
 * （{@code delay} 恰好落在整 tick 上时外推为零）。外推只修正位置，不修正时间。</p>
 *
 * <p>截止时间既同步给客户端（{@link #isLatched()} 靠它决定交互提示该不该亮），也写进存档：
 * 世界重载后倒计时接着走。跨 tick 起爆时触发瞬间的目标引用已经不可靠，因此延迟起爆一律按
 * 空爆结算；同一 tick 内起爆（{@code delay = 0} 与小延时）保留撞击目标。</p>
 *
 * <p>倒计时期间客户端按剩余时间排程提示音（型号音效块的 {@code sounds.countdown_beep}，见
 * {@link WarheadSubsystemStaticAttr.WarheadSoundAttr}）：刚锁存时一秒一声、原速，越逼近起爆
 * 又快又高，最后一 tick 一声、升到原速的 1.6 倍。型号不配这一项就没有声音。提示音纯粹是表现，只在客户端播放，
 * 不参与任何服务端判定，也不改变起爆时刻。</p>
 *
 * <h2>倒计时期间的损坏</h2>
 * <p>已经锁存的弹头不会因为"引信没了"就安静下来——两种模块各有各的物理结局：</p>
 * <ul>
 *   <li>引信归零 → 雷管被诱爆，立即按普通效果起爆，不等截止时间。</li>
 *   <li>装药归零 → 装药自己殉爆，按 {@link CookoffComposition} 合成一次普通爆炸，
 *       归属与豁免沿用最近一次有效受击（{@link #getLastDamageAttacker()} /
 *       {@link #getCookoffIgnoredKeys()}）。</li>
 * </ul>
 * <p>未锁存的弹头保持原有语义：打引信是哑弹、打装药是失效，都不起爆。</p>
 *
 * <h2>消耗</h2>
 * <p>普通起爆时子系统耐久置 0（两个模块一起归零），宿主零件耐久同时置 0——自毁是一条独立规则，
 * 不指望爆炸射线来结算。殉爆只消耗装药，宿主零件存活。{@link #shouldRecover()} 恒为 {@code false}：
 * 弹头是消耗品，一旦归零就永久失效，修理只恢复零件与其它子系统。</p>
 */
public class WarheadSubsystem extends ModularSubsystem {

    /** 引信模块名，同时是命中箱 {@code module} 字段里表示触发面的取值。 */
    public static final String FUZE_MODULE = "fuze";

    /** 装药模块名，同时是命中箱 {@code module} 字段里表示装药体的取值。 */
    public static final String CHARGE_MODULE = "charge";

    /** 标准重力加速度（m/s²），把压力门从力换算成"自身重量的倍数"。 */
    private static final float STANDARD_GRAVITY = 9.81f;

    /** 一游戏 tick 的秒数，用于把"不足一个 tick 的零头"折算成速度外推的时间。 */
    private static final double SECONDS_PER_TICK = 0.05;

    /** 截止时间字段里表示"没有倒计时"的哨兵值；真实截止时间是 {@code >= 0} 的游戏时间。 */
    private static final long NO_COUNTDOWN = -1L;

    /** 提示音排期的哨兵值：没有待响的那一声，下一个业务 tick 立刻开始排。 */
    private static final long NO_BEEP = Long.MIN_VALUE;

    /** 存档里保存截止时间的键。 */
    private static final String TAG_DETONATE_AT = "detonate_at";

    /** 存档里保存保险状态的键。 */
    private static final String TAG_ARMED = "armed";

    private static final List<SignalPin<?>> SIGNAL_PINS = List.of(
            SignalPins.ARMED,
            SignalPins.DETONATE
    );

    /**
     * 锁存后的绝对起爆时刻（游戏时间），{@link #NO_COUNTDOWN} 表示没有倒计时。
     *
     * <p>同步给客户端是为了让 {@link #isInteractable()} 能在本端判出"已经锁存、别再亮提示"，
     * 顺带给 HUD 一类消费方一个剩余时间读数。客户端不执行起爆。</p>
     */
    private static final EntityDataAccessor<Long> DATA_DETONATE_AT_ID =
            SynchedEntityData.defineId(WarheadSubsystem.class, EntityDataSerializers.LONG);

    /**
     * 弹头保险状态：{@code true} 已解保险（允许触发），{@code false} 已上保险（拦截全部触发途径）。
     * 同步给客户端用于交互提示与 MoLang {@code armed} 读数。
     */
    private static final EntityDataAccessor<Boolean> DATA_ARMED_ID =
            SynchedEntityData.defineId(WarheadSubsystem.class, EntityDataSerializers.BOOLEAN);

    /** 本类型的安装属性；静态属性从中窄化后取出两个模块与手动起爆频道表。 */
    public final WarheadSubsystemAttr attr;

    private final FuzeModuleAttr fuzeAttr;
    private final ChargeModuleAttr chargeAttr;

    /** 倒计时的提示音；来自型号音效块，见 {@link WarheadSubsystemStaticAttr.WarheadSoundAttr}。 */
    private final SoundEvent countdownBeep;

    /** 手动起爆频道表；空表表示本型号不接受信号起爆。 */
    private final List<String> controlInputs;

    /**
     * 本次锁存的归属者：手动起爆时是点火的玩家，碰撞触发时为 {@code null}。
     * <p>
     * 跨 tick 持有实体引用与 {@code AbstractSubsystem#lastDamageEvent} 同一口径；不进存档，
     * 世界重载后倒计时照常走，只是丢掉记功归属。</p>
     */
    @Nullable
    private Entity pendingOwner;

    /** 缺引信框的 WARN 只打一次：这条诊断服务的是不跑 {@code checkContent} 的第三方内容包。 */
    private boolean fuzeBindingWarned;

    /**
     * 倒计时剩余 tick 的表现快照，{@code -1} 表示没有倒计时。
     * <p>由 {@link #onTick()} 在两端各写一次。剩余量要减游戏时间，而那个字段由主线程维护、物理线程
     * 直接读会与写入撞上；因此它按业务 tick 采样，读数最多落后一拍。锁存与首份快照之间因此有一拍
     * 仍是 -1，{@code fuse} 在此期间没有读数，{@code has_subsystem_value} 为假。</p>
     */
    private volatile int fuseRemainingTicks = -1;

    /**
     * 下一声倒计时提示音的绝对游戏时间，{@link #NO_BEEP} 表示还没排期。
     * <p>只在客户端写：提示音是表现，服务端从不发声。锁存后第一条 {@link #onTick()} 把排期
     * 挪到当刻，因此第一声与锁存同 tick；起爆、锁存被清、或型号没配提示音时排期回到哨兵值，
     * 下一次锁存重新从"立刻响"开始。</p>
     */
    private long nextBeepAt = NO_BEEP;

    public WarheadSubsystem(ISubsystemHost owner, String name, WarheadSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        WarheadSubsystemStaticAttr staticAttr = attr.getStaticAttribute();
        this.fuzeAttr = staticAttr.getFuze();
        this.chargeAttr = staticAttr.getCharge();
        this.countdownBeep = staticAttr.getSounds().countdownBeep();
        this.controlInputs = List.copyOf(staticAttr.getControlInputs());
        synchedData.set(DATA_ARMED_ID, staticAttr.isDefaultArmed());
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

    // ==================== 同步与持久化 ====================

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_DETONATE_AT_ID, NO_COUNTDOWN);
        builder.define(DATA_ARMED_ID, true);
    }

    /**
     * 保存倒计时截止时间与保险状态。
     */
    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        data.putLong(TAG_DETONATE_AT, detonateAt());
        data.putBoolean(TAG_ARMED, isArmed());
        return data;
    }

    /**
     * 恢复倒计时截止时间与保险状态。旧存档缺失对应键时分别回退为无倒计时与型号 {@code default_armed}。
     */
    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        setDetonateAt(data.contains(TAG_DETONATE_AT) ? data.getLong(TAG_DETONATE_AT) : NO_COUNTDOWN);
        setArmed(data.contains(TAG_ARMED) ? data.getBoolean(TAG_ARMED) : attr.getStaticAttribute().isDefaultArmed());
    }

    // ==================== 生命周期 ====================

    /**
     * 挂上宿主时补一条"缺引信框"的 WARN。
     *
     * <p>引信框靠命中箱的 {@code module} 字段声明，缺了它碰撞这条途径永远不会被触发，而运行期
     * 没有任何现象可看——这正是 {@code checkContent} 要拦的那类静默失效。第三方内容包不跑那条
     * 检查，因此在这里兜底一次；第一方内容由 {@code checkContent} 在构建期拦下，不会走到这条日志。</p>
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
        if (host == null) return;
        var boxes = host.part.findHitBoxes(this);
        if (boxes.isEmpty()) return;
        for (HitBox box : boxes) {
            if (FUZE_MODULE.equals(box.getAttr().getModule())) return;
        }
        fuzeBindingWarned = true;
        MachineMax.LOGGER.warn(
                "弹头子系统 '{}-{}-{}' 没有任何 module 为 '{}' 的命中箱，碰撞不会触发它；"
                        + "请在命中箱上同时写 subsystem 与 module",
                host.part.name, host.name, getName(), FUZE_MODULE);
    }

    /**
     * 主线程业务 tick：先让框架处理摧毁/恢复边沿，再结算到期的倒计时。
     *
     * <p>顺序不能反：{@link AbstractSubsystem#onTick()} 里的摧毁边沿会调 {@link #onDestroyed()}，
     * 那条路径可能已经就地起爆并清掉了锁存；先查截止时间会让同一 tick 的损坏与到期各炸一次。</p>
     *
     * <p><b>调用线程：</b>主线程，双端都会进来；客户端只读同步值，不做任何写入。</p>
     */
    @Override
    public void onTick() {
        super.onTick();
        long at = detonateAt();
        // 表现读数在两端各采样：剩余量要减游戏时间，而那个字段由主线程维护，物理线程直接算会读到
        // 不确定的值。锁存到起爆之间最多差一个业务 tick，显示与动画都按这一拍取值。
        int remaining = at == NO_COUNTDOWN
                ? -1
                : (int) Math.clamp(at - getLevel().getGameTime(), 0L, (long) Integer.MAX_VALUE);
        fuseRemainingTicks = remaining;
        if (getLevel().isClientSide()) {
            // 提示音是纯客户端表现：排程与发声都在本端，服务端不参与
            tickCountdownBeep(remaining);
            return;
        }
        if (at == NO_COUNTDOWN) return;
        if (getLevel().getGameTime() < at) return;
        fireCharge(null, null, null);
    }

    // ==================== 倒计时提示音（客户端表现） ====================

    /**
     * 按剩余 tick 排一声倒计时提示音。
     *
     * <p>节拍由 {@link WarheadSubsystemStaticAttr.WarheadSoundAttr#beepIntervalTicks(int, int)}
     * 给出：剩余越多间隔越长，逼近起爆时收到一个 tick 一声。排期记的是"下一声的绝对游戏时间"，
     * 因此业务 tick 的相位不会累积成漂移；落后于排期时一个 tick 只补一声，不会因为卡顿补出一串。</p>
     *
     * <p>每一声的音调同样按剩余时间取（{@link WarheadSubsystemStaticAttr.WarheadSoundAttr#beepPitch(int, int)}），
     * 与节拍共用一条曲线：越逼近起爆又快又高。</p>
     *
     * <p><b>调用线程：</b>客户端主线程（{@link #onTick()} 的客户端分支），只读同步值与静态属性。</p>
     *
     * @param remainingTicks 距起爆还剩多少 tick；{@code -1} 表示没有倒计时
     */
    private void tickCountdownBeep(int remainingTicks) {
        if (remainingTicks < 0 || countdownBeep.getRange(1.0f) <= 0f) {
            // 还没有倒计时（未锁存、已起爆），或型号没配提示音（缺省空音效的半径为 0）：
            // 清掉排期，下一次锁存从"立刻响"开始；静默型号也不会每 tick 发一个空播包
            nextBeepAt = NO_BEEP;
            return;
        }
        long now = getLevel().getGameTime();
        // 排期为空表示这是本次倒计时的第一声：与锁存同一个业务 tick 响
        if (nextBeepAt == NO_BEEP) nextBeepAt = now;
        if (now < nextBeepAt) return;
        playCountdownBeep(remainingTicks);
        nextBeepAt = now + WarheadSubsystemStaticAttr.WarheadSoundAttr.beepIntervalTicks(
                remainingTicks, countdownTicks());
    }

    /**
     * 本次倒计时一共多少 tick，与 {@link #latchDetonation} 里把 {@code delay × 20} 取整到最近 tick 的口径一致。
     * <p>取整只影响节拍的插值起点；起爆时刻仍由截止时间决定，两者不会因为四舍五入而错开。</p>
     */
    private int countdownTicks() {
        return (int) Math.round(fuzeAttr.delay() / SECONDS_PER_TICK);
    }

    /**
     * 播放一声提示音：定点声源，位置取宿主质心。
     *
     * <p>走 {@link SpreadingSoundHelper} 的定点重载而不是动态声源重载：一次性短音没有跟随的必要，
     * 动态声源实例还会在每次播放后留下需要显式停止的句柄。可闻半径由音效事件的 {@code range} 决定。</p>
     *
     * <p>多普勒速度取宿主子零件的同步线速度：炸弹挂在飞行中的载具上、或正在坠落时，接近/远离
     * 听者的那一段移位本来就该有，和按倒计时升高的音调叠起来仍是"越来越近"的同一种听感。
     * 单位是<b>格/秒</b>（{@code getLinearVelocity()} 与 Spark-Core 的 {@code speed} 参数同单位）；
     * 走玩家位移那一路才需要 {@code × 20}。</p>
     *
     * @param remainingTicks 距起爆还剩多少 tick；音调按它与本次倒计时总长插值
     */
    private void playCountdownBeep(int remainingTicks) {
        SubPart host = getSubPart();
        if (host == null) return;
        // 参数顺序是 (…, 音高, 音量)，别把两个 1.0 互换
        float pitch = WarheadSubsystemStaticAttr.WarheadSoundAttr.beepPitch(
                remainingTicks, countdownTicks());
        SpreadingSoundHelper.playSpreadingSound(
                getLevel(), countdownBeep, SoundSource.NEUTRAL,
                SparkMathKt.toVec3(host.getPosition()), SparkMathKt.toVec3(host.getLinearVelocity()),
                pitch, 1.0f,
                SimulationScale.current().soundSpeed());
    }

    // ==================== 触发入口（物理线程） ====================

    /**
     * {@inheritDoc}
     * <p>撞到方块时锁存，目标记为该方块坐标。</p>
     */
    @Override
    public void onCollideWithBlock(PhysicsRigidBody subPartBody, PhysicsRigidBody blockBody, BlockPos blockPos,
                                   BlockState blockState, Vector3f relativeVelocity, Vector3f normal,
                                   Vector3f contactPoint, float impartAngle, HitBox hitBox, long manifoldPointId) {
        if (!isFuzeBox(hitBox)) return;
        if (!isTriggered(subPartBody, relativeVelocity, normal, manifoldPointId)) return;
        submitArm(null, null, blockPos);
    }

    /**
     * {@inheritDoc}
     * <p>撞到另一个零件时锁存，目标记为该零件。</p>
     */
    @Override
    public void onCollideWithPart(PhysicsRigidBody subPartBody, PhysicsRigidBody otherSubPartBody,
                                  Vector3f relativeVelocity, Vector3f normal, Vector3f contactPoint,
                                  float impartAngle, HitBox hitBox, HitBox otherHitBox, long manifoldPointId) {
        if (!isFuzeBox(hitBox)) return;
        if (!isTriggered(subPartBody, relativeVelocity, normal, manifoldPointId)) return;
        // 对方刚体未必是载具零件（也可能是投射物触发体一类的物理宿主），解析不到就只记空目标
        var otherOwner = PhysicsBodyExtensionKt.getOwner(otherSubPartBody);
        submitArm(null, otherOwner instanceof DestroyableObject obj ? obj : null, null);
    }

    /**
     * {@inheritDoc}
     * <p>撞到生物实体时锁存，目标记为该实体。</p>
     */
    @Override
    public void onCollideWithEntity(PhysicsRigidBody subPartBody, PhysicsRigidBody entityBody,
                                    Vector3f relativeVelocity, Vector3f normal, Vector3f contactPoint,
                                    float impartAngle, HitBox hitBox, long manifoldPointId) {
        if (!isFuzeBox(hitBox)) return;
        if (!isTriggered(subPartBody, relativeVelocity, normal, manifoldPointId)) return;
        var entityOwner = PhysicsBodyExtensionKt.getOwner(entityBody);
        submitArm(entityOwner instanceof Entity entity ? entity : null, null, null);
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

    // ==================== 锁存请求（物理线程 → 主线程） ====================

    /**
     * 把"锁存一次"提交给主线程。
     *
     * <p><b>起爆点不在回调里算了。</b>倒计时把起爆推迟到至少一个游戏 tick 之后，撞击瞬间的位姿
     * 到那时已经没有意义；起爆点改在主线程按宿主当时的同步位姿求，再按 {@code delay} 的零头
     * 沿速度外推（见 {@link #detonationOrigin(SubPart)}）。</p>
     *
     * <p><b>不需要自己维护待处理队列。</b>{@link SparkLevel#submitDeduplicatedTask} 就是物理线程到
     * 主线程的既有通道，同一个 {@code (phase, key)} 只会执行一次；一 tick 内多条接触因此收敛成
     * 一次锁存尝试，后续 tick 的接触由 {@link #isLatched()} 挡掉。</p>
     *
     * <p><b>调用线程：</b>物理线程。本方法不建实例、不发包、不写世界。</p>
     *
     * @param targetEntity    撞到的生物（撞方块/零件时为 {@code null}）
     * @param targetObject    撞到的载具零件（其它情况为 {@code null}）
     * @param targetBlockPos  撞到的方块坐标（其它情况为 {@code null}）
     */
    private void submitArm(@Nullable Entity targetEntity, @Nullable DestroyableObject targetObject,
                           @Nullable BlockPos targetBlockPos) {
        Level level = getLevel();
        if (level.isClientSide()) return;
        SparkLevel.submitDeduplicatedTask(level, armTaskKey(), PPhase.PRE,
                () -> latchDetonation(null, targetEntity, targetObject, targetBlockPos));
    }

    /** 去重键按弹头实例唯一：零件 UUID + 子零件名 + 子系统名。 */
    private String armTaskKey() {
        SubPart host = getSubPart();
        if (host == null) return "mm_warhead_" + getName();
        return "mm_warhead_" + host.part.uuid + "_" + host.name + "_" + getName();
    }

    // ==================== 锁存（主线程） ====================

    /**
     * 锁存一次起爆并启动倒计时。三条起爆途径（碰撞、信号、交互）都收敛到这里。
     *
     * <p>锁存是<b>一次性</b>的：已经锁存的弹头不再接受新的触发，后续命中既不重置倒计时也不改归属
     * （对应投射物引信"首次符合条件命中锁存"的口径）。</p>
     *
     * <p>资格判据只在锁存这一刻判一次：宿主还在、没有拆掉、没有摧毁、子系统启用、两个关键模块
     * 都还完好、耐久还没归零。锁存之后 {@code host.isDestroyed()} 不再影响倒计时——弹体被打烂
     * 只会让装药殉爆，不会让已经点着的引信停下来。</p>
     *
     * <p><b>调用线程：</b>主线程。</p>
     *
     * @param ownerEntity     手动起爆的操作者，碰撞触发时为 {@code null}
     * @param targetEntity    同一 tick 内起爆时要记下的撞击目标（延迟起爆时丢弃）
     * @param targetObject    同一 tick 内起爆时要记下的撞击零件
     * @param targetBlockPos  同一 tick 内起爆时要记下的撞击方块
     * @return 本次是否锁存成功；已锁存、已失效或保险未开时为 {@code false}
     */
    private boolean latchDetonation(@Nullable Entity ownerEntity,
                                    @Nullable Entity targetEntity, @Nullable DestroyableObject targetObject,
                                    @Nullable BlockPos targetBlockPos) {
        Level level = getLevel();
        if (level.isClientSide()) return false;
        SubPart host = getSubPart();
        if (host == null || host.isRemoved || host.isDestroyed()) return false;
        if (isLatched()) return false;
        // 停用、已摧毁或保险未解的弹头不接受任何触发。
        if (!isActive() || !isArmed()) return false;
        if (!isChargeIntact()) return false;

        // 倒计时取整到最近的 tick：时间误差因此不超过半 tick，剩下的零头交给起爆点的速度外推
        double ticks = fuzeAttr.delay() / SECONDS_PER_TICK;
        long wholeTicks = Math.round(ticks);
        pendingOwner = ownerEntity;
        setDetonateAt(level.getGameTime() + wholeTicks);
        if (wholeTicks > 0L) return true;

        // 落在当前 tick 上：立刻起爆，撞击目标与归属都还在手上，不必等下一轮 onTick
        fireCharge(targetEntity, targetObject, targetBlockPos);
        return true;
    }

    // ==================== 起爆 ====================

    /**
     * 执行一次起爆：清锁存 → 弹头置零 → 宿主自毁 → 跑装药效果。
     *
     * <p>先清锁存再执行：效果执行可能同步触发更多伤害结算，先落"已消耗"让整段执行期间任何重入
     * 路径（{@link #onTick()} 的到期结算、{@link #onDestroyed()} 的损坏分流）都不会二次起爆。</p>
     *
     * <p>先置零再执行：置零让宿主进入自毁链路（{@code postTick → checkDestroyed → 倒计时 → destroy}），
     * 不在当帧撕裂结构。</p>
     *
     * <p><b>调用线程：</b>主线程（{@code ExplosionManager#detonate} 内含发包与非线程安全的活跃表）。</p>
     *
     * @param targetEntity    撞击目标实体；延迟起爆与手动起爆时为 {@code null}（空爆）
     * @param targetObject    撞击目标零件；延迟起爆与手动起爆时为 {@code null}
     * @param targetBlockPos  撞击目标方块；延迟起爆与手动起爆时为 {@code null}
     */
    private void fireCharge(@Nullable Entity targetEntity, @Nullable DestroyableObject targetObject,
                            @Nullable BlockPos targetBlockPos) {
        Level level = getLevel();
        if (level.isClientSide()) return;

        // 先清锁存再判宿主：宿主已经被移除时锁存也必须落回"没有倒计时"，
        // 否则 onTick 会每 tick 重试一次这个再也做不完的起爆
        Entity owner = pendingOwner;
        pendingOwner = null;
        setDetonateAt(NO_COUNTDOWN);

        SubPart host = getSubPart();
        if (host == null || host.isRemoved) return;

        Vector3f origin = detonationOrigin(host);
        Set<PenetrationKey> ignoredKeys = collectIgnoredKeys(host);

        // 弹头置零：模块化子系统的耐久写入按现有耐久分摊，两个模块一起归零，shouldDestroy() 因此成立
        setDurability(0f);
        // 宿主自毁：交给既有的 postTick → checkDestroyed → 倒计时 → destroy 链路
        host.setDurability(0f);

        EffectContext context = new EffectContext(
                level, SparkMathKt.toVec3(origin), Vec3.ZERO,
                null, owner, host,
                targetEntity, targetObject, targetBlockPos,
                ignoredKeys);
        chargeAttr.warhead().apply(context);
    }

    /**
     * 起爆点：引信框所属子零件的质心 + 引信框局部形心的世界偏移，再按倒计时的零头沿该子零件速度外推。
     *
     * <p>引信框可以关联到同一 Part 的另一个子零件，此时位姿、旋转与速度取几何所属子零件，
     * 局部形心按它的质心坐标系旋转。位姿读的是<b>同步值</b>（{@link DestroyableObject#getPosition()} /
     * {@code getRotation()} / {@code getLinearVelocity()}）而不是刚体本身：服务端每 tick 在
     * {@code postTick} 把刚体位姿写进同一份同步数据，三项同源同刻，主线程读它们既不用跨线程
     * 同步刚体，也不会读到半更新的位姿。</p>
     *
     * <p>零头来自 {@code delay × 20} 的小数部分：倒计时只能按整 tick 走，那段不足一个 tick 的
     * 时间用宿主当时的速度补到位置上。外推只修正位置、不修正时间——它在零头为正时往前推、
     * 为负时往回推，绝对值不超过半 tick（25 ms）。</p>
     *
     * <p>找不到引信框时退回宿主质心：内容包把 {@code module} 写错或漏写时，至少炸在弹体中心。</p>
     *
     * @param host 宿主子零件
     * @return 世界坐标（新实例）
     */
    private Vector3f detonationOrigin(SubPart host) {
        HitBox fuzeBox = null;
        for (HitBox box : host.part.findHitBoxes(this)) {
            if (FUZE_MODULE.equals(box.getAttr().getModule())) {
                fuzeBox = box;
                break;
            }
        }
        SubPart geometryHost = fuzeBox == null ? host : fuzeBox.getSubPart();
        Vector3f origin = geometryHost.getPosition();
        if (fuzeBox != null) {
            origin.addLocal(MMMath.localVectorToWorldVector(fuzeBox.getLocalCenter(), geometryHost.getRotation()));
        }
        float lead = subTickLeadSeconds();
        if (lead != 0f) {
            origin.addLocal(geometryHost.getLinearVelocity().mult(lead));
        }
        return origin;
    }

    /**
     * 倒计时零头折算成秒：{@code (delay × 20 − round(delay × 20)) / 20}。
     *
     * <p>取值在 {@code [-0.025, 0.025]} 秒之间，即最多半 tick。{@code delay} 恰好落在整 tick 上
     * 时精确为 0，此时不做外推。</p>
     */
    private float subTickLeadSeconds() {
        double ticks = fuzeAttr.delay() / SECONDS_PER_TICK;
        double offsetTicks = ticks - Math.round(ticks);
        return (float) (offsetTicks * SECONDS_PER_TICK);
    }

    /**
     * 两个关键模块是否都还完好。
     *
     * <p>必须单独查模块而不是只看 {@link #isDestroyed()}：关键模块归零到子系统摧毁位翻转之间
     * 隔一个 tick 边沿，那段时间里子系统读起来仍是"未摧毁"，而弹头已经不该再响了。</p>
     */
    private boolean isChargeIntact() {
        return !isModuleGone(FUZE_MODULE) && !isModuleGone(CHARGE_MODULE);
    }

    /** 某个模块是否已经归零（不存在也算归零：内容包删掉模块时不该还能起爆）。 */
    private boolean isModuleGone(String moduleName) {
        SubModule module = getModule(moduleName);
        return module == null || module.isDestroyed();
    }

    /**
     * 本次爆炸要跳过的穿透键：本子系统的全部引信框与装药框。
     *
     * <p>起爆点取的是引信框的几何代表中心，几何上必然落在它内部：不豁免的话，爆炸射线自该点出发后
     * 第一次命中的就是引信那块壳，近场满值穿深要么把射线拦死、要么按 η 吃掉相当一部分能量；
     * 起点落在凸体内部时快照 {@code rayTest} 本身还是未定义行为。装药体同理——装药就是炸药，
     * 让它的壳对这次爆炸透明是合理的。</p>
     *
     * <p>豁免<b>全部</b>关联到本子系统的引信框与装药框，按 Part 全域收集：命中箱的几何可以分布在
     * 多个子零件上，每个穿透键登记在实际提供该几何的子零件下。</p>
     *
     * <p>零件上的其余命中箱（结构、装甲、其它子系统）照常参与穿透与伤害结算：整件放行等于让
     * 这块装甲对爆炸透明，与殉爆给弹药架的结论一致。</p>
     *
     * @param host 安装宿主子零件，用于定位所属 Part
     * @return 非空豁免键集合，每个键的 owner 是命中箱几何所属子零件
     */
    private Set<PenetrationKey> collectIgnoredKeys(SubPart host) {
        Set<PenetrationKey> ignored = new HashSet<>();
        for (HitBox box : host.part.findHitBoxes(this)) {
            String module = box.getAttr().getModule();
            if (FUZE_MODULE.equals(module) || CHARGE_MODULE.equals(module)) {
                ignored.add(new PenetrationKey(box.getSubPart(), box.getAttr().getId()));
            }
        }
        return ignored;
    }

    // ==================== 倒计时期间的损坏 ====================

    /**
     * 摧毁边沿：已锁存的弹头按损坏的模块分流，未锁存的弹头照旧沉默。
     *
     * <p>两种模块的物理结局不同，因此不能统一成"取消起爆"：</p>
     * <ul>
     *   <li><b>引信归零</b> → 雷管被诱爆。倒计时是电子/机械延时，雷管没了就只剩诱爆这一条路，
     *       立即按普通效果起爆。</li>
     *   <li><b>装药归零</b> → 装药自己殉爆。按 {@link CookoffComposition} 把装药折算成一次普通爆炸，
     *       只消耗装药，宿主零件存活。</li>
     * </ul>
     *
     * <p>两者同时归零时按引信处理（普通效果），因为一次命中打掉两个模块时玩家期望看到的是
     * 这枚弹头本来的效果。</p>
     *
     * <p><b>调用线程：</b>主线程（框架的摧毁边沿）。客户端只读同步值，直接返回。</p>
     */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        if (getLevel().isClientSide()) return;
        // 未锁存：打引信是哑弹、打装药是失效，都不起爆
        if (!isLatched()) return;
        if (isModuleGone(FUZE_MODULE)) {
            fireCharge(null, null, null);
        } else if (isModuleGone(CHARGE_MODULE)) {
            cookoffCharge();
        }
    }

    /**
     * 装药殉爆：把装药折算成一次普通爆炸。
     *
     * <p>与弹药架库存殉爆同一条口径（{@code RegenAmmoRackSubsystem#detonateStoredAmmo}）：
     * 起爆点取最近一次有效受击指认的命中箱形心，豁免那一块命中箱，归属取打坏本弹头的那一击的
     * causing entity，因此殉爆的记功沿伤害链继续传递。</p>
     *
     * <p>装药折算不出任何贡献时（例如它的世界效果不是爆炸）不起爆，也不消耗别的状态——
     * 没有可生成爆炸的东西，就没有殉爆。</p>
     *
     * <p><b>调用线程：</b>主线程（子系统摧毁边沿）。</p>
     */
    private void cookoffCharge() {
        CookoffComposition composition = new CookoffComposition();
        composition.addWarheads(List.of(chargeAttr.warhead()), 1);
        if (composition.isEmpty()) return;
        setDetonateAt(NO_COUNTDOWN);
        pendingOwner = null;
        Level level = getLevel();
        ExplosionManager.get(level).detonate(
                getLastDamageOrigin(), composition.toExplosionParams(), level.random.nextLong(),
                getCookoffIgnoredKeys(), getLastDamageAttacker());
    }

    // ==================== 手动起爆 ====================

    /**
     * 本型号声明的手动起爆频道；空表表示不接受任何信号起爆。
     *
     * <p>这里刻意<b>不</b>覆写 {@code acceptAllRoutingInput()}：发射器的空表表示"接受任意频道"，
     * 弹头必须相反——一旦起爆就是单向消耗，误接一条 {@code car_control} 会让车一踩油门自爆。
     * 想让它接受信号，就把频道名写进 {@code control_inputs}。</p>
     */
    @Override
    public List<String> getAcceptedChannels() {
        return controlInputs;
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return SIGNAL_PINS;
    }

    /**
     * 值车道：只消费 {@link SignalPins#ARMED} 布尔保险引脚。
     * 所有来源均已释放（{@code EmptySignal}）时保持当前保险状态不变，不因离座或断连自动翻转。
     */
    @Override
    public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
        if (getLevel().isClientSide()) return SignalResult.PASS;
        if (pin != SignalPins.ARMED || !controlInputs.contains(channelName)) return SignalResult.PASS;
        Boolean targetArmed = resolveArmedSignal();
        if (targetArmed != null) {
            setArmed(targetArmed);
            return SignalResult.CONSUME;
        }
        return SignalResult.PASS;
    }

    @Nullable
    private Boolean resolveArmedSignal() {
        Boolean bestValue = null;
        int bestPriority = Integer.MIN_VALUE;
        int bestTier = Integer.MIN_VALUE;
        ISignalSender bestSender = null;
        for (int i = 0; i < controlInputs.size(); i++) {
            SignalChannel slot = getSignalInputChannels().get(SignalPins.ARMED.slotKey(controlInputs.get(i)));
            if (slot == null || slot.isEmpty()) continue;
            int tier = controlInputs.size() - i;
            for (Map.Entry<ISignalSender, Object> entry : slot.entrySet()) {
                if (!(entry.getValue() instanceof Boolean value)) continue;
                ISignalSender sender = entry.getKey();
                int prio = slot.priorityOf(sender);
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

    /**
     * 事件车道：只消费 {@link SignalPins#DETONATE} 手动引爆事件，仅在 {@link #isArmed()} 为真时锁存。
     */
    @Override
    public void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                              @Nullable Object payload, int priority) {
        if (getLevel().isClientSide()) return;
        if (pin != SignalPins.DETONATE || !controlInputs.contains(channelName)) return;
        latchDetonation(sender.getSignalOperator(), null, null, null);
    }

    /**
     * 交互区能否把本弹头列为可点击目标：启用中、已解保险且尚未锁存。
     * 双端均读同步值，因此上保险后客户端自动隐藏交互提示，服务端点击复核同步拒绝。
     */
    @Override
    public boolean isInteractable() {
        return isActive() && isArmed() && !isLatched();
    }

    /**
     * 交互区直连起爆：把点它的实体当成点火者；上保险时拒绝锁存。
     */
    @Override
    public SignalResult onInteract(LivingEntity entity) {
        if (getLevel().isClientSide()) return SignalResult.PASS;
        return latchDetonation(entity, null, null, null) ? SignalResult.CONSUME : SignalResult.PASS;
    }

    // ==================== 保险与倒计时状态 ====================

    /** 当前是否已解保险（允许碰撞、信号与交互触发）。双端可读同步值。 */
    public boolean isArmed() {
        return synchedData.get(DATA_ARMED_ID);
    }

    /** 服务端写入保险状态；客户端只读同步值。已锁存倒计时不会因重新上保险而取消。 */
    public void setArmed(boolean armed) {
        if (!getLevel().isClientSide()) {
            synchedData.set(DATA_ARMED_ID, armed);
        }
    }

    /** 当前的绝对起爆时刻（游戏时间）；{@link #NO_COUNTDOWN} 表示没有倒计时。 */
    private long detonateAt() {
        return synchedData.get(DATA_DETONATE_AT_ID);
    }

    private void setDetonateAt(long at) {
        synchedData.set(DATA_DETONATE_AT_ID, at);
    }

    /** 是否已经触发并锁存（倒计时中或已到期）。 */
    public boolean isLatched() {
        return detonateAt() != NO_COUNTDOWN;
    }

    /** 本次锁存记录的点火归属实体（手动触发为操作者，碰撞触发或未锁存为 {@code null}）。 */
    @Nullable
    public Entity getPendingOwner() {
        return pendingOwner;
    }

    /**
     * 公开弹头保险与引信状态读数，供 MoLang {@code local.subsystem_value} 按本件实例读取。
     * <ul>
     *   <li>{@code armed}：保险状态，{@code 1} 已解保险、{@code 0} 已上保险。</li>
     *   <li>{@code latched}：引信锁存状态，{@code 1} 已触发（倒计时中或已到期）、{@code 0} 尚未触发。</li>
     *   <li>{@code fuse}：距起爆剩余 tick（非负）；无倒计时时缺读数（{@link Double#NaN}）。</li>
     * </ul>
     */
    @Override
    protected double readPresentationValue(String field) {
        if ("armed".equals(field)) return isArmed() ? 1.0 : 0.0;
        if ("latched".equals(field)) return isLatched() ? 1.0 : 0.0;
        if ("fuse".equals(field)) {
            int remaining = fuseRemainingTicks;
            return remaining < 0 ? Double.NaN : remaining;
        }
        return super.readPresentationValue(field);
    }
}
