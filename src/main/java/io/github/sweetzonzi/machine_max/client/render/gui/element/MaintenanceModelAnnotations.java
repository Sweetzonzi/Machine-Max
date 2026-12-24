package io.github.sweetzonzi.machine_max.client.render.gui.element;

import cn.solarmoon.spark_core.animation.model.origin.OVertex;
import com.mojang.blaze3d.vertex.PoseStack;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.parser.Color;
import com.sighs.apricityui.render.FontDrawer;
import com.sighs.apricityui.render.Graph;
import com.sighs.apricityui.style.Text;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 在维护预览的车体上叠加零件、子系统的名称、耐久和引线。
 * 子系统引线指向受损箱；没有受损箱时仍展示名称和耐久，不拿交互区代替。
 * 绘制和耐久格式化均在客户端渲染线程执行。
 */
final class MaintenanceModelAnnotations {
    private static final int PART = 0xFFCDD4D7;
    private static final int HITBOX = 0xFFABE1ED;
    private static final float INSET = 5f;
    private static final DecimalFormat DURABILITY = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.ROOT));

    private MaintenanceModelAnnotations() {}

    /**
     * 在客户端渲染线程绘制当前子系统及其宿主的标注。预览空间不足时跳过；没有可用锚点时仅绘制文字和水平线。
     *
     * @param pose 当前界面的绘制位姿栈
     * @param projection 从世界空间到界面空间的投影矩阵，与车体预览共用
     * @param target 维护页当前选中的子系统
     * @param partialTick 当前帧在相邻客户端 tick 间的插值比例
     * @param x 预览左边界，单位为逻辑像素
     * @param y 预览上边界，单位为逻辑像素
     * @param width 预览宽度，单位为逻辑像素
     * @param height 预览高度，单位为逻辑像素
     */
    static void draw(PoseStack pose, Matrix4f projection, AbstractSubsystem target,
                     float partialTick, float x, float y, float width, float height) {
        if (width < 40f || height < 54f) return;
        SubPart host = target.getSubPart();
        Matrix4f gui = pose.last().pose();
        var part = host.getPart();
        Vector3f partAnchor = projection.transformPosition(host.getWorldPositionMatrix(partialTick).getTranslation(new Vector3f()));
        float best = Float.NEGATIVE_INFINITY;
        // 零件引线优先指向靠近左下标签的结构受损箱；没有可用结构箱时，沿用宿主原点。
        for (HitBox box : part.allHitBoxes()) {
            if (box.getSubsystem() != null) continue;
            Vector3f point = projectCenter(box, projection, partialTick);
            float score = point.y - 0.45f * point.x;
            if (point.isFinite() && score > best) {
                best = score;
                partAnchor = point;
            }
        }

        // 关联箱可以分布在所属 Part 的多个子零件上；中心与线框都按各自几何所属子零件的位姿取。
        var hitboxAnchors = new ArrayList<Vector3f>();
        for (HitBox box : part.findHitBoxes(target)) {
            Vector3f point = projectCenter(box, projection, partialTick);
            if (point.isFinite()) hitboxAnchors.add(point);
            drawHitboxOutline(gui, projection, box.getSubPart(), box, partialTick);
        }
        // 宿主 SubPart 的耐久接口按定义返回独立或共享耐久，这里只读取一组数值。
        drawCallout(pose, partAnchor.isFinite() ? List.of(partAnchor) : List.of(),
                MMLanguageRegistry.GUI_AI_RELATIONS_LOCATOR_PART.component(Component.translatable(part.name)).getString(),
                durability(host.getDurability(), host.getMaxDurability()), PART, false, x, y, width, height);
        drawCallout(pose, hitboxAnchors,
                MMLanguageRegistry.GUI_AI_RELATIONS_LOCATOR_SUBSYSTEM.component(Component.translatable(target.getName())).getString(),
                durability(target.getDurability(), target.getMaxDurability()), HITBOX, true, x, y, width, height);
    }

    /**
     * 在客户端渲染线程将绝对耐久格式化为「当前值 / 上限」，最多保留两位小数。
     *
     * @param current 当前耐久值
     * @param max 耐久上限
     * @return 耐久读数；任一数值非有限时返回空字符串
     */
    private static String durability(float current, float max) {
        return Float.isFinite(current) && Float.isFinite(max) ? DURABILITY.format(current) + " / " + DURABILITY.format(max) : "";
    }

    /**
     * 在客户端渲染线程将插值后的受损箱中心投影为引线锚点。
     *
     * @param box 提供世界坐标的受损箱
     * @param projection 从世界空间到 AUI 文档空间的投影矩阵
     * @param partialTick 当前帧在相邻客户端 tick 间的插值比例
     * @return 投影坐标，横纵分量以 AUI 布局像素计；调用方应跳过非有限坐标
     */
    private static Vector3f projectCenter(HitBox box, Matrix4f projection, float partialTick) {
        var point = box.point(partialTick);
        return projection.transformPosition((float) point.x, (float) point.y, (float) point.z, new Vector3f());
    }

    /**
     * 在客户端渲染线程沿受损箱骨骼的立方体边缘绘制线框，不受车壳深度遮挡。
     * 缺少模型或立方体骨骼时只略过线框，引线锚点独立取自受损箱中心。
     *
     * @param gui 文档坐标到 GUI 绘制坐标的变换矩阵
     * @param projection 从世界空间到 AUI 文档空间的投影矩阵
     * @param host 持有受损箱和对应骨骼的子零件
     * @param box 提供骨骼键的受损箱
     * @param partialTick 当前帧在相邻客户端 tick 间的插值比例
     */
    private static void drawHitboxOutline(Matrix4f gui, Matrix4f projection, SubPart host, HitBox box, float partialTick) {
        drawHitboxOutline(gui, projection, host, box, partialTick, 0xB0ABE1ED);
    }

    static void drawHitboxOutline(Matrix4f gui, Matrix4f projection, SubPart host, HitBox box,
                                  float partialTick, int color) {
        var model = host.getPart().getModelController().getModel();
        var bone = host.getBones().get(box.getHitBoxKey());
        if (model == null || bone == null || bone.getCubes().isEmpty()) return;
        var bonePose = model.getPose().getBonePose(bone.getName());
        var projectedBone = new Matrix4f(projection).mul(host.getRenderWorldPositionMatrix(partialTick))
                .mul(bonePose.getSpaceBoneMatrix(partialTick));
        for (var cube : bone.getCubes()) {
            var vertices = cube.getVertices();
            OVertex[] corners = {vertices.getBottomLeftBack(), vertices.getBottomRightBack(),
                    vertices.getTopLeftBack(), vertices.getTopRightBack(), vertices.getBottomLeftFront(),
                    vertices.getBottomRightFront(), vertices.getTopLeftFront(), vertices.getTopRightFront()};
            var projectedCube = new Matrix4f(projectedBone).mul(cube.buildLocalTransformMatrix());
            var points = new Vector3f[corners.length];
            for (int i = 0; i < corners.length; i++) {
                var vertex = corners[i];
                points[i] = projectedCube.transformPosition(vertex.getX(), vertex.getY(), vertex.getZ(), new Vector3f());
            }
            // 顶点下标的三个位分别表示三条轴的两端；只翻转为 0 的位，每条边恰好绘制一次。
            for (int i = 0; i < points.length; i++) {
                for (int axis = 1; axis <= 4; axis <<= 1) {
                    if ((i & axis) != 0) continue;
                    var a = points[i];
                    var b = points[i | axis];
                    if (a.isFinite() && b.isFinite()) line(gui, a.x, a.y, b.x, b.y, color);
                }
            }
        }
    }

    /**
     * 在客户端渲染线程绘制一处标注。名称在水平线上方，耐久读数在下方；多个锚点共用同一个折点。
     *
     * @param pose 当前 AUI 绘制位姿栈
     * @param anchors 有限的文档坐标锚点；为空时不画斜引线和锚点标记
     * @param name 本地化后的标注名称
     * @param durability 格式化后的耐久读数，空字符串表示无有效读数
     * @param color 文字和引线的 ARGB 颜色
     * @param right 为真时标注位于右上，否则位于左下
     * @param x 预览左边界，单位为 AUI 布局像素
     * @param y 预览上边界，单位为 AUI 布局像素
     * @param width 预览宽度，单位为 AUI 布局像素
     * @param height 预览高度，单位为 AUI 布局像素
     */
    private static void drawCallout(PoseStack pose, List<Vector3f> anchors, String name, String durability, int color, boolean right,
                                    float x, float y, float width, float height) {
        float maxWidth = width - 2f * INSET - 10f;
        Text label = fitLabel(name, 9, color, maxWidth);
        Text value = fitLabel(durability, 8, color, maxWidth);
        float textWidth = (float) Text.measureText(label);
        float valueWidth = (float) Text.measureText(value);
        float ruleWidth = Math.max(textWidth, valueWidth) + 4f;
        float ruleY = right ? y + 17f : y + height - 17f;
        float left = right ? x + width - INSET - ruleWidth : x + INSET;
        float endX = left + ruleWidth;
        float elbow = right ? Math.max(x + INSET, left - 9f) : Math.min(x + width - INSET, endX + 9f);
        Matrix4f gui = pose.last().pose();
        // 模型缩放后锚点可能超出预览，将引线端点留在视口内。
        for (var anchor : anchors) {
            float px = Math.clamp(anchor.x, x + INSET, x + width - INSET);
            float py = Math.clamp(anchor.y, y + INSET, y + height - INSET);
            line(gui, px, py, elbow, ruleY, color);
            Graph.drawDiamond(gui, px, py, 3.4f, color);
        }
        line(gui, anchors.isEmpty() ? left : Math.min(left, elbow), ruleY,
                anchors.isEmpty() ? endX : Math.max(endX, elbow), ruleY, color);
        FontDrawer.drawFont(pose, label, new Position(right ? endX - 2f - textWidth : left + 2f, ruleY - 11f));
        if (!durability.isEmpty()) {
            FontDrawer.drawFont(pose, value, new Position(right ? endX - 2f - valueWidth : left + 2f, ruleY + 2f));
        }
    }

    /**
     * 在客户端渲染线程按 AUI 实测字宽缩短标签，为引线留出空间。
     *
     * @param content 待绘制的文字
     * @param size 字号，单位为 AUI 布局像素
     * @param color 文字的 ARGB 颜色
     * @param maxWidth 可用宽度，单位为 AUI 布局像素
     * @return 可绘制的文字；超宽时按 Unicode 码点截短并加省略号，极窄时只保留省略号
     */
    private static Text fitLabel(String content, int size, int color, float maxWidth) {
        Text text = new Text();
        text.fontSize = size;
        text.lineHeight = size + 1;
        text.color = new Color(color);
        text.content = content;
        int end = content.length();
        while (end > 0 && Text.measureText(text) > maxWidth) {
            end = content.offsetByCodePoints(end, -1);
            text.content = content.substring(0, end) + "…";
        }
        return text;
    }

    /**
     * 在客户端渲染线程以旋转的细矩形连接两点；长度不足半个布局像素时不绘制。
     *
     * @param gui 文档坐标到 GUI 绘制坐标的变换矩阵
     * @param x0 起点横坐标，单位为 AUI 布局像素
     * @param y0 起点纵坐标，单位为 AUI 布局像素
     * @param x1 终点横坐标，单位为 AUI 布局像素
     * @param y1 终点纵坐标，单位为 AUI 布局像素
     * @param color 线段的 ARGB 颜色
     */
    static void line(Matrix4f gui, float x0, float y0, float x1, float y1, int color) {
        line(gui, x0, y0, x1, y1, 0.5f, color);
    }

    static void line(Matrix4f gui, float x0, float y0, float x1, float y1, float halfWidth, int color) {
        float dx = x1 - x0;
        float dy = y1 - y0;
        float length = (float) Math.hypot(dx, dy);
        if (length < 0.5f) return;
        var aligned = new Matrix4f(gui).translate(x0, y0, 0f).rotateZ((float) Math.atan2(dy, dx));
        Graph.drawFillRect(aligned, 0f, -halfWidth, length, halfWidth, color);
    }
}
