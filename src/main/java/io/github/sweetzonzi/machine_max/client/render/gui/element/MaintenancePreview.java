package io.github.sweetzonzi.machine_max.client.render.gui.element;

import com.mojang.blaze3d.vertex.PoseStack;
import com.sighs.apricityui.spi.AuiServices;
import com.sighs.apricityui.spi.FboHandle;
import io.github.sweetzonzi.machine_max.client.render.gui.seat.SeatMapLayout;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** 维护页共用的车体预览；调用方负责输入和裁剪，本类管理视角和离屏缓冲。 */
public final class MaintenancePreview implements AutoCloseable {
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
     * @param pixelScale 每个布局像素对应的物理像素数
     * @return 是否获得车体几何并绘制了预览
     */
    public boolean draw(PoseStack pose, AbstractSubsystem target, float partialTick,
                        float x, float y, float width, float height, float pixelScale) {
        if (!(width > 0f && height > 0f && Float.isFinite(width) && Float.isFinite(height))) return false;
        if (!(target.getSubPart().part.assembly instanceof VehicleCore vehicle)) return false;
        var layout = SeatMapLayout.snapshot(vehicle);
        if (layout.reference() == null || layout.bounds() == null) return false;

        var worldToReference = new Matrix4f(layout.reference().getWorldPositionMatrix(partialTick)).invert();
        var rotation = new Matrix4f().rotateX((float) Math.toRadians(pitch)).rotateY((float) Math.toRadians(yaw));
        float fitWidth = width * zoom;
        float fitHeight = height * zoom;
        // 车体、碰撞框和引线使用同一投影，滚轮缩放时以视区中心为原点。
        var projection = layout.bounds().projection(worldToReference, x + (width - fitWidth) / 2f,
                y + (height - fitHeight) / 2f, fitWidth, fitHeight, rotation);
        if (!projection.isFinite()) return false;

        drawModel(pose, layout, projection, target, partialTick, x, y, width, height, pixelScale);
        MaintenanceModelAnnotations.draw(pose, projection, target, partialTick, x, y, width, height);
        return true;
    }

    /** 将车体绘入有独立深度的透明缓冲；合成时不读写主界面的深度。 */
    private void drawModel(PoseStack pose, SeatMapLayout.Snapshot layout, Matrix4f projection,
                           AbstractSubsystem target, float partialTick, float x, float y, float width, float height,
                           float pixelScale) {
        var render = AuiServices.render();
        float pixelsPerUnit = Math.min(pixelScale, 1536f / Math.max(width, height));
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
            // 清屏会解绑目标，提交模型前重新绑定；贴图上边采样 v=0。
            render.bindWrite(surface, true);
            render.setProjectionMatrix(new Matrix4f().setOrtho(0f, width, 0f, height, 0.1f, 2f * depth));
            render.setModelViewMatrix(new Matrix4f().translation(0f, 0f, -depth));
            render.setShaderColor(1f, 1f, 1f, 1f);
            VehicleModelElement.drawGeometry(new PoseStack(), layout, new Matrix4f().translation(-x, -y, 0f).mul(projection),
                    partialTick, false, false, target);
        } finally {
            render.setProjectionMatrix(savedProjection);
        }
        try (var ignored = render.pushFilterRenderState()) {
            render.disableDepthTest();
            render.setDepthMask(false);
            render.drawOffscreenTexture(new Matrix4f(pose.last().pose()).translate(x, y, 0f), surface, width, height);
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
