package io.github.sweetzonzi.machine_max.client.input;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 在相机焦点与实际武器瞄准点之间转换；固定距离策略可独立替换为命中点解析。
 */
public final class AimPointResolver {
    private AimPointResolver() {
    }

    /**
     * 按焦点距离沿相机局部右轴应用俯仰偏置，生成不回写视点状态的世界目标点。
     */
    public static Vec3 resolveFixedDistance(AimPose cameraPose, Vec3 focusPoint, Vec3 anchor, float pitchBias) {
        double distance = focusPoint.distanceTo(anchor);
        if (distance < 1e-9) {
            return focusPoint;
        }
        Quaternionf targetRotation = SparkMathKt.toQuaternionf(cameraPose.rotation()).rotateX(pitchBias);
        Vector3f direction = targetRotation.transform(new Vector3f(0, 0, -1));
        return anchor.add(direction.x * distance, direction.y * distance, direction.z * distance);
    }

    /**
     * 求出对应武器目标的相机焦点，使后续应用俯仰偏置后的瞄准点落在目标上。
     * 目标距离保持不变，偏置仍由 {@link #resolveFixedDistance} 正常应用，实际相机旋转不参与改写。
     */
    public static Vec3 resolveFocusFromAim(Quaternion reference, Vec3 aimPoint, Vec3 anchor, float pitchBias) {
        double distance = aimPoint.distanceTo(anchor);
        if (distance < 1e-9) {
            return aimPoint;
        }
        Vec2 aimAngles = ViewMath.inherit(reference, anchor, aimPoint);
        Vec2 focusAngles = new Vec2(aimAngles.x - pitchBias, aimAngles.y);
        AimPose focusPose = new AimPose(anchor, reference.mult(ViewMath.lookRotation(focusAngles)));
        return anchor.add(focusPose.forward().scale(distance));
    }
}
