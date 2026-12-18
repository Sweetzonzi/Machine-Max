package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import net.minecraft.world.phys.Vec3;

/**
 * 视点目标获取的公共纯函数：目标视觉系数、盒投影与有效距离。
 *
 * <p>本类不读取世界、客户端相机或渲染状态，供 HUD、座位与服务端复核共用同一组公式。
 * 首版标定常量集中在这里，它们不是内容包字段；数值是可试玩调整的起点，不是内容契约。</p>
 *
 * <p>目标尺寸只影响尚未完成的获取门；照明因子由调用方按同一时刻的目标状态求得并传入，
 * 本阶段只定义并消费 {@code [0, 1]} 的最终系数，不在此处采样世界光或车灯。</p>
 */
public final class TargetAcquisition {

    /** 基准目标的典型侧影面积，单位为格²，约等于 6 × 3 格的侧面。 */
    public static final double REFERENCE_SILHOUETTE_AREA = 18.0;
    /** 目标视觉系数下限，防止极小目标把获取距离压到不可用。 */
    public static final double SIGMA_MIN = 0.1;
    /** 目标视觉系数上限，防止异常包围盒把获取距离拉到失控。 */
    public static final double SIGMA_MAX = 6.0;
    /** 投影面积到目标视觉系数的幂次；{@code 0.5} 等价于线性尺寸比。 */
    public static final double SIZE_EXPONENT = 0.5;

    /** 无有效几何时退回的基准特征线性尺寸，单位为格，等于基准侧影面积的平方根。 */
    public static final double REFERENCE_VISUAL_EXTENT = Math.sqrt(REFERENCE_SILHOUETTE_AREA);

    private TargetAcquisition() {
    }

    /**
     * 计算无有效方向或无有效几何时的基准特征线性尺寸。
     *
     * @return 基准特征线性尺寸，单位为格，有限且大于 {@code 0}
     */
    public static double baselineVisualExtent() {
        return REFERENCE_VISUAL_EXTENT;
    }

    /**
     * 按有向盒的局部边长与观察方向计算侧影面积的特征线性尺寸。
     *
     * <p>方向分量由调用方放在盒的局部轴上；本方法自行归一化。任一边长非有限或不大于
     * {@code 0}、方向非有限或为零、投影面积非有限或为零时，返回基准线性尺寸。</p>
     *
     * @param lengthX 盒沿局部 X 轴的全长，单位为格，必须有限且大于 {@code 0}
     * @param lengthY 盒沿局部 Y 轴的全长，单位为格，必须有限且大于 {@code 0}
     * @param lengthZ 盒沿局部 Z 轴的全长，单位为格，必须有限且大于 {@code 0}
     * @param dirX    目标指向观察者的方向在局部 X 轴上的分量，可与其它分量不成比例
     * @param dirY    目标指向观察者的方向在局部 Y 轴上的分量
     * @param dirZ    目标指向观察者的方向在局部 Z 轴上的分量
     * @return {@code sqrt(A_proj)}，单位为格；无有效几何或方向时为 {@link #baselineVisualExtent()}
     */
    public static double boxVisualExtent(double lengthX, double lengthY, double lengthZ,
                                         double dirX, double dirY, double dirZ) {
        if (!positiveFinite(lengthX) || !positiveFinite(lengthY) || !positiveFinite(lengthZ)) {
            return baselineVisualExtent();
        }
        if (!finite(dirX) || !finite(dirY) || !finite(dirZ)) return baselineVisualExtent();
        // 先按最大分量缩放，极大或极小的非零向量也能稳定归一化。
        double scale = Math.max(Math.abs(dirX), Math.max(Math.abs(dirY), Math.abs(dirZ)));
        if (!(scale > 0.0) || !Double.isFinite(scale)) return baselineVisualExtent();
        double x = dirX / scale;
        double y = dirY / scale;
        double z = dirZ / scale;
        double norm = Math.sqrt(x * x + y * y + z * z);
        if (!(norm > 0.0) || !Double.isFinite(norm)) return baselineVisualExtent();
        x /= norm;
        y /= norm;
        z /= norm;
        double area = Math.abs(x) * lengthY * lengthZ
                + Math.abs(y) * lengthX * lengthZ
                + Math.abs(z) * lengthX * lengthY;
        if (!(area > 0.0) || !Double.isFinite(area)) return baselineVisualExtent();
        double extent = Math.sqrt(area);
        return positiveFinite(extent) ? extent : baselineVisualExtent();
    }

