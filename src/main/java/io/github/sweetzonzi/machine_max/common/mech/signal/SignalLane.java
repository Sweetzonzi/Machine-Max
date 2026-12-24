package io.github.sweetzonzi.machine_max.common.mech.signal;

/**
 * 信号引脚的车道类型。
 * <ul>
 *   <li>{@link #VALUE}：有状态值车道，按 {@code (channel, pinId, sender)} 槽位保存最新值，释放时写入 {@link EmptySignal#INSTANCE}。</li>
 *   <li>{@link #EVENT}：无状态事件车道，经 {@code EventDispatch} 即时投递，不写输入槽也不写存储表。</li>
 * </ul>
 */
public enum SignalLane {
    VALUE,
    EVENT
}
