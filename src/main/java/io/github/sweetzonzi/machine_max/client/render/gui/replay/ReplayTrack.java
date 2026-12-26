package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 客户端单线程的刚体采样环。每 tick 一帧，读端最多落后 9 tick。
 * 首帧前固定位姿且不预告损伤，停止采样后固定末帧。四元数沿短弧插值，耐久按整帧读取。
 */
final class ReplayTrack {
    static final int SIZE = 16;
    private final Vector3f[] positions = new Vector3f[SIZE];
    private final Quaternionf[] rotations = new Quaternionf[SIZE];
    private final byte[] health = new byte[SIZE];
    private int first = Integer.MAX_VALUE;
    private int last = Integer.MIN_VALUE;
    final Vector3f position = new Vector3f();
    final Quaternionf rotation = new Quaternionf();
    int healthByte = 255;

    /**
     * 客户端 tick 末写入同步数据。短时缺帧用最后可见姿态补齐。
     *
     * @param tick 本地采样时刻
     * @param point 相对场景原点的位置
     * @param orientation 世界朝向，方法内复制
     * @param durability 轮廓着色用的同步耐久字节，范围 0 到 255
     */
    void put(int tick, Vector3f point, Quaternionf orientation, int durability) {
        if (tick < last || !point.isFinite() || !orientation.isFinite() || orientation.lengthSquared() < 1e-8f) return;
        if (last == Integer.MIN_VALUE) first = tick;
        for (int t = Math.max(first, Math.max(last + 1, tick - SIZE + 1)); t < tick; ++t) {
            int previous = last & (SIZE - 1);
            store(t, positions[previous], rotations[previous], health[previous]);
        }
        store(tick, point, orientation, (byte) durability);
        first = Math.max(first, tick - SIZE + 1);
        last = tick;
    }

    /**
     * 客户端主线程按环下标复用向量。
     *
     * @param tick 本地采样时刻
     * @param point 场景位置
     * @param orientation 世界朝向
     * @param durability 与本帧位姿对应的耐久字节
     */
    private void store(int tick, Vector3f point, Quaternionf orientation, byte durability) {
        int i = tick & (SIZE - 1);
        if (positions[i] == null) {
            positions[i] = new Vector3f();
            rotations[i] = new Quaternionf();
        }
        positions[i].set(point);
        rotations[i].set(orientation).normalize();
        health[i] = durability;
    }

    /**
     * 渲染线程将插值结果留在本轨道的工作向量中。
     *
     * @param time 播放时刻，单位为 tick
     */
    void sample(float time) {
        if (last == Integer.MIN_VALUE) return;
        float frame = Math.clamp(time, first, last);
        int t = (int) Math.floor(frame);
        int i = t & (SIZE - 1), j = Math.min(t + 1, last) & (SIZE - 1);
        position.set(positions[i]).lerp(positions[j], frame - t);
        rotation.set(rotations[i]).slerp(rotations[j], frame - t);
        healthByte = time < first ? 255 : Byte.toUnsignedInt(health[i]);
    }
}
