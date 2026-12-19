package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition.AcquisitionRanges;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 目标特征几何、逐观察者参考面积、视觉系数与获取距离模型的纯函数契约。
 *
 * <p>只固定投影关系、单调性、上下界与能力缺省；可试玩调整的标定值从公开常量读取，
 * 不在期望里复制一份新的魔数。</p>
 */
class TargetAcquisitionTest {
    private static final double EPS = 1.0e-9;
    private static final double DEFAULT_REFERENCE_EXTENT =
            Math.sqrt(TargetAcquisition.DEFAULT_REFERENCE_SILHOUETTE_AREA);
    private static final double TWENTY_BLOCK_REFERENCE_EXTENT = Math.sqrt(20.0);

    private static void assertNear(double expected, double actual) {
        assertEquals(expected, actual, Math.max(EPS, Math.abs(expected) * 1.0e-9));
    }

    @Test
    void defaultReferenceAreaIsPerViewerCalibration() {
        assertEquals(2.0, TargetAcquisition.DEFAULT_REFERENCE_SILHOUETTE_AREA);
        assertEquals(TargetAcquisition.DEFAULT_REFERENCE_SILHOUETTE_AREA,
                new ViewpointTargeting(800f, 640f, 480f, 0f).referenceSilhouetteArea(), 0.0);
    }

    @Test
    void boxProjectionMatchesFormulaAlongEveryLocalAxisAndDiagonal() {
        double lx = 6.0;
        double ly = 3.0;
        double lz = 2.0;
        assertNear(Math.sqrt(ly * lz), TargetAcquisition.boxVisualExtent(lx, ly, lz, 1, 0, 0));
        assertNear(Math.sqrt(lx * lz), TargetAcquisition.boxVisualExtent(lx, ly, lz, 0, 1, 0));
        assertNear(Math.sqrt(lx * ly), TargetAcquisition.boxVisualExtent(lx, ly, lz, 0, 0, 1));

        double diagonalArea = (ly * lz + lx * lz + lx * ly) / Math.sqrt(3.0);
        assertNear(Math.sqrt(diagonalArea),
                TargetAcquisition.boxVisualExtent(lx, ly, lz, 1, 1, 1));
        // 观察方向长度不参与结果，只由单位方向决定投影。
        assertNear(Math.sqrt(diagonalArea),
                TargetAcquisition.boxVisualExtent(lx, ly, lz, 7.5, 7.5, 7.5));
        assertNear(Math.sqrt(diagonalArea),
                TargetAcquisition.boxVisualExtent(lx, ly, lz, -7.5, -7.5, -7.5));
    }

    @Test
    void orientedBoxUsesTargetLocalAxesAndIsInvariantUnderJointRotation() {
        double lx = 6.0;
        double ly = 3.0;
        double lz = 2.0;
        Quaternionf targetRotation = new Quaternionf().rotateXYZ(0.35f, 1.1f, -0.2f);
        Vector3f localDirection = new Vector3f(0.3f, 0.7f, -1.0f);
        double localExpected = TargetAcquisition.boxVisualExtent(
                lx, ly, lz, localDirection.x, localDirection.y, localDirection.z);

        Vector3f worldDirection = targetRotation.transform(new Vector3f(localDirection), new Vector3f());
        assertNear(localExpected, TargetAcquisition.orientedBoxExtent(
                lx, ly, lz, new Vec3(worldDirection.x, worldDirection.y, worldDirection.z), targetRotation));

        // 目标转轴与观察方向一起再整体旋转，相对角度不变，投影尺寸也不变。
        Quaternionf wholeRotation = new Quaternionf().rotateXYZ(-0.4f, 0.8f, 0.5f);
        Quaternionf rotatedTarget = new Quaternionf(wholeRotation).mul(targetRotation);
        Vector3f rotatedView = wholeRotation.transform(new Vector3f(worldDirection), new Vector3f());
        assertNear(localExpected, TargetAcquisition.orientedBoxExtent(
                lx, ly, lz, new Vec3(rotatedView.x, rotatedView.y, rotatedView.z), rotatedTarget));
    }

