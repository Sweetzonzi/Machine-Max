package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.resources.ResourceLocation;
import org.joml.Vector3f;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

/**
 * 通用屏幕空间光照的光源表：数值校验、容量选择、扁平数组与逐来源诊断计数，不含任何 GL 调用。
 *
 * <p>每帧的生命周期固定为 {@link #beginFrame} → 每个来源一组 {@link #beginSource} + {@link #submit}
 * → {@link #endFrame}。槽位选择规则是 {@code (来源优先级升序, 投影半径降序)}，同键先到先留；
 * 优先级不是保留名额，高优先级来源占满容量时低优先级来源会被全部排除（设计文档 §5.2）。</p>
 *
 * <p><b>公共剔除做数值校验与影响体剔除。</b>数值侧是有限性、非负、零半径/零强度；几何侧按光源的
 * <b>影响球</b>判定——几何中心距离超过渲染距离加包围半径、整个球位于近裁面之后、球与视锥不相交，三条之一
 * 成立才剔除。光心在相机背后或光心投影离屏本身都不构成剔除理由：球的一部分仍可能落在可见表面上，
 * 而这类光源（爆炸火光）正是曳光不需要处理的形态。据此本类不采用“背后光心即丢弃”这条不区分
 * 来源的规则（设计文档 §4.3）。</p>
 *
 * <p>来源特有的剔除留在来源里：{@link ProjectileTracerLightSource} 在光心位于相机背后、
 * 光心超出渲染距离或屏幕投影小于下限时排除曳光候选（设计文档 §4.3、§7）。</p>
 *
 * <p>{@link ScreenSpaceLight} 对所有形状统一保存视空间起点与终点。提交时本类将点光编码为重合端点、
 * 锥光编码为轴向单位向量、线光编码为中点与半段向量，保持 GPU 槽位紧凑且避免来源理解打包约定。</p>
 *
 * <p><b>阶段能力在提交处显式报告</b>：着色器按形状位选择点光、锥光角窗或线段最近点；逐盏 S3 模式（{@link ScreenSpaceLight.OcclusionMode#SCREEN_RAY}）返回
 * {@link SubmitResult#UNSUPPORTED}，不会按 S2 悄悄渲染——表面项的 S3 由着色器统一执行，不经过
 * 这个模式（设计文档 §4.1、§9.2）。</p>
 *
 * <p><b>提交到 GPU 的数值口径与派生量在这里统一一次</b>。颜色在写入槽位时由 sRGB 编码转成线性
 * 辐射度（内容包里的 {@code [0,255]} 颜色按显示值理解；直接当线性系数用会让暖色偏冷），强度在
 * 写入时乘上全局倍率，光晕阈值半径按 {@code Rg = GLOW_SCALE_M · sqrt(I_base) · k} 算好，包围半径
 * 对点光与锥光取 {@code max(R, Rg)}，线光取半段长加 R，平方后上传。锥光的照射方向、形状位与内外角余弦也在这里打包进槽位，片元
 * 只做角窗算术。六个数组加起来每槽 25 个 float（{@code 8 + 4 + 4 + 6 + 2 + 1}）。片元的算子有两条：表面项逐光源
 * {@code color · I · o · v · w(d) / max(d², r²)} 求和后经合成曲线映射回显示值
 * （{@code o} 是由全局 {@code NormalWeight} 控制的朝向响应；{@code v} 是 S3 可见性，命中为 0，
 * 完整未命中和未知为 1）；空气散射光晕
 * {@code Scatter · k · color · I · ∫1/r² dt · w(b/Rg)} 求和后加在曲线之后
 * （设计文档 §3.2、§3.3、§3.5、§3.6、§4.1）。</p>
 *
 * <p><b>影响球取 {@code max(R, Rg)}</b>：光晕球可能比照明球大（内容把 {@code k} 写得较大、或
 * {@code I} 与 {@code R} 不成标定比例时），按照明半径剔除会把光晕一起丢掉。当前标定下
 * {@code Rg/R ≤ 0.52}，这条恒取 {@code R}，它防的是内容。</p>
 *
 * <p><b>凡与像素无关的量都不留给片元算</b>：光心的屏幕投影、星芒的臂长与臂根亮度只依赖光心、
 * 强度、近场半径与本帧的焦距/视口，却要在每个像素上重算一遍；放在这里算，每盏灯省掉一次除法、
 * 一次开方与十几次 ALU（见 {@link #writeGlare}）。它不进影响球——星芒是固定角度的成像项而不是
 * 米制范围，{@code max(R, Rg)} 里没有它的位置；片元按像素距离自己剔除。代价是整球落在视锥外的
 * 光源会先被本类剔除，连带没有星芒——只有极远处（影响球张角小于臂长）才会发生，那时表观照度
 * 已可忽略。</p>
 *
 * <p>渲染线程独占：本类不持有锁，也不接受物理线程写入提交记录。</p>
 */
public final class ScreenSpaceLightBuffer {

    /** 提交结果：区分接收、数值非法、几何剔除、阶段未支持与容量拒绝。 */
    public enum SubmitResult {
        /** 进入光源表 */
        ACCEPTED,
        /** 字段非法：NaN/Infinity、负值、越界颜色、退化锥轴、锥角关系错误，或未设置就提交 */
        INVALID,
        /** 数值合法但不产生贡献：零半径、零强度，或影响球被距离/近裁面/视锥剔除 */
        CULLED,
        /** 遮挡策略在当前阶段没有 GPU 编码 */
        UNSUPPORTED,
        /** 通过了公共剔除，但容量表没有位置给它 */
        CAPACITY_REJECTED
    }

