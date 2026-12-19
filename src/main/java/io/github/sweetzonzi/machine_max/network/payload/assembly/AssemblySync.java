package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.SyncedDataSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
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
public record AssemblySync(UUID assemblyId, boolean repeatPose, List<Entry> entries) {
    // 成员头为 VarInt，低位表示整组复用，上位为本包实际携带的条目数。
    private static final int REPEAT_POSE = 1;
    private static final int FULL_POSE_INTERVAL = 20;

    /** 主线程持有。位姿值由同步表和播放缓冲保存，此处只记上次完整采样的成员身份与节拍。 */
    public static final class PoseBaseline {
        private final Int2ObjectOpenHashMap<SubPart> members = new Int2ObjectOpenHashMap<>();
        private int samples;

        public void invalidate() {
            members.clear();
            samples = 0;
        }

        private boolean matches(IPartAssembly assembly, boolean checkDirtyPose) {
            if (members.isEmpty()) return false;
            int count = 0;
            for (var part : assembly.getPartMap().values()) {
                if (part.assembly != assembly) continue;
                for (var child : part.subParts.values()) {
                    if (child.isRemoved()) continue;
                    if (members.get(child.getId()) != child || (checkDirtyPose && child.hasDirtyPose())) return false;
                    count++;
                }
            }
            return count == members.size();
        }
    }

    public record Entry(int id, List<DataValue<?>> values) {
        public Entry {
            values = List.copyOf(values);
        }
    }

    public AssemblySync {
        entries = List.copyOf(entries);
    }

    public AssemblySync(UUID assemblyId, List<Entry> entries) {
        this(assemblyId, false, entries);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, AssemblySync> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull AssemblySync decode(RegistryFriendlyByteBuf buffer) {
            UUID id = buffer.readUUID();
            int header = buffer.readVarInt();
            int count = header >>> 1;
            boolean repeat = (header & REPEAT_POSE) != 0;
            if (count == 0) return new AssemblySync(id, repeat, List.of());
            // 即使值表为空，每项也至少占用一个 int 和一个终结符。
            if (count > buffer.readableBytes() / (Integer.BYTES + 1)) {
                throw new DecoderException("Invalid assembly member count: " + count);
            }
            List<Entry> entries = new ArrayList<>(count);
            var seen = new IntOpenHashSet(count);
            for (int i = 0; i < count; i++) {
                int member = buffer.readInt();
                if (!seen.add(member)) throw new DecoderException("Duplicate subpart: " + member);
                entries.add(new Entry(member, readValues(buffer)));
            }
            return new AssemblySync(id, repeat, entries);
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, AssemblySync sync) {
            buffer.writeUUID(sync.assemblyId);
            buffer.writeVarInt((sync.entries.size() << 1) | (sync.repeatPose ? REPEAT_POSE : 0));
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
        return collectFullPose(assembly, true);
    }

    /** 服务端主线程，每个运行中的宿主在子件结算完成后调用一次。 */
    public static AssemblySync collectChanges(IPartAssembly assembly) {
        return collectChanges(assembly, false);
    }

    /** 宿主位姿变化或播放复位时，核心与全部子件同时发送完整位姿。 */
    public static AssemblySync collectChanges(IPartAssembly assembly, boolean forcePose) {
        var baseline = assembly.getSyncPoses();
        if (!forcePose && baseline.samples < FULL_POSE_INTERVAL && baseline.matches(assembly, true)) {
            List<Entry> entries = new ArrayList<>();
            for (var member : baseline.members.values()) {
                var dirty = member.getSyncedData().packDirty();
                if (dirty != null && !dirty.isEmpty()) entries.add(new Entry(member.getId(), dirty));
            }
            baseline.samples++;
            return new AssemblySync(assembly.getAssemblyId(), true, entries);
        }
        baseline.invalidate();
        var sync = collectFullPose(assembly, false);
        baseline.samples = 1;
        return sync;
    }

    private static AssemblySync collectFullPose(IPartAssembly assembly, boolean snapshot) {
        List<Entry> entries = new ArrayList<>();
        for (var part : assembly.getPartMap().values()) {
            if (part.assembly != assembly) continue;
            for (var member : part.subParts.values()) {
                if (member.isRemoved()) continue;
                List<DataValue<?>> values;
                if (snapshot) {
                    values = SyncedDataSnapshot.allValues(member.getSyncedData());
                } else {
                    values = member.packSyncValues();
                    assembly.getSyncPoses().members.put(member.getId(), member);
                }
                entries.add(new Entry(member.getId(), values));
            }
        }
        return new AssemblySync(assembly.getAssemblyId(), entries);
    }

    /** 客户端主线程。先核对整个批次，避免错误归属或类型导致前半批已推进。 */
    public boolean applyTo(IPartAssembly assembly, SynchedEntityData host, List<DataValue<?>> hostValues) {
        if (!assemblyId.equals(assembly.getAssemblyId())) return false;
        var baseline = assembly.getSyncPoses();
        if (!matches(host, hostValues) || (repeatPose && !baseline.matches(assembly, false))) {
            baseline.invalidate();
            return false;
        }
        SubPart[] targets = new SubPart[entries.size()];
        for (int i = 0; i < targets.length; i++) {
            var entry = entries.get(i);
            var object = ObjectManager.getDestroyableObject(assembly.getLevel(), entry.id);
            if (!(object instanceof SubPart member) || member.isRemoved() || member.part.assembly != assembly
                    || !matches(member.getSyncedData(), entry.values)
                    || (repeatPose && (baseline.members.get(entry.id) != member || poseFieldCount(entry.values) != 0))) {
                baseline.invalidate();
                return false;
            }
            targets[i] = member;
        }
        if (!repeatPose) baseline.invalidate();
        if (!hostValues.isEmpty()) host.assignValues(hostValues);
        for (int i = 0; i < targets.length; i++) {
            var entry = entries.get(i);
            targets[i].getSyncedData().assignValues(entry.values);
            // 外部宿主创建镜像时可能只积累了部分字段。仅完整位置和旋转能作为复用基线。
            if (!repeatPose && poseFieldCount(entry.values) == 2) baseline.members.put(entry.id, targets[i]);
        }
        if (repeatPose) {
            for (var member : baseline.members.values()) member.repeatPresentationPose();
        }
        return true;
    }

    private static int poseFieldCount(List<DataValue<?>> values) {
        int count = 0;
        for (var value : values) if (SubPart.isPoseField(value.id())) count++;
        return count;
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
