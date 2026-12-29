package io.github.sweetzonzi.machine_max.common.mech.part.regular;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitDecalStyle;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.SubPartAttr;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * 单次弹丸接触的不可变记录。坐标以命中子件的刚体为基准，单位为方块，口径单位为毫米。
 * 存档及挂入快照均按主线程接受顺序排列，投影网格只存在于客户端模型实例中。
 */
public record HitDecal(UUID id, String subPart, Vec3 pointLocal, Vec3 incomingLocal,
                       float caliberMm, PenetrationResult result, String hitBoxKey) {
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
            }, PenetrationResult::name).fieldOf("result").forGetter(HitDecal::result),
            Codec.STRING.optionalFieldOf("hit_box", "").forGetter(HitDecal::hitBoxKey)
    ).apply(i, HitDecal::new));

    /**
     * 没有命中箱身份的记录使用通用金属样式。主线程读档与构造外观预览时均可使用。
     *
     * @param id 一次接触的唯一标识
     * @param subPart 参考子件名
     * @param pointLocal 刚体局部接触点，单位为方块
     * @param incomingLocal 入射单位方向
     * @param caliberMm 口径，单位为毫米
     * @param result 穿甲判定
     */
    public HitDecal(UUID id, String subPart, Vec3 pointLocal, Vec3 incomingLocal,
                    float caliberMm, PenetrationResult result) {
        this(id, subPart, pointLocal, incomingLocal, caliberMm, result, "");
    }

    /**
     * 主线程与渲染线程按命中时的碰撞箱骨骼名查找有效材料。缺少对应骨骼时保留通用样式。
     *
     * @param reference 参考子件的静态属性
     * @return 当前内容包中的有效样式
     */
    public HitDecalStyle style(SubPartAttr reference) {
        var box = hitBoxKey.isEmpty() ? null : reference.hitBoxes.get(hitBoxKey);
        return box == null ? HitDecalStyle.DEFAULT : box.hitDecal(result);
    }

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
                && validHitBoxKey(hitBoxKey)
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
        return validated(entries, names, hit -> true);
    }

    /**
     * 主线程在恢复部件或挂入跟踪时，按当前材料过滤不留痕的接触。过滤项不参与排重和容量淘汰。
     *
     * @param entries 有序存档或网络快照
     * @param names 有效子件名
     * @param visible 对有效子件检查材料是否允许留痕
     * @return 可共享的有界只读列表
     */
    static List<HitDecal> validated(List<HitDecal> entries, Set<String> names, Predicate<HitDecal> visible) {
        if (entries.isEmpty()) return List.of();
        Set<UUID> seen = new HashSet<>();
        var valid = new ArrayDeque<HitDecal>();
        for (var hit : entries) {
            if (!hit.valid() || !names.contains(hit.subPart)) {
                warnInvalid();
                continue;
            }
            if (!visible.test(hit)) continue;
            if (!seen.add(hit.id)) {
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
     * 存档与网络编解码共用的命中箱键约束。只有空串可以表示未记录命中箱。
     *
     * @param key 命中箱骨骼名
     * @return 字段非空值且不超过长度限制，非空串含有非空白字符时为真
     */
    public static boolean validHitBoxKey(String key) {
        return key != null && key.length() <= NAME_LIMIT && (key.isEmpty() || !key.isBlank());
    }

    /**
     * 在网络解码线程读取实时段和全量快照共用的碰撞箱键。空串表示没有保留碰撞箱身份。
     *
     * @param buf 来源缓冲区
     * @return 长度受限、非纯空白的骨骼名，或空串
     */
    public static String readHitBoxKey(FriendlyByteBuf buf) {
        String key = buf.readUtf(NAME_LIMIT);
        if (!validHitBoxKey(key)) throw new DecoderException("Invalid decal hit box key");
        return key;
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
            buf.writeUtf(hit.hitBoxKey, NAME_LIMIT);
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
                    buf.readEnum(PenetrationResult.class), readHitBoxKey(buf));
            if (!hit.valid() || !seen.add(hit.id)) throw new DecoderException("Invalid vehicle decal");
            hits.add(hit);
        }
        return List.copyOf(hits);
    }
}
