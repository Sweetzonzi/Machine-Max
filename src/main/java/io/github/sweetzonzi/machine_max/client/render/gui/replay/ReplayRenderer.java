package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.fbo.OffscreenFbo;
import io.github.sweetzonzi.machine_max.client.render.MMRenderTypes;
import io.github.sweetzonzi.machine_max.client.render.gui.XrayOutline;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.util.Easing;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

/**
 * 客户端渲染线程的正交剖视图。固定尺寸独立颜色、深度缓冲，按外壳、内构、弹道分层绘制，
 * 不复用世界渲染器、动态模型控制器或正在播放的世界特效。
 */
final class ReplayRenderer implements AutoCloseable {
    static final int W = 192, H = 112;
    private static final int PIXEL_W = W * 3, PIXEL_H = H * 3;
    private static final int LABEL_RED = 0xffff7466;
    private static final int WHITE = 0xfff4f4f2;
    private static final int INK = 0xff171717;
    private static final int OUTLINE = 0x1ff5f5f5;
    private static final int CREW_EDGE = 0x8fe3f0;
    private static final int FRAME = 0xb8ffffff;
    private static final int AMBER = 0xffffbd58;
    private static final int RED = 0xffff5542;
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f model = new Matrix4f();
    private final Vector3f a = new Vector3f(), b = new Vector3f(), c = new Vector3f(), d = new Vector3f();
    private final Vector3f normal = new Vector3f(), edge = new Vector3f();
    private BufferBuilder batch;
    private OffscreenFbo fbo;
    private OffscreenFbo outlineMask;
    private final Int2IntOpenHashMap partIds = new Int2IntOpenHashMap();

