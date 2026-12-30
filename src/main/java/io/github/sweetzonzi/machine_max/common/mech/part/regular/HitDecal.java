package io.github.sweetzonzi.machine_max.common.mech.part.regular;

import com.mojang.serialization.Codec;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 一个子件队列中的一次接触。服务端只保存位姿，客户端可在同一位置等待弹种。 */
public sealed interface HitDecal {
    int LIMIT = 64;
    int NAME_LIMIT = 256;

    /** 实车持久位姿。长度为方块，自旋为弧度，入射方向在刚体质心系内。 */
    record Pose(ResourceLocation texture, Vec3 pointLocal, Vec3 incomingLocal,
                float roll, float width, float height) implements HitDecal {
        /** 主线程检查存档及网络边界。
         * @return 方向为单位向量且可安全投影时为真 */
        public boolean valid() {
            return texture != null && texture.toString().length() <= NAME_LIMIT
                    && Float.isFinite((float) pointLocal.lengthSqr()) && Math.abs(incomingLocal.lengthSqr() - 1) < 1e-4
                    && Float.isFinite(roll) && width > 0 && width <= .52f && height >= width && height <= 1.25f;
        }
    }

    /** 客户端主线程在创建包到达前占据一个名额，回填时保留队列位置。 */
    record Pending(int projectileId, Contact contact, PenetrationResult result) implements HitDecal {}

    /** 物理步冻结的几何与命中包共用同一种精度。两个单位向量分别以八面体坐标打包。 */
    record Contact(Vec3 pointLocal, int incoming, int normal) {
        private static final int SCALE = 1024;
        private static final int ESCAPE = Short.MIN_VALUE;

        /**
         * 物理线程将局部几何量化一次。超出定点范围时三轴均使用单精度。
         * @param point 质心系位置，方块
         * @param direction 响应前入射方向
         * @param outward 外向法线
         * @return 可供两端使用的接触，无效几何返回 null
         */
        public static Contact freeze(Vec3 point, Vec3 direction, Vec3 outward) {
            if (!Float.isFinite((float) point.lengthSqr()) || !Double.isFinite(direction.lengthSqr())
                    || !Double.isFinite(outward.lengthSqr()) || direction.lengthSqr() < 1e-12 || outward.lengthSqr() < 1e-12) return null;
            Vec3 h = compact(point) ? new Vec3(Math.round(point.x * SCALE),
                    Math.round(point.y * SCALE), Math.round(point.z * SCALE)).scale(1d / SCALE)
                    : new Vec3((float) point.x, (float) point.y, (float) point.z);
            return new Contact(h, pack(direction), pack(outward));
        }

        /** 物理线程与编码线程判断三轴能否用有符号短整数表示，保留最小值作为浮点标志。
         * @param p 质心系位置，方块
         * @return 全部坐标可用定点数时为真
         */
        private static boolean compact(Vec3 p) {
            double limit = (double) Short.MAX_VALUE / SCALE;
            return Math.abs(p.x) <= limit && Math.abs(p.y) <= limit && Math.abs(p.z) <= limit;
        }

        /** 物理线程折叠八面体的背面。
         * @param v 有效非零方向
         * @return 两个有符号 16 位分量
         */
        private static int pack(Vec3 v) {
            double sum = Math.abs(v.x) + Math.abs(v.y) + Math.abs(v.z);
            double x = v.x / sum, y = v.y / sum;
            if (v.z < 0) {
                double oldX = x;
                x = Math.copySign(1 - Math.abs(y), x);
                y = Math.copySign(1 - Math.abs(oldX), y);
            }
            return (int) Math.round(x * 32767) << 16 | (int) Math.round(y * 32767) & 65535;
        }

        /** 主线程还原量化方向。
         * @param packed 打包坐标
         * @return 单位向量
         */
        private static Vec3 unpack(int packed) {
            double x = (packed >> 16) / 32767d, y = (short) packed / 32767d;
            double z = 1 - Math.abs(x) - Math.abs(y);
            if (z < 0) {
                double oldX = x;
                x = Math.copySign(1 - Math.abs(y), x);
                y = Math.copySign(1 - Math.abs(oldX), y);
            }
            return new Vec3(x, y, z).normalize();
        }

