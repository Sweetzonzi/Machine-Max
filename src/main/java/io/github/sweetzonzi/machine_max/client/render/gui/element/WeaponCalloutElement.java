package io.github.sweetzonzi.machine_max.client.render.gui.element;

import com.mojang.blaze3d.vertex.PoseStack;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.render.Base;
import com.sighs.apricityui.render.Graph;
import com.sighs.apricityui.render.Rect;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.List;

/**
 * 武器快切界面的全屏无阻挡 45° 绕中心折线叠加元素（{@code <machinemax-weapon-callout>}）。
 *
 * <p>在 DOM 树中排在 {@link VehicleModelElement} 之后，因此同帧渲染时可直接读取
 * {@link WeaponSelectorPreviewState#hoveredProjectedMuzzles()} 刚投影出的发射点文档坐标，
 * 以及左侧悬停条目的 {@link Rect} 边界，经 {@link WeaponSelectorGeometry#routeCallout}
 * 避开屏幕中央观测区绘制 1px 单色折线与多发射点分叉节点。</p>
 */
public final class WeaponCalloutElement extends Element {
    public static final String TAG_NAME = "machinemax-weapon-callout";

    @Nullable private WeaponSelectorPreviewState previewState;

    public WeaponCalloutElement(Document document) {
        super(document, TAG_NAME);
    }

    public void setPreviewState(@Nullable WeaponSelectorPreviewState state) {
        this.previewState = state;
    }

    @Override
    public void drawPhase(PoseStack pose, Base.RenderPhase phase) {
        super.drawPhase(pose, phase);
        if (phase != Base.RenderPhase.BODY) return;
        WeaponSelectorPreviewState state = previewState;
        if (state == null || state.hoveredWeapon() == null) return;
        Element hoveredRow = state.hoveredRowElement();
        List<WeaponSelectorGeometry.Point2f> targets = state.hoveredProjectedMuzzles();
        if (hoveredRow == null || !hoveredRow.isConnected() || targets.isEmpty()) return;

        Rect selfRect = Rect.of(this);
        var selfSize = selfRect.box.innerSize();
        float viewW = (float) selfSize.width();
        float viewH = (float) selfSize.height();
        if (!(viewW > 40f && viewH > 40f && Float.isFinite(viewW) && Float.isFinite(viewH))) return;

        Rect rowRect = Rect.of(hoveredRow);
        Position rowPos = rowRect.getBodyRectPosition();
        var rowSize = rowRect.getBodyRectSize();
        float sx = (float) (rowPos.x + rowSize.width());
        // 对齐卡片首行标题垂直中点，多弹种展开时不往下偏移
        float sy = (float) (rowPos.y + Math.min(20.0, rowSize.height() * 0.5));
        if (!Float.isFinite(sx) || !Float.isFinite(sy)) return;

        WeaponSelectorGeometry.KeepOutRect keepOut = WeaponSelectorGeometry.KeepOutRect.forViewport(viewW, viewH);
        Element menu = state.rateMenu();
        if (menu != null && menu.isConnected()) {
            Rect rect = Rect.of(menu);
            var pos = rect.getBodyRectPosition();
            var size = rect.getBodyRectSize();
            if (size.width() > 0 && size.height() > 0) {
                keepOut = keepOut.withMenu((float) pos.x, (float) pos.y, (float) size.width(), (float) size.height());
            }
        }
        WeaponSelectorGeometry.CalloutRoute route = WeaponSelectorGeometry.routeCallout(sx, sy, targets, keepOut);

        long nowNs = System.nanoTime();
        float traceT = state.hoverAnimProgress(nowNs);
        if (traceT <= 0.001f) return;

        float trunkLen = polylineLength(route.trunk());
        float maxBranchLen = 0f;
        for (List<WeaponSelectorGeometry.Point2f> branch : route.branches()) {
            maxBranchLen = Math.max(maxBranchLen, polylineLength(branch));
        }
        float drawLen = (trunkLen + maxBranchLen) * traceT;
        float trunkBudget = Math.min(drawLen, trunkLen);
        float branchBudget = Math.max(0f, drawLen - trunkLen);

        int baseRgb = WeaponSelectorPreviewState.durabilityRgb(
                WeaponSelectorPreviewState.weaponHealthRatio(state.hoveredWeapon()), state.accentRgb());
        float alpha = Math.min(1f, traceT * 2.4f);
        int lineColor = WeaponSelectorPreviewState.argb(baseRgb, 0.96f * alpha);
        int casingColor = WeaponSelectorPreviewState.argb(0x111412, 0.67f * alpha);
        Matrix4f gui = pose.last().pose();
        Base.commitDraws();
        // 先垫 2.8px 暗墨衬边再绘 1px 亮线，沿路径 125 ms 快速“扫”向发射点
        drawPartialPolyline(gui, route.trunk(), trunkBudget, 1.4f, casingColor);
        if (branchBudget > 0.01f) {
            for (List<WeaponSelectorGeometry.Point2f> branch : route.branches()) {
                drawPartialPolyline(gui, branch, branchBudget, 1.4f, casingColor);
            }
        }
        drawPartialPolyline(gui, route.trunk(), trunkBudget, 0.5f, lineColor);
        if (branchBudget > 0.01f) {
            for (List<WeaponSelectorGeometry.Point2f> branch : route.branches()) {
                drawPartialPolyline(gui, branch, branchBudget, 0.5f, lineColor);
            }
        }
        // 卡片右缘起点菱形 + 多发射点分叉汇合节点（光束抵达汇合点时亮起）
        float startScale = 0.55f + 0.45f * Math.min(1f, traceT * 3f);
        Graph.drawDiamond(gui, sx, sy, 4.2f * startScale, WeaponSelectorPreviewState.argb(0x111412, alpha));
        Graph.drawDiamond(gui, sx, sy, 3.2f * startScale, lineColor);
        if (targets.size() > 1 && drawLen >= trunkLen - 0.5f) {
            float hx = route.hubX();
            float hy = route.hubY();
            Graph.drawFillRect(gui, hx - 4.0f, hy - 4.0f, hx + 4.0f, hy + 4.0f, WeaponSelectorPreviewState.argb(0x111412, alpha));
            MaintenanceModelAnnotations.line(gui, hx - 3.5f, hy - 3.5f, hx + 3.5f, hy - 3.5f, lineColor);
            MaintenanceModelAnnotations.line(gui, hx + 3.5f, hy - 3.5f, hx + 3.5f, hy + 3.5f, lineColor);
            MaintenanceModelAnnotations.line(gui, hx + 3.5f, hy + 3.5f, hx - 3.5f, hy + 3.5f, lineColor);
            MaintenanceModelAnnotations.line(gui, hx - 3.5f, hy + 3.5f, hx - 3.5f, hy - 3.5f, lineColor);
        }
    }