    /** 容量触顶汇总日志的最小间隔（ms）；短暂不触顶不会绕过这个限制 */
    private static final long CAPACITY_LOG_INTERVAL_MS = 5_000L;
    /** 近裁面（m）：影响球与它相交时改用保守评分，避免投影半径成为 Infinity */
    private static final float NEAR_PLANE_M = 0.05f;
    // ===== 星芒（单轴镜头拉丝）的标定常数：臂长与臂根亮度在这里派生，片元只画剖面 =====
    // 放在 CPU 侧是因为它们只依赖光心、强度、近场半径与本帧的焦距/视口，与像素无关；
    // 逐像素重算等于每盏灯多一次除法、一次开方和十几次 ALU。

    /** 饱和曲线的半值照度：相机处表观照度等于它时，臂长与臂根亮度各取一半 */
    private static final float GLARE_HALF = 0.6f;
    /** 最短臂长（度）：很远的闪光只剩一个点 */
    private static final float GLARE_MIN_DEG = 2.0f;
    /** 最长臂长（度）：单轴拉丝到这个长度已能压过光晕核心，再长就横贯画面 */
    private static final float GLARE_MAX_DEG = 12.0f;
    /** 臂根亮度（曲线之后的线性值）：与光晕同量级，只把亮度抬到中灰而不追白 */
    private static final float GLARE_GAIN = 0.3f;
    /** 臂长占屏高的比例上限：兜住小视场（炮镜倍率）把星芒放大到铺满画面 */
    private static final float GLARE_MAX_FRACTION = 0.45f;
    /** 臂长短于半像素时看不见，按"没有星芒"上传，片元因此不必再判一次 */
    private static final float GLARE_MIN_ARM_PX = 0.5f;
    /** 度 → 弧度 */
    private static final float DEG_TO_RAD = 0.01745329252f;
    /** 近场半径的下限（m）：与片元的 NEAR_RADIUS_FLOOR 同值，星芒的表观照度按它截断 */
    private static final float NEAR_RADIUS_FLOOR = 0.001f;

    /**
     * 六个数组 uniform 的名字，顺序与 {@link #gpuArrays()} 一致。
     *
     * <p>名字必须在程序 JSON 的 {@code uniforms} 与着色器声明里逐字相同：任何一处写错，
     * {@code Program#getUniform} 都会取到 {@code null}，那份数组不会被上传、片元读到的是全零。
     * 长度与这个名字表由单测拿程序 JSON 核对（{@code ScreenSpaceLightBufferTest}）。</p>
     */
    static final String[] ARRAY_UNIFORMS = {"LightView", "LightColor", "LightScreen", "LightAux", "LightOccl", "LightShadowSamples"};

    private final int capacity;
    /** 形状编码：球光 */
    private static final float SHAPE_POINT = 0f;
    /** 形状编码：锥光，与 {@link ScreenSpaceLight.Shape} 的序无关 */
    private static final float SHAPE_SPOT = 1f;
    /** 形状编码：有限线段。 */
    private static final float SHAPE_LINE = 2f;
    /**
     * 每槽 8 个：视空间几何中心 xyz、照明半径（m）、视空间单位锥轴或线光半段向量 xyz、形状编码
     * （{@code 0} 球光 / {@code 1} 锥光 / {@code 2} 线光）。球光的方向不参与求值。
     */
    private final float[] view;
    /** 每槽 4 个：线性颜色 rgb、强度（1 m 处辐照度，已乘全局倍率） */
    private final float[] colorIntensity;
    /** 每槽 4 个：光心投影 {@code (px)}、星芒臂长（px）、臂根亮度；臂长为 0 表示该光源没有星芒 */
    private final float[] screen;
    /**
     * 每槽 6 个：包围半径平方（线光取半段长加 R 后平方）、近场半径（m）、光晕阈值半径（m）、光晕倍率
     * {@code k}、外半角余弦、内半角余弦。两个余弦只对锥光有意义，球光写载体的缺省 {@code -1 / 1}。
     */
    private final float[] aux;
    /** 每槽 2 个：S2 的绝对容差（m）、遮挡策略编码（{@code 0} 不判定 / {@code 1} 在光心投影处采一次深度） */
    private final float[] occlusion;
    private final float[] shadowSamples;
    /** 槽内条目的投影半径（px），只用于排序与“超限时置换最弱一个” */
    private final float[] sortRadiusPx;
    /** 提交期间复用的几何打包暂存，避免逐盏光源分配向量。 */
    private final Vector3f centerScratch = new Vector3f();
    private final Vector3f axisScratch = new Vector3f();
    /** 槽内条目的来源优先级，用于容量选择及 GPU 遮挡预算的分配顺序 */
    private final int[] slotPriority;
    /** 记录本帧接收顺序，容量置换后同键条目的预算顺序也遵循先到先用。 */
    private final int[] slotArrival;
    /** 槽内条目的来源身份，只用于“被置换数”的归属 */
    private final ResourceLocation[] slotSourceId;
    /** {@link #ARRAY_UNIFORMS} 同序的逐槽数组，上传时按同一个循环走 */
    private final float[][] gpuArrays;

