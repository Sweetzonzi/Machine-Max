package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.collision.shapes.ConvexShape;
import com.jme3.bullet.util.DebugShapeFactory;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.damage.SubPartArmor;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.common.registry.MMTags;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveProfile;
import io.github.sweetzonzi.voxel_carve.api.VoxelMath;
import io.github.sweetzonzi.voxel_carve.api.VoxelTread;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 每个 Level 一份。物理线程只在子步内持有原生点与地形引用。
 * 主线程按已求解的接触斑延续轨迹，核验地形后提交浅槽。
 */
final class TerrainRuts {
    private static final int MAX_CONTACTS = 256;
    private static final int MAX_QUEUED = 1024;
    private static final int MAX_SEGMENTS = 64;
    private static final int MAX_PER_VEHICLE = 16;
    private static final int MAX_TARGETS = 256;
    private static final int MAX_SECTIONS = 16;
    static final double MAX_GAP_HEIGHT = 1.0 / 64;
    private static final int MAX_GAP_STEPS = 10;
    // 以固定种子按世界坐标扰动沟边。反向或分段盖印时，同一落点的轮廓一致。
    private static final VoxelCarveProfile RUT_PROFILE = VoxelCarveProfile.rough(.75f, 0)
            .withScorch(4f / 15).withImpactEffects(VoxelCarveProfile.ImpactEffects.NONE);

    private record Source(UUID assembly, UUID part, int subPart, String hitBox, UUID track, int child) {}
    // 冻结履带相位所需的几何信息。主线程不访问成员轮的刚体或本步承载点。
    private record Belt(float pitch, boolean forward, boolean loose, boolean canStamp,
                        double tx, double tz, double rearX, double rearZ) {}
    private record Sample(Source source, int top16, double x, double z, float width, float slip,
                          boolean wheel, double work, double reach, Map<BlockPos, BlockState> expected, Belt belt,
                          ScrapeFace face) {
        /**
         * 主线程跟踪履带两端的实际位移。纯侧滑时纵向速度可能过零，首尾标签也会对换。
         * 取较远一端的行程，使绕一端转动也能推进提交节拍，限制跨空档的连接。
         *
         * @param other 同一来源的另一子步样本
         * @return 相邻承载带对应端点的最大位移，其余情况取落点位移，单位 m
         */
        double distanceTo(Sample other) {
            if (belt == null || slip < RutTrail.EXIT_SPEED || other.slip < RutTrail.EXIT_SPEED)
                return Math.hypot(other.x - x, other.z - z);
            if (belt.forward != other.belt.forward)
                return Math.max(Math.hypot(other.belt.rearX - x, other.belt.rearZ - z),
                        Math.hypot(other.x - belt.rearX, other.z - belt.rearZ));
            return Math.max(Math.hypot(other.x - x, other.z - z),
                    Math.hypot(other.belt.rearX - belt.rearX, other.belt.rearZ - belt.rearZ));
        }
    }
    private record Frame(int step, List<Sample> samples) {}

    private final ConcurrentLinkedQueue<Frame> frames = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    // 碰撞已决定撞碎、主线程尚未执行破坏的块不能出现在扫掠目标中。
    final Set<BlockPos> breaking = ConcurrentHashMap.newKeySet();

    // 物理线程
    private record Contact(SubPart part, PhysicsChunkSection section, int child, String hitBox, BlockPos pos,
                           BlockState state, double x, double z, int top16, float width, float slip, float friction,
                           TrackLink track, ScrapeFace face) {}

    private record FaceKey(SubPart part, int child, int top16) {}
    private final Map<CompoundCollisionShape, ContactPatchMesh[]> meshes = new WeakHashMap<>();
    private final Map<FaceKey, ScrapeFace> faces = new HashMap<>();
    private final Long2ObjectOpenHashMap<Contact> points = new Long2ObjectOpenHashMap<>();
    private final List<Patch> patches = new ArrayList<>();
    private final Map<TrackLink, List<Patch>> belts = new IdentityHashMap<>();
    private boolean hadSamples;

    /**
     * 物理线程清空子步局部的点标识和接触斑。跨线程队列只包含已冻结样本。
     */
    void beginStep() {
        points.clear();
        faces.clear();
        patches.clear();
        belts.clear();
    }

    /**
     * 物理线程在接触回调内读取积分前的质心位姿。网格按复合形状弱引用缓存，投影仅复用一个子步。
     * @param key 子零件、凸子形状编号与原始顶高
     * @return 地表上方半个微体素内的凸投影，无法形成面时回退到窄划痕
     */
    private ScrapeFace project(FaceKey key) {
        var body = key.part.body;
        if (!(body.getCollisionShape() instanceof CompoundCollisionShape shape)
                || key.child < 0 || key.child >= shape.countChildren()) return null;
        var cached = meshes.computeIfAbsent(shape, s -> new ContactPatchMesh[s.countChildren()]);
        if (cached[key.child] == null) {
            var child = shape.listChildren()[key.child];
            if (!(child.getShape() instanceof ConvexShape)) return null;
            cached[key.child] = new ContactPatchMesh(child, DebugShapeFactory.highResolution);
        }
        var points = cached[key.child].clip(body.getPhysicsLocationDp(null), body.getPhysicsRotation(null),
                key.top16 / 16. + 1. / 32);
        return ScrapeFace.of(points);
    }

