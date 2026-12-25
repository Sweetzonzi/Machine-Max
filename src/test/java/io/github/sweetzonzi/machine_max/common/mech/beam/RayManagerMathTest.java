package io.github.sweetzonzi.machine_max.common.mech.beam;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class RayManagerMathTest {

    @Test
    void effectiveDistanceAndRangeInterpolationWork() {
        assertEquals(30f, BeamMath.effectiveDistance(10f, 25f, 0.8f), 1e-5f);
        assertEquals(10f, BeamMath.effectiveDistance(10f, -5f, 0.8f), 1e-5f);

        assertEquals(200f, BeamMath.interpolateRange(0f, 10f, 90f, 200f, 40f), 1e-5f);
        assertEquals(200f, BeamMath.interpolateRange(10f, 10f, 90f, 200f, 40f), 1e-5f);
        assertEquals(120f, BeamMath.interpolateRange(50f, 10f, 90f, 200f, 40f), 1e-5f);
        assertEquals(40f, BeamMath.interpolateRange(90f, 10f, 90f, 200f, 40f), 1e-5f);
        assertEquals(40f, BeamMath.interpolateRange(150f, 10f, 90f, 200f, 40f), 1e-5f);
    }

    @Test
    void calcSubSamplesScalesAndCaps() {
        assertEquals(1, BeamMath.calcSubSamples(0.0, 100.0, 0.3));
        assertEquals(1, BeamMath.calcSubSamples(-2.0, 100.0, 0.3));
        assertTrue(BeamMath.calcSubSamples(2.0, 80.0, 0.3) > 1);
        assertEquals(BeamMath.MAX_SUB_SAMPLES, BeamMath.calcSubSamples(90.0, 120.0, 0.2));
    }

    @Test
    void driftProcessIsMeanRevertingAndBounded() {
        assertEquals(0f, BeamMath.nextDriftMil(5f, 0.05f, 0f, 0.3f, 1.0));
        float decayed = BeamMath.nextDriftMil(4.0f, 0.3f, 4.0f, 0.3f, 0.0);
        assertEquals(2.0f, decayed, 1e-5f, "经过一个半衰期且无噪声时应衰减一半");

        float extreme = BeamMath.nextDriftMil(4.0f, 0.05f, 2.0f, 0.3f, 1000.0);
        assertEquals(8.0f, extreme, 1e-5f, "异常噪声样本应被限幅到 4*maxDev");
    }

    @Test
    void applyDriftAndSlerpPreserveUnitLength() {
        Vec3 forward = new Vec3(0.0, 0.0, -1.0);
        Vec3 up = new Vec3(0.0, 1.0, 0.0);

        Vec3 zero = BeamMath.applyDrift(forward, up, 0f, 0f);
        assertEquals(forward.z, zero.z, 1e-6);

        Vec3 drifted = BeamMath.applyDrift(forward, up, 10f, 5f);
        assertEquals(1.0, drifted.length(), 1e-6);
        assertTrue(BeamMath.angleDegrees(forward, drifted) > 0.4);
        assertTrue(BeamMath.angleDegrees(forward, drifted) < 1.0);

        Vec3 mid = BeamMath.slerpDirection(new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 1.0, 0.0), 0.5);
        assertEquals(1.0, mid.length(), 1e-6);
        assertEquals(Math.sqrt(0.5), mid.x, 1e-6);
        assertEquals(Math.sqrt(0.5), mid.y, 1e-6);
    }

    @Test
    void slotTableGrowsAndSwapRemovesConsistently() {
        BeamSlotTable table = new BeamSlotTable(4);
        Vec3 origin = new Vec3(0.0, 1.0, 0.0);
        Vec3 dir = new Vec3(0.0, 0.0, -1.0);
        Vec3 up = new Vec3(0.0, 1.0, 0.0);
        BeamSlotTable.BeamPose pose = new BeamSlotTable.BeamPose(origin, origin, dir, up);

        int[] ids = new int[10];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = table.add(100 + i, pose, i % 2 == 0 ? BeamPreset.BURST : BeamPreset.CONTINUOUS,
                    0f, 0f, null, null, null);
        }
        assertEquals(10, table.count());
        assertTrue(table.capacity() >= 10);
        assertEquals(50, table.remainingTicks[table.findIndexById(ids[0])]);
        assertEquals(Integer.MAX_VALUE, table.remainingTicks[table.findIndexById(ids[1])]);

        // 删除中间槽位，验证尾部元素迁移后 id 与 ownerKey 映射仍一致
        int midIdx = table.findIndexById(ids[3]);
        table.swapRemove(midIdx);
        assertEquals(9, table.count());
        assertEquals(-1, table.findIndexById(ids[3]));
        assertEquals(-1, table.findIdByOwnerKey(103));
        assertEquals(ids[9], table.findIdByOwnerKey(109));
        assertEquals(midIdx, table.findIndexById(ids[9]));

        // 连续更新位姿重置 staleTicks
        int idx = table.findIndexById(ids[9]);
        table.staleTicks[idx] = 2;
        table.updatedThisTick[idx] = false;
        Vec3 moved = new Vec3(2.0, 3.0, 4.0);
        table.updateSource(idx, new BeamSlotTable.BeamPose(moved, moved, new Vec3(1.0, 0.0, 0.0), up));
        assertEquals(0, table.staleTicks[idx]);
        assertTrue(table.updatedThisTick[idx]);
        assertEquals(2.0, table.srcX[idx], 1e-6);

        table.clear();
        assertEquals(0, table.count());
        assertEquals(-1, table.findIdByOwnerKey(109));
    }

    @Test
    void gnawEfficiencyAndTerrainSliceCostScaleCorrectly() {
        assertEquals(1.0, BeamMath.gnawEfficiency(60f, 33.7f), 1e-6);
        assertEquals(1.0, BeamMath.gnawEfficiency(33.7f, 33.7f), 1e-6);
        assertEquals(0.25, BeamMath.gnawEfficiency(30f, 60f), 1e-6, "穿深为护甲一半时按二次方降至 0.25");
        assertEquals(BeamMath.MIN_GNAW_EFFICIENCY, BeamMath.gnawEfficiency(1f, 500f), 1e-6, "低穿深不低于最低啃蚀效率");
        assertEquals(0.0, BeamMath.gnawEfficiency(0f, 33.7f), 1e-6);
        assertEquals(0.0, BeamMath.gnawEfficiency(100f, Float.MAX_VALUE), 1e-6);

        assertEquals(BeamMath.MIN_TERRAIN_RHA, BeamMath.terrainSliceRhaCost(3.1f, 50f, 1.0, 1.0f), 1e-5,
                "松软地形受最低阻抗保护");
        assertEquals(33.7, BeamMath.terrainSliceRhaCost(33.7f, 50f, 1.0, 1.0f), 1e-4);
        assertEquals(66.0 / ((45.0 / 66.0) * (45.0 / 66.0)),
                BeamMath.terrainSliceRhaCost(66f, 45f, 1.0, 1.0f), 1e-3);
        assertEquals(Double.POSITIVE_INFINITY, BeamMath.terrainSliceRhaCost(-1f, 100f, 1.0, 1.0f));
        assertEquals(Double.POSITIVE_INFINITY, BeamMath.terrainSliceRhaCost(Float.MAX_VALUE, 100f, 1.0, 1.0f));
    }

    @Test
    void stochasticCarveDepthRoundsUnbiasedAndClamps() {
        double v = BeamMath.VOXEL_SIZE;
        assertEquals(0.0, BeamMath.stochasticCarveDepth(0.0, 1.0, 0.0), 1e-9);
        assertEquals(0.0, BeamMath.stochasticCarveDepth(-0.1, 1.0, 0.0), 1e-9);
        assertEquals(0.0, BeamMath.stochasticCarveDepth(Double.NaN, 1.0, 0.0), 1e-9);
        assertEquals(0.0, BeamMath.stochasticCarveDepth(0.5, 0.0, 0.0), 1e-9);

        // 整数倍体素不受随机数影响
        assertEquals(2.0 * v, BeamMath.stochasticCarveDepth(2.0 * v, 1.0, 0.0), 1e-9);
        assertEquals(2.0 * v, BeamMath.stochasticCarveDepth(2.0 * v, 1.0, 0.999), 1e-9);

        // 亚体素按概率触发 0 或 1 层
        assertEquals(v, BeamMath.stochasticCarveDepth(0.25 * v, 1.0, 0.24), 1e-9);
        assertEquals(0.0, BeamMath.stochasticCarveDepth(0.25 * v, 1.0, 0.25), 1e-9);

        // 多体素保底整数层 + 小数层概率进位
        assertEquals(3.0 * v, BeamMath.stochasticCarveDepth(2.4 * v, 1.0, 0.39), 1e-9);
        assertEquals(2.0 * v, BeamMath.stochasticCarveDepth(2.4 * v, 1.0, 0.41), 1e-9);

        // 薄切片结果被 maxDepth 钳位
        assertEquals(0.03, BeamMath.stochasticCarveDepth(0.02, 0.03, 0.0), 1e-9);
    }

    @Test
    void stochasticSlowAblationMatchesExpectedRateAndIsSubSampleInvariant() {
        int ticks = 4000;
        double seconds = ticks / 20.0;

        double stoneRate = simulateStochasticMeters(BeamPreset.CONTINUOUS, 33.7f, ticks, 1, 42L) / seconds;
        double stoneSubSampledRate = simulateStochasticMeters(BeamPreset.CONTINUOUS, 33.7f, ticks, 4, 42L) / seconds;
        double ironRate = simulateStochasticMeters(BeamPreset.CONTINUOUS, 66.0f, ticks, 1, 42L) / seconds;
        double obsidianRate = simulateStochasticMeters(BeamPreset.CONTINUOUS, 525.0f, ticks, 1, 42L) / seconds;

        assertTrue(stoneRate >= 0.45 && stoneRate <= 0.62,
                "持续切割石头期望速率 ~0.534 格/秒，实测=" + stoneRate);
        assertTrue(stoneSubSampledRate >= 0.45 && stoneSubSampledRate <= 0.62,
                "4 倍子采样切割石头期望速率应保持不变 (~0.534)，实测=" + stoneSubSampledRate);
        assertTrue(ironRate >= 0.09 && ironRate <= 0.17,
                "穿深不足时铁块慢啃期望速率 ~0.127 格/秒，实测=" + ironRate);
        assertTrue(obsidianRate < 0.01,
                "黑曜石应几乎无法啃动 (<0.01 格/秒)，实测=" + obsidianRate);
    }

    private static double simulateStochasticMeters(
            BeamPreset preset, float blockRha, int ticks, int subSamples, long seed) {
        Random rng = new Random(seed);
        double totalCarved = 0.0;
        double subBudget = preset.ablationEnergy() / subSamples;
        double thickness = 1.0;
        double sliceCost = BeamMath.terrainSliceRhaCost(
                blockRha, preset.nearPenetrationMm(), thickness, 1.0f);
        for (int t = 0; t < ticks; t++) {
            for (int s = 0; s < subSamples; s++) {
                double drilled = thickness * (subBudget / sliceCost);
                totalCarved += BeamMath.stochasticCarveDepth(drilled, thickness, rng.nextDouble());
            }
        }
        return totalCarved;
    }

    @Test
    void carveEndDistanceCompensatesHalfVoxelMargin() {
        double start = 2.0;
        double oneVoxelEnd = start + BeamMath.VOXEL_SIZE;
        assertEquals(start + 0.5 * BeamMath.VOXEL_SIZE, BeamMath.carveEndDistance(start, oneVoxelEnd), 1e-6);
        assertTrue(BeamMath.carveEndDistance(start, start) >= start + 0.01);
    }

    @Test
    void reflectAndScatterDirectionsStayInReflectionHemisphere() {
        // 正入射镜面反射
        Vec3 headOn = BeamMath.reflectDirection(new Vec3(0.0, 0.0, -1.0), new Vec3(0.0, 0.0, 1.0));
        assertEquals(0.0, headOn.x, 1e-6);
        assertEquals(0.0, headOn.y, 1e-6);
        assertEquals(1.0, headOn.z, 1e-6);

        // 45° 入射镜面反射
        Vec3 diagIn = new Vec3(1.0, -1.0, 0.0).normalize();
        Vec3 diagRef = BeamMath.reflectDirection(diagIn, new Vec3(0.0, 1.0, 0.0));
        assertEquals(Math.sqrt(0.5), diagRef.x, 1e-6);
        assertEquals(Math.sqrt(0.5), diagRef.y, 1e-6);
        assertEquals(0.0, diagRef.z, 1e-6);

        // 背面法线自动翻转，零法线退回入射反方向
        Vec3 flipped = BeamMath.reflectDirection(diagIn, new Vec3(0.0, -1.0, 0.0));
        assertEquals(diagRef.x, flipped.x, 1e-6);
        assertEquals(diagRef.y, flipped.y, 1e-6);
        Vec3 zeroNormal = BeamMath.reflectDirection(new Vec3(0.0, 0.0, -1.0), Vec3.ZERO);
        assertEquals(1.0, zeroNormal.z, 1e-6);

        // 三种入射角下所有散射细束均落在反射半球且确定性可复现
        Vec3[] incomingCases = {
                new Vec3(0.0, 0.0, -1.0),
                new Vec3(1.0, -1.0, 0.0).normalize(),
                new Vec3(Math.sin(Math.toRadians(80.0)), -Math.cos(Math.toRadians(80.0)), 0.0).normalize()
        };
        Vec3[] normalCases = {
                new Vec3(0.0, 0.0, 1.0),
                new Vec3(0.0, 1.0, 0.0),
                new Vec3(0.0, 1.0, 0.0)
        };
        int count = 9;
        for (int c = 0; c < incomingCases.length; c++) {
            Vec3 inc = incomingCases[c];
            Vec3 n = normalCases[c];
            Vec3 first = BeamMath.scatterDirection(inc, n, 0, count, 12345L);
            Vec3 repeat = BeamMath.scatterDirection(inc, n, 0, count, 12345L);
            assertEquals(first.x, repeat.x, 1e-9);
            assertEquals(first.y, repeat.y, 1e-9);
            assertEquals(first.z, repeat.z, 1e-9);

            Vec3 otherSeed = BeamMath.scatterDirection(inc, n, 0, count, 67890L);
            assertTrue(first.distanceTo(otherSeed) > 1e-3, "不同种子应产生不同散射方向");

            for (int i = 0; i < count; i++) {
                Vec3 r = BeamMath.scatterDirection(inc, n, i, count, 12345L);
                assertEquals(1.0, r.length(), 1e-5);
                assertTrue(r.dot(n) >= 0.08 - 1e-6, "散射细束不得穿入命中面，dot=" + r.dot(n));
                if (i > 0) {
                    assertTrue(r.distanceTo(first) > 1e-3, "各槽位散射方向应互有分布");
                }
            }
        }

        // 长度随机范围与非法值防护
        assertEquals(0.0, BeamMath.scatterRayLength(0.0, 1L), 1e-9);
        assertEquals(0.0, BeamMath.scatterRayLength(-2.0, 1L), 1e-9);
        assertEquals(0.0, BeamMath.scatterRayLength(Double.NaN, 1L), 1e-9);
        double base = 3.0;
        for (long s = 0; s < 32; s++) {
            double len = BeamMath.scatterRayLength(base, s);
            assertTrue(len >= base * 0.55 - 1e-9 && len <= base * 1.15 + 1e-9, "len=" + len);
        }
    }
}
