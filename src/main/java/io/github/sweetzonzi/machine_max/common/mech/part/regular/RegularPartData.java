package io.github.sweetzonzi.machine_max.common.mech.part.regular;

import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartData;
import io.github.sweetzonzi.machine_max.common.mech.part.PartStaleness;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.part.data.SubPartData;
import lombok.Getter;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 普通部件的动态存档 DTO，包含公共实例状态与制造进度。
 *
 * <p>同一份 DTO 可用于收纳物品的完整恢复或蓝图的骨架恢复；是否采用库存、损伤和制造进度
 * 由 {@link io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode} 决定，不能由数据是否归一化推断。</p>
 * <p>JSON 和网络编码均按普通部件的固定布局处理，不含扩展种类判别字段。
 * 通用存档入口应经 {@link io.github.sweetzonzi.machine_max.common.mech.part.PartFactory} 选择注册的专用 Codec。</p>
 */
@Getter
public class RegularPartData extends AbstractPartData {
    public final Map<String, List<HitDecal>> hitDecals;
    public final float assemblingProgress;//部件的组装进度
    public final int materialAssemblingProgress;//部件的材料供给进度
    public final boolean assembling;//部件是否仍处于组装形态（骨架）
    public final boolean destroyed;//部件是否处于摧毁倒计时
    public final int destroyTime;//剩余摧毁倒计时（tick）

