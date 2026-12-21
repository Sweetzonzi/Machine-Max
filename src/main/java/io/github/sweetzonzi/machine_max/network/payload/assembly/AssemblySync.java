package io.github.sweetzonzi.machine_max.network.payload.assembly;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.SyncedDataSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.part.PartStaleness;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 宿主载荷共用的子件数据段。子件以运行期 ID 寻址，连接点按所属子件内的序号寻址。
 * 做旧和制造状态只出现在部件的根子件上。位姿复用与这三类增量相互独立。
 * 构包与应用在主线程完成，网络线程只读写采样后的值。
 */
public record AssemblySync(UUID assemblyId, boolean repeatPose, List<Entry> entries) {
    // 成员头为 VarInt，低位表示整组复用，上位为本包实际携带的条目数。
    private static final int REPEAT_POSE = 1;
    private static final int FULL_POSE_INTERVAL = 20;
    // 条目头的低三位表示可选段，高 32 位是无符号子件 ID。常用的小 ID 和标记共用一个 VarLong。
    private static final int CONNECTORS = 1;
    private static final int STALENESS = 2;
    private static final int PROGRESS = 4;
    private static final int FLAG_BITS = 3;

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

    /** 一个连接点的同步字段，预设点排在动态孔前面。 */
    public record Connector(int index, List<DataValue<?>> values) {
        public Connector {
            values = List.copyOf(values);
        }
    }

    /** 普通部件的制造状态，三项按同一次结算结果应用。 */
    public record Progress(float assemblingProgress, int materialProgress, boolean assembling) {
        public Progress {
            if (!Float.isFinite(assemblingProgress) || assemblingProgress < 0 || assemblingProgress > 1
                    || materialProgress < 0) throw new IllegalArgumentException("非法部件制造进度");
        }
    }

    /** 空字段表允许只更新连接点或部件。可空字段缺席表示保持客户端当前值。 */
    public record Entry(int id, List<DataValue<?>> values, List<Connector> connectors,
                        @Nullable Float staleness, @Nullable Progress progress) {
        public Entry {
            values = List.copyOf(values);
            connectors = List.copyOf(connectors);
            if (staleness != null) PartStaleness.requireValid(staleness);
        }

        public Entry(int id, List<DataValue<?>> values) {
            this(id, values, List.of(), null, null);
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
            // 每项至少包含一个条目头和一个字段终结符。
            if (count > buffer.readableBytes() / 2) {
                throw new DecoderException("Invalid assembly member count: " + count);
            }
            List<Entry> entries = new ArrayList<>(count);
            var seen = new IntOpenHashSet(count);
            for (int i = 0; i < count; i++) {
                long key = buffer.readVarLong();
                if ((key >>> (Integer.SIZE + FLAG_BITS)) != 0) throw new DecoderException("Invalid subpart key");
                int member = (int) (key >>> FLAG_BITS);
                if (!seen.add(member)) throw new DecoderException("Duplicate subpart: " + member);
                var values = readValues(buffer);
                List<Connector> connectors = (key & CONNECTORS) == 0 ? List.of() : readConnectors(buffer);
                Float staleness = (key & STALENESS) == 0 ? null : buffer.readFloat();
                try {
                    Progress progress = (key & PROGRESS) == 0 ? null
                            : new Progress(buffer.readFloat(), buffer.readVarInt(), buffer.readBoolean());
                    entries.add(new Entry(member, values, connectors, staleness, progress));
                } catch (IllegalArgumentException invalid) {
                    throw new DecoderException("Invalid part state: " + member, invalid);
                }
            }
            return new AssemblySync(id, repeat, entries);
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, AssemblySync sync) {
            buffer.writeUUID(sync.assemblyId);
            buffer.writeVarInt((sync.entries.size() << 1) | (sync.repeatPose ? REPEAT_POSE : 0));
            for (var entry : sync.entries) {
                long key = Integer.toUnsignedLong(entry.id) << FLAG_BITS;
                if (!entry.connectors.isEmpty()) key |= CONNECTORS;
                if (entry.staleness != null) key |= STALENESS;
                if (entry.progress != null) key |= PROGRESS;
                buffer.writeVarLong(key);
                writeValues(buffer, entry.values);
                if (!entry.connectors.isEmpty()) {
                    buffer.writeVarInt(entry.connectors.size());
                    for (var connector : entry.connectors) {
                        buffer.writeVarInt(connector.index);
                        writeValues(buffer, connector.values);
                    }
                }
                if (entry.staleness != null) buffer.writeFloat(entry.staleness);
                if (entry.progress != null) {
                    buffer.writeFloat(entry.progress.assemblingProgress);
                    buffer.writeVarInt(entry.progress.materialProgress);
                    buffer.writeBoolean(entry.progress.assembling);
                }
            }
        }
    };

