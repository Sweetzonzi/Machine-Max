package io.github.sweetzonzi.machine_max.network.payload;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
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
 * 主线程按子件分片。订阅者接收全部接触，未订阅的射手只接收自己的回放。
 * @param subPartId 子件运行时编号
 * @param entries 本片的有序接触，最多 64 条
 * @param replayOnly 为真时只投递个人回放
 */
public record SubPartHitEffectPayload(
        int subPartId,
        List<Entry> entries,
        boolean replayOnly
) implements CustomPacketPayload {

    /** 只向实际射手下发结果。旁观者不依赖任何本地射手推断。 */
    public enum Feedback { NONE, EXTERIOR, CONTACT, DAMAGED, DISABLED }

    /** 主线程构造允许更新世界表现与子件队列的命中包。
     * @param subPartId 子零件运行时编号
     * @param entries 有界的命中列表
     */
    public SubPartHitEffectPayload(int subPartId, List<Entry> entries) {
        this(subPartId, entries, false);
    }

    /**
     * 主线程消费的命中。留痕接触携带冻结的刚体局部几何，其他接触保留世界轴偏移和喷射速度。
     * @param hitBoxIndex 子件声明中按骨骼名排序的编号
     * @param offset 世界轴偏移，格，局部接触时为空
     * @param spray 世界轴喷射向量，局部接触时为空
     * @param penetrated 是否击穿
     * @param trackAbsorbed 是否被履带吸收
     * @param projectileId 弹丸运行时编号，外部来源为零
     * @param flashStrength 归一化闪光强度
     * @param feedback 射手个人结果
     * @param blast 是否爆炸
     * @param ricochet 是否跳弹
     * @param contact 服务端获准留痕时的命中几何，无弹痕时为空
     */
    public record Entry(int hitBoxIndex, @Nullable Vec3 offset, @Nullable Vec3 spray,
                        boolean penetrated, boolean trackAbsorbed, int projectileId,
                        float flashStrength, Feedback feedback, boolean blast, boolean ricochet,
                        @Nullable HitDecal.Contact contact) {
        /** 主线程和解码线程按线格式精度固定闪光值。 */
        public Entry {
            if (flashStrength >= 0 && flashStrength <= 1) flashStrength = Math.round(flashStrength * 127) / 127f;
        }

        /** 客户端主线程在当前子件的定义表查找碰撞箱。
         * @param sub 目标子件
         * @return 骨骼名，声明不匹配时为空字符串
         */
        public String hitBoxKey(SubPart sub) {
            var keys = sub.attr.hitBoxKeys;
            return hitBoxIndex >= 0 && hitBoxIndex < keys.size() ? keys.get(hitBoxIndex) : "";
        }

        /** 主线程读取本次接触的穿甲判定。
         * @return 三种互斥的结果
         */
        public PenetrationResult result() {
            return penetrated ? PenetrationResult.PENETRATED : ricochet ? PenetrationResult.RICOCHET : PenetrationResult.BLOCKED;
        }

        /** 主线程过滤个人反馈，跳弹和留痕对所有订阅者可见。
         * @return 可共享的条目
         */
        Entry publicEffect() {
            return feedback == Feedback.NONE && !blast ? this : new Entry(hitBoxIndex, offset, spray,
                    penetrated, trackAbsorbed, projectileId, flashStrength, Feedback.NONE, false, ricochet, contact);
        }

        /** 主线程只合并外部投射物在同一交点的多段表现。
         * @param other 后一段接触
         * @return 合并结果，须独立处理时为空
         */
        @Nullable
        public Entry combineContact(Entry other) {
            if (contact != null || other.contact != null || hitBoxIndex != other.hitBoxIndex || !offset.equals(other.offset)) return null;
            boolean through = penetrated || other.penetrated;
            return new Entry(hitBoxIndex, offset, other.penetrated ? other.spray : spray, through,
                    trackAbsorbed || other.trackAbsorbed, 0, Math.max(flashStrength, other.flashStrength),
                    feedback.compareTo(other.feedback) >= 0 ? feedback : other.feedback, false,
                    !through && (ricochet || other.ricochet), null);
        }

        /** 网络线程核对数值、标志和接触数据的配对。
         * @return 可供主线程消费时为真
         */
        public boolean isFinite() {
            if (hitBoxIndex < 0 || projectileId < 0 || penetrated && ricochet
                    || !(flashStrength >= 0 && flashStrength <= 1)) return false;
            if (contact != null) return projectileId > 0 && !trackAbsorbed && !blast && offset == null && spray == null;
            return offset != null && spray != null && Float.isFinite((float) offset.lengthSqr()) && Float.isFinite((float) spray.lengthSqr());
        }
    }

    private static final int FLAG_BLAST = 1 << 6;
    private static final int FLAG_RICOCHET = 1 << 7;
    private static final Feedback[] FEEDBACK = Feedback.values();
    private static final int REPLAY_ONLY = 1 << 7;
    /** 单包条数上限，与子件存储容量独立。 */
    public static final int MAX_ENTRIES = 64;
    private static final int HAS_CONTACT = 1 << 7;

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
                        int box = buf.readVarInt();
                        int flags = buf.readUnsignedByte();
                        int feedback = flags >> 3 & 7;
                        if (feedback >= FEEDBACK.length) throw new DecoderException("Invalid hit feedback");
                        int id = (flags & FLAG_PROJECTILE_ID) != 0 ? buf.readVarInt() : 0;
                        int light = buf.readUnsignedByte();
                        boolean marked = (light & HAS_CONTACT) != 0;
                        var entry = new Entry(box, marked ? null : new Vec3(buf.readVector3f()),
                                marked ? null : new Vec3(buf.readVector3f()),
                                (flags & FLAG_PENETRATED) != 0, (flags & FLAG_TRACK_ABSORBED) != 0, id,
                                (light & 127) / 127f, FEEDBACK[feedback], (flags & FLAG_BLAST) != 0,
                                (flags & FLAG_RICOCHET) != 0, marked ? HitDecal.Contact.read(buf) : null);
                        if (!entry.isFinite()) throw new DecoderException("Invalid hit effect");
                        entries.add(entry);
                    }
                    return new SubPartHitEffectPayload(subPartId, entries, (header & REPLAY_ONLY) != 0);
                }

                @Override
                public void encode(FriendlyByteBuf buf, SubPartHitEffectPayload pkt) {
                    buf.writeVarInt(pkt.subPartId());
                    buf.writeVarInt(pkt.entries().size() | (pkt.replayOnly ? REPLAY_ONLY : 0));
                    for (Entry e : pkt.entries()) {
                        buf.writeVarInt(e.hitBoxIndex);
                        int flags = (e.penetrated() ? FLAG_PENETRATED : 0)
                                | (e.trackAbsorbed() ? FLAG_TRACK_ABSORBED : 0)
                                | (e.projectileId() > 0 ? FLAG_PROJECTILE_ID : 0)
                                | (e.feedback.ordinal() << 3)
                                | (e.blast ? FLAG_BLAST : 0) | (e.ricochet ? FLAG_RICOCHET : 0);
                        buf.writeByte(flags);
                        if (e.projectileId() > 0) buf.writeVarInt(e.projectileId());
                        buf.writeByte(Math.round(e.flashStrength * 127) | (e.contact != null ? HAS_CONTACT : 0));
                        if (e.contact != null) e.contact.write(buf);
                        else {
                            buf.writeVector3f(e.offset.toVector3f());
                            buf.writeVector3f(e.spray.toVector3f());
                        }
                    }
                }
            };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 服务端主线程逐片合并订阅和个人回放。外部装配体沿用宿主的近距表现范围。
     * @param level 结算世界
     * @param sub 命中子件
     * @param entries 按结算顺序排列的表现
     * @param shooters 一一对应的反馈接收者，无个人反馈时为空元素
     */
    public static void broadcast(ServerLevel level, SubPart sub, List<Entry> entries, List<ServerPlayer> shooters) {
        for (int from = 0; from < entries.size(); from += MAX_ENTRIES) {
            int to = Math.min(entries.size(), from + MAX_ENTRIES);
            var chunk = entries.subList(from, to);
            var owners = shooters.subList(from, to);
            var shared = new SubPartHitEffectPayload(sub.getId(), chunk.stream().map(Entry::publicEffect).toList());
            for (ServerPlayer player : level.players()) {
                boolean watching = sub.part.assembly instanceof VehicleCore vehicle
                        ? VehicleRoiManager.tracking(player, vehicle)
                        : player.distanceToSqr(sub.getPresentationPosition()) < 96 * 96;
                var packet = shared.forRecipient(chunk, owners, player, watching);
                if (packet != null) PacketDistributor.sendToPlayer(player, packet);
            }
        }
    }

    /**
     * 服务端主线程在本片公开条目上应用收件人的个人反馈，订阅旁观者共享公开包。
     *
     * @param entries 带个人反馈的条目
     * @param owners 每条对应的射手
     * @param recipient 本次收件人
     * @param watching 此片参与订阅者世界表现
     * @param <T> 按实例区分的接收者类型
     * @return 此人应收的唯一一份数据，空表示跳过
     */
    @Nullable
    <T> SubPartHitEffectPayload forRecipient(List<Entry> entries, List<T> owners, T recipient, boolean watching) {
        if (!owners.contains(recipient)) return watching ? this : null;
        var personal = new ArrayList<Entry>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            if (owners.get(i) == recipient) personal.add(entries.get(i));
            else if (watching) personal.add(this.entries.get(i));
        }
        return personal.isEmpty() ? null : new SubPartHitEffectPayload(subPartId, personal, !watching);
    }
}