    /**
     * 物理线程按地形侧双精度落点核实平顶与合成摩擦系数，复制落点数值。
     *
     * @param part 承载的子零件
     * @param section 静态地形区段
     * @param child 接触子形状索引
     * @param hitBox 零件的命中箱名称
     * @param pos 物理快照中的接触方块位置
     * @param state 该位置的预期状态
     * @param ground 地形侧原始世界落点，单位 m，仅在本次回调有效
     * @param slip 相对切向滑速，单位 m/s
     * @param width 切削全宽，单位 m，范围 (0, 2]
     * @param pointId 本子步的原生接触点标识
     * @return 登记成功时为 true。超出预算或未通过地表检查时返回 false
     */
    boolean register(SubPart part, PhysicsChunkSection section, int child, String hitBox, BlockPos pos,
                     BlockState state, Vec3d ground, float slip, float width, long pointId) {
        if (points.size() >= MAX_CONTACTS || !TerrainVoxelDamage.isEnabled()) return false;
        TrackLink track = part.isTrackContact(child) ? part.trackLink : null;
        if (track == null) {
            if (slip < (hadSamples ? RutTrail.EXIT_SPEED : RutTrail.ENTER_SPEED)) return false;
        } else if (slip < RutTrail.EXIT_SPEED) {
            // 静止怠速不启动求解后遍历。原地打滑即使轮心不动也要结算。
            var v = part.body.getLinearVelocity(null);
            if (Math.hypot(v.x, v.z) < RutTrail.TRACK_MIN_SPEED) return false;
        }
        BlockPos actual = CollisionHandler.supportBlock(section.getSectionPos(), ground.x, ground.y - .01, ground.z);
        if (!actual.equals(pos)) {
            if (SectionPos.asLong(actual) != section.getSectionPos().asLong()) return false;
            var block = section.getBlockSnapshot(actual);
            if (block == null || !block.getState().is(MMTags.RUTTABLE)) return false;
            pos = actual;
            state = block.getState();
        }
        int height = VoxelMath.flatTop16(state);
        int top = pos.getY() * 16 + height;
        if (height == 0 || !(Math.abs(ground.y - top / 16.0) <= .08)
                || !(Math.abs(ground.x - (pos.getX() + .5)) <= .55)
                || !(Math.abs(ground.z - (pos.getZ() + .5)) <= .55)) return false;
        float mu = ManifoldPoints.getCombinedFriction(pointId);
        if (!Float.isFinite(mu) || mu <= 0) return false;
        ScrapeFace face = track == null && !part.isWheelSurface(child)
                ? faces.computeIfAbsent(new FaceKey(part, child, top), this::project) : null;
        points.put(pointId, new Contact(part, section, child, hitBox, pos.immutable(), state,
                ground.x, ground.z, top, width, slip, mu, track, face));
        return true;
    }

    /**
     * 物理线程在 Post 阶段逐点匹配原生接触与双方身份。每个标识至多贡献一次耗功。
     *
     * @param pointId 本子步原生接触点标识
     * @param part 参与求解的子零件
     * @param section 承载的地形区段
     * @param side 零件在原生流形中的序号，A 为 0，B 为 1
     * @param impulse 法向冲量，单位 N·s。零值只提供贴地几何，不产生耗功
     * @param distance 求解时接触分离距离，单位 m
     */
    void solve(long pointId, SubPart part, PhysicsChunkSection section, int side, float impulse, float distance) {
        if (points.isEmpty()) return;
        Contact c = points.remove(pointId);
        if (c == null || c.part != part || c.section != section || (impulse == 0 && c.face == null
                && (c.track == null || distance > 0))
                || c.child != (side == 0 ? ManifoldPoints.getIndex0(pointId) : ManifoldPoints.getIndex1(pointId))) return;
        double work = RutTrail.work(c.friction, impulse, c.slip);
        if (work <= 0 && c.track == null && c.face == null) return;
        for (Patch patch : patches) {
            if (patch.near(c)) {
                patch.add(c, impulse, work);
                return;
            }
        }
        Patch patch = new Patch(c);
        patch.add(c, impulse, work);
        patches.add(patch);
    }

    private static final class Patch {
        final Contact first;
        double x, z, load, joules, along;
        float slip;

        /**
         * 物理线程以首个承载点建立接触斑。
         *
         * @param first 接触斑的来源和顶高基准
         */
        Patch(Contact first) {
            this.first = first;
            x = first.x;
            z = first.z;
            slip = first.slip;
        }

        /**
         * 物理线程按凸子形状和顶高合并面接触，轮胎和退化触点按落点邻域合并。
         *
         * @param c 待合并接触
         * @return 属于同一投影或同一来源的邻近触点时为 true
         */
        boolean near(Contact c) {
            if (first.part != c.part || first.top16 != c.top16 || first.width != c.width
                    || !first.hitBox.equals(c.hitBox)) return false;
            if (first.face != null || c.face != null) return first.face == c.face && first.child == c.child;
            // 退化为点时也要保留各底脚间的空隙。只有同一轮面的分片可以跨子形状合并。
            if (first.child != c.child && (!first.part.isWheelSurface(first.child) || !c.part.isWheelSurface(c.child)))
                return false;
            double radius = Math.max(.2, c.width);
            double dx = x - c.x, dz = z - c.z;
            return dx * dx + dz * dz <= radius * radius;
        }