    @Test
    void rotatedVehicleOnItsSideExposesItsBroadFaceRatherThanWorldAlignedEnvelope() {
        Quaternionf rolled = new Quaternionf().rotateX((float) Math.PI / 2);
        double extent = TargetAcquisition.orientedBoxExtent(6, 3, 2, new Vec3(0, 0, 1), rolled);
        assertNear(Math.sqrt(6 * 2), extent);
    }

    @Test
    void degenerateOrInvalidGeometryReturnsZeroInsteadOfAnyGlobalBaseline() {
        assertEquals(0.0, TargetAcquisition.boxVisualExtent(6, 3, 2, Double.NaN, 0, 0));
        assertEquals(0.0, TargetAcquisition.boxVisualExtent(6, 3, 2, 0, 0, 0));
        assertEquals(0.0, TargetAcquisition.boxVisualExtent(6, 3, 2,
                Double.POSITIVE_INFINITY, 0, 0));
        assertEquals(0.0, TargetAcquisition.boxVisualExtent(0, 3, 2, 1, 0, 0));
        assertEquals(0.0, TargetAcquisition.boxVisualExtent(6, -3, 2, 1, 0, 0));
        assertEquals(0.0, TargetAcquisition.boxVisualExtent(6, 3, Double.NaN, 1, 0, 0));
        assertEquals(0.0, TargetAcquisition.axisAlignedBoxExtent(6, 3, 2, Vec3.ZERO));
        assertEquals(0.0, TargetAcquisition.axisAlignedBoxExtent(0, 0, 0, new Vec3(1, 0, 0)));
        assertEquals(0.0, TargetAcquisition.axisAlignedBoxExtent(6, 3, 2, null));
        assertEquals(0.0, TargetAcquisition.orientedBoxExtent(
                6, 3, 2, new Vec3(1, 0, 0), null));
        assertEquals(0.0, TargetAcquisition.orientedBoxExtent(
                6, 3, 2, new Vec3(1, 0, 0), new Quaternionf(0, 0, 0, 0)));
    }

    @Test
    void axisAlignedEntityBoxUsesWorldAxesAndDirectionMagnitudeDoesNotMatter() {
        double expected = Math.sqrt((3.0 * 2.0 + 6.0 * 2.0 + 6.0 * 3.0) / Math.sqrt(3.0));
        assertNear(expected, TargetAcquisition.axisAlignedBoxExtent(6, 3, 2, new Vec3(1, 1, 1)));
        assertNear(expected, TargetAcquisition.axisAlignedBoxExtent(6, 3, 2, new Vec3(30, 30, 30)));
    }

    @Test
    void targetsWithoutDedicatedGeometryReportZeroExtent() {
        Target fallback = new Target() {
            @Override
            public TargetType<? extends Target, ? extends TargetIdentity> type() {
                return TargetTypes.ENTITY;
            }

            @Override
            public Component label() {
                return Component.empty();
            }

            @Override
            public Vec3 point(Number partialTick) {
                return Vec3.ZERO;
            }

            @Override
            public boolean isLockable() {
                return true;
            }
        };
        assertEquals(0.0, fallback.visualExtent(new Vec3(1, 0, 0)));
    }

