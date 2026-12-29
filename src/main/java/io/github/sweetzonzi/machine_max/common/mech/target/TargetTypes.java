package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.registry.MMDataRegistries;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.registries.RegisterEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 目标类型注册表与双端身份编解码入口。
 * 类型编号由同步注册表分配，身份字段由各 {@link TargetType} 自己的 StreamCodec 负责。
 */
public final class TargetTypes {
    public static final TargetType<PositionTarget, PositionTarget> POSITION = new TargetType<>(
            id("position"), PositionTarget.class, StreamCodec.of(
                    (buffer, point) -> buffer.writeVec3(point.position()),
                    buffer -> {
                        var point = buffer.readVec3();
                        if (!Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)) {
                            throw new DecoderException("位置目标坐标无效");
                        }
                        return new PositionTarget(point);
                    })) {
        @Override
        public PositionTarget identityOf(PositionTarget target) {
            return target;
        }

        @Override
        public PositionTarget resolve(Level level, PositionTarget identity) {
            return identity;
        }
    };

    public static final TargetType<EntityTarget, EntityIdentity> ENTITY = new TargetType<>(
            id("entity"), EntityTarget.class, StreamCodec.of(
                    (buffer, identity) -> buffer.writeVarInt(identity.entityId()),
                    buffer -> new EntityIdentity(buffer.readVarInt()))) {
        @Override
        public EntityIdentity identityOf(EntityTarget target) {
            return new EntityIdentity(target.entity().getId());
        }

        @Override
        @Nullable
        public EntityTarget resolve(Level level, EntityIdentity identity) {
            Entity entity = level.getEntity(identity.entityId());
            return entity instanceof EntityTarget target ? target : null;
        }
    };

    public static final TargetType<VehicleCore, VehicleIdentity> VEHICLE = new TargetType<>(
            id("vehicle"), VehicleCore.class, StreamCodec.of(
                    (buffer, identity) -> buffer.writeUUID(identity.assemblyId()),
                    buffer -> new VehicleIdentity(buffer.readUUID()))) {
        @Override
        public VehicleIdentity identityOf(VehicleCore target) {
            return new VehicleIdentity(target.getAssemblyId());
        }

        @Override
        @Nullable
        public VehicleCore resolve(Level level, VehicleIdentity identity) {
            return ObjectManager.getVehicle(level, identity.assemblyId());
        }
    };

    public static final TargetType<HitBox, HitBoxIdentity> HIT_BOX = new TargetType<>(
            id("hit_box"), HitBox.class, StreamCodec.of(
                    (buffer, identity) -> {
                        buffer.writeVarInt(identity.subPartId());
                        buffer.writeUtf(identity.hitBoxKey(), 256);
                    }, buffer -> new HitBoxIdentity(buffer.readVarInt(), buffer.readUtf(256)))) {
        @Override
        public HitBoxIdentity identityOf(HitBox target) {
            return new HitBoxIdentity(target.getSubPart().getId(), target.getHitBoxKey());
        }

        @Override
        @Nullable
        public HitBox resolve(Level level, HitBoxIdentity identity) {
            DestroyableObject object = ObjectManager.getDestroyableObject(level, identity.subPartId());
            return object instanceof SubPart subPart ? subPart.hitBoxes.get(identity.hitBoxKey()) : null;
        }
    };

    /** 实体目标使用的本地实体编号。 */
    public record EntityIdentity(int entityId) implements TargetIdentity {
        public EntityIdentity {
            if (entityId < 0) throw new IllegalArgumentException("实体 ID 不能为负数");
        }

        @Override
        public TargetType<EntityTarget, EntityIdentity> type() {
            return ENTITY;
        }
    }

    /** 载具目标使用的装配体 UUID。 */
    public record VehicleIdentity(UUID assemblyId) implements TargetIdentity {
        public VehicleIdentity {
            Objects.requireNonNull(assemblyId, "assemblyId");
        }

        @Override
        public TargetType<VehicleCore, VehicleIdentity> type() {
            return VEHICLE;
        }
    }

    /** 命中框目标使用的子零件编号与命中框键。 */
    public record HitBoxIdentity(int subPartId, String hitBoxKey) implements TargetIdentity {
        public HitBoxIdentity {
            if (subPartId < 0) throw new IllegalArgumentException("子零件 ID 不能为负数");
            Objects.requireNonNull(hitBoxKey, "hitBoxKey");
        }

        @Override
        public TargetType<HitBox, HitBoxIdentity> type() {
            return HIT_BOX;
        }
    }

    private TargetTypes() {
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, path);
    }

    /** 注册内建目标类型。 */
    public static void registerBuiltins(RegisterEvent.RegisterHelper<TargetType<?, ?>> register) {
        register(register, ENTITY);
        register(register, VEHICLE);
        register(register, HIT_BOX);
        register(register, POSITION);
    }

    /**
     * 按类型自身声明的稳定 ID 注册目标类型，供扩展模组在目标类型注册事件中调用。
     *
     * @param register 目标类型注册表的注册入口
     * @param type 要注册的目标类型
     * @param <T> 目标接口
     * @param <I> 该目标的不可变身份值
     */
    public static <T extends Target, I extends TargetIdentity> void register(
            RegisterEvent.RegisterHelper<TargetType<?, ?>> register,
            TargetType<T, I> type) {
        Objects.requireNonNull(register, "register");
        Objects.requireNonNull(type, "type");
        register.register(type.id(), type);
    }

    /** 查找已登记的目标类型，未登记时返回 {@code null}。 */
    @Nullable
    public static TargetType<?, ?> get(ResourceLocation id) {
        return MMDataRegistries.getTARGET_TYPE().get(id);
    }

    /** 从运行时目标提取对应目标类型的不可变身份记录。 */
    static TargetIdentity identityOf(Target target) {
        Objects.requireNonNull(target, "target");
        TargetType<?, ?> type = Objects.requireNonNull(target.type(), "target.type");
        if (MMDataRegistries.getTARGET_TYPE().getId(type) < 0) {
            throw new IllegalArgumentException("目标类型尚未注册 " + type.id());
        }
        return identityOf(type, target);
    }

    private static <T extends Target, I extends TargetIdentity> I identityOf(TargetType<T, I> type, Target target) {
        if (!type.targetClass().isInstance(target)) {
            throw new IllegalArgumentException("目标类型 " + type.id() + " 与实例 "
                    + target.getClass().getName() + " 不匹配");
        }
        return type.identityOf(type.targetClass().cast(target));
    }

    /** 将目标身份写为同步注册表中的变长类型编号，再写类型专属身份字段。 */
    static void writeIdentity(RegistryFriendlyByteBuf buffer, TargetIdentity identity) {
        TargetType<?, ?> type = identity.type();
        int typeId = MMDataRegistries.getTARGET_TYPE().getId(type);
        if (typeId < 0) {
            throw new IllegalArgumentException("未注册的目标类型 " + type.id());
        }
        buffer.writeVarInt(typeId);
        type.encodeIdentity(buffer, identity);
    }

    /** 按同步注册表编号分派身份值编解码器。 */
    static TargetIdentity readIdentity(RegistryFriendlyByteBuf buffer) {
        int typeId = buffer.readVarInt();
        TargetType<?, ?> type = typeId < 0 ? null : MMDataRegistries.getTARGET_TYPE().byId(typeId);
        if (type == null) throw new DecoderException("未知目标类型编号 " + typeId);
        return type.decodeIdentity(buffer);
    }
}
