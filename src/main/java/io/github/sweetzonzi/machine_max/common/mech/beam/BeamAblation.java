package io.github.sweetzonzi.machine_max.common.mech.beam;

import cn.solarmoon.spark_core.physics.platform.MovingPlatforms;
import cn.solarmoon.spark_core.physics.platform.PlatformHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.PlatformRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveProfile;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveResult;
import io.github.sweetzonzi.voxel_carve.api.VoxelRaySlice;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
     * <p>VoxelCarve 被禁用或能量预算非正时，回退普通碰撞射线检测且不雕刻地形；Create 装置作为只读硬阻挡，
     * 区块平台（Sable/VS）与世界地形按世界距离统一归并扣减能量并在各自坐标空间雕刻隧道。</p>
     *
     * @param level        服务端世界
     * @param origin       光束世界起点（格）
     * @param maxEnd       光束最大世界终点（格）
     * @param beamRadius   光束半径（格）
     * @param energyBudget 烧蚀能量预算
     * @param roughness    烧蚀毛刺粗糙度 {@code [0, 1]}
     * @param seed         随机种子
     * @return 烧蚀终点、是否命中实体及雕刻统计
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

        // Create 装置保持只读硬阻挡，先截断有效射程；区块平台（Sable/VS）走下方微体素切片参与烧蚀。
        PlatformHit contraptionHit = MovingPlatforms.clipContraptions(level, origin, maxEnd);
        Vec3 effectiveEnd = contraptionHit != null ? contraptionHit.getLocation() : maxEnd;
        double effectiveLen = contraptionHit != null ? origin.distanceTo(effectiveEnd) : totalLen;

        // 收集区块平台切片；未命中任何区块平台时走零额外分配的世界单趟快路径。
        Map<String, PlatformBeamTarget> platformTargets = null;
        List<BeamSlice> mergedSlices = null;
        if (MovingPlatforms.isAvailable()) {
            Map<String, PlatformBeamTarget>[] targetsRef = new Map[]{null};
            List<BeamSlice>[] slicesRef = new List[]{null};
            MovingPlatforms.walkStorageSlices(level, origin, effectiveEnd, carveRadius,
                    (frame, offset, localStart, localEnd, slice) -> {
                        if (targetsRef[0] == null) {
                            targetsRef[0] = new LinkedHashMap<>(2);
                            slicesRef[0] = new ArrayList<>(16);
                        }
                        PlatformBeamTarget target = targetsRef[0].computeIfAbsent(frame.getId(), id -> {
                            Vec3 lDelta = localEnd.subtract(localStart);
                            double lLen = lDelta.length();
                            Vec3 lDir = lLen > 1e-9 ? lDelta.scale(1.0 / lLen) : Vec3.ZERO;
                            return new PlatformBeamTarget(offset, localStart, lDir, lLen);
                        });
                        double cost = evaluateSliceCost(level, slice);
                        slicesRef[0].add(new BeamSlice(
                                offset + slice.startDistance(),
                                offset + slice.endDistance(),
                                cost,
                                target));
                        return true;
                    });
            platformTargets = targetsRef[0];
            mergedSlices = slicesRef[0];
        }

        double[] remaining = {energyBudget};
        double[] stopDist = {effectiveLen};
        boolean[] hitSolid = {contraptionHit != null};
        List<Segment> worldSegments = new ArrayList<>(4);

        if (mergedSlices == null) {
            TerrainVoxelDamage.walkSolidSlices(level, origin, effectiveEnd, carveRadius, slice -> {
                double cost = evaluateSliceCost(level, slice);
                if (!Double.isFinite(cost)) {
                    stopDist[0] = slice.startDistance();
                    hitSolid[0] = true;
                    return false;
                }
                if (cost <= remaining[0]) {
                    remaining[0] -= cost;
                    mergeSpan(worldSegments, slice.startDistance(), slice.endDistance(), DEFAULT_MERGE_GAP);
                    return true;
                }
                double fraction = cost > 0.0 ? Math.clamp(remaining[0] / cost, 0.0, 1.0) : 0.0;
                double endDist = slice.startDistance() + slice.thickness() * fraction;
                mergeSpan(worldSegments, slice.startDistance(), endDist, DEFAULT_MERGE_GAP);
                remaining[0] = 0.0;
                stopDist[0] = endDist;
                hitSolid[0] = true;
                return false;
            });
        } else {
            List<BeamSlice> allSlices = mergedSlices;
            TerrainVoxelDamage.walkSolidSlices(level, origin, effectiveEnd, carveRadius, slice -> {
                allSlices.add(new BeamSlice(slice.startDistance(), slice.endDistance(),
                        evaluateSliceCost(level, slice), null));
                return true;
            });
            allSlices.sort(Comparator.comparingDouble(BeamSlice::startDist));
            for (BeamSlice slice : allSlices) {
                if (!Double.isFinite(slice.cost())) {
                    stopDist[0] = slice.startDist();
                    hitSolid[0] = true;
                    break;
                }
                List<Segment> targetSegments = slice.platform() != null ? slice.platform().segments : worldSegments;
                if (slice.cost() <= remaining[0]) {
                    remaining[0] -= slice.cost();
                    mergeSpan(targetSegments, slice.startDist(), slice.endDist(), DEFAULT_MERGE_GAP);
                } else {
                    double thickness = Math.max(0.0, slice.endDist() - slice.startDist());
                    double fraction = slice.cost() > 0.0 ? Math.clamp(remaining[0] / slice.cost(), 0.0, 1.0) : 0.0;
                    double endDist = slice.startDist() + thickness * fraction;
                    mergeSpan(targetSegments, slice.startDist(), endDist, DEFAULT_MERGE_GAP);
                    remaining[0] = 0.0;
                    stopDist[0] = endDist;
                    hitSolid[0] = true;
                    break;
                }
            }
        }

        int carvedVoxels = 0;
        VoxelCarveProfile profile = null;
        if (!worldSegments.isEmpty()) {
            profile = VoxelCarveProfile.thermal(roughness, seed);
            for (Segment seg : worldSegments) {
                double s = Math.max(0.0, seg.start() - SEGMENT_PAD);
                double e = Math.min(effectiveLen, seg.end() + SEGMENT_PAD);
                if (e <= s + 1e-5) continue;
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
        if (platformTargets != null) {
            for (PlatformBeamTarget target : platformTargets.values()) {
                if (target.segments.isEmpty() || target.localLen <= 1e-6) continue;
                if (profile == null) profile = VoxelCarveProfile.thermal(roughness, seed);
                for (Segment seg : target.segments) {
                    double s = Math.max(0.0, seg.start() - target.worldOffset - SEGMENT_PAD);
                    double e = Math.min(target.localLen, seg.end() - target.worldOffset + SEGMENT_PAD);
                    if (e <= s + 1e-5) continue;
                    VoxelCarveResult res = TerrainVoxelDamage.carveTunnel(
                            level,
                            target.localStart.add(target.localDir.scale(s)),
                            target.localStart.add(target.localDir.scale(e)),
                            carveRadius,
                            profile
                    );
                    carvedVoxels += res.newlyCarvedVoxels();
                }
            }
        }

        Vec3 endPos = origin.add(dir.scale(stopDist[0]));
        return new AblationResult(endPos, hitSolid[0], carvedVoxels > 0, carvedVoxels);
    }

    /** 服务端主线程计算单张微体素切片的加权烧蚀能耗，遇不可破坏或禁止雕刻方块返回正无穷。 */
    private static double evaluateSliceCost(ServerLevel level, VoxelRaySlice slice) {
        int entryCount = slice.entryCount();
        double weightedSpeed = 0.0;
        int totalSolid = 0;
        for (int k = 0; k < entryCount; k++) {
            BlockPos pos = slice.blockPos(k);
            BlockState state = slice.blockState(k);
            float destroySpeed = state.getDestroySpeed(level, pos);
            if (destroySpeed < 0f || !TerrainVoxelDamage.isBlockCarvable(level, pos, state)) {
                return Double.POSITIVE_INFINITY;
            }
            int count = slice.solidVoxelCount(k);
            weightedSpeed += (double) destroySpeed * count;
            totalSolid += count;
        }
        float avgDestroySpeed = totalSolid > 0 ? (float) (weightedSpeed / totalSolid) : 0f;
        return sliceEnergyCost(avgDestroySpeed, slice.thickness(), slice.solidFillRatio());
    }

    private static final class PlatformBeamTarget {
        final double worldOffset;
        final Vec3 localStart;
        final Vec3 localDir;
        final double localLen;
        final List<Segment> segments = new ArrayList<>(4);

        PlatformBeamTarget(double worldOffset, Vec3 localStart, Vec3 localDir, double localLen) {
            this.worldOffset = worldOffset;
            this.localStart = localStart;
            this.localDir = localDir;
            this.localLen = localLen;
        }
    }

    private record BeamSlice(double startDist, double endDist, double cost, @Nullable PlatformBeamTarget platform) {
    }
}
