package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 测试线程用合成速比验证单机双流的方向、联动和接合边界。 */
class CrossDriveControlTest {
    /** 测试线程验证正反转向对称，弱输入不向相反的方向传力。 */
    @Test void respectsDirectionAndMissingRatios() {
        double[] ratios = {-4, -8, 0, 8, 4};
        assertEquals(3, CrossDriveControl.steeringGear(ratios, 2, .125));
        assertEquals(1, CrossDriveControl.steeringGear(ratios, 3, -.125));
        assertEquals(0, CrossDriveControl.steeringGear(ratios, 1, -.25));
        assertEquals(-1, CrossDriveControl.steeringGear(new double[]{0, 2}, 1, -.5));
        assertEquals(-1, CrossDriveControl.steeringGear(ratios, 0, 0));
    }

    /** 测试线程检查在相邻挡中间保留现挡，主箱减速比减半时同曲率转向同步升挡。 */
    @Test void coordinatesCurvatureAndKeepsHysteresis() {
        double[] ratios = {16, 8};
        assertEquals(0, CrossDriveControl.steeringGear(ratios, 0, .095));
        assertEquals(1, CrossDriveControl.steeringGear(ratios, 1, .090));
        assertEquals(0, CrossDriveControl.steeringGear(new double[]{10, 8}, 0, .118));
        assertEquals(1, CrossDriveControl.steeringGear(new double[]{10, 8}, 0, .123));
        double q = .25;
        assertEquals(0, CrossDriveControl.steeringGear(ratios, 1, q / 4));
        assertEquals(1, CrossDriveControl.steeringGear(ratios, 0, q / 2));
    }

    /** 测试线程核对分动速比、子步与转向支路的反拖符号。 */
    @Test void steeringLoadUsesInputImpulse() {
        assertEquals(400, CrossDriveControl.steeringDemand(8, .01, 2), 1e-9);
        assertEquals(400, CrossDriveControl.steeringDemand(4, .005, 2), 1e-9);
        assertEquals(0, CrossDriveControl.steeringDemand(-8, .01, 2));
        assertEquals(0, CrossDriveControl.steeringDemand(8, 0, 2));
    }

    /** 测试线程验证弯中降挡随油门需求上升，倒车对称，滑行按低阈值判断。 */
    @Test void variesDownshiftWithPedalLoad() {
        assertEquals(.42, CrossDriveControl.downshiftThreshold(0, .8), 1e-9);
        assertEquals(.49, CrossDriveControl.downshiftThreshold(1, .25), 1e-9);
        assertEquals(.49, CrossDriveControl.downshiftThreshold(-1, -.25), 1e-9);
        assertEquals(.56, CrossDriveControl.downshiftThreshold(1, .5), 1e-9);
        assertEquals(.56, CrossDriveControl.downshiftThreshold(1, 1), 1e-9);
    }

    /** 测试线程从静止选择最大同向减速比，倒车升挡须满足轮速，接合前防止超转。 */
    @Test void shiftsFromMeasuredSpeed() {
        double[] ratios = {-6, -10, 0, 10, 6, 4};
        assertEquals(1, CrossDriveControl.mainGear(ratios, 4, -1, 0, .25, true, true));
        assertEquals(3, CrossDriveControl.mainGear(ratios, 1, 1, 0, .25, true, false));
        assertEquals(0, CrossDriveControl.mainGear(ratios, 1, -1, -.09, .9, false, true));
        assertEquals(3, CrossDriveControl.mainGear(ratios, 3, 1, .04, .99, false, true));
        assertEquals(3, CrossDriveControl.mainGear(ratios, 3, 1, .09, .9, false, false));
        assertEquals(4, CrossDriveControl.mainGear(ratios, 3, 1, .098, .98, false, false));
        assertEquals(4, CrossDriveControl.mainGear(ratios, 5, 1, .10, .4, false, true));
    }
}
