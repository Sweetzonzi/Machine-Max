package io.github.sweetzonzi.machine_max.common.mech.control;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalLane;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;
import java.util.List;

/**
 * 按键绑定，定义从玩家按键事件到 {@code (channel, pin)} 信号输出的映射。<br>
 * TOGGLE 模式的运行时状态保存在自身。
 */
public class ControlBinding {

    /** 逻辑按键名，如 "mouse_left"、"key.r"、"gamepad.button_a" */
    public final String trigger;

    /** 动作类型，决定信号产出 */
    public final BindingAction action;

    /** 输出频道名，信号将被发送到此频道 */
    public final String channel;

    /** 目标功能引脚标识（如 "armed"、"detonate"、"power"），空字符串表示未指定 */
    public final String pin;

    /** 信号目标名列表，默认 ["global"] 走总线广播；可指定具体接收者走路由 */
    public final List<String> targets;

    /** TOGGLE 模式下的运行时状态，持久化保存 */
    private boolean toggleState = false;

    public ControlBinding(String trigger, BindingAction action, String channel, List<String> targets) {
        this(trigger, action, channel, "", targets);
    }

    public ControlBinding(String trigger, BindingAction action, String channel, String pin, List<String> targets) {
        this.trigger = trigger;
        this.action = action != null ? action : BindingAction.PRESS;
        String name = channel == null ? "" : channel;
        int mark = name.indexOf('#');
        boolean shorthand = mark > 0 && mark < name.length() - 1 && (pin == null || pin.isEmpty());
        this.channel = shorthand ? name.substring(0, mark) : name;
        this.pin = shorthand ? name.substring(mark + 1) : pin == null ? "" : pin;
        this.targets = (targets != null && !targets.isEmpty()) ? List.copyOf(targets) : List.of("global");
    }

    /** 获取 TOGGLE 的当前状态 */
    public boolean getToggleState() {
        return toggleState;
    }

    /** 翻转 TOGGLE 状态并返回新值 */
    public boolean flipToggleState() {
        this.toggleState = !this.toggleState;
        return this.toggleState;
    }

    /** 强行设置 TOGGLE 状态 */
    public void setToggleState(boolean state) {
        this.toggleState = state;
    }

    // 省略字段时可从频道后缀取得引脚。显式空字符串须在构造动作前报错。
    static final MapCodec<String> PIN = Codec.STRING.validate(pin -> pin.isBlank()
            ? DataResult.error(() -> "Expected a non-empty pin") : DataResult.success(pin))
            .optionalFieldOf("pin", "");

    public static final Codec<ControlBinding> CODEC = RecordCodecBuilder.<ControlBinding>create(instance -> instance.group(
            Codec.STRING.fieldOf("trigger").forGetter(b -> b.trigger),
            BindingAction.CODEC.fieldOf("action").forGetter(b -> b.action),
            Codec.STRING.fieldOf("channel").forGetter(b -> b.channel),
            PIN.forGetter(b -> b.pin),
            Codec.STRING.listOf().optionalFieldOf("targets", List.of("global")).forGetter(b -> b.targets)
    ).apply(instance, ControlBinding::new)).validate(a ->
            validate(a, a.channel, a.pin, a.targets, a.action == BindingAction.PRESS, false));

    /**
     * 资源加载线程校验动作，独立编解码允许未绑定项。
     * @param action 动作
     * @param channel 裸频道
     * @param pin 引脚标识
     * @param targets 接收地址
     * @param pulse 是否发空载事件
     * @param slider 是否只发浮点值
     * @return 动作或错误原因
     */
    static <T> DataResult<T> validate(T action, String channel, String pin, List<String> targets,
                                      boolean pulse, boolean slider) {
        if (channel.isBlank() || channel.contains("#") || targets.stream().anyMatch(t -> t.contains("#")))
            return DataResult.error(() -> "Expected channel#pin or channel and pin, plain targets: " + channel);
        if (pin.isEmpty()) return DataResult.success(action);
        var p = SignalPins.byId(pin);
        if (p == null || !(pulse ? p.lane() == SignalLane.EVENT && p.acceptsValue(null)
                : p.lane() == SignalLane.VALUE && (p.valueType() == Float.class || !slider && p.valueType() == Boolean.class)))
            return DataResult.error(() -> "Unknown or incompatible signal pin: " + channel + "#" + pin);
        return DataResult.success(action);
    }

    private static final StreamCodec<ByteBuf, List<String>> TARGETS_STREAM_CODEC = new StreamCodec<>() {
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

    public static final StreamCodec<ByteBuf, ControlBinding> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, b -> b.trigger,
            BindingAction.STREAM_CODEC, b -> b.action,
            ByteBufCodecs.STRING_UTF8, b -> b.channel,
            ByteBufCodecs.STRING_UTF8, b -> b.pin,
            TARGETS_STREAM_CODEC, b -> b.targets,
            ByteBufCodecs.BOOL, b -> b.toggleState,
            (trigger, action, channel, pin, targets, toggleState) -> {
                ControlBinding binding = new ControlBinding(trigger, action, channel, pin, targets);
                binding.toggleState = toggleState;
                return binding;
            }
    );
}
