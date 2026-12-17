package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.Locale;

/**
 * 一盏载具灯的发光包络配置：常亮或周期性明暗波形，以及开关沿的淡入淡出时长。
 *
 * <p>记录只保存型号静态配置并做纯函数求值，不持有运行时状态。{@link #activeFactor(double)}
 * 给出点亮期间的亮度系数，取值落在 {@code [0, 1]}；实际提交强度为
 * {@code intensity × activeFactor × fadeOutFactor}。{@link Mode#PULSE} 在
 * {@code [minBrightness, maxBrightness]} 之间按升余弦往返，{@link Mode#BLINK} 在每个周期内发出一组
 * 短促方波脉冲：单闪宽度为 {@code period × dutyCycle}，相邻脉冲之间留出 {@code flashGap} 秒的暗段，
 * 组内脉冲全部结束后保持波谷直至下一周期；{@link Mode#STEADY} 的周期波形恒为 {@code 1}，但开关
 * 淡入淡出仍按自身时长生效。</p>
 *
 * <p>相位与周期都以秒为口径：设点亮后经过的连续秒数为 {@code t}，则
 * {@code u = fract(t / period + phase)}。{@code phase} 取 {@code [0, 1)} 的一个周期比例，
 * 同一时刻点亮、周期相同的三盏灯分别取 {@code 0}、{@code 1/3}、{@code 2/3} 即可错开颜色循环。</p>
 *
 * <p>数值在解码构造期校验：非有限值、越界值、{@code max_brightness < min_brightness}
 * 与未知模式都会被拒绝；一组脉冲的总跨度
 * {@code flash_count × duty_cycle × period + (flash_count - 1) × flash_gap} 超过一个周期时同样拒绝，
 * 避免脉冲被截断或冲进下一周期。</p>
 *
 * @param mode           发光模式，不能为 null
 * @param period         完整周期，单位秒，有限且 {@code > 0}
 * @param phase          归一化相位偏移，有限且落在 {@code [0, 1)}
 * @param minBrightness  波谷亮度系数，落在 {@code [0, 1]} 且不大于 {@code maxBrightness}
 * @param maxBrightness  波峰亮度系数，落在 {@code [0, 1]} 且不小于 {@code minBrightness}
 * @param dutyCycle      {@link Mode#BLINK} 单个亮段的宽度占整个周期的比例，落在 {@code (0, 1]}；与 {@code period} 相乘得到单闪秒数
 * @param flashCount     {@link Mode#BLINK} 每个周期内的脉冲数量，落在 {@code [1, 16]}；{@code 1} 为普通单闪，{@code 2} 为双闪
 * @param flashGap       {@link Mode#BLINK} 同一组内相邻脉冲之间的暗段秒数，有限且 {@code >= 0}；只对多脉冲生效，不是起点到起点的间隔
 * @param fadeInTime     点亮后从零升到正常输出的时间，单位秒，有限且 {@code >= 0}；{@code 0} 关闭
 * @param fadeOutTime    熄灭后从冻结亮度衰减到零的时间，单位秒，有限且 {@code >= 0}；{@code 0} 关闭
 */
