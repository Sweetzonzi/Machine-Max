package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 主线程按子零件合批。附近玩家取得世界特效，射手取得自己的回放标记。
 * 同一条目兼顾两种用途，远距离或超出特效预算的定向包只供回放。
 *
 * @param subPartId 当前维度中的子零件编号
 * @param entries 一批至多 64 次实际接触
 * @param replayOnly 是否跳过世界音效、粒子和闪光
 */
public record SubPartHitEffectPayload(
        int subPartId,
        List<Entry> entries,
        boolean replayOnly
) implements CustomPacketPayload {

    /** 只向实际射手下发结果。旁观者不依赖任何本地射手推断。 */
    public enum Feedback { NONE, EXTERIOR, CONTACT, DAMAGED, DISABLED }

    /** 主线程构造普通的附近表现包。
     * @param subPartId 子零件运行时编号
     * @param entries 有界的命中列表
     */
    public SubPartHitEffectPayload(int subPartId, List<Entry> entries) {
        this(subPartId, entries, false);
    }

    /**
     * 单次命中表现条目。
     *
     * @param hitBoxKey      碰撞箱骨骼名，即 {@code SubPart#hitBoxes} 的键
     * @param offsetX        命中点相对子部件呈现位置的偏移 X（世界轴）
     * @param offsetY        命中点相对呈现位置的偏移 Y（世界轴）
     * @param offsetZ        命中点相对呈现位置的偏移 Z（世界轴）
     * @param dirX           喷射方向 X，击穿时取入射速度，未击穿时取表面法线
     * @param dirY           喷射轴 Y
     * @param dirZ           喷射轴 Z
     * @param penetrated     是否击穿
     * @param trackAbsorbed  是否被履带装甲层吸收（决定音效取履带型号而不是碰撞箱）
     * @param projectileId MM 弹丸运行时编号，其他来源为零
     * @param feedback 接收者本人的结算标记
     * @param blast 是否来自爆炸，实际球面参数由起爆同步提供
     * @param ricochet 是否发生跳弹
     * @param flashStrength 本次命中的归一化光强 [0, 1]，0 表示不亮
     */
    public record Entry(
            String hitBoxKey,
            float offsetX, float offsetY, float offsetZ,
            float dirX, float dirY, float dirZ,
            boolean penetrated,
            boolean trackAbsorbed,
            int projectileId,
            float flashStrength,
            Feedback feedback, boolean blast, boolean ricochet
    ) {
        /** 主线程构造没有个人回放结果的世界特效。
         * @param key 命中箱键
         * @param x 世界轴偏移 X，格
         * @param y 世界轴偏移 Y，格
         * @param z 世界轴偏移 Z，格
         * @param dx 喷射方向 X
         * @param dy 喷射方向 Y
         * @param dz 喷射方向 Z
         * @param penetrated 是否击穿
         * @param track 是否履带吸收
         * @param projectile 弹丸编号，非弹丸为零
         * @param flash 归一化光强
         */
        public Entry(String key, float x, float y, float z, float dx, float dy, float dz,
                     boolean penetrated, boolean track, int projectile, float flash) {
            this(key, x, y, z, dx, dy, dz, penetrated, track, projectile, flash, Feedback.NONE, false, false);
        }

        /** 主线程给非射手剥离个人反馈。
         * @return 可共享给附近观察者的条目
         */
        Entry publicEffect() {
            return feedback == Feedback.NONE && !blast && !ricochet ? this : new Entry(hitBoxKey, offsetX, offsetY, offsetZ,
                    dirX, dirY, dirZ, penetrated, trackAbsorbed, projectileId, flashStrength);
        }

        /**
         * 服务端主线程合并同一外部投射物在同一子零件上的分段伤害表现。
         * 击穿速度优先于未击穿法线，反馈保留该交点的最高损伤等级。
         *
         * @param other 同一投射物的后一笔结算
         * @return 同一交点的联合表现，命中不同骨骼或位置时为空
         */
        @Nullable
        public Entry combineContact(Entry other) {
            if (!hitBoxKey.equals(other.hitBoxKey) || offsetX != other.offsetX
                    || offsetY != other.offsetY || offsetZ != other.offsetZ) return null;
            Entry direction = other.penetrated ? other : this;
            boolean through = penetrated || other.penetrated;
            return new Entry(hitBoxKey, offsetX, offsetY, offsetZ, direction.dirX, direction.dirY, direction.dirZ,
                    through, trackAbsorbed || other.trackAbsorbed, 0, Math.max(flashStrength, other.flashStrength),
                    feedback.compareTo(other.feedback) >= 0 ? feedback : other.feedback,
                    false, !through && (ricochet || other.ricochet));
        }

        /** 偏移与轴向要能安全写进粒子发射器的位姿。 */
        public boolean isFinite() {
            return Float.isFinite(offsetX) && Float.isFinite(offsetY) && Float.isFinite(offsetZ)
                    && Float.isFinite(dirX) && Float.isFinite(dirY) && Float.isFinite(dirZ)
                    && Float.isFinite(flashStrength) && flashStrength >= 0f && flashStrength <= 1f;
        }
    }
    // 低三位沿用世界特效，三位反馈等级和两个结果位共用一个字节。
    private static final int FLAG_BLAST = 1 << 6;
    private static final int FLAG_RICOCHET = 1 << 7;
    private static final Feedback[] FEEDBACK = Feedback.values();
    private static final int REPLAY_ONLY = 1 << 7;

    /**
     * 单包条目上限，同时是解码端的硬边界。
     *
     * <p>同一装甲板可以在一次霰弹或爆炸中产生多笔命中。每次接触独立成条，
     * 首片兼作世界表现，超出部分按射手分片。</p>
     */
    public static final int MAX_ENTRIES = 64;

    /** 表现广播半径（格）。按火花可见距离取，而不是按音效的 fixed range。 */
    public static final double RADIUS = 96.0;

    /** 标志位：击穿。 */
    private static final int FLAG_PENETRATED = 1;
    /** 标志位：被履带吸收。 */
    private static final int FLAG_TRACK_ABSORBED = 1 << 1;
    /** 标志位：后随一个投射物 id。 */
    private static final int FLAG_PROJECTILE_ID = 1 << 2;

    public static final Type<SubPartHitEffectPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subpart_hit_effect"));

    public static final StreamCodec<FriendlyByteBuf, SubPartHitEffectPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public @NotNull SubPartHitEffectPayload decode(FriendlyByteBuf buf) {
                    int subPartId = buf.readVarInt();
                    int header = buf.readVarInt();
                    int count = header & ~REPLAY_ONLY;
                    if (count < 0 || count > MAX_ENTRIES) {
                        throw new DecoderException("SubPartHitEffectPayload entry count out of range: " + count);
                    }
                    List<Entry> entries = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        String hitBoxKey = buf.readUtf();
                        float ox = buf.readFloat();
                        float oy = buf.readFloat();
                        float oz = buf.readFloat();
                        float dx = buf.readFloat();
                        float dy = buf.readFloat();
                        float dz = buf.readFloat();
                        int flags = buf.readUnsignedByte();
                        int feedback = (flags >> 3) & 7;
                        if (feedback >= FEEDBACK.length) throw new DecoderException("Invalid hit feedback");
                        entries.add(new Entry(hitBoxKey, ox, oy, oz, dx, dy, dz,
                                (flags & FLAG_PENETRATED) != 0,
                                (flags & FLAG_TRACK_ABSORBED) != 0,
                                (flags & FLAG_PROJECTILE_ID) != 0 ? buf.readVarInt() : 0,
                                buf.readFloat(), FEEDBACK[feedback],
                                (flags & FLAG_BLAST) != 0, (flags & FLAG_RICOCHET) != 0));
                    }
                    return new SubPartHitEffectPayload(subPartId, entries, (header & REPLAY_ONLY) != 0);
                }

                @Override
                public void encode(FriendlyByteBuf buf, SubPartHitEffectPayload pkt) {
                    buf.writeVarInt(pkt.subPartId());
                    buf.writeVarInt(pkt.entries().size() | (pkt.replayOnly ? REPLAY_ONLY : 0));
                    for (Entry e : pkt.entries()) {
                        buf.writeUtf(e.hitBoxKey());
                        buf.writeFloat(e.offsetX());
                        buf.writeFloat(e.offsetY());
                        buf.writeFloat(e.offsetZ());
                        buf.writeFloat(e.dirX());
                        buf.writeFloat(e.dirY());
                        buf.writeFloat(e.dirZ());
                        int flags = (e.penetrated() ? FLAG_PENETRATED : 0)
                                | (e.trackAbsorbed() ? FLAG_TRACK_ABSORBED : 0)
                                | (e.projectileId() > 0 ? FLAG_PROJECTILE_ID : 0)
                                | (e.feedback.ordinal() << 3)
                                | (e.blast ? FLAG_BLAST : 0) | (e.ricochet ? FLAG_RICOCHET : 0);
                        buf.writeByte(flags);
                        if (e.projectileId() > 0) buf.writeVarInt(e.projectileId());
                        buf.writeFloat(e.flashStrength());
                    }
                }
            };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /**
     * 服务端主线程将世界特效与个人回放做一次收件人并集。
     * 每个分片至多 64 条，只有首片进入附近广播，其余命中只发给射手。
     *
     * @param level 结算世界
     * @param center 子零件当前位置
     * @param subPartId 命中的子零件编号
     * @param entries 按结算顺序排列的表现条目
     * @param shooters 各条目的责任玩家，空元素表示仅附近可见
     */
    public static void broadcast(ServerLevel level, Vec3 center, int subPartId,
                                 List<Entry> entries, List<ServerPlayer> shooters) {
        for (int from = 0; from < entries.size(); from += MAX_ENTRIES) {
            int to = Math.min(entries.size(), from + MAX_ENTRIES);
            var chunk = entries.subList(from, to);
            var owners = shooters.subList(from, to);
            var nearby = new SubPartHitEffectPayload(subPartId, chunk.stream().map(Entry::publicEffect).toList());
            for (ServerPlayer player : level.players()) {
                boolean near = from == 0 && player.distanceToSqr(center) < RADIUS * RADIUS;
                var packet = nearby.forRecipient(chunk, owners, player, near);
                if (packet != null) PacketDistributor.sendToPlayer(player, packet);
            }
        }
    }

    /**
     * 服务端主线程在本片公开条目上应用收件人的个人反馈，附近旁观者共享公开包。
     *
     * @param entries 带个人反馈的条目
     * @param owners 每条对应的射手
     * @param recipient 本次收件人
     * @param near 此片参与附近世界表现
     * @param <T> 按实例区分的接收者类型
     * @return 此人应收的唯一一份数据，空表示跳过
     */
    @Nullable
    <T> SubPartHitEffectPayload forRecipient(List<Entry> entries, List<T> owners, T recipient, boolean near) {
        if (!owners.contains(recipient)) return near ? this : null;
        var personal = new ArrayList<Entry>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            if (owners.get(i) == recipient) personal.add(entries.get(i));
            else if (near) personal.add(this.entries.get(i));
        }
        return personal.isEmpty() ? null : new SubPartHitEffectPayload(subPartId, personal, !near);
    }
}
