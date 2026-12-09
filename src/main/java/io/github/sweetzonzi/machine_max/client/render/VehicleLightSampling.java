package io.github.sweetzonzi.machine_max.client.render;

import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LightingSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * 载具灯光的共享采样：门禁、定位器存在性与这一帧的世界位姿。
 *
 * <p>体积光渲染器与屏幕空间车灯来源必须看到同一盏灯、同一个位姿，否则光柱与表面光会错位。
 * 本类只做只读采样，不修改 {@code VisualEffectHelper.lightingSubsystems}；集合的清理仍由
 * {@code LightSourceRenderer#tick} 这个生命周期所有者负责。</p>
 *
 * <p>只允许在客户端主线程/渲染线程调用。</p>
 */
public final class VehicleLightSampling {

    private VehicleLightSampling() {
    }

    /**
     * 判断一盏灯这一帧是否应当参与绘制。
     *
     * <p>条件与体积光渲染器的门禁一致：宿主子零件在当前维度、刚体已入世界、子系统处于激活态。
     * 定位器是否存在由 {@link #resolveWorldTransform} 单独判断。</p>
     *
     * @param subsystem 灯光子系统，允许 null
     * @param level     当前客户端维度，允许 null
     * @return 可以参与本帧绘制时返回 true
     */
    public static boolean isRenderable(@Nullable LightingSubsystem subsystem, @Nullable Level level) {
        if (subsystem == null || level == null) return false;
        try {
            SubPart subPart = subsystem.getSubPart();
            return subPart != null
                    && subPart.getLevel() == level
                    && subPart.body != null
                    && subPart.body.isInWorld()
                    && subsystem.isActive();
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * 判断失效的灯光是否应从共享集合中移除。
     *
     * @param subsystem 灯光子系统，允许 null
     * @param level     当前客户端维度，允许 null
     * @return 宿主已不存在或已移除时返回 true
     */
    public static boolean shouldRemove(@Nullable LightingSubsystem subsystem, @Nullable Level level) {
        if (subsystem == null) return true;
        try {
            SubPart subPart = subsystem.getSubPart();
            if (subPart == null) return true;
            return level != null && subPart.isRemoved();
        } catch (Exception ignored) {
            return true;
        }
    }

    /**
     * 取这一帧灯光的世界位姿。
     *
     * <p>{@code follow_animation} 为假时读绑定定位器：光源只随刚体运动，骨骼动画不影响它。
     * 为真时读画出来的那一帧骨骼，动画灯因此贴住灯具本体。模型尚未发布时
     * {@link SubPart#getAnimatedLocatorWorldTransform} 已退回绑定姿态，这里不再兜底。</p>
     *
     * @param subsystem   灯光子系统
     * @param partialTick 与实体绘制相同的插值系数
     * @return 世界位姿；定位器不存在或宿主缺失时返回 null
     */
    @Nullable
    public static Transform resolveWorldTransform(LightingSubsystem subsystem, float partialTick) {
        SubPart subPart = subsystem.getSubPart();
        if (subPart == null) return null;
        String locatorName = subsystem.attr.getLightLocator();
        if (locatorName == null || locatorName.isEmpty()
                || !subPart.attr.getLocatorTransforms().containsKey(locatorName)) {
            return null;
        }
        if (subsystem.attr.isFollowAnimation()) {
            Transform animated = subPart.getAnimatedLocatorWorldTransform(locatorName, partialTick);
            if (animated != null) return animated;
        }
        return subPart.getLerpedLocatorWorldTransform(locatorName, partialTick);
    }

    /**
     * 取这一帧灯光在视空间的位置，供屏幕空间来源直接提交。
     *
     * <p>位姿采样与锥形几何共用 {@link #resolveWorldTransform}；这里只把世界坐标差乘进视图矩阵，
     * 调用方拿到的是 JOML 向量，不需要在渲染代码里再碰 JME 数学。</p>
     *
     * @param subsystem   灯光子系统
     * @param partialTick 与实体绘制相同的插值系数
     * @param camera      相机世界坐标
     * @param modelView   本帧的纯旋转视图矩阵
     * @param out         写入视空间位置的向量
     * @return 定位器存在且取到位姿时返回 true；否则 {@code out} 不被修改
     */
    public static boolean resolveViewPosition(LightingSubsystem subsystem, float partialTick,
                                              Vec3 camera, Matrix4f modelView, Vector3f out) {
        Transform transform = resolveWorldTransform(subsystem, partialTick);
        if (transform == null) return false;
        com.jme3.math.Vector3f origin = transform.getTranslation();
        out.set((float) (origin.x - camera.x), (float) (origin.y - camera.y), (float) (origin.z - camera.z));
        modelView.transformPosition(out);
        return true;
    }
}
