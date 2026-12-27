package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 装配体主线程一轮结算。字段可覆盖，事件按连接顺序消费一次。 */
public record SubsystemSyncPayload(
        UUID assemblyId, List<Entry> entries, boolean full, List<WeaponEvent> events
) implements CustomPacketPayload {

    public SubsystemSyncPayload(UUID assemblyId, List<Entry> entries) {
        this(assemblyId, entries, false, List.of());
    }

    /** 单个子系统的条目：结构寻址 + 本轮变化的访问器值。 */
    public record Entry(int subPartId, int subsystemIndex, List<SynchedEntityData.DataValue<?>> values) {
        static Entry read(RegistryFriendlyByteBuf buffer) {
            int subPartId = buffer.readVarInt();
            int subsystemIndex = buffer.readVarInt();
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
            return new SubsystemSyncPayload(assemblyId, entries, full, events);
        }

        @Override
        public void encode(@NotNull RegistryFriendlyByteBuf buffer, SubsystemSyncPayload value) {
            buffer.writeUUID(value.assemblyId());
            buffer.writeVarInt(value.entries.size() << 1 | (value.full ? 1 : 0));
            for (Entry entry : value.entries) entry.write(buffer);
            buffer.writeVarInt(value.events.size());
            for (WeaponEvent event : value.events) event.write(buffer);
        }
    };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }


    /** 客户端主线程。从值表或首个事件定位宿主，整批核验后才应用。 */
    public static void handler(final SubsystemSyncPayload payload, final IPayloadContext context) {
        if (payload.entries.isEmpty() && payload.events.isEmpty()) return;
        int start = payload.entries.isEmpty() ? payload.events.getFirst().part() : payload.entries.getFirst().subPartId();
        var holder = ObjectManager.getDestroyableObject(context.player().level(), start);
        if (holder instanceof SubPart subPart && subPart.part.assembly != null
                && subPart.part.assembly.getAssemblyId().equals(payload.assemblyId())) {
            subPart.part.assembly.getSubsystemController().mergeSyncBatch(payload);
        }
    }
}
