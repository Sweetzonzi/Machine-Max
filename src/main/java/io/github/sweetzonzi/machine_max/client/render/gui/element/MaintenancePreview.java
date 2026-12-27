package io.github.sweetzonzi.machine_max.client.render.gui.element;

import com.mojang.blaze3d.vertex.PoseStack;
import com.sighs.apricityui.spi.AuiServices;
import com.sighs.apricityui.spi.FboHandle;
import io.github.sweetzonzi.machine_max.client.render.gui.seat.SeatMapLayout;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.PaintDraft;
import io.github.sweetzonzi.machine_max.client.render.renderer.PartModelRenderer;
import org.jetbrains.annotations.Nullable;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * 维护页与涂装编辑器共用的车体预览。每个视口独立管理相机和带深度的离屏缓冲。
 * 调用方负责输入与裁剪，车模绘制完毕后再合成到 AUI 内容区。
 */
public final class MaintenancePreview implements AutoCloseable {
    /** 候选缩略图离屏缓冲的最长边上限，单位为缓冲像素。 */
    private static final float SAMPLE_MAX_PIXELS = 240f;
    private float yaw = -32f;
    private float pitch = 45f;
    private float zoom = 1f;
    private FboHandle surface;

    /** 将视角和缩放恢复到默认值。 */
    public void resetView() {
        yaw = -32f;
        pitch = 45f;
        zoom = 1f;
    }

    /**
     * 客户端主线程将涂装视口和候选缩略图复位到能同时看到车头和侧面的视角。
     */
    void resetPaintView() {
        yaw = 124f;
        pitch = 19f;
        zoom = 1f;
    }

    /**
     * 根据鼠标位移旋转，限制俯仰以免越过极点翻转。
     * @param dx 本次横向位移
     * @param dy 本次纵向位移
     */
    public void orbit(double dx, double dy) {
        yaw = (yaw + (float) dx * 0.85f) % 360f;
        pitch = Math.clamp(pitch + (float) dy * 0.85f, -85f, 85f);
    }

    /**
     * 按滚轮的相对增量缩放预览。
     * @param steps 正值放大，负值缩小
     */
    public void zoom(double steps) {
        zoom = Math.clamp(zoom * (float) Math.exp(Math.clamp(steps * 0.12d, -0.5d, 0.5d)), 0.5f, 3f);
    }

    /**
     * 在客户端渲染线程绘制已提交界面批次后的车体和定位标注。
     * @param pose 当前界面的绘制位姿栈
     * @param target 要定位的子系统
     * @param partialTick 客户端帧插值
     * @param x 预览左边界
     * @param y 预览上边界
     * @param width 预览宽度
     * @param height 预览高度
     * @param pixelScale 每个布局像素对应的离屏采样数，取正值
     * @return 是否获得车体几何并绘制了预览
     */
    public boolean draw(PoseStack pose, AbstractSubsystem target, float partialTick,
                        float x, float y, float width, float height, float pixelScale) {
        if (!(width > 0f && height > 0f && Float.isFinite(width) && Float.isFinite(height))) return false;
        if (!(target.getSubPart().part.assembly instanceof VehicleCore vehicle)) return false;
        var layout = SeatMapLayout.snapshot(vehicle);
        if (layout.reference() == null || layout.bounds() == null) return false;

        var projection = projection(layout, partialTick, x, y, width, height);
        if (!projection.isFinite()) return false;
        drawModel(pose, layout, projection, target, partialTick, x, y, width, height, pixelScale, null, null);
        MaintenanceModelAnnotations.draw(pose, projection, target, partialTick, x, y, width, height);
        return true;
    }

    /**
     * 渲染线程为维护页与涂装视口计算同一套相机投影。
     * @param layout 已具备参照件和边界的快照
     * @param partialTick 帧插值
     * @param x 左边界，界面像素
     * @param y 上边界，界面像素
     * @param width 视区宽度，界面像素
     * @param height 视区高度，界面像素
     * @return 世界到视口的正交变换
     */
    Matrix4f projection(SeatMapLayout.Snapshot layout, float partialTick, float x, float y, float width, float height) {
        var worldToReference = new Matrix4f(layout.reference().getWorldPositionMatrix(partialTick)).invert();
        var rotation = new Matrix4f().rotateX((float) Math.toRadians(pitch)).rotateY((float) Math.toRadians(yaw));
        float fitWidth = width * zoom;
        float fitHeight = height * zoom;
        // 车体、碰撞框和引线使用同一投影，滚轮缩放时以视区中心为原点。
        return layout.bounds().projection(worldToReference, x + (width - fitWidth) / 2f,
                y + (height - fitHeight) / 2f, fitWidth, fitHeight, rotation);
    }

