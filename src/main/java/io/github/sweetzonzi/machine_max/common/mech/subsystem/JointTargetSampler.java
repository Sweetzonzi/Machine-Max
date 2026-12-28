package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.anim.origin.Loop;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OLocator;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.RotationOrder;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import jme3utilities.math.MyMath;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** 将动画 locator 相对静止 locator 的位姿差换算到物理关节坐标系。 */
final class JointTargetSampler {
    private static final int[] NEXT_AXIS = {1, 2, 0, 1};

    private JointTargetSampler() {
    }

    /** 单次播放到时即松手；保持末帧和循环播放在混合权重归零前仍提供目标。 */
    static boolean hasDriveTarget(Loop loop, float time, float length, float weight) {
        return weight > 0f && (loop != Loop.ONCE || time < length);
    }

    /** 从挂点向上取到驱动端起始骨（含）。上级关节的运动已由驱动端刚体承载。 */
    static List<OBone> locatorBoneChain(OLocator locator, String startBone) {
        List<OBone> chain = new ArrayList<>();
        for (OBone bone = locator.getBone(); bone != null; bone = bone.getParent()) {
            chain.add(bone);
            if (bone.getName().equals(startBone)) return chain;
        }
        return startBone.isEmpty() ? chain : List.of();
    }

    /** 按静态挂点的起始骨和质心换基，保留本子步的局部动画。缩放只作用于位置。 */
    static Transform animatedLocator(OLocator locator, List<OBone> chain, Function<String, KeyAnimData> pose,
                                     float scale, Transform massCenter) {
        org.joml.Vector3f point = locator.getOffset().toVector3f();
        Vec3 angles = locator.getRotation();
        Quaternionf orientation = new Quaternionf().rotationZYX((float) angles.z, (float) angles.y, (float) angles.x);
        Quaternionf local = new Quaternionf();
        for (OBone bone : chain) {
            KeyAnimData animation = pose.apply(bone.getName());
            Vec3 position = animation == null ? Vec3.ZERO : animation.getPosition();
            Vec3 rotation = animation == null ? Vec3.ZERO : animation.getRotation();
            Vec3 bind = bone.getRotation();
            local.rotationZYX((float) (bind.z + rotation.z), (float) (bind.y + rotation.y),
                    (float) (bind.x + rotation.x));
            Vec3 pivot = bone.getPivot();
            point.sub((float) pivot.x, (float) pivot.y, (float) pivot.z);
            if (animation != null) {
                Vec3 stretch = animation.getScale();
                point.mul((float) stretch.x, (float) stretch.y, (float) stretch.z);
            }
            point.rotate(local).add((float) (pivot.x + position.x), (float) (pivot.y + position.y),
                    (float) (pivot.z + position.z));
            orientation.premul(local);
        }
        Transform transform = new Transform(PhysicsHelperKt.toBVector3f(point.mul(scale)),
                SparkMathKt.toBQuaternion(orientation.normalize()));
        return MyMath.combine(transform, massCenter.invert(), transform);
    }

    /**
     * 计算子部件内定位器在刚体局部坐标系中的实时动画位姿。
     * <p>
     * 仅对严格位于 {@code startBone} 之下的后代骨骼叠加动画增量，{@code startBone} 本身只保留静态绑定旋转，
     * 避免与刚体运动重复计算；{@code startBone} 为空时整条父链均参与动画。若所有参与动画的骨骼均无增量，
     * 返回 {@code null} 以便调用方直接复用静态定位器缓存。
     */
    @Nullable
    static Transform animatedSubPartLocator(OLocator locator, List<OBone> chain, String startBone,
                                            Function<String, KeyAnimData> pose, float scale, Transform massCenter) {
        if (chain.isEmpty()) return null;
        boolean hasStartBone = startBone != null && !startBone.isEmpty();
        boolean hasAnimation = false;
        for (int i = 0; i < chain.size(); i++) {
            String boneName = chain.get(i).getName();
            if (hasStartBone && startBone.equals(boneName)) continue;
            if (!isIdentityAnimation(pose.apply(boneName))) {
                hasAnimation = true;
                break;
            }
        }
        if (!hasAnimation) return null;
        return animatedLocator(
                locator,
                chain,
                boneName -> hasStartBone && startBone.equals(boneName) ? null : pose.apply(boneName),
                scale,
                massCenter
        );
    }

