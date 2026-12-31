package io.github.sweetzonzi.machine_max.common.mech.control;

import com.mojang.serialization.Codec;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * GUI 交互元素抽象基类。<br>
 * 子类通过 {@link GuiActionType} dispatch 实现多态序列化。
 */
public abstract class AbstractGuiAction {

    /** 按钮显示文字 */
    public final String label;

    /** 输出频道名 */
    public final String channel;

    /** 目标功能引脚标识（如 "armed"、"detonate"、"power"），空字符串表示未指定 */
    public final String pin;

    /** 信号目标名列表，默认 ["global"] */
    public final List<String> targets;

    protected AbstractGuiAction(String label, String channel, List<String> targets) {
        this(label, channel, "", targets);
    }

    protected AbstractGuiAction(String label, String channel, String pin, List<String> targets) {
        this.label = label;
        String name = channel == null ? "" : channel;
        int mark = name.indexOf('#');
        boolean shorthand = mark > 0 && mark < name.length() - 1 && (pin == null || pin.isEmpty());
        this.channel = shorthand ? name.substring(0, mark) : name;
        this.pin = shorthand ? name.substring(mark + 1) : pin == null ? "" : pin;
        this.targets = (targets != null && !targets.isEmpty()) ? List.copyOf(targets) : List.of("global");
    }

    /** 客户端座位实例的请求序号，独立于预设、存档与动作配置。 */
    private int latestRequest;

    /**
     * 客户端主线程为一次设备操作分配序号。切组时保留同一动作实例。
     *
     * @return 本动作的正序号，单向脉冲返回 0
     */
    public final int beginRequest() {
        if (type() == GuiActionType.PULSE) return 0;
        latestRequest = latestRequest == Integer.MAX_VALUE ? 1 : latestRequest + 1;
        return latestRequest;
    }

    /**
     * 客户端主线程接收目标值。快速连点时只采纳最近一次请求的回执，换乘快照建立本次基线。
     *
     * @param request 请求序号，0 表示接管座位时的快照
     * @param value 开关的 0 或 1，或以滑条实际量程表示的读数
     */
    public final void acceptTarget(int request, float value) {
        if (request != 0 && request != latestRequest) return;
        latestRequest = request;
        if (this instanceof GuiToggleAction toggle) toggle.setActive(value == 1f);
        if (this instanceof GuiSliderAction slider) slider.setValue(value);
    }

    /**
     * 主线程读取座位持有的设备目标，供接管时投递信号和构造网络快照。
     *
     * @return 开关为 0 或 1，滑条为实际量程内的值，脉冲没有持有状态，返回 0
     */
    public final float targetValue() {
        if (this instanceof GuiToggleAction toggle) return toggle.isActive() ? 1f : 0f;
        if (this instanceof GuiSliderAction slider) return slider.getValue();
        return 0f;
    }

    /** 交互元素类型 */
    @NotNull public abstract GuiActionType type();

    /** 无状态的瞬时动作可共享。带运行态的动作须从预设复制初值。 */
    public AbstractGuiAction instantiate() { return this; }

    public static final Codec<AbstractGuiAction> CODEC = GuiActionType.CODEC.<AbstractGuiAction>dispatch(
            AbstractGuiAction::type,
            type -> switch (type) {
                case TOGGLE -> GuiToggleAction.MAP_CODEC;
                case PULSE  -> GuiPulseAction.MAP_CODEC;
                case SLIDER -> GuiSliderAction.MAP_CODEC;
            }
    ).validate(a -> ControlBinding.validate(a, a.channel, a.pin, a.targets,
            a instanceof GuiPulseAction, a instanceof GuiSliderAction));

    public static final StreamCodec<ByteBuf, AbstractGuiAction> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull AbstractGuiAction decode(ByteBuf buf) {
            GuiActionType type = GuiActionType.STREAM_CODEC.decode(buf);
            return switch (type) {
                case TOGGLE -> GuiToggleAction.STREAM_CODEC.decode(buf);
                case PULSE  -> GuiPulseAction.STREAM_CODEC.decode(buf);
                case SLIDER -> GuiSliderAction.STREAM_CODEC.decode(buf);
            };
        }

        @Override
        public void encode(ByteBuf buf, @NotNull AbstractGuiAction value) {
            GuiActionType.STREAM_CODEC.encode(buf, value.type());
            switch (value) {
                case GuiToggleAction a -> GuiToggleAction.STREAM_CODEC.encode(buf, a);
                case GuiPulseAction  a -> GuiPulseAction.STREAM_CODEC.encode(buf, a);
                case GuiSliderAction a -> GuiSliderAction.STREAM_CODEC.encode(buf, a);
                default -> throw new IllegalArgumentException("Unknown AbstractGuiAction type: " + value.getClass());
            }
        }
    };

    /** 网络传输用的 targets codec */
    static final StreamCodec<ByteBuf, List<String>> TARGETS_STREAM_CODEC = new StreamCodec<>() {
        @Override
        public List<String> decode(ByteBuf buf) {
            int size = ByteBufCodecs.VAR_INT.decode(buf);
            List<String> list = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                list.add(ByteBufCodecs.STRING_UTF8.decode(buf));
            }
            return list;
        }

        @Override
        public void encode(ByteBuf buf, List<String> list) {
            ByteBufCodecs.VAR_INT.encode(buf, list.size());
            for (String s : list) {
                ByteBufCodecs.STRING_UTF8.encode(buf, s);
            }
        }
    };
}
