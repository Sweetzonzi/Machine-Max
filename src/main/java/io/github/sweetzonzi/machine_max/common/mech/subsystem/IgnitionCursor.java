package io.github.sweetzonzi.machine_max.common.mech.subsystem;

/**
 * 单台设备在客户端主线程上的点火消费进度。只由全量快照建立跟踪资格。
 * 同批次内先消费事件再推进到末值，跨批次无需等待物理表现落地。
 */
final class IgnitionCursor {
    private long seen = -1;

    /** @return 当前安装实例已接到全量基线且事件未消费时为真。 */
    boolean accept(long sequence) {
        if (seen < 0 || sequence <= seen) return false;
        seen = sequence;
        return true;
    }

    void merge(long sequence, boolean full) {
        if (full) seen = sequence;
        else if (seen >= 0) seen = Math.max(seen, sequence);
    }

    void reset() {
        seen = -1;
    }
}
