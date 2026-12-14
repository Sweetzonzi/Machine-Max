package io.github.sweetzonzi.machine_max.client.render.post;

import net.minecraft.resources.ResourceLocation;
import org.joml.Vector3f;

import javax.annotation.Nullable;

/**
 * 一条待提交光源的可变载体：设置与提交分离，提交时立即复制数值，因此同一个载体可以逐盏复用。
 *
 * <p>字段不逐个公开写入：{@link #setPoint} / {@link #setSpot} / {@link #setLine} 一次写齐必填量并把条目置为
 * “已配置”。{@link ScreenSpaceLightBuffer#submit} 在所有返回路径清除该状态，所以忘记设置
 * 就提交会被计为非法条目，而不是把上一盏灯的残值再提交一次——零位置、零容差都是合法值，
 * “提交后全部清零”证明不了完整性。</p>
 *
 * <p>所有形状统一以视空间起点和终点保存几何，单位为米、相机前方为负 Z。点光两端重合，锥光起点为光心、
 * 终点落在轴线上，线光两端是有限线段端点。光源表在提交时将其转换为 GPU 所需的中心与形状向量。
 * 半径是有限影响半径（m），只决定剔除范围与衰减窗，不决定亮度；颜色是 <b>sRGB 编码</b>的
 * {@code [0,1]} 通道，由光源表在写入槽位时一次性转成线性；强度是光源在 1 m 处的辐照度
 * （归一化单位，数值越大只是在同一距离上更亮），全局倍率由光源表统一乘一次，这里放的只是
 * 内容强度与时间包络的乘积。</p>
 *
 * <p><b>强度有两个口径</b>：{@link #intensity()} 是<b>当前</b>强度（已乘时间包络），供表面光照与
 * 光晕亮度的求值；{@link #baseIntensity()} 是内容给出的基础强度，不带包络，用于确定遮挡采样数和光晕的
 * 阈值半径。两者分开是因为光晕尺寸不该随闪烁抖动：枪口焰的 {@code (1-u)²} 包络会让半径每帧缩小，
 * 表现成"光晕在往回缩"。</p>
 *
 * <p>渲染线程独占；来源 ID 与优先级由光源表在提交时盖上，不由调用方填写。</p>
 */
public final class ScreenSpaceLight {

    /**
     * 形状：球光按到光心的距离求辐照度；锥光再乘一个由照射方向与内外半角决定的角度窗。
     *
     * <p>三种形状都以起点和终点保存几何，光源表再编码为 GPU 所需的中心与方向。线光按到有限线段最近点的距离求辐照度；
     * 角窗只乘表面项，光晕与星芒是光源自身的成像与散射，不随照射方向变窄（设计文档 §9.2）。</p>
     */
    public enum Shape {
        POINT,
        SPOT,
        LINE
    }

    /** 遮挡策略：S2 是 {@link #SOURCE_DEPTH}；{@link #SCREEN_RAY} 是逐盏 S3 的预留模式（提交处返回 UNSUPPORTED） */
    public enum OcclusionMode {
        /** 不做遮挡判定 */
        NONE,
        /**
         * S2：在光心的屏幕投影位置采一次深度，显著更近即判定光源自身不可见，跳过它的镜头拉丝。
         *
         * <p>表面项由 S3 的逐像素屏幕空间步进决定，不读本模式；空气散射光晕不走这条判定：
         * 它有逐像素的深度截断，比这一次采样精确，套上本判定会把"光源被挡住、光晕球露出一半"的情形整片抹掉。</p>
         */
        SOURCE_DEPTH,
        /**
         * 逐盏 S3 的预留模式：对受光表面点到光源的线段做屏幕空间遮挡检测。
         *
         * <p>当前表面项在着色器里统一执行 S3，不读取本模式；本枚举值保留给后续需要逐盏关闭
         * 或调整 S3 的来源，提交到光源表时返回 {@code UNSUPPORTED}。</p>
         */
        SCREEN_RAY
    }

    /**
     * 近场半径的缺省值（m）：光源自身的球半径，{@code 1/d²} 在它以内按平台取平。
     *
     * <p>0.5 m 适合“光心会贴到表面上”的来源：枪口焰就在炮口、曳光沿弹道掠过车体与地面，
     * 距离小到几十厘米是常态。爆炸火光的光心通常离表面更远、且没有强方向性，取更大的值
     * （见 {@code ExplosionLightSource}）可以让爆心的过曝范围不至于太小。</p>
     */
    public static final float DEFAULT_NEAR_RADIUS_M = 0.5f;

