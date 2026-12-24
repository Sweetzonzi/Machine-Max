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
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.render.MMRenderTypes;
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
    private static final int MODEL_COLOR_DAMAGED_ALPHA = 0x5A;
    private static final int HITBOX_ALPHA = 0xE6;
    private static final int MAINTENANCE_PART = 0xFFB0C1C9;
    private static final int MAINTENANCE_MODEL = 0xFF84909B;
    private static final float[] CLIP_RADII = {0f, 0f, 0f, 0f};
    private static final Color NUMBER_COLOR = new Color(0xFF0B1016);
    private static final Set<String> REPORTED_FAILURES = ConcurrentHashMap.newKeySet();
    private float headingYaw;
    @Nullable private AbstractSubsystem maintenanceTarget;
    @Nullable private WeaponSelectorPreviewState weaponPreview;
    @Nullable private FboHandle weaponXraySurface;
    private final MaintenancePreview maintenance = new MaintenancePreview();
    private boolean orbitBound;
    private boolean orbitDragging;
    private double orbitX;
    private double orbitY;

    public VehicleModelElement(Document document) {
        super(document, TAG_NAME);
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

    /** 在客户端渲染线程释放武器快切 3D 载体 X-ray 外轮廓离屏缓冲。 */
    public void releaseWeaponSurface() {
        if (weaponXraySurface == null) return;
        AuiServices.render().destroyBackgroundTarget(weaponXraySurface);
        weaponXraySurface = null;
    }

    /**
     * 在客户端主线程注册轨道预览的输入事件。
     * 左键拖动调整视角，双击复位，滚轮缩放并阻止宿主页面随之滚动。
     */
    private void bindOrbit() {
        orbitBound = true;
        addEventListener("mousedown", event -> {
            if ((maintenanceTarget == null && weaponPreview == null) || !(event instanceof MouseEvent mouse)
                    || mouse.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return;
            orbitDragging = true;
            orbitX = mouse.clientX;
            orbitY = mouse.clientY;
            if (mouse.clickCount == 2) {
                if (maintenanceTarget != null) maintenance.resetView();
                else if (weaponPreview != null) weaponPreview.resetView();
            }
            mouse.preventDefault();
        });
        addEventListener("mousemove", event -> {
            if (!orbitDragging || !(event instanceof MouseEvent mouse)) return;
            double dx = mouse.clientX - orbitX;
            double dy = mouse.clientY - orbitY;
            if (maintenanceTarget != null) maintenance.orbit(dx, dy);
            else if (weaponPreview != null) weaponPreview.orbit(dx, dy);
            orbitX = mouse.clientX;
            orbitY = mouse.clientY;
        });
        addEventListener("mouseup", event -> {
            if (event instanceof MouseEvent mouse && mouse.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) orbitDragging = false;
        });
        addEventListener("wheel", event -> {
            if ((maintenanceTarget == null && weaponPreview == null) || !(event instanceof MouseEvent mouse)
                    || mouse.deltaY == 0d) return;
            double steps = -mouse.deltaY / 36d;
            if (maintenanceTarget != null) maintenance.zoom(steps);
            else if (weaponPreview != null) weaponPreview.zoom(steps);
            mouse.preventDefault();
        });
    }

    /**
     * 在客户端渲染线程的 AUI 内容阶段绘制载具。
     * 优先使用维护页目标，其次武器快切预览；HUD 快照只用于同一装配体，防止切换载具时画出上一台的标记。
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
        if (target == null && preview == null && context == null) return;
        try {
            if (target != null) {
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
            String source = target != null ? "maintenance" : preview != null ? "weapon_selector"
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
            drawGeometry(pose, layout, projection, partialTick, damage, false, null);
            if (damage) drawGeometry(pose, layout, projection, partialTick, true, true, null);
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

        Matrix4f rotation = new Matrix4f()
                .rotateX((float) Math.toRadians(state.pitch()))
                .rotateY((float) Math.toRadians(state.yaw()));
        // 留出 6px 内边距，确保 1px 屏幕空间外轮廓线与暗墨衬边不被离屏 FBO 边缘裁切
        float pad = Math.min(6f, Math.min(width, height) * 0.04f);
        float fitWidth = Math.max(1f, (width - pad * 2f) * state.zoom());
        float fitHeight = Math.max(1f, (height - pad * 2f) * state.zoom());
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

        boolean anyHovered = state.hoveredWeapon() != null;
        // 第一层：轻透 X-ray 车体 + 仅勾外轮廓的 1px 屏幕空间描边（零车体内部杂线）
        int silhouetteRgb = scaleRgb(state.accentRgb(), 0.72f);
        int silhouetteAlpha = anyHovered ? 0x13 : 0x1E;
        int silhouetteColor = (silhouetteAlpha << 24) | silhouetteRgb;
        List<WeaponSelectorGeometry.Point2f> projectedHovered = new ArrayList<>();

        Base.commitDraws();
        Mask.pushMask(pose, x, y, width, height, CLIP_RADII);
        try {
            // 第一层：轻透 X-ray 车体（保持与 AUI 载具状态预览一致的内构透视）
            drawMonochromeXray(pose, layout, projection, partialTick, silhouetteColor);
            // 第一点五层：Part 级 1px 轮廓（整体外轮廓 + Part 间分界线 + 外侧暗墨衬边，同一 Part 内部零杂线）
            drawPartSilhouetteOutlines(
                    pose, layout, projection, partialTick, state.accentRgb(),
                    anyHovered ? 0.46f : 0.82f,
                    anyHovered ? 0.26f : 0.50f,
                    anyHovered ? 0.30f : 0.58f,
                    x, y, width, height,
                    getOwnerDocument().getViewport().renderScale() * (float) Minecraft.getInstance().getWindow().getGuiScale());
            // 第二层：各候选武器发射器及关联弹药架的实心 HitBox 骨骼（按静暗异常健康色与 待命→激活→悬停 分级）
            drawWeaponInternalBones(pose, state, projection, partialTick);
            // 第三层：受击箱 1px 描边、发射点靶标、枪口朝向线、悬停弹药架微标与激活槽编号
            drawWeaponMarkers(pose, state, projection, partialTick, x, y, width, height, projectedHovered);
        } finally {
            Mask.popMask(pose, x, y, width, height, CLIP_RADII);
        }
        state.setProjectedHoveredMuzzles(projectedHovered);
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
     * 将每个 {@link AbstractPart} 按唯一平面整数 ID 绘入带深度缓冲的离屏目标，再以
     * {@link MMRenderTypes#xrayOutlineShader} 叠绘 1px 整体外轮廓、外侧暗墨衬边与 Part 间分界线；
     * 同一 Part 内部全部像素 discard，底层 X-ray 透视完整保留且绝无立方体内部杂线。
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
            if (weaponXraySurface == null || weaponXraySurface.width != pixelWidth || weaponXraySurface.height != pixelHeight) {
                releaseWeaponSurface();
                weaponXraySurface = render.createOffscreenTarget(pixelWidth, pixelHeight, true);
            }
            render.setDepthMask(true);
            render.clear(weaponXraySurface, 0f, 0f, 0f, 0f);
            render.bindWrite(weaponXraySurface, true);
            render.setProjectionMatrix(new Matrix4f().setOrtho(0f, width, 0f, height, 0.1f, 2f * depth));
            render.setModelViewMatrix(new Matrix4f().translation(0f, 0f, -depth));
            render.setShaderColor(1f, 1f, 1f, 1f);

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
        } finally {
            render.setProjectionMatrix(savedProjection);
        }

        float r = ((outlineRgb >>> 16) & 255) / 255f;
        float g = ((outlineRgb >>> 8) & 255) / 255f;
        float b = (outlineRgb & 255) / 255f;
        var texelUniform = shader.getUniform("TexelSize");
        if (texelUniform != null) texelUniform.set(1f / weaponXraySurface.width, 1f / weaponXraySurface.height);
        var outlineUniform = shader.getUniform("OutlineColor");
        if (outlineUniform != null) outlineUniform.set(r, g, b, outerAlpha);
        var partOutlineUniform = shader.getUniform("PartOutlineColor");
        if (partOutlineUniform != null) partOutlineUniform.set(r, g, b, partSeamAlpha);
        var haloUniform = shader.getUniform("HaloColor");
        if (haloUniform != null) haloUniform.set(0.067f, 0.078f, 0.071f, haloAlpha);

        try (var ignored = render.pushFilterRenderState()) {
            render.disableDepthTest();
            render.setDepthMask(false);
            render.bindColorTexture(weaponXraySurface, 0);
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
                int idColor = (0xFF << 24) | ((assigned & 0xFF) << 16) | (((assigned >>> 8) & 0xFF) << 8) | 0xFF;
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

    /** 按与 AUI 载具状态预览相同的 SOLID_XRAY 通道绘制单色透视轮廓（着色器不可用时的兜底路径）。 */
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

    /**
     * 在轻透车体之上绘制各候选武器发射器与关联弹药架的实心 HitBox 骨骼。
     * 绘制顺序固定为「待命 → 激活 → 悬停」、每台武器内先画弹药架再画发射器，确保主次清晰且悬停目标永远压在最上层。
     */
    private static void drawWeaponInternalBones(PoseStack pose, WeaponSelectorPreviewState state,
                                                Matrix4f projection, float partialTick) {
        WeaponControllerSubsystem hovered = state.hoveredWeapon();
        boolean anyHovered = hovered != null;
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

                // 先画关联弹药架（略暗一档，多弹种时区分当前有效弹种架与备用弹种架；受损/损毁走静暗异常色）
                for (AbstractSubsystem rack : wc.getAllBoundAmmoSuppliers()) {
                    var rackSeverity = WeaponSelectorPreviewState.subsystemSeverity(rack);
                    boolean beltPrimary = !multiBelt || isPrimaryBeltSupplier(rack, effectiveBelt);
                    int rackColor = weaponRackFillColor(state.accentRgb(), rackSeverity, isHover, isActive, anyHovered, beltPrimary);
                    emitSubsystemHitboxBones(pose, projection, rack, partialTick, rackColor, buffer);
                }
                // 再画发射器本体（最亮最实，压在弹药架与车体之上；受损/损毁走静暗异常色）
                for (LauncherSubsystem launcher : wc.getAllBoundLaunchers()) {
                    var launcherSeverity = WeaponSelectorPreviewState.subsystemSeverity(launcher);
                    int launcherColor = weaponLauncherFillColor(state.accentRgb(), launcherSeverity, isHover, isActive, anyHovered);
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

    private static int weaponLauncherFillColor(int accentRgb, WeaponSelectorPreviewState.HealthSeverity severity,
                                               boolean isHover, boolean isActive, boolean anyHovered) {
        int rgb = WeaponSelectorPreviewState.severityRgb(severity, accentRgb);
        boolean fault = severity != WeaponSelectorPreviewState.HealthSeverity.HEALTHY;
        if (isHover) return (0xB8 << 24) | scaleRgb(rgb, fault ? 0.94f : 0.86f);
        if (anyHovered) return ((fault ? 0x56 : (isActive ? 0x24 : 0x16)) << 24) | scaleRgb(rgb, fault ? 0.78f : 0.62f);
        if (isActive) return (0x96 << 24) | scaleRgb(rgb, fault ? 0.92f : 0.82f);
        return ((fault ? 0x86 : 0x38) << 24) | scaleRgb(rgb, fault ? 0.86f : 0.62f);
    }

    private static int weaponRackFillColor(int accentRgb, WeaponSelectorPreviewState.HealthSeverity severity,
                                           boolean isHover, boolean isActive,
                                           boolean anyHovered, boolean beltPrimary) {
        int rgb = WeaponSelectorPreviewState.severityRgb(severity, accentRgb);
        boolean fault = severity != WeaponSelectorPreviewState.HealthSeverity.HEALTHY;
        if (isHover) {
            return (beltPrimary || fault)
                    ? ((0x88 << 24) | scaleRgb(rgb, fault ? 0.82f : 0.62f))
                    : ((0x4C << 24) | scaleRgb(rgb, 0.50f));
        }
        if (anyHovered) return ((fault ? 0x42 : 0x14) << 24) | scaleRgb(rgb, fault ? 0.72f : 0.48f);
        if (isActive) {
            return (beltPrimary || fault)
                    ? ((0x6C << 24) | scaleRgb(rgb, fault ? 0.80f : 0.58f))
                    : ((0x34 << 24) | scaleRgb(rgb, 0.48f));
        }
        return ((fault ? 0x62 : 0x20) << 24) | scaleRgb(rgb, fault ? 0.76f : 0.50f);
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

    private static void drawWeaponMarkers(PoseStack pose, WeaponSelectorPreviewState state,
                                          Matrix4f projection, float partialTick,
                                          float x, float y, float width, float height,
                                          List<WeaponSelectorGeometry.Point2f> projectedHovered) {
        WeaponControllerSubsystem hovered = state.hoveredWeapon();
        boolean anyHovered = hovered != null;
        List<WeaponControllerSubsystem> ordered = orderedWeaponCandidates(state);
        Matrix4f gui = pose.last().pose();
        pose.pushPose();
        try {
            pose.translate(0f, 0f, 0.02f);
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
                    var rackSeverity = WeaponSelectorPreviewState.subsystemSeverity(rack);
                    boolean rackFault = rackSeverity != WeaponSelectorPreviewState.HealthSeverity.HEALTHY;
                    boolean beltPrimary = !multiBelt || isPrimaryBeltSupplier(rack, effectiveBelt);
                    int rackRgb = WeaponSelectorPreviewState.severityRgb(rackSeverity, state.accentRgb());
                    int rackOutline = 0;
                    if (isHover) {
                        rackOutline = WeaponSelectorPreviewState.argb(rackRgb, (beltPrimary || rackFault) ? 0.84f : 0.40f);
                    } else if (!anyHovered && isActive) {
                        rackOutline = (beltPrimary || rackFault) ? WeaponSelectorPreviewState.argb(rackRgb, rackFault ? 0.82f : 0.48f) : 0;
                    } else if (rackFault) {
                        rackOutline = WeaponSelectorPreviewState.argb(rackRgb, anyHovered ? 0.45f : 0.72f);
                    }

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
                    if (isHover && anchorCount > 0) {
                        String microText = formatRackMicroLabel(rack, rackSeverity);
                        if (!microText.isEmpty()) {
                            drawRackMicroLabel(pose, gui, microText, sumX / anchorCount, sumY / anchorCount,
                                    rackRgb, beltPrimary || rackFault, x, y, width, height, placedRackLabelRects);
                        }
                    }
                }

                boolean badgeDrawn = false;
                for (LauncherSubsystem launcher : wc.getAllBoundLaunchers()) {
                    var launcherSeverity = WeaponSelectorPreviewState.subsystemSeverity(launcher);
                    boolean launcherFault = launcherSeverity != WeaponSelectorPreviewState.HealthSeverity.HEALTHY;
                    boolean launcherDestroyed = launcherSeverity == WeaponSelectorPreviewState.HealthSeverity.DESTROYED;
                    int launcherRgb = WeaponSelectorPreviewState.severityRgb(launcherSeverity, state.accentRgb());

                    float markerAlpha = isHover ? 1.0f : (anyHovered ? (launcherFault ? 0.56f : 0.28f) : (isActive || launcherFault ? 0.96f : 0.44f));
                    int markerColor = WeaponSelectorPreviewState.argb(launcherRgb, markerAlpha);
                    int launcherOutlineColor = isHover
                            ? WeaponSelectorPreviewState.argb(launcherRgb, 1.0f)
                            : (!anyHovered && (isActive || launcherFault) ? WeaponSelectorPreviewState.argb(launcherRgb, 0.90f)
                            : (anyHovered && launcherFault ? WeaponSelectorPreviewState.argb(launcherRgb, 0.52f)
                            : (!anyHovered ? WeaponSelectorPreviewState.argb(launcherRgb, 0.32f) : 0)));
                    int dirColor = WeaponSelectorPreviewState.argb(launcherRgb, isHover ? 0.90f : (anyHovered ? 0.20f : 0.60f));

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
                        int darkCase = 0xCC111412;
                        MaintenanceModelAnnotations.line(gui, px - xr, py - xr, px + xr, py + xr, 1.5f, darkCase);
                        MaintenanceModelAnnotations.line(gui, px - xr, py + xr, px + xr, py - xr, 1.5f, darkCase);
                        MaintenanceModelAnnotations.line(gui, px - xr, py - xr, px + xr, py + xr, 0.75f, markerColor);
                        MaintenanceModelAnnotations.line(gui, px - xr, py + xr, px + xr, py - xr, 0.75f, markerColor);
                    } else {
                        float radius = isHover ? 7.0f : (isActive ? 5.5f : 4.2f);
                        Graph.drawDiamond(gui, px, py, radius + 1.5f, WeaponSelectorPreviewState.DEFAULT_DARK_INK);
                        Graph.drawDiamond(gui, px, py, radius, markerColor);
                        if (!isActive && !isHover) {
                            Graph.drawDiamond(gui, px, py, Math.max(1.8f, radius - 1.8f), WeaponSelectorPreviewState.DEFAULT_DARK_INK);
                        }
                    }

                    if (isHover) {
                        float b = 12.5f;
                        float tick = 4.5f;
                        MaintenanceModelAnnotations.line(gui, px - b, py - b, px - b + tick, py - b, markerColor);
                        MaintenanceModelAnnotations.line(gui, px - b, py - b, px - b, py - b + tick, markerColor);
                        MaintenanceModelAnnotations.line(gui, px + b - tick, py - b, px + b, py - b, markerColor);
                        MaintenanceModelAnnotations.line(gui, px + b, py - b, px + b, py - b + tick, markerColor);
                        MaintenanceModelAnnotations.line(gui, px - b, py + b, px - b + tick, py + b, markerColor);
                        MaintenanceModelAnnotations.line(gui, px - b, py + b - tick, px - b, py + b, markerColor);
                        MaintenanceModelAnnotations.line(gui, px + b - tick, py + b, px + b, py + b, markerColor);
                        MaintenanceModelAnnotations.line(gui, px + b, py + b - tick, px + b, py + b, markerColor);
                    }

                    if (!launcherDestroyed && isActive && !anyHovered && !badgeDrawn) {
                        badgeDrawn = true;
                        badgeText.content = slotBadge;
                        float tw = (float) Text.measureText(badgeText);
                        float bx = px + 9.0f;
                        float by = py - 14.0f;
                        Graph.drawFillRect(gui, bx - 1f, by - 1f, bx + tw + 7f, by + 16f, WeaponSelectorPreviewState.DEFAULT_DARK_INK);
                        Graph.drawFillRect(gui, bx, by, bx + tw + 6f, by + 15f, WeaponSelectorPreviewState.argb(launcherRgb, 0.96f));
                        FontDrawer.drawFont(pose, badgeText, new Position(bx + 3f, by + 2f));
                    }
                }
            }
        } finally {
            pose.popPose();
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
                                           float areaX, float areaY, float areaW, float areaH,
                                           List<float[]> placedRects) {
        Text label = new Text();
        label.fontSize = 10;
        label.lineHeight = 11;
        label.content = content;
        label.color = new Color(WeaponSelectorPreviewState.argb(rgb, prominent ? 0.98f : 0.72f));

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
                    WeaponSelectorPreviewState.argb(rgb, prominent ? 0.55f : 0.30f));
        }

        int borderColor = WeaponSelectorPreviewState.argb(rgb, prominent ? 0.85f : 0.42f);
        int bgColor = prominent ? 0xD8111412 : 0xB8111412;
        Graph.drawFillRect(gui, lx - 1f, ly - 1f, lx + pillW + 1f, ly + pillH + 1f, borderColor);
        Graph.drawFillRect(gui, lx, ly, lx + pillW, ly + pillH, bgColor);
        FontDrawer.drawFont(pose, label, new Position(lx + 4f, ly + 2f));
    }

    /**
     * 将共享预览裁剪在 AUI 元素的内容区内。
     * @param pose 当前 AUI 绘制位姿栈
     * @param target 维护页选中的子系统
     */
    private void drawMaintenance(PoseStack pose, AbstractSubsystem target) {
        Rect rect = Rect.of(this);
        Position position = rect.getContentPosition();
        var size = rect.box.innerSize();
        float x = (float) position.x, y = (float) position.y;
        float width = (float) size.width(), height = (float) size.height();
        if (!(width > 0f && height > 0f && Float.isFinite(width) && Float.isFinite(height))) return;
        Base.commitDraws();
        Mask.pushMask(pose, x, y, width, height, CLIP_RADII);
        try {
            maintenance.draw(pose, target, Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false),
                    x, y, width, height, getOwnerDocument().getViewport().renderScale());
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
     * 在客户端渲染线程绘制快照中的子零件，并在当前绘制目标上提交本次批次。
     * HUD 可以透视车壳查看内构；维护预览只画车体，按深度遮挡并按面着色。
     *
     * @param pose 当前绘制位姿栈
     * @param layout 提供待绘子零件的快照
     * @param projection 从世界空间到当前绘制区域的投影矩阵
     * @param partialTick 当前帧在相邻客户端 tick 间的插值比例
     * @param damage 是否为 HUD 的零件按耐久染色
     * @param internal 是否只绘制 HUD 的子系统内构层
     * @param target 维护页选中的子系统；为 {@code null} 时使用 HUD 绘制方式
     */
    static void drawGeometry(PoseStack pose, SeatMapLayout.Snapshot layout, Matrix4f projection,
                             float partialTick, boolean damage, boolean internal, @Nullable AbstractSubsystem target) {
        var renderType = target == null ? MMRenderTypes.solidXray() : MMRenderTypes.MAINTENANCE_SOLID;
        // 车壳允许各零件的损伤色按骨骼批次混合。内构需要无 UV 的面，维护预览需要面法线。
        boolean hasAR = ARCompat.INSTANCE.getIS_LOADED();
        if (target == null && !internal && hasAR
                && ARCompat.INSTANCE.tryDrawHudBones(renderType, buffer ->
                        emitGeometry(pose, layout, projection, partialTick, damage, false, null, buffer, false))) return;

        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        VertexConsumer buffer = buffers.getBuffer(renderType);
        try {
            // AR 拒绝该批次时避免逐方块提交到其他阶段。单独安装 Sodium 时允许其快写。
            emitGeometry(pose, layout, projection, partialTick, damage, internal, target,
                    target == null ? buffer : new MaintenanceShading(buffer), target != null || hasAR);
        } finally {
            // 离屏目标必须在批次提交后才能还原，否则顶点会画到界面目标上。
            buffers.endBatch(renderType);
        }
    }

    /**
     * 客户端渲染线程写入一层模型，批次由调用方提交。
     * @param pose 元素的绘制位姿
     * @param layout 待绘子零件快照
     * @param projection 世界坐标到元素的变换
     * @param partialTick 帧内插值比例
     * @param damage 是否按耐久染色
     * @param internal 是否只画内构
     * @param target 维护预览选中的子系统，HUD 使用 null
     * @param buffer 当前图层的顶点缓冲
     * @param skipAcceleration 是否强制车壳逐顶点写入当前缓冲
     */
    private static void emitGeometry(PoseStack pose, SeatMapLayout.Snapshot layout, Matrix4f projection,
                                     float partialTick, boolean damage, boolean internal,
                                     @Nullable AbstractSubsystem target, VertexConsumer buffer, boolean skipAcceleration) {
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
                    if (internal) {
                        drawSubsystemBones(sub, bones, model.getPose(), pose, buffer, partialTick);
                    } else {
                        int color = target != null ? (sub.getPart() == target.getSubPart().getPart() ? MAINTENANCE_PART : MAINTENANCE_MODEL)
                                : damage ? modelColor(sub) : MODEL_COLOR;
                        for (OBone bone : bones.values()) {
                            ModelRenderHelperKt.render(bone, model.getPose(), pose, buffer,
                                    Brightness.FULL_BRIGHT.pack(), OverlayTexture.NO_OVERLAY, color, partialTick, false, skipAcceleration);
                        }
                    }
                } finally {
                    pose.popPose();
                }
            }
        } finally {
            pose.popPose();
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

    /** 零件状态层：健康零件用剪影基色，低于 50% 或已毁坏时按色带偏红 */
    private static int modelColor(SubPart sub) {
        float max = sub.getMaxDurability();
        if (max <= 0f) return MODEL_COLOR;
        float ratio = Math.max(0f, Math.min(1f, sub.getDurability() / max));
        if (ratio >= 0.5f && !sub.isDestroyed()) return MODEL_COLOR;
        // 黄 → 橙 → 暗红 → 毁坏近黑
        int rgb = ratio <= 0f ? 0x1A0000
                : ratio < 0.25f ? tint(0x8B0000, 0xC03000, ratio / 0.25f)
                : tint(0xC03000, 0xFFB020, (ratio - 0.25f) / 0.25f);
        return (MODEL_COLOR_DAMAGED_ALPHA << 24) | rgb;
    }

    private static int tint(int from, int to, float t) {
        int r = (int) (((from >> 16) & 0xFF) + (((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * t);
        int g = (int) (((from >> 8) & 0xFF) + (((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * t);
        int b = (int) ((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * t);
        return (r << 16) | (g << 8) | b;
    }

}
