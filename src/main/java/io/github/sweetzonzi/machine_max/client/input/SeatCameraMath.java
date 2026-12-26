package io.github.sweetzonzi.machine_max.client.input;

import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;

/** 座椅相机的显示姿态计算，不改写武器瞄准或独立镜头状态。 */
public final class SeatCameraMath {
    /** 显示用俯仰在竖直前保留半度余量；不限制逻辑观察角。 */
    private static final float PITCH_LIMIT = (float) Math.toRadians(89.5);
    /** 进入竖直上下各 1° 的范围后，世界焦点的水平投影不再提供偏航。 */
    private static final double FREE_YAW_MIN_SLOPE = Math.tan(Math.toRadians(1));

    private SeatCameraMath() {}

    /** 保持相机位姿不变，按倍率放大世界画面的透视投影。 */
    static double observationFov(double fov, double zoom) {
        return zoom == 1 ? fov : Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(fov) / 2) / zoom));
    }

    /**
     * 从限位后的座椅相对观察角生成显示姿态；轨道锚点偏移时，保留视差但不重新反解偏航和滚转。
     *
     * @param reference 座椅的世界旋转，须已归一化
     * @param look 相对座椅的俯仰（x）与偏航（y），单位为弧度
     * @param anchor 生成显示焦点的瞄准锚点
     * @param pivot 相机观察原点；无轨道偏移时与瞄准锚点相同
     * @param distance 从瞄准锚点到显示焦点的距离
     */
    static Quaternionf following(Quaternionf reference, Vec2 look, Vec3 anchor, Vec3 pivot, double distance) {
        // 先限俯仰再生成焦点；若从越过竖直的方向反推观察角，偏航已经换到另一侧。
        var rotation = new Quaternionf(reference).rotateYXZ(-look.y, clampPitch(look.x), 0);
        if (pivot.equals(anchor)) {
            return rotation;
        }
        var forward = rotation.transformUnit(new Vector3f(0, 0, -1));
        Vec3 ray = anchor.subtract(pivot).add(forward.x * distance, forward.y * distance, forward.z * distance);
        if (ray.lengthSqr() < 1e-18) {
            return rotation;
        }
        // 用最短旋转补偿轨道锚点视差，避免近竖直时用射线重建朝向所导致的滚转跳变。
        var pivotRay = new Vector3f((float) ray.x, (float) ray.y, (float) ray.z).normalize();
        return new Quaternionf().rotationTo(forward, pivotRay).mul(rotation).normalize();
    }

    /**
     * 以世界地平线为基准看向自由观察焦点，同时叠加座椅在观察方向上的侧倾。
     * 只限制显示光轴，不移动世界焦点。
     *
     * @param reference 座椅的世界旋转，须已归一化
     * @param aimRay 从逻辑瞄准锚点指向世界焦点的射线
     * @param viewRay 从相机观察原点指向同一焦点的射线
     * @param heldYaw 近竖直时沿用的世界偏航，单位为弧度，正值向右
     */
    static Quaternionf free(Quaternionf reference, Vec3 aimRay, Vec3 viewRay, double heldYaw) {
        if (viewRay.lengthSqr() < 1e-18) {
            return new Quaternionf(reference);
        }
        // 两条射线都远离竖直才用轨道原点求偏航：轨道偏移本身也可能跨过焦点正上方。
        float yaw = (float) -(hasFreeYaw(aimRay) && hasFreeYaw(viewRay) ? worldYaw(viewRay) : heldYaw);
        // 只取座椅在世界视野横向的倾斜；若直接以座椅向上轴定滚转，车体倾过光轴时画面会翻面。
        var seatUp = reference.transformUnit(new Vector3f(0, 1, 0));
        double lateralTilt = seatUp.x * Math.cos(yaw) - seatUp.z * Math.sin(yaw);
        float roll = (float) -Math.asin(Math.clamp(lateralTilt, -1, 1));
        return new Quaternionf().rotationYXZ(yaw, clampPitch((float) worldPitch(viewRay)), roll);
    }

    /** 近竖直时微小位移就能让水平投影反向，此时只接受玩家的横转输入。 */
    static boolean hasFreeYaw(Vec3 ray) {
        return Math.hypot(ray.x, ray.z) > Math.max(1e-9, Math.abs(ray.y) * FREE_YAW_MIN_SLOPE);
    }

    /** 世界偏航采用观察输入的符号，正值向右，单位为弧度。 */
    static double worldYaw(Vec3 ray) {
        return Math.atan2(ray.x, -ray.z);
    }

    /** 世界俯仰采用观察输入的符号，正值向上，单位为弧度。 */
    static double worldPitch(Vec3 ray) {
        return Math.atan2(ray.y, Math.hypot(ray.x, ray.z));
    }

    /** 优先继承焦点的世界偏航；焦点恰好竖直时，用座椅朝向为新会话定向。 */
    static double initialFreeYaw(Quaternionf reference, Vec3 ray) {
        if (Math.hypot(ray.x, ray.z) > 1e-9) {
            return worldYaw(ray);
        }
        var forward = reference.transformUnit(new Vector3f(0, 0, -1));
        if (Math.hypot(forward.x, forward.z) > 1e-6) {
            return Math.atan2(forward.x, -forward.z);
        }
        var right = reference.transformUnit(new Vector3f(1, 0, 0));
        return Math.atan2(right.z, right.x);
    }

    /** 将显示俯仰限制在两侧竖直方向之前，输入和输出均为弧度。 */
    private static float clampPitch(float pitch) {
        return Math.clamp(pitch, -PITCH_LIMIT, PITCH_LIMIT);
    }

    /**
     * 将抖动施加到四元数：偏航绕世界竖轴，俯仰和滚转绕相机局部轴，避免欧拉角换支翻转抖动轴。
     *
     * @param rotation 未叠加抖动的显示姿态
     * @param degrees 俯仰、偏航和滚转偏移，按 x、y、z 排列，单位为度
     */
    static Quaternionf withShake(Quaternionf rotation, Vec3 degrees) {
        return new Quaternionf(rotation).rotateLocalY((float) -Math.toRadians(degrees.y))
                .rotateX((float) -Math.toRadians(degrees.x)).rotateZ((float) -Math.toRadians(degrees.z));
    }

    /**
     * 客户端主线程在本帧相机平面内缩放后坐，绕合成偏移的法线旋转一次。
     * 局部前方为 -Z，水平右偏绕 -Y 旋转，垂直上扬绕 +X 旋转。
     *
     * @param base 未叠加武器后坐的相机旋转，只读
     * @param recoil 受控武器站偏角之和，向右、向上为正，单位为度
     * @param horizontal 水平跟随比例，范围 [0, 1]
     * @param vertical 垂直跟随比例，范围 [0, 1]
     * @return 偏转后的显示姿态，无偏转时返回输入姿态
     */
    static Quaternionf withRecoil(Quaternionf base, Vec2 recoil, float horizontal, float vertical) {
        float right = recoil.x * horizontal;
        float up = recoil.y * vertical;
        float angle = (float) Math.hypot(right, up);
        if (angle == 0) return base;
        return new Quaternionf(base).rotateAxis((float) Math.toRadians(angle), up / angle, -right / angle, 0);
    }

    /**
     * 将显示姿态换算为 NeoForge 相机事件需要的 YXZ 角度。
     * 用光轴的水平投影计算俯仰；正对世界竖直方向时，合并偏航和滚转以保留完整姿态。
     */
    static Angles eventAngles(Quaternionf rotation) {
        var unit = new Quaterniond(rotation).normalize();
        var forward = unit.transform(new Vector3d(0, 0, -1));
        var right = unit.transform(new Vector3d(1, 0, 0));
        double horizontal = Math.hypot(forward.x, forward.z);
        double pitch = Math.atan2(forward.y, horizontal);
        double yaw;
        double roll;
        if (horizontal < 1e-9) {
            // 光轴竖直时偏航与滚转共轴，把滚转归零，用相机右轴确定两者合并后的角度。
            yaw = Math.atan2(-right.z, right.x);
            roll = 0;
        } else {
            yaw = Math.atan2(-forward.x, -forward.z);
            var up = unit.transform(new Vector3d(0, 1, 0));
            roll = Math.atan2(right.y, up.y);
        }
        return new Angles((float) (180 - Math.toDegrees(yaw)),
                (float) -Math.toDegrees(pitch), (float) -Math.toDegrees(roll));
    }

    /** 按原版相机事件符号约定表示的偏航、俯仰和滚转，单位为度。 */
    public record Angles(float yaw, float pitch, float roll) {}
}