    private int count;
    private int nextArrival;
    /** 本帧的容量上限：诊断分档会把它压到容量以下，缺省等于容量 */
    private int frameCapacity;
    /** 本帧是否被诊断分档压过容量：压容量时的"触顶"是预期行为，不写日志 */
    private boolean capacityLimited;
    private float focalPx = 1f;
    private float globalIntensity = 1f;
    private int viewportWidth = 1;
    private int viewportHeight = 1;
    private float screenDiagonal = 1f;
    private float renderDistance = 0f;
    /** 投影矩阵的 m00 / m11 绝对值，只用于构造视锥侧平面；0 表示投影退化 */
    private float projectionM00 = 0f;
    private float projectionM11 = 0f;
    private boolean capped;
    private boolean cappedLastFrame;
    private long lastCapacityLogMs;
    private long lastInvalidLogMs;

    @Nullable
    private ScreenSpaceLightSource currentSource;
    private final Map<ResourceLocation, SourceStats> statsBySource = new HashMap<>();

    /**
     * @param capacity 槽位数，必须为正；数组长度按 {@code capacity * 4} 与 {@code capacity} 派生，
     *                 因此 Java 数组、程序 JSON 的 {@code count} 与 GLSL 展开后的标量数量
     *                 必须与它一致（设计文档 §4.5）
     */
    public ScreenSpaceLightBuffer(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity 必须为正: " + capacity);
        this.capacity = capacity;
        this.view = new float[capacity * 8];
        this.colorIntensity = new float[capacity * 4];
        this.screen = new float[capacity * 4];
        this.aux = new float[capacity * 6];
        this.occlusion = new float[capacity * 2];
        this.sortRadiusPx = new float[capacity];
        this.slotPriority = new int[capacity];
        this.slotArrival = new int[capacity];
        this.slotSourceId = new ResourceLocation[capacity];
        this.shadowSamples = new float[capacity];
        this.gpuArrays = new float[][]{view, colorIntensity, screen, aux, occlusion, shadowSamples};
    }

    /**
     * 开始一帧：清空槽位、重置逐来源的本帧计数，并冻结本帧的投影与渲染距离。
     *
     * @param frame           本帧的只读上下文，提供像素焦距、视口尺寸、投影矩阵与渲染距离
     * @param globalIntensity 全局强度倍率，由本类在写入槽位时乘且只乘一次
     */
    public void beginFrame(LightFrameContext frame, float globalIntensity) {
        count = 0;
        nextArrival = 0;
        frameCapacity = capacity;
        capacityLimited = false;
        capped = false;
        this.globalIntensity = Float.isFinite(globalIntensity) ? globalIntensity : 1f;
        // 焦距原样保留：星芒的屏幕投影必须与片元的公式逐字一致（投影退化时它会是 0，
        // 那时所有光心都落在画面中心，星芒臂长也为 0）。排序另在 sortRadiusPx 里兜 0。
        this.focalPx = frame.focalPx();
        double width = frame.viewportWidth();
        double height = frame.viewportHeight();
        this.viewportWidth = (int) width;
        this.viewportHeight = (int) height;
        this.screenDiagonal = (float) Math.sqrt(width * width + height * height);
        this.renderDistance = frame.renderDistance();
        this.projectionM00 = Math.abs(frame.projectionMatrix().m00());
        this.projectionM11 = Math.abs(frame.projectionMatrix().m11());
        for (SourceStats stats : statsBySource.values()) stats.resetFrame();
    }

    /**
     * 切换当前来源：随后提交的条目都会盖上它的身份与优先级，计数也归到它名下。
     *
     * @param source 本帧要采集的来源
     */
    public void beginSource(ScreenSpaceLightSource source) {
        this.currentSource = source;
        statsFor(source.id()).priority = source.priority();
    }

    /**
     * 提交一条光源。数值在本调用内被复制，因此调用方可以复用同一个载体。
     *
     * <p>若当前没有经过 {@link #beginSource} 就提交，本条按非法处理且不归入任何来源。</p>
     *
     * @param light 已由 {@code setPoint}/{@code setSpot}/{@code setLine} 写齐的载体
     * @return 提交结果，同时累加进逐来源计数
     */
    public SubmitResult submit(ScreenSpaceLight light) {
        ScreenSpaceLightSource source = currentSource;
        if (source == null) {
            light.clear();
            return SubmitResult.INVALID;
        }
        light.stamp(source.id(), source.priority());
        SourceStats stats = statsFor(source.id());
        stats.submitted++;
        SubmitResult result = commit(light, source, stats);
        light.clear();
        return result;
    }

    /**
     * 结束一帧：按选择键稳定排序，使 GPU 的共享遮挡预算先用于高优先级、大投影光源；统计并发诊断。
     */
    public void endFrame() {
        for (int i = 1; i < count; i++) {
            for (int j = i; j > 0 && precedesSlot(j, j - 1); j--) {
                swapSlots(j, j - 1);
            }
        }
        for (SourceStats stats : statsBySource.values()) stats.selected = 0;
        for (int slot = 0; slot < count; slot++) {
            ResourceLocation id = slotSourceId[slot];
            if (id != null) statsFor(id).selected++;
        }
        if (!capacityLimited) logDiagnostics();
        cappedLastFrame = !capacityLimited && capped;
    }