    @Test
    void visualSigmaIsRelativeToEachObserverReferenceArea() {
        double defaultSigma = TargetAcquisition.visualSigma(DEFAULT_REFERENCE_EXTENT,
                TargetAcquisition.DEFAULT_REFERENCE_SILHOUETTE_AREA);
        assertNear(1.0, defaultSigma);
        assertNear(1.0, TargetAcquisition.visualSigma(DEFAULT_REFERENCE_EXTENT));

        // 同一目标在不同参考面积下有不同的尺寸系数；目标侧只交投影长度，不做基准回退。
        double antiPersonnel = TargetAcquisition.visualSigma(TWENTY_BLOCK_REFERENCE_EXTENT, 1.0);
        double tank = TargetAcquisition.visualSigma(TWENTY_BLOCK_REFERENCE_EXTENT, 20.0);
        double ship = TargetAcquisition.visualSigma(TWENTY_BLOCK_REFERENCE_EXTENT, 600.0);
        assertNear(Math.sqrt(20.0), antiPersonnel);
        assertNear(1.0, tank);
        assertNear(Math.sqrt(20.0 / 600.0), ship);
        assertTrue(antiPersonnel > tank && tank > ship);

        double half = TargetAcquisition.visualSigma((TWENTY_BLOCK_REFERENCE_EXTENT / 2.0) * 2.0, 20.0);
        double twice = TargetAcquisition.visualSigma(TWENTY_BLOCK_REFERENCE_EXTENT * 2.0, 20.0);
        assertNear(1.0, half);
        assertNear(2.0, twice);
    }

    @Test
    void missingGeometryStaysNeutralForEveryReferenceArea() {
        for (double reference : new double[]{1.0, 20.0, 600.0}) {
            assertNear(1.0, TargetAcquisition.visualSigma(0, reference));
            assertNear(1.0, TargetAcquisition.visualSigma(-2, reference));
            assertNear(1.0, TargetAcquisition.visualSigma(Double.NaN, reference));
            assertNear(1.0, TargetAcquisition.visualSigma(Double.POSITIVE_INFINITY, reference));
        }
    }

    @Test
    void visualSigmaClampsExtremeRatiosAndOverflow() {
        assertNear(TargetAcquisition.SIGMA_MIN, TargetAcquisition.visualSigma(1.0e-12, 20.0));
        assertNear(TargetAcquisition.SIGMA_MAX, TargetAcquisition.visualSigma(1.0e12, 20.0));
        assertNear(TargetAcquisition.SIGMA_MAX, TargetAcquisition.visualSigma(Double.MAX_VALUE, 20.0));
        assertNear(TargetAcquisition.SIGMA_MAX, TargetAcquisition.visualSigma(4.0, 1.0e-300));
        assertNear(1.0, TargetAcquisition.visualSigma(DEFAULT_REFERENCE_EXTENT, 0.0));
        assertTrue(TargetAcquisition.visualSigma(TWENTY_BLOCK_REFERENCE_EXTENT * 1.1, 20.0) > 1.0);
    }

    @Test
    void sameProjectionGetsDifferentEffectiveRangesForDifferentObserverReferenceAreas() {
        ViewpointTargeting lightInfantry = new ViewpointTargeting(800f, 640f, 480f, 0f, 1f);
        ViewpointTargeting tank = new ViewpointTargeting(800f, 640f, 480f, 0f, 20f);
        ViewpointTargeting ship = new ViewpointTargeting(800f, 640f, 480f, 0f, 600f);
        double extent = TWENTY_BLOCK_REFERENCE_EXTENT;
        AcquisitionRanges infantryRanges = TargetAcquisition.rangesForExtent(lightInfantry, extent, 8f, 8f, 1.0);
        AcquisitionRanges tankRanges = TargetAcquisition.rangesForExtent(tank, extent, 8f, 8f, 1.0);
        AcquisitionRanges shipRanges = TargetAcquisition.rangesForExtent(ship, extent, 8f, 8f, 1.0);

        assertNear(800.0 * Math.sqrt(20.0), infantryRanges.search());
        assertEquals(800.0, tankRanges.search());
        assertNear(800.0 * Math.sqrt(20.0 / 600.0), shipRanges.search());
        assertNear(480.0 * Math.sqrt(20.0), infantryRanges.lock());
        assertEquals(480.0, tankRanges.lock());
        assertNear(480.0 * Math.sqrt(20.0 / 600.0), shipRanges.lock());
        assertTrue(infantryRanges.search() > tankRanges.search());
        assertTrue(tankRanges.search() > shipRanges.search());
    }

