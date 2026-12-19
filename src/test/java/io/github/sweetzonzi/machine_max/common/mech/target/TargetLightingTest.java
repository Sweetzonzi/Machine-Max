package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.mech.target.TargetLighting.Lamp;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetLighting.Result;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetLighting.Sample;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 目标视觉照明纯函数契约：世界光、虚拟车灯、自发光、夜视与边界。
 */
class TargetLightingTest {
    private static final double EPS = 1.0e-9;

    private static Lamp point(Vec3 position, double range, double intensity, double nearRadius) {
        return new Lamp(false, position, new Vec3(0, 0, -1), range, intensity,
                255, 255, 255, 24.0, nearRadius);
    }

    private static Lamp beam(Vec3 position, Vec3 axis, double range, double intensity, double beamAngle) {
        return new Lamp(true, position, axis, range, intensity, 255, 255, 255, beamAngle, 0.5);
    }

    private static Result world(double level, double nightVision) {
        return TargetLighting.evaluate(List.of(new Sample(Vec3.ZERO, (int) level)),
                List.of(), List.of(), Vec3.ZERO, false, nightVision);
    }

    private static void assertNear(double expected, double actual) {
        assertEquals(expected, actual, Math.max(EPS, Math.abs(expected) * 1.0e-9));
    }

    @Test
    void worldLightRisesMonotonicallyFromDarkFloorToFullDay() {
        Result black = world(0, 0);
        Result dim = world(5, 0);
        Result bright = world(15, 0);
        assertNear(TargetAcquisition.DARK_FLOOR, black.lightFactor());
        assertNear(1.0, bright.lightFactor());
        assertTrue(black.lightFactor() < dim.lightFactor() && dim.lightFactor() < bright.lightFactor());
        assertNear(0.0, black.worldLightAverage());
        assertNear(1.0 / 3.0, dim.worldLightAverage());
        assertNear(1.0, bright.worldLightAverage());
        assertNear(1.0, bright.lampsAverage());
        assertNear(0.0, black.selfEmission());
    }

    @Test
    void noLampsLeavesOnlyWorldLightAndDarknessCurveIsLinear() {
        Result dim = world(10, 0);
        double worldLevel = 10.0 / 15.0;
        assertNear(worldLevel, dim.lampsAverage());
        assertNear(TargetAcquisition.DARK_FLOOR
                + (1.0 - TargetAcquisition.DARK_FLOOR) * worldLevel, dim.lightFactor());
    }

    @Test
    void nightVisionCompletelyCancelsDarknessAndNeverOvercompensates() {
        Result noVision = world(0, 0);
        Result halfVision = world(0, 0.5);
        Result fullVision = world(0, 1);
        assertNear(TargetAcquisition.DARK_FLOOR, noVision.lightFactor());
        assertNear((TargetAcquisition.DARK_FLOOR + 1.0) * 0.5, halfVision.lightFactor());
        assertNear(1.0, fullVision.lightFactor());
        assertEquals(1.0, world(15, 1).lightFactor());
        assertEquals(1.0, world(0, 4).lightFactor());
        assertNear(noVision.lightFactor(), world(0, Double.NaN).lightFactor());
    }

    @Test
    void pointLampFallsOffWithDistanceAndIsFiniteAtTheSource() {
        Vec3 origin = Vec3.ZERO;
        Lamp lamp = point(origin, 20.0, 60.0, 0.5);
        double farValue = TargetLighting.irradiance(lamp, new Vec3(10, 0, 0));
        double nearValue = TargetLighting.irradiance(lamp, new Vec3(4, 0, 0));
        double closestValue = TargetLighting.irradiance(lamp, new Vec3(1, 0, 0));
        double atSource = TargetLighting.irradiance(lamp, origin);
        double beyond = TargetLighting.irradiance(lamp, new Vec3(21, 0, 0));
        assertTrue(Double.isFinite(atSource));
        assertTrue(beyond == 0.0);
        assertTrue(farValue < nearValue && nearValue < closestValue && closestValue < atSource);
        assertNear(60.0 / (0.5 * 0.5), atSource);
        assertNear(60.0 / 1.0, closestValue);

        Result far = TargetLighting.evaluate(List.of(new Sample(new Vec3(10, 0, 0), 0)),
                List.of(lamp), List.of(), Vec3.ZERO, false, 0);
        Result close = TargetLighting.evaluate(List.of(new Sample(new Vec3(2, 0, 0), 0)),
                List.of(lamp), List.of(), Vec3.ZERO, false, 0);
        assertTrue(close.lightFactor() > far.lightFactor(), "更近的灯贡献不能降低照明因子");
    }