    private boolean precedesSlot(int a, int b) {
        return beatsSlot(slotPriority[a], sortRadiusPx[a], b)
                || (slotPriority[a] == slotPriority[b] && sortRadiusPx[a] == sortRadiusPx[b]
                    && slotArrival[a] < slotArrival[b]);
    }

    private void swapSlots(int a, int b) {
        swap(view, a, b, 8);
        swap(colorIntensity, a, b, 4);
        swap(screen, a, b, 4);
        swap(aux, a, b, 6);
        swap(occlusion, a, b, 2);
        swap(shadowSamples, a, b, 1);
        swap(sortRadiusPx, a, b, 1);
        int priority = slotPriority[a]; slotPriority[a] = slotPriority[b]; slotPriority[b] = priority;
        int arrival = slotArrival[a]; slotArrival[a] = slotArrival[b]; slotArrival[b] = arrival;
        ResourceLocation id = slotSourceId[a]; slotSourceId[a] = slotSourceId[b]; slotSourceId[b] = id;
    }

    private static void swap(float[] values, int a, int b, int width) {
        for (int k = 0; k < width; k++) {
            float value = values[a * width + k];
            values[a * width + k] = values[b * width + k];
            values[b * width + k] = value;
        }
    }

    /** @return 本帧入选的光源数；0 表示本帧没有 GPU 工作 */
    public int count() {
        return count;
    }

    /** @return 槽位数（编译期容量） */
    public int capacity() {
        return capacity;
    }

    /**
     * 把本帧的容量压到 {@code limit} 以内（诊断用，见 {@code ScreenSpaceLightTiming}）。
     *
     * <p>压容量走的仍是同一套选择规则，只是"满了"提前到来，因此逐档测出的时间差就是<b>每多收录
     * 一盏灯</b>的代价。压容量期间的"触顶"是预期结果，不写触顶日志。</p>
     *
     * @param limit 本帧最多收录几盏；{@code >= capacity} 表示不限制
     */
    public void setFrameCapacity(int limit) {
        this.frameCapacity = Math.max(0, Math.min(limit, capacity));
        this.capacityLimited = frameCapacity < capacity;
    }

    /**
     * @return 本帧有效候选是否超过容量；发生直接拒绝与发生槽位置换都算，不是只统计实际置换
     */
    public boolean isCapped() {
        return capped;
    }

    /**
     * @return 扁平数组 {@code [capacity * 8]}：每槽 {@code (x, y, z, radius, dirX, dirY, dirZ, shape)}，
     *         直接作为数组 uniform 上传
     */
    public float[] view() {
        return view;
    }

    /** @return 扁平数组 {@code [capacity * 4]}：每槽 {@code (r, g, b, intensity)} */
    public float[] colorIntensity() {
        return colorIntensity;
    }

    /** @return 扁平数组 {@code [capacity * 4]}：每槽 {@code (光心投影 x, y, 臂长 px, 臂根亮度)} */
    public float[] screen() {
        return screen;
    }

    /**
     * @return 扁平数组 {@code [capacity * 6]}：每槽
     *         {@code (包围半径², 近场半径, 光晕阈值半径, 光晕倍率, 外半角余弦, 内半角余弦)}
     */
    public float[] aux() {
        return aux;
    }

    /** @return 扁平数组 {@code [capacity * 2]}：每槽 {@code (S2 绝对容差, 遮挡策略编码)} */
    public float[] occlusion() {
        return occlusion;
    }

    /**
     * @return 逐槽数组，顺序与 {@link #ARRAY_UNIFORMS} 一致，可直接作为 GLSL 数组 uniform 上传；
     *         返回的是本类持有的实例，调用方不得替换内容
     */
    public float[][] gpuArrays() {
        return gpuArrays;
    }

    /**
     * 清空诊断状态：关闭效果、0 候选与退出世界时调用，避免上一帧的触顶状态漏进下一段会话。
     */
    public void resetDiagnostics() {
        for (SourceStats stats : statsBySource.values()) stats.resetFrame();
        capped = false;
        cappedLastFrame = false;
        lastCapacityLogMs = 0L;
        lastInvalidLogMs = 0L;
        count = 0;
    }

    // ========== 内部：提交与容量 ==========