        /**
         * 物理线程按承载冲量更新接触斑重心，累加耗功。
         *
         * @param c 有效接触
         * @param impulse 正法向冲量，单位 N·s
         * @param work 本点滑动耗功，单位 J
         */
        void add(Contact c, float impulse, double work) {
            if (impulse == 0) return;
            load += impulse;
            x += (c.x - x) * impulse / load;
            z += (c.z - z) * impulse / load;
            joules += work;
            if (c.track == null) slip = Math.max(slip, c.slip);
            else slip += (float) ((c.slip - slip) * impulse / load);
        }

        /**
         * 物理线程将落点邻域复制为不可变快照，不跨线程保留刚体或地形引用。
         *
         * @param dt 物理步长，单位 s
         * @param belt 履带接地带的冻结信息，独立轮胎与托底为 null
         * @return 可供提交的样本。来源失效或预期地表不符时返回 null
         */
        Sample freeze(float dt, Belt belt) {
            SubPart part = first.part;
            var assembly = part.part.assembly;
            if (assembly == null || part.isRemoved || first.section.isRemoved(first.pos)) return null;
            SubPart owner = belt == null ? part : first.track.sprocket();
            if (owner == null || owner.isRemoved || owner.part.assembly != assembly) return null;
            ScrapeFace face = first.face;
            boolean wheel = part.isWheelSurface(first.child);
            Source source = new Source(assembly.getAssemblyId(), owner.part.uuid, owner.getId(),
                    belt == null ? first.hitBox : null, belt == null ? null : first.track.runtimeId,
                    wheel ? -1 : first.child);
            double reach = Math.clamp(part.body.getLinearVelocity(null).length() * dt * 1.5 + .25, .35, 4);
            if (!Double.isFinite(reach)) return null;
            // 收集接触斑附近的只读状态。两端快照共同覆盖子步间的扫掠带。
            var terrain = part.getPhysicsLevel().terrainManager;
            float width = belt != null && !belt.loose ? first.width * .9f : first.width;
            if (face != null) {
                // 受力点会在角之间跳变，扫掠轨迹用投影中心跟踪位移。
                x = (face.minX() + face.maxX()) * .5;
                z = (face.minZ() + face.maxZ()) * .5;
                width = Math.clamp(face.width(part.body.getLinearVelocity(null)), first.width, 2f);
            }
            double radius = reach * .5 + (face == null ? width * .5 : 0);
            if (belt != null && slip >= RutTrail.EXIT_SPEED) radius += RutTrail.FOOTPRINT * .5;
            double rearX = belt == null ? x : belt.rearX, rearZ = belt == null ? z : belt.rearZ;
            double minX = face == null ? Math.min(x, rearX) : face.minX();
            double maxX = face == null ? Math.max(x, rearX) : face.maxX();
            double minZ = face == null ? Math.min(z, rearZ) : face.minZ();
            double maxZ = face == null ? Math.max(z, rearZ) : face.maxZ();
            Map<BlockPos, BlockState> expected = new HashMap<>();
            for (int bx = (int) Math.floor(minX - radius); bx <= Math.floor(maxX + radius); bx++) {
                for (int bz = (int) Math.floor(minZ - radius); bz <= Math.floor(maxZ + radius); bz++) {
                    BlockPos pos = new BlockPos(bx, first.pos.getY(), bz);
                    var block = terrain.getBlockSnapshotAt(pos);
                    if (block == null) continue;
                    BlockState state = block.getState();
                    if (state.is(MMTags.RUTTABLE) && pos.getY() * 16 + VoxelMath.flatTop16(state) == first.top16
                            && (belt == null || belt.loose == state.is(MMTags.LOOSE_RUTTABLE)))
                        expected.put(pos, state);
                }
            }
            if (expected.get(first.pos) != first.state || face == null && !expected.containsKey(BlockPos.containing(x, first.pos.getY(), z)))
                return null;
            return new Sample(source, first.top16, x, z, width, slip, wheel,
                    joules, reach, Map.copyOf(expected), belt, face);
        }
    }

