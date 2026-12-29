package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.TrackDriverSubsystem;

/**
 * 履带驱动控制信号。
 *
 * <p>走 {@code track_control} 频道，由控制器逐个发送给 {@link TrackDriverSubsystem}。</p>
 *
 * @param brakeControl     服务制动 0~1，乘以驱动的 {@code max_brake_torque}
 * @param handBrakeControl 驻车制动 0~1，乘以驱动的 {@code max_hand_brake_torque}
 * @param clutchEngaged 转向离合接合时由动力图传递驱动扭矩，分离时仅保留独立制动
 */
public record TrackControlSignal(float brakeControl, float handBrakeControl, boolean clutchEngaged) {
    public TrackControlSignal {
        brakeControl = Float.isFinite(brakeControl) ? Math.clamp(brakeControl, 0f, 1f) : 0f;
        handBrakeControl = Float.isFinite(handBrakeControl) ? Math.clamp(handBrakeControl, 0f, 1f) : 0f;
    }
}
