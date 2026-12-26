package io.github.sweetzonzi.machine_max.util.mechanic;

import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.Tags;

import static java.lang.Math.cos;
import static java.lang.Math.log10;

/**
 * 此类中集中收纳了本模组与护甲有关的机理公式，方便管理与调用
 *
 * @author 甜粽子
 */
public class ArmorUtil {

    /** 完整铁块的单位长度等效防护，mm RHA/m，也是方块稳定消耗倍率的基准。 */
    private static final float IRON_BLOCK_RHA_PER_METER = 90f;

    // ==================== 跳弹与碾压常量 ====================

    /** 跳弹起始角（与法线夹角，度）—— 小于此角不可能跳弹 */
    public static final float RICOCHET_MIN_ANGLE = 45f;
    /** 跳弹峰值角（与法线夹角，度）—— 到达此角跳弹概率为 100%（不计碾压时） */
    public static final float RICOCHET_MAX_ANGLE = 90f;

    /** 口径碾压系数：口径 / 装甲RHA > 此值时免疫跳弹 */
    private static final float CALIBER_OVERMATCH_RATIO = 2f;
    /** 穿深碾压系数：有效穿深 / 装甲RHA > 此值时免疫跳弹 */
    private static final float PEN_OVERMATCH_RATIO = 1.5f;

    // ==================== 跳弹与碾压 ====================

    /**
     * 角度因子：入射角在 [{@link #RICOCHET_MIN_ANGLE}, {@link #RICOCHET_MAX_ANGLE}] 间线性映射到 [0, 1]。
     * 不在该区间内时 clamp 到边界。
     */
    private static float computeAngleFactor(float impactAngleDeg) {
        if (impactAngleDeg <= RICOCHET_MIN_ANGLE) return 0f;
        if (impactAngleDeg >= RICOCHET_MAX_ANGLE) return 1f;
        return (impactAngleDeg - RICOCHET_MIN_ANGLE) / (RICOCHET_MAX_ANGLE - RICOCHET_MIN_ANGLE);
    }

    /**
     * 碾压判定：口径或穿深远超装甲厚度时，弹体可无视跳弹直接击穿。
     * <p>
     * 双维度独立检查，满足任一即碾压：
     * <ul>
     *   <li>口径维度：弹丸口径 &gt; {@link #CALIBER_OVERMATCH_RATIO} × 装甲RHA</li>
     *   <li>穿深维度：有效穿深 &gt; {@link #PEN_OVERMATCH_RATIO} × 装甲RHA</li>
     * </ul>
     *
     * @param caliberMm   弹丸口径（mm）
     * @param effectivePen 目标侧修正后的有效穿深（mm RHA）
     * @param armorRha     目标装甲 RHA（mm）
     * @return true 表示碾压——免疫跳弹
     */
    public static boolean isOvermatched(float caliberMm, float effectivePen, float armorRha) {
        if (armorRha <= 0) return true;
        if (caliberMm > armorRha * CALIBER_OVERMATCH_RATIO) return true;
        if (effectivePen > armorRha * PEN_OVERMATCH_RATIO) return true;
        return false;
    }

    /**
     * 跳弹概率判定：基于入射角计算概率，碾压时直接免疫跳弹。
     * <p>
     * 判定逻辑：
     * <ol>
     *   <li>入射角 ≤ {@link #RICOCHET_MIN_ANGLE} → 不可能跳弹</li>
     *   <li>{@link #isOvermatched} → 碾压免跳</li>
     *   <li>否则按线性角度因子随机判定</li>
     * </ol>
     *
     * @param impactAngleDeg 入射角（与法线夹角，度），0=直射 90=掠射
     * @param caliberMm      弹丸口径（mm）
     * @param effectivePen   目标侧修正后的有效穿深（mm RHA）
     * @param armorRha       目标装甲 RHA（mm）
     * @return true 表示跳弹
     */
    public static boolean shouldRicochet(float impactAngleDeg, float caliberMm, float effectivePen,
                                          float armorRha) {
        if (impactAngleDeg <= RICOCHET_MIN_ANGLE) return false;
        if (isOvermatched(caliberMm, effectivePen, armorRha)) return false;
        float ricochetProb = computeAngleFactor(impactAngleDeg);
        return (float) Math.random() < ricochetProb;
    }