        /** 主线程读取响应前来向。
         * @return 局部单位向量
         */
        public Vec3 direction() { return unpack(incoming); }

        /** 主线程读取外向接触法线。
         * @return 局部单位向量
         */
        public Vec3 outward() { return unpack(normal); }

        /** 网络线程编码一次命中的位置与两个局部方向。
         * @param buf 输出缓冲
         */
        public void write(FriendlyByteBuf buf) {
            if (compact(pointLocal)) {
                buf.writeShort((int) (pointLocal.x * SCALE));
                buf.writeShort((int) (pointLocal.y * SCALE));
                buf.writeShort((int) (pointLocal.z * SCALE));
            } else {
                buf.writeShort(ESCAPE);
                buf.writeVector3f(pointLocal.toVector3f());
            }
            buf.writeInt(incoming);
            buf.writeInt(normal);
        }

        /** 网络线程读取局部命中。
         * @param buf 输入缓冲
         * @return 接触几何，损坏的浮点坐标拒收
         */
        public static Contact read(FriendlyByteBuf buf) {
            int x = buf.readShort();
            Vec3 point = x == ESCAPE ? new Vec3(buf.readVector3f())
                    : new Vec3(x, buf.readShort(), buf.readShort()).scale(1d / SCALE);
            if (!Float.isFinite((float) point.lengthSqr())) throw new DecoderException("Invalid contact position");
            return new Contact(point, buf.readInt(), buf.readInt());
        }

        /** 两端主线程按相同的碰撞倾角计算实际尺寸，自旋只由位置和入射方向决定。
         * @param caliber 弹径，毫米
         * @param result 当层穿甲结果
         * @return 与相机和弹丸寿命无关的局部位姿
         */
        public Pose resolve(float caliber, PenetrationResult result) {
            Vec3 d = direction(), n = outward();
            double tilt = Math.min(1, d.subtract(n.scale(d.dot(n))).length());
            int seed = 31 * pointLocal.hashCode() + incoming;
            return create(pointLocal, d, caliber, result, tilt, (float) (HashCommon.mix(seed) * (Math.PI / Integer.MAX_VALUE)));
        }
    }

    /** 主线程、存档线程共用内置弹痕尺寸。
     * @param point 局部位置，方块
     * @param d 局部单位来向
     * @param caliber 弹径，毫米
     * @param result 当层穿甲结果
     * @param tilt 入射切向长度，范围 0 到 1
     * @param roll 正射绕轴角，弧度
     * @return 投影参考位姿
     */
    private static Pose create(Vec3 point, Vec3 d, float caliber, PenetrationResult result, double tilt, float roll) {
        double width = Math.clamp(caliber * .004, .09, .52);
        double ratio = result == PenetrationResult.RICOCHET ? 2.2 + 1.6 * tilt : 1 + 1.2 * tilt * tilt;
        // 与挂入快照共用单精度，斜向命中在重新订阅时也能逐项相等。
        return new Pose(textureFor(result, width), point, new Vec3(d.toVector3f()), roll, (float) width,
                (float) Math.min(1.25, width * ratio));
    }

