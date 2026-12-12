package io.github.sweetzonzi.machine_max.common.item.prop;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.ray.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** 两种工具共用的视线与载具编辑权限检查。 */
final class MountRay {
    private MountRay() {}

    /** 按距离返回命中，保留地形和实体供调用方判断遮挡。 */
    static List<RayHit> hits(Player player) {
        return hits(player, player.getEyePosition());
    }

    /** 预览可传入渲染帧眼位，实际交互使用当前游戏刻眼位。 */
    static List<RayHit> hits(Player player, Vec3 start) {
        if (!SeatSubsystem.canUseItems(player)) return List.of();
        Vec3 end = start.add(player.getViewVector(1).scale(player.entityInteractionRange()));
        return RayQueryContext.begin(player.level(), player, start, end, null).withTerrain().hits();
    }

    /** 遵守载具活跃状态和生存模式乘员保护。 */
    static boolean editable(Player player, SubPart host) {
        return ObjectManager.canInteractWithObject(host) && host.part.assembly instanceof VehicleCore vehicle
                && (player.isCreative() || !vehicle.hasOccupiedSeats());
    }
}
