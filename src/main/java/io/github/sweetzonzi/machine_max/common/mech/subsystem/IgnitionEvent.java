package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import net.minecraft.network.FriendlyByteBuf;

/**
 * 一次获准点火的瞬时样本。网络线程只处理数值，客户端主线程按装配体、安装位和序号消费。
 *
 * @param subPartId 本次跟踪使用的子零件运行时 ID
 * @param subsystemIndex 子零件内的安装序号
 * @param sequence 设备已接受点火次数
 * @param impulse 起步冲量，N·s
 * @param thrust 首段推力，N
 */
public record IgnitionEvent(int subPartId, int subsystemIndex, long sequence, float impulse, float thrust) {
    /** 两个 VarInt、一个 VarLong 和两个 float。 */
    public static final int MIN_BYTES = 11;

    public IgnitionEvent {
        if (subPartId < 0 || subsystemIndex < 0 || sequence <= 0 || !Float.isFinite(impulse) || !Float.isFinite(thrust)
                || impulse < 0 || thrust < 0 || impulse == 0 && thrust == 0) {
            throw new IllegalArgumentException("无效推进器点火事件");
        }
    }

    /** 网络线程按协议字段顺序写出，事件本身不可变。 */
    public void write(FriendlyByteBuf buffer) {
        buffer.writeVarInt(subPartId);
        buffer.writeVarInt(subsystemIndex);
        buffer.writeVarLong(sequence);
        buffer.writeFloat(impulse);
        buffer.writeFloat(thrust);
    }

    /** @return 网络线程读取并验证的一条点火事件。 */
    public static IgnitionEvent read(FriendlyByteBuf buffer) {
        return new IgnitionEvent(buffer.readVarInt(), buffer.readVarInt(), buffer.readVarLong(),
                buffer.readFloat(), buffer.readFloat());
    }
}
