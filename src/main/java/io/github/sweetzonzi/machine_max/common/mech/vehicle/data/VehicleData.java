package io.github.sweetzonzi.machine_max.common.mech.vehicle.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.jme3.math.Vector3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Matrix3f;
import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.shapes.infos.ChildCollisionShape;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.assembly.ConnectionData;
import io.github.sweetzonzi.machine_max.common.mech.part.data.SubPartData;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.SubPartAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLinkData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackMemberRef;
import io.github.sweetzonzi.machine_max.common.recipe.PartFabricatingRecipe;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.util.data.PosRotVelVel;
import lombok.Getter;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.joml.Quaternionf;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

@Getter
public class VehicleData {
    /** 坐标绝对值上限：超出视为非法数据（Minecraft 世界边界为 3000 万） */
    private static final double MAX_COORDINATE = 3.0E7;

    public final String name;
    public final UUID uuid;
    public final Vec3 pos;
    /**
     * 旧格式兼容的 AABB 缓存，坐标相对 {@link #pos}；不代表稳定的载具局部边界。
     * 放置、射程与碰撞逻辑必须从各子零件的物理形状按目标位姿重新计算。新代码不要依赖此字段。
     */
    @Deprecated
    public final Vec3 min;
    /** 旧格式兼容的 AABB 缓存；语义与 {@link #min} 相同，不应作为几何权威来源。 */
    @Deprecated
    public final Vec3 max;
    public final float hpRatio;//血量比例（0~1，1 表示满血）
    /**
     * 分裂残件标记：本载具由一次分裂产生，或由残件再次分裂产生。
     * <p>该标记只影响战果结算——残件被伤害打到零耐久时不算整车摧毁。它随世界存档与
     * 网络同步保留；收纳、抄录蓝图等会重新放置的副本在 {@link #rebased()} 中清除，
     * 因此从物品放出来的载具一律按整车身份结算。</p>
     */
    public final boolean splitFragment;
    /**
     * 零件映射，键为零件 uuid 的字符串形式。
     * <p><b>键序即零件安装序</b>：它决定子系统成员序与执行序、分裂分量的排列、磨损抽样的逐件顺序。
     * 持久化与网络都按这个顺序把零件写成数组（见 {@link #PARTS_CODEC}），读回来仍是同一份有序映射。</p>
     */
    public final Map<String, RegularPartData> parts;
    public final List<ConnectionData> connections;
    /** 履带持久状态；空列表表示没有履带。 */
    public final List<TrackLinkData> trackLinks;
    /** 设计元信息（作者 / 时间 / 描述），只进 JSON，不参与网络传输与身份判等 */
    public final BlueprintMeta meta;

    /**
     * 零件映射的持久化编解码：写出为数组，读到数组或历史的对象形状。
     *
     * <p>数组元素序就是零件安装序，顺序由容器位置承载，因此不需要额外的顺序字段。元素身份取
     * {@link RegularPartData#getUuid()}，映射的键一律由它派生，权威只有一份。</p>
     *
     * <p>历史数据把 {@code parts} 写成「UUID → 零件」的对象。该形状长期可读：读取时对象键被忽略
     * （它本来就是 DTO 里 {@code uuid} 的副本），键序不是持久契约，因此按 UUID 字符串全序建立一次
     * 确定性基线——历史安装序没有被保存过，无法恢复。重复的零件 uuid 在解码期拒绝。</p>
     */
    private static final Codec<Map<String, RegularPartData>> PARTS_CODEC = new Codec<>() {
        @Override
        public <T> DataResult<Pair<Map<String, RegularPartData>, T>> decode(DynamicOps<T> ops, T input) {
            // 先按输入形状分流，错误信息因此指向作者实际写的那一种形状。
            if (ops.getMap(input).result().isPresent()) {
                return RegularPartData.MAP_CODEC.decode(ops, input)
                        .map(pair -> pair.mapFirst(VehicleData::indexLegacyParts));
            }
            return RegularPartData.CODEC.listOf().decode(ops, input)
                    .map(pair -> pair.mapFirst(VehicleData::indexParts));
        }

        @Override
        public <T> DataResult<T> encode(Map<String, RegularPartData> input, DynamicOps<T> ops, T prefix) {
            return RegularPartData.CODEC.listOf().encode(new ArrayList<>(input.values()), ops, prefix);
        }
    };