    /**
     * 物理线程按主动轮轴在地面上的垂线排列承载点。正常行驶只交付新覆盖地面的前缘，
     * 滑动时按承载区间汇总耗功，避免多个负重轮各自画出互相错位的板纹。
     *
     * @param link 本步履带，仅在物理线程内读取
     * @param contacts 本步贴地的接触斑，按前缘到后缘就地排序
     * @param dt 物理步长，单位 s
     * @param samples 接收本步不可变样本
     */
    private static void freezeBelt(TrackLink link, List<Patch> contacts, float dt, List<Sample> samples) {
        SubPart drive = link.sprocket();
        if (drive == null || drive.isRemoved || !SubPartArmor.hasLiveTrack(link) || !drive.body.isInWorld()) return;
        var axis = MMMath.localVectorToWorldVector(Vector3f.UNIT_X, drive.body);
        var velocity = drive.body.getLinearVelocity(null);
        double norm = Math.hypot(axis.x, axis.z);
        if (!(norm > .5)) return;
        double speed = (velocity.x * axis.z - velocity.z * axis.x) / norm;
        if (!Double.isFinite(speed)) return;
        double sign = Math.copySign(1 / norm, speed);
        for (var p : contacts) p.along = (p.x * axis.z - p.z * axis.x) * sign;
        contacts.sort((a, b) -> Double.compare(b.along, a.along));
        float pitch = Math.clamp(link.attr().lengthPerLink(), .125f, 1f);
        if (!Float.isFinite(pitch)) return;
        for (int i = 0; i < contacts.size();) {
            Patch head = contacts.get(i++), rear = head;
            boolean loose = head.first.state.is(MMTags.LOOSE_RUTTABLE);
            double load = head.load, slipLoad = head.slip * load, peak = load;
            while (i < contacts.size()) {
                Patch next = contacts.get(i);
                // 轮距过大、悬空或软硬变化处不把首尾连成整带。
                if (next.first.top16 != head.first.top16 || next.first.state.is(MMTags.LOOSE_RUTTABLE) != loose
                        || Math.hypot(next.x - rear.x, next.z - rear.z) > 1.25
                        || Math.hypot(next.x - head.x, next.z - head.z) > 7.99) break;
                rear = next;
                load += rear.load;
                peak = Math.max(peak, rear.load);
                slipLoad += rear.slip * rear.load;
                head.joules += rear.joules;
                i++;
            }
            // 至少一个负重轮实测地压达标。同一连续带面内的零冲量触点不贡献承载和摩擦功。
            if (!RutTrail.loadedTrack(peak, dt, head.first.width, loose)) continue;
            head.slip = (float) (slipLoad / load);
            boolean canStamp = head == contacts.getFirst() && Math.abs(speed) >= RutTrail.TRACK_MIN_SPEED;
            if (head.slip < RutTrail.EXIT_SPEED) {
                if (!canStamp) continue;
                rear = head;
            }
            var sample = head.freeze(dt, new Belt(pitch, speed >= 0, loose, canStamp,
                    axis.z * sign, -axis.x * sign, rear.x, rear.z));
            if (sample != null) samples.add(sample);
        }
    }

    /**
     * 物理线程在撞碎结算后封存本步。失去接触时发送一次空帧，过载时整帧舍弃。
     *
     * @param step 递增物理子步编号
     * @param dt 物理时间步长，单位 s
     */
    void finishStep(int step, float dt) {
        if (patches.isEmpty() && !hadSamples) return;
        List<Sample> samples = new ArrayList<>(patches.size());
        for (Patch patch : patches) {
            Contact c = patch.first;
            if (c.track != null) {
                // 支点可能轮流受力。滑移和滚动都保留实贴的零冲量点，整段仍须通过地压检查。
                if (c.track == c.part.trackLink && !c.part.isRemoved && !c.section.isRemoved(c.pos)) {
                    belts.computeIfAbsent(c.track, ignored -> new ArrayList<>()).add(patch);
                }
                continue;
            }
            Sample sample = patch.freeze(dt, null);
            if (sample != null) samples.add(sample);
        }
        for (var entry : belts.entrySet()) freezeBelt(entry.getKey(), entry.getValue(), dt, samples);
        if (samples.isEmpty() && !hadSamples) return;
        // 首个空帧标记触地结束。过载时丢弃整帧，步号断点阻止跨缺口连线。
        int cost = 1 + samples.size();
        if (queued.get() + cost > MAX_QUEUED) {
            hadSamples = true;
            return;
        }
        hadSamples = !samples.isEmpty();
        queued.addAndGet(cost);
        frames.add(new Frame(step, List.copyOf(samples)));
    }

    // 服务端主线程
    private Map<Source, List<Path>> paths = new HashMap<>();
    private final Map<UUID, ArrayDeque<Stroke>> ready = new LinkedHashMap<>();
    private int lastStep;
    private int rotation;

    private static final class Path {
        Sample last;
        final RutTrail trail;
        final List<Sample> gap = new ArrayList<>();
        int layers;
        VoxelTread phase;
        Sample lastBand;
        final List<Stroke> strokes = new ArrayList<>();

        /**
         * 主线程为新接触斑建立轨迹。
         *
         * @param first 确定宽度与轮面类型的首个样本
         */
        Path(Sample first) {
            trail = new RutTrail(first.width, first.wheel);
        }

        /**
         * 主线程累计耗功，区分移动浅槽和轮面局部坑。
         *
         * @param next 下一子步的有效样本
         */
        void accept(Sample next) {
            if (next.face != null && next.work == 0) {
                // 暂存轮廓。只有同一子形状在时限内重新承载，且两端都达到耗功门槛，才提交中间段。
                gap.add(next);
                return;
            }
            Sample at = last;
            double distance = 0;
            for (var sample : gap) {
                distance += Math.hypot(sample.x - at.x, sample.z - at.z);
                at = sample;
            }
            if (at != null) distance += at.distanceTo(next);
            if (next.belt != null) {
                acceptBelt(next, distance);
                return;
            }
            int depth = trail.advance(distance, next.work, next.slip, next.width);
            boolean moved = last != null && (!samePoint(last, next) || !gap.isEmpty());
            if (depth > 0 && (moved || depth > layers)) {
                Sample from = layers == 0 ? next : last;
                if (layers > 0) for (var sample : gap) {
                    append(from, sample, Math.min(depth, layers));
                    from = sample;
                }
                if (moved || depth <= 2) append(from, next, Math.min(2, depth));
                if (depth > 2) append(next, next, depth);
            }
            gap.clear();
            layers = depth;
            last = next;
        }

