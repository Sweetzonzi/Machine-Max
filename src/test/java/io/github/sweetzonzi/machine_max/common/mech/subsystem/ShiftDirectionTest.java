package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.machine_max.common.mech.subsystem.ShiftDirection.FORWARD;
import static io.github.sweetzonzi.machine_max.common.mech.subsystem.ShiftDirection.HOLD;
import static io.github.sweetzonzi.machine_max.common.mech.subsystem.ShiftDirection.REVERSE;
import static io.github.sweetzonzi.machine_max.common.mech.subsystem.ShiftDirection.infer;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 自动换挡方向推断的契约（计划文档 §2.2 的两张表，验收项 T12 的一半）。
 *
 * <p>这张表有两个容易写错的点，用例按它们组织：一是行驶中方向只看车速，不看油门踩多深、也不看驾驶者身份；
 * 二是停下时身份决定语义——无人驾驶读油门符号，有人驾驶读挡位比率的符号，因此“手动挂倒挡 + 正油门”
 * 在有人驾驶时必须给出 {@link ShiftDirection#REVERSE}，否则自动换挡会把车拉回前进挡。</p>
 */
class ShiftDirectionTest {

    @Test
    @DisplayName("行驶中方向只由车速符号决定，与油门和身份无关")
    void movingDirectionComesFromSpeedOnly() {
        for (boolean autonomous : new boolean[]{true, false}) {
            for (boolean reverse : new boolean[]{true, false}) {
                assertEquals(FORWARD, infer(3.0, -1f, autonomous, reverse),
                        "前进中给负油门，方向仍是前进：倒车请求在这一拍没有动力");
                assertEquals(REVERSE, infer(-3.0, 1f, autonomous, reverse),
                        "倒车中给正油门，方向仍是倒车");
                assertEquals(FORWARD, infer(0.5, 0f, autonomous, reverse),
                        "阈值本身算在动，且方向取正");
                assertEquals(REVERSE, infer(-0.5, 0f, autonomous, reverse),
                        "阈值本身算在动，且方向取负");
            }
        }
    }

    @Test
    @DisplayName("无人驾驶停下时读油门符号，死区内不换挡")
    void autonomousStandstillReadsThrottleSign() {
        assertEquals(FORWARD, infer(0.0, 1f, true, false));
        assertEquals(REVERSE, infer(0.0, -1f, true, false));
        assertEquals(HOLD, infer(0.0, 0f, true, false));
        assertEquals(HOLD, infer(0.0, 0.04f, true, false));
        assertEquals(HOLD, infer(0.0, -0.04f, true, false));
        assertEquals(FORWARD, infer(0.49, 0.06f, true, false), "低于车速阈值时仍读油门符号");
        assertEquals(REVERSE, infer(-0.49, -0.06f, true, false), "低速倒退但未到阈值时同样读油门符号");
        assertEquals(REVERSE, infer(0.0, -1f, true, true), "无人驾驶不看挡位：停在倒挡上给负油门仍是倒车请求");
        assertEquals(FORWARD, infer(0.0, 1f, true, true), "无人驾驶不看挡位：停在倒挡上给正油门即换回前进");
    }

    @Test
    @DisplayName("有人驾驶停下时读挡位比率的符号，油门只是踏板幅度")
    void humanStandstillReadsGearRatioSign() {
        assertEquals(REVERSE, infer(0.0, 1f, false, true),
                "手动挂到倒挡再踩正油门必须继续倒，不能被拉回前进挡");
        assertEquals(FORWARD, infer(0.0, 1f, false, false));
        assertEquals(FORWARD, infer(0.0, -0.5f, false, false), "前进挡上给负油门是踏板幅度，不是倒车方向请求");
        assertEquals(REVERSE, infer(0.0, -0.5f, false, true));
        assertEquals(FORWARD, infer(0.3, 0f, false, false), "未起步时松开油门仍停在所选方向的前进挡");
        assertEquals(REVERSE, infer(-0.3, 0f, false, true), "低速倒车未到阈值时同样停在倒挡");
    }
}