    /**
     * 按世界轴对齐盒的边长与观察方向计算特征线性尺寸。
     *
     * @param lengthX 世界 X 轴方向的全长，单位为格
     * @param lengthY 世界 Y 轴方向的全长，单位为格
     * @param lengthZ 世界 Z 轴方向的全长，单位为格
     * @param toViewer 目标指向观察者的世界方向，允许未归一化
     * @return {@code sqrt(A_proj)}，单位为格；无有效几何或方向时为基准长度
     */
    public static double axisAlignedBoxExtent(double lengthX, double lengthY, double lengthZ, Vec3 toViewer) {
        if (toViewer == null) return baselineVisualExtent();
        return boxVisualExtent(lengthX, lengthY, lengthZ, toViewer.x, toViewer.y, toViewer.z);
    }

    /**
     * 按目标的世界朝向，把有向盒的局部边长与观察方向换算为特征线性尺寸。
     *
     * <p>盒的局部轴由 {@code targetRotation} 从局部空间旋到世界空间；观察方向先逆旋转到
     * 目标局部轴，再套用同一投影公式，因此目标整体旋转而相对观察方向不变时结果不变。</p>
     *
     * @param lengthX        盒沿局部 X 轴的全长，单位为格
     * @param lengthY        盒沿局部 Y 轴的全长，单位为格
     * @param lengthZ        盒沿局部 Z 轴的全长，单位为格
     * @param toViewer       目标指向观察者的世界方向，允许未归一化
     * @param targetRotation 目标局部轴到世界轴的朝向，须为有效四元数；为 {@code null} 或无效时退回基准
     * @return {@code sqrt(A_proj)}，单位为格；无有效几何、方向或朝向时为基准长度
     */
    public static double orientedBoxExtent(double lengthX, double lengthY, double lengthZ,
                                           Vec3 toViewer, @Nullable Quaternionf targetRotation) {
        if (toViewer == null || targetRotation == null) return baselineVisualExtent();
        if (!finite(targetRotation.x) || !finite(targetRotation.y)
                || !finite(targetRotation.z) || !finite(targetRotation.w)) {
            return baselineVisualExtent();
        }
        Quaternionf normalized = new Quaternionf(targetRotation).normalize();
        Vector3f local = normalized.transformInverse(
                new Vector3f((float) toViewer.x, (float) toViewer.y, (float) toViewer.z),
                new Vector3f()
        );
        return boxVisualExtent(lengthX, lengthY, lengthZ, local.x, local.y, local.z);
    }

    /**
     * 把目标特征线性尺寸换算成距离系数。
     *
     * @param visualExtent 目标特征线性尺寸，单位为格；无效或非正时按基准目标处理
     * @return 位于 {@code [SIGMA_MIN, SIGMA_MAX]} 的视觉系数，基准目标恰为 {@code 1}
     */
    public static double visualSigma(double visualExtent) {
        if (!positiveFinite(visualExtent)) return 1.0;
        double area = visualExtent * visualExtent;
        if (!Double.isFinite(area)) return SIGMA_MAX;
        double ratio = area / REFERENCE_SILHOUETTE_AREA;
        double sigma = Math.pow(ratio, SIZE_EXPONENT);
        if (Double.isNaN(sigma)) return 1.0;
        return Math.clamp(sigma, SIGMA_MIN, SIGMA_MAX);
    }