    // ==================== 等效护甲 ====================

    /**
     * 角度效应允许的最小入射余弦。
     * <p>
     * 掠射时 {@code 1/cos} 发散，超过约 78.5°（cos = 0.2）后等效厚度不再继续增大，
     * 后续的防护由跳弹判定承担。
     */
    public static final float MIN_ANGLE_COS = 0.2f;

    /**
     * 计算入射角（弧度制）——速度方向与命中面法线的夹角，0 表示垂直入射。
     * <p>
     * 取绝对值，因此从背面命中与从正面命中得到相同的角度。
     * 任一方量为零（例如原版伤害没有弹道信息）时返回 0，即按垂直入射处理。
     *
     * @param velocity 命中速度方向（世界坐标，无需归一化）
     * @param normal   命中面法线（世界坐标，无需归一化）
     * @return 入射角弧度，范围 [0, π/2]；缺少几何信息时为 0
     */
    public static float getImpactAngle(Vec3 velocity, Vec3 normal) {
        if (velocity == null || normal == null) return 0f;
        double velocityLenSqr = velocity.lengthSqr();
        double normalLenSqr = normal.lengthSqr();
        if (velocityLenSqr < 1e-12 || normalLenSqr < 1e-12) return 0f;
        double cosTheta = Math.abs(velocity.dot(normal)) / Math.sqrt(velocityLenSqr * normalLenSqr);
        if (Double.isNaN(cosTheta)) return 0f;
        return (float) Math.acos(Math.clamp(cosTheta, 0.0, 1.0));
    }

    /**
     * 考虑入射角的影响，计算不同入射角下的等效护甲水平。
     * <p>
     * 公式为 {@code armor / max(|cos(angle)|, }{@link #MIN_ANGLE_COS}{@code )}，
     * 角度为 NaN 时按垂直入射处理。
     *
     * @param pArmor 基础护甲水平
     * @param pAngle 弧度制入射角(投射物速度方向与装甲法线方向的夹角)
     * @return 等效护甲水平
     */
    public static float getEquivalentArmor(float pArmor, float pAngle) {
        double cosTheta = Math.abs(cos(pAngle));
        if (!Double.isFinite(cosTheta)) return pArmor;
        return (float) (pArmor / Math.max(cosTheta, MIN_ANGLE_COS));
    }

    /**
     * 方块护甲为 {@code 100 × log10(抗爆性 + 1) × log10(硬度 + 1.001)}。
     * 硬度小于零表示不可破坏；不可破坏或属性非有限／为负时返回 {@link Float#MAX_VALUE}。
     * 该有限哨兵值阻止弹丸穿透，也允许爆炸侧安全地乘以零倍率。
     *
     * @return 给定方块的护甲水平
     */
    public static float getBlockArmor(BlockGetter level, BlockState blockState, BlockPos blockPos) {
        float hardness = blockState.getDestroySpeed(level, blockPos);
        float resistance = blockState.getBlock().getExplosionResistance();
        if (!Float.isFinite(hardness) || hardness < 0f
                || !Float.isFinite(resistance) || resistance < 0f) {
            return Float.MAX_VALUE;
        }
        return (float) (100f * log10(resistance + 1.0) * log10(1.001 + hardness));
    }