    private static List<Connector> readConnectors(RegistryFriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count <= 0 || count > buffer.readableBytes() / 2) {
            throw new DecoderException("Invalid connector count: " + count);
        }
        List<Connector> connectors = new ArrayList<>(count);
        int previous = -1;
        for (int i = 0; i < count; i++) {
            int index = buffer.readVarInt();
            if (index <= previous) throw new DecoderException("Invalid connector order: " + index);
            connectors.add(new Connector(index, readValues(buffer)));
            previous = index;
        }
        return connectors;
    }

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
                collectMember(entries, member, member.getSyncedData().packDirty(), false);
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
                collectMember(entries, member, values, snapshot);
            }
        }
        return new AssemblySync(assembly.getAssemblyId(), entries);
    }

    private static void collectMember(List<Entry> entries, SubPart member, @Nullable List<DataValue<?>> values,
                                      boolean snapshot) {
        List<Connector> connectors = null;
        int index = 0;
        for (var connector : member.orderedConnectors()) {
            var data = connector.getSynchedData();
            var fields = snapshot ? SyncedDataSnapshot.allValues(data) : data.packDirty();
            if (fields != null && !fields.isEmpty()) {
                if (connectors == null) connectors = new ArrayList<>();
                connectors.add(new Connector(index, fields));
            }
            index++;
        }
        Float staleness = null;
        Progress progress = null;
        var part = member.part;
        if (member == part.rootSubPart) {
            if (snapshot || part.consumeStalenessDirty()) staleness = part.getStaleness();
            if (part instanceof RegularPart regular && (snapshot || regular.consumeAssemblyDirty())) {
                progress = new Progress(regular.getAssemblingProgress(), regular.getMaterialProgress(), regular.isAssembling());
            }
        }
        if (values == null || values.isEmpty()) {
            if (connectors == null && staleness == null && progress == null) return;
            values = List.of();
        }
        entries.add(new Entry(member.getId(), values, connectors == null ? List.of() : connectors, staleness, progress));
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
                    || !matches(member, entry)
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
            var member = targets[i];
            if (!entry.values.isEmpty()) member.getSyncedData().assignValues(entry.values);
            for (var connector : entry.connectors) {
                member.getConnector(connector.index).getSynchedData().assignValues(connector.values);
            }
            if (entry.staleness != null) member.part.setStaleness(entry.staleness);
            if (entry.progress != null) {
                var part = (RegularPart) member.part;
                part.setAssemblingProgress(entry.progress.assemblingProgress);
                part.setMaterialProgress(entry.progress.materialProgress);
                part.setAssembling(entry.progress.assembling);
            }
            // 外部宿主创建镜像时可能只积累了部分字段。仅完整位置和旋转能作为复用基线。
            if (!repeatPose && poseFieldCount(entry.values) == 2) baseline.members.put(entry.id, targets[i]);
        }
        if (repeatPose) {
            for (var member : baseline.members.values()) member.repeatPresentationPose();
        }
        return true;
    }

    private static boolean matches(SubPart member, Entry entry) {
        if (!matches(member.getSyncedData(), entry.values)) return false;
        if ((entry.staleness != null || entry.progress != null) && member != member.part.rootSubPart) return false;
        if (entry.progress != null && !(member.part instanceof RegularPart)) return false;
        for (var connector : entry.connectors) {
            var target = member.getConnector(connector.index);
            if (target == null || !matches(target.getSynchedData(), connector.values)) return false;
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
