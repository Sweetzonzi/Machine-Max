package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 全仓内置 {@link SignalPin} 规范常量与按名查表。
 */
public final class SignalPins {
    private static final Map<String, SignalPin<?>> REGISTRY = new LinkedHashMap<>();

    // ===== 总线内置引脚 =====
    /** 向 {@code local} / {@code global} 总线写入 MoLang 共享存储（不广播给业务子系统）。 */
    public static final SignalPin<Object> STORAGE = register(
            new SignalPin<>("storage", Object.class, SignalLane.VALUE, false));
    /** 向 {@code local} / {@code global} 总线触发部件或装配体动画状态机事件。 */
    public static final SignalPin<Void> ANIM_EVENT = register(
            new SignalPin<>("anim_event", Void.class, SignalLane.EVENT, false));

    // ===== 弹头 =====
    /** 弹头布尔保险：{@code true} 解保险、{@code false} 上保险。 */
    public static final SignalPin<Boolean> ARMED = register(
            new SignalPin<>("armed", Boolean.class, SignalLane.VALUE, true));
    /** 弹头手动触发引信事件（仅在解保险时锁存）。 */
    public static final SignalPin<Void> DETONATE = register(
            new SignalPin<>("detonate", Void.class, SignalLane.EVENT, true));

    // ===== 地面车控 =====
    /** 地面载具移动输入，裁决车控唯一归属者。 */
    public static final SignalPin<MoveInputSignal> MOVE = register(
            new SignalPin<>("move", MoveInputSignal.class, SignalLane.VALUE, false));
    /** 离合按住（{@code true} 踩下离合分离动力、{@code false} 松开离合接合动力）。 */
    public static final SignalPin<Boolean> CLUTCH = register(
            new SignalPin<>("clutch", Boolean.class, SignalLane.VALUE, true));
    /** 手刹按住（{@code true} 拉住手刹、{@code false} 松开手刹）。 */
    public static final SignalPin<Boolean> HAND_BRAKE = register(
            new SignalPin<>("hand_brake", Boolean.class, SignalLane.VALUE, true));
    /** 驻车手刹切换事件。 */
    public static final SignalPin<Void> TOGGLE_HAND_BRAKE = register(
            new SignalPin<>("toggle_hand_brake", Void.class, SignalLane.EVENT, true));
    /** 手动升挡事件。 */
    public static final SignalPin<Void> SHIFT_UP = register(
            new SignalPin<>("shift_up", Void.class, SignalLane.EVENT, true));
    /** 手动降挡事件。 */
    public static final SignalPin<Void> SHIFT_DOWN = register(
            new SignalPin<>("shift_down", Void.class, SignalLane.EVENT, true));
    /** 引擎启停切换事件。 */
    public static final SignalPin<Void> TOGGLE_ENGINE = register(
            new SignalPin<>("toggle_engine", Void.class, SignalLane.EVENT, true));

    // ===== 动力链与底盘执行器 =====
    /** 动力源油门开度。 */
    public static final SignalPin<Float> THROTTLE = register(
            new SignalPin<>("throttle", Float.class, SignalLane.VALUE, false));
    /** 推进器的一次点火请求。可绑定玩家按键，发送方不负责施力。 */
    public static final SignalPin<Void> IGNITE = register(
            new SignalPin<>("ignite", Void.class, SignalLane.EVENT, true));
    /** 车轮驱动与转向控制。 */
    public static final SignalPin<WheelControlSignal> WHEEL_CONTROL = register(
            new SignalPin<>("wheel_control", WheelControlSignal.class, SignalLane.VALUE, false));
    /** 履带牵引、制动与离合控制。 */
    public static final SignalPin<TrackControlSignal> TRACK_CONTROL = register(
            new SignalPin<>("track_control", TrackControlSignal.class, SignalLane.VALUE, false));
    /** 手动差速锁开关。 */
    public static final SignalPin<Boolean> DIFF_LOCK = register(
            new SignalPin<>("diff_lock", Boolean.class, SignalLane.VALUE, true));

    // ===== 武器与观瞄 =====
    /** 武器控制器主存在输入：瞄准、锁定目标与扳机。 */
    public static final SignalPin<AimInputSignal> AIM_FIRE = register(
            new SignalPin<>("aim_fire", AimInputSignal.class, SignalLane.VALUE, false));
    /** 武器控制器切弹种事件。 */
    public static final SignalPin<KeyInputMapping> AMMO_SELECT = register(
            new SignalPin<>("ammo_select", KeyInputMapping.class, SignalLane.EVENT, true));
    /** 炮塔驱动伺服目标角。 */
    public static final SignalPin<RotationSignal> TARGET_ROTATION = register(
            new SignalPin<>("target_rotation", RotationSignal.class, SignalLane.VALUE, false));
    /** 发射器火控瞄准与射击命令。 */
    public static final SignalPin<LauncherSubsystem.FireCommand> FIRE_COMMAND = register(
            new SignalPin<>("fire_command", LauncherSubsystem.FireCommand.class, SignalLane.VALUE, false));
    /** 观瞄摄像机目标跟踪点（{@code Vec3} 或 {@code AimInputSignal}）。 */
    public static final SignalPin<Object> TRACKING_TARGET = register(
            new SignalPin<>("tracking_target", Object.class, SignalLane.VALUE, false));

    // ===== 辅助设备 =====
    /** 灯光电源开关。 */
    public static final SignalPin<Boolean> POWER = register(
            new SignalPin<>("power", Boolean.class, SignalLane.VALUE, true));
    /** 灯光相对亮度，0 表示全暗，1 表示最大亮度。 */
    public static final SignalPin<Float> BRIGHTNESS = register(
            new SignalPin<>("brightness", Float.class, SignalLane.VALUE, true));

    /** 双流箱行驶轴保持请求。 */
    public static final SignalPin<Boolean> DRIVE_HOLD = register(
            new SignalPin<>("drive_hold", Boolean.class, SignalLane.VALUE, true));
    /** 双流箱转向轴保持请求。 */
    public static final SignalPin<Boolean> STEERING_HOLD = register(
            new SignalPin<>("steering_hold", Boolean.class, SignalLane.VALUE, true));

    private static final Map<String, SignalPin<?>> VIEW = Collections.unmodifiableMap(REGISTRY);

    /** 内容解码时校验裸频道、输入槽和信号路由目标。 */
    public static final com.mojang.serialization.Codec<String> PLAIN =
            com.mojang.serialization.Codec.STRING.validate(s -> s.contains("#")
                    ? com.mojang.serialization.DataResult.error(() -> "Expected plain signal address or channel: " + s)
                    : com.mojang.serialization.DataResult.success(s));

    private SignalPins() {
    }

    private static <T> SignalPin<T> register(SignalPin<T> pin) {
        if (REGISTRY.putIfAbsent(pin.id(), pin) != null) {
            throw new IllegalStateException("Duplicate SignalPin id: " + pin.id());
        }
        return pin;
    }

    /** 按稳定标识查询内置引脚；空串或未知标识返回 {@code null}。 */
    @Nullable
    public static SignalPin<?> byId(@Nullable String id) {
        return id == null || id.isEmpty() ? null : VIEW.get(id);
    }

    /** 返回全部内置引脚的只读映射。 */
    public static Map<String, SignalPin<?>> all() {
        return VIEW;
    }
}