    /**
     * 渲染线程校验单盏光源，按影响体剔除后参与本帧容量选择。
     *
     * @param light 当前提交的载体，由外层提交方法负责清理
     * @param source 本轮采集的来源，优先级越小越优先
     * @param stats 当前来源的可写帧统计
     * @return 入选、无效、不支持、被剔除或容量不足的具体结果
     */
    private SubmitResult commit(ScreenSpaceLight light, ScreenSpaceLightSource source, SourceStats stats) {
        if (!light.isConfigured()) {
            stats.invalid++;
            return SubmitResult.INVALID;
        }

        Vector3f start = light.startView();
        Vector3f end = light.endView();
        Vector3f position = centerOf(light.shape(), start, end, centerScratch);
        Vector3f color = light.color();
        float radius = light.radius();
        float intensity = light.intensity();
        float tolerance = light.sourceDepthTolerance();
        float nearRadius = light.nearRadius();
        float baseIntensity = light.baseIntensity();
        float glowMultiplier = light.glowMultiplier();
        float glareMultiplier = light.glareMultiplier();
        if (!finite(start) || !finite(end) || !finite(position) || !finite(color)
                || !Float.isFinite(radius) || !Float.isFinite(intensity)
                || !Float.isFinite(tolerance)
                || !Float.isFinite(nearRadius)
                || !Float.isFinite(baseIntensity) || !Float.isFinite(glowMultiplier)
                || !Float.isFinite(glareMultiplier)) {
            stats.invalid++;
            return SubmitResult.INVALID;
        }
        if (radius < 0f || intensity < 0f || tolerance < 0f
                || nearRadius < 0f || baseIntensity < 0f || glowMultiplier < 0f
                || glareMultiplier < 0f
                || !normalized(color)) {
            stats.invalid++;
            return SubmitResult.INVALID;
        }
        if (light.shape() == ScreenSpaceLight.Shape.SPOT && !validCone(light, axisScratch)) {
            stats.invalid++;
            return SubmitResult.INVALID;
        }
        if (light.shape() == ScreenSpaceLight.Shape.LINE
                && (baseIntensity > 0f || glowMultiplier > 0f || glareMultiplier > 0f)) {
            stats.invalid++;
            return SubmitResult.INVALID;
        }
        if (light.occlusionMode() == ScreenSpaceLight.OcclusionMode.SCREEN_RAY) {
            stats.unsupported++;
            return SubmitResult.UNSUPPORTED;
        }
        // 点光和锥光可能只剩光晕。线光没有光晕，以线段半长扩出包围球，供保守剔除和容量排序使用。
        float glowRadius = glowRadius(baseIntensity, glowMultiplier);
        float influenceRadius = Math.max(radius, glowRadius);
        if (influenceRadius == 0f || intensity == 0f) {
            stats.culled++;
            return SubmitResult.CULLED;
        }
        if (light.shape() == ScreenSpaceLight.Shape.LINE) {
            influenceRadius += halfSegment(light, axisScratch).length();
            // 即使端点各分量有限，极长线段的长度平方仍可能溢出，不能上传给片元做投影。
            if (!Float.isFinite(influenceRadius * influenceRadius)) {
                stats.invalid++;
                return SubmitResult.INVALID;
            }
        }
        if (isOutsideInfluenceVolume(position, influenceRadius)) {
            stats.culled++;
            return SubmitResult.CULLED;
        }

        stats.candidates++;
        float sortPx = sortRadiusPx(position, influenceRadius);
        if (count < frameCapacity) {
            write(count, light, sortPx, influenceRadius, glowRadius);
            count++;
            return SubmitResult.ACCEPTED;
        }

        // 容量已满：与当前最弱的一个比较。触顶在这里标记，直接拒绝也算。
        capped = true;
        int weakest = weakestSlot();
        if (!beatsSlot(source.priority(), sortPx, weakest)) {
            stats.capacityRejected++;
            return SubmitResult.CAPACITY_REJECTED;
        }
        ResourceLocation displaced = slotSourceId[weakest];
        if (displaced != null) statsFor(displaced).displaced++;
        write(weakest, light, sortPx, influenceRadius, glowRadius);
        return SubmitResult.ACCEPTED;
    }

    /**
     * 渲染线程把一个槽位写满。颜色解码与全部派生量都在这里一次算完，片元只做与像素有关的算术。
     *
     * <p>派生分两类。一类是<b>米制的</b>：光晕阈值半径按基础强度算（见 {@link #glowRadius}），
     * 包围半径沿用剔除阶段的值并就地平方——片元每像素只做一次比较。另一类是<b>屏幕空间的</b>：
     * 光心投影、星芒臂长与臂根亮度只依赖光心、强度、近场半径与本帧的焦距/视口，却要被每个像素重算
     * 一遍，等于每盏灯每次多付一次除法与一次开方（见 {@link #writeGlare}）。锥光的照射方向、形状位与
     * 内外角余弦属于"来源已知、片元不必推导"的一类，同样在这里一次写齐。</p>
     *
     * @param slot   目标槽位，调用方保证 {@code 0 <= slot < capacity}
     * @param light  已通过校验的载体
     * @param sortPx 该条目的投影半径（px），只用于排序与容量置换
     * @param influenceRadius 用于剔除和排序的包围球半径（米）
     * @param glowRadius 光晕阈值半径（米），线光恒为零
     */
    private void write(int slot, ScreenSpaceLight light, float sortPx, float influenceRadius, float glowRadius) {
        Vector3f position = centerOf(light.shape(), light.startView(), light.endView(), centerScratch);
        Vector3f color = light.color();
        Vector3f axis = packedAxis(light, axisScratch);
        int viewBase = slot * 8;
        view[viewBase] = position.x;
        view[viewBase + 1] = position.y;
        view[viewBase + 2] = position.z;
        view[viewBase + 3] = light.radius();
        view[viewBase + 4] = axis.x;
        view[viewBase + 5] = axis.y;
        view[viewBase + 6] = axis.z;
        view[viewBase + 7] = switch (light.shape()) {
            case POINT -> SHAPE_POINT;
            case SPOT -> SHAPE_SPOT;
            case LINE -> SHAPE_LINE;
        };
        int base = slot * 4;
        colorIntensity[base] = srgbToLinear(color.x);
        colorIntensity[base + 1] = srgbToLinear(color.y);
        colorIntensity[base + 2] = srgbToLinear(color.z);
        float intensity = light.intensity() * globalIntensity;
        colorIntensity[base + 3] = intensity;

        // CPU 和片元使用同一个保守界，实际衰减仍使用 LightView 里的原始半径。
        int auxBase = slot * 6;
        aux[auxBase] = influenceRadius * influenceRadius;
        aux[auxBase + 1] = light.nearRadius();
        aux[auxBase + 2] = glowRadius;
        aux[auxBase + 3] = light.glowMultiplier();
        aux[auxBase + 4] = light.cosOuter();
        aux[auxBase + 5] = light.cosInner();

        writeGlare(slot, position, light, intensity);
        int occlBase = slot * 2;
        occlusion[occlBase] = light.sourceDepthTolerance();
        occlusion[occlBase + 1] = encodeOcclusion(light.occlusionMode());
        // 未提供基础强度的来源（如线光）使用乘全局倍率前的强度。
        shadowSamples[slot] = LightShadowBudget.samples(light.radius(),
                light.baseIntensity() > 0f ? light.baseIntensity() : light.intensity());
        sortRadiusPx[slot] = sortPx;
        slotPriority[slot] = light.priority();
        slotArrival[slot] = nextArrival++;
        slotSourceId[slot] = light.sourceId();
    }

