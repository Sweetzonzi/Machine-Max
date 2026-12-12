package io.github.sweetzonzi.machine_max.common.mech.vehicle.data;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.SimpleConnector;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** 孔的结构定义。质心局部基准不随安装角变化，完整度另由 SubPartData 按名称保存。 */
public record CustomConnectorData(UUID uuid, ResourceLocation definition, PosRot offsetFromMassCenter) {
    public static final Codec<CustomConnectorData> CODEC = RecordCodecBuilder.create(i -> i.group(
            UUIDUtil.STRING_CODEC.fieldOf("uuid").forGetter(CustomConnectorData::uuid),
            ResourceLocation.CODEC.fieldOf("definition").forGetter(CustomConnectorData::definition),
            PosRot.CODEC.fieldOf("offset_from_mass_center").forGetter(CustomConnectorData::offsetFromMassCenter)
    ).apply(i, CustomConnectorData::new));

    public static final StreamCodec<FriendlyByteBuf, CustomConnectorData> STREAM_CODEC = StreamCodec.of(
            (buf, data) -> {
                buf.writeUUID(data.uuid);
                buf.writeResourceLocation(data.definition);
                PosRot.STREAM_CODEC.encode(buf, data.offsetFromMassCenter);
            }, buf -> new CustomConnectorData(buf.readUUID(), buf.readResourceLocation(), PosRot.STREAM_CODEC.decode(buf)));

    /** 仅对动态表成员调用，保存质心基准而非装配后的关节姿态。 */
    public static CustomConnectorData of(SimpleConnector hole) {
        return new CustomConnectorData(UUID.fromString(hole.name.substring("custom.".length())),
                hole.attr.definition, new PosRot(hole.offsetFromMassCenter.clone()));
    }

    /** 存档连接关系按名查找，不能使用填孔后会变化的线上序号。 */
    public String name() {
        return "custom." + uuid;
    }
}