    private static float polylineLength(List<WeaponSelectorGeometry.Point2f> pts) {
        if (pts.size() < 2) return 0f;
        float total = 0f;
        for (int i = 0; i < pts.size() - 1; i++) {
            WeaponSelectorGeometry.Point2f a = pts.get(i);
            WeaponSelectorGeometry.Point2f b = pts.get(i + 1);
            total += (float) Math.hypot(b.x() - a.x(), b.y() - a.y());
        }
        return total;
    }

    private static void drawPartialPolyline(Matrix4f gui, List<WeaponSelectorGeometry.Point2f> pts,
                                            float maxDist, float halfWidth, int color) {
        if (pts.size() < 2 || maxDist <= 0.01f) return;
        float remaining = maxDist;
        for (int i = 0; i < pts.size() - 1 && remaining > 0.01f; i++) {
            WeaponSelectorGeometry.Point2f a = pts.get(i);
            WeaponSelectorGeometry.Point2f b = pts.get(i + 1);
            float dx = b.x() - a.x();
            float dy = b.y() - a.y();
            float segLen = (float) Math.hypot(dx, dy);
            if (segLen <= 0.001f) continue;
            if (remaining >= segLen) {
                MaintenanceModelAnnotations.line(gui, a.x(), a.y(), b.x(), b.y(), halfWidth, color);
                remaining -= segLen;
            } else {
                float frac = remaining / segLen;
                MaintenanceModelAnnotations.line(gui, a.x(), a.y(),
                        a.x() + dx * frac, a.y() + dy * frac, halfWidth, color);
                return;
            }
        }
    }
}
