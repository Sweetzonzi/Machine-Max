package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.physics.mesh.BoxShapeMesh;
import cn.solarmoon.spark_core.util.SparkMathKt;
import cn.solarmoon.spark_core.visual_effect.VisualEffectRenderer;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleAssemblyHelper;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillSnap;
import io.github.sweetzonzi.machine_max.common.item.prop.AssemblyItem;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillItem;
import io.github.sweetzonzi.machine_max.common.item.prop.PuttyItem;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import net.minecraft.client.renderer.LevelRenderer;
import io.github.sweetzonzi.machine_max.common.item.prop.VehicleBlueprintItem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.visual.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Brightness;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.awt.*;
import java.util.function.Function;

public class PartAssemblyRenderer extends VisualEffectRenderer {

    private Player player;
    private DrillItem.Status drillStatus;
    private Vec3 drillCoordinates;
    private boolean curvedFallback;
    private PuttyItem.Target puttyTarget;

    @Override
    public void tick() {
        player = Minecraft.getInstance().player;
        if (player == null) return;
        // 清理无效的包围盒和投影
        Item rightItem = player.getMainHandItem().getItem();
        Item leftItem = player.getOffhandItem().getItem();
        if (rightItem instanceof VehicleBlueprintItem
                || leftItem instanceof VehicleBlueprintItem
                || rightItem instanceof AssemblyItem
                || leftItem instanceof AssemblyItem) {
        } else {
            VisualEffectHelper.boundingBox = null;
            VisualEffectHelper.vehicleProjection = null;
        }

        var helper = VehicleAssemblyHelper.getInstance();
        if (helper.getPartType() instanceof RegularPartType type) {
            VariantAttr variantAttr = helper.getVariant();
            if (variantAttr == null) {
                VisualEffectHelper.partToPlace = null;
                return;
            }
            if (VisualEffectHelper.partToPlace == null || VisualEffectHelper.partToPlace.variantAttr != variantAttr) {
                VisualEffectHelper.partToPlace = new PartAnimatable(player.level(), type, helper.getVariantName());
                VisualEffectHelper.partToPlace.setTransform(new Transform(
                        PhysicsHelperKt.toBVector3f(player.level().clip(new ClipContext(
                                player.getEyePosition(),
                                player.getEyePosition().add(player.getViewVector(1).scale(player.getAttributeValue(Attributes.ENTITY_INTERACTION_RANGE))),
                                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).getLocation()),
                        Quaternion.IDENTITY
                ));
            }
        } else {
            VisualEffectHelper.partToPlace = null;
        }
    }

    @Override
    public void physTick(@NotNull PhysicsLevel physicsLevel) {
    }

    @Override
    public @NotNull RenderLevelStageEvent.Stage getRenderStage() {
        return RenderLevelStageEvent.Stage.AFTER_ENTITIES;
    }

    @Override
    public void render(@NotNull RenderLevelStageEvent event, @NotNull MultiBufferSource bufferSource, float partialTick) {
        drillStatus = null;
        drillCoordinates = null;
        puttyTarget = null;
        if (player == null || !SeatSubsystem.canUseItems(player)) return;
        Vec3 camPos = event.getCamera().getPosition();
        PoseStack poseStack = event.getPoseStack();
        Item held = player.getMainHandItem().getItem();
        if (held instanceof DrillItem drill) {
            renderFreePoints(camPos, poseStack, bufferSource, partialTick, point -> Color.LIGHT_GRAY);
            // 第一人称与相机共用渲染帧原点；第三人称不能从后移的相机穿过玩家发射射线。
            var camera = event.getCamera();
            Vec3 eye = camera.getEntity() == player && !camera.isDetached() ? camPos : player.getEyePosition(partialTick);
            var target = drill.preview(player, eye);
            if (target != null) {
                drillStatus = target.status();
                drillCoordinates = DrillItem.coordinatesFromSubPartOrigin(target.surface());
                curvedFallback = drill.clientSnap().effectiveMode(target.surface().hitBox().attr.shapeType)
                        != drill.clientSnap().mode();
                if (target.grid() != null) {
                    renderDrillGrid(target.surface().subPart(), target.grid(), drill.clientSnap().step(),
                            camPos, poseStack, bufferSource, partialTick);
                }
                renderDrillPreview(target, camPos, poseStack, bufferSource, partialTick);
            }
        } else if (held instanceof PuttyItem putty) {
            var hit = putty.target(player);
            puttyTarget = hit;
            var selected = hit != null && hit.status() == PuttyItem.Status.READY ? hit.connector() : null;
            renderFreePoints(camPos, poseStack, bufferSource, partialTick, point -> {
                if (point == selected) return Color.YELLOW;
                return putty.fillStatus(player, point) == PuttyItem.Status.READY ? Color.CYAN : Color.LIGHT_GRAY;
            });
        } else {
            renderPartToAssembly(camPos, poseStack, bufferSource, partialTick);
        }
        renderBoundingBoxes(camPos, poseStack, bufferSource, partialTick);
        renderVehicleProjection(camPos, poseStack, bufferSource, partialTick);
        // 履带铺设预览：草稿在客户端，几何与真正的履带同源，见 TrackLayingPreview
        TrackLayingPreview.render(camPos, poseStack, bufferSource, partialTick);
    }

    public void renderPartToAssembly(Vec3 camPos, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick) {
        if (player == null) return;
        var helper = VehicleAssemblyHelper.getInstance();
        if (helper.getPartType() instanceof RegularPartType partType) {
            String variant = helper.getVariantName();
            renderAttachPoints(partType, variant, camPos, poseStack, bufferSource, partialTick);
            renderPart(camPos, poseStack, bufferSource, partialTick);
        } else {
            VisualEffectHelper.partToPlace = null;
        }
    }

    public void renderPart(Vec3 camPos, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick) {
        if (player == null) return;
        if (VisualEffectHelper.partToPlace instanceof PartAnimatable part) {
            poseStack.pushPose();
            poseStack.translate(-camPos.x, -camPos.y, -camPos.z);
            for (SubPartAnimatable subPart : part.getSubParts().values()) {
                poseStack.pushPose();
                poseStack.mulPose(subPart.getRenderWorldPositionMatrix(partialTick));
                for (OBone bone : subPart.getBones().values()) {
                    ModelRenderHelperKt.render(
                            bone,
                            subPart.getModelController().getModel().getPose(),
                            poseStack,
                            bufferSource.getBuffer(RenderType.entityTranslucent(subPart.getModelController().getTextureLocation())),
                            Brightness.FULL_BRIGHT.pack(),
                            OverlayTexture.NO_OVERLAY,
                            new Color(255, 255, 255, 64).getRGB(),
                            partialTick,
                            false
                    );
                }
                poseStack.popPose();
            }
            poseStack.popPose();
        }
    }

    /** 与补土高亮使用同一次射线判定。 */
    @org.jetbrains.annotations.Nullable
    public PuttyItem.Target puttyTarget() {
        return puttyTarget;
    }

    /** HUD 在世界渲染之后读取本帧的结果，不重复发起物理射线。 */
    @org.jetbrains.annotations.Nullable
    public DrillItem.Status drillStatus() {
        return drillStatus;
    }

    /** 返回本帧钻孔命中的 start_bone 局部米制坐标。 */
    @org.jetbrains.annotations.Nullable
    public Vec3 drillCoordinates() {
        return drillCoordinates;
    }

    /** 玩家选择表面模式但当前形状需临时使用空间网格。 */
    public boolean curvedFallback() {
        return curvedFallback;
    }

    /** 装配按配对条件着色；工具模式只突出瞄准的空孔。 */
    public void renderAttachPoints(RegularPartType partType, String variant, Vec3 camPos, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick) {
        var source = VehicleAssemblyHelper.getInstance().getConnector();
        renderFreePoints(camPos, poseStack, bufferSource, partialTick, connector -> source != null
                && VehicleAssemblyHelper.partConnectorMatches(source, connector, partType, variant) ? Color.GREEN : Color.RED);
    }

    /** 只绘制仍在物理世界中的空闲判定体，沿用装配预览的插值。 */
    private void renderFreePoints(Vec3 camPos, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick,
                                  Function<AbstractConnector, Color> color) {
        var iterator = VisualEffectHelper.attachPoints.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            var connector = entry.getKey();
            var body = entry.getValue();
            if (body == null || !body.isInWorld()) {
                iterator.remove();
            } else if (!connector.hasPart()) {
                renderShape(body, camPos, color.apply(connector), poseStack, bufferSource, partialTick);
            }
        }
    }