    /**
     * 渲染线程将车体绘入独立深度的透明缓冲。候选缩略图在元素生命周期内复用，主视口逐帧更新。
     * @param pose AUI 位姿
     * @param layout 车体快照
     * @param projection 当前世界到视区的变换
     * @param target 维护页设备，涂装时为空
     * @param partialTick 帧插值
     * @param x 左边界，界面像素
     * @param y 上边界，界面像素
     * @param width 视区宽度，界面像素
     * @param height 视区高度，界面像素
     * @param pixelScale 每个布局像素对应的离屏采样数，取正值，最终尺寸受最长边限制
     * @param draft 涂装草稿，维护页为空
     * @param sample 缩略图的候选键，动态视口为空
     */
    void drawModel(PoseStack pose, SeatMapLayout.Snapshot layout, Matrix4f projection,
                   @Nullable AbstractSubsystem target, float partialTick, float x, float y, float width, float height,
                   float pixelScale, @Nullable PaintDraft draft, @Nullable String sample) {
        var render = AuiServices.render();
        float pixelsPerUnit = Math.min(pixelScale, (sample == null ? 1536f : SAMPLE_MAX_PIXELS) / Math.max(width, height));
        int pixelWidth = Math.max(1, (int) Math.ceil(width * pixelsPerUnit));
        int pixelHeight = Math.max(1, (int) Math.ceil(height * pixelsPerUnit));
        // 用缩放后的包围盒半对角线给所有旋转角度预留深度范围。
        var bounds = layout.bounds();
        float depthScale = new Vector3f(projection.m02(), projection.m12(), projection.m22()).length();
        float depth = Math.max(128f, 1.5f * depthScale * new Vector3f(bounds.halfX(), bounds.halfY(), bounds.halfZ()).length());
        var savedProjection = new Matrix4f(render.getProjectionMatrix());
        try (var ignored = render.pushBackgroundTarget(null)) {
            if (surface == null || surface.width != pixelWidth || surface.height != pixelHeight) {
                close();
                surface = render.createOffscreenTarget(pixelWidth, pixelHeight, true);
            }
            render.setDepthMask(true);
            render.clear(surface, 0f, 0f, 0f, 0f);
            // 底图带面剔除。按常规 GUI 正交投影绘制，让 Spark 的 CPU 剔除与 GPU 绕序一致。
            render.bindWrite(surface, true);
            render.setProjectionMatrix(new Matrix4f().setOrtho(0f, width, draft == null ? 0f : height,
                    draft == null ? height : 0f, 0.1f, 2f * depth));
            render.setModelViewMatrix(new Matrix4f().translation(0f, 0f, -depth));
            render.setShaderColor(1f, 1f, 1f, 1f);
            Matrix4f local = new Matrix4f().translation(-x, -y, 0f).mul(projection);
            if (draft == null) {
                VehicleModelElement.drawDetailGeometry(new PoseStack(), layout, local, partialTick, target);
            } else {
                PartModelRenderer.renderPaint(layout, local, partialTick, draft, sample);
            }
        } finally {
            render.setProjectionMatrix(savedProjection);
        }
        drawSurface(pose, x, y, width, height, draft != null);
    }

    /**
     * 渲染线程复用已绘制的候选图，命中缓存时无需重新采样载具姿态和边界。
     * @param pose AUI 位姿
     * @param x 左边界，界面像素
     * @param y 上边界，界面像素
     * @param width 视区宽度，界面像素
     * @param height 视区高度，界面像素
     * @param pixelScale 每个布局像素对应的离屏采样数，与绘制候选图时使用的比例一致
     * @return 尺寸匹配且已完成合成时为真
     */
    boolean drawCachedSample(PoseStack pose, float x, float y, float width, float height, float pixelScale) {
        if (surface == null) return false;
        float scale = Math.min(pixelScale, SAMPLE_MAX_PIXELS / Math.max(width, height));
        if (surface.width != Math.ceil(width * scale) || surface.height != Math.ceil(height * scale)) return false;
        drawSurface(pose, x, y, width, height, true);
        return true;
    }

    /**
     * 渲染线程把离屏颜色合成至 AUI 视区。
     * @param pose AUI 位姿
     * @param x 左边界，界面像素
     * @param y 上边界，界面像素
     * @param width 视区宽度，界面像素
     * @param height 视区高度，界面像素
     * @param flipY 彩色车模采用 GUI 正交投影，合成时须翻转纵轴
     */
    private void drawSurface(PoseStack pose, float x, float y, float width, float height, boolean flipY) {
        var render = AuiServices.render();
        try (var ignored = render.pushFilterRenderState()) {
            render.disableDepthTest();
            render.setDepthMask(false);
            var quad = new Matrix4f(pose.last().pose()).translate(x, y, 0f);
            if (flipY) {
                render.disableCull();
                quad.translate(0, height, 0).scale(1, -1, 1);
            }
            render.drawOffscreenTexture(quad, surface, width, height);
        }
    }

    /** 在客户端渲染线程释放缓冲，关闭页面或更换预览尺寸时调用。 */
    @Override
    public void close() {
        if (surface == null) return;
        AuiServices.render().destroyBackgroundTarget(surface);
        surface = null;
    }
}
