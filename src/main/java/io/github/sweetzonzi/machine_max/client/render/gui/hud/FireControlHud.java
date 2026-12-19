package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.FireControlHudData.Point;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.jetbrains.annotations.Nullable;

/**
 * 客户端主线程上的内建火控标记。与锁定 HUD 使用相同的 AUI 浏览器视口，
 * 复用当前主武器的投影。文档仅在有可见点时创建，由 AUI 在 GUI 后置事件绘制。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class FireControlHud {
    private static final String PAGE = "machine_max/fire_control_hud/fire_control_hud.html";
    /** 对应 .fc 定位盒的半边长，单位为文档像素。 */
    private static final int HALF = 20;
    private static @Nullable Document document;
    private static boolean showing;

    private FireControlHud() {}

    /**
     * 每帧准备一次屏幕坐标，供内建标记和内容包的 weapon 查询共用。
     * 观瞄设备使用活动准星，座位视角使用同一时刻的弹丸和目标双标记。
     *
     * @param event 本帧 GUI 绘制前的事件，提供当前 GUI 尺寸
     */
    @SubscribeEvent
    public static void onRenderGuiPre(RenderGuiEvent.Pre event) {
        GuiGraphics graphics = event.getGuiGraphics();
        FireControlHudData.prepareFrame(graphics);
        var frame = FireControlHudData.currentFrame();
        boolean scope = CameraController.isCameraMode();
        Point target = scope ? null : frame.leadTarget();
        Point shot = scope ? null : frame.leadProjectile();
        Point pipper = scope ? frame.pipper() : null;
        boolean visible = target != null || shot != null || pipper != null
                || frame.impact() != null || frame.solution() != null;
        if (!visible && !showing) return;
        showing = visible;
        if (document == null || document.isDisposed()) {
            if (!visible) return;
            document = ApricityUI.createDocument(PAGE);
            if (document == null || document.isDisposed()) return;
        }

        // 重载资源时 AUI 可重建 DOM。按固定 id 读取当前节点，避免跨重载持有元素。
        Position lock = position(graphics, frame.lockedTarget());
        Position future = position(graphics, target);
        Position projectile = position(graphics, shot);
        Position cursor = position(graphics, pipper);
        Position aim = position(graphics, frame.solution());
        Position hit = position(graphics, frame.impact());
        drawLink(lock, future);
        place("fc-target", future);
        place("fc-shot", projectile);
        place("fc-solution", aim);
        Element sight = place("fc-pipper", cursor);
        if (sight != null && cursor != null) {
            boolean near = close(cursor, lock, 30);
            var classes = sight.getClassList();
            if (near && !classes.contains("fc-near")) classes.add("fc-near");
            if (!near && classes.contains("fc-near")) classes.remove("fc-near");
        }
        // 落点与别的标记重叠时收起下尖角，点心始终在预测位置。
        boolean compact = close(hit, lock, 18) || close(hit, future, 18) || close(hit, projectile, 18)
                || close(hit, cursor, 18) || close(hit, aim, 18);
        place("fc-impact", compact ? null : hit);
        place("fc-pinpoint", compact ? hit : null);
    }

    /**
     * 把相对屏幕中心的 GUI 偏移换算为定位盒中心所在的文档坐标。
     *
     * @param graphics 当前帧 GUI
     * @param point 可见点的 GUI 像素偏移，空值表示无投影
     * @return 文档像素坐标，缺少投影时返回空值
     */
    private static @Nullable Position position(GuiGraphics graphics, @Nullable Point point) {
        return point == null ? null : document.guiToDocumentPosition(new Position(
                graphics.guiWidth() * .5 + point.dx(), graphics.guiHeight() * .5 + point.dy()));
    }

    /**
     * 检查两个定位盒的中心距，用于收起可能盖住其他符号的笔画。
     *
     * @param a 第一个标记中心
     * @param b 第二个标记中心
     * @param radius 距离阈值，单位为文档像素
     * @return 两点都存在且中心距小于阈值时为真
     */
    private static boolean close(@Nullable Position a, @Nullable Position b, double radius) {
        return a != null && b != null && Math.hypot(a.x - b.x, a.y - b.y) < radius;
    }

    /**
     * 虚线表示锁定目标在弹丸飞行期间的预计位移。为红色左右双尖角和未来目标标记留出空间，
     * 可画部分不足 12 个文档像素时隐藏。弹丸标记的位置和可见性不影响连线。
     *
     * @param lock 当前锁定点的投影，缺失时隐藏连线
     * @param future 目标在比较时刻的投影，缺失时隐藏连线
     */
    private static void drawLink(@Nullable Position lock, @Nullable Position future) {
        Element line = document.getElementById("fc-link");
        if (line == null) return;
        if (lock == null || future == null || close(lock, future, 60)) {
            style(line, "display", "none");
            return;
        }
        double dx = future.x - lock.x, dy = future.y - lock.y;
        double width = Math.hypot(dx, dy) - 48;
        style(line, "width", px(width));
        style(line, "left", px((lock.x + future.x - width) / 2));
        style(line, "top", px((lock.y + future.y) / 2 - 1));
        style(line, "transform", "rotate(" + Math.toDegrees(Math.atan2(dy, dx)) + "deg)");
        style(line, "display", "block");
    }

    /**
     * 将固定尺寸的标记居中摆放，缺少对应点时隐藏。
     *
     * @param id 页面内的标记 id
     * @param center 可见中心的文档坐标
     * @return 当前文档中的标记节点，资源缺失时返回空值
     */
    private static @Nullable Element place(String id, @Nullable Position center) {
        Element node = document.getElementById(id);
        if (node == null) return null;
        if (center != null) {
            style(node, "left", px(center.x - HALF));
            style(node, "top", px(center.y - HALF));
        }
        style(node, "display", center == null ? "none" : "block");
        return node;
    }

    /**
     * 限定内联样式的定位精度，避免浮点尾差触发重排。
     *
     * @param value 有限的文档像素值
     * @return 精确到千分之一像素的 CSS 长度
     */
    private static String px(double value) {
        return Math.round(value * 1000) / 1000.0 + "px";
    }

    /**
     * 仅在属性值不同的情况下写入内联样式。
     *
     * @param node 本次绘制的节点
     * @param property CSS 属性名
     * @param value CSS 属性值
     */
    private static void style(Element node, String property, String value) {
        if (!value.equals(node.getInlineStylePropertyValue(property))) node.setInlineStyleProperty(property, value);
    }

    /**
     * 退出世界时释放 AUI 文档及预测结果。
     *
     * @param event 客户端退出本地世界或服务器的事件
     */
    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        FireControlHudData.clear();
        if (document != null && !document.isDisposed()) document.remove();
        document = null;
        showing = false;
    }
}
