package io.github.sweetzonzi.machine_max.common.control;

import com.jme3.math.Matrix3f;
import com.jme3.math.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 汽车防倾杆（横向稳定杆）的纯力学与车轴配对计算工具。
 * <p>不访问物理世界或游戏对象；采用与主悬挂刚度/阻尼成比例的无量纲倍率，
 * 按同轴左右轮的垂向行程差和相对速度计算成对的反向竖直转移力，并对显式刚度与阻尼做数值稳定钳位。</p>
 */
public final class AntiRollBar {
    /** 归入同一根车轴的最大纵向（局部 Z）间距（m），约 0.8 像素，兼容镜像微差且不误合并小尺寸遥控车前后轴。 */
    public static final float DEFAULT_AXLE_Z_TOLERANCE = 0.05f;
    /** 车轮参与左右配对所需的最小横向偏移（m），过滤中置单轨轮同时兼容窄轮距小车。 */
    public static final float DEFAULT_MIN_HALF_TRACK = 0.05f;
    /** 左右行程差死区（m），避免平地静置时的微振阻止休眠。 */
    public static final float DISPLACEMENT_DEADBAND = 0.002f;
    /** 左右相对垂向速度死区（m/s）。 */
    public static final float VELOCITY_DEADBAND = 0.01f;
    /** 显式弹簧刚度稳定因子上限（k_eff * W * dt² <= factor）。 */
    public static final float MAX_SPRING_STABILITY_FACTOR = 0.5f;
    /** 显式阻尼稳定因子上限（d_eff * W * dt <= factor < 1，保证单步不反向过冲）。 */
    public static final float MAX_DAMPING_STABILITY_FACTOR = 0.8f;

    private AntiRollBar() {
    }

    /**
     * 单个车轮在车控局部坐标系下的平面位置。
     *
     * @param index  调用方列表中的车轮索引
     * @param localX 横向位置（m），负为左、正为右
     * @param localZ 纵向位置（m），负为前、正为后
     */
    public record WheelStation(int index, float localX, float localZ) {
    }

    /**
     * 同一车轴上配成一对的左右车轮索引。
     *
     * @param leftIndex  左侧车轮索引（localX < 0）
     * @param rightIndex 右侧车轮索引（localX > 0）
     */
    public record AxlePair(int leftIndex, int rightIndex) {
    }

    /**
     * 将车轮按局部 Z 聚类为车轴，再在每根车轴内按局部 X 从外向内配成左右对。
     * <p>单侧缺失、三轮或中置单轨轮不会产生配对；双胎同轴（左右各两轮）会按外对外、内对内配成两对。</p>
     *
     * @param stations       全部候选车轮位置
     * @param axleZTolerance 同一车轴允许的局部 Z 跨度（m），须为正有限数
     * @param minHalfTrack   车轮离中心线的最小横向距离（m），须为非负有限数
     * @return 按纵向位置排好序的左右轮配对列表
     */
    public static List<AxlePair> pairAxles(List<WheelStation> stations, float axleZTolerance, float minHalfTrack) {
        if (stations == null || stations.size() < 2
                || !Float.isFinite(axleZTolerance) || axleZTolerance <= 0f
                || !Float.isFinite(minHalfTrack) || minHalfTrack < 0f) {
            return List.of();
        }
        List<WheelStation> valid = new ArrayList<>(stations.size());
        for (WheelStation station : stations) {
            if (station == null || !Float.isFinite(station.localX()) || !Float.isFinite(station.localZ())) {
                continue;
            }
            if (Math.abs(station.localX()) >= minHalfTrack) {
                valid.add(station);
            }
        }
        if (valid.size() < 2) {
            return List.of();
        }
        valid.sort(Comparator.comparingDouble(WheelStation::localZ));

        List<AxlePair> pairs = new ArrayList<>();
        List<WheelStation> cluster = new ArrayList<>();
        float clusterAnchorZ = Float.NaN;
        for (WheelStation station : valid) {
            if (cluster.isEmpty()) {
                cluster.add(station);
                clusterAnchorZ = station.localZ();
            } else if (Math.abs(station.localZ() - clusterAnchorZ) <= axleZTolerance) {
                cluster.add(station);
            } else {
                collectClusterPairs(cluster, pairs);
                cluster.clear();
                cluster.add(station);
                clusterAnchorZ = station.localZ();
            }
        }
        collectClusterPairs(cluster, pairs);
        return pairs;
    }