        /**
         * 主线程在连续承载区间内压纹。合段后的实际弦长决定下一段起相位。
         * 强滑移时扫过整个接地矩形，滚动和滑移各自建立起点。
         *
         * @param next 本步履带前缘与承载范围
         * @param distance 滑移时两端的最大行程，滚动时前缘行程，单位 m
         */
        private void acceptBelt(Sample next, double distance) {
            Belt belt = next.belt;
            double length = Math.hypot(next.x - belt.rearX, next.z - belt.rearZ);
            // 正常低速行驶按真实位移攒到半个微体素，避免原地抖动产生随机取向的横纹。
            if (last != null && layers == 0 && next.slip < RutTrail.EXIT_SPEED && distance < 1.0 / 32) return;
            double swept = 0;
            if (last != null && next.slip >= RutTrail.EXIT_SPEED && last.slip >= RutTrail.EXIT_SPEED) {
                boolean flip = last.belt.forward != belt.forward;
                double fx = next.x - (flip ? last.belt.rearX : last.x);
                double fz = next.z - (flip ? last.belt.rearZ : last.z);
                double rx = belt.rearX - (flip ? last.x : last.belt.rearX);
                double rz = belt.rearZ - (flip ? last.z : last.belt.rearZ);
                swept = RutTrail.sweptArea(next.width, length, ((fx + rx) * belt.tx + (fz + rz) * belt.tz) * .5,
                        fx * belt.tz - fz * belt.tx, rx * belt.tz - rz * belt.tx);
            }
            int depth = trail.advanceTrack(distance, next.work, length, swept, next.slip, belt.loose);
            if (depth == 0) lastBand = null;
            if (depth == 0 && belt.canStamp) {
                if (phase == null) phase = VoxelTread.of(belt.pitch, 0);
                if (last != null && layers == 0 && last.belt.canStamp && !samePoint(last, next)) {
                    if (last.belt.forward != belt.forward) phase = phase.reversed();
                    var segment = strokes.isEmpty() ? null : strokes.getLast();
                    if (segment == null || segment.tread == null || !segment.extend(last, next, 1)) {
                        segment = new Stroke(last, next, 1, phase);
                        strokes.add(segment);
                    }
                    phase = segment.tread.advance(segment.startPoint(), segment.endPoint());
                }
            } else if (depth > 0) {
                phase = null;
                sweepBelt(next, depth);
            } else {
                // 只参与翻土的后段在耗功达标前不落笔，避免低速转向时各负重轮重复压纹。
                phase = null;
            }
            layers = depth;
            last = next;
        }

        /**
         * 主线程将连续承载区间作为一个面扫掠。几何样本使用带面中心，保留原始前缘给轮距和压纹计算。
         * 三、四层的原地刨坑只出现在当前接地带内。
         *
         * @param next 本步履带前缘及同高后缘
         * @param depth 相对未损顶面的切深，单位微体素，范围 1～4
         */
        private void sweepBelt(Sample next, int depth) {
            var belt = next.belt;
            var face = ScrapeFace.belt(next.x, next.z, belt.rearX, belt.rearZ, belt.tx, belt.tz, next.width);
            if (face == null) {
                // 极长带面超出单次凸轮廓的跨度限制，按本步两端刻槽。
                var rear = new Sample(next.source, next.top16, belt.rearX, belt.rearZ, next.width,
                        next.slip, true, next.work, next.reach, next.expected, belt, null);
                strokes.add(new Stroke(rear, next, depth, null));
                lastBand = null;
                return;
            }
            var band = new Sample(next.source, next.top16, (next.x + belt.rearX) * .5, (next.z + belt.rearZ) * .5,
                    next.width, next.slip, true, next.work, next.reach, next.expected, belt, face);
            if (lastBand == null) {
                append(band, band, depth);
            } else if (!samePoint(lastBand, band)) {
                append(lastBand, band, Math.min(2, depth));
                if (depth > 2) append(band, band, depth);
            } else if (depth > layers) {
                append(band, band, depth);
            }
            lastBand = band;
        }

        /**
         * 主线程尝试延长末段，转向或深度变化时分段。
         *
         * @param from 起点样本
         * @param to 终点样本
         * @param depth 相对顶面的下切层数，范围 1～4
         */
        private void append(Sample from, Sample to, int depth) {
            if (!strokes.isEmpty() && strokes.getLast().tread == null && strokes.getLast().extend(from, to, depth)) return;
            strokes.add(new Stroke(from, to, depth, null));
        }
    }

