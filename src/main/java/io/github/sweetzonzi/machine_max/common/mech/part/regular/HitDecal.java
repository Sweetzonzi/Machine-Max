package io.github.sweetzonzi.machine_max.common.mech.part.regular;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 单次弹丸接触的不可变记录。坐标以命中子件的刚体为基准，单位为方块，口径单位为毫米。
 * 存档及挂入快照均按主线程接受顺序排列，投影网格只存在于客户端模型实例中。
 */
public record HitDecal(UUID id, String subPart, Vec3 pointLocal, Vec3 incomingLocal,
                       float caliberMm, PenetrationResult result) {
    public static final int LIMIT = 128;
    public static final int NAME_LIMIT = 256;
    private static final AtomicBoolean WARNED = new AtomicBoolean();
    private static final Codec<HitDecal> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.STRING.comapFlatMap(s -> {
                try {
                    UUID id = UUID.fromString(s);
                    if (id.toString().equalsIgnoreCase(s)) return DataResult.success(id);
                } catch (IllegalArgumentException ignored) {
                    // 由列表解码器跳过损坏的单项。
                }
                return DataResult.<UUID>error(() -> "非法弹痕 UUID");
            }, UUID::toString).fieldOf("id").forGetter(HitDecal::id),
            Codec.STRING.fieldOf("sub_part").forGetter(HitDecal::subPart),
            Vec3.CODEC.fieldOf("point_local").forGetter(HitDecal::pointLocal),
            Vec3.CODEC.fieldOf("incoming_local").forGetter(HitDecal::incomingLocal),
            Codec.FLOAT.fieldOf("caliber_mm").forGetter(HitDecal::caliberMm),
            Codec.STRING.comapFlatMap(s -> {
                try {
                    return DataResult.success(PenetrationResult.valueOf(s));
                } catch (IllegalArgumentException ignored) {
                    return DataResult.<PenetrationResult>error(() -> "非法弹痕结果");
                }
            }, PenetrationResult::name).fieldOf("result").forGetter(HitDecal::result)
    ).apply(i, HitDecal::new));

    // 每个元素独立解码，坏项不能使整车甚至整个维度的载具存档失效。
    static final Codec<List<HitDecal>> LIST_CODEC = Codec.of(CODEC.listOf(),
            Codec.PASSTHROUGH.listOf().map(raw -> {
                List<HitDecal> entries = new ArrayList<>();
                for (var element : raw) {
                    element.read(CODEC).result().ifPresentOrElse(entries::add, HitDecal::warnInvalid);
                }
                return entries;
            }));

    /**
     * 检查坐标能否无溢出地交给投影器及网络。局部方向由采集端单位化。
     * @return 记录字段有效且方向非零时返回真。
     */
    public boolean valid() {
        return id != null && subPart != null && !subPart.isBlank() && subPart.length() <= NAME_LIMIT
                && result != null && pointLocal != null && incomingLocal != null
                && Float.isFinite(caliberMm) && caliberMm > 0 && Float.isFinite((float) pointLocal.lengthSqr())
                && Math.abs(incomingLocal.lengthSqr() - 1) < 1e-4;
    }

    /**
     * 从有序快照中选取本次维修可处理的弹痕。
     * @param hits 部件的全部弹痕。
     * @param target 受修子件名。
     * @param shared 是否共享结构耐久。
     * @param all 结构恢复至设计满值时清空对应耐久池，否则只清最早一条。
     * @return 维修增量中的有序标识。
     */
    static List<UUID> repairIds(List<HitDecal> hits, String target, boolean shared, boolean all) {
        return hits.stream().filter(hit -> shared || hit.subPart.equals(target))
                .limit(all ? LIMIT : 1).map(HitDecal::id).toList();
    }

    /**
     * 按快照中的子件表去掉失效项，同一 UUID 只认首次有效接触，超限时保留末尾。
     * @param entries 依次解码的记录。
     * @param names 有效子件名。
     * @return 可直接共享的有界只读列表。
     */
    static List<HitDecal> validated(List<HitDecal> entries, Set<String> names) {
        if (entries.isEmpty()) return List.of();
        Set<UUID> seen = new HashSet<>();
        var valid = new ArrayDeque<HitDecal>();
        for (var hit : entries) {
            if (!hit.valid() || !names.contains(hit.subPart) || !seen.add(hit.id)) {
                warnInvalid();
                continue;
            }
            if (valid.size() == LIMIT) valid.removeFirst();
            valid.addLast(hit);
        }
        return List.copyOf(valid);
    }

    /** 读档时对损坏或重复的弹痕限频告警，避免单份存档刷屏。 */
    private static void warnInvalid() {
        if (WARNED.compareAndSet(false, true)) MachineMax.LOGGER.warn("已跳过字段、子件名或 ID 无效的载具弹痕");
    }

    /**
     * 解码一个部件的有界列表长度，清理和全量数据共用此限制。
     * @param buf 当前包。
     * @return 合法数量，越界时拒收该包。
     */
    public static int readCount(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > LIMIT) throw new DecoderException("Invalid decal count " + count);
        return count;
    }

    /**
     * 写入登记或挂入时的完整列表，向量以刚体局部单精度分量编码。
     * @param buf 目标包。
     * @param hits 已校验的有界列表。
     */
    public static void writeList(FriendlyByteBuf buf, List<HitDecal> hits) {
        buf.writeVarInt(hits.size());
        for (var hit : hits) {
            buf.writeUUID(hit.id);
            buf.writeUtf(hit.subPart, NAME_LIMIT);
            buf.writeVector3f(hit.pointLocal.toVector3f());
            buf.writeVector3f(hit.incomingLocal.toVector3f());
            buf.writeFloat(hit.caliberMm);
            buf.writeEnum(hit.result);
        }
    }

    /**
     * 严格解码登记或挂入快照，重复标识和无效数值按协议拒收。
     * @param buf 源包。
     * @return 按服务端顺序排列的不可变记录。
     */
    public static List<HitDecal> readList(FriendlyByteBuf buf) {
        int count = readCount(buf);
        if (count == 0) return List.of();
        List<HitDecal> hits = new ArrayList<>(count);
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < count; i++) {
            var hit = new HitDecal(buf.readUUID(), buf.readUtf(NAME_LIMIT),
                    new Vec3(buf.readVector3f()), new Vec3(buf.readVector3f()), buf.readFloat(),
                    buf.readEnum(PenetrationResult.class));
            if (!hit.valid() || !seen.add(hit.id)) throw new DecoderException("Invalid vehicle decal");
            hits.add(hit);
        }
        return List.copyOf(hits);
    }
}