    /** 只画准星所在平面的参考线，不裁切板边，也不为周围交点发射射线。 */
    private static void renderDrillGrid(SubPart host,
                                        DrillSnap.Projection grid, DrillSnap.Step step, Vec3 camera,
                                        PoseStack stack, MultiBufferSource buffers, float partialTick) {
        int radius = switch (step) {
            case PIXEL -> 5;
            case DECIMETER -> 4;
            case QUARTER -> 2;
            case METER -> 1;
        };
        var lines = buffers.getBuffer(RenderType.lines());
        stack.pushPose();
        stack.translate(-camera.x, -camera.y, -camera.z);
        stack.mulPose(host.getWorldPositionMatrix(partialTick));
        // 网格在 start_bone 米制空间，先逆变换到质心局部系，再由插值刚体矩阵带动。
        var center = host.attr.massCenterTransform;
        var shift = center.getTranslation();
        stack.mulPose(SparkMathKt.toQuaternionf(center.getRotation()).invert());
        stack.translate(-shift.x, -shift.y, -shift.z);
        var p = grid.point().add(grid.normal().scale(0.002));
        stack.translate(p.x, p.y, p.z);
        drawGridFamily(stack.last(), lines, grid.u(), grid.v(), radius);
        drawGridFamily(stack.last(), lines, grid.v(), grid.u(), radius);
        stack.popPose();
    }

