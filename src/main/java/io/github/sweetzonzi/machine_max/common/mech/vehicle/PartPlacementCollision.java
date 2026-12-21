package io.github.sweetzonzi.machine_max.common.mech.vehicle;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.objects.PhysicsRigidBody;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import net.minecraft.world.level.Level;

/** 使用物理快照中的实际零件形状检测碰撞，不将查询刚体加入物理世界。 */
public final class PartPlacementCollision {
    private PartPlacementCollision() {
    }

    /** 物理快照使用 AABB 进行粗略检测，再使用刚体形状进行精确检测。 */
    public static boolean isOccupied(Level level, Iterable<PhysicsRigidBody> bodies) {
        var snapshot = SparkLevel.getPhysicsLevel(level).getWorld().getWorldSnapshot();
        for (PhysicsRigidBody body : bodies) {
            boolean[] occupied = {false};
            snapshot.contactTest(body, event -> {
                PhysicsCollisionObject other = event.getObjectA() == body
                        ? event.getObjectB() : event.getObjectA();
                int group = other.getCollisionGroup();
                if ((group & (CollisionGroups.PAWN | CollisionGroups.PHYSICS_BODY)) != 0) occupied[0] = true;
            });
            if (occupied[0]) return true;
        }
        return false;
    }

    public static boolean isOccupied(Level level, RegularPart part) {
        return isOccupied(level, part.subParts.values().stream().map(SubPart::getBody).toList());
    }
}