    /**
     * 星芒（单轴镜头拉丝）的屏幕空间量：光心投影、臂长与臂根亮度（设计文档 §3.7）。
     *
     * <p>推导链是 {@code L = I / max(|C|², r²)} 的相机处表观照度 → 饱和曲线
     * {@code s = L / (L + GLARE_HALF)} → 半角 {@code GLARE_MIN_DEG + (GLARE_MAX_DEG − GLARE_MIN_DEG)·s}
     * → 臂长 {@code θ·FocalPx·√g}（封顶在屏高的 {@code GLARE_MAX_FRACTION}）与臂根亮度
     * {@code GLARE_GAIN·s·g}。强度用<b>已乘全局倍率</b>的那一份，与上传的强度是同一个数。</p>
     *
     * <p>臂长短于半像素、倍率为 0、光心在相机背后时都按"没有星芒"上传（亮度 0），片元因此只需要
     * 判 {@code 亮度 > 0} 一次，不必再复算这些条件。光心投影在相机背后时按近裁面取保守位置，
     * 那份投影只在这盏灯有星芒时才会被读到。</p>
     */
    private void writeGlare(int slot, Vector3f position, ScreenSpaceLight light, float intensity) {
        int base = slot * 4;
        float depth = -position.z;
        float safeDepth = Math.max(depth, NEAR_PLANE_M);
        screen[base] = viewportWidth * 0.5f + focalPx * position.x / safeDepth;
        screen[base + 1] = viewportHeight * 0.5f + focalPx * position.y / safeDepth;

        float armPx = 0f;
        float amplitude = 0f;
        float multiplier = light.glareMultiplier();
        if (multiplier > 0f && depth > NEAR_PLANE_M) {
            float floor = Math.max(light.nearRadius(), NEAR_RADIUS_FLOOR);
            float apparent = intensity / Math.max(position.lengthSquared(), floor * floor);
            float saturation = apparent / (apparent + GLARE_HALF);
            float halfAngle = (GLARE_MIN_DEG + (GLARE_MAX_DEG - GLARE_MIN_DEG) * saturation) * DEG_TO_RAD;
            armPx = Math.min(halfAngle * (float) Math.sqrt(multiplier) * focalPx,
                    viewportHeight * GLARE_MAX_FRACTION);
            if (armPx > GLARE_MIN_ARM_PX) amplitude = GLARE_GAIN * saturation * multiplier;
        }
        screen[base + 2] = armPx;
        screen[base + 3] = amplitude;
    }

    /**
     * 排序半径：影响球不与近裁面相交时用投影半径；相交或光心在相机背后时用有限的屏幕对角线
     * 作为保守评分。屏占比公式在除数接近 0 时会给出 Infinity，那样任何比较都失去意义。
     */
    private float sortRadiusPx(Vector3f position, float radius) {
        float frontDepth = -position.z;
        if (frontDepth - radius > NEAR_PLANE_M) {
            return (focalPx > 0f ? focalPx : 1f) * radius / frontDepth;
        }
        return screenDiagonal;
    }

    /**
     * 影响体剔除：距离、近裁面与视锥三条都按影响球判定（设计文档 §4.3）。
     *
     * <p>三条的保守方向一致——只在“整个球都不可能贡献”时剔除，球的一部分仍可能照亮可见表面时保留。
     * 因此光心在相机背后、光心投影离屏都不是剔除理由：爆炸火光的位置经常正好落在这些区域。</p>
     *
     * @param position 视空间光心（米）
     * @param radius   影响半径（m），调用方保证非负
     * @return 整个影响球都不可能对可见像素产生贡献时为 true
     */
    private boolean isOutsideInfluenceVolume(Vector3f position, float radius) {
        // 距离：球上离相机最近的点也在渲染距离之外
        if (position.length() - radius > renderDistance) return true;
        // 近裁面：球的最大前向深度 = -z + R，连它都不到近裁面时整球在相机与近裁面之间
        if (-position.z + radius < NEAR_PLANE_M) return true;
        return !intersectsFrustum(position, radius);
    }

