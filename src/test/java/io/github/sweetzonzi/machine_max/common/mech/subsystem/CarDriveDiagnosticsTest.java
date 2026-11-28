package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CarDriveDiagnosticsTest {
    /**
     * 单元测试线程：确认倒车不引入 180° 的侧偏假象，且低速样本留空为 {@code NaN}。
     */
    @Test
    void sideSlipUsesTravelVelocityAndDoesNotTurnReverseInto180Degrees() {
        assertEquals(0f, CarDriveDiagnostics.centerSlipDegrees(-20, 0));
        assertEquals(45f, CarDriveDiagnostics.centerSlipDegrees(2, 2), 1e-4f);
        assertEquals(-45f, CarDriveDiagnostics.centerSlipDegrees(-2, -2), 1e-4f);
        assertTrue(Float.isNaN(CarDriveDiagnostics.centerSlipDegrees(0.05f, 0.02f)));
    }

    /**
     * 单元测试线程：验证反向滚动保留速度符号、低速分母有下限、无轮径时不报告纵滑。
     */
    @Test
    void rollingSlipProxyKeepsOppositeDirectionsAndHasALowSpeedFloor() {
        assertEquals(0f, CarDriveDiagnostics.rollingSlipProxy(-6, -6, 0.4f));
        assertEquals(2f, CarDriveDiagnostics.rollingSlipProxy(-6, 6, 0.4f));
        assertEquals(0.2f, CarDriveDiagnostics.rollingSlipProxy(0f, 0.1f, 0.4f), 1e-6f);
        assertTrue(Float.isNaN(CarDriveDiagnostics.rollingSlipProxy(5, 0, 0)));
    }
}