    @Test
    void zoomFactorScalesIdentifyAndLockButNeverSearch() {
        ViewpointTargeting targeting = new ViewpointTargeting(800f, 640f, 480f, 0f);
        AcquisitionRanges base = TargetAcquisition.ranges(targeting, 1.0, 1f, 8f, 1.0);
        AcquisitionRanges mid = TargetAcquisition.ranges(targeting, 1.0, 4f, 8f, 1.0);
        AcquisitionRanges max = TargetAcquisition.ranges(targeting, 1.0, 8f, 8f, 1.0);

        assertNotNull(base.search());
        assertEquals(800.0, base.search());
        assertEquals(800.0, mid.search());
        assertEquals(800.0, max.search());
        assertEquals(640.0 * 1.0 / 8.0, base.identify());
        assertEquals(640.0 * 4.0 / 8.0, mid.identify());
        assertEquals(640.0, max.identify());
        assertEquals(480.0 * 1.0 / 8.0, base.lock());
        assertEquals(480.0 * 4.0 / 8.0, mid.lock());
        assertEquals(480.0, max.lock());
        assertTrue(base.identify() < mid.identify() && mid.identify() < max.identify());
        assertTrue(base.lock() < mid.lock() && mid.lock() < max.lock());
    }

    @Test
    void zoomFactorIsClampedAndInvalidZoomsCannotExtendDistances() {
        assertEquals(1.0, TargetAcquisition.zoomFactor(16f, 8f));
        assertEquals(0.25, TargetAcquisition.zoomFactor(2f, 8f));
        assertEquals(0.0, TargetAcquisition.zoomFactor(0f, 8f));
        assertEquals(0.0, TargetAcquisition.zoomFactor(-2f, 8f));
        assertEquals(0.0, TargetAcquisition.zoomFactor(Float.NaN, 8f));
        assertEquals(0.0, TargetAcquisition.zoomFactor(1f, 0f));
        assertEquals(0.0, TargetAcquisition.zoomFactor(1f, Float.POSITIVE_INFINITY));

        ViewpointTargeting targeting = new ViewpointTargeting(800f, 640f, 480f, 0f);
        AcquisitionRanges over = TargetAcquisition.ranges(targeting, 1.0, 16f, 8f, 1.0);
        assertEquals(640.0, over.identify());
        assertEquals(480.0, over.lock());
        AcquisitionRanges invalid = TargetAcquisition.ranges(targeting, 1.0, Float.NaN, 8f, 1.0);
        assertEquals(800.0, invalid.search());
        assertEquals(0.0, invalid.identify());
        assertEquals(0.0, invalid.lock());
    }

    @Test
    void absentCapabilitiesStayAbsentInsteadOfUsingZeroDistance() {
        assertFalse(AcquisitionRanges.NONE.canSearch());
        AcquisitionRanges pure = TargetAcquisition.ranges(null, 1.0, 4f, 8f, 1.0);
        assertNull(pure.search());
        assertNull(pure.identify());
        assertNull(pure.lock());

        AcquisitionRanges searchOnly = TargetAcquisition.ranges(
                new ViewpointTargeting(500f, null, null, 0f), 1.0, 4f, 8f, 1.0);
        assertEquals(500.0, searchOnly.search());
        assertNull(searchOnly.identify());
        assertNull(searchOnly.lock());
        assertTrue(searchOnly.canSearch());
        assertFalse(searchOnly.canIdentify());
        assertFalse(searchOnly.canLock());

        AcquisitionRanges identifyOnly = TargetAcquisition.ranges(
                new ViewpointTargeting(500f, 400f, null, 0f), 1.0, 4f, 8f, 1.0);
        assertEquals(200.0, identifyOnly.identify());
        assertNull(identifyOnly.lock());
        AcquisitionRanges lockOnly = TargetAcquisition.ranges(
                new ViewpointTargeting(500f, null, 300f, 0f), 1.0, 4f, 8f, 1.0);
        assertNull(lockOnly.identify());
        assertEquals(150.0, lockOnly.lock());
    }

