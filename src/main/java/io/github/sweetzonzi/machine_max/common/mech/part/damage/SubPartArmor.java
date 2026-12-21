package io.github.sweetzonzi.machine_max.common.mech.part.damage;

import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import net.minecraft.world.damagesource.DamageSource;
import org.jetbrains.annotations.Nullable;

/**
 * 计算子零件的有效装甲、穿甲结果与耐久伤害。主线程与物理线程都可查询。
 * 履带扇区会随运动改变，因此每次查询都读取宿主当前的履带和命中箱。
 * 组合判定通过宿主的弹道接口调用各步骤，允许子类覆写单项规则。
 */
public final class SubPartArmor {
    private final SubPart owner;

    /**
     * 主线程构造子零件时绑定装甲查询的宿主。
     *
     * @param owner 提供命中箱、履带与耐久的子零件
     */
    public SubPartArmor(SubPart owner) {
        this.owner = owner;
    }

    /**
     * 主线程或物理线程判断履带能否提供装甲与轮面接触材料。
     *
     * @param track 当前履带，未安装时为 null
     * @return 仅当履带已建造、未释放且未断带时为 true
     */
    public static boolean hasLiveTrack(@Nullable TrackLink track) {
        return track != null && !track.isDisposed() && track.isBuilt() && !track.isBroken();
    }

    /**
     * 主线程或物理线程解析本次命中的装甲箱。协议外伤害缺少命中几何时取宿主最厚的命中箱。
     *
     * @param owner 受击子零件
     * @param ctx 本次命中的弹道上下文
     * @return 上下文指定的命中箱或宿主最厚的命中箱，二者都缺失时为 null
     */
    @Nullable
    static HitBox findHitBox(SubPart owner, BFDamageContext ctx) {
        HitBox hitBox = ctx.extensions().get(MMDamageExtensions.HIT_BOX);
        return hitBox != null ? hitBox : owner.findStrongestHitBox();
    }

    /**
     * 主线程或物理线程按入射角修正等效装甲。角度效应只计入防护侧。
     *
     * @param ctx 含入射速度和接触法线的弹道上下文
     * @return 等效装甲厚度，单位为 mm RHA，缺少入射几何或未启用角度效应时按垂直入射计算
     */
    public float getRHA(BFDamageContext ctx) {
        HitBox hitBox = findHitBox(owner, ctx);
        float verticalRha = owner.getRHA(hitBox);
        if (!owner.armorMaterial(hitBox).armor().angleEffect()) return verticalRha;
        return ArmorUtil.getEquivalentArmor(verticalRha,
                ArmorUtil.getImpactAngle(ctx.hitVelocity(), ctx.hitNormal()));
    }

    /**
     * 主线程或物理线程按耐久衰减计算垂直防护。履带包覆成员轮时使用命中时该轮对应的材料扇区。
     *
     * @param hitBox 几何命中箱，缺少时仅计算履带防护
     * @return 垂直等效厚度，单位为 mm RHA，无可用装甲层时为 0
     */
    public float getRHA(@Nullable HitBox hitBox) {
        TrackLink track = owner.trackLink;
        if (hasLiveTrack(track)) {
            return ArmorUtil.rha(track.attr().armor(), track.attr().thicknessMm(),
                    track.sectorRatio(owner));
        }
        return hitBox == null ? 0f : hitBox.getRHA(owner);
    }

    /**
     * 主线程或物理线程查询命中最先接触的装甲材料。完好的履带覆盖成员轮的全部命中箱。
     *
     * @param hitBox 几何命中箱，允许缺失
     * @return 履带或命中箱的有效材质，两者均不可用时返回默认材质
     */
    public MaterialAttr armorMaterial(@Nullable HitBox hitBox) {
        TrackLink track = owner.trackLink;
        if (hasLiveTrack(track)) return track.attr().material();
        return hitBox == null ? MaterialAttr.DEFAULT : hitBox.attr.getEffectiveMaterial();
    }

    /**
     * 主线程或物理线程读取产片模型使用的装甲层物理厚度，独立于穿甲判定的等效厚度。
     *
     * @param hitBox 几何命中箱，允许缺失
     * @return 实际厚度，单位为 mm，无可用装甲层时为 0
     */
    public float armorThicknessMm(@Nullable HitBox hitBox) {
        TrackLink track = owner.trackLink;
        if (hasLiveTrack(track)) return track.attr().thicknessMm();
        return hitBox == null ? 0f : hitBox.attr.thickness;
    }

    /**
     * 主线程或物理线程依次施加条件修正、线性减伤与倍率，按当前履带扇区或子零件的耐久比例计算。
     *
     * @param hitBox 几何命中箱，允许缺失
     * @param source 伤害来源
     * @param amount 装甲修正前的伤害量，单位为耐久点
     * @return 装甲修正后的伤害量，线性减伤完全抵消时为 0
     */
    public float modifyArmorDamage(@Nullable HitBox hitBox, DamageSource source, float amount) {
        MaterialAttr.ArmorAttr armor = owner.armorMaterial(hitBox).armor();
        TrackLink track = owner.trackLink;
        float ratio = hasLiveTrack(track)
                ? track.sectorRatio(owner)
                : owner.getMaxDurability() > 0f ? Math.clamp(owner.getDurability() / owner.getMaxDurability(), 0f, 1f) : 1f;
        float dmg = armor.damageModifiers().apply(source, amount);
        dmg = Math.max(0f, dmg - ArmorUtil.resist(armor, ratio));
        return dmg * ArmorUtil.mult(armor, ratio);
    }

