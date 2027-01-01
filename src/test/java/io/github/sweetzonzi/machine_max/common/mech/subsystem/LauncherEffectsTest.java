package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 测试主线程校验炮口视觉冲刷与等效出膛动能的关系。 */
class LauncherEffectsTest {
    /** 测试主线程核对低能量静默、常用区间的单调性和高能量封顶。 */
    @Test
    void muzzleWashFollowsEnergyWithAFloorAndACeiling() {
        assertEquals(0, LauncherEffects.washStrength(0));
        assertEquals(0, LauncherEffects.washStrength(1_000));
        double light = LauncherEffects.washStrength(50_000);
        double heavy = LauncherEffects.washStrength(3_000_000);
        assertTrue(light > 0 && light < heavy && heavy < 1);
        assertEquals(1, LauncherEffects.washStrength(100_000_000));
    }

    /** 测试主线程验证相同炮管与弹丸在不同交战距离压缩倍率下呈现一致。 */
    @Test
    void nominalEnergySurvivesFlightDistanceCompression() {
        double expected = LauncherEffects.washStrength(0.5 * 2 * 750 * 750);
        for (float factor : new float[]{1, 3, 8}) {
            var scale = new SimulationScale(factor);
            double speed = scale.muzzleSpeed(1_000, 0.7f, 50);
            double energy = scale.kineticEnergy(2, speed * speed);
            assertEquals(expected, LauncherEffects.washStrength(energy), 1e-6);
        }
    }
}
