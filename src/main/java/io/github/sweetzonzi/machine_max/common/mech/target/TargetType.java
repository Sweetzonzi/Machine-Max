package io.github.sweetzonzi.machine_max.common.mech.target;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * 一种目标的身份编码与本地解析规则。
 * 身份值只保存定位目标所需的数据，不持有目标对象，也不包含可变的传感器状态。
 *
 * @param <T> 此类型描述的目标接口
 * @param <I> 此类型使用的不可变身份值
 */
public abstract class TargetType<T extends Target, I extends TargetIdentity> {
    private final ResourceLocation id;
    private final Class<T> targetClass;
    private final StreamCodec<RegistryFriendlyByteBuf, I> identityCodec;

    protected TargetType(ResourceLocation id, Class<T> targetClass,
            StreamCodec<RegistryFriendlyByteBuf, I> identityCodec) {
        this.id = Objects.requireNonNull(id, "id");
        this.targetClass = Objects.requireNonNull(targetClass, "targetClass");
        this.identityCodec = Objects.requireNonNull(identityCodec, "identityCodec");
    }

    /** 返回此目标类型在注册表中的稳定资源 ID。 */
    public final ResourceLocation id() {
        return id;
    }

    /** 返回此类型接受的目标接口。 */
    public final Class<T> targetClass() {
        return targetClass;
    }

    /** 返回此类型专属的身份值网络编解码器。 */
    public final StreamCodec<RegistryFriendlyByteBuf, I> identityCodec() {
        return identityCodec;
    }

    /** 从运行时目标提取可跨网络传输的身份值。 */
    public abstract I identityOf(T target);

    /** 在本端世界中解析身份值；目标当前不可用时返回 {@code null}。 */
    @Nullable
    public abstract T resolve(Level level, I identity);

    /** 编码本类型的身份值；调用方按身份声明的类型分派到本实例。 */
    @SuppressWarnings("unchecked")
    final void encodeIdentity(RegistryFriendlyByteBuf buffer, TargetIdentity identity) {
        identityCodec.encode(buffer, (I) identity);
    }

    /** 从网络缓冲区读取本类型的身份值。 */
    final TargetIdentity decodeIdentity(RegistryFriendlyByteBuf buffer) {
        return identityCodec.decode(buffer);
    }

    /** 解析身份容器中的本类型身份值；调用方按身份声明的类型分派到本实例。 */
    @Nullable
    @SuppressWarnings("unchecked")
    final Target resolveIdentity(Level level, TargetIdentity identity) {
        return resolve(level, (I) identity);
    }
}