    /**
     * 光晕阈值半径的标定系数（m）：{@code Rg = GLOW_SCALE_M · sqrt(I_base) · k}（设计文档 §3.6）。
     *
     * <p>理想模型里散射光晕的阈值半径正比于光源强度；这条链的帧已经过色调映射，用 {@code sqrt}
     * 压缩后更接近观感。当前标定下 {@code I ∝ R²}，于是 {@code sqrt(I) ∝ R}：同一组锚点与光色下
     * {@code Rg/R} 恒定（枪口 0.32、爆炸 0.52、曳光 0.18–0.26），换锚点或光色则整体平移。
     * 这是标定的副作用，不是"光晕半径由照明半径决定"。</p>
     */
    public static final float GLOW_SCALE_M = 0.32f;

    /**
     * 光晕阈值半径的上限（m）：兜异常内容与贴脸光源。
     *
     * <p>它只封顶、不参与派生，缺省内容碰不到它（枪口 1.0–3.0 m、曳光 0.5–1.3 m、爆炸 4.1 m、
     * 信号弹 12.5 m，均按 {@code k = 1} 计）。上限真正决定的是<b>单盏灯的剔除球最大能到多大</b>，
     * 也就是光晕最多占多少屏幕：32 m 在 70° FOV、距离 100 m 处覆盖约 18° 的半角，足够让一个
     * 远处的亮光源保住一圈仍然可见的晕；再往上只是让更多像素跑同一段解析积分。</p>
     */
    public static final float MAX_GLOW_RADIUS_M = 32f;

    /** 提交时由光源表盖上的来源身份，用于逐来源诊断 */
    @Nullable
    private ResourceLocation sourceId;
    /** 提交时由光源表盖上的来源优先级 */
    private int priority;

    private boolean configured;

    /** 各形状统一保存视空间起点和终点；点光两端重合。 */
    private final Vector3f startView = new Vector3f();
    private final Vector3f endView = new Vector3f();
    private float radius;
    private final Vector3f color = new Vector3f();
    private float intensity;
    private float nearRadius = DEFAULT_NEAR_RADIUS_M;
    private float baseIntensity;
    private float glowMultiplier = 1f;
    private float glareMultiplier = 1f;

    private Shape shape = Shape.POINT;
    private float cosInner = 1f;
    private float cosOuter = -1f;

    private OcclusionMode occlusionMode = OcclusionMode.NONE;
    private float sourceDepthTolerance;

    /**
     * 一次写齐一条球光，并将同一位置保存为起点和终点。
     *
     * @param positionView          视空间光心（米，前方为负 Z）， setter 将其复制到两个几何端点
     * @param radius                有限影响半径（m），须大于 0；只决定剔除与窗宽
     * @param color                 非负 RGB，sRGB 编码、通道归一化到 {@code [0,1]}
     * @param intensity             非负辐照度（1 m 处），不含全局倍率
     * @param occlusionMode         遮挡策略；当前阶段支持 {@code NONE} 与 {@code SOURCE_DEPTH}
     * @param sourceDepthTolerance  S2 的绝对容差（m），允许 0
     */
    public void setPoint(Vector3f positionView, float radius, Vector3f color, float intensity,
                         OcclusionMode occlusionMode, float sourceDepthTolerance) {
        this.startView.set(positionView);
        this.endView.set(positionView);
        this.radius = radius;
        this.color.set(color);
        this.intensity = intensity;
        this.nearRadius = DEFAULT_NEAR_RADIUS_M;
        this.baseIntensity = 0f;                    // 缺省不发散空气散射：来源要显式 setGlow
        this.glowMultiplier = 1f;
        this.glareMultiplier = 1f;                  // 载体复位值：来源不调 setGlare 时按 1 画
        this.shape = Shape.POINT;
        this.cosInner = 1f;
        this.cosOuter = -1f;
        this.occlusionMode = occlusionMode;
        this.sourceDepthTolerance = sourceDepthTolerance;
        this.configured = true;
    }

