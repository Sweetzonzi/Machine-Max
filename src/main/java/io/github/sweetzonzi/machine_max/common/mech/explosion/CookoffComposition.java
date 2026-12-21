package io.github.sweetzonzi.machine_max.common.mech.explosion;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.ExplosionWorldEffect;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.WorldEffect;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 殉爆合成器 — 把若干份 {@link CookoffContribution} 按实际数量合成一次普通爆炸的参数。
 *
 * <p>合成范围是<b>一个被摧毁的弹药库存子系统</b>（含发射器膛内至多一发，或飞行中被击毁的一发弹药的全部战斗部），
 * 其中的混装弹种全部合成一次。以 {@code i} 表示一项发射药或战斗部贡献、{@code nᵢ} 是它实际
 * 出现的次数，先累计三个中间量：</p>
 *
 * <pre>{@code
 * D = Σ nᵢ·dᵢ
 * S = Σ nᵢ·jᵢ²
 * W = Σ nᵢ·dᵢ·pᵢ
 *
 * J = √S
 * P = W / D        （D = 0 时 P = 0）
 * }</pre>
 *
 * <p>中间量必须整份库存结束后只开一次平方根、做一次加权平均：不能把中间已开根的冲量继续
 * 直接相加，也不能对中间穿深做无权平均。累计使用 {@code double}，构造
 * {@link ExplosionParams} 时再收窄到 {@code float}。</p>
 *
 * <p>映射到普通爆炸参数：{@code base_damage = D}、{@code base_impulse = J}、
 * {@code base_penetration = P}、{@code near_radius = 1 m}。绝对强度由这三个值承担，
 * 归一化总能量仍为 1，普通爆炸的场模型不因殉爆改变。</p>
 *
 * <p>硬截断半径取伤害等值线，只有伤害通道参与：</p>
 *
 * <pre>{@code
 * R = clamp(√(D / D_REF), r₀, R_MAX)
 * D_REF = 1.5 伤害点     r₀ = 1 m     R_MAX = 128 m
 * }</pre>
 *
 * <p>含义是"伤害场降到 {@code D_REF} 点/m² 迎流面积"的那个距离，按 {@code √D} 增长。冲量 {@code J}
 * 与穿深 {@code P} 不参与半径：冲量按 {@code 1/d} 衰减，是唯一能在远场压过伤害的通道，若也线性参与，
 * 一发大口径弹就会把半径推到公里级；两者仍照常作为 {@code base_impulse} 与 {@code base_penetration}
 * 进入场内结算。{@link #R_MAX} 是内容失误的安全阀，{@link #toExplosionParams()} 在触顶时输出一条 WARN。</p>
 *
 * <p>粒子缩放与屏幕空间火光都从同一个半径派生（见 {@link #particleScale()} 与
 * {@link #toExplosionParams()}），三处共用一套归一化。</p>
 *
 * <p><b>不变量：</b>同配方库存量 {@code N} 不改变合成穿深 {@code P}，伤害按 {@code N} 线性增长，
 * 冲量按 {@code √N} 增长；零伤害贡献不参与穿深加权，但可以单独提供冲量。只有冲量、没有伤害的合成
 * （{@code D = 0}、{@code J > 0}）半径落 {@code r₀} 地板——冲量不参与半径，它仍照常推进波前后的
 * 冲量结算。{@code D = 0} 且 {@code J = 0} 时 {@link #isEmpty()} 为真，调用方不得据此构造爆炸。</p>
 *
 * <p>本类是可变的累加器，只在一次主线程起爆提交内使用，不跨线程共享。</p>
 */
public final class CookoffComposition {

    // ==================== 公共标定常量 ====================

    /**
     * 公共参考半径 {@code r₀ = 1 m}：所有 {@link CookoffContribution} 字段的标定距离，
     * 同时是合成后普通爆炸的 {@code near_radius} 与截断半径的地板。
     * <p>
     * 参考距离固定为 1 m，库存量只通过 D、S、W 与 {@link #maxRadius()} 表现，
     * 不改变近场平台半径；伤害等值线不足 1 m 时截断半径取它，单发弹药因此不会被按量放大成大范围爆炸。
     */
    public static final double REFERENCE_RADIUS = 1.0;

    /**
     * 伤害等值线的参考密度（伤害点/m² 迎流面积）：截断半径取 {@code √(D / D_REF)}。
     * <p>
     * 由标定锚反推：7.62×54R 的单发发射药贡献 {@code d = 0.1}，1500 发时
     * {@code √(1500·d / D_REF) = 10 m}，故 {@code D_REF = 15·d = 1.5}。它同时是小口径与大弹链的
     * 共用锚点：{@code N} 发 7.62×54R 的半径恒为 {@code √(N/15)}，与小口径的库存量无关地单调。
     */
    public static final double D_REF = 15.0 * 0.1;

    /**
     * 截断半径的安全阀（m）。
     * <p>
     * 波前速度 1 m/tick，触顶时实例在 128 tick（6.4 s）后结束，仍是"一次爆炸占据画面"的量级。
     * 内容失误（把正常命中用的 {@code base_damage} 写进 {@code cookoff}）会得到公里级半径与分钟级实例，
     * 这个上界把它挡在此处，并让 {@link #toExplosionParams()} 留下一条 WARN。
     * <p>
     * 它只作用于殉爆合成，不进入 {@link ExplosionParams}：普通爆炸的 {@code max_radius} 是内容包
     * 手写的值，不应被全局上限改写。
     */
    public static final double R_MAX = 128.0;

    /**
     * 粒子缩放的参考半径（m）：截断半径等于它时 {@code particle_scale = 1}。
     * <p>
     * 取 10 m 即 1500 发 7.62×54R 的标定锚，使弹链殉爆保持首轮标定的粒子尺寸；口径更大或数量更多的
     * 库存按半径成比例放大。
     */
    public static final double PARTICLE_SCALE_REFERENCE_RADIUS = 10.0;

    /** 粒子缩放下限：极小的殉爆不至于缩成一个看不见的点。 */
    public static final float PARTICLE_SCALE_MIN = 0.25f;

    /** 粒子缩放上限：单发内容不会把烟团撑满视野。 */
    public static final float PARTICLE_SCALE_MAX = 6.0f;

    /** 殉爆起爆统一使用的粒子资源：{@code machine_max:blast_medium}，一次起爆只播放一次。 */
    public static final ResourceLocation BLAST_MEDIUM_PARTICLE =
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "blast_medium");

    // ==================== 火光推导常量 ====================

    /** 火光照射半径与截断半径之比：{@code R_light = 2R}。 */
    private static final double LIGHT_RADIUS_FACTOR = 2.0;

    /** 火光寿命与截断半径之比（tick/m）：{@code T = 2R}，即火球长到 {@code R} 的瞬间还剩一半亮度。 */
    private static final double LIGHT_TICKS_PER_METRE = 2.0;

    /** 火球核心半径与截断半径之比：{@code r = max(0.75 m, R/4)}。 */
    private static final double LIGHT_NEAR_FACTOR = 0.25;

    /**
     * 火球表面辐照度 {@code E_s}：球形源在自身核心处的辐照度，也是不同规模殉爆近场亮度的共同值。
     * <p>
     * 辐照度按 {@code I = E_s·r²} 反推，使 {@code r} 以内恒为 {@code E_s}：大殉爆的近场不变亮，
     * 只是照亮范围变大。若让辐照度按 {@code R²} 增长而近场半径不动，32 m 的殉爆在 1 m 处会达到
     * {@code 1280/0.5625 ≈ 2276}，车体轮廓整片过曝。
     * <p>
     * 20 是首轮观感锚点（深色表面 {@code lit ≈ 0.63}、草地 {@code ≈ 0.85}），合成曲线在
     * {@code e = 5–50} 之间很陡，实机标定时只调这一个数。
     */
    private static final float LIGHT_SURFACE_IRRADIANCE = 20f;

    // ==================== 累计量 ====================

    /** D = Σ nᵢ·dᵢ */
    private double damage;

    /** S = Σ nᵢ·jᵢ² */
    private double impulseSquared;

    /** W = Σ nᵢ·dᵢ·pᵢ */
    private double weightedPenetration;

    // ==================== 累计入口 ====================

    /**
     * 计入一份贡献一次。
     *
     * @param contribution 发射药或战斗部贡献；{@code null} 与零贡献都按无贡献处理
     */
    public void add(CookoffContribution contribution) {
        add(contribution, 1);
    }

    /**
     * 计入一份贡献 {@code count} 次。
     * <p>
     * 只累加中间量 D、S、W：同一发内的发射药与多个战斗部也只是多次调用本方法，
     * 整份库存结束后才由 {@link #totalDamage()}、{@link #impulse()}、{@link #penetration()}
     * 统一做一次开根与加权平均。
     *
     * @param contribution 发射药或战斗部贡献；{@code null} 或零贡献时不改变累计量
     * @param count        实际出现次数；{@code <= 0} 时不做任何事
     */
    public void add(CookoffContribution contribution, int count) {
        if (contribution == null || count <= 0) return;
        double n = count;
        damage += n * contribution.damage();
        impulseSquared += n * contribution.impulse() * contribution.impulse();
        weightedPenetration += n * contribution.damage() * contribution.penetration();
    }

    /**
     * 计入一份整发库存弹药的殉爆贡献：弹体发射药加各战斗部的被诱爆贡献，各乘以 {@code count}。
     *
     * @param type  弹种；{@code null}（内容包未定义该弹种）时不计贡献
     * @param count 该弹种在库存快照中的实际发数；{@code <= 0} 时不做任何事
     */
    public void addStoredRound(@Nullable ProjectileType type, int count) {
        if (type == null || count <= 0) return;
        add(type.getCookoff(), count);
        if (type instanceof BallisticProjectileType ballistic) {
            addWarheads(ballistic.getWarheads(), count);
        }
    }

    /**
     * 只计入战斗部的被诱爆贡献（飞行中被击毁的弹药不走发射药分支）。
     *
     * @param warheads 该弹种的战斗部列表；{@code null} 或空列表时不做任何事
     * @param count    每份战斗部贡献的重复次数；{@code <= 0} 时不做任何事
     */
    public void addWarheads(@Nullable List<WorldEffect> warheads, int count) {
        if (warheads == null || warheads.isEmpty() || count <= 0) return;
        for (WorldEffect warhead : warheads) {
            if (warhead instanceof ExplosionWorldEffect blast) {
                add(blast.cookoff(), count);
            }
        }
    }

    // ==================== 合成量 ====================

    /** {@code D = Σ nᵢ·dᵢ}，即合成后的 {@code base_damage}。 */
    public double totalDamage() {
        return damage;
    }

    /** {@code J = √S}，即合成后的 {@code base_impulse}。 */
    public double impulse() {
        return Math.sqrt(impulseSquared);
    }

    /** {@code P = W / D}，即合成后的 {@code base_penetration}；{@code D = 0} 时为 0。 */
    public double penetration() {
        return damage > 0.0 ? weightedPenetration / damage : 0.0;
    }

    /**
     * 是否没有可生成爆炸的贡献。
     * <p>
     * {@code D = J = 0} 时不存在伤害或冲量，按合成规则不构造爆炸（{@code P} 在 {@code D = 0}
     * 时也为零）。只有穿深贡献、没有伤害与冲量的弹药组合同样属于空合成。
     */
    public boolean isEmpty() {
        return damage == 0.0 && impulseSquared == 0.0;
    }

    /**
     * 截断半径（m）：{@code clamp(√(D / D_REF), r₀, R_MAX)}。
     * <p>
     * 只有伤害通道参与，地板与上限见 {@link #REFERENCE_RADIUS} 与 {@link #R_MAX}。
     *
     * @return 截断半径（m），落在 {@code [1, 128]}
     */
    public double maxRadius() {
        return Math.min(Math.max(rawRadius(), REFERENCE_RADIUS), R_MAX);
    }

    /** 未收敛的伤害等值线半径（m）：{@code √(D / D_REF)}；{@code D = 0} 时为 0。 */
    private double rawRadius() {
        return Math.sqrt(damage / D_REF);
    }

    /**
     * 粒子缩放：{@code clamp(R / 10 m, 0.25, 6)}。
     * <p>
     * 与截断半径同源，粒子大小因此与爆炸范围永远成比例。该缩放只进入粒子表现，
     * 逻辑 {@code near_radius} 恒为 {@link #REFERENCE_RADIUS}。
     *
     * @return 粒子缩放系数，落在 {@code [0.25, 6]}
     */
    public float particleScale() {
        double scale = maxRadius() / PARTICLE_SCALE_REFERENCE_RADIUS;
        return (float) Math.min(Math.max(scale, PARTICLE_SCALE_MIN), PARTICLE_SCALE_MAX);
    }

    /**
     * 构造一次普通爆炸的参数。
     *
     * <p>波前速度与表现取固定值：{@code front_speed = 20.0 m/s}、粒子仅
     * {@code machine_max:blast_medium}、火光由 {@link #cookoffLight(double)} 从截断半径派生。
     * {@code destroy_blocks}、{@code drop_items} 与 {@code causes_fire} 沿用普通参数类型的缺省策略，
     * 不从参与合成的各战斗部做布尔合并或继承其正常引爆设置；{@code block_damage_factor} 同样取缺省
     * {@link ExplosionParams#DEFAULT_BLOCK_DAMAGE_FACTOR}——一次殉爆可能是多种弹药合成的，各发的地形破坏倍率
     * 之间没有可比较的权重去加权，所以这个字段不参与合成，殉爆弹坑只由全局档位决定。</p>
     *
     * <p>伤害类型固定为 {@link io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes#COOKOFF}：
     * 命中箱据此在 {@code impact_modifiers} 之上再乘
     * {@link HitBox#COOKOFF_IMPACT_MULTIPLIER}
     * （10），使真实弹仓的殉爆必然掀开挂载件。该倍率与连接点完整性解耦——把座圈
     * 抬到多高都不改变"殉爆掀炮塔"这一条，只改变常规炮弹要几发才能震掉。</p>
     *
     * <p>截断半径触顶（{@code √(D/D_REF) > }{@link #R_MAX}）时输出一条 WARN：半径按上限收敛，
     * 实例不会再变成分钟级，但内容侧的 {@code cookoff.damage} 值得复核。</p>
     *
     * <p>调用方必须先确认 {@link #isEmpty()} 为 {@code false}；本方法在空合成时也会返回一份
     * {@code base_damage = base_impulse = 0} 的参数，但那样没有可结算的效果。</p>
     *
     * @return 可交给 {@link ExplosionManager#detonate} 的普通爆炸参数
     */
    public ExplosionParams toExplosionParams() {
        double radius = maxRadius();
        if (rawRadius() > R_MAX) {
            MachineMax.LOGGER.warn("殉爆截断半径触顶：伤害合成 D={} 给出 {} m，按上限 {} m 收敛；"
                    + "请复核 cookoff.damage 贡献", damage, rawRadius(), R_MAX);
        }
        return new ExplosionParams(
                (float) penetration(),
                (float) damage,
                (float) impulse(),
                (float) REFERENCE_RADIUS,
                (float) radius,
                20.0f,
                true,
                ExplosionParams.DEFAULT_BLOCK_DAMAGE_FACTOR,
                ExplosionParams.DEFAULT_SPALL_PENETRATION_MULTIPLIER,
                false,
                false,
                List.of(BLAST_MEDIUM_PARTICLE),
                particleScale(),
                MMDamageTypes.COOKOFF,
                cookoffLight(radius));
    }

    /**
     * 由截断半径派生本次殉爆的火光：照射半径、寿命、近场半径与辐照度。
     *
     * <p>四个量都由同一个 {@code R} 给出，观感因此在各口径之间连续：</p>
     * <ul>
     *   <li>照射半径 {@code R_light = 2R}：火球边缘处的窗 {@code w(d) = (1 − (d/R_light)⁴)²} 为
     *       {@code 0.879}，光斑不会比火球自己先暗掉；</li>
     *   <li>寿命 {@code T = 2R} tick：波前 1 m/tick，火球长到 {@code R} 用 {@code R} tick，
     *       此时还剩一半亮度（包络 {@code 1 − u²(3−2u)} 在 {@code u = 0.5} 处为 0.5）；</li>
     *   <li>近场半径 {@code r = max(0.75 m, R/4)}：光源自身的球半径，也就是火球核心的半径；</li>
     *   <li>辐照度 {@code I = E_s·r²}：球面源在半径处恒为 {@link #LIGHT_SURFACE_IRRADIANCE}，
     *       大殉爆的照亮范围变大而近场不变亮。</li>
     * </ul>
     *
     * <p>三个上限（64 m / 4096 / 200 tick）是 {@link ExplosionLightParams} 的既有内容边界，
     * 这里先收敛再构造，避免走紧凑构造器的静默收敛。</p>
     *
     * @param radius 截断半径（m），{@code [1, 128]}
     * @return 本次殉爆的火光参数
     */
    private static ExplosionLightParams cookoffLight(double radius) {
        double nearRadius = Math.max(ExplosionLightParams.DEFAULT_NEAR_RADIUS_M, radius * LIGHT_NEAR_FACTOR);
        float lightRadius =
                (float) Math.min(radius * LIGHT_RADIUS_FACTOR, ExplosionLightParams.MAX_RADIUS_M);
        float intensity =
                (float) Math.min(LIGHT_SURFACE_IRRADIANCE * nearRadius * nearRadius,
                        ExplosionLightParams.MAX_INTENSITY);
        int ticks = (int) Math.min(
                Math.max(Math.round(radius * LIGHT_TICKS_PER_METRE), ExplosionLightParams.DEFAULT.durationTicks()),
                ExplosionLightParams.MAX_DURATION_TICKS);
        return new ExplosionLightParams(
                true,
                ExplosionLightParams.DEFAULT.colorRgb(),
                lightRadius,
                (float) nearRadius,
                intensity,
                ExplosionLightParams.DEFAULT.glow(),
                ExplosionLightParams.DEFAULT.glare(),
                ticks);
    }
}