    /**
     * 计算当前倍率相对最大倍率的有效因子。
     *
     * @param currentZoom 当前倍率；非有限或非正时按 {@code 0} 处理
     * @param maxZoom     该视点允许的最大倍率；非有限或非正时按 {@code 0} 处理
     * @return 位于 {@code [0, 1]} 的倍率因子
     */
    public static double zoomFactor(float currentZoom, float maxZoom) {
        if (!Float.isFinite(currentZoom) || currentZoom <= 0.0f
                || !Float.isFinite(maxZoom) || maxZoom <= 0.0f) {
            return 0.0;
        }
        return Math.clamp((double) currentZoom / (double) maxZoom, 0.0, 1.0);
    }

    /**
     * 计算某视点型号对给定目标状态的三项有效获取距离。
     *
     * <p>发现距离不随倍率变化；识别与锁定距离按 {@link #zoomFactor(float, float)} 收缩。
     * 照明因子只向下收缩，{@code 1} 为白天或无亮度惩罚，{@code 0} 为完全不可见。
     * 没有配置目标获取能力时三项均为 {@link AcquisitionRanges#NONE}。</p>
     *
     * @param targeting    视点型号的目标获取配置；{@code null} 表示纯观察设备
     * @param sigmaVisual  目标视觉系数，来自 {@link #visualSigma(double)}
     * @param currentZoom  当前倍率；须有限且为正，越界倍率在范围外视为最小倍率
     * @param maxZoom      视点允许的最大倍率；须有限且为正
     * @param lightFactor  照明合成因子，位于 {@code [0, 1]}；越界按端点钳制
     * @return 有效距离快照；缺省能力对应的距离为 {@code null}
     */
    public static AcquisitionRanges ranges(@Nullable ViewpointTargeting targeting,
                                           double sigmaVisual,
                                           float currentZoom,
                                           float maxZoom,
                                           double lightFactor) {
        if (targeting == null) return AcquisitionRanges.NONE;
        double sigma = Double.isFinite(sigmaVisual) ? Math.clamp(sigmaVisual, SIGMA_MIN, SIGMA_MAX) : 1.0;
        double brightness = Double.isNaN(lightFactor) ? 0.0 : Math.clamp(lightFactor, 0.0, 1.0);
        double zoom = zoomFactor(currentZoom, maxZoom);
        double search = targeting.searchRange() * sigma * brightness;
        Double identify = targeting.identifyRange() == null ? null
                : targeting.identifyRange() * sigma * zoom * brightness;
        Double lock = targeting.lockRange() == null ? null
                : targeting.lockRange() * sigma * zoom * brightness;
        return new AcquisitionRanges(search, identify, lock);
    }

    private static boolean positiveFinite(double value) {
        return Double.isFinite(value) && value > 0.0;
    }

    private static boolean finite(float value) {
        return Float.isFinite(value);
    }

    private static boolean finite(double value) {
        return Double.isFinite(value);
    }

    /**
     * 一次求值得到的发现、识别与锁定有效距离，单位为格。
     *
     * <p>字段为 {@code null} 表示该视点型号缺省对应能力；数值字段有限、非负，且是已经乘入
     * 目标尺寸、倍率与照明因子的最终距离上限，不是型号配置的基准值。</p>
     *
     * @param search   发现距离上限；纯观察设备为 {@code null}
     * @param identify 识别距离上限；没有识别能力时为 {@code null}
     * @param lock     锁定获取距离上限；没有锁定能力时为 {@code null}
     */
    public record AcquisitionRanges(@Nullable Double search, @Nullable Double identify, @Nullable Double lock) {
        /** 没有任何目标获取能力的纯观察视点。 */
        public static final AcquisitionRanges NONE = new AcquisitionRanges(null, null, null);

        /**
         * @return 是否具备发现能力
         */
        public boolean canSearch() {
            return search != null;
        }

        /**
         * @return 是否具备识别能力
         */
        public boolean canIdentify() {
            return identify != null;
        }

        /**
         * @return 是否具备锁定能力
         */
        public boolean canLock() {
            return lock != null;
        }
    }
}
