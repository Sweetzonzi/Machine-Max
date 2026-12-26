package io.github.sweetzonzi.machine_max.common.entity;

import cn.solarmoon.spark_core.physics.PhysicsHost;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 在座乘员的无状态几何派生工具：直接以 {@link SeatSubsystem#getSeatPointWorldTransform()} 与
 * {@code LivingEntityRendererMixin#onRenderStart} 的渲染变换（{@code 0.5 m} 旋转/缩放枢轴与
 * {@code passengerScale}）为基准计算世界外接坐姿包围盒与敞篷遮挡射线终点。
 *
 * <p>不对实体尺寸施加工程侧硬编码高度上限；仅裁去原版正的 {@code EntityAttachment.VEHICLE}
 * 骑乘下偏（例如玩家 {@code 0.6 m}），保留实体自身经 {@code Attributes.SCALE} 与
 * {@code passengerScale} 缩放后的真实宽高。座舱空间是否露头由内容包作者通过
 * {@code passenger_scale} 与座椅 locator 高度自行控制。</p>
 *
 * <p>不修改 {@code Entity.dimensions} 或 {@code eyeHeight}，避免破坏下车点搜索、手持物射出起点与眼位语义，
 * 也无需在上下车或姿态切换时手动配对刷新尺寸缓存。</p>
 */
public final class SeatedPassengerBounds {
    /** 与 {@code LivingEntityRendererMixin#onRenderStart} 保持一致的旋转/缩放枢轴高度（m）。 */
    public static final double RENDER_PIVOT_Y = 0.5;
    /** 敞篷遮挡射线终点在有效坐姿高度区间中的比例（玩家 {@code 0.6 + 1.2 * 0.85 = 1.62 m}，对齐眼高）。 */
    public static final double OCCLUSION_HEIGHT_RATIO = 0.85;
    private static final double MIN_POSITIVE_SCALE = 1.0e-3;

    private SeatedPassengerBounds() {
    }

    /**
     * 解析实体当前满足全部活态与物理归属门控的座位；任一门控不满足时返回 {@code null}。
     */
    @Nullable
    public static SeatSubsystem resolveActiveSeat(@Nullable Entity entity) {
        if (!(entity instanceof LivingEntity) || entity instanceof MMVehicleEntity) return null;
        if (!(entity instanceof IEntityMixin mixin)
                || !(mixin.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat)) {
            return null;
        }
        SubPart host = seat.getSubPart();
        VehicleCore vehicle = seat.getVehicleCore();
        MMVehicleEntity actor = vehicle == null ? null : vehicle.getActorEntity();
        if (host == null || host.isRemoved || actor == null || actor.isRemoved() || entity.getVehicle() != actor) {
            return null;
        }
        if (entity instanceof PhysicsHost physicsHost && !physicsHost.shouldCreateDefaultPhysicsBody()) {
            return null;
        }
        return seat;
    }

    /** 当前实体是否处于应由座椅派生碰撞箱的状态。 */
    public static boolean isEligible(@Nullable Entity entity) {
        return resolveActiveSeat(entity) != null;
    }

    /** 计算在座乘员当前世界外接坐姿 AABB；不满足门控或座椅变换无效时返回 {@code null}。 */
    @Nullable
    public static AABB computeWorldBox(@Nullable Entity entity) {
        SeatSubsystem seat = resolveActiveSeat(entity);
        if (seat == null) return null;
        MMVehicleEntity actor = seat.getVehicleCore().getActorEntity();
        return computeWorldBox(
                seat.getSeatPointWorldTransform(),
                entity.getBbWidth(),
                entity.getBbHeight(),
                entity.getVehicleAttachmentPoint(actor),
                seat.attr.staticAttribute.passengerScale
        );
    }

    /** 计算敞篷座遮挡射线的世界终点（有效坐姿高度 85% 处）；座椅无效时返回 {@code null}。 */
    @Nullable
    public static Vec3 occlusionTargetPoint(@Nullable LivingEntity entity, @Nullable SeatSubsystem seat) {
        if (entity == null || seat == null || seat.getSubPart() == null) return null;
        VehicleCore vehicle = seat.getVehicleCore();
        MMVehicleEntity actor = vehicle == null ? null : vehicle.getActorEntity();
        Vec3 attachment = actor != null ? entity.getVehicleAttachmentPoint(actor) : Vec3.ZERO;
        return computeOcclusionTargetPoint(
                seat.getSeatPointWorldTransform(),
                entity.getBbHeight(),
                attachment,
                seat.attr.staticAttribute.passengerScale
        );
    }

    /**
     * 纯函数：按与 {@code LivingEntityRendererMixin#onRenderStart} 完全一致的枢轴与缩放顺序，
     * 计算实体 {@code [y0, entityHeight]} 经 {@code passengerScale} 缩放与 {@code seatWorldTransform}
     * 旋转后的世界外接 AABB。其中 {@code y0} 仅裁去原版正的 {@code vehicleAttachment.y} 骑乘下偏
     * （并钳制至 {@code entityHeight * 0.5}），不设任何硬编码高度上限。
     */
    @Nullable
    public static AABB computeWorldBox(
            @Nullable Transform seatWorldTransform,
            float entityWidth,
            float entityHeight,
            @Nullable Vec3 vehicleAttachment,
            @Nullable Vec3 passengerScale
    ) {
        if (!isValidTransform(seatWorldTransform)
                || !isValidVec3(vehicleAttachment)
                || !Float.isFinite(entityWidth) || !Float.isFinite(entityHeight)
                || entityWidth <= 0f || entityHeight <= 0f) {
            return null;
        }
        Vec3 attachment = vehicleAttachment != null ? vehicleAttachment : Vec3.ZERO;
        double sx = safeScale(passengerScale != null ? passengerScale.x : 1.0);
        double sy = safeScale(passengerScale != null ? passengerScale.y : 1.0);
        double sz = safeScale(passengerScale != null ? passengerScale.z : 1.0);

        double y0 = seatedBottomY(entityHeight, attachment.y);
        double y1 = entityHeight;
        double yLocalMin = (y0 - RENDER_PIVOT_Y) * sy;
        double yLocalMax = (y1 - RENDER_PIVOT_Y) * sy;
        double localCenterY = 0.5 * (yLocalMin + yLocalMax);

        double hx = 0.5 * entityWidth * sx;
        double hy = 0.5 * (yLocalMax - yLocalMin);
        double hz = 0.5 * entityWidth * sz;

        Vector3f p = seatWorldTransform.getTranslation();
        double pivotX = p.x - attachment.x;
        double pivotY = p.y - attachment.y + RENDER_PIVOT_Y;
        double pivotZ = p.z - attachment.z;

        Quaternion q = seatWorldTransform.getRotation().clone().normalizeLocal();
        Matrix3f m = q.toRotationMatrix();
        Vector3f offset = m.mult(new Vector3f(0f, (float) localCenterY, 0f), new Vector3f());

        double cx = pivotX + offset.x;
        double cy = pivotY + offset.y;
        double cz = pivotZ + offset.z;

        double ex = Math.abs(m.get(0, 0)) * hx + Math.abs(m.get(0, 1)) * hy + Math.abs(m.get(0, 2)) * hz;
        double ey = Math.abs(m.get(1, 0)) * hx + Math.abs(m.get(1, 1)) * hy + Math.abs(m.get(1, 2)) * hz;
        double ez = Math.abs(m.get(2, 0)) * hx + Math.abs(m.get(2, 1)) * hy + Math.abs(m.get(2, 2)) * hz;

        double minX = cx - ex, minY = cy - ey, minZ = cz - ez;
        double maxX = cx + ex, maxY = cy + ey, maxZ = cz + ez;
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)) {
            return null;
        }
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * 纯函数：计算有效坐姿高度区间 {@code y0 + (entityHeight - y0) * OCCLUSION_HEIGHT_RATIO}
     * 经渲染枢轴、{@code passengerScale} 与座椅旋转变换后的世界遮挡终点。
     */
    @Nullable
    public static Vec3 computeOcclusionTargetPoint(
            @Nullable Transform seatWorldTransform,
            float entityHeight,
            @Nullable Vec3 vehicleAttachment,
            @Nullable Vec3 passengerScale
    ) {
        if (!isValidTransform(seatWorldTransform)
                || !isValidVec3(vehicleAttachment)
                || !Float.isFinite(entityHeight) || entityHeight <= 0f) {
            return null;
        }
        Vec3 attachment = vehicleAttachment != null ? vehicleAttachment : Vec3.ZERO;
        double sy = safeScale(passengerScale != null ? passengerScale.y : 1.0);
        double y0 = seatedBottomY(entityHeight, attachment.y);
        double targetY = y0 + (entityHeight - y0) * OCCLUSION_HEIGHT_RATIO;
        double localY = (targetY - RENDER_PIVOT_Y) * sy;

        Vector3f p = seatWorldTransform.getTranslation();
        double pivotX = p.x - attachment.x;
        double pivotY = p.y - attachment.y + RENDER_PIVOT_Y;
        double pivotZ = p.z - attachment.z;

        Quaternion q = seatWorldTransform.getRotation().clone().normalizeLocal();
        Vector3f offset = q.toRotationMatrix().mult(new Vector3f(0f, (float) localY, 0f), new Vector3f());

        double x = pivotX + offset.x;
        double y = pivotY + offset.y;
        double z = pivotZ + offset.z;
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        return new Vec3(x, y, z);
    }

    /** 仅裁去原版正的骑乘附件下偏（如玩家 {@code 0.6 m}），负值或零保持实体底面 {@code 0}。 */
    private static double seatedBottomY(float entityHeight, double attachmentY) {
        return attachmentY > 0.0 ? Math.min(attachmentY, entityHeight * 0.5) : 0.0;
    }

    private static boolean isValidVec3(@Nullable Vec3 vec) {
        return vec == null || (Double.isFinite(vec.x) && Double.isFinite(vec.y) && Double.isFinite(vec.z));
    }

    private static boolean isValidTransform(@Nullable Transform transform) {
        if (transform == null) return false;
        Vector3f p = transform.getTranslation();
        Quaternion q = transform.getRotation();
        if (p == null || q == null) return false;
        if (!Float.isFinite(p.x) || !Float.isFinite(p.y) || !Float.isFinite(p.z)) return false;
        if (!Float.isFinite(q.getX()) || !Float.isFinite(q.getY())
                || !Float.isFinite(q.getZ()) || !Float.isFinite(q.getW())) {
            return false;
        }
        float norm = q.norm();
        return Float.isFinite(norm) && norm > 1.0e-8f;
    }

    private static double safeScale(double value) {
        return Double.isFinite(value) && value > MIN_POSITIVE_SCALE ? value : 1.0;
    }
}
