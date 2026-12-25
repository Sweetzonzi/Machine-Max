package io.github.sweetzonzi.machine_max.common.mech.beam;

import net.minecraft.world.phys.Vec3;

/**
 * 光束系统的纯数学核：等效距离衰减、扫掠子采样、OU 漂移与球面方向插值。
 *
 * <p>零 Minecraft 运行时世界依赖，可直接由 JUnit 单测核验。</p>
 */
public final class BeamMath {

    public static final int MAX_SUB_SAMPLES = 16;
    /** 单个微体素边长（1/16 格）。 */
    public static final double VOXEL_SIZE = 1.0 / 16.0;
    /** 松软地形（如泥土）的最低热熔阻抗下限（mm RHA），防止单发连穿数十格。 */
    public static final float MIN_TERRAIN_RHA = 10.0f;
    /** 穿深不足时的最低缓慢啃蚀效率下限。 */
    public static final double MIN_GNAW_EFFICIENCY = 0.01;

    private BeamMath() {
    }

    /**
     * 等效距离 = 实际传播距离 + Σ(已穿透 RHA × rhaToDistanceRatio)。
     */
    public static float effectiveDistance(float actualMeters, float consumedRha, float rhaToDistanceRatio) {
        return actualMeters + Math.max(0f, consumedRha) * Math.max(0f, rhaToDistanceRatio);
    }

    /**
     * 沿等效距离线性插值终效参数：{@code <= nearRange} 取 {@code nearValue}，
     * {@code >= maxRange} 取 {@code farValue}。
     */
    public static float interpolateRange(float effectiveDist, float nearRange, float maxRange,
                                         float nearValue, float farValue) {
        if (effectiveDist <= nearRange || maxRange <= nearRange) {
            return nearValue;
        }
        if (effectiveDist >= maxRange) {
            return farValue;
        }
        float t = (effectiveDist - nearRange) / (maxRange - nearRange);
        return nearValue + (farValue - nearValue) * t;
    }

    /**
     * 地形啃蚀效率：穿深大于等于方块 RHA 时为 1；不足时按二次方效率缓慢啃蚀，最低保留 {@link #MIN_GNAW_EFFICIENCY}。
     */
    public static double gnawEfficiency(float penNow, float blockRha) {
        if (!Float.isFinite(penNow) || penNow <= 0f
                || !Float.isFinite(blockRha) || blockRha < 0f || blockRha >= Float.MAX_VALUE * 0.5f) {
            return 0.0;
        }
        if (blockRha == 0f || penNow >= blockRha) {
            return 1.0;
        }
        double ratio = (double) penNow / blockRha;
        return Math.max(MIN_GNAW_EFFICIENCY, ratio * ratio);
    }

    /**
     * 计算单张地形微体素切片消耗的等效 RHA 烧蚀预算。
     */
    public static double terrainSliceRhaCost(float blockRha, float penNow, double thickness, float solidFillRatio) {
        double eff = gnawEfficiency(penNow, blockRha);
        if (eff <= 0.0) {
            return Double.POSITIVE_INFINITY;
        }
        double effectiveRha = Math.max(MIN_TERRAIN_RHA, blockRha);
        return (effectiveRha / eff) * Math.max(0.0, thickness) * Math.clamp(solidFillRatio, 0f, 1f);
    }

    /**
     * 将连续烧蚀深度随机量化为微体素步进（纯无状态概率舍入，保持期望雕刻深度守恒）。
     *
     * <p>例如 {@code drilled = 0.25 * VOXEL_SIZE} 时，以 25% 概率雕刻 1 层微体素、75% 概率不雕刻；
     * {@code drilled = 2.3 * VOXEL_SIZE} 时，保底雕刻 2 层、再以 30% 概率多雕刻 1 层。
     * 返回值钳位到 {@code [0, maxDepth]}。</p>
     */
    public static double stochasticCarveDepth(double drilled, double maxDepth, double randomUnit) {
        if (!Double.isFinite(drilled) || drilled <= 0.0 || !Double.isFinite(maxDepth) || maxDepth <= 0.0) {
            return 0.0;
        }
        double clampedDrilled = Math.min(drilled, maxDepth);
        double voxels = clampedDrilled / VOXEL_SIZE;
        double whole = Math.floor(voxels);
        double frac = voxels - whole;
        double u = Double.isFinite(randomUnit) ? Math.clamp(randomUnit, 0.0, 1.0) : 1.0;
        double count = whole + (frac > 0.0 && u < frac ? 1.0 : 0.0);
        if (count <= 0.0) {
            return 0.0;
        }
        return Math.min(maxDepth, count * VOXEL_SIZE);
    }