    @Test
    void nearRadiusFloorsTheDenominatorAndZeroRadiusRemainsFinite() {
        Lamp lamp = point(Vec3.ZERO, 10.0, 60.0, 0.5);
        assertNear(60.0 / (0.5 * 0.5), TargetLighting.irradiance(lamp, new Vec3(0.25, 0, 0)));
        assertNear(60.0 / (0.5 * 0.5), TargetLighting.irradiance(lamp, new Vec3(0.1, 0, 0)));
        Lamp noNear = point(Vec3.ZERO, 10.0, 4096.0, 0.0);
        double direct = TargetLighting.irradiance(noNear, Vec3.ZERO);
        assertTrue(Double.isFinite(direct));
        Result result = TargetLighting.evaluate(List.of(new Sample(Vec3.ZERO, 0)),
                List.of(noNear), List.of(), Vec3.ZERO, false, 0);
        assertTrue(Double.isFinite(result.lightFactor()));
        assertTrue(result.lightFactor() >= 0.0 && result.lightFactor() <= 1.0);
        assertNear(1.0, result.lampsAverage());
    }

    @Test
    void beamOnlyIlluminatesItsForwardConeAndTransitionsFromOuterToInner() {
        Lamp lamp = beam(Vec3.ZERO, new Vec3(1, 0, 0), 10.0, 100.0, 40.0);
        double onAxis = TargetLighting.irradiance(lamp, new Vec3(3, 0, 0));
        double behind = TargetLighting.irradiance(lamp, new Vec3(-3, 0, 0));
        double tooFar = TargetLighting.irradiance(lamp, new Vec3(11, 0, 0));
        // 40° 完整外锥的半角 20°；45° 在锥外，15° 在内锥内。
        double outside = TargetLighting.irradiance(lamp, new Vec3(3, 3 * Math.tan(Math.toRadians(45)), 0));
        double inside = TargetLighting.irradiance(lamp, new Vec3(3, 3 * Math.tan(Math.toRadians(15)), 0));
        assertTrue(onAxis > 0.0);
        assertTrue(inside > 0.0);
        assertTrue(outside == 0.0);
        assertTrue(behind == 0.0);
        assertTrue(tooFar == 0.0);
        // 内锥为外角的 0.8 倍；内锥里面朝轴心辐照度应更高。
        assertTrue(onAxis > inside);
        assertTrue(inside > outside);
    }

    @Test
    void combinedLampAndWorldContributionsAreBoundedAndMonotonic() {
        Lamp lamp = point(Vec3.ZERO, 20.0, 20.0, 0.5);
        for (int level = 0; level <= 15; level++) {
            Result without = TargetLighting.evaluate(List.of(new Sample(Vec3.ZERO, level)),
                    List.of(), List.of(), Vec3.ZERO, false, 0);
            Result with = TargetLighting.evaluate(List.of(new Sample(Vec3.ZERO, level)),
                    List.of(lamp), List.of(), Vec3.ZERO, false, 0);
            assertTrue(with.lampsAverage() >= without.lampsAverage());
            assertTrue(with.lightFactor() >= without.lightFactor());
            assertTrue(with.lightFactor() >= 0.0 && with.lightFactor() <= 1.0);
        }
    }

    @Test
    void sevenSamplesAggregateWorldLightAndLampIrradianceArithmetically() {
        List<Sample> samples = List.of(
                new Sample(Vec3.ZERO, 15), new Sample(Vec3.ZERO, 0), new Sample(Vec3.ZERO, 0),
                new Sample(Vec3.ZERO, 0), new Sample(Vec3.ZERO, 0), new Sample(Vec3.ZERO, 0),
                new Sample(Vec3.ZERO, 0));
        Result result = TargetLighting.evaluate(samples, List.of(), List.of(), Vec3.ZERO, false, 0);
        assertNear(15.0 / (15.0 * 7.0), result.worldLightAverage());
        assertNear(TargetAcquisition.DARK_FLOOR
                + (1.0 - TargetAcquisition.DARK_FLOOR) * result.worldLightAverage(), result.lightFactor());
    }