    private static void collectClusterPairs(List<WheelStation> cluster, List<AxlePair> out) {
        if (cluster.size() < 2) {
            return;
        }
        List<WheelStation> lefts = new ArrayList<>();
        List<WheelStation> rights = new ArrayList<>();
        for (WheelStation station : cluster) {
            if (station.localX() < 0f) {
                lefts.add(station);
            } else if (station.localX() > 0f) {
                rights.add(station);
            }
        }
        if (lefts.isEmpty() || rights.isEmpty()) {
            return;
        }
        // 外侧对外侧、内侧对内侧配对，保证双胎同轴或对称多轮组配对稳定。
        lefts.sort(Comparator.comparingDouble(WheelStation::localX));
        rights.sort(Comparator.comparingDouble(WheelStation::localX).reversed());
        int count = Math.min(lefts.size(), rights.size());
        for (int i = 0; i < count; i++) {
            out.add(new AxlePair(lefts.get(i).index(), rights.get(i).index()));
        }
    }

    /**
     * 计算左右成对悬挂反相施力在单自由度差动坐标 {@code (e_L - e_R)} 上的等效逆质量（1/kg）。
     * <p>考虑车轮平移、车体平移以及各自在施力点产生的转动耦合；当左右两轮挂在同一车体刚体上时，
     * 车体的竖直平移项相互抵消，滚转角耦合项合并计入。</p>
     *
     * @param sameChassis  左右悬挂是否连接在同一个车体刚体上
     * @param invMassAL    左侧车体刚体逆质量（1/kg）
     * @param invMassBL    左侧车轮刚体逆质量（1/kg）
     * @param invMassAR    右侧车体刚体逆质量（1/kg）
     * @param invMassBR    右侧车轮刚体逆质量（1/kg）
     * @param invInertiaAL 左侧车体世界逆惯量张量
     * @param invInertiaBL 左侧车轮世界逆惯量张量
     * @param invInertiaAR 右侧车体世界逆惯量张量
     * @param invInertiaBR 右侧车轮世界逆惯量张量
     * @param relAL        左侧车体施力点相对质心的世界偏移（m）
     * @param relBL        左侧车轮施力点相对质心的世界偏移（m）
     * @param relAR        右侧车体施力点相对质心的世界偏移（m）
     * @param relBR        右侧车轮施力点相对质心的世界偏移（m）
     * @param unitYL       左侧朝上的悬挂单位轴（世界系）
     * @param unitYR       右侧朝上的悬挂单位轴（世界系）
     * @return 等效逆质量（1/kg），输入退化时返回 0
     */
    public static float pairInverseMass(
            boolean sameChassis,
            float invMassAL, float invMassBL,
            float invMassAR, float invMassBR,
            Matrix3f invInertiaAL, Matrix3f invInertiaBL,
            Matrix3f invInertiaAR, Matrix3f invInertiaBR,
            Vector3f relAL, Vector3f relBL,
            Vector3f relAR, Vector3f relBR,
            Vector3f unitYL, Vector3f unitYR
    ) {
        if (invMassAL < 0f || invMassBL < 0f || invMassAR < 0f || invMassBR < 0f) {
            return 0f;
        }
        double total = invMassBL + invMassBR
                + angularInverseMass(invInertiaBL, relBL, unitYL)
                + angularInverseMass(invInertiaBR, relBR, unitYR);
        if (sameChassis) {
            // 同车体两侧施力分别为 +unitYL 和 -unitYR：合平移冲量沿 (unitYL - unitYR)，
            // 合角冲量沿 (relAL × unitYL - relAR × unitYR)。
            float dx = unitYL.x - unitYR.x;
            float dy = unitYL.y - unitYR.y;
            float dz = unitYL.z - unitYR.z;
            total += invMassAL * (dx * dx + dy * dy + dz * dz);

            Vector3f torqueL = relAL.cross(unitYL, new Vector3f());
            Vector3f torqueR = relAR.cross(unitYR, new Vector3f());
            Vector3f netTorqueDir = torqueL.subtractLocal(torqueR);
            Vector3f tmp = invInertiaAL.mult(netTorqueDir, new Vector3f());
            total += Math.max(0.0, netTorqueDir.dot(tmp));
        } else {
            total += invMassAL + invMassAR
                    + angularInverseMass(invInertiaAL, relAL, unitYL)
                    + angularInverseMass(invInertiaAR, relAR, unitYR);
        }
        if (!Double.isFinite(total) || total <= 0.0) {
            return 0f;
        }
        return (float) total;
    }

    private static double angularInverseMass(Matrix3f invInertia, Vector3f relPos, Vector3f axis) {
        if (invInertia == null || relPos == null || axis == null) {
            return 0.0;
        }
        Vector3f rCrossN = relPos.cross(axis, new Vector3f());
        Vector3f tmp = invInertia.mult(rCrossN, new Vector3f());
        double val = rCrossN.dot(tmp);
        return Double.isFinite(val) && val > 0.0 ? val : 0.0;
    }

