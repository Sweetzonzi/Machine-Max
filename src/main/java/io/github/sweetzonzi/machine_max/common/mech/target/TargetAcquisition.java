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
 * <p>参考面积是观察者配置，目标只交出实际投影特征尺寸；没有有效几何时尺寸为 {@code 0}，
 * 视觉系数取中性 {@code 1}。照明、倍率与尺寸因子只收缩或按界放大获取距离，不参与保持。</p>
 */
public final class TargetAcquisition {

    /** 观察者未显式配置参考投影面积时使用的典型目标侧影面积，单位为格²。 */
    public static final double DEFAULT_REFERENCE_SILHOUETTE_AREA = 2.0;
    /** 目标视觉系数下限，防止极小目标把获取距离压到不可用。 */
    public static final double SIGMA_MIN = 0.1;
    /** 目标视觉系数上限，防止异常包围盒把获取距离拉到失控。 */
    public static final double SIGMA_MAX = 6.0;
    /** 投影面积到目标视觉系数的幂次；{@code 0.5} 等价于线性尺寸比。 */
    public static final double SIZE_EXPONENT = 0.5;

    /** 光照采样探针半径相对目标特征尺寸的系数。 */
    public static final double PROBE_RADIUS_FACTOR = 0.35;
    /** 光照采样探针半径下限，单位为格。 */
    public static final double PROBE_RADIUS_MIN = 0.25;
    /** 光照采样探针半径上限，单位为格。 */
    public static final double PROBE_RADIUS_MAX = 2.5;
    /** 车灯辐照度总和压成 {@code [0, 1]} 灯贡献的整定基准。 */
    public static final double LAMP_IRRADIANCE_REF = 1.0;
    /** 目标自身发光强度压成 {@code [0, 1]} 自发光贡献的整定基准。 */
    public static final double SELF_EMITTER_REF = 60.0;
    /** 燃烧实体额外贡献的自发光强度。 */
    public static final double BURN_SELF_STRENGTH = 30.0;
    /** 完全无光且无夜视时相对白天的获取距离下限比例。 */
    public static final double DARK_FLOOR = 0.25;

    private TargetAcquisition() {
    }

    /**
     * 计算光照采样探针半径。
     *
     * @param visualExtent 目标特征线性尺寸，单位为格；无效或非正时按有效尺寸为零处理
     * @return 位于 {@code [PROBE_RADIUS_MIN, PROBE_RADIUS_MAX]} 内的半径，单位为格
     */
    public static double probeRadius(double visualExtent) {
        double extent = positiveFinite(visualExtent) ? visualExtent : 0.0;
        double scaled = PROBE_RADIUS_FACTOR * extent;
        if (!Double.isFinite(scaled)) return PROBE_RADIUS_MAX;
        return Math.clamp(scaled, PROBE_RADIUS_MIN, PROBE_RADIUS_MAX);
    }

    /**
     * 按有向盒的局部边长与观察方向计算侧影面积的特征线性尺寸。
     *
     * <p>方向分量由调用方放在盒的局部轴上；本方法自行归一化。任一边长非有限或不大于
     * {@code 0}、方向非有限或为零、投影面积非有限或为零时返回 {@code 0}。</p>
     *
     * @param lengthX 盒沿局部 X 轴的全长，单位为格，必须有限且大于 {@code 0}
     * @param lengthY 盒沿局部 Y 轴的全长，单位为格，必须有限且大于 {@code 0}
     * @param lengthZ 盒沿局部 Z 轴的全长，单位为格，必须有限且大于 {@code 0}
     * @param dirX    目标指向观察者的方向在局部 X 轴上的分量，可与其它分量不成比例
     * @param dirY    目标指向观察者的方向在局部 Y 轴上的分量
     * @param dirZ    目标指向观察者的方向在局部 Z 轴上的分量
     * @return {@code sqrt(A_proj)}，单位为格；无有效几何或方向时为 {@code 0}
     */
    public static double boxVisualExtent(double lengthX, double lengthY, double lengthZ,
                                         double dirX, double dirY, double dirZ) {
        if (!positiveFinite(lengthX) || !positiveFinite(lengthY) || !positiveFinite(lengthZ)) {
            return 0.0;
        }
        if (!finite(dirX) || !finite(dirY) || !finite(dirZ)) return 0.0;
        // 先按最大分量缩放，极大或极小的非零向量也能稳定归一化。
        double scale = Math.max(Math.abs(dirX), Math.max(Math.abs(dirY), Math.abs(dirZ)));
        if (!(scale > 0.0) || !Double.isFinite(scale)) return 0.0;
        double x = dirX / scale;
        double y = dirY / scale;
        double z = dirZ / scale;
        double norm = Math.sqrt(x * x + y * y + z * z);
        if (!(norm > 0.0) || !Double.isFinite(norm)) return 0.0;
        x /= norm;
        y /= norm;
        z /= norm;
        double area = Math.abs(x) * lengthY * lengthZ
                + Math.abs(y) * lengthX * lengthZ
                + Math.abs(z) * lengthX * lengthY;
        if (!(area > 0.0) || !Double.isFinite(area)) return 0.0;
        double extent = Math.sqrt(area);
        return positiveFinite(extent) ? extent : 0.0;
    }

