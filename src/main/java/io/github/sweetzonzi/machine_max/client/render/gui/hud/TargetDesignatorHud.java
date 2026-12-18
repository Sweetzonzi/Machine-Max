package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.client.target.TargetDesignatorHandler;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 目标标注层：用 AUI 文档绘制目标指示器与座位目标传感器的三态锁定标记。
 *
 * <p>候选目标的真值点经 {@link ScreenProjectionUtil#worldToScreenOffset} 投到屏幕，再交给
 * {@link Document#guiToDocumentPosition} 换算为文档像素，布局尺寸与颜色由
 * {@code machine_max/lock_hud/lock_hud.html} 及同目录样式表定义：</p>
 * <ul>
 *   <li>发现：冷白色半透明 ∨ 加右侧名称；</li>
 *   <li>下一个：琥珀色上下 ∧∨，右侧两行 NEXT 与名称；</li>
 *   <li>锁定：红色左右 ›› / ‹‹，右侧引线上方名称、下方相机到目标的距离。</li>
 * </ul>
 *
 * <p>文档作为普通 AUI Overlay 创建，由 AUI 在 {@code RenderGuiEvent.Post} 自动绘制；本类只在
 * {@code RenderGuiEvent.Pre} 按当前帧的插值位置写入 DOM，复用一个文档与节点池，不逐帧重建页面。
 * AUI 资源重载后根节点会换实例，此时丢弃旧引用并重新绑定；退出世界时移除文档。</p>
 *
 * <p><b>调用线程：</b>客户端主线程（事件回调与 DOM 写入）。</p>
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class TargetDesignatorHud {

    /** 叠加层页面键；相对 AUI 的 {@code assets/apricityui/apricity/} 资源根。 */
    private static final String PAGE = "machine_max/lock_hud/lock_hud.html";
    /** 页面内承载全部标记节点的根元素 id。 */
    private static final String ROOT_ID = "lock-hud-root";

    /** 发现态定位盒边长（文档 CSS 像素，等于原型中的 16px）。 */
    private static final double FOUND_SIZE = 16d;
    /** 下一个态定位盒边长（文档 CSS 像素，等于原型中的 28px）。 */
    private static final double NEXT_SIZE = 28d;
    /** 锁定态定位盒边长（文档 CSS 像素，等于原型中的 48px）。 */
    private static final double LOCK_SIZE = 48d;
    private static final double FOUND_HALF = FOUND_SIZE / 2d;
    private static final double NEXT_HALF = NEXT_SIZE / 2d;
    private static final double LOCK_HALF = LOCK_SIZE / 2d;

    /** 发现态标记：亮线叠在深色描边之上，名称由 Java 写入。 */
    private static final String FOUND_MARKER_HTML =
            "<div class=\"lk lk--found\">"
                    + "<i class=\"lk-ink lk-ink--found\"></i>"
                    + "<i class=\"lk-line lk-line--found\"></i>"
                    + "<span class=\"lk-found-name\"></span>"
                    + "</div>";

    /** 下一个态标记：上下两枚尖括号的全部描边先画，亮线后画。 */
    private static final String NEXT_MARKER_HTML =
            "<div class=\"lk lk--next\">"
                    + "<i class=\"lk-ink lk-ink--down\"></i>"
                    + "<i class=\"lk-ink lk-ink--up\"></i>"
                    + "<i class=\"lk-line lk-line--down\"></i>"
                    + "<i class=\"lk-line lk-line--up\"></i>"
                    + "<div class=\"lk-next-text\">"
                    + "<span class=\"lk-next-tag\">NEXT</span>"
                    + "<span class=\"lk-next-name\"></span>"
                    + "</div>"
                    + "</div>";

    /** 锁定态标记：四枚尖括号的全部描边先画，亮线后画；标注块含名称、引线、距离。 */
    private static final String LOCK_MARKER_HTML =
            "<div class=\"lk lk--lock\">"
                    + "<i class=\"lk-ink lk-ink--s0\"></i>"
                    + "<i class=\"lk-ink lk-ink--s1\"></i>"
                    + "<i class=\"lk-ink lk-ink--s2\"></i>"
                    + "<i class=\"lk-ink lk-ink--s3\"></i>"
                    + "<i class=\"lk-line lk-line--s0\"></i>"
                    + "<i class=\"lk-line lk-line--s1\"></i>"
                    + "<i class=\"lk-line lk-line--s2\"></i>"
                    + "<i class=\"lk-line lk-line--s3\"></i>"
                    + "<div class=\"lk-callout\">"
                    + "<span class=\"lk-lock-name\"></span>"
                    + "<i class=\"lk-leader\"></i>"
                    + "<span class=\"lk-lock-dist\"></span>"
                    + "</div>"
                    + "</div>";

    /** 当前叠加层文档；创建后复用，直到退出世界或文档被 AUI 销毁。 */
    @Nullable
    private static Document document;
    /** 当前绑定的页面根节点；资源重载后 AUI 会换实例，用引用变化触发重新绑定。 */
    @Nullable
    private static Element boundRoot;

    /** 唯一的「下一个」标记节点。 */
    @Nullable
    private static Element nextMarker;
    /** 「下一个」标记右侧的名称节点。 */
    @Nullable
    private static Element nextName;
    /** 已写入 nextName 的文本，避免每帧重复写 DOM。 */
    private static String nextLabel = "";

    /** 唯一的「锁定」标记节点。 */
    @Nullable
    private static Element lockMarker;
    /** 「锁定」标记引线上方的名称节点。 */
    @Nullable
    private static Element lockName;
    /** 「锁定」标记引线下方的距离节点。 */
    @Nullable
    private static Element lockDistance;
    /** 已写入 lockName 的文本，避免每帧重复写 DOM。 */
    private static String lockLabel = "";
    /** 已写入 lockDistance 的文本，避免每帧重复写 DOM。 */
    private static String lockDistanceLabel = "";

    /** 发现态标记节点池；每个候选复用其中一个，不重复创建。 */
    private static final List<FoundMarker> FOUND_MARKERS = new ArrayList<>();
    /** 上一帧显示在界面上的发现态标记数量，用于隐藏本帧多余的旧节点。 */
    private static int foundShown;

    private TargetDesignatorHud() {
    }

    /**
     * 在本帧任何 HUD 图层绘制前刷新全部标记的位置、文案与显隐。
     *
     * <p>AUI 在本方法之后（{@code RenderGuiEvent.Post}）绘制叠加层，因此本方法只改 DOM，
     * 不直接提交任何绘制。打开界面、隐藏 GUI 或玩家/世界尚未就绪时不更新；普通 Overlay 在这些
     * 情形下由 AUI 隐藏，下一次可绘制帧会重新写回位置。</p>
     *
     * @param event 本帧的 GUI 渲染前置事件；其插值时钟与 GUI 尺寸用于屏幕投影
     */
    @SubscribeEvent
    public static void onRenderGuiPre(RenderGuiEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null) return;

        List<Target> candidates = TargetDesignatorHandler.candidates();
        if (candidates.isEmpty()) {
            hideMarkers();
            return;
        }
        Document doc = ensureDocument();
        if (doc == null) return;
        Element root = doc.getElementById(ROOT_ID);
        if (root == null) return;
        if (root != boundRoot) bind(doc, root);

        Camera camera = mc.gameRenderer.getMainCamera();
        float fov = CameraController.getCurrentFov();
        GuiGraphics guiGraphics = event.getGuiGraphics();
        int width = guiGraphics.guiWidth();
        int height = guiGraphics.guiHeight();
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        Target lock = TargetDesignatorHandler.displayedLock();
        Target nextLock = TargetDesignatorHandler.nextLockCandidate();
        // 文档 CSS 像素到 Minecraft GUI 像素的比例；browser 视口下它使标记按屏幕物理像素呈现。
        double cssToGui = doc.getViewportScaleX();

        boolean nextVisible = false;
        boolean lockVisible = false;
        int foundCount = 0;

        for (Target candidate : candidates) {
            Vec3 point = candidate.point(partialTick);
            float[] offset = ScreenProjectionUtil.worldToScreenOffset(point, camera, fov, width, height);
            if (offset == null) continue;
            float centerX = width / 2f + offset[0];
            float centerY = height / 2f + offset[1];

            boolean locked = candidate == lock;
            boolean next = !locked && candidate == nextLock;
            double half = locked ? LOCK_HALF : next ? NEXT_HALF : FOUND_HALF;
            // 定位盒整体完全在窗口外才剔除；名称与引线仍允许按原型规则探出屏幕边缘。
            double halfGui = half * cssToGui;
            if (centerX + halfGui < 0f || centerX - halfGui > width
                    || centerY + halfGui < 0f || centerY - halfGui > height) {
                continue;
            }

            Position center = doc.guiToDocumentPosition(new Position(centerX, centerY));
            double left = center.x - half;
            double top = center.y - half;
            String label = candidate.label().getString();

            if (locked) {
                lockVisible = true;
                style(lockMarker, "display", "block");
                place(lockMarker, left, top);
                if (!label.equals(lockLabel)) {
                    lockLabel = label;
                    lockName.setTextContent(label);
                }
                String distance = formatDistance(camera.getPosition().distanceTo(point));
                if (!distance.equals(lockDistanceLabel)) {
                    lockDistanceLabel = distance;
                    lockDistance.setTextContent(distance);
                }
            } else if (next) {
                nextVisible = true;
                style(nextMarker, "display", "block");
                place(nextMarker, left, top);
                if (!label.equals(nextLabel)) {
                    nextLabel = label;
                    nextName.setTextContent(label);
                }
            } else {
                foundMarkerAt(doc, foundCount++).show(label, left, top);
            }
        }

        // 本帧没有用到的发现态槽位隐藏；池保留到文档重建或退出世界。
        for (int i = foundCount; i < foundShown; i++) {
            style(FOUND_MARKERS.get(i).node, "display", "none");
        }
        foundShown = foundCount;
        style(nextMarker, "display", nextVisible ? "block" : "none");
        style(lockMarker, "display", lockVisible ? "block" : "none");
    }

    /**
     * 退出世界时移除叠加层文档，避免上一个世界的标记或字体资源残留。
     *
     * @param event 客户端断开当前世界（单人退出存档或多人断开）的网络事件
     */
    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        dispose();
    }

    /**
     * 取可用的叠加层文档；尚未创建或已被 AUI 销毁时重新创建并清空旧节点引用。
     *
     * @return 可用文档；页面缺失或创建失败时为 {@code null}
     */
    @Nullable
    private static Document ensureDocument() {
        if (document != null && !document.isDisposed()) return document;
        clearBindings();
        Document created = ApricityUI.createDocument(PAGE);
        if (created == null || created.isDisposed()) {
            document = null;
            return null;
        }
        document = created;
        return document;
    }

    /**
     * 绑定页面根节点，创建唯一的「下一个」「锁定」标记节点；发现态节点按需在节点池中创建。
     *
     * @param doc  节点所属的 AUI 文档，同时用于解析静态标记模板
     * @param root 页面的 {@code #lock-hud-root} 根节点，必须属于 {@code doc}
     */
    private static void bind(Document doc, Element root) {
        clearBindings();
        boundRoot = root;

        nextMarker = doc.createHTML(NEXT_MARKER_HTML);
        nextName = nextMarker.querySelector(".lk-next-name");
        root.appendChild(nextMarker);

        lockMarker = doc.createHTML(LOCK_MARKER_HTML);
        lockName = lockMarker.querySelector(".lk-lock-name");
        lockDistance = lockMarker.querySelector(".lk-lock-dist");
        root.appendChild(lockMarker);
    }

    /**
     * 取节点池中指定下标的发现态标记；池不够大时创建新节点并挂到根节点。
     *
     * @param doc   节点所属的 AUI 文档
     * @param index 本帧已分配的数量，从 0 开始；必须非负
     * @return 可立即写入位置与名称的发现态标记节点
     */
    private static FoundMarker foundMarkerAt(Document doc, int index) {
        while (FOUND_MARKERS.size() <= index) {
            Element node = doc.createHTML(FOUND_MARKER_HTML);
            Element name = node.querySelector(".lk-found-name");
            FOUND_MARKERS.add(new FoundMarker(node, name));
            boundRoot.appendChild(node);
        }
        return FOUND_MARKERS.get(index);
    }

    /**
     * 隐藏当前已写入 DOM 的全部标记；没有候选时调用，节点与池保持复用。
     */
    private static void hideMarkers() {
        if (nextMarker != null) style(nextMarker, "display", "none");
        if (lockMarker != null) style(lockMarker, "display", "none");
        for (int i = 0; i < foundShown && i < FOUND_MARKERS.size(); i++) {
            style(FOUND_MARKERS.get(i).node, "display", "none");
        }
        foundShown = 0;
    }

    /**
     * 移除叠加层文档并清空全部节点引用；幂等，文档已销毁时只清引用。
     */
    private static void dispose() {
        Document target = document;
        document = null;
        if (target != null && !target.isDisposed()) target.remove();
        clearBindings();
    }

    /**
     * 丢弃所有绑定到旧 DOM 的节点引用与文本缓存；下一次绑定会重建唯一标记并按需重建节点池。
     */
    private static void clearBindings() {
        boundRoot = null;
        nextMarker = null;
        nextName = null;
        nextLabel = "";
        lockMarker = null;
        lockName = null;
        lockDistance = null;
        lockLabel = "";
        lockDistanceLabel = "";
        FOUND_MARKERS.clear();
        foundShown = 0;
    }

    /**
     * 将相机到目标真值点的距离格式化为原型要求的四位十进制整数（不足四位左侧补零）。
     *
     * @param distance 相机到目标点的直线距离，单位格；必须为非负有限值
     * @return 至少四位、四舍五入到整格的距离文本；超过四位数时原样扩展
     */
    private static String formatDistance(double distance) {
        return String.format(Locale.ROOT, "%04d", Math.round(distance));
    }

    /**
     * 写入标记节点的绝对定位坐标；坐标单位是文档 CSS 像素。
     *
     * @param marker 已显示或即将显示的标记根节点
     * @param left   定位盒左边缘的文档坐标
     * @param top    定位盒上边缘的文档坐标
     */
    private static void place(Element marker, double left, double top) {
        style(marker, "left", pixels(left));
        style(marker, "top", pixels(top));
    }

    /**
     * 仅在值变化时写入内联样式，避免 AUI 对相同声明重复标记脏状态。
     *
     * @param node     AUI 元素，不能为空
     * @param property CSS 属性名
     * @param value    新的属性值
     */
    private static void style(Element node, String property, String value) {
        // 专门读内联值而不是可变 Style 对象，避免 AUI 反射扫描全部旧式字段。
        if (!value.equals(node.getInlineStylePropertyValue(property))) node.setInlineStyleProperty(property, value);
    }

    /**
     * 将像素长度格式化为 AUI 可解析的内联样式值。
     *
     * @param value 长度，单位为文档 CSS 像素
     * @return 保留至多三位小数的像素文本
     */
    private static String pixels(double value) {
        return Double.toString(Math.round(value * 1000d) / 1000d) + "px";
    }

    /** 一个发现态标记的节点与其名称节点；文本缓存用于跳过未变化的写入。 */
    private static final class FoundMarker {
        private final Element node;
        private final Element name;
        private String label = "";

        /**
         * @param node 标记根节点 {@code .lk.lk--found}
         * @param name 名称节点 {@code .lk-found-name}
         */
        private FoundMarker(Element node, Element name) {
            this.node = node;
            this.name = name;
        }

        /**
         * 显示此发现态标记并更新位置与名称。
         *
         * @param text 候选目标的显示名；与上次相同时不写 DOM
         * @param left 定位盒左边缘的文档坐标
         * @param top  定位盒上边缘的文档坐标
         */
        private void show(String text, double left, double top) {
            style(node, "display", "block");
            place(node, left, top);
            if (!text.equals(label)) {
                label = text;
                name.setTextContent(text);
            }
        }
    }
}