    /**
     * 主线程或物理线程判断上下文是否来自普通物理碰撞。
     *
     * @param ctx 弹道上下文
     * @return 碰撞标志明确为 true 时跳过弹道穿甲和跳弹判定
     */
    private static boolean isCollisionImpact(BFDamageContext ctx) {
        return Boolean.TRUE.equals(ctx.extensions().get(MMDamageExtensions.COLLISION_IMPACT));
    }

    /**
     * 主线程或物理线程应用履带或命中箱的穿深修正。上下文保存原始穿深，调用方不能预先施加同一修正。
     *
     * @param ctx 命中上下文，穿深单位为 mm RHA
     * @return 本装甲层的有效穿深，单位为 mm RHA
     */
    public float modifyPenetration(BFDamageContext ctx) {
        TrackLink track = owner.trackLink;
        if (hasLiveTrack(track)) {
            return track.attr().armor().piercingModifiers().apply(ctx.source(), ctx.penetration());
        }
        HitBox hitBox = findHitBox(owner, ctx);
        return hitBox.modifyPiercing(ctx.source(), ctx.penetration());
    }

    /**
     * 主线程或物理线程先判跳弹，再由宿主判定是否击穿。普通碰撞跳过随机判定。
     *
     * @param ctx 当前层的命中上下文
     * @return 跳弹、击穿或阻挡，普通碰撞始终返回阻挡
     */
    public PenetrationResult resolvePenetration(BFDamageContext ctx) {
        // 普通碰撞不是弹道命中：不掷跳弹随机数，也没有穿深概念
        if (isCollisionImpact(ctx)) return PenetrationResult.BLOCKED;

        // 计算入射角（与法线夹角，度）；缺少弹道信息时按垂直入射处理
        float impactAngleDeg = (float) Math.toDegrees(
                ArmorUtil.getImpactAngle(ctx.hitVelocity(), ctx.hitNormal()));

        // 从扩展容器读取口径（mm），若未写入则回退到0（无碾压保护）
        float caliber = ctx.extensions().get(BFDamageExtensions.CALIBER);
        float effectivePen = owner.modifyPenetration(ctx);
        float armorRha = owner.getRHA(ctx);

        // 跳弹判定
        if (ArmorUtil.shouldRicochet(impactAngleDeg, caliber, effectivePen, armorRha)) {
            return PenetrationResult.RICOCHET;
        }

        return owner.isArmorPenetrated(ctx) ? PenetrationResult.PENETRATED : PenetrationResult.BLOCKED;
    }

    /**
     * 主线程或物理线程按穿甲结果计算伤害。未击穿时由有效穿深与装甲厚度之比计算钝伤。
     * 普通碰撞的伤害已按双方防护分配，只应用材质修正。
     *
     * @param ctx 当前层的命中上下文
     * @param result 本次穿甲判定结果
     * @return 装甲修正后的伤害量，单位为耐久点，未击穿且未启用钝伤时为 0
     */
    public float calculateFinalDamage(BFDamageContext ctx, PenetrationResult result) {
        TrackLink track = owner.trackLink;
        HitBox hitBox = findHitBox(owner, ctx);
        if (isCollisionImpact(ctx)) {
            // 碰撞伤害的 baseDamage 已按双方防护分配完毕，这里只走材质修正；
            // 忽略 unpen_power 与穿深比例，避免把 HP 伪装成毫米穿深
            return owner.modifyArmorDamage(hitBox, ctx.source(), ctx.baseDamage());
        }
        if (hasLiveTrack(track)) {
            var armor = track.attr().armor();
            if (result == PenetrationResult.PENETRATED) {
                return owner.modifyArmorDamage(hitBox, ctx.source(), ctx.baseDamage());
            }
            if (armor.unpen_power() > 0f) {
                float rha = owner.getRHA(ctx);
                if (rha > 0f) {
                    float ratio = Math.clamp(owner.modifyPenetration(ctx) / rha, 0f, 1f);
                    float unpenDmg = ctx.baseDamage() * (float) Math.pow(ratio, armor.unpen_power());
                    return owner.modifyArmorDamage(hitBox, ctx.source(), unpenDmg);
                }
            }
            return 0f;
        }
        if (result == PenetrationResult.PENETRATED) {
            return hitBox.modifyDamage(ctx.source(), ctx.baseDamage());
        }
        if (hitBox.hasUnpenDamage()) {
            float rha = owner.getRHA(ctx);
            if (rha > 0) {
                float ratio = Math.clamp(owner.modifyPenetration(ctx) / rha, 0f, 1f);
                float unpenDmg = ctx.baseDamage() * (float) Math.pow(ratio, hitBox.getUnpenPower());
                return hitBox.modifyDamage(ctx.source(), unpenDmg);
            }
        }
        return 0f;
    }
}
