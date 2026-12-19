package io.github.sweetzonzi.machine_max.common.control.view;

import io.github.sweetzonzi.machine_max.common.control.aim.AimMath;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import net.minecraft.world.phys.Vec2;

import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import net.minecraft.world.phys.Vec3;
import jme3utilities.math.MyQuaternion;

/**
 * 观察姿态的纯函数，参考旋转与逻辑观察原点均由调用方显式提供。
 * 不推断武器拓扑；角度使用弧度，Vec2 的 x 为俯仰、y 为偏航。
 * 调用线程：主线程或物理线程，不持有共享可变状态。
 */
public final class ViewMath {
    private ViewMath() {}
    public record Snapshot(AimPose pose, Vec3 focusPoint) {}

    public static Quaternion lookRotation(Vec2 angles) {
        return new Quaternion().fromAngleNormalAxis((float) -angles.y, Vector3f.UNIT_Y)
                .mult(new Quaternion().fromAngleNormalAxis((float) angles.x, Vector3f.UNIT_X));
    }
    public static Vec2 directionAngles(Vec3 direction) {
        Vec3 d = direction.normalize();
        return new Vec2((float) (Math.asin(Math.clamp(d.y, -1, 1))), (float) (Math.atan2(d.x, -d.z)));
    }

    /**
     * 使局部 +Z 对齐到 {@code direction} 的旋转。
     *
     * <p>观察姿态的光轴是局部 -Z（{@code AimPose#forward()} 与 {@code ViewMathTest} 固定了这一点），
     * 所以把 {@code -direction} 当作"看向"的方向，旋转后的 +Z 落在 {@code direction} 上。
     * 不手写欧拉角，避免旋转组合顺序的歧义；锥形喷射这类绕喷射轴对称的效果，
     * 滚转角取任意值都不影响观感。</p>
     *
     * <p>供喷射轴为局部 +Z 的粒子发射器对着世界里的某个方向喷。</p>
     *
     * @param direction 目标方向（世界坐标，无需预先归一化）
     */
    public static Quaternion axisAlong(Vec3 direction) {
        return lookRotation(directionAngles(direction.scale(-1.0)));
    }
    public static Vec2 inherit(Quaternion reference, Vec3 origin, Vec3 point) {
        Vec3 direction = point.subtract(origin);
        return direction.length() < 1e-9 ? Vec2.ZERO : directionAngles(
                SparkMathKt.toVec3(MyQuaternion.rotateInverse(reference,PhysicsHelperKt.toBVector3f(direction),null)));
    }
    public static Quaternion lookAt(Quaternion reference, Vec3 origin, Vec3 point) {
        return reference.mult(lookRotation(inherit(reference, origin, point)));
    }

    /**
     * 物理线程和客户端主线程在同一座椅局部坐标系中对火控基准叠加一次微调。
     * 零微调直接返回基准点，避免高倍率下角度往返转换引入偏差。
     *
     * @param reference 座椅挂点的世界旋转
     * @param anchor 座椅挂点世界位置，单位为格
     * @param point 未微调的世界瞄准点，单位为格
     * @param offset 局部俯仰与偏航偏移，单位为弧度
     * @return 保持到挂点距离的世界瞄准点，单位为格
     */
    public static Vec3 offsetPoint(Quaternion reference, Vec3 anchor, Vec3 point, Vec2 offset) {
        if (offset.x == 0 && offset.y == 0) return point;
        Vec2 angles = inherit(reference, anchor, point).add(offset);
        return follow(reference, angles, anchor, anchor.distanceTo(point)).focusPoint();
    }

    /** 沿观察方向的反向放置相机；距离符号可切换第三人称前后侧。 */
    public static Vec3 orbitPosition(Vec3 anchor, Vec3 forward, double distance) {
        return anchor.subtract(forward.normalize().scale(distance));
    }
    public static Snapshot follow(Quaternion reference, Vec2 look, Vec3 origin) {
        return follow(reference, look, origin, AimMath.AIM_DISTANCE_METERS);
    }
    public static Snapshot follow(Quaternion reference, Vec2 look, Vec3 origin, double distance) {
        AimPose pose = new AimPose(origin, reference.mult(lookRotation(look)));
        return new Snapshot(pose, origin.add(pose.forward().scale(distance)));
    }
    public static Snapshot free(Vec3 point, Vec3 origin) {
        Vec3 direction = point.subtract(origin);
        Vec2 angles = direction.length() < 1e-9 ? Vec2.ZERO : directionAngles(direction);
        return new Snapshot(new AimPose(origin, lookRotation(angles)), point);
    }
    public static Vec3 advanceFree(Vec3 point, Vec3 origin, Vec2 delta) {
        if ((delta.x == 0 && delta.y == 0)) return point;
        Vec2 q = inherit(Quaternion.IDENTITY,origin,point);
        Vec2 next = new Vec2((float) (Math.clamp(q.x+delta.x, -Math.PI/2+1e-6, Math.PI/2-1e-6)), (float) (q.y+delta.y));
        return origin.add(new AimPose(Vec3.ZERO,lookRotation(next)).forward().scale(AimMath.AIM_DISTANCE_METERS));
    }
}
