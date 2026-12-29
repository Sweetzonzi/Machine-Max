package io.github.sweetzonzi.machine_max.client.render.gui.element;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 武器快切界面的纯几何算法（无 MC 渲染依赖，可直接单元测试）：
 * <ul>
 *   <li>在俯视图与完全正视图之间，按「载体投影包围面积 × 武器发射点 2D 分离度」自动择优；</li>
 *   <li>围绕屏幕中央观测避让区生成 45° 精密绕行折线与多发射点分叉。</li>
 * </ul>
 */
public final class WeaponSelectorGeometry {

    public enum ViewPreset {
        /** 俯视图：车头（-Z）朝上，保留 6° 微俯以区分炮塔与车体高度层次。 */
        TOP(0f, 84f),
        /** 完全正视图：正面朝向观察者（+Y 朝上，-Z 朝向镜头）。 */
        FRONT(180f, 0f);

        public final float yawDeg;
        public final float pitchDeg;

        ViewPreset(float yawDeg, float pitchDeg) {
            this.yawDeg = yawDeg;
            this.pitchDeg = pitchDeg;
        }

        public Matrix4f rotationMatrix() {
            return new Matrix4f()
                    .rotateX((float) Math.toRadians(pitchDeg))
                    .rotateY((float) Math.toRadians(yawDeg));
        }
    }

    public record Point2f(float x, float y) {
    }

    public record KeepOutRect(float x1, float y1, float x2, float y2) {
        public static KeepOutRect forViewport(float width, float height) {
            return new KeepOutRect(width * 0.35f, height * 0.21f, width * 0.65f, height * 0.67f);
        }

        /** 留出描边余量，在菜单左侧与列表之间的窄缝内完成折转。 */
        public KeepOutRect withMenu(float x, float y, float width, float height) {
            return new KeepOutRect(Math.min(x1, x - 5), Math.min(y1, y - 5),
                    Math.max(x2, x + width + 5), Math.max(y2, y + height + 5));
        }
    }

    public record CalloutRoute(List<Point2f> trunk, List<List<Point2f>> branches, float hubX, float hubY) {
    }

    private WeaponSelectorGeometry() {
    }

