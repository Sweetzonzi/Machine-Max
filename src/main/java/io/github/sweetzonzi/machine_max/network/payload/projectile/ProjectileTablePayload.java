package io.github.sweetzonzi.machine_max.network.payload.projectile;

import io.github.sweetzonzi.machine_max.MachineMax;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.*;

/** 连接内弹种字典。集成服的发送表和接收表各自发布，零号保留给空膛。 */
public final class ProjectileTablePayload implements CustomPacketPayload {
    public static final Type<ProjectileTablePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "projectile_table"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ProjectileTablePayload> STREAM_CODEC =
            StreamCodec.of((buf, table) -> {
                buf.writeVarInt(table.keys.length - 1);
                for (int i = 1; i < table.keys.length; i++) {
                    var key = table.keys[i];
                    buf.writeUtf(key == null ? "" : key.toString());
                }
            }, buf -> {
                int size = buf.readVarInt();
                if (size < 0 || size > buf.readableBytes() || size > 1_048_576)
                    throw new IllegalArgumentException("弹种映射表长度越界");
                var keys = new ResourceLocation[size + 1];
                for (int i = 1; i <= size; ++i) {
                    String key = buf.readUtf();
                    if (!key.isEmpty()) keys[i] = ResourceLocation.parse(key);
                }
                return new ProjectileTablePayload(keys);
            });

    private static final ProjectileTablePayload EMPTY = new ProjectileTablePayload(new ResourceLocation[1]);
    private static volatile ProjectileTablePayload server = EMPTY;
    private static volatile ProjectileTablePayload client = EMPTY;
    private final ResourceLocation[] keys;
    private final Object2IntOpenHashMap<ResourceLocation> ids;

    private ProjectileTablePayload(ResourceLocation[] keys) {
        this.keys = keys;
        ids = new Object2IntOpenHashMap<>(keys.length);
        for (int i = 1; i < keys.length; i++)
            if (keys[i] != null && ids.put(keys[i], i) != 0)
                throw new IllegalArgumentException("重复弹种 " + keys[i]);
    }

    /**
     * 内容模块完成覆盖后发布服务端表。同名保号，退役留空。
     * @param definitions 最终注册键，次序不限
     */
    public static void rebuild(Set<ResourceLocation> definitions) {
        var remaining = new TreeSet<ResourceLocation>(Comparator.comparing(ResourceLocation::getNamespace)
                .thenComparing(ResourceLocation::getPath));
        remaining.addAll(definitions);
        var slots = new ArrayList<>(Arrays.asList(server.keys));
        for (int i = 1; i < slots.size(); ++i) {
            var key = slots.get(i);
            if (key != null && !remaining.remove(key)) slots.set(i, null);
        }
        slots.addAll(remaining);
        var result = new ProjectileTablePayload(slots.toArray(ResourceLocation[]::new));
        server = result;
        var running = ServerLifecycleHooks.getCurrentServer();
        if (running != null && running.getPlayerList() != null)
            running.execute(() -> running.getPlayerList().getPlayers().forEach(p -> PacketDistributor.sendToPlayer(p, result)));
    }

    /** @return 主线程为新连接下发的完整表 */
    public static ProjectileTablePayload current() { return server; }

    /** 客户端主线程在接收业务批次前安装。 */
    public void install() { client = this; }

    /** 退出连接时清空客户端表。 */
    public static void disconnect() { client = EMPTY; }

    /**
     * 服务端读取已发布的编号，禁止按首次发射的次序分配。
     * @param key 内容注册键
     * @return 正编号，未知弹种拒绝编码
     */
    public static int id(ResourceLocation key) {
        int id = server.ids.getInt(key);
        if (id == 0) throw new IllegalArgumentException("未登记弹种 " + key);
        return id;
    }

    /**
     * 客户端主线程解析不可空字段。
     * @param id 弹种正编号
     * @return 对应内容键，空位和越界拒绝消费
     */
    public static ResourceLocation key(int id) {
        var slots = client.keys;
        if (id <= 0 || id >= slots.length || slots[id] == null)
            throw new IllegalArgumentException("无效弹种号 " + id);
        return slots[id];
    }

    @Override public Type<ProjectileTablePayload> type() { return TYPE; }
}