    /** 同方向的线共用单位方向；两端淡出至透明，额外延伸半格使最外圈交点仍可见。 */
    private static void drawGridFamily(PoseStack.Pose pose, VertexConsumer lines, Vec3 along, Vec3 across, int radius) {
        var direction = along.normalize().toVector3f();
        var end = along.scale(radius + 0.5);
        for (int i = -radius; i <= radius; i++) {
            var mid = across.scale(i);
            float alpha = i == 0 ? 0.55f : 0.30f * (1 - Math.abs(i) / (radius + 1f));
            gridVertex(pose, lines, mid.subtract(end), direction, 0);
            gridVertex(pose, lines, mid, direction, alpha);
            gridVertex(pose, lines, mid, direction, alpha);
            gridVertex(pose, lines, mid.add(end), direction, 0);
        }
    }

    /** 原版线段着色器用法线属性传递线方向，两个端点必须一致。 */
    private static void gridVertex(PoseStack.Pose pose, VertexConsumer lines, Vec3 p, Vector3f direction, float alpha) {
        lines.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                .setColor(1f, 1f, 1f, alpha).setNormal(pose, direction.x, direction.y, direction.z);
    }

    /** 按子零件质心插值还原预览框，短线沿表面法线朝外。预览不创建物理体。 */
    private void renderDrillPreview(DrillItem.Target target, Vec3 camPos, PoseStack stack,
                                    MultiBufferSource buffers, float partialTick) {
        var pose = target.pose();
        if (pose == null) return;
        var local = pose.getPosition();
        var surface = target.surface();
        var body = surface.subPart().getWorldPositionMatrix(partialTick);
        var lines = buffers.getBuffer(RenderType.lines());
        float radius = AbstractConnector.PICK_HALF_EXTENT;
        stack.pushPose();
        stack.translate(-camPos.x, -camPos.y, -camPos.z);
        stack.mulPose(body);
        stack.translate(local.x, local.y, local.z);
        stack.mulPose(pose.getRotation());
        LevelRenderer.renderLineBox(stack, lines, -radius, -radius, -radius, radius, radius, radius, 0f, 1f, 1f, 1f);
        var id = surface.hitBox().attr.getEffectiveMaterial().mount().connector().orElseThrow();
        var axis = Axis.axisToVector(MMDynamicRes.CONNECTORS.get(id).direction());
        stack.mulPose(new org.joml.Quaternionf().rotationTo(0, 0, 1, axis.x, axis.y, axis.z));
        LevelRenderer.renderLineBox(stack, lines, -.007, -.007, 0, .007, .007, radius * 1.6, 0f, 1f, 1f, 1f);
        stack.popPose();
    }

    private void renderBoundingBoxes(Vec3 camPos, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick) {
        if (player == null) return;
        RenderableBoundingBox boundingBox = VisualEffectHelper.boundingBox;
        if (boundingBox != null) {
            renderBoundingBox(boundingBox, camPos, poseStack, bufferSource, partialTick);
        }
    }

