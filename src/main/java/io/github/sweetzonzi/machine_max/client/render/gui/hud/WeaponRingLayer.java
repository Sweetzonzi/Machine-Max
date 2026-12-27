package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Axis;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection.Slot;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL14;

import java.util.ArrayList;
import java.util.List;

import static io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponReticles.TUBE_SIZE;

/** 客户端每帧的指向环。槽位和对准状态分别合并，亮度与管数无关。 */
final class WeaponRingLayer {
    private static final Slot[] SLOTS = Slot.values();
    /** 包括短刻的最大半边长，单位为 GUI 像素。 */
    private static final int EXTENT = 5;
    /** 相交轮廓共用的局部颜色缓冲，单位为物理像素。 */
    private static final int TILE = 128;

    /** 圆心用 GUI 像素表示，低四位分别记录所属槽和已对准槽。 */
    record Ring(float x, float y, int slots, int aimedSlots) {}

    final List<Ring> rings = new ArrayList<>();
    private int activeSlots;
    private boolean overlaps;
    private final IntOpenHashSet tiles = new IntOpenHashSet();
    private @Nullable TextureTarget mask;

    /**
     * 客户端主线程开始新帧，清掉上一帧的投影和有效槽位。
     */
    void clear() {
        rings.clear();
        activeSlots = 0;
        overlaps = false;
    }

    /**
     * 客户端主线程记录一管的实际投影。同心环保留所有槽的标记，部分相交交给像素覆盖处理。
     *
     * @param slots 该管所属槽的位掩码，低四位对应第 1 至 4 槽
     * @param aimed 该管是否达到本站的显示容差
     * @param offset 相对屏幕中心的 GUI 像素偏移，无法投影时为空
     * @param width 画面宽度，单位为 GUI 像素
     * @param height 画面高度，单位为 GUI 像素
     */
    void add(int slots, boolean aimed, float @Nullable [] offset, int width, int height) {
        activeSlots |= slots;
        if (offset == null) return;
        float x = width * .5f + offset[0];
        float y = height * .5f + offset[1];
        if (x < 3 || y < 3 || x > width - 3 || y > height - 3) return;
        int bright = aimed ? slots : 0;
        for (int i = 0; i < rings.size(); i++) {
            Ring ring = rings.get(i);
            if (ring.x == x && ring.y == y) {
                rings.set(i, new Ring(x, y, slots | ring.slots, bright | ring.aimedSlots));
                return;
            }
            if (Math.abs(ring.x - x) < 2 * EXTENT && Math.abs(ring.y - y) < 2 * EXTENT) overlaps = true;
        }
        rings.add(new Ring(x, y, slots, bright));
    }

    /**
     * 客户端主线程选取本层需要显示的槽位短刻。
     *
     * @param ring 本帧投影后的指向环
     * @param highlight 为真时只取对准槽，普通层取全部所属槽
     * @return 要画的短刻位掩码，只有一个有效槽时为零
     */
    int ticks(Ring ring, boolean highlight) {
        if (Integer.bitCount(activeSlots) < 2) return 0;
        return highlight ? ring.aimedSlots : ring.slots;
    }

    /**
     * 客户端主线程按横线中轴上的采样点为指向环留白。多槽时留白半径包含短刻。
     *
     * @param x 采样点距画面左侧的 GUI 像素数
     * @param y 采样点距画面上侧的 GUI 像素数
     * @return 采样点是否位于任一可见环的留白区内
     */
    boolean coversBar(float x, float y) {
        float radius = Integer.bitCount(activeSlots) > 1 ? EXTENT : TUBE_SIZE * .5f;
        for (int i = 0; i < rings.size(); i++) {
            Ring ring = rings.get(i);
            float dx = ring.x - x, dy = ring.y - y;
            if (dx * dx + dy * dy < radius * radius) return true;
        }
        return false;
    }

