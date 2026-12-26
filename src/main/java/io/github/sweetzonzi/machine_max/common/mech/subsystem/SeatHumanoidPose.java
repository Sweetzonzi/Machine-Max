package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 将 {@link SeatPassengerPose} 解析为原版 {@code HumanoidModel} / {@code PlayerModel} 可直接写入的 6 骨姿态。
 *
 * <p>优先直采动画中的全小写原版骨骼（{@code root} / {@code body} / {@code head} / {@code left_arm} /
 * {@code right_arm} / {@code left_leg} / {@code right_leg}）；若动画仅包含 YSM 规范骨骼，则自动通过
 * 两段肢体正向运动学与弦向角投影生成无关节原版姿态。</p>
 *
 * <p>坐标与符号口径与 {@code Spark-Core} 的 {@code VanillaModelHelper} 一致：
 * Spark 右手系旋转 {@code (rx, ry, rz)} → 原版 {@code ModelPart} {@code (-rx, -ry, +rz)}；
 * Spark 右手系位移 {@code (px, py, pz)}（米）→ 原版 {@code ModelPart} {@code (-px * 16, -py * 16, +pz * 16)}（像素）。</p>
 */
public record SeatHumanoidPose(
        float rootDx,
        float rootDy,
        float rootDz,
        @Nullable PartTransform body,
        @Nullable PartTransform head,
        @Nullable PartTransform leftArm,
        @Nullable PartTransform rightArm,
        @Nullable PartTransform leftLeg,
        @Nullable PartTransform rightLeg
) {
    private static final double MAX_HEAD_YAW_RAD = Math.toRadians(70.0);
    private static final double MIN_HEAD_PITCH_RAD = Math.toRadians(-45.0);
    private static final double MAX_HEAD_PITCH_RAD = Math.toRadians(45.0);

    /**
     * 客户端主世界及回放共用的身体朝向。锁定姿态时模型面向座位局部 -Z。
     * 自由转身时将世界水平朝向投到座椅局部水平面，兼容倾斜和倒置的座位。
     *
     * @param worldBodyYaw 实体世界身体偏航角，单位为度
     * @param seatRotation 已应用到模型外层的座椅世界旋转，无定位器时为空
     * @param locked 躯干是否面向座椅前方
     * @return 交给原版模型旋转变换的局部偏航角，单位为度
     */
    public static float renderBodyYaw(float worldBodyYaw, @Nullable Quaternionf seatRotation, boolean locked) {
        if (locked) return 180f;
        if (seatRotation == null) return worldBodyYaw;
        float yaw = (float) Math.toRadians(worldBodyYaw);
        var forward = new Vector3f(-(float) Math.sin(yaw), 0, (float) Math.cos(yaw));
        seatRotation.transformInverse(forward);
        if (forward.x * forward.x + forward.z * forward.z < 1e-8f) return 0;
        return Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-forward.x, forward.z)));
    }

    /**
     * 单个原版 {@code ModelPart} 相对初始位的附加像素平移与绝对目标弧度旋转。
     */
    public record PartTransform(float dx, float dy, float dz, float xRot, float yRot, float zRot) {
        public static final PartTransform ZERO = new PartTransform(0f, 0f, 0f, 0f, 0f, 0f);
    }

    /**
     * 解析乘员快照为原版 {@code HumanoidModel} 姿态；快照为空时返回 {@code null}。
     */
    @Nullable
    public static SeatHumanoidPose resolve(@Nullable SeatPassengerPose pose) {
        if (pose == null || !pose.hasAnyTracks()) return null;
        if (pose.hasVanillaTracks()) {
            return resolveExplicitVanilla(pose);
        }
        return projectFromYsm(pose);
    }

    private static SeatHumanoidPose resolveExplicitVanilla(SeatPassengerPose pose) {
        KeyAnimData root = pose.vanillaBone("root");
        float rootDx = 0f, rootDy = 0f, rootDz = 0f;
        if (root != null) {
            Vec3 p = root.getPosition();
            rootDx = (float) (-p.x * 16.0);
            rootDy = (float) (-p.y * 16.0);
            rootDz = (float) (p.z * 16.0);
        }
        return new SeatHumanoidPose(
                rootDx, rootDy, rootDz,
                toVanillaPart(pose.vanillaBone("body")),
                toVanillaPart(pose.vanillaBone("head")),
                toVanillaPart(pose.vanillaBone("left_arm")),
                toVanillaPart(pose.vanillaBone("right_arm")),
                toVanillaPart(pose.vanillaBone("left_leg")),
                toVanillaPart(pose.vanillaBone("right_leg"))
        );
    }

    @Nullable
    private static PartTransform toVanillaPart(@Nullable KeyAnimData data) {
        if (data == null) return null;
        Vec3 p = data.getPosition();
        Vec3 r = data.getRotation();
        return new PartTransform(
                (float) (-p.x * 16.0),
                (float) (-p.y * 16.0),
                (float) (p.z * 16.0),
                (float) (-r.x),
                (float) (-r.y),
                (float) r.z
        );
    }

    private static SeatHumanoidPose projectFromYsm(SeatPassengerPose pose) {
        KeyAnimData allBody = pose.bone("AllBody");
        float rootDx = 0f, rootDy = 0f, rootDz = 0f;
        if (allBody != null) {
            Vec3 p = allBody.getPosition();
            rootDx = (float) (-p.x * 16.0);
            rootDy = (float) (-p.y * 16.0);
            rootDz = (float) (p.z * 16.0);
        }

        // 躯干：合成 UpBody + UpperBody
        Vec3 upRot = sumRot(pose.bone("UpBody"), pose.bone("UpperBody"));
        float bodyX = (float) (-upRot.x);
        float bodyY = (float) (-upRot.y);
        float bodyZ = (float) upRot.z;
        PartTransform body = new PartTransform(0f, 0f, 0f, bodyX, bodyY, bodyZ);

        // 头部：合成 body + AllHead + Head
        Vec3 headSum = sumRot(pose.bone("AllHead"), pose.bone("Head"));
        PartTransform head = new PartTransform(
                0f, 0f, 0f,
                bodyX + (float) (-headSum.x),
                bodyY + (float) (-headSum.y),
                bodyZ + (float) headSum.z
        );

        Quaternionf bodyQ = new Quaternionf().rotateZYX(bodyZ, bodyY, bodyX);
        PartTransform leftArm = projectLimb(pose.bone("LeftArm"), pose.bone("LeftForeArm"), 4f, 6f, bodyQ);
        PartTransform rightArm = projectLimb(pose.bone("RightArm"), pose.bone("RightForeArm"), 4f, 6f, bodyQ);
        PartTransform leftLeg = projectLimb(pose.bone("LeftLeg"), pose.bone("LeftLowerLeg"), 6f, 6f, null);
        PartTransform rightLeg = projectLimb(pose.bone("RightLeg"), pose.bone("RightLowerLeg"), 6f, 6f, null);

        return new SeatHumanoidPose(rootDx, rootDy, rootDz, body, head, leftArm, rightArm, leftLeg, rightLeg);
    }

    @Nullable
    private static PartTransform projectLimb(
            @Nullable KeyAnimData upper,
            @Nullable KeyAnimData lower,
            float upperLen,
            float lowerLen,
            @Nullable Quaternionf parentRot
    ) {
        if (upper == null && lower == null) return null;
        Quaternionf qUpper = parentRot == null ? new Quaternionf() : new Quaternionf(parentRot);
        if (upper != null) {
            Vec3 r = upper.getRotation();
            qUpper.mul(new Quaternionf().rotateZYX((float) r.z, (float) (-r.y), (float) (-r.x)));
        }
        Quaternionf qLower = new Quaternionf(qUpper);
        if (lower != null) {
            Vec3 r = lower.getRotation();
            qLower.mul(new Quaternionf().rotateZYX((float) r.z, (float) (-r.y), (float) (-r.x)));
        }
        Vector3f vUpper = qUpper.transform(new Vector3f(0f, upperLen, 0f));
        Vector3f vLower = qLower.transform(new Vector3f(0f, lowerLen, 0f));
        Vector3f chord = vUpper.add(vLower);
        Vec2 angles = chordAngles(chord);
        return new PartTransform(0f, 0f, 0f, angles.x, angles.y, 0f);
    }

    /**
     * 求使 {@code rotateY(yRot) * rotateX(xRot) * (0, 1, 0) == normalize(dir)} 的原版 {@code ModelPart} 欧拉角。
     *
     * @return {@code Vec2(xRot, yRot)}（弧度）
     */
    public static Vec2 chordAngles(Vector3f dir) {
        float lenSq = dir.lengthSquared();
        if (!Float.isFinite(lenSq) || lenSq < 1e-8f) {
            return Vec2.ZERO;
        }
        float invLen = 1f / (float) Math.sqrt(lenSq);
        float ux = dir.x * invLen;
        float uy = Mth.clamp(dir.y * invLen, -1f, 1f);
        float uz = dir.z * invLen;
        float horizSq = ux * ux + uz * uz;
        if (uz <= 0f) {
            float xRot = -(float) Math.acos(uy);
            float yRot = horizSq > 1e-8f ? (float) Math.atan2(-ux, -uz) : 0f;
            return new Vec2(xRot, yRot);
        } else {
            float xRot = (float) Math.acos(uy);
            float yRot = horizSq > 1e-8f ? (float) Math.atan2(ux, uz) : 0f;
            return new Vec2(xRot, yRot);
        }
    }

    /**
     * 以原版胯部 {@code (0, 12, 0)} 为枢轴，计算躯干旋转后任意静止点 {@code (restX, restY, restZ)} 所需的附加像素位移。
     *
     * <p>用于驱动扁平兄弟结构的原版 {@code HumanoidModel}，使 {@code body}/{@code head}/{@code leftArm}/{@code rightArm}
     * 在躯干倾斜时整体贴合胯部且保持肩膀不脱节，同时让读取标准 {@code ModelPart} 的盔甲与 Curios 同步跟随。</p>
     */
    public static Vector3f hipPivotDelta(
            float restX, float restY, float restZ,
            float bodyXRot, float bodyYRot, float bodyZRot
    ) {
        Vector3f rel = new Vector3f(restX, restY - 12f, restZ);
        new Quaternionf().rotateZYX(bodyZRot, bodyYRot, bodyXRot).transform(rel);
        return new Vector3f(rel.x - restX, 12f + rel.y - restY, rel.z - restZ);
    }

    /**
     * 将玩家世界头部朝向换算为座椅局部系下的相对俯仰/偏航角（弧度），并按座椅视角限位裁剪。
     *
     * <p>返回值遵循 Spark-Core 右手系：抬头 {@code +pitch}、左转 {@code +yaw}；
     * 写入原版 {@code ModelPart} {@code head} 时取 {@code head.xRot -= look.x; head.yRot -= look.y;}。</p>
     *
     * @return {@code Vec2(pitchRad, yawRad)}
     */
    public static Vec2 computeHeadLookRadians(
            @Nullable Quaternion seatWorldRot,
            float headYawDeg,
            float headPitchDeg,
            float maxYawDeg,
            float minPitchDeg,
            float maxPitchDeg
    ) {
        Vec3 worldDir = Vec3.directionFromRotation(headPitchDeg, headYawDeg);
        Vector3f localDir = new Vector3f((float) worldDir.x, (float) worldDir.y, (float) worldDir.z);
        if (seatWorldRot != null) {
            Quaternionf inv = SparkMathKt.toQuaternionf(seatWorldRot).invert();
            inv.transform(localDir);
        }
        if (localDir.lengthSquared() < 1e-8f) {
            return Vec2.ZERO;
        }
        localDir.normalize();
        double yawRad = Math.atan2(-localDir.x, -localDir.z);
        double pitchRad = Math.asin(Mth.clamp(localDir.y, -1.0, 1.0));

        double yawLimit = Math.min(MAX_HEAD_YAW_RAD, Math.toRadians(Math.max(0f, maxYawDeg) * 0.5));
        double minPitch = Math.max(MIN_HEAD_PITCH_RAD, Math.toRadians(minPitchDeg));
        double maxPitch = Math.min(MAX_HEAD_PITCH_RAD, Math.toRadians(maxPitchDeg));
        if (minPitch > maxPitch) {
            double mid = (minPitch + maxPitch) * 0.5;
            minPitch = mid;
            maxPitch = mid;
        }
        yawRad = Mth.clamp(yawRad, -yawLimit, yawLimit);
        pitchRad = Mth.clamp(pitchRad, minPitch, maxPitch);
        return new Vec2((float) pitchRad, (float) yawRad);
    }

    private static Vec3 sumRot(@Nullable KeyAnimData a, @Nullable KeyAnimData b) {
        double x = (a != null ? a.getRotation().x : 0.0) + (b != null ? b.getRotation().x : 0.0);
        double y = (a != null ? a.getRotation().y : 0.0) + (b != null ? b.getRotation().y : 0.0);
        double z = (a != null ? a.getRotation().z : 0.0) + (b != null ? b.getRotation().z : 0.0);
        return new Vec3(x, y, z);
    }
}
