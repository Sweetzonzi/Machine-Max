package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import org.lwjgl.opengl.GL33C;

import java.util.Locale;

/**
 * 屏幕空间光照的分档计时（诊断）：按固定帧数的窗口轮换"容量上限 × S3 范围"，逐窗口记录耗时。
 *
 * <p><b>为什么要分档</b>：这条链的逐像素成本是 {@code 光源数 × (逐灯剔除 + 覆盖采样)}。总量只是
 * "某个场景下的一次测量"，换个地方就不可比；而把容量上限压到 32/16/8/4 各测一遍，斜率就是
 * <b>每盏灯摊到多少 GPU 时间</b>，截距才是与光源数无关的全屏开销。再乘上 S3 关闭档，斜率里
 * 属于 32 次深度采样的那一半也分得出来——这正是判断"要不要做分块掩码"需要的两个数。</p>
 *
 * <p><b>测量口径</b>：GPU 侧用 {@code GL_TIME_ELAPSED} 查询包住整条链的 {@code process}
 * （光照 pass 与链尾回写都在里面），每帧只统计一次、且不阻塞：查询结果没回来就跳过一次采样。
 * CPU 侧是光源采集到 {@code endFrame}（排序与诊断）那一段。整帧时间是相邻两次调用的间隔。</p>
 *
 * <p><b>窗口</b>：每档 {@value #WINDOW_FRAMES} 帧，前 {@value #WARMUP_FRAMES} 帧丢弃——档位刚切换时
 * 管线里还有上一档的帧，GPU 计时也要一两帧才回来。一档结束打印一行 {@code [LightTiming]}，
 * 然后切到下一档；八档一圈，循环往复。关掉开关就停。</p>
 *
 * <p>渲染线程独占；本类不改任何光照参数，只决定这一帧最多收录几盏灯、S3 范围用哪个值。</p>
 */
final class ScreenSpaceLightTiming {

    /** 每个档位的窗口帧数：60 帧在 60 fps 下约 1 秒 */
    private static final int WINDOW_FRAMES = 60;
    /** 每档前若干帧不计入平均：档位刚切换时管线里还有上一档的帧 */
    private static final int WARMUP_FRAMES = 10;
    /** 容量档的数量：满容量、一半、四分之一、八分之一，每档再分 S3 开/关两步 */
    private static final int CAPACITY_STEPS = 4;

    private final int capacity;
    /** 容量档，逐档减半；{@code 0} 不会出现（下限 1） */
    private final int[] capacitySteps;

    /** 当前档位号，0 起，一圈 {@code CAPACITY_STEPS * 2} 步 */
    private int slot;
    /** 当前档位内已走过的帧数 */
    private int frame;

    /** GPU 计时查询对象；0 表示还没建 */
    private int query;
    /** 查询已开始、尚未 {@code glEndQuery} */
    private boolean measuring;
    /** 查询已结束、结果尚未取回：这期间不能在这个对象上再开一次 */
    private boolean inFlight;
    private long gpuNanos;
    private boolean hasGpuResult;

    /** 本帧实际生效的 S3 范围（米），由 {@link #shadowRange} 记下，只用于日志 */
    private float activeShadowRange;
    private long lastFrameNanos;
    private int samples;
    private long lightSum;
    private long collectSum;
    private long gpuSum;
    private int gpuSamples;
    private long frameSumNanos;

    /**
     * @param capacity 光源表的容量，容量档由它逐级减半派生
     */
    ScreenSpaceLightTiming(int capacity) {
        this.capacity = capacity;
        this.capacitySteps = new int[CAPACITY_STEPS];
        int step = capacity;
        for (int i = 0; i < CAPACITY_STEPS; i++) {
            capacitySteps[i] = Math.max(1, step);
            step /= 2;
        }
    }

    /** @return 是否处于分档计时状态（客户端配置项） */
    private boolean enabled() {
        return MMClientConfig.isScreenSpaceLightTiming();
    }

    /** @return 一圈的档位数：每档容量各分 S3 开、关两步 */
    private int slotCount() {
        return CAPACITY_STEPS * 2;
    }

    /**
     * @return 本帧的光源容量上限；未开启计时时为光源表容量
     */
    int lightCapacity() {
        return enabled() ? capacitySteps[slot >> 1] : capacity;
    }

