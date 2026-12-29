package io.github.sweetzonzi.machine_max.common.mech.part.data;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Vector3f;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.util.data.PosRotVelVel;
import lombok.Getter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.NotNull;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Getter
public class SubPartData {
    public final int id;// 零件的ID
    /** 预设点之后的追加顺序也是网络序号顺序，不能从状态 Map 反推。 */
    public final List<CustomConnectorData> customConnectors;
    public final float durabilityRatio;// 零件的耐久度比例（0~1，1 表示满耐久）
    public final PosRotVelVel posRotVelVel;// 零件的位置、朝向、速度、角速度
    public final Map<String, CompoundTag> connectorData;// 连接点结构完整性
    public final Map<String, CompoundTag> subsystemData;// 零件的子系统数据

    public static final Codec<Map<String, CompoundTag>> DATA_CODEC = Codec.unboundedMap(Codec.STRING, CompoundTag.CODEC);

    public static final Codec<SubPartData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("id").forGetter(SubPartData::getId),
            Codec.FLOAT.optionalFieldOf("durability_ratio", 1f).forGetter(SubPartData::getDurabilityRatio),
            PosRotVelVel.CODEC.fieldOf("pos_rot_vel_vel").forGetter(SubPartData::getPosRotVelVel),
            CustomConnectorData.CODEC.listOf().optionalFieldOf("custom_connectors", List.of()).forGetter(SubPartData::getCustomConnectors),
            DATA_CODEC.optionalFieldOf("connector_data", Map.of()).forGetter(SubPartData::getConnectorData),
            DATA_CODEC.optionalFieldOf("subsystem_data", Map.of()).forGetter(SubPartData::getSubsystemData)
    ).apply(instance, SubPartData::new));

    public static final Codec<Map<String, SubPartData>> MAP_CODEC = Codec.unboundedMap(Codec.STRING, CODEC);

    public static final StreamCodec<RegistryFriendlyByteBuf, SubPartData> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull SubPartData decode(RegistryFriendlyByteBuf buffer) {
            int id = buffer.readInt();
            float durabilityRatio = buffer.readFloat();
            PosRotVelVel posRotVelVel = PosRotVelVel.STREAM_CODEC.decode(buffer);
            var holes = buffer.readList(CustomConnectorData.STREAM_CODEC);

            // 解码 connectorData
            int connectorSize = buffer.readVarInt();
            Map<String, CompoundTag> connectorData = new HashMap<>(connectorSize);
            for (int i = 0; i < connectorSize; i++) {
                String key = buffer.readUtf();
                CompoundTag value = buffer.readNbt();
                connectorData.put(key, value);
            }

            // 解码 subsystemData
            int subsystemSize = buffer.readVarInt();
            Map<String, CompoundTag> subsystemData = new HashMap<>(subsystemSize);
            for (int i = 0; i < subsystemSize; i++) {
                String key = buffer.readUtf();
                CompoundTag value = buffer.readNbt();
                subsystemData.put(key, value);
            }

            return new SubPartData(id, durabilityRatio, posRotVelVel, holes, connectorData, subsystemData);
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, SubPartData value) {
            buffer.writeInt(value.id);
            buffer.writeFloat(value.durabilityRatio);
            PosRotVelVel.STREAM_CODEC.encode(buffer, value.posRotVelVel);
            buffer.writeCollection(value.customConnectors, CustomConnectorData.STREAM_CODEC);

            // 编码 connectorData
            Map<String, CompoundTag> connectorIntegrity = value.connectorData;
            buffer.writeVarInt(connectorIntegrity.size());
            for (Map.Entry<String, CompoundTag> entry : connectorIntegrity.entrySet()) {
                buffer.writeUtf(entry.getKey());
                buffer.writeNbt(entry.getValue());
            }

            // 编码 subsystemData
            Map<String, CompoundTag> subsystemData = value.subsystemData;
            buffer.writeVarInt(subsystemData.size());
            for (Map.Entry<String, CompoundTag> entry : subsystemData.entrySet()) {
                buffer.writeUtf(entry.getKey());
                buffer.writeNbt(entry.getValue());
            }
        }
    };

    public static final StreamCodec<RegistryFriendlyByteBuf, Map<String, SubPartData>> MAP_STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull Map<String, SubPartData> decode(RegistryFriendlyByteBuf buffer) {
            int mapSize = buffer.readVarInt();
            Map<String, SubPartData> map = new HashMap<>(mapSize);
            for (int i = 0; i < mapSize; i++) {
                String key = buffer.readUtf();
                SubPartData value = STREAM_CODEC.decode(buffer);
                map.put(key, value);
            }
            return map;
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, Map<String, SubPartData> value) {
            buffer.writeVarInt(value.size());

            for (Map.Entry<String, SubPartData> entry : value.entrySet()) {
                buffer.writeUtf(entry.getKey());
                STREAM_CODEC.encode(buffer, entry.getValue());
            }
        }
    };

    /**
     * @param id                 零件的ID
     * @param durabilityRatio    零件的耐久度比例（0~1）
     * @param posRotVelVel       零件的位置、朝向、速度、角速度
     * @param connectorData      零件的连接点数据
     * @param subsystemData      零件的子系统数据
     */
    public SubPartData(int id, float durabilityRatio, PosRotVelVel posRotVelVel,
                      Map<String, CompoundTag> connectorData, Map<String, CompoundTag> subsystemData) {
        this(id, durabilityRatio, posRotVelVel, List.of(), connectorData, subsystemData);
    }

    /** 复制结构时孔位相对质心，整车平移或旋转不改变这份有序列表。 */
    public SubPartData(int id, float durabilityRatio, PosRotVelVel posRotVelVel,
                       List<CustomConnectorData> holes, Map<String, CompoundTag> connectorData,
                       Map<String, CompoundTag> subsystemData) {
        this.customConnectors = List.copyOf(holes);
        this.id = id;
        this.durabilityRatio = durabilityRatio;
        this.posRotVelVel = posRotVelVel;
        this.connectorData = connectorData;
        this.subsystemData = subsystemData;
    }

    /** 放置时按槽位复制并改写内部部件引用。未识别的槽和其它 NBT 原样深拷贝。 */
    public SubPartData forPlacement(PosRotVelVel pose, Map<String, AbstractSubsystemAttr> slots, Map<UUID, UUID> partIds) {
        var states = copyTags(subsystemData);
        states.forEach((slot, state) -> {
            var subsystem = slots.get(slot);
            if (subsystem != null) subsystem.remapPartReferences(state, partIds);
        });
        return new SubPartData(id, durabilityRatio, pose, customConnectors, copyTags(connectorData), states);
    }

    private static Map<String, CompoundTag> copyTags(Map<String, CompoundTag> tags) {
        Map<String, CompoundTag> copy = LinkedHashMap.newLinkedHashMap(tags.size());
        tags.forEach((name, tag) -> copy.put(name, tag.copy()));
        return copy;
    }

    /**
     * 仅用于刚生成的网络创建快照。库存由子系统全量包给出，不能从组成 NBT 再传一遍弹种。
     * @param data 新建的子系统标签，不得传入存档或蓝图持有的实例
     */
    public static void omitLauncherInventory(CompoundTag data) {
        data.remove("loaded_belt");
        data.remove("chambered_type");
    }

    public SubPartData(SubPart subPart) {
        this.customConnectors = subPart.customConnectorData();
        Vector3f position = subPart.getPosition();
        Quaternionf rotation = SparkMathKt.toQuaternionf(subPart.getRotation());
        Vector3f linearVel = subPart.getLinearVelocity();
        Vector3f angularVel = subPart.getAngularVelocity();
        Map<String, CompoundTag> connectorData = HashMap.newHashMap(1);
        for (AbstractConnector connector : subPart.orderedConnectors()) {
            connectorData.put(connector.name, connector.saveData(new CompoundTag()));
        }
        Map<String, CompoundTag> subPartSubsystemData = HashMap.newHashMap(1);
        for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
            subPartSubsystemData.put(subsystem.getName(), subsystem.saveData(new CompoundTag()));
        }
        this.id = subPart.getId();
        // 耐久以比例持久化，避免内容包调整耐久上限后存档数值失真
        float maxDurability = subPart.getMaxDurability();
        this.durabilityRatio = maxDurability > 0f
                ? Math.clamp(subPart.getDurability() / maxDurability, 0f, 1f)
                : 1f;
        this.posRotVelVel = new PosRotVelVel(position, rotation, linearVel, angularVel);
        this.connectorData = connectorData;
        this.subsystemData = subPartSubsystemData;
    }
}
