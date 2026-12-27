package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;

/** 固定在镜头中心的瞄准意图标记。尺寸单位为 GUI 像素，横线间距与武器散布无关。 */
final class WeaponCenterMark {
    private static final float DOT_RADIUS = .8f;
    private static final float BAR_START = 6;
    private static final float BAR_END = 10;
    private static final float BAR_HALF_WIDTH = .5f;

    private WeaponCenterMark() {}

    /**
     * 客户端主线程以物理像素中心采样圆点和横线，按边缘覆盖率抗锯齿，整个标记一次提交。
     * 横线按列避让可见指向环，圆点始终压在最上层。
     *
     * @param gui 本帧 GUI 绘制上下文
     * @param layer 本帧投影完成的发射管指向环
     */
    static void draw(GuiGraphics gui, WeaponRingLayer layer) {
        float scale = (float) Minecraft.getInstance().getWindow().getGuiScale();
        float cx = gui.guiWidth() * .5f * scale;
        float cy = gui.guiHeight() * .5f * scale;
        float dot = Math.max(1, DOT_RADIUS * scale);
        float bar = Math.max(.85f, BAR_HALF_WIDTH * scale);
        float outline = Math.max(.65f, .45f * scale);
        var pose = gui.pose().last().pose();
        var vertices = gui.bufferSource().getBuffer(RenderType.gui());
        for (int x = (int) (cx - BAR_END * scale); x < cx + BAR_END * scale; x++) {
            float dx = Math.abs(x + .5f - cx);
            boolean line = dx >= BAR_START * scale;
            if (line) {
                if (dx >= BAR_END * scale || layer.coversBar((x + .5f) / scale, cy / scale)) continue;
            } else if (dx >= dot + outline + .5f) continue;
            float core = line ? bar : dot;
            float edge = core + outline + .5f;
            for (int y = (int) (cy - edge); y < cy + edge; y++) {
                float dy = Math.abs(y + .5f - cy);
                float distance = line ? dy : (float) Math.sqrt(dx * dx + dy * dy);
                if (distance >= edge) continue;
                float white = Math.clamp(core + .5f - distance, 0f, 1f);
                int alpha = Math.round((line ? 230 : 255) * Math.min(1, edge - distance));
                int color = alpha << 24 | Math.round(16 + 239 * white) * 0x010101;
                float left = x / scale, right = (x + 1) / scale;
                float top = y / scale, bottom = (y + 1) / scale;
                vertices.addVertex(pose, left, top, 0).setColor(color);
                vertices.addVertex(pose, left, bottom, 0).setColor(color);
                vertices.addVertex(pose, right, bottom, 0).setColor(color);
                vertices.addVertex(pose, right, top, 0).setColor(color);
            }
        }
        gui.flush();
    }
}