    // 依据指令量化坐标判断位移。每子步移动不足 1/256 m 的慢速轨迹也会跨过量化格。
    /**
     * 主线程比较两个落点的指令坐标。
     *
     * @param a 第一个样本
     * @param b 第二个样本
     * @return 量化到 1/256 m 后水平坐标相等时为 true
     */
    private static boolean samePoint(Sample a, Sample b) {
        if (a.face != null || b.face != null) return a.face != null && a.face.equals(b.face);
        return Math.round(a.x * 256) == Math.round(b.x * 256) && Math.round(a.z * 256) == Math.round(b.z * 256);
    }

    private static final class Stroke {
        final Sample start;
        Sample end;
        final int depth;
        final VoxelTread tread;
        ScrapeFace face;
        final Map<BlockPos, BlockState> expected = new HashMap<>();

        /**
         * 主线程构造一条候选段，合并两个端点的允许范围。
         *
         * @param from 起点样本
         * @param to 终点样本
         * @param depth 相对顶面的下切层数，范围 1～4
         * @param tread 起点节距与相位，连续浅槽为 null
         */
        Stroke(Sample from, Sample to, int depth, VoxelTread tread) {
            this.start = from;
            this.end = to;
            this.depth = depth;
            this.tread = tread;
            face = from.face == null ? null : from.face.sweep(to.face);
            if (from.face != null && face == null) face = to.face;
            include(from);
            if (from.expected != to.expected) include(to);
        }

        /**
         * 主线程将样本携带的预期状态并入候选表。
         *
         * @param sample 同高接触样本
         */
        private void include(Sample sample) {
            expected.putAll(sample.expected);
        }

        /**
         * 主线程将相接的同深共线段合入末端，限制长度和候选块数。
         *
         * @param from 起点样本
         * @param to 终点样本
         * @param layers 相对顶面的下切层数，范围 1～4
         * @return 合并时为 true，失败时本段保持不变
         */
        boolean extend(Sample from, Sample to, int layers) {
            if (!samePoint(end, from) || layers != depth || !RutTrail.canMerge(start.x, start.z, end.x, end.z, to.x, to.z))
                return false;
            if (expected.size() + to.expected.size() > 64) return false;
            if (face != null) {
                // 限制合段为纯平移，防止旋转时把弧内空白和尖角一起切掉。
                if (!start.face.translated(from.face) || !start.face.translated(to.face)) return false;
                var combined = start.face.sweep(to.face);
                if (combined == null) return false;
                face = combined;
            }
            include(to);
            end = to;
            return true;
        }

        /**
         * 主线程判定预算分配时的移动优先级。
         *
         * @return 起止指令坐标不同时为 true
         */
        boolean moving() {
            return !samePoint(start, end);
        }

        /** 主线程取扫掠起点。
         * @return 原始顶面上的世界坐标，单位 m
         */
        Vec3 startPoint() {
            return new Vec3(start.x, start.top16 / 16.0, start.z);
        }

        /** 主线程取扫掠终点。
         * @return 原始顶面上的世界坐标，单位 m
         */
        Vec3 endPoint() {
            return new Vec3(end.x, end.top16 / 16.0, end.z);
        }

        /**
         * 主线程按扫掠宽度和坐标量化误差裁剪候选表。斜行时沿带面法线再裁一次，
         * 避免长对角线包围盒的两个空角占满库的 64 块预算。
         *
         * @param pos 预期目标方块
         * @return 方块可能与带面相交时为 true，精确切削由库计算
         */
        private boolean covers(BlockPos pos) {
            if (face != null) return face.covers(pos);
            double radius = start.width * .5 + 1.0 / 256;
            if (pos.getX() + 1 <= Math.min(start.x, end.x) - radius || pos.getX() >= Math.max(start.x, end.x) + radius
                    || pos.getZ() + 1 <= Math.min(start.z, end.z) - radius || pos.getZ() >= Math.max(start.z, end.z) + radius)
                return false;
            double dx = end.x - start.x, dz = end.z - start.z;
            double cross = (pos.getX() + .5 - start.x) * dz - (pos.getZ() + .5 - start.z) * dx;
            return Math.abs(cross) <= (Math.abs(dx) + Math.abs(dz)) * .5 + radius * Math.sqrt(dx * dx + dz * dz);
        }

        /**
         * 主线程在 XZ 网格上逐格检查中心线。沟边按块裁剪，沟心不得跨越硬地或未知地表。
         *
         * @return 中心线经过的每一格均在已核验目标表中时为 true
         */
        boolean continuous() {
            // 刮面可以局部悬空。相邻子步按已核验方块裁剪，跨越整格的长段需核验中心线。
            if (face != null && Math.hypot(end.x - start.x, end.z - start.z) <= 1) return true;
            int x = (int) Math.floor(start.x), z = (int) Math.floor(start.z);
            int ex = (int) Math.floor(end.x), ez = (int) Math.floor(end.z);
            int sx = Integer.compare(ex, x), sz = Integer.compare(ez, z);
            double dx = end.x - start.x, dz = end.z - start.z;
            int y = Math.floorDiv(start.top16 - 1, 16);
            while (true) {
                if (!expected.containsKey(new BlockPos(x, y, z))) return false;
                if (x == ex && z == ez) return true;
                double tx = x == ex ? Double.POSITIVE_INFINITY : (x + (sx > 0 ? 1 : 0) - start.x) / dx;
                double tz = z == ez ? Double.POSITIVE_INFINITY : (z + (sz > 0 ? 1 : 0) - start.z) / dz;
                if (tx <= tz) x += sx;
                if (tz <= tx) z += sz;
            }
        }

