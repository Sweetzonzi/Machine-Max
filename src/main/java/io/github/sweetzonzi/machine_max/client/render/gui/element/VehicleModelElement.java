package io.github.sweetzonzi.machine_max.client.render.gui.element;

import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import cn.solarmoon.spark_core.compat.accelerated_rendering.ARCompat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.sighs.apricityui.event.MouseEvent;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.parser.Color;
import com.sighs.apricityui.render.Base;
import com.sighs.apricityui.render.FontDrawer;
import com.sighs.apricityui.render.Graph;
import com.sighs.apricityui.render.Mask;
import com.sighs.apricityui.render.Rect;
import com.sighs.apricityui.spi.AuiServices;
import com.sighs.apricityui.spi.FboHandle;
import com.sighs.apricityui.spi.MeshBuilder;
import com.sighs.apricityui.spi.MeshFormat;
import com.sighs.apricityui.spi.MeshMode;
import com.sighs.apricityui.style.Text;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.PaintDraft;
import java.util.UUID;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.render.MMRenderTypes;
import io.github.sweetzonzi.machine_max.client.render.gui.XrayOutline;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.SubsystemDurabilityColors;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.molang.HudVehicleSnapshot;
import io.github.sweetzonzi.machine_max.client.render.gui.seat.SeatMapLayout;
import io.github.sweetzonzi.machine_max.client.render.renderable.AuiHudAnimatable;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IAmmoSupplier;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ReactiveArmorSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Brightness;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class VehicleModelElement extends Element {
    public static final String TAG_NAME = "machinemax-vehicle-model";
    private static final int CURRENT = 0xFF6CFF6C;
    private static final int NEXT = 0xFF4FD1FF;
    private static final int EMPTY = 0xFFF2F6FA;
    private static final int OCCUPIED = 0xFFFFB020;
    private static final int UNAVAILABLE = 0xFF808080;
    private static final int FAILED = 0xFFFF4040;
    private static final int MODEL_COLOR = 0x26AEB9C4;
    private static final int HITBOX_ALPHA = 0xE6;
    private static final int MAINTENANCE_PART = 0xFFB0C1C9;
    private static final int MAINTENANCE_MODEL = 0xFF84909B;
    private static final float[] CLIP_RADII = {0f, 0f, 0f, 0f};
    private static final Color NUMBER_COLOR = new Color(0xFF0B1016);
    private static final Set<String> REPORTED_FAILURES = ConcurrentHashMap.newKeySet();
    private float headingYaw;
    @Nullable private AbstractSubsystem maintenanceTarget;
    @Nullable private WeaponSelectorPreviewState weaponPreview;
    @Nullable private FboHandle outlineSurface;
    private final MaintenancePreview maintenance = new MaintenancePreview();
    @Nullable private VehicleCore paintVehicle;
    @Nullable private PaintDraft paint;
    private Set<UUID> hoveredParts = Set.of();
    @Nullable private String sample;
    @Nullable private UUID picked;
    private boolean moved;
    private double startX, startY;
    private double pickX = Double.NaN, pickY;
    private boolean orbitBound;
    private boolean orbitDragging;
    private double orbitX;
    private double orbitY;

    public VehicleModelElement(Document document) {
        super(document, TAG_NAME);
    }

    /**
     * 客户端主线程将视口绑定到试涂草稿。候选缩略图复用离屏结果，鼠标交互由外层按钮处理。
     * @param car 目标车辆
     * @param draft 当前会话的试涂状态
     * @param candidate 候选键，交互视口为空
     */
    public void setPaintPreview(VehicleCore car, PaintDraft draft, @Nullable String candidate) {
        if (paintVehicle != car || paint != draft) maintenance.resetPaintView();
        if (paintVehicle != car || paint != draft || !java.util.Objects.equals(sample, candidate)) maintenance.close();
        paintVehicle = car;
        paint = draft;
        sample = candidate;
        if (candidate == null && !orbitBound) bindOrbit();
    }

    /**
     * 客户端主线程临时描出列表指向的实车部件，不改变编辑范围。
     * @param parts 需要描边的部件，空集表示按当前单件选择绘制
     */
    public void highlightPaintParts(Set<UUID> parts) {
        hoveredParts = Set.copyOf(parts);
    }

    /**
     * 主线程消费一次点选结果，避免在 AUI 绘制中重建列表。
     * @return 命中的部件实例，没有点击或点在空处时为空
     */
    @Nullable public UUID takePickedPart() {
        UUID result = picked;
        picked = null;
        return result;
    }

    /**
     * 在客户端主线程绑定现场菜单正在检查的设备。
     * 切换目标时结束当前拖动，首次绑定设备时注册旋转和缩放事件。
     *
     * @param target 正在检查的子系统；为 {@code null} 时不绘制维护预览
     */
    public void setMaintenanceTarget(@Nullable AbstractSubsystem target) {
        if (maintenanceTarget != target) orbitDragging = false;
        maintenanceTarget = target;
        if (target != null && !orbitBound) bindOrbit();
    }

    /**
     * 在客户端主线程绑定武器快切界面的多武器 3D 定位预览状态。
     * 支持任意 {@code IPartAssembly}（载具与 ARMS 机娘共用）及左键拖拽旋转、滚轮缩放、双击复位。
     */
    public void setWeaponPreview(@Nullable WeaponSelectorPreviewState state) {
        if (weaponPreview != state) orbitDragging = false;
        weaponPreview = state;
        if (state != null && !orbitBound) bindOrbit();
    }

    /**
     * 在客户端渲染线程释放维护预览的离屏缓冲。
     * 关闭页面、替换预览元素或重建缓冲时调用；没有缓冲时无操作。
     */
    public void releaseMaintenanceSurface() {
        maintenance.close();
    }

    /**
     * 载具状态图、武器快切和维护页在文档关闭或元素脱离时释放各自的离屏缓冲。
     * AUI 重载页面和动态替换模型标签也会走这个回调。
     */
    @Override
    public void onDisconnectedFromDocument() {
        super.onDisconnectedFromDocument();
        releaseOutlineSurface();
        releaseMaintenanceSurface();
    }

    /** 在客户端渲染线程释放本元素的部件轮廓缓冲，允许多次调用。 */
    public void releaseOutlineSurface() {
        if (outlineSurface == null) return;
        AuiServices.render().destroyBackgroundTarget(outlineSurface);
        outlineSurface = null;
    }

    /**
     * 在客户端主线程注册轨道预览的输入事件。
     * 左键拖动调整视角，双击复位，滚轮缩放并阻止宿主页面随之滚动。
     * 涂装视口将小于两个界面像素的单击交给部件拾取，拖动结束时保持选中范围。
     */
    private void bindOrbit() {
        orbitBound = true;
        addEventListener("mousedown", event -> {
            if ((maintenanceTarget == null && weaponPreview == null && paint == null) || !(event instanceof MouseEvent mouse)
                    || mouse.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return;
            orbitDragging = true;
            orbitX = mouse.clientX;
            orbitY = mouse.clientY;
            startX = orbitX;
            startY = orbitY;
            moved = mouse.clickCount == 2;
            if (mouse.clickCount == 2) {
                if (paint != null) maintenance.resetPaintView();
                else if (maintenanceTarget != null) maintenance.resetView();
                else if (weaponPreview != null) weaponPreview.resetView();
            }
            mouse.preventDefault();
        });
        addEventListener("mousemove", event -> {
            if (!orbitDragging || !(event instanceof MouseEvent mouse)) return;
            double dx = mouse.clientX - orbitX;
            double dy = mouse.clientY - orbitY;
            if (paint != null && !moved && Math.hypot(mouse.clientX - startX, mouse.clientY - startY) < 2) return;
            moved = true;
            if (maintenanceTarget != null || paint != null) maintenance.orbit(dx, dy);
            else if (weaponPreview != null) weaponPreview.orbit(dx, dy);
            orbitX = mouse.clientX;
            orbitY = mouse.clientY;
        });
        addEventListener("mouseup", event -> {
            if (event instanceof MouseEvent mouse && mouse.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                if (paint != null && orbitDragging && !moved && Math.hypot(mouse.clientX - startX, mouse.clientY - startY) < 2) {
                    pickX = mouse.clientX;
                    pickY = mouse.clientY;
                }
                orbitDragging = false;
            }
        });
        addEventListener("wheel", event -> {
            if ((maintenanceTarget == null && weaponPreview == null && paint == null) || !(event instanceof MouseEvent mouse)
                    || mouse.deltaY == 0d) return;
            double steps = -mouse.deltaY / 36d;
            if (maintenanceTarget != null || paint != null) maintenance.zoom(steps);
            else if (weaponPreview != null) weaponPreview.zoom(steps);
            mouse.preventDefault();
        });
    }

    /**
     * 在客户端渲染线程的 AUI 内容阶段绘制载具。
     * 优先绘制涂装或维护视口，其次绘制武器快切预览。HUD 快照只用于同一装配体。
     *
     * @param pose 当前 AUI 绘制位姿栈
     * @param phase AUI 当前绘制阶段；载具几何只在内容阶段提交
     */
    @Override
    public void drawPhase(PoseStack pose, Base.RenderPhase phase) {
        super.drawPhase(pose, phase);
        if (phase != Base.RenderPhase.BODY) return;
        var target = maintenanceTarget;
        var preview = weaponPreview;
        var context = AuiHudAnimatable.vehicleModelContext(getOwnerDocument());
        if (target == null && preview == null && context == null && paint == null) return;
        try {
            if (target != null || paint != null) {
                drawMaintenance(pose, target);
            } else if (preview != null && preview.assembly() != null) {
                drawWeaponPreview(pose, preview);
            } else if (context != null && context.runtime().host() instanceof AbstractSubsystem source
                    && source.getSubPart().part.assembly instanceof VehicleCore vehicle) {
                HudVehicleSnapshot snapshot = context.runtime().frame().vehicle();
                if (vehicle.getAssemblyId().equals(snapshot.assemblyId())) {
                    drawVehicle(pose, vehicle, context.partialTick(), snapshot);
                }
            }
        } catch (RuntimeException failure) {
            String source = paint != null ? "paint" : target != null ? "maintenance" : preview != null ? "weapon_selector"
                    : context == null ? "vehicle_model" : context.styleId().toString();
            if (REPORTED_FAILURES.add(source + ":" + failure.getClass().getName())) {
                MachineMax.LOGGER.warn("{} 的载具模型绘制失败", source, failure);
            }
        }
    }

    /**
     * 在客户端渲染线程为载具和标注建立共用的正交投影，并将两者裁剪在元素内容区内。
     * 缺少装配体边界、内容区为空或投影无效时跳过这一帧。
     *
     * @param pose 当前 AUI 绘制位姿栈
     * @param vehicle 当前装配的载具
     * @param partialTick 当前帧在相邻客户端 tick 间的插值比例
     * @param snapshot HUD 快照，用于绘制座位标记
     */
    private void drawVehicle(PoseStack pose, VehicleCore vehicle, float partialTick,
                             HudVehicleSnapshot snapshot) {
        var layout = SeatMapLayout.snapshot(vehicle);
        if (layout.reference() == null || layout.bounds() == null) return;

        Rect rect = Rect.of(this);
        Position position = rect.getContentPosition();
        var size = rect.box.innerSize();
        float x = (float) position.x;
        float y = (float) position.y;
        float width = (float) size.width();
        float height = (float) size.height();
        if (!(width > 0f && height > 0f && Float.isFinite(width) && Float.isFinite(height))) return;

        Matrix4f referenceToWorld = layout.reference().getWorldPositionMatrix(partialTick);
        Matrix4f worldToReference = new Matrix4f(referenceToWorld).invert();
        Matrix4f rotation;
        String orientation = getAttribute("orientation");
        if (orientation == null || orientation.isBlank() || orientation.equalsIgnoreCase("fixed")) {
            rotation = fixedRotation(angle("yaw", 0f));
        } else if (orientation.equalsIgnoreCase("heading")) {
            headingYaw = SeatMapLayout.relativeHeadingYaw(referenceToWorld,
                    Minecraft.getInstance().gameRenderer.getMainCamera().getYRot(), headingYaw);
            rotation = fixedRotation(headingYaw + angle("yaw", 0f));
        } else if (orientation.equalsIgnoreCase("camera")) {
            rotation = SeatMapLayout.cameraRelativeRotation(referenceToWorld,
                    Minecraft.getInstance().gameRenderer.getMainCamera().rotation());
        } else throw new IllegalArgumentException("未知载具模型 orientation: " + orientation);
        Matrix4f projection = layout.bounds().projection(worldToReference, x, y, width, height, rotation);
        if (!projection.isFinite()) return;

        Base.commitDraws();
        Mask.pushMask(pose, x, y, width, height, CLIP_RADII);
        try {
            boolean damage = Boolean.parseBoolean(getAttribute("damage")) && MMClientConfig.isSeatMapDamageLayerEnabled();
            drawMonochromeXray(pose, layout, projection, partialTick, MODEL_COLOR);
            if (damage) {
                // 按 HUD 布局的实际缩放分配编号纹理，部件分界线位于子系统和座位标记下方。
                var document = getOwnerDocument();
                float pixelScale = (float) (Math.max(document.getViewportScaleX(), document.getViewportScaleY())
                        * Minecraft.getInstance().getWindow().getGuiScale());
                drawPartSilhouetteOutlines(pose, layout, projection, partialTick, MODEL_COLOR,
                        .60f, .32f, .36f, x, y, width, height, pixelScale);
                drawDetailGeometry(pose, layout, projection, partialTick, null);
            } else {
                releaseOutlineSurface();
            }
            if (Boolean.parseBoolean(getAttribute("markers"))) {
                drawMarkers(pose, layout, snapshot, projection, partialTick);
            }
        } finally {
            Mask.popMask(pose, x, y, width, height, CLIP_RADII);
        }
    }

    /**
     * 在客户端渲染线程绘制武器快切界面的无外框单色 3D 载体投影、发射点靶标、
     * 激活槽反白编号（1/2/3/4）与可选受击箱线框，并把本帧悬停武器的投影发射点回写供折线元素使用。
     */
    private void drawWeaponPreview(PoseStack pose, WeaponSelectorPreviewState state) {
        var assembly = state.assembly();
        if (assembly == null) {
            state.setProjectedHoveredMuzzles(List.of());
            return;
        }
        var layout = SeatMapLayout.snapshot(assembly);
        if (layout.reference() == null || layout.bounds() == null) {
            state.setProjectedHoveredMuzzles(List.of());
            return;
        }

        Rect rect = Rect.of(this);
        Position position = rect.getContentPosition();
        var size = rect.box.innerSize();
        float x = (float) position.x;
        float y = (float) position.y;
        float width = (float) size.width();
        float height = (float) size.height();
        if (!(width > 0f && height > 0f && Float.isFinite(width) && Float.isFinite(height))) {
            state.setProjectedHoveredMuzzles(List.of());
            return;
        }

        float partialTick = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        Matrix4f referenceToWorld = layout.reference().getWorldPositionMatrix(partialTick);
        Matrix4f worldToReference = new Matrix4f(referenceToWorld).invert();
        if (!worldToReference.isFinite()) {
            state.setProjectedHoveredMuzzles(List.of());
            return;
        }

        if (!state.isAutoPresetInitialized()) {
            state.applyAutoPreset(resolveAutoPreset(layout.bounds(), worldToReference, state, partialTick));
        }

        long nowNs = System.nanoTime();
        state.stepFrame(nowNs);
        float openAlpha = state.openProgress(nowNs);
        float hoverDim = state.hoverBlend();
        float hoverLockT = state.hoverAnimProgress(nowNs);

        Matrix4f rotation = new Matrix4f()
                .rotateX((float) Math.toRadians(state.renderPitch(nowNs)))
                .rotateY((float) Math.toRadians(state.renderYaw(nowNs)));
        // 留出 8px 内边距，确保加粗屏幕空间外轮廓线与暗墨衬边不被离屏 FBO 边缘裁切
        float pad = Math.min(8f, Math.min(width, height) * 0.04f);
        float fitWidth = Math.max(1f, (width - pad * 2f) * state.renderZoom(nowNs));
        float fitHeight = Math.max(1f, (height - pad * 2f) * state.renderZoom(nowNs));
        Matrix4f projection = layout.bounds().projection(
                worldToReference,
                x + (width - fitWidth) * 0.5f,
                y + (height - fitHeight) * 0.5f,
                fitWidth,
                fitHeight,
                rotation
        );
        if (!projection.isFinite()) {
            state.setProjectedHoveredMuzzles(List.of());
            return;
        }

        int silhouetteRgb = scaleRgb(state.accentRgb(), 0.72f);
        int silhouetteAlpha = Math.clamp(Math.round(lerp(0x1E, 0x13, hoverDim) * openAlpha), 0, 255);
        int silhouetteColor = (silhouetteAlpha << 24) | silhouetteRgb;
        Set<AbstractSubsystem> weaponSubsystems = collectWeaponSubsystems(state);
        List<WeaponSelectorGeometry.Point2f> projectedHovered = new ArrayList<>();

        Base.commitDraws();
        Mask.pushMask(pose, x, y, width, height, CLIP_RADII);
        try {
            // 第一层：纯单色轻透 X-ray 车体（Part 内部填充不染耐久色，避免与内部子系统色块混杂；耐久仅由 Part 轮廓表达）
            drawMonochromeXray(pose, layout, projection, partialTick, silhouetteColor);
            // 第一点五层：加粗 Part 级耐久着色轮廓（分辨率自适应 ~2px 逻辑线宽 + Part 间双侧本色分界 + 外侧暗墨衬边）
            drawPartSilhouetteOutlines(
                    pose, layout, projection, partialTick, state.accentRgb(),
                    lerp(0.88f, 0.44f, hoverDim) * openAlpha,
                    lerp(0.56f, 0.28f, hoverDim) * openAlpha,
                    lerp(0.58f, 0.34f, hoverDim) * openAlpha,
                    x, y, width, height,
                    getOwnerDocument().getViewport().renderScale() * (float) Minecraft.getInstance().getWindow().getGuiScale());
            // 第一点七五层：非武器子系统 HitBox 分级透显（完好极轻幽灵底色、受损/损毁按渐进耐久色自动浮出）
            drawNonWeaponSubsystemBones(pose, layout, state, projection, partialTick, weaponSubsystems, hoverDim, openAlpha);
            // 第二层：各候选武器发射器及关联弹药架的实心 HitBox 骨骼（按渐进耐久色与 待命→激活→悬停 分级）
            drawWeaponInternalBones(pose, state, projection, partialTick, hoverDim, openAlpha);
            // 第三层：重损/损毁非武器子系统描边、武器受击箱 1px 描边、发射点靶标、枪口朝向线、悬停弹药架微标与激活槽编号
            drawWeaponMarkers(pose, layout, state, projection, partialTick, x, y, width, height,
                    weaponSubsystems, hoverDim, openAlpha, hoverLockT, projectedHovered);
        } finally {
            Mask.popMask(pose, x, y, width, height, CLIP_RADII);
        }
        state.setProjectedHoveredMuzzles(projectedHovered);
    }

    private static float lerp(float from, float to, float t) {
        return from + (to - from) * Math.clamp(t, 0f, 1f);
    }

    private static int scaleRgb(int rgb, float factor) {
        int r = Math.clamp(Math.round(((rgb >>> 16) & 255) * factor), 0, 255);
        int g = Math.clamp(Math.round(((rgb >>> 8) & 255) * factor), 0, 255);
        int b = Math.clamp(Math.round((rgb & 255) * factor), 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    private static WeaponSelectorGeometry.ViewPreset resolveAutoPreset(
            SeatMapLayout.Bounds bounds, Matrix4f worldToReference,
            WeaponSelectorPreviewState state, float partialTick) {
        List<Vector3f> corners = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            corners.add(new Vector3f(
                    bounds.centerX() + ((i & 1) == 0 ? -bounds.halfX() : bounds.halfX()),
                    bounds.centerY() + ((i & 2) == 0 ? -bounds.halfY() : bounds.halfY()),
                    bounds.centerZ() + ((i & 4) == 0 ? -bounds.halfZ() : bounds.halfZ())
            ));
        }
        List<Vector3f> centroids = new ArrayList<>();
        for (WeaponControllerSubsystem wc : state.candidates()) {
            Vector3f sum = new Vector3f();
            int count = 0;
            for (LauncherSubsystem launcher : wc.getAllBoundLaunchers()) {
                Vector3f pos = SeatMapLayout.launcherMuzzleWorldPosition(launcher, partialTick);
                if (pos == null) continue;
                Vector3f local = worldToReference.transformPosition(new Vector3f(pos));
                if (local.isFinite()) {
                    sum.add(local);
                    count++;
                }
            }
            if (count > 0) centroids.add(sum.div(count));
        }
        return WeaponSelectorGeometry.pickBestView(corners, centroids, state.humanoidFallback());
    }

    /**
     * 渲染线程通过独立深度缓冲确定可见表面，再用 {@link MMRenderTypes#xrayOutlineShader} 合成轮廓。
     * 透视图按部件编号和子零件耐久区分边界。涂装界面按悬停或选中范围描边，点击帧只读回命中编号。
     *
     * @param pose AUI 合成使用的位姿栈
     * @param layout 本帧载具部件和边界快照
     * @param projection 与车模共用的世界到视口变换
     * @param partialTick 刻间插值系数，范围为 0 到 1
     * @param outlineRgb 轮廓的 24 位 RGB 颜色
     * @param outerAlpha 外轮廓不透明度，范围为 0 到 1
     * @param partSeamAlpha 部件分界线不透明度，范围为 0 到 1
     * @param haloAlpha 外侧衬边不透明度，范围为 0 到 1
     * @param x 视口左边界，单位为界面像素
     * @param y 视口上边界，单位为界面像素
     * @param width 视口宽度，单位为界面像素，须大于零
     * @param height 视口高度，单位为界面像素，须大于零
     * @param pixelScale 每个布局像素对应的离屏采样数，取正值
     */
    private void drawPartSilhouetteOutlines(PoseStack pose, SeatMapLayout.Snapshot layout,
                                            Matrix4f projection, float partialTick,
                                            int outlineRgb,
                                            float outerAlpha, float partSeamAlpha, float haloAlpha,
                                            float x, float y, float width, float height,
                                            float pixelScale) {
        ShaderInstance shader = MMRenderTypes.xrayOutlineShader;
        if (shader == null) return;
        var render = AuiServices.render();
        float pixelsPerUnit = Math.min(pixelScale, 2048f / Math.max(width, height));
        int pixelWidth = Math.max(1, (int) Math.ceil(width * pixelsPerUnit));
        int pixelHeight = Math.max(1, (int) Math.ceil(height * pixelsPerUnit));
        var bounds = layout.bounds();
        float depthScale = new Vector3f(projection.m02(), projection.m12(), projection.m22()).length();
        float depth = Math.max(128f, 1.5f * depthScale * new Vector3f(bounds.halfX(), bounds.halfY(), bounds.halfZ()).length());
        var savedProjection = new Matrix4f(render.getProjectionMatrix());
        try (var ignored = render.pushBackgroundTarget(null)) {
            if (outlineSurface == null || outlineSurface.width != pixelWidth || outlineSurface.height != pixelHeight) {
                releaseOutlineSurface();
                outlineSurface = render.createOffscreenTarget(pixelWidth, pixelHeight, true);
            }
            render.setDepthMask(true);
            render.clear(outlineSurface, 0f, 0f, 0f, 0f);
            render.bindWrite(outlineSurface, true);
            render.setProjectionMatrix(new Matrix4f().setOrtho(0f, width, 0f, height, 0.1f, 2f * depth));
            render.setModelViewMatrix(new Matrix4f().translation(0f, 0f, -depth));
            render.setShaderColor(1f, 1f, 1f, 1f);

            if (paint != null) {
                boolean picking = Double.isFinite(pickX);
                drawPaintMask(layout, new Matrix4f().translation(-x, -y, 0f).mul(projection),
                        partialTick, x, y, width, height);
                if (picking) return;
            } else {
                var renderType = MMRenderTypes.MAINTENANCE_SOLID;
                var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
                VertexConsumer buffer = buffers.getBuffer(renderType);
                try {
                    emitPartIdGeometry(new PoseStack(), layout,
                            new Matrix4f().translation(-x, -y, 0f).mul(projection),
                            partialTick, buffer);
                } finally {
                    buffers.endBatch(renderType);
                }
            }
        } finally {
            render.setProjectionMatrix(savedProjection);
        }

        XrayOutline.configure(shader, outlineSurface.width, outlineSurface.height, pixelsPerUnit,
                outlineRgb, outerAlpha, partSeamAlpha, haloAlpha);

        try (var ignored = render.pushFilterRenderState()) {
            render.disableDepthTest();
            render.setDepthMask(false);
            render.bindColorTexture(outlineSurface, 0);
            render.setShader(shader);
            render.enableBlend();
            render.setBlendFuncSeparate(
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            Matrix4f quadMat = new Matrix4f(pose.last().pose()).translate(x, y, 0f);
            MeshBuilder mesh = render.beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            mesh.vertexUV(quadMat, 0f, height, 0f, 0f, 1f);
            mesh.vertexUV(quadMat, width, height, 0f, 1f, 1f);
            mesh.vertexUV(quadMat, width, 0f, 0f, 1f, 0f);
            mesh.vertexUV(quadMat, 0f, 0f, 0f, 0f, 0f);
            mesh.submit();
        }
    }

    /**
     * 渲染线程按实际底图的镂空区域绘制部件标识。常规帧只标记悬停或选中的部件，其他部件写零并参与遮挡。
     * 点击时给每件分配临时编号，只读回一个像素。离屏目标按 GUI 坐标从纹理下边开始绘制。
     * @param layout 本帧载具快照
     * @param projection 世界到离屏目标的变换
     * @param partialTick 帧插值
     * @param x 左边界，界面像素
     * @param y 上边界，界面像素
     * @param width 正的视口宽度
     * @param height 正的视口高度
     */
    private void drawPaintMask(SeatMapLayout.Snapshot layout, Matrix4f projection, float partialTick,
                               float x, float y, float width, float height) {
        boolean picking = Double.isFinite(pickX);
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        PoseStack stack = new PoseStack();
        stack.mulPose(projection);
        int index = 0;
        try {
            for (var sub : layout.subParts()) {
                index++;
                var part = sub.part;
                var model = part.getModelController().getModel();
                if (model == null) continue;
                var transform = sub.getRenderWorldPositionMatrix(partialTick);
                if (!transform.isFinite()) continue;
                boolean highlight = hoveredParts.isEmpty() ? part.uuid.equals(paint.selected()) : hoveredParts.contains(part.uuid);
                int id = picking ? index : highlight ? 1 : 0;
                var key = paint.preview(part.uuid);
                var texture = part.variant.getTexture(key == null ? part.textureName : key);
                var buffer = buffers.getBuffer(MMRenderTypes.PAINT_MASK.apply(texture));
                stack.pushPose();
                stack.mulPose(transform);
                for (OBone bone : sub.getBones().values()) {
                    ModelRenderHelperKt.render(bone, model.getPose(), stack, buffer,
                            Brightness.FULL_BRIGHT.pack(), OverlayTexture.NO_OVERLAY,
                            XrayOutline.idColor(id, 255), partialTick, false, true);
                }
                stack.popPose();
            }
        } finally {
            buffers.endBatch();
        }
        if (!picking) return;
        // 按缓冲的实际尺寸换算点击位置，使拾取与缩放后的车模对齐。
        int px = (int) Math.floor((pickX - x) / width * outlineSurface.width);
        int py = (int) Math.floor((pickY - y) / height * outlineSurface.height);
        pickX = Double.NaN;
        if (px < 0 || py < 0 || px >= outlineSurface.width || py >= outlineSurface.height) return;
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        try (var memory = MemoryStack.stackPush()) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
            var pixel = memory.malloc(4);
            GL11.glReadPixels(px, py, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
            int id = Byte.toUnsignedInt(pixel.get(0)) | Byte.toUnsignedInt(pixel.get(1)) << 8;
            if (id > 0 && id <= layout.subParts().size()) picked = layout.subParts().get(id - 1).part.uuid;
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
        }
    }

    private static void emitPartIdGeometry(PoseStack pose, SeatMapLayout.Snapshot layout,
                                           Matrix4f projection, float partialTick, VertexConsumer buffer) {
        Map<AbstractPart<?>, Integer> partIds = new IdentityHashMap<>();
        int nextId = 1;
        pose.pushPose();
        try {
            pose.mulPose(projection);
            for (SubPart sub : layout.subParts()) {
                var part = sub.getPart();
                var model = part.getModelController().getModel();
                if (model == null) continue;
                var transform = sub.getRenderWorldPositionMatrix(partialTick);
                if (!transform.isFinite()) continue;
                Integer assigned = partIds.get(part);
                if (assigned == null) {
                    assigned = nextId;
                    partIds.put(part, assigned);
                    nextId = nextId < 0xFFFE ? nextId + 1 : 1;
                }
                int idColor = XrayOutline.idColor(assigned, XrayOutline.healthByte(sub));
                pose.pushPose();
                try {
                    pose.mulPose(transform);
                    for (OBone bone : sub.getBones().values()) {
                        ModelRenderHelperKt.render(bone, model.getPose(), pose, buffer,
                                Brightness.FULL_BRIGHT.pack(), OverlayTexture.NO_OVERLAY,
                                idColor, partialTick, false, true);
                    }
                } finally {
                    pose.popPose();
                }
            }
        } finally {
            pose.popPose();
        }
    }

    /** 按与 AUI 载具状态预览相同的 SOLID_XRAY 通道绘制纯单色轻透车体，避免 Part 填充色与子系统耐久色块混杂。 */
    private static void drawMonochromeXray(PoseStack pose, SeatMapLayout.Snapshot layout,
                                           Matrix4f projection, float partialTick, int argbColor) {
        var renderType = MMRenderTypes.solidXray();
        boolean hasAR = ARCompat.INSTANCE.getIS_LOADED();
        if (hasAR && ARCompat.INSTANCE.tryDrawHudBones(renderType, buffer ->
                emitMonochromeGeometry(pose, layout, projection, partialTick, argbColor, buffer, false))) {
            return;
        }
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        VertexConsumer buffer = buffers.getBuffer(renderType);
        try {
            emitMonochromeGeometry(pose, layout, projection, partialTick, argbColor, buffer, hasAR);
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static void emitMonochromeGeometry(PoseStack pose, SeatMapLayout.Snapshot layout,
                                               Matrix4f projection, float partialTick, int argbColor,
                                               VertexConsumer buffer, boolean skipAcceleration) {
        pose.pushPose();
        try {
            pose.mulPose(projection);
            for (SubPart sub : layout.subParts()) {
                var model = sub.getPart().getModelController().getModel();
                if (model == null) continue;
                var transform = sub.getRenderWorldPositionMatrix(partialTick);
                if (!transform.isFinite()) continue;
                pose.pushPose();
                try {
                    pose.mulPose(transform);
                    for (OBone bone : sub.getBones().values()) {
                        ModelRenderHelperKt.render(bone, model.getPose(), pose, buffer,
                                Brightness.FULL_BRIGHT.pack(), OverlayTexture.NO_OVERLAY,
                                argbColor, partialTick, false, skipAcceleration);
                    }
                } finally {
                    pose.popPose();
                }
            }
        } finally {
            pose.popPose();
        }
    }

    private static Set<AbstractSubsystem> collectWeaponSubsystems(WeaponSelectorPreviewState state) {
        Set<AbstractSubsystem> set = Collections.newSetFromMap(new IdentityHashMap<>());
        for (WeaponControllerSubsystem wc : state.candidates()) {
            set.addAll(wc.getAllBoundLaunchers());
            set.addAll(wc.getAllBoundAmmoSuppliers());
        }
        return set;
    }

    /**
     * 绘制非武器子系统（引擎、传动、炮塔驱动、装弹机、观瞄、座椅、机娘中枢、引爆爆反等）的 HitBox：
     * 完好态仅作极轻幽灵底色不抢武器主次（完好爆反瓦跳过以免覆盖车体）；一旦受损/损毁按渐进耐久色自动提亮浮出。
     */
    private static void drawNonWeaponSubsystemBones(PoseStack pose, SeatMapLayout.Snapshot layout,
                                                    WeaponSelectorPreviewState state, Matrix4f projection,
                                                    float partialTick, Set<AbstractSubsystem> weaponSubsystems,
                                                    float hoverDim, float openAlpha) {
        List<AbstractSubsystem> healthy = new ArrayList<>();
        List<AbstractSubsystem> damaged = new ArrayList<>();
        Set<AbstractSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (SubPart sub : layout.subParts()) {
            if (sub.isRemoved) continue;
            for (AbstractSubsystem subsystem : sub.ownSubsystems()) {
                if (weaponSubsystems.contains(subsystem) || !seen.add(subsystem)) continue;
                if (subsystem instanceof BasicSubsystem basic && basic.isHidden()) continue;
                if (sub.getPart().findHitBoxes(subsystem).isEmpty()) continue;
                float health = WeaponSelectorPreviewState.subsystemHealthRatio(subsystem);
                if (health >= WeaponSelectorPreviewState.INTACT_RATIO_THRESHOLD) {
                    if (subsystem instanceof ReactiveArmorSubsystem) continue;
                    healthy.add(subsystem);
                } else {
                    damaged.add(subsystem);
                }
            }
        }
        if (healthy.isEmpty() && damaged.isEmpty()) return;

        var renderType = MMRenderTypes.solidXray();
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        VertexConsumer buffer = buffers.getBuffer(renderType);
        try {
            int ghostAlpha = Math.clamp(Math.round(lerp(0x1E, 0x0C, hoverDim) * openAlpha), 0, 255);
            int ghostColor = (ghostAlpha << 24) | scaleRgb(state.accentRgb(), 0.56f);
            for (AbstractSubsystem subsystem : healthy) {
                emitSubsystemHitboxBones(pose, projection, subsystem, partialTick, ghostColor, buffer);
            }
            for (AbstractSubsystem subsystem : damaged) {
                float health = WeaponSelectorPreviewState.subsystemHealthRatio(subsystem);
                int fillColor = nonWeaponFaultFillColor(state.accentRgb(), health, hoverDim, openAlpha);
                emitSubsystemHitboxBones(pose, projection, subsystem, partialTick, fillColor, buffer);
            }
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static int nonWeaponFaultFillColor(int accentRgb, float healthRatio, float hoverDim, float openAlpha) {
        int rgb = WeaponSelectorPreviewState.durabilityRgb(healthRatio, accentRgb);
        if (healthRatio <= 0f) {
            int a = Math.clamp(Math.round(lerp(0x7A, 0x48, hoverDim) * openAlpha), 0, 255);
            return (a << 24) | scaleRgb(rgb, 0.92f);
        }
        if (healthRatio < 0.50f) {
            int a = Math.clamp(Math.round(lerp(0x64, 0x3A, hoverDim) * openAlpha), 0, 255);
            return (a << 24) | scaleRgb(rgb, 0.86f);
        }
        int a = Math.clamp(Math.round(lerp(0x46, 0x24, hoverDim) * openAlpha), 0, 255);
        return (a << 24) | scaleRgb(rgb, 0.80f);
    }

    /**
     * 在轻透车体之上绘制各候选武器发射器与关联弹药架的实心 HitBox 骨骼。
     * 绘制顺序固定为「待命 → 激活 → 悬停」、每台武器内先画弹药架再画发射器，确保主次清晰且悬停目标永远压在最上层。
     */
    private static void drawWeaponInternalBones(PoseStack pose, WeaponSelectorPreviewState state,
                                                Matrix4f projection, float partialTick,
                                                float hoverDim, float openAlpha) {
        WeaponControllerSubsystem hovered = state.hoveredWeapon();
        List<WeaponControllerSubsystem> ordered = orderedWeaponCandidates(state);
        if (ordered.isEmpty()) return;

        var renderType = MMRenderTypes.solidXray();
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        VertexConsumer buffer = buffers.getBuffer(renderType);
        try {
            for (WeaponControllerSubsystem wc : ordered) {
                boolean isHover = wc == hovered;
                String slotBadge = state.activeSlotBadges().get(wc);
                boolean isActive = slotBadge != null && !slotBadge.isEmpty();

                AmmoBelt effectiveBelt = state.effectiveBelt(wc);
                boolean multiBelt = wc.getAvailableBelts().size() > 1 && effectiveBelt != null;

                // 先画关联弹药架（略暗一档，多弹种时区分当前有效弹种架与备用弹种架；受损/损毁走连续渐进耐久色）
                for (AbstractSubsystem rack : wc.getAllBoundAmmoSuppliers()) {
                    float rackHealth = WeaponSelectorPreviewState.subsystemHealthRatio(rack);
                    boolean beltPrimary = !multiBelt || isPrimaryBeltSupplier(rack, effectiveBelt);
                    int rackColor = weaponRackFillColor(state.accentRgb(), rackHealth, isHover, isActive, hoverDim, openAlpha, beltPrimary);
                    emitSubsystemHitboxBones(pose, projection, rack, partialTick, rackColor, buffer);
                }
                // 再画发射器本体（最亮最实，压在弹药架与车体之上；受损/损毁走连续渐进耐久色）
                for (LauncherSubsystem launcher : wc.getAllBoundLaunchers()) {
                    float launcherHealth = WeaponSelectorPreviewState.subsystemHealthRatio(launcher);
                    int launcherColor = weaponLauncherFillColor(state.accentRgb(), launcherHealth, isHover, isActive, hoverDim, openAlpha);
                    emitSubsystemHitboxBones(pose, projection, launcher, partialTick, launcherColor, buffer);
                }
            }
        } finally {
            buffers.endBatch(renderType);
        }
    }

    private static List<WeaponControllerSubsystem> orderedWeaponCandidates(WeaponSelectorPreviewState state) {
        WeaponControllerSubsystem hovered = state.hoveredWeapon();
        List<WeaponControllerSubsystem> standby = new ArrayList<>();
        List<WeaponControllerSubsystem> active = new ArrayList<>();
        for (WeaponControllerSubsystem wc : state.candidates()) {
            if (wc == hovered) continue;
            String badge = state.activeSlotBadges().get(wc);
            if (badge != null && !badge.isEmpty()) active.add(wc);
            else standby.add(wc);
        }
        List<WeaponControllerSubsystem> ordered = new ArrayList<>(state.candidates().size());
        ordered.addAll(standby);
        ordered.addAll(active);
        if (hovered != null && state.candidates().contains(hovered)) {
            ordered.add(hovered);
        }
        return ordered;
    }

    private static boolean isPrimaryBeltSupplier(AbstractSubsystem rack, AmmoBelt selectedBelt) {
        if (!(rack instanceof IAmmoSupplier supplier)) return true;
        AmmoBelt spec = supplier.getDeliverySpec();
        return spec == null || spec.equals(selectedBelt);
    }

    private static int weaponLauncherFillColor(int accentRgb, float healthRatio,
                                               boolean isHover, boolean isActive,
                                               float hoverDim, float openAlpha) {
        int rgb = WeaponSelectorPreviewState.durabilityRgb(healthRatio, accentRgb);
        boolean fault = healthRatio < WeaponSelectorPreviewState.INTACT_RATIO_THRESHOLD;
        if (isHover) {
            int a = Math.clamp(Math.round(0xB8 * openAlpha), 0, 255);
            return (a << 24) | scaleRgb(rgb, fault ? 0.96f : 0.86f);
        }
        float baseAlpha = isActive ? 0x96 : (fault ? 0x86 : 0x38);
        float dimAlpha = fault ? 0x56 : (isActive ? 0x24 : 0x16);
        float baseScale = isActive ? (fault ? 0.94f : 0.82f) : (fault ? 0.88f : 0.62f);
        float dimScale = fault ? 0.82f : 0.62f;
        int a = Math.clamp(Math.round(lerp(baseAlpha, dimAlpha, hoverDim) * openAlpha), 0, 255);
        return (a << 24) | scaleRgb(rgb, lerp(baseScale, dimScale, hoverDim));
    }

    private static int weaponRackFillColor(int accentRgb, float healthRatio,
                                           boolean isHover, boolean isActive,
                                           float hoverDim, float openAlpha, boolean beltPrimary) {
        int rgb = WeaponSelectorPreviewState.durabilityRgb(healthRatio, accentRgb);
        boolean fault = healthRatio < WeaponSelectorPreviewState.INTACT_RATIO_THRESHOLD;
        if (isHover) {
            float alpha = (beltPrimary || fault) ? 0x88 : 0x4C;
            float scale = (beltPrimary || fault) ? (fault ? 0.86f : 0.62f) : 0.50f;
            int a = Math.clamp(Math.round(alpha * openAlpha), 0, 255);
            return (a << 24) | scaleRgb(rgb, scale);
        }
        float baseAlpha = isActive ? ((beltPrimary || fault) ? 0x6C : 0x34) : (fault ? 0x62 : 0x20);
        float dimAlpha = fault ? 0x42 : 0x14;
        float baseScale = isActive ? ((beltPrimary || fault) ? (fault ? 0.84f : 0.58f) : 0.48f) : (fault ? 0.80f : 0.50f);
        float dimScale = fault ? 0.76f : 0.48f;
        int a = Math.clamp(Math.round(lerp(baseAlpha, dimAlpha, hoverDim) * openAlpha), 0, 255);
        return (a << 24) | scaleRgb(rgb, lerp(baseScale, dimScale, hoverDim));
    }

    private static void emitSubsystemHitboxBones(PoseStack pose, Matrix4f projection, AbstractSubsystem subsystem,
                                                 float partialTick, int argbColor, VertexConsumer buffer) {
        var part = subsystem.getSubPart().getPart();
        for (HitBox box : part.findHitBoxes(subsystem)) {
            SubPart host = box.getSubPart();
            if (host.isRemoved) continue;
            var model = host.getPart().getModelController().getModel();
            if (model == null) continue;
            OBone bone = host.getBones().get(box.getHitBoxKey());
            if (bone == null || bone.getCubes().isEmpty()) continue;
            var transform = host.getRenderWorldPositionMatrix(partialTick);
            if (!transform.isFinite()) continue;
            pose.pushPose();
            try {
                pose.mulPose(projection);
                pose.mulPose(transform);
                ModelRenderHelperKt.render(bone, model.getPose(), pose, buffer,
                        Brightness.FULL_BRIGHT.pack(), OverlayTexture.NO_OVERLAY,
                        argbColor, partialTick, true, true);
            } finally {
                pose.popPose();
            }
        }
    }

    private static void drawWeaponMarkers(PoseStack pose, SeatMapLayout.Snapshot layout,
                                          WeaponSelectorPreviewState state,
                                          Matrix4f projection, float partialTick,
                                          float x, float y, float width, float height,
                                          Set<AbstractSubsystem> weaponSubsystems,
                                          float hoverDim, float openAlpha, float hoverLockT,
                                          List<WeaponSelectorGeometry.Point2f> projectedHovered) {
        WeaponControllerSubsystem hovered = state.hoveredWeapon();
        List<WeaponControllerSubsystem> ordered = orderedWeaponCandidates(state);
        Matrix4f gui = pose.last().pose();
        pose.pushPose();
        try {
            pose.translate(0f, 0f, 0.02f);
            drawNonWeaponFaultOutlines(gui, layout, state, projection, partialTick, weaponSubsystems, hoverDim, openAlpha);
            Text badgeText = new Text();
            badgeText.fontSize = 11;
            badgeText.lineHeight = 12;
            badgeText.color = new Color(WeaponSelectorPreviewState.DEFAULT_DARK_INK);

            for (WeaponControllerSubsystem wc : ordered) {
                boolean isHover = wc == hovered;
                String slotBadge = state.activeSlotBadges().get(wc);
                boolean isActive = slotBadge != null && !slotBadge.isEmpty();

                // 关联弹药架描边 + 悬停态微标（常态不挂文字，保持画面干净；受损/损毁弹药架始终保留异常描边）
                AmmoBelt effectiveBelt = state.effectiveBelt(wc);
                boolean multiBelt = wc.getAvailableBelts().size() > 1 && effectiveBelt != null;
                List<float[]> placedRackLabelRects = isHover ? new ArrayList<>() : null;
                for (AbstractSubsystem rack : wc.getAllBoundAmmoSuppliers()) {
                    float rackHealth = WeaponSelectorPreviewState.subsystemHealthRatio(rack);
                    var rackSeverity = WeaponSelectorPreviewState.severityForRatio(rackHealth);
                    boolean rackFault = rackHealth < WeaponSelectorPreviewState.INTACT_RATIO_THRESHOLD;
                    boolean beltPrimary = !multiBelt || isPrimaryBeltSupplier(rack, effectiveBelt);
                    int rackRgb = WeaponSelectorPreviewState.durabilityRgb(rackHealth, state.accentRgb());
                    float rackOutlineAlpha;
                    if (isHover) {
                        rackOutlineAlpha = ((beltPrimary || rackFault) ? 0.84f : 0.40f) * openAlpha;
                    } else if (rackFault) {
                        rackOutlineAlpha = lerp(isActive ? 0.82f : 0.72f, 0.45f, hoverDim) * openAlpha;
                    } else if (isActive && beltPrimary) {
                        rackOutlineAlpha = lerp(0.48f, 0f, hoverDim) * openAlpha;
                    } else {
                        rackOutlineAlpha = 0f;
                    }
                    int rackOutline = rackOutlineAlpha > 0.01f ? WeaponSelectorPreviewState.argb(rackRgb, rackOutlineAlpha) : 0;

                    var part = rack.getSubPart().getPart();
                    List<HitBox> rackBoxes = part.findHitBoxes(rack);
                    float sumX = 0f, sumY = 0f;
                    int anchorCount = 0;
                    for (HitBox box : rackBoxes) {
                        if (rackOutline != 0) {
                            MaintenanceModelAnnotations.drawHitboxOutline(
                                    gui, projection, box.getSubPart(), box, partialTick, rackOutline);
                        }
                        if (isHover) {
                            var pt = box.point(partialTick);
                            Vector3f doc = projection.transformPosition((float) pt.x, (float) pt.y, (float) pt.z, new Vector3f());
                            if (doc.isFinite()) {
                                sumX += doc.x;
                                sumY += doc.y;
                                anchorCount++;
                            }
                        }
                    }
                    if (isHover && anchorCount > 0 && hoverLockT > 0.05f) {
                        String microText = formatRackMicroLabel(rack, rackSeverity);
                        if (!microText.isEmpty()) {
                            drawRackMicroLabel(pose, gui, microText, sumX / anchorCount, sumY / anchorCount,
                                    rackRgb, beltPrimary || rackFault, hoverLockT * openAlpha,
                                    x, y, width, height, placedRackLabelRects);
                        }
                    }
                }

                boolean badgeDrawn = false;
                for (LauncherSubsystem launcher : wc.getAllBoundLaunchers()) {
                    float launcherHealth = WeaponSelectorPreviewState.subsystemHealthRatio(launcher);
                    boolean launcherFault = launcherHealth < WeaponSelectorPreviewState.INTACT_RATIO_THRESHOLD;
                    boolean launcherDestroyed = launcherHealth <= 0f;
                    int launcherRgb = WeaponSelectorPreviewState.durabilityRgb(launcherHealth, state.accentRgb());

                    float markerAlpha = (isHover
                            ? 1.0f
                            : lerp(isActive || launcherFault ? 0.96f : 0.44f, launcherFault ? 0.56f : 0.28f, hoverDim)) * openAlpha;
                    int markerColor = WeaponSelectorPreviewState.argb(launcherRgb, markerAlpha);
                    float outlineAlpha = (isHover
                            ? 1.0f
                            : lerp(isActive || launcherFault ? 0.90f : 0.32f, launcherFault ? 0.52f : 0f, hoverDim)) * openAlpha;
                    int launcherOutlineColor = outlineAlpha > 0.01f
                            ? WeaponSelectorPreviewState.argb(launcherRgb, outlineAlpha) : 0;
                    int dirColor = WeaponSelectorPreviewState.argb(launcherRgb,
                            (isHover ? 0.90f : lerp(0.60f, 0.20f, hoverDim)) * openAlpha);

                    if (launcherOutlineColor != 0) {
                        var part = launcher.getSubPart().getPart();
                        for (HitBox box : part.findHitBoxes(launcher)) {
                            MaintenanceModelAnnotations.drawHitboxOutline(
                                    gui, projection, box.getSubPart(), box, partialTick, launcherOutlineColor);
                        }
                    }

                    Vector3f worldMuzzle = SeatMapLayout.launcherMuzzleWorldPosition(launcher, partialTick);
                    if (worldMuzzle == null) continue;
                    Vector3f docPt = projection.transformPosition(new Vector3f(worldMuzzle));
                    if (!docPt.isFinite()) continue;

                    float px = Math.clamp(docPt.x, x + 4f, x + width - 4f);
                    float py = Math.clamp(docPt.y, y + 4f, y + height - 4f);
                    if (isHover) {
                        projectedHovered.add(new WeaponSelectorGeometry.Point2f(px, py));
                    }

                    if (!launcherDestroyed && (isHover || isActive)) {
                        Vector3f worldDir = SeatMapLayout.launcherMuzzleWorldDirection(launcher, partialTick);
                        if (worldDir != null) {
                            Vector3f tip = projection.transformPosition(new Vector3f(worldMuzzle).fma(0.8f, worldDir));
                            if (tip.isFinite()) {
                                MaintenanceModelAnnotations.line(gui, px, py, tip.x, tip.y, dirColor);
                            }
                        }
                    }

                    if (launcherDestroyed) {
                        // 损毁发射器：双层暗墨衬底 + 警示红 ×，不再绘制可开火菱形靶标
                        float xr = isHover ? 6.5f : 5.2f;
                        int darkCase = WeaponSelectorPreviewState.argb(0x111412, 0.80f * openAlpha);
                        MaintenanceModelAnnotations.line(gui, px - xr, py - xr, px + xr, py + xr, 1.5f, darkCase);
                        MaintenanceModelAnnotations.line(gui, px - xr, py + xr, px + xr, py - xr, 1.5f, darkCase);
                        MaintenanceModelAnnotations.line(gui, px - xr, py - xr, px + xr, py + xr, 0.75f, markerColor);
                        MaintenanceModelAnnotations.line(gui, px - xr, py + xr, px + xr, py - xr, 0.75f, markerColor);
                    } else {
                        float radius = isHover ? 7.0f : (isActive ? 5.5f : 4.2f);
                        int darkDiamond = WeaponSelectorPreviewState.argb(0x111412, openAlpha);
                        Graph.drawDiamond(gui, px, py, radius + 1.5f, darkDiamond);
                        Graph.drawDiamond(gui, px, py, radius, markerColor);
                        if (!isActive && !isHover) {
                            Graph.drawDiamond(gui, px, py, Math.max(1.8f, radius - 1.8f), darkDiamond);
                        }
                    }

                    if (isHover && hoverLockT > 0.02f) {
                        // 125 ms 四角锁定收拢动效（20 px → 12.5 px）
                        float b = 12.5f + 7.5f * (1f - hoverLockT);
                        float tick = 3.5f + 1.0f * hoverLockT;
                        int bracketColor = WeaponSelectorPreviewState.argb(launcherRgb,
                                (0.25f + 0.75f * hoverLockT) * openAlpha);
                        MaintenanceModelAnnotations.line(gui, px - b, py - b, px - b + tick, py - b, bracketColor);
                        MaintenanceModelAnnotations.line(gui, px - b, py - b, px - b, py - b + tick, bracketColor);
                        MaintenanceModelAnnotations.line(gui, px + b - tick, py - b, px + b, py - b, bracketColor);
                        MaintenanceModelAnnotations.line(gui, px + b, py - b, px + b, py - b + tick, bracketColor);
                        MaintenanceModelAnnotations.line(gui, px - b, py + b, px - b + tick, py + b, bracketColor);
                        MaintenanceModelAnnotations.line(gui, px - b, py + b - tick, px - b, py + b, bracketColor);
                        MaintenanceModelAnnotations.line(gui, px + b - tick, py + b, px + b, py + b, bracketColor);
                        MaintenanceModelAnnotations.line(gui, px + b, py + b - tick, px + b, py + b, bracketColor);
                    }

                    float badgeAlpha = (1f - hoverDim) * openAlpha;
                    if (!launcherDestroyed && isActive && badgeAlpha > 0.08f && !badgeDrawn) {
                        badgeDrawn = true;
                        badgeText.content = slotBadge;
                        badgeText.color = new Color(WeaponSelectorPreviewState.argb(0x111412, badgeAlpha));
                        float tw = (float) Text.measureText(badgeText);
                        float bx = px + 9.0f;
                        float by = py - 14.0f;
                        Graph.drawFillRect(gui, bx - 1f, by - 1f, bx + tw + 7f, by + 16f,
                                WeaponSelectorPreviewState.argb(0x111412, badgeAlpha));
                        Graph.drawFillRect(gui, bx, by, bx + tw + 6f, by + 15f,
                                WeaponSelectorPreviewState.argb(launcherRgb, 0.96f * badgeAlpha));
                        FontDrawer.drawFont(pose, badgeText, new Position(bx + 3f, by + 2f));
                    }
                }
            }
        } finally {
            pose.popPose();
        }
    }

    private static void drawNonWeaponFaultOutlines(Matrix4f gui, SeatMapLayout.Snapshot layout,
                                                   WeaponSelectorPreviewState state, Matrix4f projection,
                                                   float partialTick, Set<AbstractSubsystem> weaponSubsystems,
                                                   float hoverDim, float openAlpha) {
        Set<AbstractSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (SubPart sub : layout.subParts()) {
            if (sub.isRemoved) continue;
            for (AbstractSubsystem subsystem : sub.ownSubsystems()) {
                if (weaponSubsystems.contains(subsystem) || !seen.add(subsystem)) continue;
                if (subsystem instanceof BasicSubsystem basic && basic.isHidden()) continue;
                float health = WeaponSelectorPreviewState.subsystemHealthRatio(subsystem);
                // 仅对重损（<50%）或损毁的非武器子系统加 1px 受击箱描边，轻损与完好保持零线框以免杂乱
                if (health >= 0.50f) continue;
                List<HitBox> boxes = sub.getPart().findHitBoxes(subsystem);
                if (boxes.isEmpty()) continue;
                int rgb = WeaponSelectorPreviewState.durabilityRgb(health, state.accentRgb());
                float alpha = (health <= 0f
                        ? lerp(0.78f, 0.42f, hoverDim)
                        : lerp(0.58f, 0.30f, hoverDim)) * openAlpha;
                int outlineColor = WeaponSelectorPreviewState.argb(rgb, alpha);
                for (HitBox box : boxes) {
                    MaintenanceModelAnnotations.drawHitboxOutline(
                            gui, projection, box.getSubPart(), box, partialTick, outlineColor);
                }
            }
        }
    }

    private static String formatRackMicroLabel(AbstractSubsystem rack,
                                               WeaponSelectorPreviewState.HealthSeverity severity) {
        String beltLabel = "";
        if (rack instanceof IAmmoSupplier supplier) {
            AmmoBelt spec = supplier.getDeliverySpec();
            if (spec != null && spec.displayLabel() != null) {
                beltLabel = spec.displayLabel().trim();
            }
            if (severity == WeaponSelectorPreviewState.HealthSeverity.DESTROYED) {
                return beltLabel.isEmpty() ? "损毁" : beltLabel + " 损毁";
            }
            int remaining = supplier.getRemainingCount();
            int capacity = supplier.getCapacity();
            String count = capacity > 0 ? (remaining + "/" + capacity) : Integer.toString(remaining);
            return beltLabel.isEmpty() ? count : (beltLabel + " " + count);
        }
        return severity == WeaponSelectorPreviewState.HealthSeverity.DESTROYED ? "损毁" : "";
    }

    private static void drawRackMicroLabel(PoseStack pose, Matrix4f gui, String content,
                                           float anchorX, float anchorY, int rgb, boolean prominent,
                                           float fadeAlpha,
                                           float areaX, float areaY, float areaW, float areaH,
                                           List<float[]> placedRects) {
        Text label = new Text();
        label.fontSize = 10;
        label.lineHeight = 11;
        label.content = content;
        label.color = new Color(WeaponSelectorPreviewState.argb(rgb, (prominent ? 0.98f : 0.72f) * fadeAlpha));

        float tw = (float) Text.measureText(label);
        float pillW = tw + 8f;
        float pillH = 14f;
        float lx = Math.clamp(anchorX - pillW * 0.5f, areaX + 3f, Math.max(areaX + 3f, areaX + areaW - pillW - 3f));
        float ly = Math.clamp(anchorY - pillH * 0.5f, areaY + 3f, Math.max(areaY + 3f, areaY + areaH - pillH - 3f));

        for (int attempt = 0; attempt < 4; attempt++) {
            boolean collided = false;
            for (float[] r : placedRects) {
                if (!(lx + pillW + 2f <= r[0] || lx >= r[2] + 2f || ly + pillH + 2f <= r[1] || ly >= r[3] + 2f)) {
                    collided = true;
                    break;
                }
            }
            if (!collided) break;
            float nextDown = ly + pillH + 3f;
            if (nextDown + pillH <= areaY + areaH - 3f) {
                ly = nextDown;
            } else {
                ly = Math.max(areaY + 3f, ly - pillH - 3f);
            }
        }
        placedRects.add(new float[]{lx, ly, lx + pillW, ly + pillH});

        float cx = lx + pillW * 0.5f;
        float cy = ly + pillH * 0.5f;
        if (Math.hypot(cx - anchorX, cy - anchorY) > 10f) {
            MaintenanceModelAnnotations.line(gui, anchorX, anchorY, cx, cy,
                    WeaponSelectorPreviewState.argb(rgb, (prominent ? 0.55f : 0.30f) * fadeAlpha));
        }

        int borderColor = WeaponSelectorPreviewState.argb(rgb, (prominent ? 0.85f : 0.42f) * fadeAlpha);
        int bgColor = WeaponSelectorPreviewState.argb(0x111412, (prominent ? 0.85f : 0.72f) * fadeAlpha);
        Graph.drawFillRect(gui, lx - 1f, ly - 1f, lx + pillW + 1f, ly + pillH + 1f, borderColor);
        Graph.drawFillRect(gui, lx, ly, lx + pillW, ly + pillH, bgColor);
        FontDrawer.drawFont(pose, label, new Position(lx + 4f, ly + 2f));
    }

    /**
     * 渲染线程把维护或涂装预览裁剪到 AUI 元素的内容区。主视口逐帧绘制，缩略图优先使用缓存。
     * @param pose 当前 AUI 绘制位姿栈
     * @param target 维护页选中的子系统，绘制涂装时为空
     */
    private void drawMaintenance(PoseStack pose, @Nullable AbstractSubsystem target) {
        Rect rect = Rect.of(this);
        Position position = rect.getContentPosition();
        var size = rect.box.innerSize();
        float x = (float) position.x, y = (float) position.y;
        float width = (float) size.width(), height = (float) size.height();
        if (!(width > 0f && height > 0f && Float.isFinite(width) && Float.isFinite(height))) return;
        Base.commitDraws();
        Mask.pushMask(pose, x, y, width, height, CLIP_RADII);
        try {
            float tick = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
            // 按 GUI 逻辑像素采样。车模和描边随界面一起放大，保留像素风格。
            float scale = getOwnerDocument().getViewport().renderScale();
            if (paint != null && paintVehicle != null) {
                if (sample != null && maintenance.drawCachedSample(pose, x, y, width, height, scale)) return;
                var layout = SeatMapLayout.snapshot(paintVehicle);
                if (layout.reference() == null || layout.bounds() == null) return;
                var projection = maintenance.projection(layout, tick, x, y, width, height);
                if (!projection.isFinite()) return;
                maintenance.drawModel(pose, layout, projection, null, tick, x, y, width, height, scale, paint, sample);
                if (sample == null && (paint.selected() != null || !hoveredParts.isEmpty() || Double.isFinite(pickX))) {
                    drawPartSilhouetteOutlines(pose, layout, projection, tick, 0xffbf75,
                            0.95f, 0f, 0f, x, y, width, height, scale);
                }
            } else if (target != null) {
                maintenance.draw(pose, target, tick, x, y, width, height, scale);
            }
        } finally {
            Mask.popMask(pose, x, y, width, height, CLIP_RADII);
        }
    }

    private Matrix4f fixedRotation(float yaw) {
        return new Matrix4f().rotateZ((float) Math.toRadians(angle("roll", 0f)))
                .rotateX((float) Math.toRadians(angle("pitch", 90f)))
                .rotateY((float) Math.toRadians(yaw));
    }

    private float angle(String attribute, float fallback) {
        String value = getAttribute(attribute);
        if (value == null || value.isBlank()) return fallback;
        try {
            float angle = Float.parseFloat(value);
            return Float.isFinite(angle) ? angle % 360f : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /**
     * 渲染线程将状态图的子系统填色或维护页的实体预览提交到当前目标。
     * 子系统需要无 UV 的命中箱面，维护预览需要逐面法线，两者均直接写入本批次。
     *
     * @param pose 当前绘制位姿栈
     * @param layout 提供待绘子零件的快照
     * @param projection 从世界空间到当前绘制区域的投影矩阵
     * @param partialTick 当前帧在相邻客户端 tick 间的插值比例
     * @param target 维护页选中的子系统，为空时只绘制 HUD 的内构
     */
    static void drawDetailGeometry(PoseStack pose, SeatMapLayout.Snapshot layout, Matrix4f projection,
                                   float partialTick, @Nullable AbstractSubsystem target) {
        var renderType = target == null ? MMRenderTypes.solidXray() : MMRenderTypes.MAINTENANCE_SOLID;
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        VertexConsumer buffer = buffers.getBuffer(renderType);
        if (target != null) buffer = new MaintenanceShading(buffer);
        pose.pushPose();
        try {
            pose.mulPose(projection);
            for (SubPart sub : layout.subParts()) {
                var model = sub.getPart().getModelController().getModel();
                if (model == null) continue;
                var transform = sub.getRenderWorldPositionMatrix(partialTick);
                if (!transform.isFinite()) continue;
                pose.pushPose();
                try {
                    pose.mulPose(transform);
                    var bones = sub.getBones();
                    if (target == null) {
                        drawSubsystemBones(sub, bones, model.getPose(), pose, buffer, partialTick);
                    } else {
                        int color = sub.getPart() == target.getSubPart().getPart() ? MAINTENANCE_PART : MAINTENANCE_MODEL;
                        for (OBone bone : bones.values()) {
                            ModelRenderHelperKt.render(bone, model.getPose(), pose, buffer,
                                    Brightness.FULL_BRIGHT.pack(), OverlayTexture.NO_OVERLAY, color, partialTick, false, true);
                        }
                    }
                } finally {
                    pose.popPose();
                }
            }
        } finally {
            pose.popPose();
            buffers.endBatch(renderType);
        }
    }

    /**
     * 在客户端渲染线程将 Spark 给出的变换后面法线换算为明暗，供纯色预览区分各个朝向的面。
     *
     * @param output 只接收位置和颜色的顶点缓冲
     */
    private record MaintenanceShading(VertexConsumer output) implements VertexConsumer {
        /**
         * 将环境亮度和固定方向光写入顶点颜色，保留输入的透明度。
         *
         * @param x 顶点在预览空间的横坐标
         * @param y 顶点在预览空间的纵坐标
         * @param z 顶点在预览空间的深度坐标
         * @param color 顶点的 ARGB 底色
         * @param u 纹理横坐标，纯色预览忽略此项
         * @param v 纹理纵坐标，纯色预览忽略此项
         * @param overlay 打包的覆盖纹理坐标，纯色预览忽略此项
         * @param light 打包的光照值，纯色预览忽略此项
         * @param nx 变换后的面法线横分量
         * @param ny 变换后的面法线纵分量
         * @param nz 变换后的面法线深度分量
         */
        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v, int overlay, int light,
                              float nx, float ny, float nz) {
            float shade = 0.67f + 0.33f * Math.clamp(-0.32f * nx - 0.72f * ny + 0.61f * nz, 0f, 1f);
            output.addVertex(x, y, z).setColor((color & 0xFF000000) | tint(0, color, shade));
        }

        public VertexConsumer addVertex(float x, float y, float z) { output.addVertex(x, y, z); return this; }
        public VertexConsumer setColor(int r, int g, int b, int a) { output.setColor(r, g, b, a); return this; }
        public VertexConsumer setUv(float u, float v) { return this; }
        public VertexConsumer setUv1(int u, int v) { return this; }
        public VertexConsumer setUv2(int u, int v) { return this; }
        public VertexConsumer setNormal(float x, float y, float z) { return this; }
    }

    private static void drawMarkers(PoseStack pose, SeatMapLayout.Snapshot layout, HudVehicleSnapshot snapshot,
                                    Matrix4f projection, float partialTick) {
        pose.pushPose();
        try {
            pose.translate(0f, 0f, 0.01f);
            Text label = new Text();
            label.fontSize = 9;
            label.lineHeight = 9;
            label.color = NUMBER_COLOR;
            int count = Math.min(layout.seats().size(), snapshot.seats().size());
            for (int i = 0; i < count; i++) {
                var seat = layout.seats().get(i);
                var data = snapshot.seats().get(i);
                if (!data.hasPosition() || seat.getSubPart().getId() != data.subPartId()
                        || !seat.getName().equals(data.key())) continue;
                var point = SeatMapLayout.seatWorldPosition(seat, partialTick);
                if (point == null || !projection.transformPosition(point).isFinite()) continue;
                int number = i + 1;
                boolean current = snapshot.current() == number;
                boolean pending = snapshot.pending() == number;
                boolean next = snapshot.next() == number;
                int color = data.failed() ? FAILED : current ? CURRENT : pending || next ? NEXT
                        : data.occupied() ? OCCUPIED : data.available() ? EMPTY : UNAVAILABLE;
                label.content = Integer.toString(number);
                float textWidth = (float) Text.measureText(label);
                float radius = Math.max(5f, textWidth * 0.5f + 1f);
                float height = 5f;
                if (pending || (current && snapshot.successPulse())) {
                    radius += 1f;
                    height += 1f;
                }
                Graph.drawFillRect(pose.last().pose(), point.x - radius, point.y - height,
                        point.x + radius, point.y + height, color);
                FontDrawer.drawFont(pose, label, new Position(point.x - textWidth / 2f, point.y - 4.5f));
            }
        } finally {
            pose.popPose();
        }
    }

    /** 内构层：带 hitbox 的骨骼按所属子系统的耐久染色，透过外壳可见 */
    private static void drawSubsystemBones(SubPart sub, Map<String, OBone> bones, ModelPose modelPose,
                                    PoseStack pose, VertexConsumer buffer,
                                    float partialTick) {
        for (Map.Entry<String, HitBoxAttr> entry : sub.getAttr().getHitBoxes().entrySet()) {
            String subsystemName = entry.getValue().subsystem;
            if (subsystemName == null || subsystemName.isEmpty()) continue;
            OBone bone = bones.get(entry.getKey());
            if (bone == null) continue;
            if (!(sub.findOwnSubsystem(subsystemName) instanceof BasicSubsystem subsystem)) continue;
            if (subsystem.isHidden()) continue;
            int color = SubsystemDurabilityColors.withAlpha(
                    SubsystemDurabilityColors.colorFor(subsystem.getDurability(), subsystem.getMaxDurability()), HITBOX_ALPHA);
            ModelRenderHelperKt.render(bone, modelPose, pose, buffer,
                    Brightness.FULL_BRIGHT.pack(), OverlayTexture.NO_OVERLAY, color, partialTick, true);
        }
    }

    private static int tint(int from, int to, float t) {
        int r = (int) (((from >> 16) & 0xFF) + (((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * t);
        int g = (int) (((from >> 8) & 0xFF) + (((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * t);
        int b = (int) ((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * t);
        return (r << 16) | (g << 8) | b;
    }

}
