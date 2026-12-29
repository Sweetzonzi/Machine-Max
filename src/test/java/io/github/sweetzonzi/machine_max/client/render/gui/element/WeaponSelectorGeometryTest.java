package io.github.sweetzonzi.machine_max.client.render.gui.element;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 武器快切界面纯几何算法契约：
 * <ul>
 *   <li>平铺载具自动选择俯视图，直立机娘自动选择完全正视图（不硬编码载具类别）；</li>
 *   <li>45° 绕行折线在各类起止高度下绝不穿越屏幕中央观测避让区，并按较短路径选择上/下绕行走廊。</li>
 * </ul>
 */
class WeaponSelectorGeometryTest {

    private static List<Vector3f> boxCorners(float hx, float hy, float hz) {
        List<Vector3f> corners = new ArrayList<>(8);
        for (int sx : new int[]{-1, 1}) {
            for (int sy : new int[]{-1, 1}) {
                for (int sz : new int[]{-1, 1}) {
                    corners.add(new Vector3f(sx * hx, sy * hy, sz * hz));
                }
            }
        }
        return corners;
    }

    @Test
    void flatArmoredVehiclesPickTopView() {
        // K17 步战车比例：宽 3.0m、高 2.5m、长 7.4m，机炮与两侧导弹在车顶平面拉开
        List<Vector3f> k17Hull = boxCorners(1.5f, 1.25f, 3.7f);
        List<Vector3f> k17Muzzles = List.of(
                new Vector3f(0.0f, 1.4f, -2.8f),   // 30mm 机炮
                new Vector3f(-1.2f, 1.5f, -0.4f),  // 左反坦克导弹
                new Vector3f(1.2f, 1.5f, -0.4f),   // 右反坦克导弹
                new Vector3f(0.35f, 1.35f, -1.6f)  // 同轴机枪
        );
        assertEquals(WeaponSelectorGeometry.ViewPreset.TOP,
                WeaponSelectorGeometry.pickBestView(k17Hull, k17Muzzles, false),
                "长宽平铺的步战车应自动择优俯视图");

        // M1A2 坦克比例：宽 3.6m、高 2.4m、长 8.0m
        List<Vector3f> m1a2Hull = boxCorners(1.8f, 1.2f, 4.0f);
        List<Vector3f> m1a2Muzzles = List.of(
                new Vector3f(0.0f, 1.2f, -4.5f),
                new Vector3f(0.4f, 1.2f, -2.0f),
                new Vector3f(-0.7f, 2.0f, -0.3f)
        );
        assertEquals(WeaponSelectorGeometry.ViewPreset.TOP,
                WeaponSelectorGeometry.pickBestView(m1a2Hull, m1a2Muzzles, false),
                "平铺主战坦克应自动择优俯视图");
    }

    @Test
    void uprightHumanoidMechaPicksFrontViewEvenWithZDepthWeapons() {
        // 机娘直立比例：宽 1.8m、高 4.4m、厚 1.1m；双臂加双肩 4 件武装，其中同侧手部与肩部在 Z 轴有前后差
        List<Vector3f> mechaBounds = boxCorners(0.9f, 2.2f, 0.55f);
        List<Vector3f> mechaMuzzles = List.of(
                new Vector3f(-0.75f, 0.2f, -0.7f),   // 右手持枪（靠前）
                new Vector3f(0.75f, 0.3f, -0.4f),    // 左手武装
                new Vector3f(-0.55f, 1.55f, 0.1f),   // 右肩导弹巢（靠后）
                new Vector3f(0.55f, 1.55f, 0.1f)     // 左肩武装
        );
        assertEquals(WeaponSelectorGeometry.ViewPreset.FRONT,
                WeaponSelectorGeometry.pickBestView(mechaBounds, mechaMuzzles, false),
                "直立人形态机娘即使未给 humanoidFallback 也应由几何分离度与面积择优正视图");
    }

    @Test
    void singleWeaponFallsBackByAssemblyType() {
        List<Vector3f> hull = boxCorners(1.5f, 1.2f, 3.0f);
        List<Vector3f> single = List.of(new Vector3f(0f, 1.0f, -2.0f));
        assertEquals(WeaponSelectorGeometry.ViewPreset.TOP,
                WeaponSelectorGeometry.pickBestView(hull, single, false));
        assertEquals(WeaponSelectorGeometry.ViewPreset.FRONT,
                WeaponSelectorGeometry.pickBestView(hull, single, true));
    }

