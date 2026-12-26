package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.SeatedPassengerBounds;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatHumanoidPose;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 回放用的静态乘员网格。客户端主线程仅采集基础模型的四边形位置，
 * 不调用世界渲染、装备层、名牌与阴影，播放只读取快照。
 */
final class ReplayCrewModel {
    final float[] vertices;
    final Vector3f min = new Vector3f(Float.POSITIVE_INFINITY);
    final Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY);
    final Vector3f center = new Vector3f();

    /**
     * @param vertices 宿主局部坐标，每个四边形占 12 个浮点数，与车体网格共用绘制路径
     */
    private ReplayCrewModel(float[] vertices) {
        this.vertices = vertices;
        for (int i = 0; i < vertices.length; i += 3) {
            center.set(vertices[i], vertices[i + 1], vertices[i + 2]);
            min.min(center);
            max.max(center);
        }
        center.set(min).add(max).mul(.5f);
    }

    /**
     * 客户端主线程取座位动画定位器，按世界乘员渲染的枢轴、骑乘下偏及座椅缩放顺序烘焙。
     * 已经离座的受害者按战果中的座位摆放，缺失实体和自定义非生物渲染器使用坐姿人形。
     *
     * @param seat 受击时的座位
     * @param entity 本端可解析的乘员，允许为空
     * @return 独立于实体寿命的局部网格，坐姿人形也无法采集时为空
     */
    @Nullable
    static ReplayCrewModel capture(SeatSubsystem seat, @Nullable LivingEntity entity) {
        var mc = Minecraft.getInstance();
        var local = seat.getSeatPointLocalTransform();
        var actor = seat.getVehicleCore().getActorEntity();
        Vec3 attachment = entity != null && actor != null ? entity.getVehicleAttachmentPoint(actor) : new Vec3(0, .6, 0);
        double pivot = SeatedPassengerBounds.RENDER_PIVOT_Y;
        var bodyRotation = seat.getSubPart().getQuaternionf();
        var localRotation = SparkMathKt.toQuaternionf(local.getRotation());
        var offset = bodyRotation.transformInverse(
                new Vector3f((float) -attachment.x, (float) (pivot - attachment.y), (float) -attachment.z));
        var position = SparkMathKt.toVec3(local.getTranslation());
        // 隐藏乘员的座位没有主世界身体朝向，按座椅局部 -Z 安放。
        // 阵亡离座后动作采样可能已清空，有默认坐姿的座位也按锁定姿态处理。
        boolean locked = entity == null || !seat.attr.staticAttribute.renderPassenger
                || seat.getPassengerPose().hasAnyTracks()
                || seat.getPassengerId() != entity.getId() && seat.attr.isPassengerAnimationEnabled()
                && seat.attr.hasDefaultPassengerAnimation();
        float yaw = SeatHumanoidPose.renderBodyYaw(entity == null ? 0 : entity.yBodyRot,
                new Quaternionf(bodyRotation).mul(localRotation), locked);
        float size = entity == null ? 1 : entity.getScale();
        if (entity instanceof Player) size *= .9375f;
        var pose = modelPose(position.add(offset.x, offset.y, offset.z), localRotation,
                seat.attr.staticAttribute.passengerScale, yaw, size);

        if (entity != null && mc.getEntityRenderDispatcher().getRenderer(entity) instanceof LivingEntityRenderer<?, ?> renderer) {
            try {
                var mesh = bake(renderer.getModel(), entity, pose);
                if (mesh != null) return mesh;
            } catch (RuntimeException ex) {
                MachineMax.LOGGER.debug("无法采集乘员基础模型 {}", entity.getType(), ex);
            }
        }
        var fallback = new HumanoidModel<>(mc.getEntityModels().bakeLayer(ModelLayers.PLAYER));
        fallback.young = false;
        fallback.leftLeg.xRot = fallback.rightLeg.xRot = -1.41f;
        fallback.leftLeg.yRot = -.31f;
        fallback.rightLeg.yRot = .31f;
        fallback.rightArm.xRot = fallback.leftArm.xRot = -.63f;
        return new Collector().collect(fallback, pose);
    }

    /**
     * 将原版模型坐标映射到宿主刚体。乘员绕座椅枢轴按座椅局部三轴缩放，
     * 身体偏航和实体自身比例只作用于模型，枢轴在刚体上的位置保持固定。
     *
     * @param pivotInBody 扣除骑乘下偏后的渲染枢轴，单位为方块
     * @param localRotation 座椅相对宿主刚体的旋转
     * @param passengerScale 座椅指定的局部 X、Y、Z 缩放倍率
     * @param yaw 身体相对座椅的渲染偏航，单位为度
     * @param size 实体自身的等比缩放倍率，含玩家模型校正
     * @return 可直接采集基础模型的独立姿态栈
     */
    static PoseStack modelPose(Vec3 pivotInBody, Quaternionf localRotation, Vec3 passengerScale, float yaw, float size) {
        var pose = new PoseStack();
        pose.translate(pivotInBody.x, pivotInBody.y, pivotInBody.z);
        pose.mulPose(localRotation);
        pose.scale((float) passengerScale.x, (float) passengerScale.y, (float) passengerScale.z);
        pose.translate(0, -SeatedPassengerBounds.RENDER_PIVOT_Y, 0);
        pose.mulPose(Axis.YP.rotationDegrees(180f - yaw));
        pose.scale(-size, -size, size);
        pose.translate(0, -1.501, 0);
        return pose;
    }

    /**
     * 客户端主线程单独采集基础模型，借用渲染器时恢复公共动画输入。人形模型的
     * setupAnim 会应用座椅动作，离座后采用原版骑乘动作，避免采集死亡翻转。
     *
     * @param source 渲染器为该实体选择的模型
     * @param entity 该渲染器对应的实体
     * @param pose 座椅到宿主的变换
     * @return 成功采集的模型，非四边形或超限时为空
     */
    @SuppressWarnings("unchecked")
    @Nullable
    private static ReplayCrewModel bake(EntityModel<?> source, LivingEntity entity, PoseStack pose) {
        var model = (EntityModel<LivingEntity>) source;
        boolean riding = model.riding, young = model.young;
        float attackTime = model.attackTime;
        try {
            model.riding = true;
            model.young = entity.isBaby();
            model.attackTime = 0;
            model.prepareMobModel(entity, 0, 0, 1);
            model.setupAnim(entity, 0, 0, entity.tickCount, Mth.wrapDegrees(entity.yHeadRot - entity.yBodyRot), entity.getXRot());
            return new Collector().collect(model, pose);
        } finally {
            model.riding = riding;
            model.young = young;
            model.attackTime = attackTime;
        }
    }

    /** CPU 侧采集模型顶点。非标准模型不能无限制扩充单名乘员的几何。 */
    private static final class Collector implements VertexConsumer {
        private static final int MAX_VERTICES = 4096;
        private final FloatArrayList data = new FloatArrayList(576);
        private boolean invalid;

        @Nullable
        private ReplayCrewModel collect(EntityModel<?> model, PoseStack pose) {
            pose.pushPose();
            try {
                model.renderToBuffer(pose, this, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
            } finally {
                pose.popPose();
            }
            if (invalid || data.isEmpty() || data.size() % 12 != 0) return null;
            return new ReplayCrewModel(data.toFloatArray());
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            if (data.size() >= MAX_VERTICES * 3 || !Float.isFinite(x + y + z)) invalid = true;
            if (!invalid) {
                data.add(x);
                data.add(y);
                data.add(z);
            }
            return this;
        }

        @Override public VertexConsumer setUv(float u, float v) { return this; }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
    }
}