    /**
     * 物理线程或主线程查询投射物穿过一格完整材料消耗的穿深。只读给定状态及其通用标签，
     * 实际路径长度和残余实体占比由微体素遍历计算。爆炸、碰撞与射线使用 {@link #getBlockArmor}。
     *
     * @param level 传给方块硬度查询的世界视图
     * @param state 切片中的方块状态
     * @param pos 状态所在的世界格坐标
     * @return 每格材料的等效抗穿值，单位 mm RHA。空气为零，不可破坏或属性非法时返回有限挡停哨兵
     */
    public static float getProjectileBlockArmor(BlockGetter level, BlockState state, BlockPos pos) {
        if (state.isAir()) return 0f;
        float hardness = state.getDestroySpeed(level, pos);
        float resistance = state.getBlock().getExplosionResistance();
        if (!Float.isFinite(hardness) || hardness < 0f || !Float.isFinite(resistance) || resistance < 0f) {
            return Float.MAX_VALUE;
        }

        // 常见地层直接取标定值，连续实心切片无需反复求对数。
        if (state.is(Blocks.STONE)) return 40f;
        if (state.is(BlockTags.DIRT) || state.is(Blocks.DIRT_PATH)) return 24f;
        if (state.is(BlockTags.SAND) || state.is(Tags.Blocks.SANDS)) return 22f;
        if (state.is(Tags.Blocks.GRAVELS)) return 26f;
        if (state.is(BlockTags.LOGS)) return 16f;
        if (state.is(BlockTags.PLANKS)) return 12f;
        if (state.is(BlockTags.LEAVES)) return 0.5f;
        if (state.is(Tags.Blocks.CONCRETES)) return 48f;
        if (state.is(Tags.Blocks.OBSIDIANS)) return 200f;

        // 极高抗爆性也可能仅为保护机器设置。通用强度封顶，特殊高强材料由两项属性共同确认。
        if (hardness >= 50f && resistance >= 1000f) return 200f;
        float strength = Math.min(60, Math.round(2.0 + (16.0 * Math.log1p(hardness)
                + 6.0 * Math.log1p(Math.min(resistance, 12f))) / Math.log(2.0)));
        SoundType sound = state.getSoundType();
        if (state.is(BlockTags.ICE)) return strength;
        if (state.is(Tags.Blocks.GLASS_BLOCKS) || state.is(Tags.Blocks.GLASS_PANES) || sound == SoundType.GLASS) {
            return Math.max(2f, strength - 9f);
        }
        if (state.is(BlockTags.WOOL) || state.is(BlockTags.WOOL_CARPETS) || sound == SoundType.WOOL) return 5f;
        if (state.is(BlockTags.SNOW) || sound == SoundType.SNOW || sound == SoundType.POWDER_SNOW) return 3f;
        if (isProjectileMetal(state)) {
            if (state.is(Tags.Blocks.STORAGE_BLOCKS_IRON)) return IRON_BLOCK_RHA_PER_METER;
            if (state.is(Tags.Blocks.STORAGE_BLOCKS_COPPER) || sound == SoundType.COPPER
                    || sound == SoundType.COPPER_GRATE || sound == SoundType.COPPER_BULB) return 70f;
            return 1.5f * strength;
        }
        if (sound == SoundType.WOOD || sound == SoundType.NETHER_WOOD || sound == SoundType.BAMBOO_WOOD
                || sound == SoundType.CHERRY_WOOD) return Math.clamp(Math.round(strength * 0.3f), 2, 16);
        if (sound == SoundType.SAND || sound == SoundType.SOUL_SAND) return Math.max(22f, strength);
        if (sound == SoundType.GRAVEL || sound == SoundType.MUD || sound == SoundType.ROOTED_DIRT
                || state.is(BlockTags.MINEABLE_WITH_SHOVEL)) return Math.max(24f, strength);
        return strength;
    }

