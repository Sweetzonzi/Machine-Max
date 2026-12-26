package io.github.sweetzonzi.machine_max.mixin_interface;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import net.minecraft.world.phys.HitResult;

public interface IProjectileMixin {
    void machine_Max$manualProjectileHit(HitResult hitResult);

    HitBox machine_Max$getHitBox();

    void machine_Max$setHitBox(HitBox hitBox);

    Vector3f machine_Max$getHitPoint();

    void machine_Max$setHitPoint(Vector3f pos);

    Vector3f machine_Max$getHitNormal();

    void machine_Max$setHitNormal(Vector3f normal);

    SubPart machine_Max$getHitSubPart();

    void machine_Max$setHitSubPart(SubPart subPart);

    /**
     * 主线程在射线查询时排除本次飞行已经穿过的装甲区。普通投射物保留全部候选。
     *
     * @param box 精确命中的候选碰撞箱
     * @return 仅在该区已被当前投射物击穿时返回 true
     */
    default boolean machine_Max$hasPierced(HitBox box) {
        return false;
    }
}