    @Test
    void linearLuminanceWeightsGreenAboveRedAboveBlue() {
        double white = TargetLighting.luminance(255, 255, 255);
        double green = TargetLighting.luminance(0, 255, 0);
        double red = TargetLighting.luminance(255, 0, 0);
        double blue = TargetLighting.luminance(0, 0, 255);
        assertNear(1.0, white);
        assertNear(0.7152, green);
        assertNear(0.2126, red);
        assertNear(0.0722, blue);
        assertTrue(green > red && red > blue);
        assertTrue(TargetLighting.luminance(255, 0, 0) > TargetLighting.luminance(128, 0, 0));
        assertNear(0.0, TargetLighting.luminance(0, 0, 0));
    }

    @Test
    void skyDarkenFollowsCurrentTimeAndWeatherInsteadOfAFixedDaylightLevel() {
        assertEquals(0, TargetLighting.skyDarken(0.0f, 0.0f, 0.0f));
        assertEquals(11, TargetLighting.skyDarken(0.5f, 0.0f, 0.0f));
        assertEquals(3, TargetLighting.skyDarken(0.0f, 1.0f, 0.0f));
        assertEquals(5, TargetLighting.skyDarken(0.0f, 1.0f, 1.0f));
        assertEquals(11, TargetLighting.skyDarken(0.5f, 1.0f, 1.0f));
    }

    @Test
    void pointAndBeamSelfEmissionRespectFacingAndSaturation() {
        Lamp headlight = beam(Vec3.ZERO, new Vec3(1, 0, 0), 20.0, 80.0, 40.0);
        double front = TargetLighting.emitterStrength(headlight, new Vec3(5, 0, 0));
        double side = TargetLighting.emitterStrength(headlight, new Vec3(0, 5, 0));
        double back = TargetLighting.emitterStrength(headlight, new Vec3(-5, 0, 0));
        assertNear(80.0, front);
        assertTrue(side == 0.0);
        assertTrue(back == 0.0);
        assertEquals(1.0, TargetLighting.emitterFacing(point(Vec3.ZERO, 20, 80, 0.5), Vec3.ZERO));
        // observer position null still uses forward for point and zero for beam.
        assertTrue(TargetLighting.emitterStrength(headlight, null) == 0.0);

        Result noEmission = TargetLighting.evaluate(List.of(new Sample(Vec3.ZERO, 0)),
                List.of(), List.of(), new Vec3(5, 0, 0), false, 0);
        Result lampEmission = TargetLighting.evaluate(List.of(new Sample(Vec3.ZERO, 0)),
                List.of(), List.of(headlight), new Vec3(5, 0, 0), false, 0);
        Result burning = TargetLighting.evaluate(List.of(new Sample(Vec3.ZERO, 0)),
                List.of(), List.of(), new Vec3(5, 0, 0), true, 0);
        assertTrue(lampEmission.selfEmission() > noEmission.selfEmission());
        assertTrue(lampEmission.lightFactor() > noEmission.lightFactor());
        assertTrue(burning.selfEmission() > noEmission.selfEmission());
        assertTrue(burning.lightFactor() > noEmission.lightFactor());
        assertTrue(lampEmission.selfEmission() < 1.0 && burning.selfEmission() < 1.0);
        assertNear(1.0 - Math.exp(-TargetAcquisition.BURN_SELF_STRENGTH / TargetAcquisition.SELF_EMITTER_REF),
                burning.selfEmission());
        // Same self-light on the world lamp list does not double count; it is only quadratic when explicitly sampled.
        Result targetLightsOnly = TargetLighting.evaluate(List.of(new Sample(Vec3.ZERO, 0)),
                List.of(), List.of(point(Vec3.ZERO, 20, 80, 0.5)), new Vec3(5, 0, 0), false, 0);
        assertTrue(targetLightsOnly.selfEmission() > 0.0);
        assertNear(noEmission.lampsAverage(), targetLightsOnly.lampsAverage());
    }
}
