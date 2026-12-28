package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.client.target.TargetDesignatorHandler;
import io.github.sweetzonzi.machine_max.client.target.TargetPresentation;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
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
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 目标标注层：用 AUI 文档绘制目标指示器与座位目标传感器的三态锁定标记。
 *
 * <p>候选目标的真值点经 {@link ScreenProjectionUtil#worldToScreenOffset} 投到屏幕，再交给
 * {@link Document#guiToDocumentPosition} 换算为文档像素，布局尺寸与颜色由
 * {@code machine_max/lock_hud/lock_hud.html} 及同目录样式表定义：</p>
 * <ul>
 *   <li>发现：冷白色半透明 ∨；已识别时右侧显示名称，未识别时不写文案；</li>
 *   <li>下一个：琥珀色上下 ∧∨ 随有效距离聚拢，右侧为 NEXT 或 TOO FAR 与名称。
 *   超距短按时两翼弹开闪亮，名称暂时替换为距离差；未识别时不暴露名称；</li>
 *   <li>锁定：红色左右 ›› / ‹‹，右侧引线上方名称、下方相机到目标的距离；未识别时名称为“未知”。</li>
 * </ul>
 *
 * <p>接触列表只显示当前获取源的发现结果；既有锁定目标独立绘制，因此切换来源或当前来源纯观察时
 * 仍能显示并驱动跟踪。识别状态每 tick 按当前获取源重新判定，不跨 tick 记忆；未识别时锁定与预览不泄露目标名称。</p>
 *
 * <p>文档作为普通 AUI Overlay 创建，由 AUI 在 {@code RenderGuiEvent.Post} 自动绘制；本类只在
 * {@code RenderGuiEvent.Pre} 按当前帧的插值位置写入 DOM，复用一个文档与节点池，不逐帧重建页面。
 * AUI 资源重载后根节点会换实例，此时丢弃旧引用并重新绑定；退出世界时移除文档。</p>
 *
 * <p>入场动效同样只写 DOM：本类按目标身份记录动画起点，逐帧向 AUI 元素写入 {@code opacity}
 * 与 {@code transform}。发现态和下一个态自上淡入落位，锁定态左右两对括号先向外让开再向内夹紧，
 * 标注块随后淡入。动画位移相对标记当前投影位置计算，目标在屏幕上移动时仍跟随目标。</p>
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

    /** 发现与下一个标记入场前的上移距离，单位文档 CSS 像素。 */
    private static final double ENTER_DROP = 8d;
    /** 发现与下一个标记落到位所需时间，单位毫秒；末段按缓出曲线停稳。 */
    private static final double ENTER_FALL_MS = 240d;
    /** 发现与下一个标记从透明淡入到完全不透明的时长，单位毫秒。 */
    private static final double ENTER_FADE_MS = 160d;
    /** 锁定两侧括号起手时各自向外让开的距离，单位文档 CSS 像素。 */
    private static final double LOCK_SPREAD = 20d;
    /** 锁定两侧括号从外移位置夹到位的时长，单位毫秒；缓出回弹产生轻微过冲。 */
    private static final double LOCK_CLOSE_MS = 280d;
    /** 锁定括号随收拢淡入的时长，单位毫秒。 */
    private static final double LOCK_WING_FADE_MS = 110d;
    /** 锁定括号接近合拢后再开始显现标注块的延迟，单位毫秒。 */
    private static final double LOCK_CALLOUT_DELAY_MS = 100d;
    /** 锁定标注块淡入并滑到引线右侧的时长，单位毫秒。 */
    private static final double LOCK_CALLOUT_MS = 180d;
    /** 锁定标注块起手时向左让开的距离，单位文档 CSS 像素。 */
    private static final double LOCK_CALLOUT_SLIDE = 6d;
    /** 缓出回弹系数；标准值使最大过冲约为起手外移距离的 10%。 */
    private static final double BACK_OVERSHOOT = 1.70158d;

    /** 发现态标记：亮线叠在深色描边之上，名称由 Java 写入。 */
    private static final String FOUND_MARKER_HTML =
            "<div class=\"lk lk--found\">"
                    + "<i class=\"lk-ink lk-ink--found\"></i>"
                    + "<i class=\"lk-line lk-line--found\"></i>"
                    + "<span class=\"lk-found-name\"></span>"
                    + "</div>";

    /** 上下两翼各有闭合尖角和超距时的分离笔画，文字不跟着两翼运动。 */
    private static final String NEXT_MARKER_HTML =
            "<div class=\"lk lk--next\">"
                    + "<div class=\"lk-next-brackets\">"
                    + "<div class=\"lk-next-wing lk-next-top\">"
                    + "<i class=\"lk-ink lk-ink--down\"></i>"
                    + "<i class=\"lk-line lk-line--down\"></i>"
                    + "<i class=\"lk-arm lk-arm-left\"></i><i class=\"lk-arm lk-arm-right\"></i>"
                    + "</div>"
                    + "<div class=\"lk-next-wing lk-next-bottom\">"
                    + "<i class=\"lk-ink lk-ink--up\"></i>"
                    + "<i class=\"lk-line lk-line--up\"></i>"
                    + "<i class=\"lk-arm lk-arm-left\"></i><i class=\"lk-arm lk-arm-right\"></i>"
                    + "</div>"
                    + "</div>"
                    + "<div class=\"lk-next-text\">"
                    + "<span class=\"lk-next-tag\">NEXT</span>"
                    + "<span class=\"lk-next-name\"></span>"
                    + "</div>"
                    + "</div>";

    /** 锁定态标记：左右两翼各含两枚尖括号，翼内描边先画、亮线后画；标注块含名称、引线、距离。 */
    private static final String LOCK_MARKER_HTML =
            "<div class=\"lk lk--lock\">"
                    + "<div class=\"lk-lock-wing lk-lock-wing--left\">"
                    + "<i class=\"lk-ink lk-ink--s0\"></i>"
                    + "<i class=\"lk-ink lk-ink--s1\"></i>"
                    + "<i class=\"lk-line lk-line--s0\"></i>"
                    + "<i class=\"lk-line lk-line--s1\"></i>"
                    + "</div>"
                    + "<div class=\"lk-lock-wing lk-lock-wing--right\">"
                    + "<i class=\"lk-ink lk-ink--s2\"></i>"
                    + "<i class=\"lk-ink lk-ink--s3\"></i>"
                    + "<i class=\"lk-line lk-line--s2\"></i>"
                    + "<i class=\"lk-line lk-line--s3\"></i>"
                    + "</div>"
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
    @Nullable private static Element nextBrackets;
    @Nullable private static Element nextText;
    private static double nextTextScale;
    @Nullable private static Element nextTop;
    @Nullable private static Element nextBottom;
    private static final TargetRangeMotion NEXT_RANGE = new TargetRangeMotion();
    /** 「下一个」标记右侧的名称节点。 */
    @Nullable
    private static Element nextName;
    /** 「下一个」标记右侧的顶部短标签节点。 */
    @Nullable
    private static Element nextTag;
    /** 已写入 nextName 的文本，避免每帧重复写 DOM。 */
    private static String nextLabel = "";
    /** 已写入 nextTag 的文本，避免每帧重复写 DOM。 */
    private static String nextTagLabel = "";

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
    /** 锁定标记左翼节点，整对左尖括号随它水平收拢。 */
    @Nullable
    private static Element lockLeftWing;
    /** 锁定标记右翼节点，整对右尖括号随它水平收拢。 */
    @Nullable
    private static Element lockRightWing;
    /** 锁定标记的名称、引线与距离标注块，随后于括号淡入。 */
    @Nullable
    private static Element lockCallout;

    /** 发现态标记节点池；每个候选复用其中一个，不重复创建。 */
    private static final List<FoundMarker> FOUND_MARKERS = new ArrayList<>();
    /** 上一帧显示在界面上的发现态标记数量，用于隐藏本帧多余的旧节点。 */
    private static int foundShown;
    /** 可见发现目标到入场动效的映射；按目标身份索引，节点池重排不重播已开始的动效。 */
    private static final Map<TargetIdentity, FoundMotion> FOUND_MOTIONS = new HashMap<>();
    /** 发现动效的帧号，用来清理本帧未显示的旧记录。 */
    private static long foundMotionFrame;

    /** 「下一个」动效对应的目标身份；{@code null} 表示当前没有候选。 */
    @Nullable
    private static TargetIdentity nextMotionTarget;
    /** 「下一个」动效起点，单位纳秒；负值表示已记录目标但尚未首次绘制。 */
    private static long nextMotionStartNanos = -1L;

    /** 「锁定」动效对应的目标身份；{@code null} 表示当前没有锁定。 */
    @Nullable
    private static TargetIdentity lockMotionTarget;
    /** 「锁定」动效起点，单位纳秒；负值表示已记录目标但尚未首次绘制。 */
    private static long lockMotionStartNanos = -1L;

    private TargetDesignatorHud() {
    }

    /**
     * 在本帧任何 HUD 图层绘制前刷新全部标记的位置、文案与显隐。
     *
     * <p>AUI 在本方法之后（{@code RenderGuiEvent.Post}）绘制叠加层，因此本方法只改 DOM，
     * 不直接提交任何绘制。界面打开时主动隐藏已有标记，避免旧位置的锁定框覆盖菜单。</p>
     *
     * @param event 本帧的 GUI 渲染前置事件；其插值时钟与 GUI 尺寸用于屏幕投影
     */
    @SubscribeEvent
    public static void onRenderGuiPre(RenderGuiEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.options.hideGui || mc.screen != null || mc.getOverlay() != null) {
            hideMarkers();
            return;
        }

        List<Target> candidates = TargetDesignatorHandler.candidates();
        Target lock = TargetDesignatorHandler.displayedLock();
        var activeHost = TargetDesignatorHandler.getActiveLockHost();
        var preview = activeHost == null ? null : activeHost.targetLock().getNextPreview();
        Target nextLock = preview == null ? null : preview.target();
        if (candidates.isEmpty() && lock == null) {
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
        // browser 视口会随窗口等比缩小，预览文字与分离笔画至少保留设计尺寸的物理像素数。
        double cssToGui = doc.getViewportScaleX();
        double nextScale = Math.max(1.0, 1.0 / (cssToGui * mc.getWindow().getGuiScale()));
        long nowNanos = System.nanoTime();
        updateRoleMotionTargets(lock, nextLock);
        if (preview != null) {
            NEXT_RANGE.update(preview.shortfall(), preview.searchRange() - preview.lockRange(), nowNanos);
        }
        long frame = ++foundMotionFrame;

        boolean nextVisible = false;
        boolean lockVisible = false;
        int foundCount = 0;
        // 既有锁定可能来自已失效／无获取能力的观察源；它仍须显示并持续驱动瞄准，独立于发现结果绘制。
        boolean lockOutsideSearch = lock != null && !containsIdentity(candidates, lock);
        int scanCount = candidates.size() + (lockOutsideSearch ? 1 : 0);
        for (int index = 0; index < scanCount; index++) {
            Target candidate = index < candidates.size() ? candidates.get(index) : lock;
            if (candidate == null) continue;
            Vec3 point = candidate.point(partialTick);
            float[] offset = ScreenProjectionUtil.worldToScreenOffset(point, camera, fov, width, height);
            if (offset == null) continue;
            float centerX = width / 2f + offset[0];
            float centerY = height / 2f + offset[1];

            boolean locked = lock != null && sameTarget(candidate, lock);
            boolean next = !locked && nextLock != null && sameTarget(candidate, nextLock);
            double half = locked ? LOCK_HALF : next ? NEXT_HALF : FOUND_HALF;
            // 定位盒整体完全在窗口外才剔除；名称与引线仍允许按原型规则探出屏幕边缘。
            double halfGui = half * cssToGui * (next ? nextScale : 1.0);
            double halfHeightGui = next ? halfGui + Math.max(0, NEXT_RANGE.spread()) * cssToGui * nextScale : halfGui;
            if (centerX + halfGui < 0f || centerX - halfGui > width
                    || centerY + halfHeightGui < 0f || centerY - halfHeightGui > height) {
                continue;
            }

            Position center = doc.guiToDocumentPosition(new Position(centerX, centerY));
            double left = center.x - half;
            double top = center.y - half;
            boolean identified = TargetDesignatorHandler.isIdentifiedNow(candidate);

            if (locked) {
                lockVisible = true;
                style(lockMarker, "display", "block");
                place(lockMarker, left, top);
                String label = TargetPresentation.roleLabel(candidate, identified).getString();
                if (activeHost instanceof IWeaponControlHost host
                        && !host.isWeaponTrackingEnabled()) label = "FREE · " + label;
                if (!label.equals(lockLabel)) {
                    lockLabel = label;
                    lockName.setTextContent(label);
                }
                String distance = formatDistance(camera.getPosition().distanceTo(point));
                if (!distance.equals(lockDistanceLabel)) {
                    lockDistanceLabel = distance;
                    lockDistance.setTextContent(distance);
                }
                if (lockMotionStartNanos < 0L) lockMotionStartNanos = nowNanos;
                applyLockMotion(nowNanos);
            } else if (next && preview != null) {
                nextVisible = true;
                style(nextMarker, "display", "block");
                place(nextMarker, left, top);
                boolean tooFar = preview.shortfall() > 0;
                applyRangeMotion(tooFar, nextScale);
                String tag = TargetPresentation.nextTag(tooFar);
                if (!tag.equals(nextTagLabel)) {
                    nextTagLabel = tag;
                    nextTag.setTextContent(tag);
                }
                String label = NEXT_RANGE.showShortfall()
                        ? TargetPresentation.shortfallLabel(preview.shortfall()).getString()
                        : TargetPresentation.roleLabel(candidate, identified).getString();
                if (!label.equals(nextLabel)) {
                    nextLabel = label;
                    nextName.setTextContent(label);
                }
                if (nextMotionStartNanos < 0L) nextMotionStartNanos = nowNanos;
                applyEntrance(nextMarker, nextMotionStartNanos, nowNanos);
            } else {
                TargetIdentity identity = TargetIdentity.of(candidate);
                FoundMotion motion = FOUND_MOTIONS.get(identity);
                if (motion == null) {
                    motion = new FoundMotion(nowNanos);
                    FOUND_MOTIONS.put(identity, motion);
                }
                motion.lastSeenFrame = frame;
                FoundMarker marker = foundMarkerAt(doc, foundCount++);
                String label = TargetPresentation.foundLabel(candidate, identified).getString();
                marker.show(label, left, top, identified);
                applyEntrance(marker.node, motion.startNanos, nowNanos);
            }
        }
        // 本帧没有作为发现态显示的旧动效记录直接丢弃；目标再次出现时从第一帧重新淡入下落。
        for (Iterator<FoundMotion> it = FOUND_MOTIONS.values().iterator(); it.hasNext(); ) {
            if (it.next().lastSeenFrame != frame) it.remove();
        }

        // 本帧没有用到的发现态槽位隐藏；池保留到文档重建或退出世界。
        for (int i = foundCount; i < foundShown; i++) {
            style(FOUND_MARKERS.get(i).node, "display", "none");
        }
        foundShown = foundCount;
        style(nextMarker, "display", nextVisible ? "block" : "none");
        style(lockMarker, "display", lockVisible ? "block" : "none");
    }

    /** 按稳定目标身份判断候选是否就是当前锁定，避免依赖包装对象引用。 */
    private static boolean containsIdentity(List<Target> candidates, Target wanted) {
        for (Target candidate : candidates) {
            if (sameTarget(candidate, wanted)) return true;
        }
        return false;
    }

    private static boolean sameTarget(Target first, Target second) {
        return first == second || TargetIdentity.of(first).equals(TargetIdentity.of(second));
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
        nextBrackets = nextMarker.querySelector(".lk-next-brackets");
        nextText = nextMarker.querySelector(".lk-next-text");
        nextTop = nextMarker.querySelector(".lk-next-top");
        nextBottom = nextMarker.querySelector(".lk-next-bottom");
        nextName = nextMarker.querySelector(".lk-next-name");
        nextTag = nextMarker.querySelector(".lk-next-tag");
        root.appendChild(nextMarker);

        lockMarker = doc.createHTML(LOCK_MARKER_HTML);
        lockName = lockMarker.querySelector(".lk-lock-name");
        lockDistance = lockMarker.querySelector(".lk-lock-dist");
        lockLeftWing = lockMarker.querySelector(".lk-lock-wing--left");
        lockRightWing = lockMarker.querySelector(".lk-lock-wing--right");
        lockCallout = lockMarker.querySelector(".lk-callout");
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
     * 界面遮挡或没有候选时隐藏当前已写入 DOM 的标记，节点与池保持复用。
     */
    private static void hideMarkers() {
        if (document == null || document.isDisposed()) return;
        if (nextMarker != null) style(nextMarker, "display", "none");
        if (lockMarker != null) style(lockMarker, "display", "none");
        for (int i = 0; i < foundShown && i < FOUND_MARKERS.size(); i++) {
            style(FOUND_MARKERS.get(i).node, "display", "none");
        }
        foundShown = 0;
        resetMotion();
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
        nextBrackets = null;
        nextText = null;
        nextTextScale = 0;
        nextTop = null;
        nextBottom = null;
        nextName = null;
        nextLabel = "";
        nextTag = null;
        nextTagLabel = "";
        lockMarker = null;
        lockName = null;
        lockDistance = null;
        lockLabel = "";
        lockDistanceLabel = "";
        lockLeftWing = null;
        lockRightWing = null;
        lockCallout = null;
        FOUND_MARKERS.clear();
        foundShown = 0;
        resetMotion();
    }

    /**
     * 同步当前锁定与下一个候选的身份，只在新目标首次可见时才重新计时。
     *
     * <p>目标持续存在但暂时移出屏幕时保留旧起点；同一目标回到画面直接停稳。
     * 目标被替换或清空时把下一个候选的起点重置为「尚未绘制」，确保新目标重新播放。</p>
     *
     * @param lock     当前应显示的锁定目标，没有时为 {@code null}
     * @param nextLock 当前应显示的下一个候选，没有时为 {@code null}
     */
    private static void updateRoleMotionTargets(@Nullable Target lock, @Nullable Target nextLock) {
        TargetIdentity lockIdentity = lock == null ? null : TargetIdentity.of(lock);
        if (!Objects.equals(lockMotionTarget, lockIdentity)) {
            lockMotionTarget = lockIdentity;
            lockMotionStartNanos = -1L;
        }
        selectPreview(nextLock);
    }

    /**
     * 客户端主线程在锁定键短按释放时给该候选一次超距反馈。换目标后不继承反馈。
     *
     * @param candidate 本次按键对应的超距预览目标
     */
    public static void onOutOfRange(Target candidate) {
        selectPreview(candidate);
        NEXT_RANGE.reject(System.nanoTime());
    }

    private static void selectPreview(@Nullable Target nextLock) {
        TargetIdentity nextIdentity = nextLock == null ? null : TargetIdentity.of(nextLock);
        if (!Objects.equals(nextMotionTarget, nextIdentity)) {
            nextMotionTarget = nextIdentity;
            nextMotionStartNanos = -1L;
            NEXT_RANGE.reset();
        }
    }

    /** 将两翼等距推离投影点，保留父节点的入场动画和文本位置。 */
    private static void applyRangeMotion(boolean tooFar, double scale) {
        String classes = NEXT_RANGE.flashing() ? "lk lk--next lk--far lk--flash"
                : NEXT_RANGE.showShortfall() ? "lk lk--next lk--far lk--shortfall"
                : tooFar ? "lk lk--next lk--far" : "lk lk--next";
        if (!classes.equals(nextMarker.getClassName())) nextMarker.setClassName(classes);
        if (nextTextScale != scale) {
            // 字形按目标字号直接栅格化，避免小窗口下放大整块文字纹理导致模糊。
            nextTextScale = scale;
            style(nextText, "left", pixels(NEXT_HALF + 14 * scale));
            style(nextText, "top", pixels(NEXT_HALF - 13 * scale));
            style(nextText, "text-shadow", pixels(scale) + " " + pixels(scale) + " 0 rgba(9,18,7,0.95)");
            for (Element line : List.of(nextTag, nextName)) {
                style(line, "font-size", pixels(11 * scale));
                style(line, "line-height", pixels(13 * scale));
            }
        }
        style(nextBrackets, "transform", "scale(" + number(scale * NEXT_RANGE.strokeScale()) + ")");
        double spread = NEXT_RANGE.spread();
        String opacity = number(NEXT_RANGE.opacity());
        style(nextTop, "transform", translateY(-spread));
        style(nextBottom, "transform", translateY(spread));
        style(nextTop, "opacity", opacity);
        style(nextBottom, "opacity", opacity);
    }

    /**
     * 清除全部入场动效的计时记录；候选清空、文档重建或退出世界时调用。
     *
     * <p>只重置计时，不改已写入节点的最终样式；节点被隐藏后再次使用时由相应动画重写。</p>
     */
    private static void resetMotion() {
        FOUND_MOTIONS.clear();
        nextMotionTarget = null;
        nextMotionStartNanos = -1L;
        NEXT_RANGE.reset();
        lockMotionTarget = null;
        lockMotionStartNanos = -1L;
    }

    /**
     * 把发现或下一个标记的整棵子树设置为当前入场帧：透明度淡入，同时从上方落回当前投影位置。
     *
     * @param marker     标记根节点，必须已显示并写入本帧的投影坐标
     * @param startNanos 动画起点，取自 {@link System#nanoTime()}
     * @param nowNanos   本帧采样时刻，不早于 {@code startNanos}
     */
    private static void applyEntrance(Element marker, long startNanos, long nowNanos) {
        double elapsed = elapsedMillis(startNanos, nowNanos);
        double alpha = easeOutQuad(progress(elapsed, ENTER_FADE_MS));
        double lift = elapsed >= ENTER_FALL_MS
                ? 0d
                : -ENTER_DROP * (1d - easeOutCubic(progress(elapsed, ENTER_FALL_MS)));
        style(marker, "opacity", number(alpha));
        style(marker, "transform", translateY(lift));
    }

    /**
     * 把锁定标记设置为当前收拢帧：左右两翼分别从外侧夹向中心，轻微过冲后回稳；
     * 标注块延迟淡入并从左向右滑到引线旁。
     *
     * @param nowNanos 本帧采样时刻；读取调用方已确保非负的 {@code lockMotionStartNanos}
     */
    private static void applyLockMotion(long nowNanos) {
        double elapsed = elapsedMillis(lockMotionStartNanos, nowNanos);
        double offset = elapsed >= LOCK_CLOSE_MS
                ? 0d
                : LOCK_SPREAD * (1d - easeOutBack(progress(elapsed, LOCK_CLOSE_MS)));
        double wingAlpha = easeOutQuad(progress(elapsed, LOCK_WING_FADE_MS));
        style(lockLeftWing, "transform", translateX(-offset));
        style(lockRightWing, "transform", translateX(offset));
        style(lockLeftWing, "opacity", number(wingAlpha));
        style(lockRightWing, "opacity", number(wingAlpha));

        double callout = progress(elapsed - LOCK_CALLOUT_DELAY_MS, LOCK_CALLOUT_MS);
        style(lockCallout, "opacity", number(easeOutQuad(callout)));
        style(lockCallout, "transform", translateX(-LOCK_CALLOUT_SLIDE * (1d - easeOutCubic(callout))));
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

    /**
     * 将无单位数值舍入到三位小数，供 opacity 等标量样式使用。
     *
     * @param value 任意有限数值
     * @return 三位小数的十进制文本
     */
    private static String number(double value) {
        return Double.toString(Math.round(value * 1000d) / 1000d);
    }

    /**
     * 生成水平位移的内联 transform；位移为零时返回 {@code none}，避免保留无意义的变换层。
     *
     * @param value 水平位移，单位文档 CSS 像素；正值向右
     * @return AUI 可解析的 transform 文本
     */
    private static String translateX(double value) {
        return Math.abs(value) < 0.0005d ? "none" : "translateX(" + pixels(value) + ")";
    }

    /**
     * 生成竖直位移的内联 transform；位移为零时返回 {@code none}，移除动画期间的变换层。
     *
     * @param value 竖直位移，单位文档 CSS 像素；正值向下
     * @return AUI 可解析的 transform 文本
     */
    private static String translateY(double value) {
        return Math.abs(value) < 0.0005d ? "none" : "translateY(" + pixels(value) + ")";
    }

    /**
     * 计算从动效起点到本帧经过的毫秒数。
     *
     * @param startNanos 动画起点纳秒时刻
     * @param nowNanos   本帧纳秒时刻，不早于起点
     * @return 经过的毫秒数，非负
     */
    private static double elapsedMillis(long startNanos, long nowNanos) {
        return (nowNanos - startNanos) / 1_000_000d;
    }

    /**
     * 把经过时间归一化为给定总时长的进度。
     *
     * @param elapsed  已过时间，单位毫秒；小于零按尚未开始处理
     * @param duration 动画总时长，单位毫秒；必须为正
     * @return 0 到 1 之间的线性进度
     */
    private static double progress(double elapsed, double duration) {
        if (elapsed <= 0d) return 0d;
        if (elapsed >= duration) return 1d;
        return elapsed / duration;
    }

    /**
     * 二次缓出曲线，用于透明度淡入：起始变化较快，接近终值时平稳收束。
     *
     * @param progress 0 到 1 之间的线性进度
     * @return 0 到 1 之间的缓出进度
     */
    private static double easeOutQuad(double progress) {
        double inverse = 1d - progress;
        return 1d - inverse * inverse;
    }

    /**
     * 三次缓出曲线，用于下落与标注滑入：快速离开起点，末段减速到位。
     *
     * @param progress 0 到 1 之间的线性进度
     * @return 0 到 1 之间的缓出进度
     */
    private static double easeOutCubic(double progress) {
        double inverse = 1d - progress;
        return 1d - inverse * inverse * inverse;
    }

    /**
     * 带轻微过冲的三次缓出曲线，用于锁定的机械夹紧：越过终点约 10% 后回落并停在 1。
     *
     * @param progress 0 到 1 之间的线性进度
     * @return 0 到 1 之间且中段略大于 1 的进度值
     */
    private static double easeOutBack(double progress) {
        double shifted = progress - 1d;
        double overshoot = BACK_OVERSHOOT + 1d;
        return 1d + overshoot * shifted * shifted * shifted + BACK_OVERSHOOT * shifted * shifted;
    }

    /** 一个已显示发现目标的入场起点与本帧可见标记；节点换位时沿用同一进度。 */
    private static final class FoundMotion {
        private final long startNanos;
        private long lastSeenFrame;

        /**
         * @param startNanos 目标首次作为发现态绘制时的纳秒时刻
         */
        private FoundMotion(long startNanos) {
            this.startNanos = startNanos;
        }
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
         * @param text       候选目标的显示名；未识别发现目标为空字符串；与上次相同时不写 DOM
         * @param left       定位盒左边缘的文档坐标
         * @param top        定位盒上边缘的文档坐标
         * @param identified 该接触此刻是否满足识别门；未识别时不显示发现态名称
         */
        private void show(String text, double left, double top, boolean identified) {
            style(node, "display", "block");
            place(node, left, top);
            style(name, "display", identified ? "block" : "none");
            if (!text.equals(label)) {
                label = text;
                name.setTextContent(text);
            }
        }
    }
}