    /**
     * 对齐 {@code VoxelCarveMath.computeConeDelta} 自带的 {@code ±0.5 * VOXEL} 端面余量，
     * 使 1 体素深的雕刻段严格只啃掉 1 层体素，且不退化为零长球形。
     */
    public static double carveEndDistance(double segStart, double segEnd) {
        return Math.max(segStart + 0.01, segEnd - 0.5 * VOXEL_SIZE);
    }

    /**
     * 综合扫掠角度、最大射程与光束宽度计算本 tick 子采样数：同时限制远端弦长不超过光束宽度、相邻子采样夹角不超过 5°，结果钳位在 {@code [1, MAX_SUB_SAMPLES]}。
     */
    public static int calcSubSamples(double sweepDeg, double maxRange, double beamWidth) {
        if (!Double.isFinite(sweepDeg) || sweepDeg <= 0.0) {
            return 1;
        }
        double clampedAngle = Math.clamp(sweepDeg, 0.0, 180.0);
        double farEndDisplacement = 2.0 * Math.max(0.0, maxRange) * Math.sin(Math.toRadians(clampedAngle * 0.5));
        int farEndSamples = (int) Math.ceil(farEndDisplacement / Math.max(beamWidth, 0.05));
        int angleSamples = (int) Math.ceil(clampedAngle / 5.0);
        return Math.clamp(Math.max(1, Math.max(farEndSamples, angleSamples)), 1, MAX_SUB_SAMPLES);
    }

    /**
     * 离散 Ornstein-Uhlenbeck 平滑漂移单步更新：按半衰期 {@code halfLifeSec} 向 0 衰减并叠加强度匹配 {@code maxDevMil} 的平稳高斯噪声，输出限幅在 {@code ±4 * maxDevMil}。
     */
    public static float nextDriftMil(float currentMil, float dtSeconds, float maxDevMil,
                                     float halfLifeSec, double gaussianSample) {
        if (!Float.isFinite(maxDevMil) || maxDevMil <= 0f) {
            return 0f;
        }
        if (!Float.isFinite(halfLifeSec) || halfLifeSec <= 1e-4f) {
            return 0f;
        }
        double dt = Math.max(0.0, dtSeconds);
        double decay = Math.pow(0.5, dt / halfLifeSec);
        double noiseScale = maxDevMil * Math.sqrt(Math.max(0.0, 1.0 - decay * decay));
        double sample = Double.isFinite(gaussianSample) ? gaussianSample : 0.0;
        double next = currentMil * decay + sample * noiseScale;
        double bound = 4.0 * maxDevMil;
        return (float) Math.clamp(next, -bound, bound);
    }

    /**
     * 将方位/俯仰漂移角（密位）施加到参考方向上。
     */
    public static Vec3 applyDrift(Vec3 refDir, Vec3 upHint, float azimuthMil, float elevationMil) {
        Vec3 forward = safeNormalize(refDir, new Vec3(0.0, 0.0, 1.0));
        if (azimuthMil == 0f && elevationMil == 0f) {
            return forward;
        }
        Vec3 side = forward.cross(upHint);
        if (side.lengthSqr() < 1e-8) {
            Vec3 fallback = Math.abs(forward.y) < 0.9 ? new Vec3(0.0, 1.0, 0.0) : new Vec3(1.0, 0.0, 0.0);
            side = forward.cross(fallback);
        }
        Vec3 right = side.normalize();
        Vec3 localUp = right.cross(forward).normalize();
        double eleRad = elevationMil / 1000.0;
        double aziRad = azimuthMil / 1000.0;
        Vec3 pitched = rotateAroundAxis(forward, right, eleRad);
        return safeNormalize(rotateAroundAxis(pitched, localUp, aziRad), forward);
    }

    /**
     * 两个单位方向之间的球面插值；近似共线时回退归一化线性插值。
     */
    public static Vec3 slerpDirection(Vec3 from, Vec3 to, double t) {
        double alpha = Math.clamp(t, 0.0, 1.0);
        Vec3 a = safeNormalize(from, new Vec3(0.0, 0.0, 1.0));
        Vec3 b = safeNormalize(to, a);
        if (alpha <= 0.0) {
            return a;
        }
        if (alpha >= 1.0) {
            return b;
        }
        double dot = Math.clamp(a.dot(b), -1.0, 1.0);
        if (Math.abs(dot) > 0.9999) {
            return safeNormalize(a.lerp(b, alpha), a);
        }
        double theta = Math.acos(dot);
        double sinTheta = Math.sin(theta);
        double wa = Math.sin((1.0 - alpha) * theta) / sinTheta;
        double wb = Math.sin(alpha * theta) / sinTheta;
        return safeNormalize(a.scale(wa).add(b.scale(wb)), b);
    }

