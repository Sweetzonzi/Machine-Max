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
     * <p>条件与体积光渲染器的门禁一致：宿主子零件在当前维度、刚体已入世界、子系统或宿主未摧毁、
     * 宿主零件允许子系统工作，且灯光时间线处于点亮或淡出尾段。周期波形瞬时取零的暗帧仍算可渲染，
     * 具体亮度由 {@link #sampleBrightness} 给出。定位器是否存在由 {@link #resolveWorldTransform}
     * 单独判断。</p>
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
                    && !subsystem.isDestroyed()
                    && !subPart.isDestroyed()
                    && subPart.part.permitsSubsystemWork()
                    && subsystem.hasLightOutput();
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * 采样一盏灯本帧的动画亮度倍率，乘在静态 {@code intensity} 上。
     *
     * <p>淡出尾段即使在同步开关已关闭后也继续返回正值，直到包络归零；摧毁、拆离与宿主失效由
     * {@link #isRenderable} 直接拒绝，不保留尾光。闪烁的暗段与脉动波谷会返回 {@code 0}，调用方据此
     * 跳过本帧提交，但灯本身的开关状态保持不变。</p>
     *
     * @param subsystem   灯光子系统
     * @param level       当前客户端关卡
     * @param partialTick 与渲染同节拍的帧插值系数
     * @return {@code [0, 1]} 内的亮度倍率；不可渲染或本帧为零时返回 {@code 0}
     */
    public static float sampleBrightness(LightingSubsystem subsystem, Level level, float partialTick) {
        if (!isRenderable(subsystem, level)) return 0.0f;
        return subsystem.sampleAnimatedBrightness(level, partialTick);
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
     * {@link SubPart#getAnimatedLocatorWorldTransform} 直接返回绑定姿态，本方法原样采用该结果。</p>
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

    /**
     * 取这一帧灯光在视空间的照射方向，供锥光直接提交。
     *
     * <p>轴线取定位器局部 {@code -Z}，与 {@code LightSourceRenderer} 铺远端圆环用的是同一条轴，
     * 因此屏幕空间的锥面与空气中的光柱逐像素对齐。世界轴线先按位姿的旋转矩阵变换，再乘本帧的纯旋转
     * 视图矩阵；结果归一化后交出——光源表按单位向量校验锥光的方向，偏差超过 1e-3 即按非法提交拒绝。</p>
     *
     * @param subsystem   灯光子系统
     * @param partialTick 与实体绘制相同的插值系数
     * @param modelView   本帧的纯旋转视图矩阵
     * @param out         写入视空间单位方向
     * @return 定位器存在、取到位姿且方向可归一化时返回 true；否则 {@code out} 不被修改
     */
    public static boolean resolveViewAxis(LightingSubsystem subsystem, float partialTick,
                                          Matrix4f modelView, Vector3f out) {
        Transform transform = resolveWorldTransform(subsystem, partialTick);
        if (transform == null) return false;
        com.jme3.math.Vector3f world = transform.getRotation().toRotationMatrix()
                .mult(new com.jme3.math.Vector3f(0f, 0f, -1f), new com.jme3.math.Vector3f())
                .normalize();
        out.set(world.x, world.y, world.z);
        modelView.transformDirection(out);
        if (out.lengthSquared() < 1.0e-6f) return false;
        out.normalize();
        return true;
    }
}