        /**
         * 主线程将本段作为一条静默切削指令交给 VoxelCarve。
         *
         * @param level 本队列所属服务端世界
         */
        void submit(ServerLevel level) {
            if (face != null) {
                var vertices = face.vertices(start.top16);
                if (expected.size() <= 64) {
                    TerrainVoxelDamage.carveSurfacePatch(level, vertices, depth / 16f, expected, RUT_PROFILE);
                } else {
                    // 跨格的 8×8 面最多覆盖 9×9 个方块。分批仅切分授权表，共用完整外轮廓。
                    var batch = new HashMap<BlockPos, BlockState>();
                    for (var entry : expected.entrySet()) {
                        batch.put(entry.getKey(), entry.getValue());
                        if (batch.size() == 64) {
                            TerrainVoxelDamage.carveSurfacePatch(level, vertices, depth / 16f, batch, RUT_PROFILE);
                            batch.clear();
                        }
                    }
                    if (!batch.isEmpty()) TerrainVoxelDamage.carveSurfacePatch(level, vertices, depth / 16f, batch, RUT_PROFILE);
                }
            } else if (tread != null) {
                TerrainVoxelDamage.carveTreadStroke(level, startPoint(), endPoint(), start.width,
                        depth / 16f, expected, RUT_PROFILE, tread);
            } else {
                TerrainVoxelDamage.carveSurfaceStroke(level, startPoint(), endPoint(), start.width,
                        depth / 16f, expected, RUT_PROFILE);
            }
        }
    }

    /**
     * 主线程核验采样来源，防止零件解体或 ID 复用后落笔。
     *
     * @param level 本队列所属服务端世界
     * @param source 采样时的装配体、部件、子零件和命中箱身份
     * @return 来源一致且命中箱有效时为 true
     */
    private static boolean valid(ServerLevel level, Source source) {
        if (!(ObjectManager.getDestroyableObject(level, source.subPart) instanceof SubPart part)
                || part.isRemoved || !source.part.equals(part.part.uuid)) return false;
        var assembly = part.part.assembly;
        if (assembly == null || !source.assembly.equals(assembly.getAssemblyId())) return false;
        if (source.track != null) {
            var track = part.trackLink;
            return SubPartArmor.hasLiveTrack(track) && source.track.equals(track.runtimeId) && track.sprocket() == part;
        }
        var hitBox = part.hitBoxes.get(source.hitBox);
        return hitBox != null && hitBox.isActive();
    }

    /**
     * 主线程保留连续承载时的压印前缘。前轮上硬路后，后轮会依次成为软地上的首个受力点，
     * 不允许它们回到刚压过的位置重新起笔。失去接触、反向、跨材质或翻土时按普通匹配处理。
     *
     * @param prior 同一履带上一步未匹配的轨迹，可为 null
     * @param s 本步接地点
     * @return 可沿用且本步无需推进的轨迹，或 null
     */
    private static Path heldFront(List<Path> prior, Sample s) {
        Belt belt = s.belt;
        if (prior == null || belt == null || !belt.canStamp || s.slip >= RutTrail.EXIT_SPEED) return null;
        for (Path path : prior) {
            Sample at = path.last;
            if (at.top16 == s.top16 && at.width == s.width && at.slip < RutTrail.EXIT_SPEED
                    && at.belt.canStamp && at.belt.loose == belt.loose && at.belt.forward == belt.forward
                    && RutTrail.behindFront(s.x - at.x, s.z - at.z, belt.tx, belt.tz, s.width)) return path;
        }
        return null;
    }

    /**
     * 主线程对同一来源按可解释的子步位移一对一匹配。
     *
     * @param prior 上步尚未匹配的轨迹，可为 null
     * @param s 本步样本
     * @return 取出距离最近且可达的轨迹，无法匹配时返回 null
     */
    private static Path takeNearest(List<Path> prior, Sample s) {
        Path best = null;
        double limit = s.reach;
        if (prior != null) for (Path p : prior) {
            Sample at = p.gap.isEmpty() ? p.last : p.gap.getLast();
            if (at.top16 != s.top16 || (at.face == null) != (s.face == null) || (s.face == null && at.width != s.width)
                    || (s.belt != null && at.belt.loose != s.belt.loose)
                    || (s.work == 0 && s.face != null && p.gap.size() >= MAX_GAP_STEPS)) continue;
            double d = at.distanceTo(s);
            if (d <= limit) {
                limit = d;
                best = p;
            }
        }
        if (best != null) prior.remove(best);
        return best;
    }

    /**
     * 主线程提交轨迹的待处理段。单车超额时保留移动段和近端。
     *
     * @param p 即将提交或结束的轨迹
     * @param tick 服务端世界时刻，单位 tick
     */
    private void queue(Path p, long tick) {
        if (p.strokes.isEmpty()) return;
        var batch = ready.computeIfAbsent(p.last.source.assembly, ignored -> new ArrayDeque<>());
        for (Stroke stroke : p.strokes) {
            if (batch.size() == MAX_PER_VEHICLE) {
                if (!stroke.moving()) continue;
                Stroke oldest = batch.getFirst();
                for (Stroke pending : batch) {
                    if (!pending.moving()) { oldest = pending; break; }
                }
                batch.remove(oldest);
            }
            batch.add(stroke);
        }
        p.strokes.clear();
        p.trail.committed(tick);
    }

