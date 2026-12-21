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
import com.sighs.apricityui.style.Text;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.render.MMRenderTypes;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.SubsystemDurabilityColors;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.molang.HudVehicleSnapshot;
import io.github.sweetzonzi.machine_max.client.render.gui.seat.SeatMapLayout;
import io.github.sweetzonzi.machine_max.client.render.renderable.AuiHudAnimatable;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Brightness;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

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
     * 在客户端渲染线程释放维护预览的离屏缓冲。
     * 关闭页面、替换预览元素或重建缓冲时调用；没有缓冲时无操作。
     */
    public void releaseMaintenanceSurface() {
        maintenance.close();
    }

    /**
     * 在客户端主线程注册维护预览的输入事件。
     * 左键拖动调整视角，双击复位，滚轮缩放并阻止维护栏随之滚动。
     */
    private void bindOrbit() {
        orbitBound = true;
        addEventListener("mousedown", event -> {
            if (maintenanceTarget == null || !(event instanceof MouseEvent mouse)
                    || mouse.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return;
            orbitDragging = true;
            orbitX = mouse.clientX;
            orbitY = mouse.clientY;
            if (mouse.clickCount == 2) maintenance.resetView();
            mouse.preventDefault();
        });
        addEventListener("mousemove", event -> {
            if (!orbitDragging || !(event instanceof MouseEvent mouse)) return;
            maintenance.orbit(mouse.clientX - orbitX, mouse.clientY - orbitY);
            orbitX = mouse.clientX;
            orbitY = mouse.clientY;
        });
        addEventListener("mouseup", event -> {
            if (event instanceof MouseEvent mouse && mouse.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) orbitDragging = false;
        });
        addEventListener("wheel", event -> {
            if (maintenanceTarget == null || !(event instanceof MouseEvent mouse) || mouse.deltaY == 0d) return;
            maintenance.zoom(-mouse.deltaY / 36d);
            mouse.preventDefault();
        });
    }

    /**
     * 在客户端渲染线程的 AUI 内容阶段绘制载具。
     * 优先使用维护页目标；HUD 快照只用于同一装配体，防止切换载具时画出上一台的标记。
     *
     * @param pose 当前 AUI 绘制位姿栈
     * @param phase AUI 当前绘制阶段；载具几何只在内容阶段提交
     */
    @Override
    public void drawPhase(PoseStack pose, Base.RenderPhase phase) {
        super.drawPhase(pose, phase);
        if (phase != Base.RenderPhase.BODY) return;
        var target = maintenanceTarget;
        var context = AuiHudAnimatable.vehicleModelContext(getOwnerDocument());
        if (target == null && context == null) return;
        try {
            if (target != null) {
                drawMaintenance(pose, target);
            } else if (context != null && context.runtime().host() instanceof AbstractSubsystem source
                    && source.getSubPart().part.assembly instanceof VehicleCore vehicle) {
                HudVehicleSnapshot snapshot = context.runtime().frame().vehicle();
                if (vehicle.getAssemblyId().equals(snapshot.assemblyId())) {
                    drawVehicle(pose, vehicle, context.partialTick(), snapshot);
                }
            }
        } catch (RuntimeException failure) {
            String source = context == null ? "maintenance" : context.styleId().toString();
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