public record LightAnimation(
        Mode mode,
        float period,
        float phase,
        float minBrightness,
        float maxBrightness,
        float dutyCycle,
        int flashCount,
        float flashGap,
        float fadeInTime,
        float fadeOutTime
) {
    /** 缺省周期（秒）。 */
    public static final float DEFAULT_PERIOD = 1.0f;
    /** 缺省波谷倍率。 */
    public static final float DEFAULT_MIN_BRIGHTNESS = 0.0f;
    /** 缺省波峰倍率。 */
    public static final float DEFAULT_MAX_BRIGHTNESS = 1.0f;
    /** 缺省闪烁占空比。 */
    public static final float DEFAULT_DUTY_CYCLE = 0.5f;
    /** 缺省每周期脉冲数：单闪。 */
    public static final int DEFAULT_FLASH_COUNT = 1;
    /** 缺省组内脉冲暗间隔（秒）：仅一个脉冲时无间隔作用。 */
    public static final float DEFAULT_FLASH_GAP = 0.0f;
    /** 每周期允许的最大脉冲数量，避免无意义的超长脉冲串。 */
    public static final int MAX_FLASH_COUNT = 16;

    /** 整块缺省时的配置：常亮、无开关渐变。 */
    public static final LightAnimation DEFAULT = new LightAnimation(
            Mode.STEADY, DEFAULT_PERIOD, 0.0f, DEFAULT_MIN_BRIGHTNESS, DEFAULT_MAX_BRIGHTNESS,
            DEFAULT_DUTY_CYCLE, DEFAULT_FLASH_COUNT, DEFAULT_FLASH_GAP, 0.0f, 0.0f);

    /**
     * {@code light_animation} 对象块的编解码器。十个子字段均可省略并取各自缺省值；
     * 该对象本身在灯静态属性里也是可选字段。
     */
    public static final Codec<LightAnimation> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Mode.CODEC.optionalFieldOf("mode", Mode.STEADY).forGetter(LightAnimation::mode),
            Codec.FLOAT.optionalFieldOf("period", DEFAULT_PERIOD).forGetter(LightAnimation::period),
            Codec.FLOAT.optionalFieldOf("phase", 0.0f).forGetter(LightAnimation::phase),
            Codec.FLOAT.optionalFieldOf("min_brightness", DEFAULT_MIN_BRIGHTNESS).forGetter(LightAnimation::minBrightness),
            Codec.FLOAT.optionalFieldOf("max_brightness", DEFAULT_MAX_BRIGHTNESS).forGetter(LightAnimation::maxBrightness),
            Codec.FLOAT.optionalFieldOf("duty_cycle", DEFAULT_DUTY_CYCLE).forGetter(LightAnimation::dutyCycle),
            Codec.INT.optionalFieldOf("flash_count", DEFAULT_FLASH_COUNT).forGetter(LightAnimation::flashCount),
            Codec.FLOAT.optionalFieldOf("flash_gap", DEFAULT_FLASH_GAP).forGetter(LightAnimation::flashGap),
            Codec.FLOAT.optionalFieldOf("fade_in_time", 0.0f).forGetter(LightAnimation::fadeInTime),
            Codec.FLOAT.optionalFieldOf("fade_out_time", 0.0f).forGetter(LightAnimation::fadeOutTime)
    ).apply(instance, LightAnimation::new));

    /**
     * 校验配置不变量。所有比较都针对解码后的有限值，非法配置抛出
     * {@link IllegalArgumentException}，由内容加载边界拒绝该型号。
     */
    public LightAnimation {
        if (mode == null) throw new IllegalArgumentException("light_animation.mode must not be null");
        requireFinite("period", period);
        if (period <= 0.0f) throw new IllegalArgumentException("light_animation.period must be > 0");
        requireFinite("phase", phase);
        if (phase < 0.0f || phase >= 1.0f) {
            throw new IllegalArgumentException("light_animation.phase must be in [0, 1)");
        }
        requireFinite("min_brightness", minBrightness);
        requireFinite("max_brightness", maxBrightness);
        if (minBrightness < 0.0f || minBrightness > 1.0f) {
            throw new IllegalArgumentException("light_animation.min_brightness must be in [0, 1]");
        }
        if (maxBrightness < 0.0f || maxBrightness > 1.0f) {
            throw new IllegalArgumentException("light_animation.max_brightness must be in [0, 1]");
        }
        if (maxBrightness < minBrightness) {
            throw new IllegalArgumentException("light_animation.max_brightness must be >= min_brightness");
        }
        requireFinite("duty_cycle", dutyCycle);
        if (dutyCycle <= 0.0f || dutyCycle > 1.0f) {
            throw new IllegalArgumentException("light_animation.duty_cycle must be in (0, 1]");
        }
        if (flashCount < 1 || flashCount > MAX_FLASH_COUNT) {
            throw new IllegalArgumentException("light_animation.flash_count must be in [1, " + MAX_FLASH_COUNT + "]");
        }
        requireFinite("flash_gap", flashGap);
        if (flashGap < 0.0f) {
            throw new IllegalArgumentException("light_animation.flash_gap must be >= 0");
        }
        double burstSpan = flashCount * (double) dutyCycle
                + (flashCount - 1) * ((double) flashGap / period);
        if (burstSpan > 1.0 + 1.0e-5) {
            throw new IllegalArgumentException(
                    "light_animation flash bursts must fit in one period: flash_count * duty_cycle * period"
                            + " + (flash_count - 1) * flash_gap <= period");
        }
        requireFinite("fade_in_time", fadeInTime);
        if (fadeInTime < 0.0f) {
            throw new IllegalArgumentException("light_animation.fade_in_time must be >= 0");
        }
        requireFinite("fade_out_time", fadeOutTime);
        if (fadeOutTime < 0.0f) {
            throw new IllegalArgumentException("light_animation.fade_out_time must be >= 0");
        }
    }

    /**
     * 求一盏持续点亮的灯在指定年龄处的亮度系数（含周期波形与点亮淡入，不含熄灭尾段）。
     *
     * @param ageSeconds 从本次点亮时刻起的连续秒数；负值按 {@code 0} 处理
     * @return {@code [0, 1]} 内的亮度倍率，乘在 {@code intensity} 上
     */
    public float activeFactor(double ageSeconds) {
        double age = Math.max(0.0, ageSeconds);
        double fadeIn = fadeInTime <= 0.0f ? 1.0 : smoothstep01(age / fadeInTime);
        return clamp01(periodicFactor(age) * fadeIn);
    }

    /**
     * 求熄灭尾段的亮度衰减倍率，乘在熄灭瞬间冻结的亮度系数上。
     *
     * @param secondsSinceDeactivation 从熄灭时刻起的连续秒数；负值按 {@code 0} 处理
     * @return 从 {@code 1} 平滑降到 {@code 0} 的倍率；{@code fadeOutTime} 为 {@code 0} 时返回 {@code 0}
     */
    public float fadeOutFactor(double secondsSinceDeactivation) {
        if (fadeOutTime <= 0.0f) return 0.0f;
        double elapsed = Math.max(0.0, secondsSinceDeactivation);
        return (float) (1.0 - smoothstep01(elapsed / fadeOutTime));
    }

    /**
     * 按模式求周期波形，不含淡入。常亮恒为 {@code 1}；平滑波形在 {@code u = 0} 处取波谷、
     * {@code u = 0.5} 处取波峰。方波从周期起点开始按
     * {@code i × (dutyCycle + flashGap / period)} 依次摆放 {@code flashCount} 个宽度为
     * {@code dutyCycle} 的亮段；亮段起点包含、终点不含，其余位置取波谷。
     *
     * @param ageSeconds 非负连续年龄（秒）
     * @return 周期波形的亮度系数
     */
    private double periodicFactor(double ageSeconds) {
        if (mode == Mode.STEADY) return 1.0;
        double cycles = ageSeconds / period + phase;
        double u = cycles - Math.floor(cycles);
        if (mode == Mode.PULSE) {
            double wave = 0.5 - 0.5 * Math.cos(Math.PI * 2.0 * u);
            wave = Math.clamp(wave, 0.0, 1.0);
            return minBrightness + (maxBrightness - minBrightness) * wave;
        }
        double gap = (double) flashGap / period;
        for (int i = 0; i < flashCount; i++) {
            double start = i * (dutyCycle + gap);
            if (u >= start && u < start + dutyCycle) {
                return maxBrightness;
            }
        }
        return minBrightness;
    }

    /**
     * 把归一化进度压到 {@code [0, 1]} 后套用三次平滑阶跃 {@code x²(3 - 2x)}。
     * 两端一阶导数为零，淡入淡出与波形衔接处没有拐点。
     *
     * @param progress 归一化进度
     * @return 平滑阶跃值
     */
    private static double smoothstep01(double progress) {
        double x = Math.clamp(progress, 0.0, 1.0);
        return x * x * (3.0 - 2.0 * x);
    }

    /**
     * 把浮点亮度倍率钳到合法闭区间。
     *
     * @param value 原始倍率
     * @return {@code [0, 1]} 内的值
     */
    private static float clamp01(double value) {
        return (float) Math.clamp(value, 0.0, 1.0);
    }

    /**
     * 拒绝 NaN 与无穷值，防止它们穿过比较运算进入渲染包络。
     *
     * @param name  字段名，用于异常消息
     * @param value 待检查的浮点值
     */
    private static void requireFinite(String name, float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("light_animation." + name + " must be finite");
        }
    }

    /**
     * 发光模式：常亮、平滑脉动（呼吸）或方波闪烁。
     */
    public enum Mode {
        /** 常亮：周期波形恒为 1。 */
        STEADY,
        /** 平滑脉动：升余弦在亮度上下限之间往返，周期起于波谷。 */
        PULSE,
        /** 方波闪烁：每个周期内发一组 {@code flash_count} 个亮脉冲，脉冲之间隔 {@code flash_gap} 秒。 */
        BLINK;

        /** 小写字符串模式名的编解码器；解码不区分大小写，编码统一为小写。 */
        public static final Codec<Mode> CODEC = Codec.STRING.xmap(
                value -> switch (value.toLowerCase(Locale.ROOT)) {
                    case "steady" -> STEADY;
                    case "pulse" -> PULSE;
                    case "blink" -> BLINK;
                    default -> throw new IllegalArgumentException("Unknown light animation mode: " + value);
                },
                value -> value.name().toLowerCase(Locale.ROOT)
        );
    }
}