    /** 主线程、存档线程按弹径和判定选择逻辑纹理。
     * @param result 当层穿甲结果
     * @param width 投影短边，方块
     * @return 内置贴花纹理键
     */
    static ResourceLocation textureFor(PenetrationResult result, double width) {
        String pattern = result == PenetrationResult.PENETRATED ? "penetration" : "impact";
        return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID,
                "textures/decals/" + pattern + (width < .25 ? "_8.png" : "_16.png"));
    }

    /** 存档和快照按子件建立资源表。相同图案可在有序队列中多次出现。 */
    record Palette(List<ResourceLocation> textures, List<Indexed> poses) {
        private static final AtomicBoolean WARNED = new AtomicBoolean();

        /** 存档中的资源索引与一条局部位姿。 */
        private record Indexed(int index, Vec3 h, Vec3 d, float angle, float width, float height) {
            private static final Codec<Indexed> CODEC = RecordCodecBuilder.create(i -> i.group(
                    Codec.INT.fieldOf("resource").forGetter(Indexed::index),
                    Vec3.CODEC.fieldOf("point").forGetter(Indexed::h),
                    Vec3.CODEC.fieldOf("incoming").forGetter(Indexed::d),
                    Codec.FLOAT.fieldOf("roll").forGetter(Indexed::angle),
                    Codec.FLOAT.fieldOf("width").forGetter(Indexed::width),
                    Codec.FLOAT.fieldOf("height").forGetter(Indexed::height)
            ).apply(i, Indexed::new));

            /** 主线程或存档线程检查单条索引。
             * @param table 子件资源表
             * @return 展开的位姿，越界返回 null
             */
            private Pose resolve(List<ResourceLocation> table) {
                return index < 0 || index >= table.size() ? null : new Pose(table.get(index), h, d, angle, width, height);
            }
        }

        // 每项独立解码。损坏的纹理槽位保留空值，避免后面的索引错位。
        private static final Codec<Palette> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.of(ResourceLocation.CODEC.listOf(), Codec.PASSTHROUGH.listOf().map(raw ->
                        raw.stream().map(item -> item.read(ResourceLocation.CODEC).result().orElse(null)).toList()))
                        .fieldOf("resources").forGetter(Palette::textures),
                Codec.of(Indexed.CODEC.listOf(), Codec.PASSTHROUGH.listOf().map(raw ->
                        raw.stream().flatMap(item -> item.read(Indexed.CODEC).result().stream()).toList()))
                        .fieldOf("poses").forGetter(Palette::poses)
        ).apply(i, Palette::new));

        /** 存档线程读取 P6 的 Part 级接触。缺少历史法线时采用正射基础长度。 */
        private record Legacy(String id, String sub, Vec3 point, Vec3 incoming, float caliber, String result) {
            static final Codec<Legacy> CODEC = RecordCodecBuilder.create(i -> i.group(
                    Codec.STRING.fieldOf("id").forGetter(Legacy::id),
                    Codec.STRING.fieldOf("sub_part").forGetter(Legacy::sub),
                    Vec3.CODEC.fieldOf("point_local").forGetter(Legacy::point),
                    Vec3.CODEC.fieldOf("incoming_local").forGetter(Legacy::incoming),
                    Codec.FLOAT.fieldOf("caliber_mm").forGetter(Legacy::caliber),
                    Codec.STRING.fieldOf("result").forGetter(Legacy::result)
            ).apply(i, Legacy::new));
        }

        /** 主线程或存档线程按出现顺序建表。
         * @param entries 单个子件的记录，等待弹种的客户端位置无需落盘
         * @return 可复用的资源表和位姿索引
         */
        static Palette of(List<HitDecal> entries) {
            var indices = new LinkedHashMap<ResourceLocation, Integer>();
            var poses = new ArrayList<Indexed>(entries.size());
            for (var entry : entries) if (entry instanceof Pose p) {
                int index = indices.computeIfAbsent(p.texture, key -> indices.size());
                poses.add(new Indexed(index, p.pointLocal, p.incomingLocal, p.roll, p.width, p.height));
            }
            return new Palette(List.copyOf(indices.keySet()), poses);
        }

        /** 存档线程对损坏记录限频诊断。 */
        private static void invalid() {
            if (WARNED.compareAndSet(false, true)) MachineMax.LOGGER.warn("跳过无效的子件弹痕记录");
        }

        /** 存档线程按子件读取有界列表，损坏项不占名额。
         * @param raw 按子件名索引的存档
         * @return 组内顺序与存档一致的有效记录
         */
        private static Map<String, List<HitDecal>> decode(Map<String, Dynamic<?>> raw) {
            Map<String, List<HitDecal>> groups = new LinkedHashMap<>();
            raw.forEach((name, element) -> element.read(CODEC).result().ifPresentOrElse(table -> {
                var hits = new ArrayDeque<HitDecal>();
                for (var slot : table.poses) {
                    Pose hit = slot.resolve(table.textures);
                    if (hit == null || !hit.valid()) { invalid(); continue; }
                    if (hits.size() == LIMIT) hits.removeFirst();
                    hits.addLast(hit);
                }
                if (!hits.isEmpty()) groups.put(name, List.copyOf(hits));
            }, Palette::invalid));
            return groups;
        }

        /** 存档线程按子件拆分 P6 列表，仅该输入格式按 UUID 去重。
         * @param raw P6 有序记录
         * @return 各子件按先后排列的位姿
         */
        private static Map<String, List<HitDecal>> legacy(List<Dynamic<?>> raw) {
            var seen = new HashSet<UUID>();
            Map<String, List<HitDecal>> groups = new LinkedHashMap<>();
            for (var item : raw) item.read(Legacy.CODEC).result().ifPresentOrElse(hit -> {
                try {
                    UUID id = UUID.fromString(hit.id);
                    if (!id.toString().equalsIgnoreCase(hit.id) || !(hit.caliber > 0) || !Float.isFinite(hit.caliber)) {
                        invalid();
                        return;
                    }
                    var pose = create(hit.point, hit.incoming, hit.caliber, PenetrationResult.valueOf(hit.result),
                            0, (float) (id.hashCode() * (Math.PI / Integer.MAX_VALUE)));
                    if (!pose.valid() || !seen.add(id)) { invalid(); return; }
                    var hits = groups.computeIfAbsent(hit.sub, key -> new ArrayList<>());
                    if (hits.size() == LIMIT) hits.removeFirst();
                    hits.add(pose);
                } catch (IllegalArgumentException badField) {
                    invalid();
                }
            }, Palette::invalid);
            return groups;
        }

        static final Codec<Map<String, List<HitDecal>>> GROUPS = Codec.of(
                Codec.unboundedMap(Codec.STRING, CODEC).comap((Map<String, List<HitDecal>> groups) -> {
                    var tables = new LinkedHashMap<String, Palette>();
                    groups.forEach((name, hits) -> {
                        var table = of(hits);
                        if (!table.poses.isEmpty()) tables.put(name, table);
                    });
                    return tables;
                }),
                Codec.either(Codec.unboundedMap(Codec.STRING, Codec.PASSTHROUGH), Codec.PASSTHROUGH.listOf())
                        .map(value -> value.map(Palette::decode, Palette::legacy)));
    }

    /** 网络线程读取一个子件的有界计数。
     * @param buf 输入缓冲
     * @return 0 到 64 的计数，越界拒收
     */
    static int readCount(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count < 0 || count > LIMIT) throw new DecoderException("Invalid decal count " + count);
        return count;
    }

    /** 网络线程写挂入快照，空子件只占一个零计数。
     * @param buf 输出缓冲
     * @param hits 单个子件的有序位姿
     */
    static void writeList(FriendlyByteBuf buf, List<HitDecal> hits) {
        buf.writeVarInt(hits.size());
        if (hits.isEmpty()) return;
        var table = Palette.of(hits);
        if (table.poses.size() != hits.size() || hits.size() > LIMIT) throw new IllegalArgumentException("Invalid decal snapshot");
        buf.writeVarInt(table.textures.size());
        for (var key : table.textures) buf.writeUtf(key.toString(), NAME_LIMIT);
        for (var pose : table.poses) {
            buf.writeByte(pose.index);
            buf.writeVector3f(pose.h.toVector3f());
            buf.writeVector3f(pose.d.toVector3f());
            buf.writeFloat(pose.angle).writeFloat(pose.width).writeFloat(pose.height);
        }
    }

    /** 网络线程按子件解码完整快照。
     * @param buf 输入缓冲
     * @return 有序不可变记录，索引或几何非法时拒收
     */
    static List<HitDecal> readList(FriendlyByteBuf buf) {
        int count = readCount(buf);
        if (count == 0) return List.of();
        int size = readCount(buf);
        if (size == 0 || size > count) throw new DecoderException("Invalid decal palette");
        var textures = new ArrayList<ResourceLocation>(size);
        for (int i = 0; i < size; i++) {
            var key = ResourceLocation.tryParse(buf.readUtf(NAME_LIMIT));
            if (key == null || textures.contains(key)) throw new DecoderException("Invalid decal texture");
            textures.add(key);
        }
        var hits = new ArrayList<HitDecal>(count);
        for (int i = 0; i < count; i++) {
            int index = buf.readUnsignedByte();
            if (index >= size) throw new DecoderException("Invalid decal index");
            var pose = new Pose(textures.get(index), new Vec3(buf.readVector3f()), new Vec3(buf.readVector3f()),
                    buf.readFloat(), buf.readFloat(), buf.readFloat());
            if (!pose.valid()) throw new DecoderException("Invalid decal pose");
            hits.add(pose);
        }
        return List.copyOf(hits);
    }
}
