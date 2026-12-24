package io.github.sweetzonzi.machine_max.common.control.aim;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.joints.JointEnd;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import org.jetbrains.annotations.Nullable;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/**
 * 物理线程采样方向机／高低机的参考、实际角与炮镜完整光轴。<br>
 * 支持独立两轴、YXZ 双轴一体及单轴机构；返回值复制几何，不持有活体关节。
 * 客户端只限制累计偏差，机械行程由原生关节执行，因此此处不读取行程限制。
 */
public final class JointAimGeometry {
    private JointAimGeometry() {}

    /**
     * 物理线程采样支承端的世界关节帧。预测时先外推刚体，再合成局部安装帧，
     * 使偏离质心的枢轴随基座转动。返回值独立于刚体和关节。
     *
     * @param joint 已安装的方向机、高低机或一体关节
     * @param hasYaw 有偏航轴时取 B 端基座，独立高低机取 A 端炮塔
     * @param predictionTime 预测秒数，零表示当前物理步
     * @return 含安装旋转和枢轴位置的 Bullet 世界关节帧
     */
    public static Transform supportFrame(New6Dof joint, boolean hasYaw, float predictionTime) {
        var body = hasYaw ? joint.getBodyB() : joint.getBodyA();
        Transform pose = body.getTransform(null);
        if (predictionTime > 0f) {
            pose.getTranslation().addLocal(body.getLinearVelocity(null).multLocal(predictionTime));
            Vector3f omega = body.getAngularVelocity(null);
            float speed = omega.length();
            if (speed > 0f) {
                // 刚体角速度在世界系，增量旋转左乘。
                Quaternion delta = new Quaternion().fromAngleNormalAxis(speed * predictionTime, omega.multLocal(1f / speed));
                pose.setRotation(delta.mult(pose.getRotation()));
            }
        }
        Transform frame = joint.getFrameTransform(hasYaw ? JointEnd.B : JointEnd.A, null);
        return MyMath.combine(frame, pose, null);
    }

    /**
     * 物理线程在实际安装帧中反解世界目标。连接点建关节时绕 Y 转过半圈，
     * 模型零位的前向 −Z 在 Bullet 关节帧中为 +Z。轴向退化时保持当前偏航。
     *
     * @param joint 已安装的 YXZ 关节
     * @param hasYaw 是否控制偏航轴
     * @param hasPitch 是否控制俯仰轴
     * @param point 世界瞄准点，单位为格
     * @param predictionTime 基座预测秒数，零表示当前物理步
     * @return 原生伺服目标角（弧度），目标与枢轴重合时保持当前角
     */
    public static Vector3f servoTarget(New6Dof joint, boolean hasYaw, boolean hasPitch,
                                       Vec3 point, float predictionTime) {
        Transform frame = supportFrame(joint, hasYaw, predictionTime);
        Vector3f pivot = frame.getTranslation();
        Vector3f dir = new Vector3f((float) (point.x - pivot.x), (float) (point.y - pivot.y),
                (float) (point.z - pivot.z));
        if (!Vector3f.isValidVector(dir) || dir.lengthSquared() < 1e-12f) {
            Vector3f current = joint.getAngles(null);
            return new Vector3f(current.x, current.y, 0);
        }
        MyQuaternion.rotate(frame.getRotation().inverse(), dir, dir);
        double horizontal = Math.hypot(dir.x, dir.z);
        float pitch = (float) Math.atan2(dir.y, horizontal);
        float yaw = horizontal <= 1e-6 * Math.abs(dir.y)
                ? -joint.getAngles(null).y : (float) Math.atan2(-dir.x, dir.z);
        return servoTarget(new Vec2(pitch, yaw), hasYaw && hasPitch);
    }

    /**
     * 将世界瞄准与相对输入共用的语义角换成原生电机角。无物理读写，任意线程可用。
     *
     * @param angles 俯仰向上为正，偏航向右为正，单位为弧度
     * @param integrated 双轴一体的从动体在 A 端，独立高低机的从动体在 B 端
     * @return 原生俯仰和偏航角（弧度），滚转为零
     */
    public static Vector3f servoTarget(Vec2 angles, boolean integrated) {
        return new Vector3f(integrated ? -angles.x : angles.x,
                (float) Math.IEEEremainder(-angles.y, 2 * Math.PI), 0);
    }

    /**
     * 物理线程按 WC 已握手的机构和本次实际光轴建立正解。<br>
     * 方向机的 bodyB 是基座；独立高低机的 bodyA 是支承体、bodyB 是从动体。
     * 炮镜可位于从动体的固定后代或带后坐行程的子部件，光轴局部变换按本次实际姿态换算。
     *
     * @param yaw 方向机关节；仅高低机时为 null
     * @param pitch 高低机关节；仅方向机时为 null，一体机构与 yaw 相同
     * @param opticWorld 同一物理步的炮镜世界变换
     */
    public static AimGeometrySnapshot sample(@Nullable New6Dof yaw, @Nullable New6Dof pitch,
                                             Transform opticWorld) {
        if (yaw == null && pitch == null) {
            throw new IllegalArgumentException("机构采样至少需要一个转轴");
        }
        boolean integrated = yaw != null && yaw == pitch;
        Transform root = (yaw != null ? yaw.getBodyB() : pitch.getBodyA()).getTransform(null);
        Transform yawFrame = yaw != null ? yaw.getFrameTransform(JointEnd.B, null) : new Transform();
        Transform pitchFrame = new Transform();
        Transform opticFrame;
        if (integrated || pitch == null) {
            Transform opticLocal = MyMath.combine(opticWorld, yaw.getBodyA().getTransform(null).invert(), null);
            opticFrame = MyMath.combine(opticLocal, yaw.getFrameTransform(JointEnd.A, null).invert(), null);
        } else {
            if (yaw != null && yaw.getBodyA() != pitch.getBodyA()) {
                throw new IllegalArgumentException("方向机从动体必须是高低机支承体");
            }
            pitchFrame = pitch.getFrameTransform(JointEnd.A, null);
            if (yaw != null) {
                pitchFrame = MyMath.combine(pitchFrame, yaw.getFrameTransform(JointEnd.A, null).invert(), null);
            }
            Transform opticLocal = MyMath.combine(opticWorld, pitch.getBodyB().getTransform(null).invert(), null);
            opticFrame = MyMath.combine(opticLocal, pitch.getFrameTransform(JointEnd.B, null).invert(), null);
        }
        Vec2 actual = new Vec2(pitch == null ? 0 : pitch.getAngles(null).x * (integrated ? -1 : 1),
                yaw == null ? 0 : -yaw.getAngles(null).y);
        return new AimGeometrySnapshot(new AimPose(SparkMathKt.toVec3(root.getTranslation()), root.getRotation()),
                yawFrame, new Vector3f(0, -1, 0), pitchFrame, new Vector3f(-1, 0, 0), opticFrame,
                yaw == null ? new AimAxisLimit(false, 0, 0) : AimAxisLimit.CONTINUOUS,
                pitch == null ? new AimAxisLimit(false, 0, 0) : AimAxisLimit.CONTINUOUS, actual);
    }
}
