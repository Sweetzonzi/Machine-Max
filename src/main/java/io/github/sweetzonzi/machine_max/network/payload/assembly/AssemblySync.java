package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.SyncedDataSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 宿主载荷共用的子件数据段。每个条目以运行期 ID 寻址，结构顺序不参与协议。
 * 构包与应用在主线程完成，网络线程只读写采样后的值。
 */
public record AssemblySync(UUID assemblyId, List<Entry> entries) {
    public record Entry(int id, List<DataValue<?>> values) {
        public Entry {
            values = List.copyOf(values);
        }
    }

    public AssemblySync {
        entries = List.copyOf(entries);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, AssemblySync> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull AssemblySync decode(RegistryFriendlyByteBuf buffer) {
            UUID id = buffer.readUUID();
            int count = buffer.readVarInt();
            // 即使值表为空，每项也至少占用一个 int 和一个终结符。
            if (count < 0 || count > buffer.readableBytes() / (Integer.BYTES + 1)) {
                throw new DecoderException("Invalid assembly member count: " + count);
            }
            List<Entry> entries = new ArrayList<>(count);
            var seen = new IntOpenHashSet(count);
            for (int i = 0; i < count; i++) {
                int member = buffer.readInt();
                if (!seen.add(member)) throw new DecoderException("Duplicate subpart: " + member);
                entries.add(new Entry(member, readValues(buffer)));
            }
            return new AssemblySync(id, entries);
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, AssemblySync sync) {
            buffer.writeUUID(sync.assemblyId);
            buffer.writeVarInt(sync.entries.size());
            for (var entry : sync.entries) {
                buffer.writeInt(entry.id);
                writeValues(buffer, entry.values);
            }
        }
    };

    public static void writeValues(RegistryFriendlyByteBuf buffer, List<DataValue<?>> values) {
        for (var value : values) value.write(buffer);
        buffer.writeByte(255);
    }

    public static List<DataValue<?>> readValues(RegistryFriendlyByteBuf buffer) {
        List<DataValue<?>> values = new ArrayList<>();
        int key;
        while ((key = buffer.readUnsignedByte()) != 255) {
            for (var value : values) {
                if (value.id() == key) throw new DecoderException("Duplicate sync field: " + key);
            }
            values.add(DataValue.read(buffer, key));
        }
        return values;
    }

    /** 服务端主线程，挂入快照包含默认值，且不消费待广播的脏字段。 */
    public static AssemblySync snapshot(IPartAssembly assembly) {
        return collect(assembly, true);
    }

    /** 服务端主线程，每个运行中的宿主在子件结算完成后调用一次。 */
    public static AssemblySync collectChanges(IPartAssembly assembly) {
        return collect(assembly, false);
    }

    private static AssemblySync collect(IPartAssembly assembly, boolean snapshot) {
        List<Entry> entries = new ArrayList<>();
        for (var part : assembly.getPartMap().values()) {
            if (part.assembly != assembly) continue;
            for (var member : part.subParts.values()) {
                if (member.isRemoved()) continue;
                var values = snapshot ? SyncedDataSnapshot.allValues(member.getSyncedData()) : member.packSyncValues();
                entries.add(new Entry(member.getId(), values));
            }
        }
        return new AssemblySync(assembly.getAssemblyId(), entries);
    }

    /** 客户端主线程。先核对整个批次，避免错误归属或类型导致前半批已推进。 */
    public boolean applyTo(IPartAssembly assembly, SynchedEntityData host, List<DataValue<?>> hostValues) {
        if (!assemblyId.equals(assembly.getAssemblyId()) || !matches(host, hostValues)) return false;
        SubPart[] targets = new SubPart[entries.size()];
        for (int i = 0; i < targets.length; i++) {
            var entry = entries.get(i);
            var object = ObjectManager.getDestroyableObject(assembly.getLevel(), entry.id);
            if (!(object instanceof SubPart member) || member.isRemoved() || member.part.assembly != assembly
                    || !matches(member.getSyncedData(), entry.values)) return false;
            targets[i] = member;
        }
        if (!hostValues.isEmpty()) host.assignValues(hostValues);
        for (int i = 0; i < targets.length; i++) {
            targets[i].getSyncedData().assignValues(entries.get(i).values);
        }
        return true;
    }

    private static boolean matches(SynchedEntityData data, List<DataValue<?>> values) {
        for (var value : values) {
            int id = value.id();
            if (id < 0 || id >= data.itemsById.length || data.itemsById[id] == null
                    || data.itemsById[id].getAccessor().serializer() != value.serializer()) return false;
        }
        return true;
    }
}
