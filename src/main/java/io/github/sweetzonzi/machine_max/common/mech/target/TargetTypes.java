package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 目标类型注册表与双端身份编解码入口。
 * 注册表只保存类型规则，不保存目标实例；目标对象仍由实体系统和 {@link ObjectManager} 管理。
 */
public final class TargetTypes {
    private static final Map<ResourceLocation, TargetType<?>> TYPES = new ConcurrentHashMap<>();

    public static final TargetType<EntityTarget> ENTITY = register(new TargetType<>(id("entity"), EntityTarget.class) {
        @Override
        public void writeIdentity(RegistryFriendlyByteBuf buffer, EntityTarget target) {
            buffer.writeVarInt(target.entity().getId());
        }

        @Override
        @Nullable
        public EntityTarget readAndResolve(RegistryFriendlyByteBuf buffer, Level level) {
            Entity entity = level.getEntity(buffer.readVarInt());
            return entity instanceof EntityTarget target ? target : null;
        }
    });

    public static final TargetType<VehicleCore> VEHICLE = register(new TargetType<>(id("vehicle"), VehicleCore.class) {
        @Override
        public void writeIdentity(RegistryFriendlyByteBuf buffer, VehicleCore target) {
            buffer.writeUUID(target.getAssemblyId());
        }

        @Override
        @Nullable
        public VehicleCore readAndResolve(RegistryFriendlyByteBuf buffer, Level level) {
            return ObjectManager.getVehicle(level, buffer.readUUID());
        }
    });

    public static final TargetType<HitBox> HIT_BOX = register(new TargetType<>(id("hit_box"), HitBox.class) {
        @Override
        public void writeIdentity(RegistryFriendlyByteBuf buffer, HitBox target) {
            buffer.writeVarInt(target.getSubPart().getId());
            buffer.writeUtf(target.getHitBoxKey(), 256);
        }

        @Override
        @Nullable
        public HitBox readAndResolve(RegistryFriendlyByteBuf buffer, Level level) {
            int subPartId = buffer.readVarInt();
            String hitBoxKey = buffer.readUtf(256);
            DestroyableObject object = ObjectManager.getDestroyableObject(level, subPartId);
            return object instanceof SubPart subPart ? subPart.hitBoxes.get(hitBoxKey) : null;
        }
    });

    private TargetTypes() {
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("machine_max", path);
    }

    /** 注册目标类型；相同 ID 不允许被覆盖。应在世界开始收发目标身份前完成注册。 */
    public static synchronized <T extends Target> TargetType<T> register(TargetType<T> type) {
        Objects.requireNonNull(type, "type");
        TargetType<?> existing = TYPES.putIfAbsent(type.id(), type);
        if (existing != null) {
            throw new IllegalArgumentException("重复的目标类型 ID " + type.id());
        }
        return type;
    }

    /** 查找已登记的目标类型，未登记时返回 {@code null}。 */
    @Nullable
    public static TargetType<?> get(ResourceLocation id) {
        return TYPES.get(id);
    }

    /** 写入类型资源 ID，再由对应类型写入其身份字段。目标类型必须已在双方注册。 */
    public static void write(RegistryFriendlyByteBuf buffer, Target target) {
        Objects.requireNonNull(buffer, "buffer");
        Objects.requireNonNull(target, "target");
        TargetType<?> type = Objects.requireNonNull(target.type(), "target.type");
        if (TYPES.get(type.id()) != type) {
            throw new IllegalArgumentException("目标类型尚未注册或注册实例不一致 " + type.id());
        }
        buffer.writeResourceLocation(type.id());
        writeIdentity(type, buffer, target);
    }

    private static <T extends Target> void writeIdentity(TargetType<T> type, RegistryFriendlyByteBuf buffer,
            Target target) {
        if (!type.targetClass().isInstance(target)) {
            throw new IllegalArgumentException("目标类型 " + type.id() + " 与实例 "
                    + target.getClass().getName() + " 不匹配");
        }
        type.writeIdentity(buffer, type.targetClass().cast(target));
    }

    /** 按类型资源 ID 分派读取器，并在本端 Level 立即解析目标。 */
    @Nullable
    public static Target read(RegistryFriendlyByteBuf buffer, Level level) {
        Objects.requireNonNull(buffer, "buffer");
        Objects.requireNonNull(level, "level");
        ResourceLocation id = buffer.readResourceLocation();
        TargetType<?> type = TYPES.get(id);
        if (type == null) throw new DecoderException("未知目标类型 " + id);
        return readIdentity(type, buffer, level);
    }

    private static <T extends Target> T readIdentity(TargetType<T> type, RegistryFriendlyByteBuf buffer, Level level) {
        return type.readAndResolve(buffer, level);
    }
}
