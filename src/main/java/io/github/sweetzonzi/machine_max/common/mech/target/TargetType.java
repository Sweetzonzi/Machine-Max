package io.github.sweetzonzi.machine_max.common.mech.target;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * 一种目标的身份编码与本地解析规则。
 * 每个类型只编码自身身份所需的数据，不编码整个目标对象。
 *
 * @param <T> 此类型所描述的目标接口
 */
public abstract class TargetType<T extends Target> {
    private final ResourceLocation id;
    private final Class<T> targetClass;

    protected TargetType(ResourceLocation id, Class<T> targetClass) {
        this.id = Objects.requireNonNull(id, "id");
        this.targetClass = Objects.requireNonNull(targetClass, "targetClass");
    }

    /** 此目标类型在两端注册表中的稳定资源 ID。 */
    public final ResourceLocation id() {
        return id;
    }

    /** 此类型接受的目标接口，用于编码前检查类型与对象是否匹配。 */
    public final Class<T> targetClass() {
        return targetClass;
    }

    /** 将目标身份写入网络缓冲区。 */
    public abstract void writeIdentity(RegistryFriendlyByteBuf buffer, T target);

    /** 读取身份并在接收端的本地 Level 中解析，目标不存在时返回 {@code null}。 */
    @Nullable
    public abstract T readAndResolve(RegistryFriendlyByteBuf buffer, Level level);
}
