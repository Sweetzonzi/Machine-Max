package io.github.sweetzonzi.machine_max.network.payload.assembly;

import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.ConnectionData;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record ConnectorDetachPayload(
        UUID vehicleUuid,
        List<ConnectionData> connections,
        Map<UUID, UUID> splitVehicles
) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<ConnectorDetachPayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "connector_detach_payload")
    );
    public static final StreamCodec<FriendlyByteBuf, ConnectorDetachPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull ConnectorDetachPayload decode(@NotNull FriendlyByteBuf buffer) {
            UUID vehicleUuid = buffer.readUUID();
            List<ConnectionData> connection = buffer.readList(ConnectionData.STREAM_CODEC);
            Map<UUID, UUID> splitVehicles = buffer.readMap(UUIDUtil.STREAM_CODEC, UUIDUtil.STREAM_CODEC);
            return new ConnectorDetachPayload(vehicleUuid, connection, splitVehicles);
        }

        @Override
        public void encode(@NotNull FriendlyByteBuf buffer, @NotNull ConnectorDetachPayload value) {
            buffer.writeUUID(value.vehicleUuid);
            buffer.writeCollection(value.connections, ConnectionData.STREAM_CODEC);
            buffer.writeMap(value.splitVehicles, UUIDUtil.STREAM_CODEC, UUIDUtil.STREAM_CODEC);
        }
    };

    @Override
    public @NotNull CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 客户端主线程核对当前世界的连接点，在处理后续运行包前完成分裂登记。
     *
     * @param payload 解扣列表和分裂结果
     * @param context 接收方的世界上下文
     */
    public static void handle(ConnectorDetachPayload payload, IPayloadContext context) {
        VehicleCore vehicle = ObjectManager.getVehicle(context.player().level(), payload.vehicleUuid);
        if (vehicle == null || !ObjectManager.isVehicleRegistered(vehicle)) {
            MachineMax.LOGGER.warn("断开通知找不到已登记载具 {}", payload.vehicleUuid);
            return;
        }
        List<Pair<AbstractConnector, SimpleConnector>> connections = new ArrayList<>();
        for (ConnectionData connection : payload.connections) {
            var first = vehicle.partMap.get(connection.partUuidA);
            var second = vehicle.partMap.get(connection.partUuidS);
            var connectorA = first == null ? null : first.externalConnectors.get(
                    Pair.of(connection.subPartNameA, connection.getAdvConnectorName()));
            var connectorB = second == null ? null : second.externalConnectors.get(
                    Pair.of(connection.subPartNameS, connection.getSimpleConnectorName()));
            if (connectorA == null || !(connectorB instanceof SimpleConnector simple)) {
                MachineMax.LOGGER.error("无法断开载具 {} 上的连接 {}", payload.vehicleUuid, connection);
                return;
            }
            connections.add(Pair.of(connectorA, simple));
        }
        vehicle.detachConnections(connections, payload.splitVehicles);
    }
}