    /**
     * 两个方向之间的夹角（度）。
     */
    public static double angleDegrees(Vec3 a, Vec3 b) {
        Vec3 na = safeNormalize(a, new Vec3(0.0, 0.0, 1.0));
        Vec3 nb = safeNormalize(b, na);
        double dot = Math.clamp(na.dot(nb), -1.0, 1.0);
        return Math.toDegrees(Math.acos(dot));
    }

    /**
     * 计算入射方向相对表面的镜面反射单位向量；法线退化时退回反方向，背向入射侧时自动翻转。
     */
    public static Vec3 reflectDirection(Vec3 incomingDir, Vec3 surfaceNormal) {
        Vec3 d = safeNormalize(incomingDir, new Vec3(0.0, 0.0, 1.0));
        Vec3 n = outwardNormal(d, surfaceNormal);
        return safeNormalize(d.subtract(n.scale(2.0 * d.dot(n))), n);
    }

    /**
     * 生成未击穿散射细束的确定性单位方向：偶数索引围绕镜面反射角收窄，奇数索引围绕表面法线展开漫散射，
     * 并强制所有方向留在反射半球内（{@code dot(out, n) >= 0.08}）。
     */
    public static Vec3 scatterDirection(Vec3 incomingDir, Vec3 surfaceNormal,
                                        int rayIndex, int rayCount, long seed) {
        Vec3 d = safeNormalize(incomingDir, new Vec3(0.0, 0.0, 1.0));
        Vec3 n = outwardNormal(d, surfaceNormal);
        Vec3 reflect = safeNormalize(d.subtract(n.scale(2.0 * d.dot(n))), n);

        int count = Math.max(1, rayCount);
        int idx = Math.floorMod(rayIndex, count);

        double uBase = hash01(seed ^ 0x9E3779B97F4A7C15L);
        double uPhi = hash01(seed ^ (idx * 0xBF58476D1CE4E5B9L) ^ 0x165667B19E3779F9L);
        double uTheta = hash01(seed ^ (idx * 0x94D049BB133111EBL) ^ 0xD6E8FEB86659FD93L);

        double azimuth = ((idx + 0.15 + 0.70 * uPhi) / count + uBase) * (Math.PI * 2.0);
        boolean specular = (idx & 1) == 0;
        Vec3 axis = specular ? reflect : n;
        double coneDeg = specular ? (8.0 + 26.0 * uTheta) : (28.0 + 44.0 * uTheta);
        double coneRad = Math.toRadians(coneDeg);
        double sinT = Math.sin(coneRad);
        double cosT = Math.cos(coneRad);

        Vec3 tangentA = orthogonalUnit(axis);
        Vec3 tangentB = axis.cross(tangentA).normalize();
        Vec3 candidate = safeNormalize(
                axis.scale(cosT)
                        .add(tangentA.scale(sinT * Math.cos(azimuth)))
                        .add(tangentB.scale(sinT * Math.sin(azimuth))),
                n
        );

        double dotN = candidate.dot(n);
        if (dotN < 0.08) {
            candidate = safeNormalize(candidate.add(n.scale(0.12 - dotN)), n);
        }
        return candidate;
    }

    /**
     * 按确定性哈希在 {@code [0.55, 1.15] × baseLength} 内给出散射细束长度。
     */
    public static double scatterRayLength(double baseLength, long seed) {
        if (!Double.isFinite(baseLength) || baseLength <= 0.0) {
            return 0.0;
        }
        return baseLength * (0.55 + 0.60 * hash01(seed ^ 0xD1B54A32D192ED03L));
    }

    private static Vec3 outwardNormal(Vec3 incomingUnit, Vec3 surfaceNormal) {
        Vec3 n = safeNormalize(surfaceNormal, incomingUnit.scale(-1.0));
        return n.dot(incomingUnit) > 0.0 ? n.scale(-1.0) : n;
    }

    private static Vec3 orthogonalUnit(Vec3 axis) {
        Vec3 helper = Math.abs(axis.y) < 0.9 ? new Vec3(0.0, 1.0, 0.0) : new Vec3(1.0, 0.0, 0.0);
        return safeNormalize(axis.cross(helper), new Vec3(1.0, 0.0, 0.0));
    }

    private static double hash01(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return ((z >>> 11) & ((1L << 53) - 1)) * (1.0 / (1L << 53));
    }

    private static Vec3 rotateAroundAxis(Vec3 v, Vec3 axis, double angleRad) {
        double cos = Math.cos(angleRad);
        double sin = Math.sin(angleRad);
        return v.scale(cos)
                .add(axis.cross(v).scale(sin))
                .add(axis.scale(axis.dot(v) * (1.0 - cos)));
    }

    private static Vec3 safeNormalize(Vec3 v, Vec3 fallback) {
        double lenSqr = v.lengthSqr();
        if (!Double.isFinite(lenSqr) || lenSqr < 1e-12) {
            return fallback;
        }
        return v.scale(1.0 / Math.sqrt(lenSqr));
    }
}
