package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyQuaternion;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** 单发射器局部空间内的瞄准修正，限制最大偏角与最大转动角速度。 */
final class LauncherAimCorrection {
    /** locator 局部空间中的炮轴前向。 */
    private static final Vector3f BORE_FORWARD = new Vector3f(0, 0, -1);
    /** 当前实际修正方向，始终以 locator 局部空间的单位向量保存。 */
    private Vector3f direction = BORE_FORWARD.clone();

    /**
     * 物理线程将已到达的局部修正角映射到本步实际炮口姿态，不消耗伺服转动时间。
     * 适用于本步已排队的射击，以及在伺服更新前采样的参考管。
     *
     * @param rotation 炮口当前的世界旋转
     * @return 包含局部修正的世界单位方向，调用者可独立持有
     */
    Vector3f worldDirection(Quaternion rotation) {
        return MyQuaternion.rotate(rotation, direction, null).normalize();
    }

    /**
     * 将期望方向限制在炮轴圆锥内，再按角速度上限推进当前修正方向。
     *
     * @param desiredDirection 期望出射方向，发射器局部空间
     * @param maxAngleDeg 允许偏离炮轴的最大角度，单位为度
     * @param maxSpeedDegPerSec 修正角速度上限，单位为度/秒
     * @param dt 本次物理步的时长，单位为秒
     * @return 更新后的单位方向，发射器局部空间
     */
    Vector3f update(Vector3f desiredDirection, float maxAngleDeg, float maxSpeedDegPerSec, float dt) {
        Vector3f target = clampToCone(BORE_FORWARD, desiredDirection, maxAngleDeg);
        float maxStep = (float) Math.toRadians(Math.max(0f, maxSpeedDegPerSec) * Math.max(0f, dt));
        direction = rotateToward(direction, target, maxStep);
        return direction.clone();
    }

    /** 仅物理步读取已到达的局部方向，不推进伺服。 */
    Vec3 localDirection() {
        return new Vec3(direction.x, direction.y, direction.z);
    }

    /** 两线程共用的点到点射向。退化线段不能产生发射许可。 */
    @Nullable
    static Vec3 toward(Vec3 from, Vec3 point) {
        Vec3 delta = point.subtract(from);
        double length = delta.length();
        return length > 1e-6 && Double.isFinite(length) ? delta.scale(1 / length) : null;
    }

    /**
     * 按每根管的实际散布中心线判断总偏角，起点和终点须已通过硬约束。
     *
     * @param direction 实际出射方向
     * @param desired 由枪口指向期望点的单位向量
     * @param toleranceDeg 请求容差（度），180 及以上放开角度限制
     * @return 两方向有效且偏角在请求许可内
     */
    static boolean within(@Nullable Vec3 direction, @Nullable Vec3 desired, float toleranceDeg) {
        if (direction == null || desired == null || !(direction.lengthSqr() > 0)) return false;
        return toleranceDeg >= 180 || Math.atan2(direction.cross(desired).length(), direction.dot(desired))
                <= Math.toRadians(toleranceDeg);
    }

    /** 将期望方向投影到以炮轴为中心、半角不超过配置上限的圆锥边界。 */
    private static Vector3f clampToCone(Vector3f forward, Vector3f preferred, float maxAngleDeg) {
        Vector3f normalizedForward = normalizedOrForward(forward);
        Vector3f normalizedPreferred = normalizedOrForward(preferred);
        float angle = angleBetween(normalizedForward, normalizedPreferred);
        float maxAngle = (float) Math.toRadians(Math.clamp(maxAngleDeg, 0f, 180f));
        return angle <= maxAngle ? normalizedPreferred : rotateToward(normalizedForward, normalizedPreferred, maxAngle);
    }

    /** 沿两方向之间的最短大圆弧转动，最多前进指定弧度。 */
    private static Vector3f rotateToward(Vector3f from, Vector3f to, float maxAngle) {
        Vector3f normalizedFrom = normalizedOrForward(from);
        Vector3f normalizedTo = normalizedOrForward(to);
        float angle = angleBetween(normalizedFrom, normalizedTo);
        if (angle <= maxAngle || angle < 1e-7f) return normalizedTo;

        Vector3f axis = normalizedFrom.cross(normalizedTo, null);
        if (axis.lengthSquared() < 1e-10f) {
            Vector3f reference = Math.abs(normalizedFrom.x) < 0.9f
                    ? new Vector3f(1, 0, 0)
                    : new Vector3f(0, 1, 0);
            axis = normalizedFrom.cross(reference, null);
        }
        axis = axis.normalize();
        Quaternion rotation = new Quaternion().fromAngleNormalAxis(maxAngle, axis);
        return normalizedOrForward(MyQuaternion.rotate(rotation, normalizedFrom, null));
    }

    /** 计算两个单位方向之间的夹角，并钳制点积以避免浮点误差越过反余弦定义域。 */
    private static float angleBetween(Vector3f first, Vector3f second) {
        return (float) Math.acos(Math.clamp(first.dot(second), -1f, 1f));
    }

    /** 归一化有效向量；零向量退回炮轴方向，避免产生 NaN。 */
    private static Vector3f normalizedOrForward(Vector3f value) {
        if (value == null || value.lengthSquared() < 1e-12f) return BORE_FORWARD.clone();
        return value.normalize();
    }

    /**
     * 在两个方向之间按渲染插值比例做球面插值，结果保持单位长度。
     * 接近同向时采用归一化线性插值，接近反向时绕任一垂直轴转动，避免除零。
     *
     * @param from        起始方向，零向量或非有限向量按炮轴处理
     * @param to          目标方向，零向量或非有限向量按炮轴处理
     * @param partialTick 插值比例，夹取到 {@code [0, 1]}；非有限值按 0 处理
     * @return 归一化后的插值方向
     */
    static Vector3f interpolateDirection(Vector3f from, Vector3f to, float partialTick) {
        Vector3f a = normalizedOrForward(finiteOrNull(from) ? from.clone() : null);
        Vector3f b = normalizedOrForward(finiteOrNull(to) ? to.clone() : null);
        float t = Float.isFinite(partialTick) ? Math.clamp(partialTick, 0f, 1f) : 0f;
        float dot = Math.clamp(a.dot(b), -1f, 1f);
        if (dot > 0.9995f) return a.multLocal(1f - t).addLocal(b.mult(t)).normalize();
        float theta = (float) Math.acos(dot);
        if (theta < 1e-5f) return a;
        float sinTheta = (float) Math.sin(theta);
        if (sinTheta > 1e-4f) {
            float wa = (float) Math.sin((1f - t) * theta) / sinTheta;
            float wb = (float) Math.sin(t * theta) / sinTheta;
            return a.mult(wa).addLocal(b.mult(wb)).normalize();
        }
        Vector3f reference = Math.abs(a.x) < 0.9f ? new Vector3f(1, 0, 0) : new Vector3f(0, 1, 0);
        Vector3f axis = a.cross(reference, null).normalize();
        Quaternion rotation = new Quaternion().fromAngleNormalAxis((float) (Math.PI * t), axis);
        return MyQuaternion.rotate(rotation, a, null).normalize();
    }

    private static boolean finiteOrNull(Vector3f value) {
        return value != null && Float.isFinite(value.x) && Float.isFinite(value.y) && Float.isFinite(value.z);
    }
}