    /**
     * @param configured 客户端配置的 S3 范围（米）
     * @return 本帧实际使用的 S3 范围；S3 关闭档返回 0，{@code surfaceShadowWeight} 因此整段归零
     */
    float shadowRange(float configured) {
        activeShadowRange = enabled() && (slot & 1) != 0 ? 0f : configured;
        return activeShadowRange;
    }

    /** 光照 pass 之前调用：取回上一帧的结果，再开一个新的计时查询。 */
    void beginPass() {
        if (!enabled()) {
            release();
            return;
        }
        poll();
        if (inFlight) return;          // 上一次还没回来：这一帧不测，下一帧再收
        if (query == 0) query = GL33C.glGenQueries();
        GL33C.glBeginQuery(GL33C.GL_TIME_ELAPSED, query);
        measuring = true;
    }

    /** 光照 pass 之后调用：结束计时查询，结果在下一帧的 {@link #beginPass} 里取。 */
    void endPass() {
        if (!measuring) return;
        measuring = false;
        GL33C.glEndQuery(GL33C.GL_TIME_ELAPSED);
        inFlight = true;
    }

    /**
     * 每帧收尾：累加本档的样本，走满窗口就打印一行并切到下一档。
     *
     * @param lights       本帧入选的光源数
     * @param collectNanos 本帧采集与排序的 CPU 时间（纳秒）
     */
    void endFrame(int lights, long collectNanos) {
        if (!enabled()) {
            release();
            return;
        }
        long now = System.nanoTime();
        boolean first = lastFrameNanos == 0L;
        long frameNanos = first ? 0L : now - lastFrameNanos;
        lastFrameNanos = now;

        if (frame >= WARMUP_FRAMES && !first) {
            samples++;
            lightSum += lights;
            collectSum += collectNanos;
            frameSumNanos += frameNanos;
            if (hasGpuResult) {
                gpuSum += gpuNanos;
                gpuSamples++;
                hasGpuResult = false;
            }
        }
        frame++;
        if (frame < WINDOW_FRAMES) return;
        report();
        frame = 0;
        slot = (slot + 1) % slotCount();
        resetSamples();
    }

    /** 释放查询对象：关闭开关、退出世界或释放链时调用。 */
    void release() {
        if (query != 0) {
            GL33C.glDeleteQueries(query);
            query = 0;
        }
        measuring = false;
        inFlight = false;
        hasGpuResult = false;
        frame = 0;
        slot = 0;
        lastFrameNanos = 0L;
        resetSamples();
    }

    private void poll() {
        if (!inFlight) return;
        if (GL33C.glGetQueryObjecti(query, GL33C.GL_QUERY_RESULT_AVAILABLE) == 0) return;
        gpuNanos = GL33C.glGetQueryObjectui64(query, GL33C.GL_QUERY_RESULT);
        hasGpuResult = true;
        inFlight = false;
    }

    private void resetSamples() {
        samples = 0;
        lightSum = 0L;
        collectSum = 0L;
        gpuSum = 0L;
        gpuSamples = 0;
        frameSumNanos = 0L;
    }

    private void report() {
        if (samples <= 0) {
            MachineMax.LOGGER.info("[LightTiming] slot={}/{} cap={} s3={}m 无样本",
                    slot + 1, slotCount(), capacitySteps[slot >> 1], activeShadowRange);
            return;
        }
        double meanLights = (double) lightSum / samples;
        double meanCollect = collectSum / (double) samples / 1.0e6;
        double meanFrame = frameSumNanos / (double) samples / 1.0e6;
        double meanGpu = gpuSamples == 0 ? Double.NaN : gpuSum / (double) gpuSamples / 1.0e6;
        MachineMax.LOGGER.info(String.format(Locale.ROOT,
                "[LightTiming] slot=%d/%d cap=%d s3=%.1fm lights=%.1f gpu=%s collect=%.3fms frame=%.2fms n=%d gpu_n=%d",
                slot + 1, slotCount(), capacitySteps[slot >> 1], activeShadowRange,
                meanLights, Double.isNaN(meanGpu) ? "n/a" : String.format(Locale.ROOT, "%.3fms", meanGpu),
                meanCollect, meanFrame, samples, gpuSamples));
    }
}