    /**
     * 主线程按子步衔接轨迹。步号缺口使未提交的轨迹失效。
     *
     * @param frame 本维度的冻结帧
     * @param tick 服务端世界时刻，单位 tick
     */
    private void accept(Frame frame, long tick) {
        if (frame.step != lastStep + 1) paths.clear();
        lastStep = frame.step;
        Map<Source, List<Path>> next = new HashMap<>();
        for (Sample s : frame.samples) {
            var prior = paths.get(s.source);
            Path p = heldFront(prior, s);
            if (p != null) {
                prior.remove(p);
                next.computeIfAbsent(s.source, ignored -> new ArrayList<>()).add(p);
                continue;
            }
            p = takeNearest(prior, s);
            if (p == null) {
                if (s.face != null && s.work == 0) continue;
                if (s.belt == null && s.slip < RutTrail.ENTER_SPEED) continue;
                p = new Path(s);
            }
            p.accept(s);
            next.computeIfAbsent(s.source, ignored -> new ArrayList<>()).add(p);
        }
        // 每个失去支撑的接触斑只收尾一次。
        for (var group : paths.values()) for (var p : group) queue(p, tick);
        paths = next;
    }

    /**
     * 主线程消费当前队列，每个世界 tick 最多执行一次。功能关闭时丢弃积累。
     *
     * @param level 本队列所属服务端世界
     */
    void flush(ServerLevel level) {
        if (frames.isEmpty() && paths.isEmpty()) return;
        boolean enabled = MMServerConfig.shouldDestroyBlocks() && TerrainVoxelDamage.isEnabled();
        long tick = level.getGameTime();
        int remaining = queued.get();
        Frame frame;
        while (remaining > 0 && (frame = frames.poll()) != null) {
            int cost = frame.samples.size() + 1;
            remaining -= cost;
            queued.addAndGet(-cost);
            if (enabled) accept(frame, tick);
        }
        if (!enabled) {
            paths.clear();
            return;
        }
        for (var group : paths.values()) for (Path p : group) {
            // 旋转的长接地带逐子步转向，按 tick 提交，避免多帧的独立转角积满单车预算。
            if (p.lastBand != null || p.trail.ready(tick)) queue(p, tick);
        }
        if (!ready.isEmpty()) {
            paint(level);
            ready.clear();
        }
    }

    /**
     * 主线程复核地表和切削权限，只查询已加载区块。
     *
     * @param level 本队列所属服务端世界
     * @param pos 候选方块坐标
     * @param state 物理线程采样的预期状态
     * @return 实际状态匹配、顶面外露且允许切削时为 true
     */
    private boolean allowed(ServerLevel level, BlockPos pos, BlockState state) {
        if (breaking.contains(pos) || !state.is(MMTags.RUTTABLE)) return false;
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.getBlockState(pos) != state || !TerrainVoxelDamage.isBlockCarvable(level, pos, state))
            return false;
        BlockPos up = pos.above();
        var above = chunk.getBlockState(up);
        return above.isAir() || above.getCollisionShape(level, up).isEmpty();
    }

    /**
     * 主线程按车辆轮转，优先移动段。本次预算外的轨迹不积压到下一 tick。
     *
     * @param level 本队列所属服务端世界
     */
    private void paint(ServerLevel level) {
        int segments = 0, targets = 0;
        Set<Long> sections = new HashSet<>();
        var batches = new ArrayList<>(ready.values());
        int n = batches.size();
        int start = Math.floorMod(rotation++, n);
        for (var batch : batches) {
            var ordered = new ArrayList<>(batch);
            ordered.sort((a, b) -> Boolean.compare(b.moving(), a.moving()));
            batch.clear();
            batch.addAll(ordered);
        }
        for (int round = 0; round < MAX_PER_VEHICLE; round++) {
            boolean any = false;
            for (int i = 0; i < n; i++) {
                Stroke stroke = batches.get((start + i) % n).pollFirst();
                if (stroke == null) continue;
                any = true;
                if (!valid(level, stroke.start.source)) continue;
                stroke.expected.entrySet().removeIf(e -> !stroke.covers(e.getKey())
                        || !allowed(level, e.getKey(), e.getValue()));
                if (stroke.expected.isEmpty() || !stroke.continuous()
                        || targets + stroke.expected.size() > MAX_TARGETS) continue;
                Set<Long> touched = new HashSet<>();
                for (BlockPos pos : stroke.expected.keySet()) {
                    long section = SectionPos.asLong(pos);
                    if (!sections.contains(section)) touched.add(section);
                }
                if (sections.size() + touched.size() > MAX_SECTIONS) continue;
                sections.addAll(touched);
                targets += stroke.expected.size();
                stroke.submit(level);
                if (++segments >= MAX_SEGMENTS || targets >= MAX_TARGETS) return;
            }
            if (!any) break;
        }
    }
}