    private static boolean isIdentityAnimation(@Nullable KeyAnimData data) {
        if (data == null) return true;
        Vec3 pos = data.getPosition();
        Vec3 rot = data.getRotation();
        Vec3 scale = data.getScale();
        return pos.x == 0.0 && pos.y == 0.0 && pos.z == 0.0
                && rot.x == 0.0 && rot.y == 0.0 && rot.z == 0.0
                && scale.x == 1.0 && scale.y == 1.0 && scale.z == 1.0;
    }

    static Target sample(Transform restLocator, Transform animatedLocator,
                         Quaternion jointFrameRotation, @Nullable RotationOrder rotationOrder) {
        Vector3f translation = animatedLocator.getTranslation()
                .subtract(restLocator.getTranslation());
        jointFrameRotation.inverse().toRotationMatrix().mult(translation, translation);

        if (rotationOrder == null) return new Target(translation, Vector3f.ZERO);

        Quaternion restRotation = restLocator.getRotation();
        Quaternion locatorToJoint = jointFrameRotation.inverse().mult(restRotation);
        Quaternion locatorDelta = restRotation.inverse().mult(animatedLocator.getRotation());
        Quaternion jointDelta = locatorToJoint.mult(locatorDelta).mult(locatorToJoint.inverse());
        Vector3f rotation = toEulerAngles(jointDelta.toRotationMatrix(), rotationOrder);
        return new Target(translation, rotation);
    }

    static Vector3f toEulerAngles(com.jme3.math.Matrix3f matrix, RotationOrder order) {
        int firstAxis = switch (order) {
            case XYZ, XZY -> 0;
            case YXZ, YZX -> 1;
            case ZXY, ZYX -> 2;
        };
        int parity = switch (order) {
            case XYZ, YZX, ZXY -> 0;
            case XZY, YXZ, ZYX -> 1;
        };
        int secondAxis = NEXT_AXIS[firstAxis + parity];
        int thirdAxis = NEXT_AXIS[firstAxis - parity + 1];

        float cosine = (float) Math.hypot(matrix.get(firstAxis, firstAxis), matrix.get(secondAxis, firstAxis));
        float first;
        float second = (float) Math.atan2(-matrix.get(thirdAxis, firstAxis), cosine);
        float third;
        if (cosine > 1e-6f) {
            first = (float) Math.atan2(matrix.get(thirdAxis, secondAxis), matrix.get(thirdAxis, thirdAxis));
            third = (float) Math.atan2(matrix.get(secondAxis, firstAxis), matrix.get(firstAxis, firstAxis));
        } else {
            first = (float) Math.atan2(-matrix.get(secondAxis, thirdAxis), matrix.get(secondAxis, secondAxis));
            third = 0f;
        }
        if (parity != 0) {
            first = -first;
            second = -second;
            third = -third;
        }

        Vector3f result = new Vector3f();
        result.set(firstAxis, first);
        result.set(secondAxis, second);
        result.set(thirdAxis, third);
        return result;
    }

    static float servoTarget(Target target, Axis axis) {
        return servoTarget(target, axis.getValue());
    }

    static float servoTarget(Target target, int index) {
        if (index < 0 || index > 5) throw new IllegalArgumentException("Not a joint axis: " + index);
        if (index < 3) return target.translation().get(index);
        // New6Dof 从相对旋转矩阵的转置分解角度。安装轴换基已在 sample 中完成。
        return -target.rotation().get(index - 3);
    }

    record Target(Vector3f translation, Vector3f rotation) {
    }
}