    @Test
    void calloutRouteNeverCrossesCentralKeepOutRect() {
        float w = 1280f, h = 720f;
        var keepOut = WeaponSelectorGeometry.KeepOutRect.forViewport(w, h);
        // 收缩 1px 作为严格内部判据（允许紧贴外侧走廊，不允许穿入中心避让区内部）
        var innerBox = new WeaponSelectorGeometry.KeepOutRect(
                keepOut.x1() + 1f, keepOut.y1() + 1f, keepOut.x2() - 1f, keepOut.y2() - 1f);

        float sx = 340f;
        float[] sourceYs = {140f, 260f, 360f, 440f, 560f};
        List<List<WeaponSelectorGeometry.Point2f>> targetSets = List.of(
                List.of(new WeaponSelectorGeometry.Point2f(980f, 180f)),
                List.of(new WeaponSelectorGeometry.Point2f(1020f, 360f)),
                List.of(new WeaponSelectorGeometry.Point2f(960f, 540f)),
                // 四联装反坦克导弹多发射点分叉
                List.of(
                        new WeaponSelectorGeometry.Point2f(910f, 310f),
                        new WeaponSelectorGeometry.Point2f(910f, 350f),
                        new WeaponSelectorGeometry.Point2f(1090f, 310f),
                        new WeaponSelectorGeometry.Point2f(1090f, 350f)
                )
        );

        for (float sy : sourceYs) {
            for (List<WeaponSelectorGeometry.Point2f> targets : targetSets) {
                var route = WeaponSelectorGeometry.routeCallout(sx, sy, targets, keepOut);
                assertTrue(route.trunk().size() >= 2, "主干路径至少包含两个端点");
                assertEquals(targets.size(), route.branches().size(), "每个发射点应有对应分叉");

                assertPolylineAvoidsRect(route.trunk(), innerBox, "主干 sy=" + sy);
                for (int i = 0; i < targets.size(); i++) {
                    List<WeaponSelectorGeometry.Point2f> branch = route.branches().get(i);
                    assertEquals(targets.get(i), branch.getLast(), "分叉终点必须精确落在目标发射点");
                    assertPolylineAvoidsRect(branch, innerBox, "分叉 #" + i + " sy=" + sy);
                }
            }
        }
    }

    @Test
    void menuLeavesRoomForTheFirstTurnAtDifferentHeights() {
        for (int height : new int[]{540, 720, 960}) {
            var center = WeaponSelectorGeometry.KeepOutRect.forViewport(1280, height);
            for (float y : new float[]{height * .16f, height * .48f, height * .73f}) {
                var menu = new WeaponSelectorGeometry.KeepOutRect(389, y - 19, 521, y + 19);
                var obstacle = center.withMenu(menu.x1(), menu.y1(), 132, 38);
                var targets = List.of(new WeaponSelectorGeometry.Point2f(950, y),
                        new WeaponSelectorGeometry.Point2f(1000, y + 15));
                var route = WeaponSelectorGeometry.routeCallout(365, y, targets, obstacle);
                assertEquals(new WeaponSelectorGeometry.Point2f(365, y), route.trunk().getFirst());
                assertPolylineAvoidsRect(route.trunk(), menu, "射速菜单");
                assertPolylineAvoidsRect(route.trunk(), center, "观测区");
                assertEquals(2, route.branches().size());
            }
        }
    }

    @Test
    void calloutSelectsShorterUpperOrLowerCorridor() {
        var keepOut = WeaponSelectorGeometry.KeepOutRect.forViewport(1280f, 720f);
        var upper = WeaponSelectorGeometry.routeCallout(
                340f, 220f, List.of(new WeaponSelectorGeometry.Point2f(1000f, 230f)), keepOut);
        assertTrue(upper.hubY() < keepOut.y1(), "靠上的卡片与发射点应走上方走廊绕行");

        var lower = WeaponSelectorGeometry.routeCallout(
                340f, 460f, List.of(new WeaponSelectorGeometry.Point2f(1000f, 470f)), keepOut);
        assertTrue(lower.hubY() > keepOut.y2(), "靠下的卡片与发射点应走下方走廊绕行");
    }

    private static void assertPolylineAvoidsRect(List<WeaponSelectorGeometry.Point2f> pts,
                                                 WeaponSelectorGeometry.KeepOutRect rect,
                                                 String label) {
        for (int i = 0; i < pts.size() - 1; i++) {
            WeaponSelectorGeometry.Point2f a = pts.get(i);
            WeaponSelectorGeometry.Point2f b = pts.get(i + 1);
            assertFalse(segmentIntersectsRect(a.x(), a.y(), b.x(), b.y(), rect),
                    label + " 的线段 (" + a.x() + "," + a.y() + ")->(" + b.x() + "," + b.y() + ") 穿过了中央避让区");
        }
    }

    /** Liang-Barsky 线段与轴对齐矩形严格相交判定。 */
    private static boolean segmentIntersectsRect(float x0, float y0, float x1, float y1,
                                                 WeaponSelectorGeometry.KeepOutRect r) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float[] p = {-dx, dx, -dy, dy};
        float[] q = {x0 - r.x1(), r.x2() - x0, y0 - r.y1(), r.y2() - y0};
        float u1 = 0f;
        float u2 = 1f;
        for (int i = 0; i < 4; i++) {
            if (Math.abs(p[i]) < 1e-6f) {
                if (q[i] < 0f) return false;
            } else {
                float t = q[i] / p[i];
                if (p[i] < 0f) {
                    if (t > u2) return false;
                    if (t > u1) u1 = t;
                } else {
                    if (t < u1) return false;
                    if (t < u2) u2 = t;
                }
            }
        }
        return u1 <= u2;
    }
}
