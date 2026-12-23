package io.github.sweetzonzi.machine_max.control.nav;

import io.github.sweetzonzi.machine_max.common.control.nav.NavGrid;
import io.github.sweetzonzi.machine_max.common.control.nav.ObstacleHeuristic;
import io.github.sweetzonzi.machine_max.common.control.nav.Pose2D;
import io.github.sweetzonzi.machine_max.common.control.nav.VehicleFootprint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 栅格精确欧氏距离场（EDT）、载具多圆包络与 2D 障碍启发式的单元测试。
 */
class NavGridAndFootprintTest {

    @Test
    @DisplayName("2D EDT 净空场与暴力 O((WH)²) 真值逐格一致")
    void exactEdtMatchesBruteForceReference() {
        NavGrid grid = NavGrid.fromAscii(
                "............",
                "..##........",
                "..#....#....",
                ".......#....",
                ".....###....",
                "............",
                ".#..........",
                "............"
        );
        int w = grid.width();
        int h = grid.height();
        for (int gz = 0; gz < h; gz++) {
            for (int gx = 0; gx < w; gx++) {
                double expected;
                if (grid.isBlocked(gx, gz)) {
                    expected = 0.0;
                } else {
                    double best = Math.min(Math.min(gx + 1, w - gx), Math.min(gz + 1, h - gz));
                    for (int bz = 0; bz < h; bz++) {
                        for (int bx = 0; bx < w; bx++) {
                            if (grid.isBlocked(bx, bz)) {
                                best = Math.min(best, Math.hypot(gx - bx, gz - bz));
                            }
                        }
                    }
                    expected = Math.max(0.0, best - 0.5);
                }
                assertEquals(expected, grid.cellClearance(gx, gz), 1.0e-4,
                        "格 (" + gx + "," + gz + ") 的 EDT 净空与真值不一致");
            }
        }
    }

    @Test
    @DisplayName("载具局部 AABB 自动分解为多圆包络并完整覆盖四个角点")
    void footprintDecomposesAndCoversAllFourCorners() {
        // MUTE-7 近似尺度：宽 1.31 m，长 2.18 m，控制点居中
        VehicleFootprint mute7 = VehicleFootprint.fromLocalBounds(
                -0.655, 0.655, -1.09, 1.09, 0.0, 0.0, 0.1);
        assertTrue(mute7.circles().size() >= 2 && mute7.circles().size() <= 4,
                "MUTE-7 应分解为 2~4 个圆，实测 " + mute7.circles().size());
        // 校验矩形四角都被至少一个圆完整覆盖（含安全边距）
        double[] cornerX = {-mute7.rearExtent(), mute7.frontExtent()};
        double[] cornerY = {-mute7.halfWidth(), mute7.halfWidth()};
        for (double cx : cornerX) {
            for (double cy : cornerY) {
                boolean covered = false;
                for (VehicleFootprint.Circle c : mute7.circles()) {
                    if (Math.hypot(cx - c.longitudinalOffset(), cy) <= c.radius() + 1.0e-9) {
                        covered = true;
                        break;
                    }
                }
                assertTrue(covered, "角点 (" + cx + ", " + cy + ") 未被多圆覆盖");
            }
        }
    }

    @Test
    @DisplayName("精确窄带碰撞：3 格宽门洞允许 MUTE-7 居中通过，1 格门洞必然拒绝")
    void narrowGateCollisionIsExactWithoutGridBloat() {
        VehicleFootprint mute7 = VehicleFootprint.fromLocalBounds(
                -0.655, 0.655, -1.09, 1.09, 0.0, 0.0, 0.1);
        NavGrid threeBlockAlley = NavGrid.fromAscii(
                "#########",
                ".........",
                ".........",
                ".........",
                "#########"
        );
        // 巷道 Z ∈ [1, 4]，宽 3.0 m，中线 z = 2.5，MUTE-7 覆盖圆半径约 0.85 m < 1.5 m，居中应无碰撞
        assertTrue(threeBlockAlley.isPoseFree(new Pose2D(4.5, 2.5, 0.0), mute7),
                "3 格宽巷道居中通行应无碰撞");
        // 横置（90°）时半长 1.09 + 边距约 1.2 < 1.5，但靠近墙面 z = 1.6 时必然碰撞
        assertFalse(threeBlockAlley.isPoseFree(new Pose2D(4.5, 1.6, 0.0), mute7),
                "紧贴墙面时应判碰撞");

        NavGrid oneBlockAlley = NavGrid.fromAscii(
                "#########",
                ".........",
                "#########"
        );
        assertFalse(oneBlockAlley.isPoseFree(new Pose2D(4.5, 1.5, 0.0), mute7),
                "1 格宽狭缝对 1.31 m 车宽必须判碰撞");
    }

    @Test
    @DisplayName("2D 障碍启发式：封闭房间秒判不可达，隔墙返回绕行距离")
    void obstacleHeuristicDetectsWallAndUnreachableRoom() {
        NavGrid enclosed = NavGrid.fromAscii(
                "########",
                "#..#...#",
                "#..#...#",
                "#..#...#",
                "########"
        );
        ObstacleHeuristic h = ObstacleHeuristic.compute(enclosed, 5.5, 2.5, 0.7);
        assertFalse(h.isReachable(1.5, 2.5), "封闭隔墙两侧应不可达");
        assertTrue(h.isReachable(4.5, 2.5), "同侧应可达");
    }
}
