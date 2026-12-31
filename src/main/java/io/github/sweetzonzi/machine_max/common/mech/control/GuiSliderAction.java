package io.github.sweetzonzi.machine_max.common.mech.control;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * 滑动条 —— 连续值输出，运行时当前值持久化保存。<br>
 * 输出值为 currentValue（受 min/max/step 约束）。
 */
public class GuiSliderAction extends AbstractGuiAction {

    private float currentValue;

    /** 下限 */
    public final float min;

    /** 上限 */
    public final float max;

    /** 步进精度，0 表示连续 */
    public final float step;

    public GuiSliderAction(String label, String channel, List<String> targets,
                           float min, float max, float step, float currentValue) {
        this(label, channel, "", targets, min, max, step, currentValue);
    }

    /**
     * 资源加载线程或主线程按量程创建滑条，初值与拖拽目标共用同一步进。
     *
     * @param label 显示标签
     * @param channel 信号频道
     * @param pin 值引脚
     * @param targets 投递目标
     * @param min 量程下限
     * @param max 量程上限
     * @param step 实际单位的步进，0 表示连续
     * @param currentValue 实际单位的初值
     */
    public GuiSliderAction(String label, String channel, String pin, List<String> targets,
                           float min, float max, float step, float currentValue) {
        super(label, channel, pin, targets);
        this.min = min;
        this.max = max;
        this.step = step;
        this.currentValue = clampValue(currentValue);
    }

    @NotNull @Override public GuiActionType type() { return GuiActionType.SLIDER; }

    @Override
    public GuiSliderAction instantiate() {
        return new GuiSliderAction(label, channel, pin, targets, min, max, step, currentValue);
    }

    public float getValue() { return currentValue; }

    /**
     * 主线程按量程下限对齐步进，两个端点均可达。
     *
     * @param value 以滑条实际单位表示的有限目标值
     */
    public void setValue(float value) {
        currentValue = clampValue(value);
    }

    /**
     * 资源加载线程或主线程计算初值、拖拽预览与服务端接收时的实际目标。
     *
     * @param value 滑条实际单位的有限目标值
     * @return 量程内对齐步进的值，连续滑条只限制范围
     */
    public final float clampValue(float value) {
        if (value <= min || value >= max || step <= 0f) return Math.clamp(value, min, max);
        return Math.clamp(min + Math.round(((double) value - min) / step) * step, min, max);
    }

    public static final MapCodec<GuiSliderAction> MAP_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Codec.STRING.fieldOf("label").forGetter(a -> a.label),
            Codec.STRING.fieldOf("channel").forGetter(a -> a.channel),
            ControlBinding.PIN.forGetter(a -> a.pin),
            Codec.STRING.listOf().optionalFieldOf("targets", List.of("global")).forGetter(a -> a.targets),
            Codec.FLOAT.fieldOf("min").forGetter(a -> a.min),
            Codec.FLOAT.fieldOf("max").forGetter(a -> a.max),
            Codec.FLOAT.optionalFieldOf("step", 0f).forGetter(a -> a.step),
            Codec.FLOAT.optionalFieldOf("value", 0f).forGetter(a -> a.currentValue)
    ).apply(instance, GuiSliderAction::new));

    public static final StreamCodec<ByteBuf, GuiSliderAction> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull GuiSliderAction decode(ByteBuf buf) {
            String label = ByteBufCodecs.STRING_UTF8.decode(buf);
            String channel = ByteBufCodecs.STRING_UTF8.decode(buf);
            String pin = ByteBufCodecs.STRING_UTF8.decode(buf);
            List<String> targets = TARGETS_STREAM_CODEC.decode(buf);
            float min = buf.readFloat();
            float max = buf.readFloat();
            float step = buf.readFloat();
            float value = buf.readFloat();
            return new GuiSliderAction(label, channel, pin, targets, min, max, step, value);
        }

        @Override
        public void encode(ByteBuf buf, @NotNull GuiSliderAction a) {
            ByteBufCodecs.STRING_UTF8.encode(buf, a.label);
            ByteBufCodecs.STRING_UTF8.encode(buf, a.channel);
            ByteBufCodecs.STRING_UTF8.encode(buf, a.pin);
            TARGETS_STREAM_CODEC.encode(buf, a.targets);
            buf.writeFloat(a.min);
            buf.writeFloat(a.max);
            buf.writeFloat(a.step);
            buf.writeFloat(a.currentValue);
        }
    };
}