    /**
     * 按世界轴对齐盒的边长与观察方向计算特征线性尺寸。
     *
     * @param lengthX 世界 X 轴方向的全长，单位为格
     * @param lengthY 世界 Y 轴方向的全长，单位为格
     * @param lengthZ 世界 Z 轴方向的全长，单位为格
     * @param toViewer 目标指向观察者的世界方向，允许未归一化
     * @return {@code sqrt(A_proj)}，单位为格；无有效几何或方向时为 {@code 0}
     */
    public static double axisAlignedBoxExtent(double lengthX, double lengthY, double lengthZ, Vec3 toViewer) {
        if (toViewer == null) return 0.0;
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
     * @param targetRotation 目标局部轴到世界轴的朝向，须为有效四元数；为 {@code null} 或无效时返回 {@code 0}
     * @return {@code sqrt(A_proj)}，单位为格；无有效几何、方向或朝向时为 {@code 0}
     */
    public static double orientedBoxExtent(double lengthX, double lengthY, double lengthZ,
                                           Vec3 toViewer, @Nullable Quaternionf targetRotation) {
        if (toViewer == null || targetRotation == null) return 0.0;
        if (!finite(targetRotation.x) || !finite(targetRotation.y)
                || !finite(targetRotation.z) || !finite(targetRotation.w)) {
            return 0.0;
        }
        Quaternionf normalized = new Quaternionf(targetRotation).normalize();
        Vector3f local = normalized.transformInverse(
                new Vector3f((float) toViewer.x, (float) toViewer.y, (float) toViewer.z),
                new Vector3f()
        );
        return boxVisualExtent(lengthX, lengthY, lengthZ, local.x, local.y, local.z);
    }

    /**
     * 按缺省参考投影面积把目标特征线性尺寸换算成距离系数。
     *
     * @param visualExtent 目标特征线性尺寸，单位为格；无效或非正时按中性处理
     * @return 位于 {@code [SIGMA_MIN, SIGMA_MAX]} 的视觉系数；缺省参考面积下基准目标恰为 {@code 1}
     */
    public static double visualSigma(double visualExtent) {
        return visualSigma(visualExtent, DEFAULT_REFERENCE_SILHOUETTE_AREA);
    }

    /**
     * 按指定观察者的参考投影面积把目标特征线性尺寸换算成距离系数。
     *
     * <p>目标缺少有效几何（{@code visualExtent} 非有限或不大于 0）时恒为中性 {@code 1}，
     * 不随参考面积变化。有效面积比值溢出时取 {@link #SIGMA_MAX}，只有指数结果出现 NaN 才退回 {@code 1}。</p>
     *
     * @param visualExtent          目标实际投影特征线性尺寸，单位为格
     * @param referenceSilhouetteArea 本观察者的参考投影面积，单位为格²；必须有限且大于 0
     * @return 位于 {@code [SIGMA_MIN, SIGMA_MAX]} 的目标视觉系数
     */
    public static double visualSigma(double visualExtent, double referenceSilhouetteArea) {
        if (!positiveFinite(visualExtent) || !positiveFinite(referenceSilhouetteArea)) return 1.0;
        double area = visualExtent * visualExtent;
        if (Double.isInfinite(area)) return SIGMA_MAX;
        if (!positiveFinite(area)) return SIGMA_MIN;
        double ratio = area / referenceSilhouetteArea;
        if (Double.isNaN(ratio)) return 1.0;
        double sigma = Math.pow(ratio, SIZE_EXPONENT);
        if (Double.isNaN(sigma)) return 1.0;
        if (sigma <= SIGMA_MIN) return SIGMA_MIN;
        if (sigma >= SIGMA_MAX) return SIGMA_MAX;
        return sigma;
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
     * 按观察者配置与实际投影只求尺寸系数并返回三项有效获取距离。
     *
     * @param targeting    视点获取配置；{@code null} 表示纯观察设备
     * @param visualExtent 目标实际投影特征线性尺寸，单位为格；无效时取中性系数
     * @param currentZoom  当前倍率，须有限且为正
     * @param maxZoom      该视点允许的最大倍率，须有限且为正
     * @param lightFactor  照明合成因子，位于 {@code [0, 1]}；越界按端点钳制
     * @return 有效距离快照；缺省能力对应的距离为 {@code null}
     */
    public static AcquisitionRanges rangesForExtent(@Nullable ViewpointTargeting targeting,
                                                    double visualExtent,
                                                    float currentZoom,
                                                    float maxZoom,
                                                    double lightFactor) {
        if (targeting == null) return AcquisitionRanges.NONE;
        return ranges(targeting, visualSigma(visualExtent, targeting.referenceSilhouetteArea()),
                currentZoom, maxZoom, lightFactor);
    }

    /**
     * 计算某视点型号对给定目标状态的三项有效获取距离。
     *
     * <p>发现距离不随倍率变化；识别与锁定距离按 {@link #zoomFactor(float, float)} 收缩。
     * 照明因子只向下收缩，{@code 1} 为白天或无亮度惩罚，{@code 0} 为完全不可见。
     * 没有配置目标获取能力时三项均为 {@link AcquisitionRanges#NONE}。</p>
     *
     * @param targeting    视点型号的目标获取配置；{@code null} 表示纯观察设备
     * @param sigmaVisual  已按该观察者参考面积求得的目标视觉系数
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