    /**
     * 影响球是否与视锥相交。
     *
     * <p>侧平面由投影矩阵的 {@code m00} / {@code m11} 直接给出：透视投影下视空间点
     * {@code (x, y, z)} 的裁剪坐标满足 {@code x_clip = m00·x}、{@code w_clip = -z}，
     * 于是"在左平面内侧"即 {@code m00·x ≥ z}，对应平面法线 {@code (m00, 0, -1)}。这样取平面
     * 自动跟随 FOV、视口比例与任何改变投影的状态，不需要额外的相机参数。</p>
     *
     * <p>球完全在某个平面外侧的判据是 {@code n·C < -R·|n|}（球在该半空间的最大值仍小于 0）。
     * 用未归一化的法线比较，省掉每次开方；投影退化时不做视锥剔除，退回保守保留。</p>
     */
    private boolean intersectsFrustum(Vector3f position, float radius) {
        if (projectionM00 <= 0f || projectionM11 <= 0f) return true;
        return !outsidePlane(projectionM00, 0f, -1f, position, radius)
                && !outsidePlane(-projectionM00, 0f, -1f, position, radius)
                && !outsidePlane(0f, projectionM11, -1f, position, radius)
                && !outsidePlane(0f, -projectionM11, -1f, position, radius);
    }

    /** @return 影响球是否完全位于半空间 {@code n·p ≥ 0} 之外 */
    private static boolean outsidePlane(float nx, float ny, float nz, Vector3f position, float radius) {
        float norm = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        float center = nx * position.x + ny * position.y + nz * position.z;
        return center < -radius * norm;
    }

    /**
     * 光晕阈值半径：{@code Rg = min(GLOW_SCALE_M · sqrt(I_base) · k, MAX_GLOW_RADIUS_M)}。
     *
     * <p>用基础强度而不是当前强度：包络会让半径随闪烁抖动。倍率 {@code k} 线性缩放半径（与亮度同步），
     * {@code k = 0} 得到 0，该光源没有光晕；{@code k} 没有内容侧上限，超过
     * {@code MAX_GLOW_RADIUS_M / (GLOW_SCALE_M·sqrt(I_base))} 之后半径在这里被封顶、只有亮度继续增长。
     * 着色器只做积分与 {@code atan}，不做 {@code sqrt}。</p>
     *
     * @param baseIntensity  内容强度，不含时间包络
     * @param glowMultiplier 逐来源倍率
     * @return 阈值半径（m）；基础强度或倍率为 0 时为 0
     */
    private static float glowRadius(float baseIntensity, float glowMultiplier) {
        if (baseIntensity <= 0f || glowMultiplier <= 0f) return 0f;
        return Math.min(ScreenSpaceLight.GLOW_SCALE_M * (float) Math.sqrt(baseIntensity) * glowMultiplier,
                ScreenSpaceLight.MAX_GLOW_RADIUS_M);
    }

    /**
     * 遮挡策略的 GPU 编码：{@code 0} 不做遮挡判定，{@code 1} 在光心投影处采一次深度（S2）。
     *
     * <p>只有 {@code NONE} 与 {@code SOURCE_DEPTH} 会走到这里：{@code SCREEN_RAY} 在
     * {@link #commit} 里已按 {@link SubmitResult#UNSUPPORTED} 拒绝，锥光同理。</p>
     */
    private static float encodeOcclusion(ScreenSpaceLight.OcclusionMode mode) {
        return mode == ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH ? 1f : 0f;
    }

    /** @return 最弱的槽：优先级数值最大者优先，同优先级取投影半径最小者 */
    private int weakestSlot() {
        int weakest = 0;
        for (int slot = 1; slot < count; slot++) {
            if (slotPriority[slot] > slotPriority[weakest]
                    || (slotPriority[slot] == slotPriority[weakest] && sortRadiusPx[slot] < sortRadiusPx[weakest])) {
                weakest = slot;
            }
        }
        return weakest;
    }

    /** 新候选是否强于该槽：优先级更小者胜，同优先级比投影半径，完全同键时先到先留。 */
    private boolean beatsSlot(int priority, float sortPx, int slot) {
        if (priority != slotPriority[slot]) return priority < slotPriority[slot];
        return sortPx > sortRadiusPx[slot];
    }

    // ========== 内部：校验 ==========

    private static boolean finite(Vector3f value) {
        return Float.isFinite(value.x) && Float.isFinite(value.y) && Float.isFinite(value.z);
    }

    private static boolean normalized(Vector3f color) {
        return inUnitRange(color.x) && inUnitRange(color.y) && inUnitRange(color.z);
    }

    private static boolean inUnitRange(float channel) {
        return channel >= 0f && channel <= 1f;
    }