    /** JSON 存档/蓝图编解码：UUID 字段用 {@link UUIDUtil#STRING_CODEC} 落盘为字符串，兼容既有模板。 */
    private static final Codec<VehicleData> STRUCTURED_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("name", "Vehicle").forGetter(VehicleData::getName),
            UUIDUtil.STRING_CODEC.fieldOf("uuid").forGetter(VehicleData::getUuid),
            Vec3.CODEC.fieldOf("pos").forGetter(VehicleData::getPos),
            Vec3.CODEC.optionalFieldOf("min", Vec3.ZERO).forGetter(VehicleData::getMin),
            Vec3.CODEC.optionalFieldOf("max", Vec3.ZERO).forGetter(VehicleData::getMax),
            Codec.FLOAT.optionalFieldOf("hp_ratio", 1f).forGetter(VehicleData::getHpRatio),
            PARTS_CODEC.fieldOf("parts").forGetter(VehicleData::getParts),
            ConnectionData.CODEC.listOf().fieldOf("connections").forGetter(VehicleData::getConnections),
            TrackLinkData.CODEC.listOf().optionalFieldOf("track_links", List.of())
                    .forGetter(VehicleData::getTrackLinks),
            BlueprintMeta.CODEC.optionalFieldOf("meta", BlueprintMeta.EMPTY).forGetter(VehicleData::getMeta),
            Codec.BOOL.optionalFieldOf("split_fragment", false).forGetter(VehicleData::isSplitFragment)
    ).apply(instance, VehicleData::new));

    /**
     * 载具数据的 JSON 编解码。
     *
     * <p>{@code parts} 落成数组，元素序即零件安装序；顺序由容器位置承载，读回来的映射因此天然是
     * 有序的。历史的对象形状经 {@link #PARTS_CODEC} 读取，不再写回。</p>
     *
     * <p>重复的零件 uuid 在解码期拒绝。解码期校验失败以 {@link DataResult} 错误返回，不抛出。</p>
     */
    public static final Codec<VehicleData> CODEC = new Codec<>() {
        @Override
        public <T> DataResult<Pair<VehicleData, T>> decode(DynamicOps<T> ops, T input) {
            try {
                return STRUCTURED_CODEC.decode(ops, input);
            } catch (IllegalArgumentException e) {
                return DataResult.error(e::getMessage);
            }
        }

        @Override
        public <T> DataResult<T> encode(VehicleData input, DynamicOps<T> ops, T prefix) {
            return STRUCTURED_CODEC.encode(input, ops, prefix);
        }
    };

    /**
     * 网络编码：载具 UUID 以双 long 传输（16 字节），字段本身即为 UUID，无需字符串转换。
     * JSON 落盘/蓝图走 {@link #CODEC}，保持字符串 UUID 不变。
     *
     * <p>{@code parts} 按数组布局传输：条目本身就是序列，顺序即安装序，映射键从条目的 uuid 派生。</p>
     */
    public static final StreamCodec<RegistryFriendlyByteBuf, VehicleData> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull VehicleData decode(RegistryFriendlyByteBuf buffer) {
            String name = buffer.readUtf();
            UUID uuid = buffer.readUUID();
            double x = buffer.readFloat();
            double y = buffer.readFloat();
            double z = buffer.readFloat();
            Vec3 pos = new Vec3(x, y, z);
            double minX = buffer.readFloat();
            double minY = buffer.readFloat();
            double minZ = buffer.readFloat();
            Vec3 min = new Vec3(minX, minY, minZ);
            double maxX = buffer.readFloat();
            double maxY = buffer.readFloat();
            double maxZ = buffer.readFloat();
            Vec3 max = new Vec3(maxX, maxY, maxZ);
            float hpRatio = buffer.readFloat();
            boolean splitFragment = buffer.readBoolean();
            int partCount = buffer.readVarInt();
            List<RegularPartData> partList = new ArrayList<>(partCount);
            for (int i = 0; i < partCount; i++) partList.add(RegularPartData.STREAM_CODEC.decode(buffer));
            Map<String, RegularPartData> parts = indexParts(partList);
            List<ConnectionData> connections = buffer.readList(ConnectionData.STREAM_CODEC);
            List<TrackLinkData> trackLinks = buffer.readList(TrackLinkData.STREAM_CODEC);
            // meta 不参与网络编码，跨网络时一律为空；需要时由载荷以独立字段携带
            return new VehicleData(name, uuid, pos, min, max, hpRatio, parts, connections,
                    trackLinks, BlueprintMeta.EMPTY, splitFragment);
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, @NotNull VehicleData value) {
            buffer.writeUtf(value.name);
            buffer.writeUUID(value.uuid);
            buffer.writeFloat((float) value.pos.x);
            buffer.writeFloat((float) value.pos.y);
            buffer.writeFloat((float) value.pos.z);
            buffer.writeFloat((float) value.min.x);
            buffer.writeFloat((float) value.min.y);
            buffer.writeFloat((float) value.min.z);
            buffer.writeFloat((float) value.max.x);
            buffer.writeFloat((float) value.max.y);
            buffer.writeFloat((float) value.max.z);
            buffer.writeFloat(value.hpRatio);
            buffer.writeBoolean(value.splitFragment);
            buffer.writeVarInt(value.parts.size());
            for (RegularPartData part : value.parts.values()) RegularPartData.STREAM_CODEC.encode(buffer, part);
            buffer.writeCollection(value.connections, ConnectionData.STREAM_CODEC);
            buffer.writeCollection(value.trackLinks, TrackLinkData.STREAM_CODEC);
        }
    };

    public VehicleData(String name, UUID uuid,
                       Vec3 pos, Vec3 min, Vec3 max,
                       float hpRatio, Map<String, RegularPartData> parts, List<ConnectionData> connections) {
        this(name, uuid, pos, min, max, hpRatio, parts, connections, List.of(), BlueprintMeta.EMPTY);
    }

    public VehicleData(String name, UUID uuid,
                       Vec3 pos, Vec3 min, Vec3 max,
                       float hpRatio, Map<String, RegularPartData> parts, List<ConnectionData> connections,
                       BlueprintMeta meta) {
        this(name, uuid, pos, min, max, hpRatio, parts, connections, List.of(), meta);
    }

    public VehicleData(String name, UUID uuid,
                       Vec3 pos, Vec3 min, Vec3 max,
                       float hpRatio, Map<String, RegularPartData> parts, List<ConnectionData> connections,
                       List<TrackLinkData> trackLinks, BlueprintMeta meta) {
        this(name, uuid, pos, min, max, hpRatio, parts, connections, trackLinks, meta, false);
    }

    /**
     * 完整构造入口。
     *
     * @param splitFragment 分裂残件标记；见 {@link #splitFragment}
     */
    public VehicleData(String name, UUID uuid,
                       Vec3 pos, Vec3 min, Vec3 max,
                       float hpRatio, Map<String, RegularPartData> parts, List<ConnectionData> connections,
                       List<TrackLinkData> trackLinks, BlueprintMeta meta, boolean splitFragment) {
        this.name = name;
        this.uuid = uuid;
        this.pos = pos;
        this.min = min;
        this.max = max;
        this.hpRatio = hpRatio;
        this.splitFragment = splitFragment;
        this.parts = parts;
        this.connections = connections;
        this.trackLinks = trackLinks == null ? List.of() : List.copyOf(trackLinks);
        this.meta = meta != null ? meta : BlueprintMeta.EMPTY;
    }

    /**
     * 把数组形状的零件列表按位置顺序收成映射。
     *
     * <p>键由 DTO 自己的 {@code uuid} 派生，数组里没有第二份身份可写。键序即安装序。</p>
     *
     * @param list 数组形状的零件
     * @return 新映射，键序即列表顺序
     * @throws IllegalArgumentException 出现重复的零件 uuid
     */
    private static Map<String, RegularPartData> indexParts(List<RegularPartData> list) {
        LinkedHashMap<String, RegularPartData> ordered = LinkedHashMap.newLinkedHashMap(list.size());
        for (RegularPartData part : list) {
            if (ordered.put(part.uuid, part) != null) {
                throw new IllegalArgumentException("parts 里出现重复的部件 uuid: " + part.uuid);
            }
        }
        return ordered;
    }

    /**
     * 把历史的对象形状收成映射。
     *
     * <p>对象键是 DTO 里 {@code uuid} 的副本，读取时忽略并改用 DTO 的 {@code uuid}：身份只有一份。
     * 键序不是持久契约，因此按零件 uuid 的字符串全序建立一次确定性基线——排序只看零件身份，
     * 文件把键写成什么都不影响结果；历史安装序没有被保存过，无法从这份数据恢复。</p>
     *
     * @param legacy 历史形状的「UUID → 零件」对象
     * @return 新映射，按零件 uuid 全序排列
     * @throws IllegalArgumentException 出现重复的零件 uuid
     */
    private static Map<String, RegularPartData> indexLegacyParts(Map<String, RegularPartData> legacy) {
        List<RegularPartData> list = new ArrayList<>(legacy.values());
        list.sort(Comparator.comparing(part -> part.uuid));
        return indexParts(list);
    }

    /**
     * 将载具数据打包为方便传输与读取的VehicleData
     *
     * @param vehicle 载具实例
     */
    public VehicleData(VehicleCore vehicle) {
        this.name = vehicle.name;
        this.uuid = vehicle.getUuid();
        this.pos = vehicle.getPosition();
        AABB aabb = vehicle.getAABB();
        this.min = aabb.getMinPosition().subtract(pos);
        this.max = aabb.getMaxPosition().subtract(pos);
        // 血量以比例持久化，避免内容包调整部件耐久上限后存档血量失真
        this.hpRatio = vehicle.getMaxHp() > 0f
                ? Math.clamp(vehicle.getHp() / vehicle.getMaxHp(), 0f, 1f)
                : 1f;
        this.parts = vehicle.getPartData();
        this.connections = vehicle.getConnectionData();
        this.trackLinks = vehicle.trackLinkData();
        // 由载具实例构造的数据不带元信息，只有抄录 / 取出时才写入
        this.meta = BlueprintMeta.EMPTY;
        this.splitFragment = vehicle.isSplitFragment();
    }

    /**
     * 查找放置锚点与朝向的参考根子零件（主线程）。总质量相同时取最早安装的部件。
     *
     * @param level 用于解析部件类型、变体与子零件质量的世界
     * @return 最大质量部件的根子零件数据
     * @throws IllegalArgumentException 当找不到有效的最大质量部件根子零件时
     */
    public SubPartData findPlacementReferenceRoot(Level level) {
        RegularPartData rootPart = null;
        String rootName = null;
        float maxMass = Float.NEGATIVE_INFINITY;
        for (RegularPartData part : parts.values()) {
            RegularPartType type = RegularPartType.get(level, part.registryKey);
            VariantAttr variant = type == null ? null : type.getVariant(part.variant);
            if (variant == null) continue;
            float mass = 0f;
            for (SubPartAttr attr : variant.getSubParts().values()) mass += attr.getMass();
            if (rootPart == null || mass > maxMass) {
                maxMass = mass;
                rootPart = part;
                rootName = variant.getRootSubPartName();
            }
        }
        if (rootPart == null || rootName == null || !rootPart.subParts.containsKey(rootName)) {
            throw new IllegalArgumentException("找不到有效的载具放置参考根子零件");
        }
        return rootPart.subParts.get(rootName);
    }

    /**
     * 在指定坐标系中合成整车物理碰撞形状的 AABB（主线程）。
     * 子零件使用数据中记录的位姿，与是否调用过 {@link #rebased()} 无关。
     *
     * @param level 用于解析部件类型、变体及物理碰撞形状的世界
     * @param sourceOrigin 所求坐标系的原点，在载具数据坐标系中的位置
     * @param sourceToFrame 将载具数据坐标系的方向旋转到所求坐标系的四元数
     * @return 在所求坐标系的 XYZ 轴上对齐的整车碰撞包围盒
     */
    public AABB computeCollisionBounds(Level level, Vector3f sourceOrigin, Quaternion sourceToFrame) {
        Vector3f min = new Vector3f(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        BoundingBox box = new BoundingBox();
        Vector3f boxMin = new Vector3f();
        Vector3f boxMax = new Vector3f();
        Vector3f childPosition = new Vector3f();
        Quaternion childRotation = new Quaternion();
        Matrix3f frameAxes = sourceToFrame.toRotationMatrix();
        for (RegularPartData part : parts.values()) {
            RegularPartType type = RegularPartType.get(level, part.registryKey);
            VariantAttr variant = type.getVariant(part.variant);
            for (Map.Entry<String, SubPartData> subEntry : part.subParts.entrySet()) {
                SubPartAttr attr = variant.getSubParts().get(subEntry.getKey());
                PosRotVelVel pose = subEntry.getValue().posRotVelVel;
                Vector3f position = frameAxes.mult(pose.position().subtract(sourceOrigin), null);
                Quaternion rotation = sourceToFrame.mult(SparkMathKt.toBQuaternion(pose.rotation()));
                Matrix3f subPartAxes = rotation.toRotationMatrix();
                // 逐个子形状换基；旋转 compound 的局部总盒会把空隙也算进接地高度。
                for (ChildCollisionShape child : attr.getCollisionShape(variant).listChildren()) {
                    subPartAxes.mult(child.copyOffset(childPosition), childPosition).addLocal(position);
                    rotation.mult(child.copyRotation(childRotation), childRotation);
                    child.getShape().boundingBoxWithoutRecalculate(childPosition, childRotation.toRotationMatrix(), box);
                    box.getMin(boxMin);
                    box.getMax(boxMax);
                    min.set(Math.min(min.x, boxMin.x), Math.min(min.y, boxMin.y), Math.min(min.z, boxMin.z));
                    max.set(Math.max(max.x, boxMax.x), Math.max(max.y, boxMax.y), Math.max(max.z, boxMax.z));
                }
            }
        }
        return new AABB(min.x, min.y, min.z, max.x, max.y, max.z);
    }

    /**
     * 将载具数据序列化为 JSON 字符串
     */
    public static String serializeToJsonString(VehicleData vehicleData) {
        JsonElement encoded = VehicleData.CODEC.encodeStart(JsonOps.INSTANCE, vehicleData)
                .getOrThrow(IllegalArgumentException::new);
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        return gson.toJson(encoded);
    }

    public static void serializeVehicleDataToJson(VehicleData vehicleData, File filePath) throws IOException {
        // 将 JSON 字符串写入文件
        try (FileWriter fileWriter = new FileWriter(filePath)) {
            fileWriter.write(serializeToJsonString(vehicleData));
        }
    }

    /**
     * 从 JSON 字符串解析载具数据。
     *
     * <p>客户端蓝图库读取本地文件时使用。解析失败返回 {@link Optional#empty()}，由调用方降级为
     * 「错误条目」，不向上抛异常。</p>
     *
     * @param json JSON 文本
     * @return 解析结果，失败为空
     */
    public static Optional<VehicleData> parseFromJson(String json) {
        try {
            JsonElement element = JsonParser.parseString(json);
            return CODEC.parse(JsonOps.INSTANCE, element).result();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * 返回坐标归一化副本：载具位置归零、子零件坐标同步平移、线速度与角速度清零。
     *
     * <p>所有载具物品（收纳 / 蓝图）都应经过本方法：数据以原点为基准便于移植，且放出来时静止。</p>
     *
     * <p><b>子零件坐标必须随 {@code pos} 一起平移</b>：{@link SubPartData#getPosRotVelVel()} 记录的是
     * 绝对世界坐标，而 {@code VehicleCore.setPos} 按「目标位置 − 当前 {@code pos}」的相对量移动物理体。
     * 若只把 {@code pos} 归零而不平移子零件，重建后的相对位移会叠加抄录点坐标，载具会被推到错误位置
     * （表现为服务端无碰撞、客户端不可见）。平移后 {@code pos} 与子零件坐标都以原点为基准，相对关系不变。</p>
     *
     * @return 归一化坐标后的新实例，其余状态原样保留
     */
    public VehicleData rebased() {
        return rebased(true);
    }

    /**
     * 生成以载具中心为原点的放置副本，实车与蓝图各自选择弹痕策略。
     * @param keepDecals 实车收纳为真，蓝图为假。
     * @return 不修改源数据的放置快照。
     */
    private VehicleData rebased(boolean keepDecals) {
        Vector3f offset = PhysicsHelperKt.toBVector3f(pos);
        Map<String, RegularPartData> rebasedParts = LinkedHashMap.newLinkedHashMap(parts.size());
        for (Map.Entry<String, RegularPartData> entry : parts.entrySet()) {
            RegularPartData part = entry.getValue();
            // 子零件坐标平移 + 速度归零（放出来的载具不应带残余动量）
            Map<String, SubPartData> rebasedSubParts = new HashMap<>(part.subParts.size());
            for (Map.Entry<String, SubPartData> subEntry : part.subParts.entrySet()) {
                SubPartData sub = subEntry.getValue();
                PosRotVelVel pose = sub.getPosRotVelVel();
                rebasedSubParts.put(subEntry.getKey(), new SubPartData(
                        sub.getId(),
                        sub.getDurabilityRatio(),
                        new PosRotVelVel(
                                pose.position().subtract(offset, new Vector3f()),
                                pose.rotation(),
                                new Vector3f(),
                                new Vector3f()
                        ),
                        sub.customConnectors,
                        sub.getConnectorData(),
                        sub.getSubsystemData()
                ));
            }
            rebasedParts.put(entry.getKey(), new RegularPartData(
                    part.registryKey,
                    part.name,
                    part.uuid,
                    part.variant,
                    part.assemblingProgress,
                    part.sharedDurabilityRatio,
                    part.materialAssemblingProgress,
                    part.assembling,
                    part.destroyed,
                    part.destroyTime,
                    part.textureName,
                    rebasedSubParts,
                    part.staleness, keepDecals ? part.hitDecals : List.of()
            ));
        }
        // 收纳 / 抄录出来的副本重新放置时一律是整车，不继承分裂残件身份
        return new VehicleData(name, uuid, Vec3.ZERO, min, max, hpRatio, rebasedParts, connections,
                trackLinks, meta, false);
    }

    /**
     * 生成蓝图放置快照，坐标归中、血量比例归满，清空弹痕和履带的内容物状态。
     *
     * <p>「骨架」语义由放置时的 {@code readAdditionalData=false} 保证（进度、材料进度、耐久比例与
     * 连接器 / 子系统数据都不读），蓝图快照保留这些字段的原值。</p>
     *
     * <p>履带走 {@link TrackLinkData#asPlan()}：材料状态清空、相位归零，放出来是 0/N 的方案，
     * 装配完成后由焊枪扣 N 节建成。装配体物品（收纳）走 {@link #rebased()}，原样保留真实状态。</p>
     *
     * @return 归一化后的新实例
     */
    public VehicleData normalized() {
        VehicleData rebased = rebased(false);
        List<TrackLinkData> plannedTracks = rebased.trackLinks.stream()
                .map(TrackLinkData::asPlan)
                .toList();
        return new VehicleData(rebased.name, rebased.uuid, rebased.pos, rebased.min, rebased.max,
                1f, rebased.parts, rebased.connections, plannedTracks, rebased.meta, false);
    }

    /**
     * 按结构车位声明的磨损区间抽样，返回写入抽样结果的新实例（主线程）。
     *
     * <p>纯数据变换：源实例与 {@code parts} 里的任何 DTO、NBT 标签都不被修改，抽样结果全部落在
     * 新对象上。调用方因此可以把模板实例（{@code MMDynamicRes.TEMPLATES} 里那一份，同时被
     * 创造栏预览、蓝图库与之后的每一次生成共享）当作只读输入。</p>
     *
     * <p>抽样分两层：耐久与侵蚀各在车辆级抽一次，之后逐零件在车辆级取值附近抖动并夹回作者
     * 给的区间。零件迭代序取 {@link #parts} 的键序，也就是模板 {@code parts} 数组的元素序，因此同一份
     * 输入配同一个 {@code random} 逐字段可重放。区间、抖动幅度与两条轴的独立抽样见
     * {@link WearSpec}。</p>
     *
     * <p>写入的字段：子零件耐久比例、共享耐久比例、陈旧度、组装进度、材料供给进度、子系统的
     * {@code durability_ratio}、连接点的 {@code integrity_ratio}，以及整车 {@code hp_ratio}。
     * {@code destroyed} / {@code destroy_time} / {@code assembling} / {@code texture_name} /
     * {@code track_links} 保持模板值——摧毁状态与零部件自己的耐久无关，骨架形态是模板内容。</p>
     *
     * <p>省掉某一轴时该轴整体保持模板值，且不消耗随机数：只声明 {@code staleness} 的车位不会
     * 因为多写一条区间而改变耐久。</p>
     *
     * @param level  用于查零件手动组装清单（决定材料档位）的维度，配方索引须已就绪
     * @param spec   该车位的磨损区间，至少一条轴非空
     * @param random 抽样源，由调用方按世界种子、车位坐标与模板 id 派生以保证失败重试可重放
     * @return 写入抽样结果的新实例，零件安装序与源一致
     */
    public VehicleData withWear(Level level, WearSpec spec, RandomSource random) {
        Optional<WearSpec.Range> durabilityRange = spec.durability();
        Optional<WearSpec.Range> stalenessRange = spec.staleness();
        // 车辆级抽样顺序是契约：先耐久、后侵蚀，各一次；未声明的轴不消耗随机数。
        float vehicleDurability = 0f;
        if (durabilityRange.isPresent()) vehicleDurability = durabilityRange.get().sample(random);
        float vehicleStaleness = 0f;
        if (stalenessRange.isPresent()) vehicleStaleness = stalenessRange.get().sample(random);

        Map<String, RegularPartData> wornParts = LinkedHashMap.newLinkedHashMap(parts.size());
        for (Map.Entry<String, RegularPartData> entry : parts.entrySet()) {
            RegularPartData part = entry.getValue();
            // 逐件抖动顺序同样是契约：先耐久、后侵蚀。
            float partDurability = durabilityRange.isPresent()
                    ? durabilityRange.get().jitter(vehicleDurability, random)
                    : part.sharedDurabilityRatio;
            float partStaleness = stalenessRange.isPresent()
                    ? stalenessRange.get().jitter(vehicleStaleness, random)
                    : part.staleness;
            wornParts.put(entry.getKey(), wearPart(level, part, partDurability, partStaleness,
                    durabilityRange.isPresent()));
        }
        return new VehicleData(name, uuid, pos, min, max,
                durabilityRange.isPresent() ? vehicleDurability : hpRatio,
                wornParts, connections, trackLinks, meta);
    }

    /**
     * 把一件零件的抽样结果写进新的 {@link RegularPartData}。
     *
     * @param level          用于查手动组装清单的维度
     * @param part           源零件数据，只读
     * @param durability     件级耐久比例，落在该车位声明的耐久区间内
     * @param staleness      件级陈旧度，落在该车位声明的侵蚀区间内
     * @param wearDurability {@code false} 表示耐久轴未声明，耐久相关字段整体保持模板值
     * @return 写入结果的新零件数据；子零件映射与其中的标签都已重建
     */
    private static RegularPartData wearPart(Level level, RegularPartData part, float durability,
                                            float staleness, boolean wearDurability) {
        float assemblingProgress = part.assemblingProgress;
        int materialProgress = part.materialAssemblingProgress;
        Map<String, SubPartData> subParts = part.subParts;
        if (wearDurability) {
            int totalMaterials = manualMaterialCount(level, part.registryKey);
            if (totalMaterials > 0) {
                // 材料档位是耐久的下取整，组装进度由档位给出：与运行期敲到同一耐久比例的账一致
                materialProgress = RegularPart.getMaterialTierByDurabilityRatio(durability, totalMaterials);
                assemblingProgress = (float) materialProgress / totalMaterials;
            } else {
                // 没有手动组装清单时进度直接跟随耐久比例，与运行期换算一致；材料进度无意义，保留模板值
                assemblingProgress = durability;
            }
            subParts = wearSubParts(part.subParts, durability);
        }
        return new RegularPartData(part.registryKey, part.name, part.uuid, part.variant,
                assemblingProgress, wearDurability ? durability : part.sharedDurabilityRatio,
                materialProgress, part.assembling, part.destroyed, part.destroyTime,
                part.textureName, subParts, staleness, part.hitDecals);
    }

    /**
     * 查零件型号的手动组装清单材料条数。
     *
     * @param level       用于区分客户端 / 服务端配方索引的维度
     * @param registryKey 零件型号注册名
     * @return 材料条数；该型号没有配方或索引未就绪时为 {@code 0}
     */
    private static int manualMaterialCount(Level level, ResourceLocation registryKey) {
        RecipeHolder<PartFabricatingRecipe> holder = MMDynamicRes.getPartRecipe(level, registryKey);
        return holder == null ? 0 : holder.value().getManualAssembleIngredientList().size();
    }

    /**
     * 重建子零件映射：耐久比例改成件级抽样值，连接点与子系统的标签各复制一份后覆写比例。
     *
     * <p>标签必须复制。{@link SubPartData} 里的映射表虽然可以另建，标签对象本身仍与模板共享
     * 引用，就地 {@code putFloat} 会改到 {@code MMDynamicRes.TEMPLATES} 里那一份，污染预览、
     * 蓝图库与之后的每一次生成。</p>
     *
     * @param source     源子零件映射，只读
     * @param durability 件级耐久比例
     * @return 新映射，键序与源一致
     */
    private static Map<String, SubPartData> wearSubParts(Map<String, SubPartData> source, float durability) {
        Map<String, SubPartData> worn = LinkedHashMap.newLinkedHashMap(source.size());
        for (Map.Entry<String, SubPartData> entry : source.entrySet()) {
            SubPartData sub = entry.getValue();
            worn.put(entry.getKey(), new SubPartData(sub.id, durability, sub.posRotVelVel, sub.customConnectors,
                    withRatio(sub.connectorData, AbstractConnector.TAG_INTEGRITY_RATIO, durability),
                    withRatio(sub.subsystemData, AbstractSubsystem.TAG_DURABILITY_RATIO, durability)));
        }
        return worn;
    }

    /**
     * 复制一份标签映射并把比例写进每个标签。
     *
     * @param source 源映射，只读
     * @param key    比例在标签里的键名
     * @param ratio  写入的比例
     * @return 新映射，键序与源一致
     */
    private static Map<String, CompoundTag> withRatio(Map<String, CompoundTag> source, String key, float ratio) {
        Map<String, CompoundTag> rewritten = LinkedHashMap.newLinkedHashMap(source.size());
        for (Map.Entry<String, CompoundTag> entry : source.entrySet()) {
            CompoundTag copy = entry.getValue().copy();
            copy.putFloat(key, ratio);
            rewritten.put(entry.getKey(), copy);
        }
        return rewritten;
    }

    /**
     * 现场统计设计质量（满配口径，不含进度折算）。
     *
     * <p>按 {@code RegularPartData.registryKey + variant} 查 {@link RegularPartType} → {@link VariantAttr}，
     * 遍历其子零件累加 {@link SubPartAttr#getMass()}。纯查表，<b>不实例化物理体</b>，服务端可用。</p>
     *
     * @param level 用于区分客户端 / 服务端注册表
     * @return 设计总质量；零件缺失时跳过该项
     */
    public float computeDesignMass(Level level) {
        float mass = 0f;
        for (RegularPartData part : parts.values()) {
            RegularPartType partType = RegularPartType.get(level, part.registryKey);
            if (partType == null) continue;
            VariantAttr variant = partType.getVariant(part.variant);
            if (variant == null) continue;
            for (SubPartAttr subPart : variant.getSubParts().values()) {
                mass += subPart.getMass();
            }
        }
        return mass;
    }

    /**
     * 校验载具数据是否可作为蓝图使用。
     *
     * <p>校验零件非空、坐标有限、UUID 合法、零件类型与变体已注册及连接端点存在。本方法<b>不抛异常</b>，返回空列表表示通过；
     * 空列表以外一律拒绝，不做「部分生成」。</p>
     *
     * @param level 用于注册表与配方查询
     * @return 问题列表，空表示通过
     */
    public List<BlueprintProblem> validate(Level level) {
        List<BlueprintProblem> problems = new ArrayList<>();

        // 结构：parts 非空
        if (parts.isEmpty()) {
            problems.add(BlueprintProblem.invalidValue("parts 为空"));
            return problems;
        }

        // 存储的 min/max 是兼容缓存，不参与蓝图有效性判定。
        checkFiniteVec(problems, "pos", pos);

        Set<UUID> partUuids = new HashSet<>(parts.size());
        for (Map.Entry<String, RegularPartData> entry : parts.entrySet()) {
            RegularPartData part = entry.getValue();

            // UUID 可解析
            try {
                partUuids.add(UUID.fromString(part.uuid));
            } catch (IllegalArgumentException e) {
                problems.add(BlueprintProblem.invalidValue("非法 uuid: " + part.uuid));
            }

            // 注册表：零件类型与变体必须存在
            RegularPartType partType = RegularPartType.get(level, part.registryKey);
            if (partType == null) {
                problems.add(BlueprintProblem.missingPartType(part.registryKey.toString()));
                continue;
            }
            if (partType.getVariant(part.variant) == null) {
                problems.add(BlueprintProblem.missingVariant(part.registryKey + "#" + part.variant));
            }
        }

        // 结构：connections 引用的零件必须存在
        for (ConnectionData connection : connections) {
            if (!partUuids.contains(connection.partUuidA)) {
                problems.add(BlueprintProblem.invalidValue("连接引用了不存在的零件: " + connection.partUuidA));
            }
            if (!partUuids.contains(connection.partUuidS)) {
                problems.add(BlueprintProblem.invalidValue("连接引用了不存在的零件: " + connection.partUuidS));
            }
        }

        return problems;
    }

    /** 检查坐标向量是否为有限值且不超过坐标上限 */
    private static void checkFiniteVec(List<BlueprintProblem> problems, String field, Vec3 vec) {
        if (vec == null) {
            problems.add(BlueprintProblem.invalidValue(field + " 为空"));
            return;
        }
        if (!isFinite(vec.x) || !isFinite(vec.y) || !isFinite(vec.z)) {
            problems.add(BlueprintProblem.invalidValue(field + " 非有限值: " + vec));
        }
    }

    private static boolean isFinite(double value) {
        return Double.isFinite(value) && Math.abs(value) <= MAX_COORDINATE;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VehicleData that)) return false;
        return Float.compare(hpRatio, that.hpRatio) == 0 && Objects.equals(name, that.name) && Objects.equals(uuid, that.uuid) && Objects.equals(pos, that.pos) && Objects.equals(min, that.min) && Objects.equals(max, that.max) && Objects.equals(parts, that.parts) && Objects.equals(connections, that.connections);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, uuid, pos, min, max, hpRatio, parts, connections);
    }

    /**
     * 在模板与文件导入边界剥离实车弹痕，保留作者指定的坐标、初始耐久与履带内容。
     * @return 无弹痕的快照，输入已无痕时直接复用。
     */
    public VehicleData withoutHitDecals() {
        if (parts.values().stream().noneMatch(p -> !p.hitDecals.isEmpty())) return this;
        Map<String, RegularPartData> clean = LinkedHashMap.newLinkedHashMap(parts.size());
        parts.forEach((key, p) -> clean.put(key, p.hitDecals.isEmpty() ? p : new RegularPartData(
                p.registryKey, p.name, p.uuid, p.variant, p.assemblingProgress, p.sharedDurabilityRatio,
                p.materialAssemblingProgress, p.assembling, p.destroyed, p.destroyTime,
                p.textureName, p.subParts, p.staleness)));
        return new VehicleData(name, uuid, pos, min, max, hpRatio, clean, connections, trackLinks, meta, splitFragment);
    }

    public VehicleData withNewName(String name) {
        return new VehicleData(name, uuid, pos, min, max, hpRatio, parts, connections, trackLinks, meta,
                splitFragment);
    }

    /**
     * 为一次独立放置分配新的载具和部件身份，保留安装序及快照状态。
     * 读档、网络同步和拆装沿用原部件身份，不经过此入口。
     */
    public VehicleData instantiate(Level level) {
        return instantiate(level, pos, min, max, pose -> new PosRotVelVel(pose.position().clone(),
                new Quaternionf(pose.rotation()), pose.linearVel().clone(), pose.angularVel().clone()));
    }

    /** 放置时在同一次复制中变换位姿。所有引用按 DTO 内的 UUID 解析，载具和部件各有自己的身份域。 */
    public VehicleData instantiate(Level level, Vec3 position, Vec3 lower, Vec3 upper,
                                   UnaryOperator<PosRotVelVel> transform) {
        Map<UUID, UUID> ids = HashMap.newHashMap(parts.size());
        for (RegularPartData part : parts.values()) {
            UUID old = UUID.fromString(part.uuid);
            if (ids.putIfAbsent(old, UUID.randomUUID()) != null)
                throw new IllegalArgumentException("Duplicate part UUID: " + old);
        }
        Map<UUID, UUID> partIds = Map.copyOf(ids);
        Map<String, RegularPartData> placed = LinkedHashMap.newLinkedHashMap(parts.size());
        for (RegularPartData part : parts.values()) {
            String id = partIds.get(UUID.fromString(part.uuid)).toString();
            RegularPartType type = RegularPartType.get(level, part.registryKey);
            VariantAttr variant = type == null ? null : type.getVariant(part.variant);
            if (variant == null) throw new IllegalArgumentException("Unknown vehicle part: " + part.registryKey + "/" + part.variant);
            Map<String, SubPartData> children = LinkedHashMap.newLinkedHashMap(part.subParts.size());
            part.subParts.forEach((name, sub) -> {
                SubPartAttr child = variant.subParts.get(name);
                if (child == null) throw new IllegalArgumentException("Unknown SubPart: " + part.registryKey + "/" + name);
                children.put(name, sub.forPlacement(transform.apply(sub.posRotVelVel), child.subsystems, partIds));
            });
            placed.put(id, new RegularPartData(part.registryKey, part.name, id, part.variant, part.assemblingProgress,
                    part.sharedDurabilityRatio, part.materialAssemblingProgress, part.assembling, part.destroyed,
                    part.destroyTime, part.textureName, children, part.staleness, part.hitDecals));
        }

        List<ConnectionData> edges = new ArrayList<>(connections.size());
        for (ConnectionData edge : connections) {
            edges.add(new ConnectionData(requirePart(partIds, edge.partUuidA), edge.subPartNameA, edge.advConnectorName, edge.posRotA,
                    requirePart(partIds, edge.partUuidS), edge.subPartNameS, edge.simpleConnectorName, edge.posRotS));
        }
        UnaryOperator<TrackMemberRef> remap = ref ->
                new TrackMemberRef(requirePart(partIds, ref.partUuid()), ref.subPartName());
        List<TrackLinkData> tracks = new ArrayList<>(trackLinks.size());
        for (TrackLinkData link : trackLinks) {
            tracks.add(new TrackLinkData(remap.apply(link.sprocket()), link.members().stream().map(remap).toList(),
                    link.sectionFill(), link.torn(), link.sectorPhase(), link.clockwise(), link.trackType(), link.linkCount()));
        }
        return new VehicleData(name, UUID.randomUUID(), position, lower, upper, hpRatio, placed, edges, tracks, meta, false);
    }

    private static UUID requirePart(Map<UUID, UUID> partIds, UUID original) {
        UUID id = partIds.get(original);
        if (id == null) throw new IllegalArgumentException("Missing referenced part: " + original);
        return id;
    }

    /** 只替换宿主身份，保留部件身份。独立放置使用 {@link #instantiate(Level)}。 */
    public VehicleData withNewUUID(UUID uuid) {
        return new VehicleData(name, uuid, pos, min, max, hpRatio, parts, connections,
                trackLinks, meta, splitFragment);
    }

    /**
     * 附加元信息，不可变风格。
     *
     * <p>跨网络载荷以独立字段携带 meta，服务端须先 {@code withMeta(payload.meta())} 再归一化。</p>
     *
     * @param meta 元信息
     * @return 附带该元信息的新实例
     */
    public VehicleData withMeta(BlueprintMeta meta) {
        return new VehicleData(name, uuid, pos, min, max, hpRatio, parts, connections, trackLinks, meta,
                splitFragment);
    }
}
