package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IgnitionEvent;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 装配体主线程一轮结算。字段可覆盖，事件按连接顺序消费一次。 */
public record SubsystemSyncPayload(
        UUID assemblyId, List<Entry> entries, boolean full, List<WeaponEvent> events, List<IgnitionEvent> ignitions
) implements CustomPacketPayload {

    public SubsystemSyncPayload {
        if (full && (!events.isEmpty() || !ignitions.isEmpty())) {
            throw new IllegalArgumentException("全量子系统快照不能携带事件");
        }
    }

    public SubsystemSyncPayload(UUID assemblyId, List<Entry> entries, boolean full, List<WeaponEvent> events) {
        this(assemblyId, entries, full, events, List.of());
    }

    public SubsystemSyncPayload(UUID assemblyId, List<Entry> entries) {
        this(assemblyId, entries, false, List.of());
    }

    /** 单个子系统的条目：结构寻址 + 本轮变化的访问器值。 */
    public record Entry(int subPartId, int subsystemIndex, List<SynchedEntityData.DataValue<?>> values) {
        static Entry read(RegistryFriendlyByteBuf buffer) {
            int subPartId = buffer.readVarInt();
            int subsystemIndex = buffer.readVarInt();
            if (subPartId < 0 || subsystemIndex < 0) throw new IllegalArgumentException("无效子系统地址");
            List<SynchedEntityData.DataValue<?>> values = new ArrayList<>();
            int id;
            while ((id = buffer.readUnsignedByte()) != 255) {
                if (values.size() >= 255) throw new IllegalArgumentException("过多同步字段");
                values.add(SynchedEntityData.DataValue.read(buffer, id));
            }
            return new Entry(subPartId, subsystemIndex, values);
        }

        void write(RegistryFriendlyByteBuf buffer) {
            buffer.writeVarInt(subPartId);
            buffer.writeVarInt(subsystemIndex);
            for (SynchedEntityData.DataValue<?> value : values) {
                value.write(buffer);
            }
            buffer.writeByte(255);
        }
    }

    public static final Type<SubsystemSyncPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subsystem_sync_payload"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SubsystemSyncPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull SubsystemSyncPayload decode(RegistryFriendlyByteBuf buffer) {
            UUID assemblyId = buffer.readUUID();
            int header = buffer.readVarInt();
            int count = header >>> 1;
            boolean full = (header & 1) != 0;
            if (count > buffer.readableBytes() / 3) throw new IllegalArgumentException("子系统条目数越界");
            List<Entry> entries = new ArrayList<>(count);
            for (int i = 0; i < count; i++) entries.add(Entry.read(buffer));
            int n = buffer.readVarInt();
            if (n < 0 || n > buffer.readableBytes() / 4 || full && n != 0)
                throw new IllegalArgumentException("装配体事件数越界");
            List<WeaponEvent> events = n == 0 ? List.of() : new ArrayList<>(n);
            for (int i = 0; i < n; ++i) events.add(WeaponEvent.read(buffer));
            int m = buffer.readVarInt();
            if (m < 0 || m > buffer.readableBytes() / IgnitionEvent.MIN_BYTES || full && m != 0) {
                throw new IllegalArgumentException("推进器点火事件数越界");
            }
            List<IgnitionEvent> ignitions = m == 0 ? List.of() : new ArrayList<>(m);
            for (int i = 0; i < m; ++i) ignitions.add(IgnitionEvent.read(buffer));
            return new SubsystemSyncPayload(assemblyId, entries, full, events, ignitions);
        }

        @Override
        public void encode(@NotNull RegistryFriendlyByteBuf buffer, SubsystemSyncPayload value) {
            buffer.writeUUID(value.assemblyId());
            buffer.writeVarInt(value.entries.size() << 1 | (value.full ? 1 : 0));
            for (Entry entry : value.entries) entry.write(buffer);
            buffer.writeVarInt(value.events.size());
            for (WeaponEvent event : value.events) event.write(buffer);
            buffer.writeVarInt(value.ignitions.size());
            for (IgnitionEvent ignition : value.ignitions) ignition.write(buffer);
        }
    };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }


    /** 客户端主线程按三类条目查找首个仍归本装配体的宿主，空批或全部失效时忽略。 */
    public static void handler(final SubsystemSyncPayload payload, final IPayloadContext context) {
        Level level = context.player().level();
        for (Entry entry : payload.entries) {
            if (payload.route(level, entry.subPartId, entry.subsystemIndex)) return;
        }
        for (WeaponEvent event : payload.events) {
            if (payload.route(level, event.part(), event.index())) return;
        }
        for (IgnitionEvent ignition : payload.ignitions) {
            if (payload.route(level, ignition.subPartId(), ignition.subsystemIndex())) return;
        }
    }

    private boolean route(Level level, int part, int index) {
        var holder = ObjectManager.getDestroyableObject(level, part);
        if (!(holder instanceof SubPart subPart) || subPart.subsystemAt(index) == null) return false;
        var assembly = subPart.part.assembly;
        if (assembly == null || !assembly.getAssemblyId().equals(assemblyId)) return false;
        assembly.getSubsystemController().mergeSyncBatch(this);
        return true;
    }
}