    /**
     * 任意线程按单种方块的单位防护计算稳定消耗。混合切片先分别开方，再按实心占比加权。
     *
     * @param armorPerMeter 单种可穿行方块的非负等效防护，mm RHA/m，取自 {@link #getProjectileBlockArmor}
     * @return 每毫米实距消耗的稳定距离，铁块为 1，高防护方块可大于 1
     */
    public static double projectileStabilityWeight(float armorPerMeter) {
        return Math.sqrt((double) armorPerMeter / IRON_BLOCK_RHA_PER_METER);
    }

    /**
     * 物理线程和客户端主线程共用的金属判据，供抗穿强度推导和命中火星分派使用。
     *
     * @param state 命中时的地表状态
     * @return 具有金属储存块标签或金属类声音时为真
     */
    public static boolean isProjectileMetal(BlockState state) {
        SoundType sound = state.getSoundType();
        return sound == SoundType.METAL || sound == SoundType.ANVIL || sound == SoundType.CHAIN
                || sound == SoundType.NETHERITE_BLOCK || sound == SoundType.COPPER
                || sound == SoundType.COPPER_GRATE || sound == SoundType.COPPER_BULB
                || state.is(Tags.Blocks.STORAGE_BLOCKS_IRON) || state.is(Tags.Blocks.STORAGE_BLOCKS_COPPER)
                || state.is(Tags.Blocks.STORAGE_BLOCKS_GOLD) || state.is(Tags.Blocks.STORAGE_BLOCKS_NETHERITE);
    }

    // ==================== 材质装甲系数 ====================

    /**
     * 耐久衰减后的抗穿系数：
     * {@code decay_rha + (rha − decay_rha) × ratio^decay_power}。
     *
     * <p>{@code rha} 与 {@code decay_rha} 都是相对厚度的系数，毫米数由调用方的厚度提供
     * （碰撞箱用 {@link HitBoxAttr#thickness}，
     * 履带用 {@code thickness_mm}）。</p>
     *
     * @param armor 材质装甲属性
     * @param ratio 当前耐久比例，0~1
     * @return 抗穿系数
     */
    public static float rhaCoeff(MaterialAttr.ArmorAttr armor, float ratio) {
        float clamped = Math.clamp(ratio, 0f, 1f);
        return armor.decay_rha() + (armor.rha() - armor.decay_rha())
                * (float) Math.pow(clamped, armor.decay_power());
    }

    /**
     * 等效护甲厚度（mm RHA）：{@code thicknessMm × rhaCoeff(ratio)}。
     *
     * @param armor       材质装甲属性
     * @param thicknessMm 装甲厚度（毫米）
     * @param ratio       当前耐久比例，0~1
     * @return 等效护甲厚度
     */
    public static float rha(MaterialAttr.ArmorAttr armor, float thicknessMm, float ratio) {
        return thicknessMm * rhaCoeff(armor, ratio);
    }

    /**
     * 耐久衰减后的线性减伤：{@code decay_dmg_resist + (dmg_resist − decay_dmg_resist) × ratio^decay_power}。
     *
     * @param armor 材质装甲属性
     * @param ratio 当前耐久比例，0~1
     * @return 线性减伤值
     */
    public static float resist(MaterialAttr.ArmorAttr armor, float ratio) {
        float clamped = Math.clamp(ratio, 0f, 1f);
        return armor.decay_dmg_resist() + (armor.dmg_resist() - armor.decay_dmg_resist())
                * (float) Math.pow(clamped, armor.decay_power());
    }

    /**
     * 耐久衰减后的伤害乘数：{@code decay_dmg_mult + (dmg_mult − decay_dmg_mult) × ratio^decay_power}。
     *
     * @param armor 材质装甲属性
     * @param ratio 当前耐久比例，0~1
     * @return 伤害乘数
     */
    public static float mult(MaterialAttr.ArmorAttr armor, float ratio) {
        float clamped = Math.clamp(ratio, 0f, 1f);
        return armor.decay_dmg_mult() + (armor.dmg_mult() - armor.decay_dmg_mult())
                * (float) Math.pow(clamped, armor.decay_power());
    }
}
