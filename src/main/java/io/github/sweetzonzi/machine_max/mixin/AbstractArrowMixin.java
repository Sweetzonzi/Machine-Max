package io.github.sweetzonzi.machine_max.mixin;

import cn.solarmoon.spark_core.physics.PenetrationKey;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.mixin_interface.IProjectileMixin;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.HashMap;
import java.util.Map;

/** 原版箭矢按子零件和命中区分组，同车不同装甲层可以独立挡箭。 */
@Mixin(AbstractArrow.class)
public abstract class AbstractArrowMixin implements IProjectileMixin {
    @Shadow
    private IntOpenHashSet piercingIgnoreEntityIds;

    // 首次命中载具才分配。true 允许穿过，false 仍须挡箭，A → B → A 时仍需记得 A。
    @Unique
    private Map<PenetrationKey, Boolean> machine_max$hitZones;

    @Unique
    private int machine_max$blockedTick = -1;

    /**
     * 双端主线程只跳过已经穿过的区域，反弹时仍能再次碰到阻挡面。
     *
     * @param box 射线候选命中箱
     * @return 该区在本次飞行中已击穿时返回 true
     */
    @Override
    public boolean machine_Max$hasPierced(HitBox box) {
        return machine_max$hitZones != null && Boolean.TRUE.equals(machine_max$hitZones.get(box.penetrationKey()));
    }

    /**
     * 双端主线程让普通实体与载具命中区共同使用原版穿透等级加一的上限。
     *
     * @param entities 原版已命中的普通实体数
     * @return 本次飞行已结算的目标总数
     */
    @ModifyExpressionValue(method = "onHitEntity", at = @At(value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/ints/IntOpenHashSet;size()I", remap = false))
    private int machine_max$countZones(int entities) {
        return machine_max$hitZones == null ? entities : entities + machine_max$hitZones.size();
    }

    /**
     * 双端主线程在装甲弹开箭后终止本 tick 沿入射线段的循环。下一 tick 仍按真实附魔等级飞行。
     *
     * @param level 原版读取的穿透等级
     * @return 本 tick 被装甲挡住时返回零，否则保留原等级
     */
    @ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/AbstractArrow;getPierceLevel()B"))
    private byte machine_max$stopIncomingRay(byte level) {
        return machine_max$blockedTick == ((AbstractArrow) (Object) this).tickCount ? 0 : level;
    }

    /**
     * 双端主线程在实际伤害入口用装甲区域替代载具代理。首次被挡保留原版反弹，
     * 再次落回同一区时耗尽速度，让原版按拾取权限掉落箭物品并移除箭实体。
     *
     * @param target 原版选中的命中实体
     * @param source 箭矢伤害来源
     * @param amount 本次箭矢的原始伤害，单位为生命值
     * @param original 原版实体受伤调用
     * @return 首次命中时返回原受伤结果，重复落回时返回 false 进入原版低速回收分支
     */
    @WrapOperation(method = "onHitEntity", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean machine_max$hitArmor(Entity target, DamageSource source, float amount,
                                         Operation<Boolean> original) {
        if (!(target instanceof MMVehicleEntity vehicle)) return original.call(target, source, amount);
        HitBox box = machine_Max$getHitBox();
        if (box == null || box.subPart.part.assembly != vehicle.getVehicleCore()) {
            return original.call(target, source, amount);
        }
        AbstractArrow arrow = (AbstractArrow) (Object) this;
        // 原版在 hurt 前已登记整车。撤下这一项，下一次查询才能看到同车的其他装甲区。
        if (piercingIgnoreEntityIds != null) piercingIgnoreEntityIds.remove(target.getId());
        var key = box.penetrationKey();
        if (machine_max$hitZones != null && machine_max$hitZones.containsKey(key)) {
            machine_max$blockedTick = arrow.tickCount;
            arrow.setDeltaMovement(Vec3.ZERO);
            return false;
        }
        boolean hurt = original.call(target, source, amount);
        if (!hurt || arrow.getPierceLevel() > 0) {
            if (machine_max$hitZones == null) machine_max$hitZones = new HashMap<>(4);
            machine_max$hitZones.put(key, hurt);
            if (!hurt) machine_max$blockedTick = arrow.tickCount;
        }
        return hurt;
    }

    /**
     * 双端主线程在箭插入方块时随原版清空飞行记录，释放命中区和几何持有的子零件。
     *
     * @param ci 原版重置穿透记录的回调
     */
    @Inject(method = "resetPiercedEntities", at = @At("TAIL"))
    private void machine_max$clearZones(CallbackInfo ci) {
        machine_max$hitZones = null;
        machine_Max$setHitBox(null);
        machine_Max$setHitSubPart(null);
        machine_Max$setHitPoint(null);
        machine_Max$setHitNormal(null);
    }
}