    /**
     * sRGB 编码的显示值 → 线性辐射度，与着色器的解码用同一条分段函数。
     *
     * <p>内容包的颜色是 {@code [0,255]} 的显示值；线性空间里的 {@code (1.00, 0.85, 0.60)}
     * 与 sRGB 里的 {@code (1.00, 0.93, 0.80)} 不是同一个颜色，直接拿编码值当系数会让暖色偏冷。
     * 换算只在提交时做一次，着色器收到的一律是线性 RGB。</p>
     */
    private static float srgbToLinear(float channel) {
        if (channel <= 0.04045f) return channel / 12.92f;
        return (float) Math.pow((channel + 0.055f) / 1.055f, 2.4);
    }

    /**
     * 校验锥光的轴线和角度范围。载体保存两个轴端点，GPU 槽接收单位方向。
     *
     * @param light 已配置的锥光载体
     * @param delta 调用方提供的暂存向量
     * @return 轴线非退化且角余弦符合定义时为真
     */
    private static boolean validCone(ScreenSpaceLight light, Vector3f delta) {
        float cosInner = light.cosInner();
        float cosOuter = light.cosOuter();
        if (!Float.isFinite(cosInner) || !Float.isFinite(cosOuter)) return false;
        if (cosInner < cosOuter || cosInner > 1f || cosOuter < -1f) return false;
        delta.set(light.endView()).sub(light.startView());
        float lengthSquared = delta.lengthSquared();
        return Float.isFinite(lengthSquared) && lengthSquared > 1.0e-8f;
    }

    /**
     * 渲染线程把统一端点转换为 GPU 光心，点光和锥光取起点，线光取两端中点。
     *
     * @param shape 光源形状
     * @param start 视空间起点
     * @param end 视空间终点
     * @param out 调用方提供的复用向量
     * @return 写入几何中心后的 {@code out}
     */
    private static Vector3f centerOf(ScreenSpaceLight.Shape shape, Vector3f start, Vector3f end, Vector3f out) {
        out.set(start);
        if (shape == ScreenSpaceLight.Shape.LINE) out.add(end).mul(0.5f);
        return out;
    }

    /**
     * 渲染线程将端点差编码为着色器槽位使用的单位锥轴或线光半段向量。
     *
     * @param light 已校验的光源
     * @param out 调用方提供的复用向量
     * @return 写入形状向量后的 {@code out}
     */
    private static Vector3f packedAxis(ScreenSpaceLight light, Vector3f out) {
        out.set(light.endView()).sub(light.startView());
        return switch (light.shape()) {
            case POINT -> out.zero();
            case SPOT -> out.normalize();
            case LINE -> out.mul(0.5f);
        };
    }

    /**
     * 渲染线程计算线段半向量供胶囊影响体使用，不创建临时对象。
     *
     * @param light 已配置的线光
     * @param out 调用方提供的复用向量
     * @return 写入半段向量后的 {@code out}
     */
    private static Vector3f halfSegment(ScreenSpaceLight light, Vector3f out) {
        return out.set(light.endView()).sub(light.startView()).mul(0.5f);
    }

    // ========== 内部：诊断 ==========

    private SourceStats statsFor(ResourceLocation id) {
        return statsBySource.computeIfAbsent(id, key -> new SourceStats());
    }

    private void logDiagnostics() {
        long now = System.currentTimeMillis();
        if (capped) {
            // 开始触顶时记一条，连续触顶最多每 5 秒一条
            if (!cappedLastFrame || now - lastCapacityLogMs >= CAPACITY_LOG_INTERVAL_MS) {
                lastCapacityLogMs = now;
                MachineMax.LOGGER.warn("屏幕空间光照容量触顶：容量 {}，本帧 {} 盏，{}", capacity, count, summary());
            }
        } else if (cappedLastFrame) {
            MachineMax.LOGGER.info("屏幕空间光照不再触顶：容量 {}，本帧 {} 盏，{}", capacity, count, summary());
        }
        int invalid = 0;
        for (SourceStats stats : statsBySource.values()) invalid += stats.invalid;
        // 非法数据与容量日志分开，且同样限频，避免逐光源逐帧刷日志
        if (invalid > 0 && now - lastInvalidLogMs >= CAPACITY_LOG_INTERVAL_MS) {
            lastInvalidLogMs = now;
            MachineMax.LOGGER.error("屏幕空间光照：本帧拒绝 {} 条非法提交，{}", invalid, summary());
        }
    }

    private String summary() {
        if (statsBySource.isEmpty()) return "无来源";
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<ResourceLocation, SourceStats> entry : statsBySource.entrySet()) {
            if (!builder.isEmpty()) builder.append(' ');
            builder.append(entry.getValue().summary(entry.getKey()));
        }
        return builder.toString();
    }

    /** 逐来源的本帧计数；只由渲染线程读写。 */
    private static final class SourceStats {
        int priority;
        int submitted;
        int invalid;
        int culled;
        int unsupported;
        int candidates;
        int selected;
        int capacityRejected;
        int displaced;

        void resetFrame() {
            submitted = 0;
            invalid = 0;
            culled = 0;
            unsupported = 0;
            candidates = 0;
            selected = 0;
            capacityRejected = 0;
            displaced = 0;
        }

        String summary(ResourceLocation id) {
            return id + "[prio=" + priority
                    + " submitted=" + submitted
                    + " invalid=" + invalid
                    + " culled=" + culled
                    + " unsupported=" + unsupported
                    + " candidates=" + candidates
                    + " selected=" + selected
                    + " capRejected=" + capacityRejected
                    + " displaced=" + displaced + "]";
        }
    }
}