    @Test
    void sizeAndLightFactorsScaleAllPresentDistancesInTheSameDirection() {
        ViewpointTargeting targeting = new ViewpointTargeting(800f, 640f, 480f, 0f);
        AcquisitionRanges full = TargetAcquisition.ranges(targeting, 2.0, 8f, 8f, 1.0);
        assertEquals(1600.0, full.search());
        assertEquals(1280.0, full.identify());
        assertEquals(960.0, full.lock());

        AcquisitionRanges small = TargetAcquisition.ranges(targeting, 0.5, 8f, 8f, 1.0);
        assertEquals(400.0, small.search());
        assertEquals(320.0, small.identify());
        assertEquals(240.0, small.lock());

        AcquisitionRanges dark = TargetAcquisition.ranges(targeting, 1.0, 8f, 8f, 0.25);
        assertEquals(200.0, dark.search());
        assertEquals(160.0, dark.identify());
        assertEquals(120.0, dark.lock());
        assertEquals(0.0, TargetAcquisition.ranges(targeting, 1.0, 8f, 8f, 0.0).search());
        assertEquals(400.0, TargetAcquisition.ranges(targeting, 1.0, 8f, 8f, 0.5).search());
    }

    @Test
    void acquisitionDistancesClampSizeFactorToItsDeclaredRange() {
        ViewpointTargeting targeting = new ViewpointTargeting(100f, 80f, 60f, 0f);
        AcquisitionRanges largest = TargetAcquisition.ranges(
                targeting, TargetAcquisition.SIGMA_MAX, 8f, 8f, 1.0);
        assertEquals(100.0 * TargetAcquisition.SIGMA_MAX, largest.search());
        assertEquals(80.0 * TargetAcquisition.SIGMA_MAX, largest.identify());
        assertEquals(60.0 * TargetAcquisition.SIGMA_MAX, largest.lock());

        AcquisitionRanges overLimit = TargetAcquisition.ranges(
                targeting, TargetAcquisition.SIGMA_MAX * 4.0, 8f, 8f, 1.0);
        assertEquals(largest.search(), overLimit.search());
        assertEquals(largest.lock(), overLimit.lock());

        AcquisitionRanges smallest = TargetAcquisition.ranges(
                targeting, TargetAcquisition.SIGMA_MIN, 8f, 8f, 1.0);
        assertEquals(100.0 * TargetAcquisition.SIGMA_MIN, smallest.search());
        AcquisitionRanges underLimit = TargetAcquisition.ranges(targeting, 0.0, 8f, 8f, 1.0);
        assertEquals(smallest.search(), underLimit.search());
        assertEquals(smallest.lock(), underLimit.lock());
    }

    @Test
    void lightFactorIsClampedToUnitIntervalSoNightVisionCannotOvercompensate() {
        ViewpointTargeting targeting = new ViewpointTargeting(800f, 640f, 480f, 1f);
        AcquisitionRanges bright = TargetAcquisition.ranges(targeting, 1.0, 8f, 8f, 1.0);
        AcquisitionRanges over = TargetAcquisition.ranges(targeting, 1.0, 8f, 8f, 4.0);
        AcquisitionRanges under = TargetAcquisition.ranges(targeting, 1.0, 8f, 8f, -4.0);
        AcquisitionRanges nan = TargetAcquisition.ranges(targeting, 1.0, 8f, 8f, Double.NaN);

        assertEquals(bright.search(), over.search());
        assertEquals(bright.identify(), over.identify());
        assertEquals(bright.lock(), over.lock());
        assertEquals(0.0, under.search());
        assertEquals(0.0, nan.search());
        assertEquals(480.0, over.lock());
    }
}