    /**
     * 渲染载具蓝图/装配体的3D投影预览。
     * <p>使用半透明颜色渲染，颜色取自{@link VisualEffectHelper#boundingBox}的状态（绿色可放置/红色碰撞）。</p>
     *
     * @param camPos       摄像机位置
     * @param poseStack    位姿栈
     * @param bufferSource 渲染缓冲区
     * @param partialTick  部分刻
     */
    private void renderVehicleProjection(Vec3 camPos, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick) {
        if (player == null) return;
        VehicleAnimatable vehicle = VisualEffectHelper.vehicleProjection;
        if (vehicle == null) return;
        
        // 取用AABB颜色，若AABB不存在则使用默认绿色
        Color baseColor;
        if (VisualEffectHelper.boundingBox != null) {
            baseColor = VisualEffectHelper.boundingBox.getColor();
        } else {
            baseColor = Color.GREEN;
        }
        // 转换为半透明颜色（Alpha = 64）
        Color translucentColor = new Color(baseColor.getRed(), baseColor.getGreen(), baseColor.getBlue(), 64);
        
        poseStack.pushPose();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);
        for (SubPartAnimatable subPart : vehicle.getSubParts().values()) {
            poseStack.pushPose();
            poseStack.mulPose(subPart.getRenderWorldPositionMatrix(partialTick));
            for (OBone bone : subPart.getBones().values()) {
                ModelRenderHelperKt.render(
                        bone,
                        subPart.getModelController().getModel().getPose(),
                        poseStack,
                        bufferSource.getBuffer(RenderType.entityTranslucent(subPart.getModelController().getTextureLocation())),
                        Brightness.FULL_BRIGHT.pack(),
                        OverlayTexture.NO_OVERLAY,
                        translucentColor.getRGB(),
                        partialTick,
                        false
                );
            }
            poseStack.popPose();
        }
        poseStack.popPose();
    }

    private void renderBoundingBox(RenderableBoundingBox boundingBox, Vec3 camPos, PoseStack poseStack, MultiBufferSource bufferSource, float partialTick) {
        poseStack.pushPose();//开始渲染
        Matrix4f transform = boundingBox.getTransformMatrix(partialTick);
        BoxShapeMesh mesh = new BoxShapeMesh();
        mesh.update(new BoxCollisionShape(boundingBox.getXExtent(), boundingBox.getYExtent(), boundingBox.getZExtent()));
        renderBox(mesh, transform, camPos, boundingBox.getColor(), poseStack, bufferSource);
        poseStack.popPose();//结束渲染
    }

    private void renderShape(
            PhysicsCollisionObject body,
            Vec3 camPos,
            Color color,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            float partialTick
    ) {
        if (body.getCollisionShape() instanceof BoxCollisionShape boxShape) {
            poseStack.pushPose();//开始渲染
            BoxShapeMesh mesh = new BoxShapeMesh();
            mesh.update(boxShape);
            Matrix4f transform = SparkMathKt.toMatrix4f(SparkMathKt.lerp(
                    PhysicsBodyExtensionKt.stateOf(body).getLastTransform(),
                    PhysicsBodyExtensionKt.stateOf(body).getTransform(),
                    partialTick).toTransformMatrix());
            renderBox(mesh, transform, camPos, color, poseStack, bufferSource);
            poseStack.popPose();//结束渲染
        }
    }

    private void renderBox(
            BoxShapeMesh mesh,
            Matrix4f transform,//形状的变换矩阵，需要经过插值计算
            Vec3 camPos,
            Color color,
            PoseStack poseStack,
            MultiBufferSource bufferSource
    ) {
        poseStack.pushPose();//开始渲染
        var buffer = bufferSource.getBuffer(RenderType.lines());
        var edges = mesh.getEdgesOrder();
        for (int i = 0; i < edges.length; i += 2) {
            Vector3f from = mesh.getWorldVertexPosition(edges[i], transform).sub(camPos.toVector3f(), new Vector3f());
            Vector3f to = mesh.getWorldVertexPosition(edges[i + 1], transform).sub(camPos.toVector3f(), new Vector3f());
            Vector3f normal = to.sub(from, new Vector3f()).normalize();
            int packedColor = color.getRGB();
            buffer.addVertex(poseStack.last().pose(), from.x(), from.y(), from.z()).setColor(packedColor).setNormal(poseStack.last(), normal.x(), normal.y(), normal.z());
            buffer.addVertex(poseStack.last().pose(), to.x(), to.y(), to.z()).setColor(packedColor).setNormal(poseStack.last(), normal.x(), normal.y(), normal.z());
        }
        poseStack.popPose();//结束渲染
    }
}
