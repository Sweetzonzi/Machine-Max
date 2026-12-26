package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection;
import com.jme3.bullet.collision.ManifoldPoints;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.registry.MMTags;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveProfile;
import io.github.sweetzonzi.voxel_carve.api.VoxelMath;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
    // 以固定种子按世界坐标扰动沟边。反向或分段盖印时，同一落点的轮廓一致。
    private static final VoxelCarveProfile RUT_PROFILE = VoxelCarveProfile.rough(.75f, 0)
            .withScorch(4f / 15).withImpactEffects(VoxelCarveProfile.ImpactEffects.NONE);

    private record Source(UUID assembly, UUID part, int subPart, String hitBox) {}
    private record Sample(Source source, int top16, double x, double z, float width, float slip,
                          boolean wheel, double work, double reach, Map<BlockPos, BlockState> expected) {}
    private record Frame(int step, List<Sample> samples) {}

    private final ConcurrentLinkedQueue<Frame> frames = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    // 碰撞已决定撞碎、主线程尚未执行破坏的块不能出现在扫掠目标中。
    final Set<BlockPos> breaking = ConcurrentHashMap.newKeySet();

    // 物理线程
    private record Contact(SubPart part, PhysicsChunkSection section, int child, String hitBox, BlockPos pos,
                           BlockState state, double x, double z, int top16, float width, float slip, float friction) {}

    private final Long2ObjectOpenHashMap<Contact> points = new Long2ObjectOpenHashMap<>();
    private final List<Patch> patches = new ArrayList<>();
    private boolean hadSamples;

    /**
     * 物理线程清空子步局部的点标识和接触斑。跨线程队列只包含已冻结样本。
     */
    void beginStep() {
        points.clear();
        patches.clear();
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
        if (points.size() >= MAX_CONTACTS || (!hadSamples && slip < RutTrail.ENTER_SPEED)
                || !TerrainVoxelDamage.isEnabled()) return false;
        BlockPos actual = BlockPos.containing(ground.x, ground.y - .01, ground.z);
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
        points.put(pointId, new Contact(part, section, child, hitBox, pos.immutable(), state,
                ground.x, ground.z, top, width, slip, mu));
        return true;
    }

    /**
     * 物理线程在 Post 阶段逐点匹配原生接触与双方身份。每个标识至多贡献一次耗功。
     *
     * @param pointId 本子步原生接触点标识
     * @param part 参与求解的子零件
     * @param section 承载的地形区段
     * @param side 零件在原生流形中的序号，A 为 0，B 为 1
     * @param impulse 法向冲量，单位 N·s
     */
    void solve(long pointId, SubPart part, PhysicsChunkSection section, int side, float impulse) {
        if (points.isEmpty()) return;
        Contact c = points.remove(pointId);
        if (c == null || c.part != part || c.section != section
                || c.child != (side == 0 ? ManifoldPoints.getIndex0(pointId) : ManifoldPoints.getIndex1(pointId))) return;
        double work = RutTrail.work(c.friction, impulse, c.slip);
        if (work <= 0) return;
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
        double x, z, load, joules;
        float slip;

        /**
         * 物理线程以首个承载点建立接触斑。
         *
         * @param first 接触斑的来源和顶高基准
         */
        Patch(Contact first) { this.first = first; }

        /**
         * 物理线程分离同一命中箱上相距较远的承载点。
         *
         * @param c 待合并接触
         * @return 来源、宽度、顶高一致且位于邻域内时为 true
         */
        boolean near(Contact c) {
            if (first.part != c.part || first.top16 != c.top16 || first.width != c.width
                    || !first.hitBox.equals(c.hitBox)) return false;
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
            load += impulse;
            x += (c.x - x) * impulse / load;
            z += (c.z - z) * impulse / load;
            joules += work;
            slip = Math.max(slip, c.slip);
        }

        /**
         * 物理线程将落点邻域复制为不可变快照，不跨线程保留刚体或地形引用。
         *
         * @param dt 物理步长，单位 s
         * @return 可供提交的样本。来源失效或预期地表不符时返回 null
         */
        Sample freeze(float dt) {
            SubPart part = first.part;
            var assembly = part.part.assembly;
            if (assembly == null || part.isRemoved || first.section.isRemoved(first.pos)) return null;
            Source source = new Source(assembly.getAssemblyId(), part.part.uuid, part.getId(), first.hitBox);
            double reach = Math.clamp(part.body.getLinearVelocity(null).length() * dt * 1.5 + .25, .35, 4);
            if (!Double.isFinite(reach)) return null;
            // 收集接触斑附近的只读状态。两端快照共同覆盖子步间的扫掠带。
            var terrain = part.getPhysicsLevel().terrainManager;
            double radius = first.width * .5 + reach * .5;
            Map<BlockPos, BlockState> expected = new HashMap<>();
            for (int bx = (int) Math.floor(x - radius); bx <= Math.floor(x + radius); bx++) {
                for (int bz = (int) Math.floor(z - radius); bz <= Math.floor(z + radius); bz++) {
                    BlockPos pos = new BlockPos(bx, first.pos.getY(), bz);
                    var block = terrain.getBlockSnapshotAt(pos);
                    if (block == null) continue;
                    BlockState state = block.getState();
                    if (state.is(MMTags.RUTTABLE) && pos.getY() * 16 + VoxelMath.flatTop16(state) == first.top16)
                        expected.put(pos, state);
                }
            }
            if (expected.get(first.pos) != first.state || !expected.containsKey(BlockPos.containing(x, first.pos.getY(), z)))
                return null;
            return new Sample(source, first.top16, x, z, first.width, slip, part.isWheelSurface(first.child),
                    joules, reach, Map.copyOf(expected));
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
            Sample sample = patch.freeze(dt);
            if (sample != null) samples.add(sample);
        }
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
        int layers;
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
            double distance = last == null ? 0 : Math.hypot(next.x - last.x, next.z - last.z);
            int depth = trail.advance(distance, next.work, next.slip);
            boolean moved = last != null && !samePoint(last, next);
            if (depth > 0 && (moved || depth > layers)) {
                Sample from = layers == 0 ? next : last;
                if (moved || depth <= 2) append(from, next, Math.min(2, depth));
                if (depth > 2) append(next, next, depth);
            }
            layers = depth;
            last = next;
        }

        /**
         * 主线程尝试延长末段，转向或深度变化时分段。
         *
         * @param from 起点样本
         * @param to 终点样本
         * @param depth 相对顶面的下切层数，范围 1～4
         */
        private void append(Sample from, Sample to, int depth) {
            if (!strokes.isEmpty() && strokes.getLast().extend(from, to, depth)) return;
            strokes.add(new Stroke(from, to, depth));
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
        return Math.round(a.x * 256) == Math.round(b.x * 256) && Math.round(a.z * 256) == Math.round(b.z * 256);
    }

    private static final class Stroke {
        final Sample start;
        Sample end;
        final int depth;
        final Map<BlockPos, BlockState> expected = new HashMap<>();

        /**
         * 主线程构造一条候选段，合并两个端点的允许范围。
         *
         * @param from 起点样本
         * @param to 终点样本
         * @param depth 相对顶面的下切层数，范围 1～4
         */
        Stroke(Sample from, Sample to, int depth) {
            this.start = from;
            this.end = to;
            this.depth = depth;
            include(from);
            include(to);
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

        /**
         * 主线程按扫掠宽度和坐标量化误差裁剪候选表。
         *
         * @param pos 预期目标方块
         * @return 水平包围盒相交时为 true，精确切削由库计算
         */
        private boolean covers(BlockPos pos) {
            double radius = start.width * .5 + 1.0 / 256;
            return pos.getX() + 1 > Math.min(start.x, end.x) - radius && pos.getX() < Math.max(start.x, end.x) + radius
                    && pos.getZ() + 1 > Math.min(start.z, end.z) - radius && pos.getZ() < Math.max(start.z, end.z) + radius;
        }

        /**
         * 主线程在 XZ 网格上逐格检查中心线。沟边按块裁剪，沟心不得跨越硬地或未知地表。
         *
         * @return 中心线经过的每一格均在已核验目标表中时为 true
         */
        boolean continuous() {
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
            double top = start.top16 / 16.0;
            TerrainVoxelDamage.carveSurfaceStroke(level, new Vec3(start.x, top, start.z), new Vec3(end.x, top, end.z),
                    start.width, depth / 16f, expected, RUT_PROFILE);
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
        var hitBox = part.hitBoxes.get(source.hitBox);
        return assembly != null && source.assembly.equals(assembly.getAssemblyId())
                && hitBox != null && hitBox.isActive();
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
            Sample at = p.last;
            if (at.top16 != s.top16 || at.width != s.width) continue;
            double d = Math.hypot(s.x - at.x, s.z - at.z);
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
            Path p = takeNearest(paths.get(s.source), s);
            if (p == null) {
                if (s.slip < RutTrail.ENTER_SPEED) continue;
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
            if (p.trail.ready(tick)) queue(p, tick);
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