    /**
     * 一次写齐一条锥光，并以起点与终点表达轴线。
     *
     * <p>几何端点只定义锥轴，不参与衰减范围。影响半径独立控制球形截断，允许轴长与照明范围不同。</p>
     *
     * @param startView             视空间光心（米，前方为负 Z）
     * @param endView               视空间轴线终点，须与起点不同；差值定义锥光方向，不定义影响半径
     * @param radius                有限影响半径（米），锥光被以起点为球心的球截断
     * @param color                 sRGB 颜色，通道归一化到 {@code [0,1]}
     * @param intensity             非负辐照度（1 米处），不含全局倍率
     * @param cosInner              内半角余弦，须满足 {@code cosInner >= cosOuter}
     * @param cosOuter              外半角余弦
     * @param occlusionMode         遮挡策略
     * @param sourceDepthTolerance  S2 绝对容差（米），允许 0
     */
    public void setSpot(Vector3f startView, Vector3f endView, float radius, Vector3f color, float intensity,
                        float cosInner, float cosOuter, OcclusionMode occlusionMode,
                        float sourceDepthTolerance) {
        this.startView.set(startView);
        this.endView.set(endView);
        this.radius = radius;
        this.color.set(color);
        this.intensity = intensity;
        this.nearRadius = DEFAULT_NEAR_RADIUS_M;
        this.baseIntensity = 0f;
        this.glowMultiplier = 1f;
        this.glareMultiplier = 1f;
        this.shape = Shape.SPOT;
        this.cosInner = cosInner;
        this.cosOuter = cosOuter;
        this.occlusionMode = occlusionMode;
        this.sourceDepthTolerance = sourceDepthTolerance;
        this.configured = true;
    }

    /**
     * 渲染线程写入本帧的有限线光。来源按 {@link LightFrameContext#partialTick()} 分别插值两个世界端点，
     * 减去本帧相机位置并转到视空间后调用。这里只复制当前帧的值，不保留端点历史。
     *
     * <p>两端重合时按中点求表面照明。线光没有点状光晕或星芒，额外设置非零值会被光源表拒绝。</p>
     *
     * @param startView            视空间起点（米，前方为负 Z）
     * @param endView              视空间终点（米），可独立于起点更新
     * @param radius               从线段向外量取的影响半径（米），零半径不占槽
     * @param color                sRGB 颜色，通道归一化到 {@code [0,1]}
     * @param intensity            距离线段 1 米处的非负辐照度，不含全局倍率
     * @param occlusionMode        遮挡策略，表面项的 S3 以最近点为光源端
     * @param sourceDepthTolerance S2 绝对容差（米），无星芒时可填零
     */
    public void setLine(Vector3f startView, Vector3f endView, float radius, Vector3f color, float intensity,
                        OcclusionMode occlusionMode, float sourceDepthTolerance) {
        this.startView.set(startView);
        this.endView.set(endView);
        this.radius = radius;
        this.color.set(color);
        this.intensity = intensity;
        this.nearRadius = DEFAULT_NEAR_RADIUS_M;
        this.baseIntensity = 0f;
        this.glowMultiplier = 0f;
        this.glareMultiplier = 0f;
        this.shape = Shape.LINE;
        this.cosInner = 1f;
        this.cosOuter = -1f;
        this.occlusionMode = occlusionMode;
        this.sourceDepthTolerance = sourceDepthTolerance;
        this.configured = true;
    }

    /** 清除“已配置”标记；由光源表在提交的所有返回路径上调用。 */
    void clear() {
        this.configured = false;
    }

    /** 盖上来源身份与优先级；由光源表在 {@code beginSource} 之后、提交时调用。 */
    void stamp(ResourceLocation sourceId, int priority) {
        this.sourceId = sourceId;
        this.priority = priority;
    }

    /** @return 本载体是否已由 {@code setPoint}/{@code setSpot}/{@code setLine} 写齐 */
    public boolean isConfigured() {
        return configured;
    }

    /** @return 来源身份；提交之前为 null */
    @Nullable
    public ResourceLocation sourceId() {
        return sourceId;
    }

    /** @return 来源优先级；提交之前为 0 */
    public int priority() {
        return priority;
    }

    /**
     * 获取几何起点。点光与锥光的起点是光心，线光的起点是线段端点。
     *
     * @return 视空间米制起点，自有可变实例，只读借用；提交会立即复制其值
     */
    public Vector3f startView() {
        return startView;
    }

    /**
     * 获取几何终点。点光的终点与起点重合，锥光终点位于照射轴上，线光终点是线段另一端。
     *
     * @return 视空间米制终点，自有可变实例，只读借用；提交会立即复制其值
     */
    public Vector3f endView() {
        return endView;
    }

    /** @return 有限影响半径（m） */
    public float radius() {
        return radius;
    }

    /** @return 颜色（自有实例，只读借用） */
    public Vector3f color() {
        return color;
    }

    /** @return 强度（1 m 处辐照度），不含全局倍率 */
    public float intensity() {
        return intensity;
    }