    /**
     * 客户端主线程绘制普通层及对准层。单管、严格同心或彼此分离时直接画到 GUI。
     * 轮廓可能相交时只处理覆盖到的小块，跨块图元按同一物理像素网格裁剪。
     *
     * @param gui 本帧 GUI 绘制上下文
     */
    void draw(GuiGraphics gui) {
        if (rings.isEmpty()) return;
        var mc = Minecraft.getInstance();
        float scale = (float) mc.getWindow().getGuiScale();
        boolean highlight = false;
        for (Ring ring : rings) highlight |= ring.aimedSlots != 0;
        RenderSystem.defaultBlendFunc();
        try {
            if (!overlaps) {
                drawSymbols(gui, scale, false);
                if (highlight) drawSymbols(gui, scale, true);
                return;
            }
            gui.flush();
            if (mask == null) {
                mask = new TextureTarget(TILE, TILE, false, Minecraft.ON_OSX);
                mask.setClearColor(0, 0, 0, 0);
            }
            tiles.clear();
            int columns = (mc.getMainRenderTarget().viewWidth + TILE - 1) / TILE + 1;
            for (Ring ring : rings) {
                int left = (int) ((ring.x - EXTENT) * scale) / TILE;
                int top = (int) ((ring.y - EXTENT) * scale) / TILE;
                for (int row = top; row <= (ring.y + EXTENT) * scale / TILE; row++) {
                    for (int col = left; col <= (ring.x + EXTENT) * scale / TILE; col++) {
                        tiles.add(row * columns + col);
                    }
                }
            }
            for (int tile : tiles) {
                int x = tile % columns * TILE;
                int y = tile / columns * TILE;
                drawTile(gui, scale, x, y, false);
                if (highlight) drawTile(gui, scale, x, y, true);
            }
        } finally {
            RenderSystem.disableBlend();
        }
    }

    /**
     * 客户端主线程把本层各管的覆盖率逐像素取最大值，再向画面合成一次。
     * 仅平移视口，保留主相机的亚像素位置，结束时恢复主屏与普通混合方程。
     *
     * @param gui 本帧 GUI 绘制上下文
     * @param scale 每 GUI 像素对应的物理像素数，大于零
     * @param x 小块左边到屏幕左边的物理像素数
     * @param y 小块顶边到屏幕顶边的物理像素数
     * @param highlight 为真时仅绘制已对准的管及其短刻
     */
    private void drawTile(GuiGraphics gui, float scale, int x, int y, boolean highlight) {
        var screen = Minecraft.getInstance().getMainRenderTarget();
        try {
            mask.clear(Minecraft.ON_OSX);
            mask.bindWrite(false);
            RenderSystem.viewport(-x, TILE + y - screen.viewHeight, screen.viewWidth, screen.viewHeight);
            RenderSystem.blendEquation(GL14.GL_MAX);
            drawSymbols(gui, scale, highlight);
        } finally {
            RenderSystem.blendEquation(GL14.GL_FUNC_ADD);
            screen.bindWrite(true);
        }
        RenderSystem.enableBlend();
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, mask.getColorTextureId());
        float left = x / scale, right = (x + TILE) / scale, top = y / scale, bottom = (y + TILE) / scale;
        var pose = gui.pose().last().pose();
        var quad = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        quad.addVertex(pose, left, top, 0).setUv(0, 1);
        quad.addVertex(pose, left, bottom, 0).setUv(0, 0);
        quad.addVertex(pose, right, bottom, 0).setUv(1, 0);
        quad.addVertex(pose, right, top, 0).setUv(1, 1);
        BufferUploader.drawWithShader(quad.buildOrThrow());
    }

    /**
     * 客户端主线程按原贴图绘制环。短刻距圆心 3.38 至 4.70 GUI 像素，线宽至少一个物理像素。
     *
     * @param gui 本帧 GUI 绘制上下文
     * @param scale 每 GUI 像素对应的物理像素数，大于零
     * @param highlight 为真时仅绘制已对准的管及其短刻
     */
    private void drawSymbols(GuiGraphics gui, float scale, boolean highlight) {
        var pose = gui.pose();
        RenderSystem.enableBlend();
        for (Ring ring : rings) {
            if (highlight && ring.aimedSlots == 0) continue;
            pose.pushPose();
            pose.translate(ring.x, ring.y, 0);
            gui.blit(WeaponReticles.AIM_RING, -4, -4, 0, 0, TUBE_SIZE, TUBE_SIZE, TUBE_SIZE, TUBE_SIZE);
            pose.popPose();
        }
        for (Ring ring : rings) {
            int slots = ticks(ring, highlight);
            if (slots == 0) continue;
            for (Slot slot : SLOTS) {
                if ((slots & (1 << slot.index())) == 0) continue;
                float degrees = switch (slot) {
                    case WEAPON_1 -> 0;
                    case WEAPON_2 -> 180;
                    case WEAPON_3 -> -135;
                    case WEAPON_4 -> -45;
                };
                pose.pushPose();
                pose.translate(ring.x, ring.y, 0);
                pose.mulPose(Axis.ZP.rotationDegrees(degrees));
                pose.scale(.01f, Math.max(.61f, 1f / scale) * .5f, 1);
                gui.fill(338, -1, 470, 1, 0x80FFFFFF);
                pose.popPose();
            }
        }
    }

    /**
     * 客户端主线程在退出操控时释放本机位使用的局部颜色缓冲。
     */
    void release() {
        if (mask != null) {
            mask.destroyBuffers();
            mask = null;
        }
    }
}