    /**
     * 计算一对同轴左右轮之间的防倾转移力标量（N）。
     * <p>位移与速度均沿朝上的悬挂轴度量（车轮相对车体向上压缩为正）。当左轮压缩量大于右轮
     * （{@code leftDisplacement > rightDisplacement}，即车体向左倾）时返回正力 {@code F > 0}：
     * 左侧对车体施 {@code +F}（向上顶）、对左轮施 {@code -F}（向下压）；
     * 右侧对车体施 {@code -F}（向下拉）、对右轮施 {@code +F}（向上提），从而产生抵抗左倾的恢复力矩。</p>
     *
     * @param leftDisplacement  左轮相对平衡点的向上压缩位移（m）
     * @param rightDisplacement 右轮相对平衡点的向上压缩位移（m）
     * @param leftVelocity      左轮相对车体的向上压缩速度（m/s）
     * @param rightVelocity     右轮相对车体的向上压缩速度（m/s）
     * @param leftStiffness     左侧主悬挂 Y 轴刚度（N/m）
     * @param rightStiffness    右侧主悬挂 Y 轴刚度（N/m）
     * @param leftDamping       左侧主悬挂 Y 轴阻尼（N·s/m）
     * @param rightDamping      右侧主悬挂 Y 轴阻尼（N·s/m）
     * @param stiffnessRatio    防倾刚度占同轴主悬挂较小刚度的无量纲倍率（>= 0）
     * @param dampingRatio      防倾阻尼占同轴主悬挂较小阻尼的无量纲倍率（>= 0）
     * @param pairInverseMass   该对车轮的等效逆质量（1/kg），须为正有限数
     * @param dt                物理步长（s），须为正有限数
     * @return 防倾转移力标量（N）；关闭、死区内或输入非法时返回 0
     */
    public static float computeForce(
            float leftDisplacement, float rightDisplacement,
            float leftVelocity, float rightVelocity,
            float leftStiffness, float rightStiffness,
            float leftDamping, float rightDamping,
            float stiffnessRatio, float dampingRatio,
            float pairInverseMass, float dt
    ) {
        if (!Float.isFinite(leftDisplacement) || !Float.isFinite(rightDisplacement)
                || !Float.isFinite(leftVelocity) || !Float.isFinite(rightVelocity)
                || !Float.isFinite(leftStiffness) || !Float.isFinite(rightStiffness)
                || !Float.isFinite(leftDamping) || !Float.isFinite(rightDamping)
                || !Float.isFinite(stiffnessRatio) || stiffnessRatio < 0f
                || !Float.isFinite(dampingRatio) || dampingRatio < 0f
                || !Float.isFinite(pairInverseMass) || pairInverseMass <= 0f
                || !Float.isFinite(dt) || dt <= 0f) {
            return 0f;
        }
        if (stiffnessRatio == 0f && dampingRatio == 0f) {
            return 0f;
        }
        float deltaY = leftDisplacement - rightDisplacement;
        float deltaV = leftVelocity - rightVelocity;
        if (Math.abs(deltaY) < DISPLACEMENT_DEADBAND && Math.abs(deltaV) < VELOCITY_DEADBAND) {
            return 0f;
        }

        double springForce = 0.0;
        float baseK = Math.min(leftStiffness, rightStiffness);
        if (stiffnessRatio > 0f && baseK > 0f && Math.abs(deltaY) > DISPLACEMENT_DEADBAND) {
            float effectiveDeltaY = Math.copySign(Math.abs(deltaY) - DISPLACEMENT_DEADBAND, deltaY);
            double maxStableK = MAX_SPRING_STABILITY_FACTOR / ((double) pairInverseMass * dt * dt);
            double effectiveK = Math.min((double) baseK * stiffnessRatio, maxStableK);
            springForce = effectiveK * effectiveDeltaY;
        }

        double dampingForce = 0.0;
        float baseD = Math.min(leftDamping, rightDamping);
        if (dampingRatio > 0f && baseD > 0f && Math.abs(deltaV) > VELOCITY_DEADBAND) {
            double maxStableD = MAX_DAMPING_STABILITY_FACTOR / ((double) pairInverseMass * dt);
            double effectiveD = Math.min((double) baseD * dampingRatio, maxStableD);
            dampingForce = effectiveD * deltaV;
        }

        double total = springForce + dampingForce;
        if (!Double.isFinite(total) || Math.abs(total) > Float.MAX_VALUE) {
            return 0f;
        }
        return (float) total;
    }
}
