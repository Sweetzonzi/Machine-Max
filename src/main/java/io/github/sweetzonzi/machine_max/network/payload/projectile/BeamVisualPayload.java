package io.github.sweetzonzi.machine_max.network.payload.projectile;

import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

/**
 * 光束视觉同步包（服务端 → 客户端）。
 *
 * <p>端点使用 {@code double} 传输，避免大坐标下 float32 量化导致光束偏移或宽度抖动。</p>
 */
public record BeamVisualPayload(
        ResourceKey<Level> dimension,
        int beamKey,
        byte presetOrdinal,
        boolean impacted,
        boolean stop,
        boolean scattered,
        double startX,
        double startY,
        double startZ,
        double endX,
        double endY,
        double endZ,
        float upX,
        float upY,
        float upZ,
        float normalX,
        float normalY,
        float normalZ
) implements CustomPacketPayload {

    private static final byte FLAG_IMPACTED = 1;
    private static final byte FLAG_STOP = 1 << 1;
    private static final byte FLAG_SCATTERED = 1 << 2;

    public static final CustomPacketPayload.Type<BeamVisualPayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "beam_visual")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, BeamVisualPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public BeamVisualPayload decode(RegistryFriendlyByteBuf buf) {
                    ResourceKey<Level> dimension = ResourceKey.streamCodec(Registries.DIMENSION).decode(buf);
                    int beamKey = buf.readVarInt();
                    byte presetOrdinal = buf.readByte();
                    byte flags = buf.readByte();
                    double startX = buf.readDouble();
                    double startY = buf.readDouble();
                    double startZ = buf.readDouble();
                    double endX = buf.readDouble();
                    double endY = buf.readDouble();
                    double endZ = buf.readDouble();
                    float upX = buf.readFloat();
                    float upY = buf.readFloat();
                    float upZ = buf.readFloat();
                    boolean scattered = (flags & FLAG_SCATTERED) != 0;
                    float normalX = 0f;
                    float normalY = 0f;
                    float normalZ = 0f;
                    if (scattered) {
                        normalX = buf.readFloat();
                        normalY = buf.readFloat();
                        normalZ = buf.readFloat();
                    }
                    return new BeamVisualPayload(
                            dimension,
                            beamKey,
                            presetOrdinal,
                            (flags & FLAG_IMPACTED) != 0,
                            (flags & FLAG_STOP) != 0,
                            scattered,
                            startX, startY, startZ,
                            endX, endY, endZ,
                            upX, upY, upZ,
                            normalX, normalY, normalZ
                    );
                }

                @Override
                public void encode(RegistryFriendlyByteBuf buf, BeamVisualPayload p) {
                    ResourceKey.streamCodec(Registries.DIMENSION).encode(buf, p.dimension());
                    buf.writeVarInt(p.beamKey());
                    buf.writeByte(p.presetOrdinal());
                    byte flags = 0;
                    if (p.impacted()) flags |= FLAG_IMPACTED;
                    if (p.stop()) flags |= FLAG_STOP;
                    if (p.scattered()) flags |= FLAG_SCATTERED;
                    buf.writeByte(flags);
                    buf.writeDouble(p.startX());
                    buf.writeDouble(p.startY());
                    buf.writeDouble(p.startZ());
                    buf.writeDouble(p.endX());
                    buf.writeDouble(p.endY());
                    buf.writeDouble(p.endZ());
                    buf.writeFloat(p.upX());
                    buf.writeFloat(p.upY());
                    buf.writeFloat(p.upZ());
                    if (p.scattered()) {
                        buf.writeFloat(p.normalX());
                        buf.writeFloat(p.normalY());
                        buf.writeFloat(p.normalZ());
                    }
                }
            };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