    /**
     * 渲染线程绘制回放并恢复主目标及 GUI 变换。
     *
     * @param gui GUI 绘图上下文
     * @param scene 前景组
     * @param time 当前回放时刻
     */
    void render(GuiGraphics gui, ReplayScene scene, float time) {
        gui.flush();
        if (fbo == null) fbo = OffscreenFbo.fixed(
                ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "hit_replay"), PIXEL_W, PIXEL_H);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean mask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        int texture = RenderSystem.getShaderTexture(0);
        var previousShader = RenderSystem.getShader();
        var tint = RenderSystem.getShaderColor().clone();
        try {
            compose(scene, time);
            int width = Math.min(W, Math.max(100, gui.guiWidth() * 3 / 10));
            int height = width * H / W;
            // 快切的载具预览占据右侧，长炮管会延伸到右上角。
            float x = WeaponSelectorOverlay.isOpen() ? (gui.guiWidth() - width) / 2 : gui.guiWidth() - width - 9;
            float y = 12;
            float fade = Math.clamp((scene.last + ReplayScene.HOLD - time) / 5f, 0f, 1f);
            RenderSystem.setShaderColor(1, 1, 1, fade);
            RenderSystem.setShaderTexture(0, fbo.getColorTextureId());
            RenderSystem.setShader(GameRenderer::getPositionTexShader);
            blit(gui.pose().last().pose(), x, y, width, height);
            drawLabelText(gui, scene.labels, x, y, width, height, fade);
        } finally {
            RenderSystem.setShaderTexture(0, texture);
            RenderSystem.setShader(() -> previousShader);
            RenderSystem.setShaderColor(tint[0], tint[1], tint[2], tint[3]);
            RenderSystem.depthFunc(depthFunc);
            RenderSystem.depthMask(mask);
            if (depth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
            if (cull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            if (blend) RenderSystem.enableBlend(); else RenderSystem.disableBlend();
        }
    }

    /**
     * 渲染线程把当前着色器绑定的离屏纹理贴到左上角为原点的矩形。
     *
     * @param pose 目标坐标变换
     * @param x 左边界，单位为目标画布逻辑像素
     * @param y 上边界，单位为目标画布逻辑像素
     * @param width 矩形宽度，单位为逻辑像素
     * @param height 矩形高度，单位为逻辑像素
     */
    private static void blit(Matrix4f pose, float x, float y, int width, int height) {
        var quad = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        quad.addVertex(pose, x, y + height, 0).setUv(0, 0);
        quad.addVertex(pose, x + width, y + height, 0).setUv(1, 0);
        quad.addVertex(pose, x + width, y, 0).setUv(1, 1);
        quad.addVertex(pose, x, y, 0).setUv(0, 1);
        BufferUploader.drawWithShader(quad.buildOrThrow());
    }

    /**
     * 渲染线程先填满不透明底色，后续图层只混合 RGB。默认混合会把线条的源 alpha 写到
     * 目标 alpha 上，二次合成时低透明度网格会透出主世界。窗口淡出只在最终贴图时应用。
     *
     * @param scene 前景组
     * @param time 当前回放时刻
     */
    private void compose(ReplayScene scene, float time) {
        RenderSystem.backupProjectionMatrix();
        var stack = RenderSystem.getModelViewStack();
        stack.pushMatrix();
        try {
            RenderSystem.depthMask(true);
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            fbo.clearSingle();
            fbo.bindWrite();
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, W, H, 0, -4096, 4096),
                    VertexSorting.ORTHOGRAPHIC_Z);
            stack.identity();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setShaderColor(1, 1, 1, 1);
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            RenderSystem.disableCull();
            RenderSystem.disableDepthTest();
            RenderSystem.disableBlend();
            begin();
            rect(0, 0, W, H, 0xff202020);
            flush();
            RenderSystem.colorMask(true, true, true, false);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            frame(scene, time);
            camera(scene, time);
            boolean cutaway = false, cover = false, fading = false;
            for (var target : scene.targets.values()) {
                float exposure = scene.exposure(time, target.revealTick);
                cutaway |= exposure > 0;
                cover |= exposure < 1;
                fading |= exposure > 0 && exposure < 1;
            }
            if (cutaway) {
                // 车体分界线在内构下方，乘员描边在受伤填色上方，弹道和引线最后覆盖。
                bodies(scene, time, Layer.SHELL);
                RenderSystem.enableDepthTest();
                outline(scene, time, false);
                bodies(scene, time, Layer.SYSTEM);
                RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
                bodies(scene, time, Layer.DAMAGE);
                if (crew(scene, time, false)) outline(scene, time, true);
            }
            if (cover) {
                RenderSystem.enableDepthTest();
                if (cutaway) RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
                if (fading) {
                    // 过渡时先确定最前表面，避免半透明外壳叠加背面后发白。
                    RenderSystem.colorMask(false, false, false, false);
                    bodies(scene, time, Layer.COVER);
                    RenderSystem.colorMask(true, true, true, false);
                }
                bodies(scene, time, Layer.COVER);
            }
            RenderSystem.disableDepthTest();
            effects(scene, time);
            scene.labels.update(scene, time, view);
            drawLeaders(scene.labels);
        } finally {
            RenderSystem.colorMask(true, true, true, true);
            fbo.unbindWrite();
            stack.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
        }
    }

    /**
     * 渲染线程固定首次来向，偏转视轴以展示纵深。中心随主车平移，整段共用一组镜头参数。
     *
     * @param scene 前景组
     * @param time 播放时刻
     */
    private void camera(ReplayScene scene, float time) {
        for (var target : scene.targets.values()) for (var body : target.bodies.values()) body.track.sample(time);
        if (scene.direction.lengthSqr() < .5) {
            for (var hit : scene.hits) {
                if (hit.fragment || hit.entry.blast()) continue;
                Vec3 direction = hit.incoming;
                if (direction.lengthSqr() < .5) {
                    // 缺少速度时只用接触面朝向或近战视线构图，镜头保持到本段结束。
                    var entry = hit.entry;
                    direction = new Vec3(entry.dirX(), entry.dirY(), entry.dirZ()).normalize();
                    if (!entry.penetrated()) direction = direction.reverse();
                }
                if (direction.lengthSqr() < .5) continue;
                scene.direction = direction;
                break;
            }
            if (scene.direction.lengthSqr() < .5 && !scene.waves.isEmpty()) {
                scene.direction = scene.origin.subtract(scene.waves.getFirst().point()).normalize();
            }
        }
        if (scene.direction.lengthSqr() < .5 && scene.crewDirection.lengthSqr() > .5) {
            scene.direction = scene.crewDirection;
        }
        Vec3 dir = scene.direction;
        float yaw = (float) Math.atan2(dir.x, -dir.z) + .66f;
        float pitch = (float) Math.clamp(.32 - Math.asin(Math.clamp(dir.y, -1, 1)) * .56, .12, 1.22);
        Vector3f root = scene.targets.values().iterator().next().anchor.track.position;
        view.identity().rotateX(pitch).rotateY(yaw).translate(-root.x, -root.y, -root.z);
        float left = -1.4f, right = 1.4f, bottom = -1, top = 1;
        for (var target : scene.targets.values()) for (var body : target.bodies.values()) {
            if (body.surfaces.isEmpty()) continue;
            model.set(view).translate(body.track.position).rotate(body.track.rotation);
            model.transformAab(body.min, body.max, a, b);
            left = Math.min(left, a.x);
            right = Math.max(right, b.x);
            bottom = Math.min(bottom, a.y);
            top = Math.max(top, b.y);
        }
        for (var target : scene.targets.values()) for (var member : target.crew) {
            if (!member.visible(time)) continue;
            member.sample(time);
            model.set(view).translate(member.pose.position).rotate(member.pose.rotation);
            model.transformAab(member.model.min, member.model.max, a, b);
            left = Math.min(left, a.x);
            right = Math.max(right, b.x);
            bottom = Math.min(bottom, a.y);
            top = Math.max(top, b.y);
        }
        float fit = Math.min(158 / (right - left), 85 / (top - bottom));
        float blend = scene.scale == 0 ? 1 : 1 - (float) Math.exp(-Math.max(0, time - scene.lastFrame) * .7);
        scene.scale += (fit - scene.scale) * blend;
        scene.offsetX += ((left + right) * .5f - scene.offsetX) * blend;
        scene.offsetY += ((bottom + top) * .5f - scene.offsetY) * blend;
        scene.lastFrame = time;
        view.translateLocal(-scene.offsetX, -scene.offsetY, 0)
                .scaleLocal(scene.scale, -scene.scale, scene.scale).translateLocal(W / 2f, H / 2f, 0);
    }

    private enum Layer { SHELL, SYSTEM, DAMAGE, COVER }

    /**
     * 渲染线程在同一张带深度的编号纹理上依次生成车体和乘员轮廓。编号必须无混合、无光照，
     * 合成时按着色器输出的预乘色混合，只写回放颜色。着色器不可用时保留纯色模型。
     *
     * @param scene 前景组
     * @param time 当前回放时刻，单位为 tick
     * @param passengers 为真时绘制固定浅青色乘员轮廓，否则绘制部件耐久轮廓
     */
    private void outline(ReplayScene scene, float time, boolean passengers) {
        var shader = MMRenderTypes.xrayOutlineShader;
        if (shader == null) return;
        if (outlineMask == null) outlineMask = OffscreenFbo.fixed(
                ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "hit_replay_mask"), PIXEL_W, PIXEL_H);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.disableBlend();
        try {
            outlineMask.clearSingle();
            outlineMask.bindWrite();
            if (passengers) {
                crew(scene, time, true);
            } else {
                partMask(scene, time);
            }
        } finally {
            fbo.bindWrite();
            RenderSystem.enableBlend();
            RenderSystem.colorMask(true, true, true, false);
        }
        if (passengers) XrayOutline.configure(shader, PIXEL_W, PIXEL_H, 1f, CREW_EDGE, .97f, .88f, .28f);
        else XrayOutline.configure(shader, PIXEL_W, PIXEL_H, 1f, WHITE, .48f, .26f, .18f);
        int previousTexture = RenderSystem.getShaderTexture(0);
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        try {
            RenderSystem.setShaderTexture(0, outlineMask.getColorTextureId());
            RenderSystem.setShader(() -> shader);
            RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            blit(RenderSystem.getModelViewStack(), 0, 0, W, H);
        } finally {
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            RenderSystem.setShaderTexture(0, previousTexture);
            RenderSystem.depthMask(true);
            RenderSystem.enableDepthTest();
        }
    }

    /**
     * 只给剖视车体的可见表面分配紧凑编号。同一部件的多个刚体共用编号，
     * 非共享耐久的子零件各自保留颜色。空白像素的编号为零。
     *
     * @param scene 前景组
     * @param time 当前回放时刻，单位为 tick
     */
    private void partMask(ReplayScene scene, float time) {
        partIds.clear();
        begin();
        for (var target : scene.targets.values()) {
            if (scene.exposure(time, target.revealTick) <= 0) continue;
            for (var body : target.bodies.values()) {
                if (body.surfaces.isEmpty()) continue;
                int id = partIds.get(body.partRoot);
                if (id == 0) {
                    id = partIds.size() + 1;
                    partIds.put(body.partRoot, id);
                }
                int color = XrayOutline.idColor(id, time >= body.destroyed ? 0 : body.track.healthByte);
                model.set(view).translate(body.track.position).rotate(body.track.rotation);
                for (var surface : body.surfaces) {
                    if (surface.module == null) drawId(surface.vertices, color);
                }
            }
        }
        flush();
    }

    /**
     * 渲染线程向编号纹理提交几何，保持编号和耐久字节的精确值。
     *
     * @param vertices 刚体局部 XYZ 坐标，每四个顶点为一面
     * @param color 由 {@link XrayOutline#idColor} 编码的不透明色
     */
    private void drawId(float[] vertices, int color) {
        for (int i = 0; i < vertices.length; i += 3) {
            batch.addVertex(model, vertices[i], vertices[i + 1], vertices[i + 2]).setColor(color);
        }
    }

    /**
     * 渲染线程使用同一时刻的所有子零件矩阵，内构与受损件分层进行深度测试。
     *
     * @param scene 前景组
     * @param time 播放时刻
     * @param layer 本次绘制的几何层
     */
    private void bodies(ReplayScene scene, float time, Layer layer) {
        begin();
        for (var target : scene.targets.values()) {
            float exposure = scene.exposure(time, target.revealTick);
            if (layer == Layer.COVER ? exposure >= 1 : exposure <= 0) continue;
            for (var body : target.bodies.values()) {
                model.set(view).translate(body.track.position).rotate(body.track.rotation);
                boolean broken = time >= body.destroyed;
                for (var surface : body.surfaces) {
                    var module = surface.module;
                    int color;
                    if (module == null) {
                        if (layer != Layer.COVER && layer != Layer.SHELL) continue;
                        boolean destroyed = broken || time >= target.destroyed;
                        color = layer == Layer.COVER ? alpha(destroyed ? 0xff857170 : WHITE, 1 - exposure)
                                : destroyed ? 0x34857170 : OUTLINE;
                    } else {
                        boolean damaged = broken || time >= module.damaged || time >= module.disabled;
                        if (layer != (damaged ? Layer.DAMAGE : Layer.SYSTEM)) continue;
                        color = broken ? ReplayDamage.DESTROYED : module.color(time);
                        if (time >= module.disabled) {
                            float age = scene.elapsed(time, module.disabled);
                            if (age < 5) color = Easing.lerpColor(0xffffc2a4, color, age / 5);
                        }
                    }
                    drawQuads(surface.vertices, color);
                }
            }
        }
        flush();
    }

    /**
     * 渲染线程绘制背景、刻度及尾段剩余时间。
     *
     * @param scene 前景组
     * @param time 当前播放时刻
     */
    private void frame(ReplayScene scene, float time) {
        begin();
        for (int x = 16; x < W; x += 16) rect(x, 1, x + .32f, H - 1, 0x13ffffff);
        for (int y = 8; y < H; y += 16) rect(1, y, W - 1, y + .32f, 0x13ffffff);
        for (int x : new int[]{1, W - 1}) for (int y : new int[]{1, H - 1}) {
            line(x, y, x + (x == 1 ? 8 : -8), y, .8f, FRAME);
            line(x, y, x, y + (y == 1 ? 6 : -6), .8f, FRAME);
        }
        rect(8, H - 5, W - 8, H - 4, 0x38ffffff);
        rect(8, H - 5, 8 + (W - 16) * Math.clamp((scene.last + ReplayScene.HOLD - time) / ReplayScene.HOLD, 0f, 1f),
                H - 4, 0xafffffff);
        flush();
    }

    /**
     * 渲染线程在车体与乘员上方绘制名义爆炸波、真实折点、破片与贴体标识。
     *
     * @param scene 前景组
     * @param time 当前播放时刻
     */
    private void effects(ReplayScene scene, float time) {
        begin();
        for (var wave : scene.waves) {
            float age = time - wave.tick();
            if (age < 0) continue;
            float fade = Math.clamp(1 - (age - wave.radius() / wave.speed()) / 7, 0f, 1f);
            float radius = Math.min(wave.radius(), age * wave.speed()) * scene.scale;
            Vector3f center = project(scene, wave.point());
            int color = wave.secondary() ? 0xffff713b : WHITE;
            ring(center.x, center.y, radius, radius, 1, alpha(color, fade * .9f));
            ring(center.x, center.y, radius, radius * .34f, .6f, alpha(color, fade * .55f));
            ring(center.x, center.y, radius * .34f, radius, .6f, alpha(color, fade * .55f));
            ring(center.x, center.y, radius * .94f, radius * .94f, radius * .12f, alpha(color, fade * .09f));
        }
        for (var fragment : scene.fragments) {
            float age = time - fragment.tick();
            if (age < 0 || age > 12 || time < fragment.target().revealTick) continue;
            var from = project(scene, fragment.start());
            var to = project(scene, fragment.end());
            from.lerp(to, Math.min(1, age), a);
            line(from.x, from.y, a.x, a.y, .52f, alpha(AMBER, .65f * (1 - age / 12)));
        }
        for (var hit : scene.hits) {
            float age = time - hit.tick;
            if (age < -3 || age > 16 || hit.fragment && time < hit.target.revealTick) continue;
            float opacity = Math.clamp((16 - age) / 7, 0f, 1f);
            Vector3f point = project(scene, hit.point);
            if (!hit.entry.blast() && (hit.previous != null || !hit.fragment && hit.incoming.lengthSqr() > .5)) {
                Vector3f from = project(scene, hit.previous != null ? hit.previous : hit.point.subtract(hit.incoming.scale(9)));
                float progress = hit.previous == null ? Math.clamp(1 + age / 3, 0f, 1f) : Math.clamp(age * 2, 0f, 1f);
                from.lerp(point, progress, a);
                int color = hit.fragment ? AMBER : 0xffffefb6;
                if (!hit.fragment) line(from.x, from.y, a.x, a.y, 2.5f, alpha(AMBER, .24f * opacity));
                line(from.x, from.y, a.x, a.y, hit.fragment ? .48f : .85f, alpha(color, hit.fragment ? opacity * .6f : opacity));
                if (age < 0 && hit.previous == null && !hit.fragment) rect(a.x - 1, a.y - 1, a.x + 1, a.y + 1, color);
            }
            if (age < 0) continue;
            if (hit.entry.ricochet() && !hit.fragment && hit.outgoing.lengthSqr() > .5) {
                var end = project(scene, hit.point.add(hit.outgoing.scale(Math.min(6, age * 3))));
                line(point.x, point.y, end.x, end.y, .9f, alpha(WHITE, opacity));
            }
            int color = switch (hit.entry.feedback()) {
                case DAMAGED -> AMBER;
                case DISABLED -> RED;
                default -> hit.entry.penetrated() ? 0xfffff3cb : WHITE;
            };
            hit.body.track.rotation.transform(hit.local, a).add(hit.body.track.position).mulPosition(view);
            boolean minor = hit.fragment || hit.entry.blast();
            // 白色标记在实心车体的亮面上也需要清晰的轮廓。
            if (!minor && age < 9) {
                float r = 2.7f + Math.min(1, age * .2f) * 2.5f;
                float strength = Math.min(1, (9 - age) / 5);
                ring(a.x, a.y, r + .5f, r + .5f, 1.8f, alpha(INK, .85f * strength));
                ring(a.x, a.y, r, r, .8f, alpha(color, strength));
            }
            float size = minor ? .72f : 1.15f;
            float border = size + (minor ? .4f : .75f);
            rect(a.x - border, a.y - border, a.x + border, a.y + border, alpha(INK, .9f * opacity));
            rect(a.x - size, a.y - size, a.x + size, a.y + size, alpha(color, opacity));
        }
        for (Vec3 extra : scene.extra.values()) {
            var p = project(scene, extra);
            float x = Math.clamp(p.x, 6, W - 6), y = Math.clamp(p.y, 6, H - 8);
            ring(x, y, 3, 3, .8f, AMBER);
            rect(x - .6f, y - .6f, x + .6f, y + .6f, AMBER);
        }
        flush();
    }

    /**
     * 渲染线程按当前四边形的法线施加与车体一致的固定方向光。
     *
     * @param color ARGB 底色
     * @return 着色结果，退化面返回零
     */
    private int shade(int color) {
        b.sub(a, normal).cross(d.sub(a, edge));
        if (normal.lengthSquared() < 1e-10f) return 0;
        normal.normalize();
        float light = .52f + .48f * Math.abs(normal.y * .81f + normal.x * .44f - normal.z * .38f);
        return (color & 0xff000000) | (int) (((color >> 16) & 255) * light) << 16
                | (int) (((color >> 8) & 255) * light) << 8 | (int) ((color & 255) * light);
    }

    /**
     * 渲染线程按相同顺序绘制乘员填色和轮廓编号。两层各自测试深度，
     * 防止座椅或其他乘员完全遮挡受伤目标。
     *
     * @param scene 前景组
     * @param time 当前回放时刻，单位为 tick
     * @param mask 为真时写编号纹理，否则绘制模型
     * @return 两层中是否存在可见乘员，空场景跳过描边
     */
    private boolean crew(ReplayScene scene, float time, boolean mask) {
        boolean healthy = crewLayer(scene, time, false, mask);
        boolean hurt = crewLayer(scene, time, true, mask);
        return healthy || hurt;
    }

    /**
     * 仅提交指定伤情层，编号按整组分配，受击换层时保持唯一。
     *
     * @param scene 前景组
     * @param time 当前回放时刻
     * @param hurt 本层绘制受击乘员，为假时绘制其余乘员
     * @param mask 为真时写编号纹理，否则按方向光和伤情填色
     * @return 本层是否提交了可见乘员
     */
    private boolean crewLayer(ReplayScene scene, float time, boolean hurt, boolean mask) {
        boolean started = false;
        int id = 0;
        for (var target : scene.targets.values()) {
            float exposure = scene.exposure(time, target.revealTick);
            if (exposure <= 0) continue;
            for (var member : target.crew) {
                ++id;
                if (!member.visible(time) || (time >= member.tick()) != hurt) continue;
                if (!started) {
                    RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
                    begin();
                    started = true;
                }
                model.set(view).translate(member.pose.position).rotate(member.pose.rotation);
                if (mask) {
                    drawId(member.model.vertices, XrayOutline.idColor(id, 255));
                    continue;
                }
                boolean killed = member.kind() == ReplayLabels.Kind.KILL;
                float flash = hurt ? Math.clamp(1 - scene.elapsed(time, member.tick()) / 5, 0f, 1f) : 0;
                int tint = !hurt ? ReplayDamage.HEALTHY : killed ? Easing.lerpColor(RED, 0xffffa17c, flash)
                        : Easing.lerpColor(AMBER, 0xffffefa3, flash);
                drawQuads(member.model.vertices, alpha(tint, exposure));
            }
        }
        if (started) flush();
        return started;
    }

    /**
     * 渲染线程使用当前模型变换和固定方向光，向同一批次提交车体、内构或乘员的纯色面。
     *
     * @param vertices 刚体局部 XYZ 坐标，每四个顶点为一面
     * @param color 带透明度的底色
     */
    private void drawQuads(float[] vertices, int color) {
        for (int i = 0; i < vertices.length; i += 12) {
            model.transformPosition(vertices[i], vertices[i + 1], vertices[i + 2], a);
            model.transformPosition(vertices[i + 3], vertices[i + 4], vertices[i + 5], b);
            model.transformPosition(vertices[i + 6], vertices[i + 7], vertices[i + 8], c);
            model.transformPosition(vertices[i + 9], vertices[i + 10], vertices[i + 11], d);
            int shaded = shade(color);
            if (shaded == 0) continue;
            batch.addVertex(a).setColor(shaded);
            batch.addVertex(b).setColor(shaded);
            batch.addVertex(c).setColor(shaded);
            batch.addVertex(d).setColor(shaded);
        }
    }

    /**
     * 渲染线程先画引线和标注中心的标记，最后画底板，避免引线穿过文字。
     *
     * @param labels 当前画面的四个标注位置
     */
    private void drawLeaders(ReplayLabels labels) {
        if (!labels.layout(Minecraft.getInstance().font)) return;
        begin();
        for (var slot : labels.slots) {
            if (slot.subject == null) continue;
            float endX = Math.clamp(slot.x + (slot.left ? -14 : 14), slot.leftX + 5, slot.leftX + slot.width - 5);
            float endY = slot.top ? slot.topY + slot.height : slot.topY;
            float elbowY = endY + (slot.top ? 4 : -4);
            float opacity = slot.opacity();
            for (int pass = 0; pass < 2; pass++) {
                float stroke = pass == 0 ? 1.65f : .7f;
                int color = pass == 0 ? alpha(INK, .85f * opacity) : alpha(WHITE, opacity);
                line(slot.x, slot.y, endX, elbowY, stroke, color);
                line(endX, elbowY, endX, endY, stroke, color);
            }
            ring(slot.x, slot.y, 2.8f, 2.8f, 2.8f, alpha(INK, opacity));
            ring(slot.x, slot.y, 2.3f, 2.3f, .85f, alpha(WHITE, opacity));
            rect(slot.x - 1.2f, slot.y - 1.2f, slot.x + 1.2f, slot.y + 1.2f, alpha(slot.kind == ReplayLabels.Kind.HIT ? AMBER : RED, opacity));
        }
        for (var slot : labels.slots) {
            if (slot.subject == null) continue;
            int x = slot.leftX, y = slot.topY;
            rect(x, y, x + slot.width, y + slot.height, alpha(0xff0c0c0c, .95f * slot.opacity()));
            float accent = slot.left ? x : x + slot.width - 1;
            rect(accent, y, accent + 1, y + slot.height, alpha(slot.kind == ReplayLabels.Kind.HIT ? AMBER : RED, slot.opacity()));
        }
        flush();
    }

    /**
     * 渲染线程直接在最终 GUI 的像素密度下绘制字体，使用与底板相同的缩放和淡出。
     *
     * @param gui 当前 GUI 绘图上下文
     * @param labels 当前场景标注
     * @param x 窗口左侧
     * @param y 窗口顶端
     * @param width 窗口宽度
     * @param height 窗口高度
     * @param fade 整窗透明度
     */
    private void drawLabelText(GuiGraphics gui, ReplayLabels labels, float x, float y, int width, int height, float fade) {
        var pose = gui.pose();
        var font = Minecraft.getInstance().font;
        RenderSystem.setShaderColor(1, 1, 1, 1);
        pose.pushPose();
        try {
            pose.translate(x, y, 0);
            pose.scale((float) width / W, (float) height / H, 1);
            for (var slot : labels.slots) {
                if (slot.subject == null) continue;
                float opacity = slot.opacity() * fade;
                // 原版字体把接近零的 alpha 当成未传入透明度。
                if (opacity < .02f) continue;
                int textX = slot.leftX + 4, lastLine = slot.topY + slot.height - 10;
                if (!slot.prefix.isEmpty()) {
                    gui.drawString(font, slot.prefix, textX, slot.topY + 3, alpha(WHITE, opacity), false);
                }
                gui.drawString(font, slot.suffix, textX, lastLine, alpha(WHITE, opacity), false);
                gui.drawString(font, slot.status, slot.statusX, lastLine,
                        alpha(slot.kind == ReplayLabels.Kind.HIT ? AMBER : LABEL_RED, opacity), false);
            }
            gui.flush();
        } finally {
            pose.popPose();
        }
    }

    /**
     * 渲染线程以双精度先消去世界原点。
     *
     * @param scene 场景
     * @param point 世界位置
     * @return 屏幕空间的位置
     */
    private Vector3f project(ReplayScene scene, Vec3 point) {
        return point.subtract(scene.origin).toVector3f().mulPosition(view);
    }

    /**
     * 渲染线程为轨迹与标记设置透明度。
     *
     * @param color 颜色
     * @param opacity 归一化透明度
     * @return ARGB 颜色
     */
    private static int alpha(int color, float opacity) {
        return (color & 0xffffff) | (int) (opacity * 255) << 24;
    }

    /** 渲染线程开始一批纯色面。 */
    private void begin() {
        batch = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
    }

    /** 渲染线程提交非空批次。 */
    private void flush() {
        var mesh = batch.build();
        if (mesh != null) BufferUploader.drawWithShader(mesh);
        batch = null;
    }

    /**
     * 渲染线程绘制椭圆轮廓。
     *
     * @param x 圆心横坐标
     * @param y 圆心纵坐标
     * @param rx 横向半轴
     * @param ry 纵向半轴
     * @param width 线宽
     * @param color ARGB 颜色
     */
    private void ring(float x, float y, float rx, float ry, float width, int color) {
        int count = rx < 5 && ry < 5 ? 12 : 64;
        float innerX = Math.max(0, rx - width * .5f), outerX = rx + width * .5f;
        float innerY = Math.max(0, ry - width * .5f), outerY = ry + width * .5f;
        float px = 1, py = 0;
        for (int i = 1; i <= count; i++) {
            double angle = i * 2 * Math.PI / count;
            float nx = (float) Math.cos(angle), ny = (float) Math.sin(angle);
            batch.addVertex(x + outerX * px, y + outerY * py, 0).setColor(color);
            batch.addVertex(x + outerX * nx, y + outerY * ny, 0).setColor(color);
            batch.addVertex(x + innerX * nx, y + innerY * ny, 0).setColor(color);
            batch.addVertex(x + innerX * px, y + innerY * py, 0).setColor(color);
            px = nx;
            py = ny;
        }
    }

    /**
     * 渲染线程绘制小矩形。
     *
     * @param x 左
     * @param y 上
     * @param u 右
     * @param v 下
     * @param color ARGB 颜色
     */
    private void rect(float x, float y, float u, float v, int color) {
        batch.addVertex(x, y, 0).setColor(color);
        batch.addVertex(u, y, 0).setColor(color);
        batch.addVertex(u, v, 0).setColor(color);
        batch.addVertex(x, v, 0).setColor(color);
    }

    /**
     * 渲染线程使用屏幕空间四边形绘制等宽线段。
     *
     * @param x 起点横坐标
     * @param y 起点纵坐标
     * @param u 终点横坐标
     * @param v 终点纵坐标
     * @param width 线宽
     * @param color ARGB 颜色
     */
    private void line(float x, float y, float u, float v, float width, int color) {
        float len = (float) Math.hypot(u - x, v - y);
        if (len < .001f) return;
        float dx = (v - y) * width / (2 * len), dy = (x - u) * width / (2 * len);
        batch.addVertex(x + dx, y + dy, 0).setColor(color);
        batch.addVertex(u + dx, v + dy, 0).setColor(color);
        batch.addVertex(u - dx, v - dy, 0).setColor(color);
        batch.addVertex(x - dx, y - dy, 0).setColor(color);
    }

    /** 渲染线程在世界卸载或功能关闭时释放纹理。 */
    @Override
    public void close() {
        if (fbo != null) fbo.close();
        if (outlineMask != null) outlineMask.close();
        fbo = null;
        outlineMask = null;
    }
}