    /**
     * 在 {@link ViewPreset#TOP} 与 {@link ViewPreset#FRONT} 之间按载体投影包围面积与发射点 2D 分离度联合择优。
     *
     * @param assemblyLocalCorners 载体包围盒在参考件局部坐标系下的 8 个角点（或全部子零件角点）
     * @param weaponCentroidsLocal 各候选武器发射点质心在参考件局部坐标系下的坐标
     * @param humanoidFallback     候选武器少于 2 台时的回退偏好（人形选正视，载具选俯视）
     */
    public static ViewPreset pickBestView(List<Vector3f> assemblyLocalCorners,
                                          List<Vector3f> weaponCentroidsLocal,
                                          boolean humanoidFallback) {
        if (assemblyLocalCorners == null || assemblyLocalCorners.isEmpty()
                || weaponCentroidsLocal == null || weaponCentroidsLocal.size() < 2) {
            return humanoidFallback ? ViewPreset.FRONT : ViewPreset.TOP;
        }

        ViewPreset best = ViewPreset.TOP;
        float bestScore = Float.NEGATIVE_INFINITY;
        Vector3f tmp = new Vector3f();

        for (ViewPreset preset : ViewPreset.values()) {
            Matrix4f rot = preset.rotationMatrix();
            float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
            float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
            for (Vector3f corner : assemblyLocalCorners) {
                rot.transformPosition(corner, tmp);
                if (!tmp.isFinite()) continue;
                if (tmp.x < minX) minX = tmp.x;
                if (tmp.x > maxX) maxX = tmp.x;
                if (tmp.y < minY) minY = tmp.y;
                if (tmp.y > maxY) maxY = tmp.y;
            }
            if (!(maxX > minX && maxY > minY)) continue;
            float area = Math.max(0.1f, (maxX - minX) * (maxY - minY));

            int n = weaponCentroidsLocal.size();
            float[] px = new float[n];
            float[] py = new float[n];
            for (int i = 0; i < n; i++) {
                rot.transformPosition(weaponCentroidsLocal.get(i), tmp);
                px[i] = tmp.x;
                py[i] = tmp.y;
            }
            int pairCount = n * (n - 1) / 2;
            float[] dists = new float[pairCount];
            int idx = 0;
            float sum = 0f;
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    float d = (float) Math.hypot(px[i] - px[j], py[i] - py[j]);
                    dists[idx++] = d;
                    sum += d;
                }
            }
            Arrays.sort(dists);
            float minD = dists[0];
            float meanD = sum / pairCount;
            float score = area * (0.35f + meanD + 0.5f * minD);
            if (score > bestScore) {
                bestScore = score;
                best = preset;
            }
        }
        return best;
    }

    /**
     * 生成从左侧悬停卡片右缘 {@code (sx, sy)} 绕开中央观测避让区 {@code keepOut}、
     * 并以 45° 折线分叉连向全部发射点 {@code targets} 的路由。
     */
    public static CalloutRoute routeCallout(float sx, float sy, List<Point2f> targets, KeepOutRect keepOut) {
        if (targets == null || targets.isEmpty()) {
            return new CalloutRoute(List.of(), List.of(), sx, sy);
        }

        float sumTy = 0f;
        float minTy = Float.POSITIVE_INFINITY;
        float maxTy = Float.NEGATIVE_INFINITY;
        float minTx = Float.POSITIVE_INFINITY;
        for (Point2f t : targets) {
            sumTy += t.y();
            if (t.y() < minTy) minTy = t.y();
            if (t.y() > maxTy) maxTy = t.y();
            if (t.x() < minTx) minTx = t.x();
        }
        float avgTy = sumTy / targets.size();

        float topCorridor = keepOut.y1() - 18f;
        float botCorridor = keepOut.y2() + 18f;
        float corridorY;
        if (sy >= keepOut.y2() + 4f && minTy >= keepOut.y2() + 4f) {
            corridorY = sy;
        } else if (sy <= keepOut.y1() - 4f && maxTy <= keepOut.y1() - 4f) {
            corridorY = sy;
        } else {
            float costUp = Math.abs(sy - topCorridor) + Math.abs(avgTy - topCorridor);
            float costDown = Math.abs(sy - botCorridor) + Math.abs(avgTy - botCorridor);
            corridorY = costUp < costDown ? topCorridor : botCorridor;
        }

        float leadX = sx + 10f;
        float dy1 = Math.abs(corridorY - sy);
        // 必须在进入中心避让区左边界前完成折转
        float maxStep1 = Math.max(0f, keepOut.x1() - leadX);
        float step1 = Math.min(dy1, maxStep1);
        float enterX = leadX + step1;
        float hubX = Math.max(enterX + 16f, Math.min(keepOut.x2() + 10f, minTx - 20f));
        if (hubX < keepOut.x2() && sy > keepOut.y1() && sy < keepOut.y2()) {
            hubX = Math.max(hubX, keepOut.x2() + 4f);
        }

        List<Point2f> trunk = new ArrayList<>(5);
        trunk.add(new Point2f(sx, sy));
        if (dy1 < 1.5f) {
            trunk.add(new Point2f(hubX, corridorY));
        } else {
            trunk.add(new Point2f(leadX, sy));
            if (dy1 > step1) trunk.add(new Point2f(enterX, sy + Math.copySign(step1, corridorY - sy)));
            trunk.add(new Point2f(enterX, corridorY));
            trunk.add(new Point2f(hubX, corridorY));
        }

        List<List<Point2f>> branches = new ArrayList<>(targets.size());
        for (Point2f t : targets) {
            float dy2 = Math.abs(t.y() - corridorY);
            float dx2 = t.x() - hubX;
            List<Point2f> branch = new ArrayList<>(3);
            branch.add(new Point2f(hubX, corridorY));
            if (dx2 > dy2 + 10f) {
                branch.add(new Point2f(hubX + dy2, t.y()));
                branch.add(t);
            } else if (dx2 > 12f && dy2 > 12f) {
                float kneeX = Math.max(hubX + 8f, t.x() - Math.min(dx2 * 0.45f, dy2));
                branch.add(new Point2f(kneeX, corridorY));
                branch.add(t);
            } else {
                branch.add(t);
            }
            branches.add(branch);
        }
        return new CalloutRoute(trunk, branches, hubX, corridorY);
    }
}
