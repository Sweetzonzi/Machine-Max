package io.github.sweetzonzi.machine_max.common.mech.beam;

import io.github.sweetzonzi.machine_max.common.mech.ray.PlatformRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveProfile;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveResult;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.List;

/**
 * 光束对地形的微体素热熔烧蚀工具。
 *
 * <p>纯数学部分（切片能耗与区间合并）不依赖 Minecraft 运行时，供单测直接核验。</p>
 */
public final class BeamAblation {

    public static final double DEFAULT_MERGE_GAP = 0.15;
    private static final double MIN_CARVE_RADIUS = 0.05;
    private static final double MAX_CARVE_RADIUS = 0.45;
    private static final double SEGMENT_PAD = 0.04;
    private static final double MIN_RESISTANCE = 0.5;

    private BeamAblation() {
    }

    public record Segment(double start, double end) {
    }

    public record AblationResult(Vec3 endPosition, boolean hitSolid, boolean carved, int carvedVoxels) {
    }

    /**
     * 计算单张微体素切片消耗的烧蚀能量。
     *
     * @param destroySpeed   方块硬度；非有限或负值表示不可破坏，返回正无穷
     * @param thickness      切片厚度（米）
     * @param solidFillRatio 切片实心占比 {@code [0, 1]}
     * @return 该切片能耗；不可破坏时返回 {@link Double#POSITIVE_INFINITY}
     */
    public static double sliceEnergyCost(float destroySpeed, double thickness, float solidFillRatio) {
        if (!Float.isFinite(destroySpeed) || destroySpeed < 0f) {
            return Double.POSITIVE_INFINITY;
        }
        double resistance = Math.max(MIN_RESISTANCE, destroySpeed);
        double clampedThickness = Math.max(0.0, thickness);
        double clampedFill = Math.clamp(solidFillRatio, 0f, 1f);
        return resistance * clampedThickness * clampedFill;
    }

    /**
     * 将一段连续实心烧蚀区间并入有序区间表；与末段空隙不超过 {@code mergeGap} 时合并，减少跨空气的重复调用。
     */
    public static void mergeSpan(List<Segment> segments, double spanStart, double spanEnd, double mergeGap) {
        if (!Double.isFinite(spanStart) || !Double.isFinite(spanEnd) || spanEnd <= spanStart + 1e-5) {
            return;
        }
        if (segments.isEmpty()) {
            segments.add(new Segment(spanStart, spanEnd));
            return;
        }
        int lastIdx = segments.size() - 1;
        Segment last = segments.get(lastIdx);
        if (spanStart - last.end() <= mergeGap) {
            segments.set(lastIdx, new Segment(last.start(), Math.max(last.end(), spanEnd)));
        } else {
            segments.add(new Segment(spanStart, spanEnd));
        }
    }

    /**
     * 在服务端主线程沿 {@code origin → maxEnd} 执行微体素烧蚀并计算实际光束终点。
     *
     * <p>VoxelCarve 被禁用或能量预算非正时，回退普通碰撞射线检测且不雕刻地形。</p>
     */
    public static AblationResult ablate(
            ServerLevel level,
            Vec3 origin,
            Vec3 maxEnd,
            float beamRadius,
            double energyBudget,
            float roughness,
            int seed
    ) {
        Vec3 delta = maxEnd.subtract(origin);
        double totalLen = delta.length();
        if (!Double.isFinite(totalLen) || totalLen < 1e-6) {
            return new AblationResult(maxEnd, false, false, 0);
        }

        if (!TerrainVoxelDamage.isEnabled() || energyBudget <= 0.0) {
            RayHit hit = PlatformRayHit.clipTerrain(level, null, origin, maxEnd,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, false);
            return new AblationResult(hit != null ? hit.point() : maxEnd, hit != null, false, 0);
        }

        Vec3 dir = delta.scale(1.0 / totalLen);
        float carveRadius = (float) Math.clamp(beamRadius, MIN_CARVE_RADIUS, MAX_CARVE_RADIUS);

        PlatformRayHit platformHit = PlatformRayHit.clip(level, origin, maxEnd, false);
        Vec3 effectiveEnd = platformHit != null ? platformHit.point() : maxEnd;
        double effectiveLen = platformHit != null ? origin.distanceTo(effectiveEnd) : totalLen;

        double[] remaining = {energyBudget};
        double[] stopDist = {effectiveLen};
        boolean[] hitSolid = {platformHit != null};
        List<Segment> segments = new ArrayList<>(4);

        TerrainVoxelDamage.walkSolidSlices(level, origin, effectiveEnd, carveRadius, slice -> {
            int entryCount = slice.entryCount();
            double weightedSpeed = 0.0;
            int totalSolid = 0;

            for (int k = 0; k < entryCount; k++) {
                BlockPos pos = slice.blockPos(k);
                BlockState state = slice.blockState(k);
                float destroySpeed = state.getDestroySpeed(level, pos);
                if (destroySpeed < 0f || !TerrainVoxelDamage.isBlockCarvable(level, pos, state)) {
                    stopDist[0] = slice.startDistance();
                    hitSolid[0] = true;
                    return false;
                }
                int count = slice.solidVoxelCount(k);
                weightedSpeed += (double) destroySpeed * count;
                totalSolid += count;
            }

            float avgDestroySpeed = totalSolid > 0 ? (float) (weightedSpeed / totalSolid) : 0f;
            double cost = sliceEnergyCost(avgDestroySpeed, slice.thickness(), slice.solidFillRatio());
            if (!Double.isFinite(cost)) {
                stopDist[0] = slice.startDistance();
                hitSolid[0] = true;
                return false;
            }

            if (cost <= remaining[0]) {
                remaining[0] -= cost;
                mergeSpan(segments, slice.startDistance(), slice.endDistance(), DEFAULT_MERGE_GAP);
                return true;
            }

            double fraction = cost > 0.0 ? Math.clamp(remaining[0] / cost, 0.0, 1.0) : 0.0;
            double endDist = slice.startDistance() + slice.thickness() * fraction;
            mergeSpan(segments, slice.startDistance(), endDist, DEFAULT_MERGE_GAP);
            remaining[0] = 0.0;
            stopDist[0] = endDist;
            hitSolid[0] = true;
            return false;
        });

        int carvedVoxels = 0;
        if (!segments.isEmpty()) {
            VoxelCarveProfile profile = VoxelCarveProfile.thermal(roughness, seed);
            for (Segment seg : segments) {
                double s = Math.max(0.0, seg.start() - SEGMENT_PAD);
                double e = Math.min(effectiveLen, seg.end() + SEGMENT_PAD);
                if (e <= s + 1e-5) {
                    continue;
                }
                VoxelCarveResult res = TerrainVoxelDamage.carveTunnel(
                        level,
                        origin.add(dir.scale(s)),
                        origin.add(dir.scale(e)),
                        carveRadius,
                        profile
                );
                carvedVoxels += res.newlyCarvedVoxels();
            }
        }

        Vec3 endPos = origin.add(dir.scale(stopDist[0]));
        return new AblationResult(endPos, hitSolid[0], carvedVoxels > 0, carvedVoxels);
    }
}