    /**
     * 设置近场半径（m）：光源自身的球半径。
     *
     * <p>球内按平台值取光——距离小于它的像素拿到的是 {@code I / r²}，而不是随距离继续升高的
     * {@code I / d²}。可选：由 {@link #setPoint}/{@link #setSpot}/{@link #setLine} 复位为
     * {@link #DEFAULT_NEAR_RADIUS_M}，来源需要别的值时才在写齐之后再调一次。允许 0
     * （退化为无平台的 {@code 1/d²}），非有限值或负值会被光源表按非法提交拒绝。</p>
     *
     * @param nearRadius 光源自身的半径（m），{@code >= 0}
     */
    public void setNearRadius(float nearRadius) {
        this.nearRadius = nearRadius;
    }

    /** @return 近场半径（m）：光源自身的球半径，{@code 1/d²} 在它以内按平台取平 */
    public float nearRadius() {
        return nearRadius;
    }

    /**
     * 写光晕参数：基础强度与逐来源倍率（设计文档 §3.6）。
     *
     * <p>仅点光和锥光可用，线光不允许非零值。在 {@link #setPoint}/{@link #setSpot} 之后调用，二者会把光晕复位成"不发光晕"，
     * 载体逐盏复用，不复位就会把上一盏灯的倍率带过来。不调用即该光源没有光晕。</p>
     *
     * <p>基础强度取<b>内容强度</b>，不含时间包络、不含类别倍率与全局倍率：包络会让半径随闪烁抖动，
     * 而倍率是观感旋钮——调亮度不该顺带改变光晕的张角。倍率 {@code k} 同时缩放阈值半径与亮度，
     * {@code 0} 关闭该光源的光晕。{@code k} 没有内容侧的固定上界：超过
     * {@code 32 m / (GLOW_SCALE_M·sqrt(baseIntensity))} 后阈值半径被 {@link #MAX_GLOW_RADIUS_M}
     * 截断、只剩亮度继续增长，而亮度由着色器的 {@code GLOW_MAX} 兜住。</p>
     *
     * @param baseIntensity  内容给出的强度（1 m 处辐照度，不含包络），{@code >= 0}
     * @param glowMultiplier 逐来源倍率 {@code k}，{@code >= 0}；{@code 1} 为标定值
     */
    public void setGlow(float baseIntensity, float glowMultiplier) {
        this.baseIntensity = baseIntensity;
        this.glowMultiplier = glowMultiplier;
    }

    /** @return 内容给出的基础强度（不含时间包络）；用于确定遮挡采样数和光晕阈值半径 */
    public float baseIntensity() {
        return baseIntensity;
    }

    /** @return 逐来源光晕倍率 {@code k}；同时缩放阈值半径与亮度，{@code 0} 表示该光源没有光晕 */
    public float glowMultiplier() {
        return glowMultiplier;
    }

    /**
     * 写星芒（单轴镜头拉丝）的逐来源倍率（设计文档 §3.7）。
     *
     * <p>仅点光和锥光可用，线光不允许非零值。在 {@link #setPoint}/{@link #setSpot} 之后调用，二者会把倍率复位成 1，
     * 载体逐盏复用，不复位就会把上一盏灯的倍率带过来。不调用即按 1 处理；三个内置来源都在提交前
     * 显式写这个值，所以实际生效的是各来源的字段（枪口火光缺省 0，曳光与爆炸火光缺省 1）。</p>
     *
     * <p>星芒与空气散射光晕是两项独立的加法：本倍率同时缩放臂根亮度（线性）与臂长（开方），
     * {@code 0} 关闭该光源的星芒，不影响它的表面光照与光晕。它不参与阈值半径。
     * 没有内容侧的固定上界：臂长超过屏高的一个固定比例后按像素封顶，亮度由着色器的
     * {@code GLOW_MAX} 兜住。</p>
     *
     * @param glareMultiplier 逐来源倍率 {@code g}，{@code >= 0}；{@code 1} 为标定值
     */
    public void setGlare(float glareMultiplier) {
        this.glareMultiplier = glareMultiplier;
    }

    /** @return 逐来源星芒倍率 {@code g}；{@code 0} 表示该光源没有镜头拉丝 */
    public float glareMultiplier() {
        return glareMultiplier;
    }

    /** @return 形状 */
    public Shape shape() {
        return shape;
    }

    /** @return 内半角余弦 */
    public float cosInner() {
        return cosInner;
    }

    /** @return 外半角余弦 */
    public float cosOuter() {
        return cosOuter;
    }

    /** @return 遮挡策略 */
    public OcclusionMode occlusionMode() {
        return occlusionMode;
    }

    /** @return S2 的绝对容差（m） */
    public float sourceDepthTolerance() {
        return sourceDepthTolerance;
    }
}
