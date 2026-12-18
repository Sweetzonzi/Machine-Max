package io.github.sweetzonzi.machine_max.common.mech.target;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * 可通过注册的目标类型编码、并在本端世界解析的目标身份。
 * 各目标类型以自己的不可变身份记录实现此接口，身份值本身同时承担统一同步值的角色。
 */
public interface TargetIdentity {
    /** 按同步注册表类型编号分派到目标专属身份编解码器。 */
    StreamCodec<RegistryFriendlyByteBuf, TargetIdentity> STREAM_CODEC =
            StreamCodec.of(TargetTypes::writeIdentity, TargetTypes::readIdentity);

    /** 从运行时目标提取对应目标类型的不可变身份记录。 */
    static TargetIdentity of(Target target) {
        return TargetTypes.identityOf(target);
    }

    /** 返回负责编码和解析此身份的目标类型。 */
    TargetType<?, ? extends TargetIdentity> type();

    /** 在指定本端世界解析身份；目标当前不可用或已移除时返回 {@code null}。 */
    @Nullable
    default Target resolve(Level level) {
        return type().resolveIdentity(level, this);
    }
}