    /**
     * 普通部件 JSON 存档 Codec，保留可选制造与涂装字段的默认值。
     * <p>解码只生成 DTO，不要求定义已经发布，也不分配刚体；实际恢复前由工厂预检型号、变体和 UUID。</p>
     */
    public static final Codec<RegularPartData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("registry_key").forGetter(RegularPartData::getRegistryKey),
            Codec.STRING.fieldOf("name").forGetter(RegularPartData::getName),
            Codec.STRING.fieldOf("uuid").forGetter(RegularPartData::getUuid),
            Codec.STRING.fieldOf("variant").forGetter(RegularPartData::getVariant),
            Codec.FLOAT.optionalFieldOf("assembling_progress", 1f).forGetter(RegularPartData::getAssemblingProgress),
            Codec.FLOAT.optionalFieldOf("shared_durability_ratio", 1f).forGetter(RegularPartData::getSharedDurabilityRatio),
            Codec.INT.optionalFieldOf("material_assembling_progress", 99999).forGetter(RegularPartData::getMaterialAssemblingProgress),
            Codec.BOOL.optionalFieldOf("assembling", false).forGetter(RegularPartData::isAssembling),
            Codec.BOOL.optionalFieldOf("destroyed", false).forGetter(RegularPartData::isDestroyed),
            Codec.INT.optionalFieldOf("destroy_time", 0).forGetter(RegularPartData::getDestroyTime),
            Codec.STRING.optionalFieldOf("texture_name", "default").forGetter(RegularPartData::getTextureName),
            SubPartData.MAP_CODEC.fieldOf("sub_parts").forGetter(RegularPartData::getSubParts),
            Codec.floatRange(0f, 1f).optionalFieldOf("staleness", 0f).forGetter(RegularPartData::getStaleness),
            HitDecal.Palette.GROUPS.optionalFieldOf("hit_decals", Map.of()).forGetter(RegularPartData::getHitDecals)
    ).apply(instance, RegularPartData::new));

    /**
     * 按调用方字符串键保存普通部件 DTO；键与 DTO 内部 UUID 是否对应由装配体入口处理。
     */
    public static final Codec<Map<String, RegularPartData>> MAP_CODEC = Codec.unboundedMap(Codec.STRING, CODEC);

    /**
     * 单个普通部件的固定字段序网络编码；读写必须同步维护，不支持直接写入扩展种类 DTO。
     * <p>UUID 字段以双 long 传输（16 字节），字段本身仍是 String，编解码时做 String ↔ UUID 转换。
     * JSON 落盘/蓝图走 {@link #CODEC}，保持字符串 UUID 不变。</p>
     */
    public static final StreamCodec<RegistryFriendlyByteBuf, RegularPartData> STREAM_CODEC = new StreamCodec<>() {

        /**
         * 按单部件固定字段序读取 DTO，不创建实例或应用恢复策略。
         */
        @Override
        public @NotNull RegularPartData decode(RegistryFriendlyByteBuf buffer) {
            ResourceLocation registryKey = buffer.readResourceLocation();
            String name = buffer.readUtf();
            String uuid = buffer.readUUID().toString();
            String variant = buffer.readUtf();
            float assemblingProgress = buffer.readFloat();
            float sharedDurabilityRatio = buffer.readFloat();
            int materialAssemblingProgress = buffer.readInt();
            boolean assembling = buffer.readBoolean();
            boolean destroyed = buffer.readBoolean();
            int destroyTime = buffer.readInt();
            String textureName = buffer.readUtf();
            var subParts = SubPartData.MAP_STREAM_CODEC.decode(buffer);
            float staleness = buffer.readFloat();
            return new RegularPartData(registryKey, name, uuid, variant, assemblingProgress, sharedDurabilityRatio,
                    materialAssemblingProgress, assembling, destroyed, destroyTime, textureName, subParts, staleness);
        }

        /**
         * 写出单部件全部动态字段，与单部件解码器逐字段对应。
         */
        @Override
        public void encode(RegistryFriendlyByteBuf buffer, @NotNull RegularPartData value) {
            buffer.writeResourceLocation(value.registryKey);
            buffer.writeUtf(value.name);
            buffer.writeUUID(UUID.fromString(value.uuid));
            buffer.writeUtf(value.variant);
            buffer.writeFloat(value.assemblingProgress);
            buffer.writeFloat(value.sharedDurabilityRatio);
            buffer.writeInt(value.materialAssemblingProgress);
            buffer.writeBoolean(value.assembling);
            buffer.writeBoolean(value.destroyed);
            buffer.writeInt(value.destroyTime);
            buffer.writeUtf(value.textureName);
            SubPartData.MAP_STREAM_CODEC.encode(buffer, value.subParts);
            buffer.writeFloat(value.staleness);
            // 结构登记和蓝图只传结构，战损由订阅快照发送。
        }
    };


    /**
     * 保存解码得到的普通部件动态字段；不复制子零件映射，也不修改或清空保存的资源状态。
     * <p>材料和组装进度在实例恢复时按模式处理，此处保留原始数值以供重复构造与数据往返。</p>
     */
    public RegularPartData(
            ResourceLocation registryKey,
            String name,
            String uuid,
            String variant,
            float assemblingProgress,
            float sharedDurabilityRatio,
            int materialAssemblingProgress,
            boolean assembling,
            boolean destroyed,
            int destroyTime,
            String textureName,
            Map<String, SubPartData> subParts,
            float staleness) {
        this(registryKey, name, uuid, variant, assemblingProgress, sharedDurabilityRatio, materialAssemblingProgress,
                assembling, destroyed, destroyTime, textureName, subParts, staleness, Map.of());
    }

    /** 构造含实车战损的完整状态。子件名与本次快照核对，读档后再核对模型声明。 */
    public RegularPartData(ResourceLocation registryKey, String name, String uuid, String variant,
                           float assemblingProgress, float sharedDurabilityRatio, int materialAssemblingProgress,
                           boolean assembling, boolean destroyed, int destroyTime, String textureName,
                           Map<String, SubPartData> subParts, float staleness, Map<String, List<HitDecal>> hitDecals) {
        super(registryKey, name, uuid, variant, sharedDurabilityRatio, textureName, subParts,
                PartStaleness.requireValid(staleness));
        this.assemblingProgress = assemblingProgress;
        this.materialAssemblingProgress = materialAssemblingProgress;
        this.assembling = assembling;
        this.destroyed = destroyed;
        this.destroyTime = destroyTime;
        var groups = new java.util.LinkedHashMap<String, List<HitDecal>>();
        hitDecals.forEach((key, hits) -> {
            if (!subParts.containsKey(key) || hits.isEmpty()) return;
            int first = Math.max(0, hits.size() - HitDecal.LIMIT);
            groups.put(key, List.copyOf(hits.subList(first, hits.size())));
        });
        this.hitDecals = Map.copyOf(groups);
    }

    /**
     * 从普通部件采集公共动态状态、组装比例、材料进度、组装形态与摧毁状态。
     * <p>调用者应在宿主安排的存档阶段采集；骨架恢复所需的清空策略不在保存阶段执行。
     * 服务端采到的倒计时是权威值，未进入倒计时的部件写零。</p>
     */
    public RegularPartData(RegularPart part) {
        super(part);
        this.assemblingProgress = part.assemblingProgress;
        this.materialAssemblingProgress = part.materialProgress;
        this.assembling = part.assembling;
        this.destroyed = part.isDestroyed();
        this.destroyTime = part.getDestroyTime();
        this.hitDecals = part.getHitDecals();
    }
}
