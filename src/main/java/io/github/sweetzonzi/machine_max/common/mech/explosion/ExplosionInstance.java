package io.github.sweetzonzi.machine_max.common.mech.explosion;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.level.WorldSnapshot;
import cn.solarmoon.spark_core.physics.platform.MovingPlatforms;
import cn.solarmoon.spark_core.physics.platform.PlatformFrame;
import cn.solarmoon.spark_core.physics.platform.PlatformHit;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveProfile;
import io.github.sweetzonzi.voxel_carve.api.VoxelFieldCarve;
import io.github.sweetzonzi.voxel_carve.api.VoxelSurfaceStyle;
import it.unimi.dsi.fastutil.longs.Long2FloatLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.DamageUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.KnockbackUtil;
import lombok.Getter;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 一次爆炸的聚合根。
 *
 * <p>跨 tick 存活，寿命 = {@code max_radius / front_speed} 秒；结束时连同射线组一并被回收。
 * 一次推进 = 一次 {@code PhysicsSnapshotReadyEvent}，内部按固定顺序执行
 * <b>推进 → 结算 → 执行</b> 三阶段：</p>
 *
 * <ol>
 *   <li>{@link #advance()} —— DDA + 快照 rayTest，只登记命中，不施加；</li>
 *   <li>{@link #settle()} —— 逐去重键汇总广延量并对外施加一次；</li>
 *   <li>{@link #execute()} —— 统一摧毁本 tick 标记的方块。</li>
 * </ol>
 *
 * <p><b>纯主线程</b>；不持有 {@link ExplosionManager}。</p>
 */
public final class ExplosionInstance {

    /**
     * 方块的参考迎流面积（m²）：一个满方块面，即 {@code base_damage} 标定口径里的 1 m²。
     * <p>近场钳制将方块伤害限制在 {@code base_damage × 1 m²} 以内。
     * 射线受阻或采样稀疏时，实际沉积能量可能低于该上限，详见 {@link #flushPassedBlocks()}。</p>
     */
    private static final float BLOCK_REFERENCE_AREA = 1.0f;

    /** 快照射线只对部件和普通实体代理结算，不处理投射物触发体。 */
    private static final int BLAST_TARGET_GROUPS = CollisionGroups.PHYSICS_BODY | CollisionGroups.PAWN;

    /** 弹坑外圈半损削切的下限比例（相对于整块销毁阈值）：低于此比例仅留掩体不削切。 */
    private static final float PARTIAL_CARVE_THRESHOLD_RATIO = 0.25f;

    /** 连续弹坑球壳的基准边沿破坏比：ratio == CRATER_EDGE_RATIO 时球壳正好穿过方块中心。 */
    private static final float CRATER_EDGE_RATIO = 0.85f;

    /** 爆炸薄壳微体素噪波毛刺强度（配合 {@link VoxelFieldCarve} 共享角点与材质切面形成自然碎裂断口）。 */
    private static final float BLAST_SHELL_ROUGHNESS = 0.58f;

    /** 球壳完全吞没整块的余量（m）：覆盖最大负向噪波摆幅，超过此值直接整块删成空气。 */
    private static final float BLAST_SHELL_FULL_SWALLOW_MARGIN = 0.28f;

    /**
     * 表皮块等待 26 邻块完成物理结算的波前余量（m，略大于体对角线 √3 ≈ 1.732）：
     * 仅滞后 1–2 tick 即可让同一共享角点的 8 个相邻格全部定型，确保跨 tick 场雕刻无缝衔接。
     */
    private static final float SHELL_NEIGHBOR_SETTLE_MARGIN = 1.75f;

    /** 共享角点采样时，未受损存活实心格（含掩体阴影与外圈完好地面）投出的负向收口余量（格）。 */
    private static final float UNTOUCHED_SOLID_CORNER_VOTE = -0.25f;

    /** 单次爆炸允许雕刻的微体素薄壳方块预算上限（防超大当量航弹/核爆刷爆区块重建）。 */
    private static final int MAX_SHELL_CARVE_BLOCKS_PER_EXPLOSION = 384;

    // ==================== 标识与年龄 ====================

    /** 实例标识 */
    public final UUID id;

    /** 起爆随机种子（用于弹坑边缘微体素毛刺噪声） */
    private final long seed;

    /** 不可变的双精度世界坐标。 */
    private final Vec3 origin;

    private final ExplosionParams params;

    /** 造成本次爆炸的伤害源（{@code machine_max:blast}） */
    private final DamageSource source;

    /** 本实例的年龄：起爆为 0，每次 {@link #advance()} 自增 */
    public int tickCount;

    /** 全部射线均终止时为 true */
    @Getter
    private boolean finished;

    // ==================== 射线组与推导常量 ====================

    private final BlastRay[] rays;
    private final int rayCount;
    /** 立体角份额 λ_r = 1/rayCount */
    private final float lambda;

    /**
     * 起爆即视为"已穿透"的穿透键集合（通常只有起爆源自身的命中箱）。
     *
     * <p>起爆点常常落在自身几何内部：殉爆取的是被击毁子系统命中箱的局部形心，射线自该点出发后，
     * 第一次命中的就是包含爆点的那个命中箱，命中距离仍落在近场平台内（{@code d < near_radius}），
     * 因此 {@code I ≈ 1}、穿深按近场满值结算——要么把射线拦死，要么按 η 吃掉相当比例的能量，
     * 表现为爆炸被自身外壳"挡在肚子里"。把这些键在构造时预置进每条射线的去重集合，
     * 即可令其在判定阶段被直接跳过。</p>
     */
    private final Set<PenetrationKey> ignoredKeys;

    // ==================== 累计与待摧毁 ====================

    /** 部件与实体需要加权法线、冲量与命中点。方块只结算击穿能量，各自保留首次命中顺序。 */
    private final Map<Object, BlastAccum> accum = new LinkedHashMap<>();

    /** 同一步内射线共享同一份只读地形。按世界坐标或平台存储坐标缓存含微体素损伤的护甲，推进结束即清空。 */
    private final Long2FloatOpenHashMap stepArmor = new Long2FloatOpenHashMap();

    /** 普通世界方块的受爆与微体素薄壳雕刻状态。 */
    private final CraterSpace worldCrater;

    /** 被本次爆炸命中的区块平台（Sable/VS）局部受爆与雕刻状态，按需延迟分配。 */
    @Nullable
    private Map<String, CraterSpace> platformCraters;

    /** 本次爆炸已消耗的薄壳微体素方块计数（世界与平台共享预算上限，防超大当量刷爆区块重建）。 */
    private int carvedShellBlocksTotal;

    // ==================== 只读依赖与复用缓冲 ====================

    private final WorldSnapshot worldSnapshot;
    private final Level level;

    private final Vec3d rayStart = new Vec3d();
    private final Vec3d rayEnd = new Vec3d();
    private final Vector3f dirTmp = new Vector3f();

    /** 单条线段的方块命中缓冲。坐标只在本条射线消费期间有效，长期持有的位置由结算阶段解包。 */
    private final List<Hit> blockHits = new ArrayList<>();
    private static final Comparator<Hit> BY_FRACTION = Comparator.comparingDouble(hit -> hit.fraction);
    private final List<PhysicsRayTestResult> rayResults = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();

    /**
     * @param level       所在世界
     * @param origin      起爆点（双精度世界坐标，单位为方块）
     * @param params      参数集
     * @param source      伤害源
     * @param seed        起爆种子
     * @param ignoredKeys 起爆即视为已穿透的穿透键；{@code null} 或空集表示不豁免任何目标
     */
    ExplosionInstance(Level level, Vec3 origin, ExplosionParams params, DamageSource source, long seed,
                      @Nullable Set<PenetrationKey> ignoredKeys) {
        this.level = level;
        this.origin = origin;
        this.params = params;
        this.source = source;
        this.seed = seed;
        this.id = UUID.randomUUID();
        this.worldCrater = new CraterSpace(origin, null);
        this.stepArmor.defaultReturnValue(Float.NaN);
        this.rayCount = BlastRayGenerator.adaptiveRayCount(params.nearRadius());
        this.lambda = 1.0f / rayCount;
        this.rays = BlastRayGenerator.generate(seed, rayCount);
        this.ignoredKeys = ignoredKeys == null || ignoredKeys.isEmpty() ? Set.of() : Set.copyOf(ignoredKeys);
        if (!this.ignoredKeys.isEmpty()) {
            // 射线集合在此构造完成，一次性预置：此后 consume 里的 markStruck 对这些键恒返回 false
            for (BlastRay ray : rays) {
                for (PenetrationKey key : this.ignoredKeys) {
                    ray.ignoreKey(key);
                }
            }
        }
        this.worldSnapshot = resolveSnapshot(level);
    }

    private static WorldSnapshot resolveSnapshot(Level level) {
        try {
            return SparkLevel.getPhysicsLevel(level).getWorld().getWorldSnapshot();
        } catch (RuntimeException e) {
            // 物理世界尚未初始化时只检测地形；载具部件和一般实体代理都依赖快照。
            MachineMax.LOGGER.warn("爆炸实例无法取得物理快照，本发爆炸将跳过刚体通道: {}", e.toString());
            return null;
        }
    }

    // ==================== 派生读取 ====================

    /**
     * 主线程：读取推进完毕的波前半径，供诊断。
     *
     * @return 波前半径（方块），不超过截断半径
     */
    public float frontRadius() {
        return (float) Math.min(params.maxRadius(), tickCount * (double) params.advancePerStep());
    }

    public ExplosionParams params() {
        return params;
    }

    /**
     * 主线程：读取爆心。
     *
     * @return 不可变的双精度世界坐标（方块）
     */
    public Vec3 origin() {
        return origin;
    }

    public int rayCount() {
        return rayCount;
    }

    /** 活跃射线数（诊断用）。 */
    public int aliveRayCount() {
        int n = 0;
        for (BlastRay ray : rays) if (ray.isAlive()) n++;
        return n;
    }

    // ==================== 推进期 ====================

    /**
     * 主线程：在一次快照就绪事件中推进所有射线，并登记命中。
     * 所有存活射线共用波前距离，只有最后一步需要裁剪到截断半径。
     */
    void advance() {
        if (finished) return;
        double step = params.advancePerStep();
        double startDistance = tickCount * step;
        tickCount++;
        double endDistance = Math.min(tickCount * step, params.maxRadius());
        boolean lastStep = endDistance >= params.maxRadius();
        boolean hasSnapshotCandidates = hasSnapshotCandidates(endDistance);
        boolean hasPlatformCandidates = hasPlatformCandidates(endDistance);

        boolean anyAlive = false;
        for (BlastRay ray : rays) {
            if (!ray.isAlive()) continue;
            if (ray.isInteracting()) stepRay(ray, startDistance, endDistance, hasSnapshotCandidates, hasPlatformCandidates);
            if (lastStep) ray.kill();
            anyAlive |= ray.isAlive();
        }
        stepArmor.clear();
        finished = !anyAlive;
    }

    /**
     * 主线程：按本步结束波前半径粗筛是否存在移动平台，无平台时跳过逐射线平台检测。
     *
     * @param endDistance 本步结束时的波前半径（方块）
     * @return 爆炸波前范围内至少有一个移动平台时返回 true
     */
    private boolean hasPlatformCandidates(double endDistance) {
        if (!MovingPlatforms.isAvailable()) return false;
        return !MovingPlatforms.intersecting(level,
                new AABB(origin.x - endDistance, origin.y - endDistance, origin.z - endDistance,
                        origin.x + endDistance, origin.y + endDistance, origin.z + endDistance)).isEmpty();
    }

    /**
     * 主线程：用本步结束半径构造立方体，对整个爆炸作一次快照判空。
     *
     * @param endDistance 本步结束时的波前半径（方块）
     * @return 有快照且无法排除部件或实体代理时返回 true；索引不完整时保留逐射线查询
     */
    private boolean hasSnapshotCandidates(double endDistance) {
        if (worldSnapshot == null) return false;

        // 射线的方向分量均在 [-1, 1] 内，且端点与这里使用同一个爆心和推进距离。
        return !worldSnapshot.canSkip(
                new AABB(origin.x - endDistance, origin.y - endDistance, origin.z - endDistance,
                        origin.x + endDistance, origin.y + endDistance, origin.z + endDistance),
                BLAST_TARGET_GROUPS);
    }

    /**
     * 主线程：按爆心与波前距离重建线段，合并地形和快照命中后顺次结算传播。
     *
     * @param ray 待推进且仍参与交互的射线
     * @param startDistance 段起点到爆心的距离（方块）
     * @param endDistance 段终点到爆心的距离（方块），不超过截断半径
     * @param hasSnapshotCandidates 本步的快照候选未能排除，仍需查询刚体与实体代理
     */
    private void stepRay(BlastRay ray, double startDistance, double endDistance,
                         boolean hasSnapshotCandidates, boolean hasPlatformCandidates) {
        rayStart.set(origin.x + ray.dirX() * startDistance,
                origin.y + ray.dirY() * startDistance, origin.z + ray.dirZ() * startDistance);
        rayEnd.set(origin.x + ray.dirX() * endDistance,
                origin.y + ray.dirY() * endDistance, origin.z + ray.dirZ() * endDistance);

        hits.clear();
        walkVoxels(rayStart, rayEnd);
        int blockCount = hits.size();
        if (hasPlatformCandidates) {
            rayTestPlatform(ray, rayStart, rayEnd);
        }
        // 切片由近到远；追加了平台或快照候选时需要稳定归并，同距离方块仍排在刚体前。
        if (hasSnapshotCandidates) {
            rayTestRigid(ray, rayStart, rayEnd);
        }
        if (hits.size() > blockCount && hits.size() > 1) hits.sort(BY_FRACTION);
        if (hits.isEmpty()) return;

        double segmentLength = endDistance - startDistance;
        for (int i = 0; i < hits.size() && ray.isAlive(); i++) {
            consume(ray, hits.get(i), startDistance, segmentLength);
        }
        if (ray.isAlive() && ray.energy() < MMServerConfig.explosionInteractionCutoff()) {
            ray.stopInteracting();
        }
    }

    /**
     * 主线程沿快照线段收集实心切片。同一格只记录首个实心切片的距离，孔洞不产生命中。
     * VoxelCarve 只保证回调期间坐标有效，先将坐标写入当前线段的可复用命中槽。
     *
     * @param from 世界空间起点，单位为方块
     * @param to 世界空间终点，单位为方块
     */
    private void walkVoxels(Vec3d from, Vec3d to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double segLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (segLen <= 1e-9) return;
        double invSegLen = 1.0 / segLen;

        Vec3 fromMc = new Vec3(from.x, from.y, from.z);
        Vec3 toMc = new Vec3(to.x, to.y, to.z);
        TerrainVoxelDamage.walkSolidSlices(level, fromMc, toMc, 0f, slice -> {
            BlockPos pos = slice.blockPos(0);
            if (!hits.isEmpty() && hits.getLast().pos.equals(pos)) return true;
            int index = hits.size();
            if (index == blockHits.size()) blockHits.add(Hit.block());
            Hit hit = blockHits.get(index);
            hit.pos.set(pos);
            hit.state = slice.blockState(0);
            hit.fraction = Math.clamp(slice.startDistance() * invSegLen, 0.0, 1.0);
            hits.add(hit);
            return true;
        });
    }

    /**
     * 主线程：检测当前推进段上的移动平台方块。
     * 区块平台（Sable/VS）按 16³ 微体素切片穿孔遍历多格并保留存储坐标供后续破坏雕刻；
     * Create 装置走只读单次遮挡与冲击查询。
     *
     * @param ray  当前推进的射线
     * @param from 线段起点（双精度世界坐标，单位为方块）
     * @param to   线段终点（双精度世界坐标，单位为方块）
     */
    private void rayTestPlatform(BlastRay ray, Vec3d from, Vec3d to) {
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double segLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (segLen <= 1e-9) return;
        double invSegLen = 1.0 / segLen;
        Vec3 fromMc = new Vec3(from.x, from.y, from.z);
        Vec3 toMc = new Vec3(to.x, to.y, to.z);

        String[] lastPlatformId = {null};
        long[] lastPosKey = {Long.MIN_VALUE};
        MovingPlatforms.walkStorageSlices(level, fromMc, toMc, 0f, (frame, offset, localStart, localEnd, slice) -> {
            BlockPos storagePos = slice.blockPos(0);
            long posKey = storagePos.asLong();
            String pid = frame.getId();
            if (posKey == lastPosKey[0] && pid.equals(lastPlatformId[0])) return true;
            lastPlatformId[0] = pid;
            lastPosKey[0] = posKey;
            double frac = Math.clamp((offset + slice.startDistance()) * invSegLen, 0.0, 1.0);
            Vec3 worldPt = frame.toWorld(slice.entryPoint());
            hits.add(Hit.storagePlatform(frac, frame, storagePos, slice.blockState(0),
                    -ray.dirX(), -ray.dirY(), -ray.dirZ(), worldPt.x, worldPt.y, worldPt.z));
            return true;
        });

        PlatformHit contraptionHit = MovingPlatforms.clipContraptions(level, fromMc, toMc);
        if (contraptionHit != null) {
            Vec3 point = contraptionHit.getLocation();
            double frac = Math.clamp(fromMc.distanceTo(point) * invSegLen, 0.0, 1.0);
            hits.add(Hit.platform(frac, contraptionHit,
                    -ray.dirX(), -ray.dirY(), -ray.dirZ(), point.x, point.y, point.z));
        }
    }

    /**
     * 主线程：用双精度端点查询快照，按 owner 登记载具部件与普通实体。
     * 命中箱按 {@link SubPart#findPickableHitBox(int)} 严格映射：条件失效的框与轮胎辅助球体不登记，
     * 射线继续传播——与投射物、玩家拾取同一条判定；{@code SubPart#getHitBox} 的越界回退不参与本路径。
     *
     * @param ray 当前推进的射线，用于读取传播方向
     * @param from 线段起点（双精度世界坐标，单位为方块）
     * @param to 线段终点（双精度世界坐标，单位为方块）
     */
    private void rayTestRigid(BlastRay ray, Vec3d from, Vec3d to) {
        if (worldSnapshot == null) return;

        worldSnapshot.rayTestDp(from, to, rayResults);

        float dirX = ray.dirX(), dirY = ray.dirY(), dirZ = ray.dirZ();
        for (PhysicsRayTestResult r : rayResults) {
            PhysicsCollisionObject pco = r.getCollisionObject();
            if ((pco.getCollisionGroup() & BLAST_TARGET_GROUPS) == 0) continue;
            if (!(pco instanceof PhysicsRigidBody body)) continue;
            Object owner = PhysicsBodyExtensionKt.getOwner(body);
            double frac = r.getHitFraction();
            double px = from.x + (to.x - from.x) * frac;
            double py = from.y + (to.y - from.y) * frac;
            double pz = from.z + (to.z - from.z) * frac;
            if (owner instanceof Entity entity) {
                if (!entity.isAlive() || entity instanceof MMVehicleEntity) continue;
                hits.add(Hit.entity(frac, entity, -dirX, -dirY, -dirZ, px, py, pz));
                continue;
            }
            if (!(owner instanceof SubPart subPart)) continue;

            int tri = r.triangleIndex();
            PenetrationKey key = PenetrationKey.fromCollision(pco, tri);
            if (key == null) continue;
            // 与投射物、玩家拾取共用同一套严格映射：条件失效的命中箱与轮胎辅助球体返回 null，
            // 本次命中不计入，射线继续传播（见 SubPart#findPickableHitBox）
            HitBox hitBox = subPart.findPickableHitBox(tri);
            if (hitBox == null) continue;

            // 真实几何法线，统一朝向爆心（与射线方向同向时翻转）
            Vector3f n = r.getHitNormalLocal(null);
            if (n.dot(dirTmp.set(dirX, dirY, dirZ)) > 0f) {
                n.negateLocal();
            }
            hits.add(Hit.rigid(frac, subPart, hitBox, key, n.x, n.y, n.z, px, py, pz));
        }
    }

    /**
     * 主线程：判断命中是否拦下本射线，击穿则折减能量，并把原始数据登记进累积表。
     * <b>只登记，不施加</b>。
     *
     * @param ray 命中目标的活跃射线
     * @param hit 当前命中
     * @param startDistance 段起点到爆心的距离（方块）
     * @param segmentLength 本步沿传播方向的有效推进距离（方块）
     */
    private void consume(BlastRay ray, Hit hit, double startDistance, double segmentLength) {
        // 先做射线生命周期去重，跨步重访同一掩体无需再次读损伤或计算场强。
        Object key = switch (hit.kind) {
            case Hit.KIND_BLOCK -> hit.pos;
            case Hit.KIND_PLATFORM -> new PlatformBlockKey(hit.platformFrame.getId(), hit.pos.immutable());
            case Hit.KIND_RIGID -> hit.key;
            default -> hit.entity;
        };
        if (!ray.markStruck(key)) return;

        float d = (float) (startDistance + hit.fraction * segmentLength);
        float e = ray.energy();
        float intensity = BlastField.rayIntensity(e, d, params);
        float aPen = params.basePenetration() * intensity;
        float w = e * lambda;
        if (hit.kind == Hit.KIND_BLOCK) {
            long posKey = hit.pos.asLong();
            float aBlock = cachedBlockArmor(posKey, hit.pos, hit.state);
            boolean penetrated = aPen > aBlock;
            // 未击穿也占首命中顺序，保证同格其他射线击穿后，薄壳预算和掉落顺序确定。
            if (params.destroyBlocks()) worldCrater.blockEnergy.addTo(posKey, penetrated ? w : 0f);
            if (penetrated) ray.absorb(eta(aPen, aBlock));
            else ray.kill();
            return;
        }
        if (hit.kind == Hit.KIND_PLATFORM) {
            boolean isStorage = hit.platformFrame.getEntityId() == null;
            float aBlock;
            if (isStorage) {
                aBlock = cachedBlockArmor(hit.pos.asLong(), hit.pos, hit.state);
            } else {
                aBlock = MMServerConfig.explosionArmorK()
                        * ArmorUtil.getBlockArmor(EmptyBlockGetter.INSTANCE, hit.state, BlockPos.ZERO);
            }
            float footprintSqrtI = BlastField.footprint(d, params) * (float) Math.sqrt(intensity);
            BlastAccum acc = accumFor(hit.platformFrame.getId());
            acc.platformFrame = hit.platformFrame;
            acc.hitCount++;
            acc.sumFootprintSqrtI += footprintSqrtI;
            accumulateWeights(acc, w, hit);
            boolean penetrated = aPen > aBlock;
            if (isStorage && params.destroyBlocks()) {
                platformCraterFor(hit.platformFrame).blockEnergy.addTo(hit.pos.asLong(), penetrated ? w : 0f);
            }
            if (penetrated) ray.absorb(eta(aPen, aBlock));
            else ray.kill();
            return;
        }

        float footprintSqrtI = BlastField.footprint(d, params) * (float) Math.sqrt(intensity);
        switch (hit.kind) {
            case Hit.KIND_RIGID -> {
                SubPart subPart = hit.subPart;
                // 逐射线判定上下文：入射角恒 0（法线取射线反向、速度取射线方向），跳弹分支不可达
                BFDamageContext ctx = BFDamageContext.builder()
                        .source(source)
                        .baseDamage(0f)
                        .penetration(aPen)
                        .hitVelocity(new Vec3(ray.dirX(), ray.dirY(), ray.dirZ()))
                        .hitNormal(new Vec3(-ray.dirX(), -ray.dirY(), -ray.dirZ()))
                        .hitPoint(new Vec3(hit.px, hit.py, hit.pz))
                        .build();
                ctx.extensions().set(MMDamageExtensions.HIT_BOX, hit.hitBox);

                PenetrationResult result = subPart.resolvePenetration(ctx);
                float effPen = subPart.modifyPenetration(ctx);
                float rha = subPart.getRHA(ctx);
                // 未击穿但命中箱材质声明了钝伤（{@code armor.unpen_power > 0}）：这一段被挡下的
                // 能量全额沉积在这层材料上，由护甲侧的 SubPart#calculateFinalDamage 按
                // (A_pen/RHA)^unpen_power 折算成残余伤害；没有钝伤的材质（rha、复合装甲等）
                // 不计入沉积能量，被挡住的射线就地终止。
                boolean blunt = result != PenetrationResult.PENETRATED && hit.hitBox.hasUnpenDamage();

                BlastAccum acc = accumFor(hit.key);
                acc.subPart = subPart;
                acc.hitBox = hit.hitBox;
                acc.hitCount++;
                acc.maxAPen = Math.max(acc.maxAPen, aPen);
                acc.sumFootprintSqrtI += footprintSqrtI;
                accumulateWeights(acc, w, hit);
                if (result == PenetrationResult.PENETRATED) {
                    acc.deltaE += w;
                    ray.absorb(eta(effPen, rha));
                } else {
                    if (blunt) acc.deltaE += w;
                    ray.kill();
                }
            }
            case Hit.KIND_ENTITY -> {
                BlastAccum acc = accumFor(hit.entity);
                acc.hitCount++;
                // 实体不延续传播：ΔE 按"到达"计
                acc.deltaE += w;
                acc.sumFootprintSqrtI += footprintSqrtI;
                accumulateWeights(acc, w, hit);
                // 实体不阻碍传播，故不 kill
            }
            default -> {
            }
        }
    }

    /** 能量加权的法线与命中点累加（权重 = E_r·λ_r）。 */
    private static void accumulateWeights(BlastAccum acc, float w, Hit hit) {
        acc.weightSum += w;
        acc.wNx += w * hit.nx;
        acc.wNy += w * hit.ny;
        acc.wNz += w * hit.nz;
        acc.wPx += w * hit.px;
        acc.wPy += w * hit.py;
        acc.wPz += w * hit.pz;
    }

    /** 主线程查询并缓存单步方块等效抗爆护甲（含微体素剩余占比折减）。 */
    private float cachedBlockArmor(long posKey, BlockPos pos, BlockState state) {
        float aBlock = stepArmor.get(posKey);
        if (Float.isNaN(aBlock)) {
            float armorFactor = TerrainVoxelDamage.hasDamage(level, pos)
                    ? Math.clamp(TerrainVoxelDamage.getRemainingSolidRatio(level, pos), 0.1f, 1.0f)
                    : 1.0f;
            aBlock = MMServerConfig.explosionArmorK()
                    * ArmorUtil.getBlockArmor(level, state, pos) * armorFactor;
            stepArmor.put(posKey, aBlock);
        }
        return aBlock;
    }

    /** 主线程按区块平台标识延迟获取局部受爆雕刻状态，首次命中时锚定局部爆心。 */
    private CraterSpace platformCraterFor(PlatformFrame frame) {
        if (platformCraters == null) {
            platformCraters = new LinkedHashMap<>(2);
        }
        CraterSpace space = platformCraters.get(frame.getId());
        if (space == null) {
            space = new CraterSpace(frame.toLocal(origin), frame);
            platformCraters.put(frame.getId(), space);
        } else {
            space.platformFrame = frame;
        }
        return space;
    }

    private BlastAccum accumFor(Object key) {
        return accum.computeIfAbsent(key, k -> new BlastAccum());
    }

    /** 传输效率 η = (A_pen / (A_pen + A_armor))²。 */
    private static float eta(float aPen, float aArmor) {
        if (aArmor <= 0f) return 1f;
        float denom = aPen + aArmor;
        if (denom <= 0f) return 1f;
        float r = aPen / denom;
        return r * r;
    }

    // ==================== 结算期与施加 ====================

    /**
     * 主线程按键向部件和实体施加本步命中，再合并地形能量。
     * 各类目标按首次命中顺序结算，方块等待波前越过整格。
     */
    void settle() {
        if (!accum.isEmpty()) {
            Iterator<Map.Entry<Object, BlastAccum>> it = accum.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Object, BlastAccum> entry = it.next();
                Object key = entry.getKey();
                BlastAccum acc = entry.getValue();
                if (key instanceof PenetrationKey) {
                    settleSubPart(acc);
                } else if (key instanceof Entity entity) {
                    settleEntity(entity, acc);
                } else if (key instanceof String && acc.platformFrame != null) {
                    settlePlatform(acc);
                }
            }
            accum.clear();
        }
        settleCraterSpace(worldCrater);
        if (platformCraters != null) {
            for (CraterSpace space : platformCraters.values()) {
                settleCraterSpace(space);
            }
        }
    }

    /** 主线程结算单个坐标空间（普通世界或某个区块平台）的本步能量并推进已越过波前的方块。 */
    private void settleCraterSpace(CraterSpace space) {
        if (!space.blockEnergy.isEmpty()) {
            if (MMServerConfig.explosionBlockDamage()) {
                var blocks = space.blockEnergy.long2FloatEntrySet().fastIterator();
                while (blocks.hasNext()) {
                    var entry = blocks.next();
                    if (entry.getFloatValue() > 0f) settleBlock(space, entry.getLongKey(), entry.getFloatValue());
                }
            }
            space.blockEnergy.clear();
        }
        flushPassedBlocks(space);
    }

    /** 主线程向移动平台提交本步爆炸聚合冲量；Create 装置自动忽略，Sable/VS 船体按质心力臂受力。 */
    private void settlePlatform(BlastAccum acc) {
        if (!(level instanceof ServerLevel serverLevel) || acc.platformFrame == null) return;
        float impulse = BlastField.impulse(acc.sumFootprintSqrtI, params);
        if (!(impulse > 0f) || !Float.isFinite(impulse)) return;
        Vec3 normal = averagedNormal(acc);
        Vec3 point = averagedPoint(acc);
        MovingPlatforms.applyImpulseAt(serverLevel, acc.platformFrame, point, normal.scale(-impulse));
    }

    /** 聚合后每个 HitBox 每 tick 只 hurt 一次；代表穿深取本键最大的 A_pen。 */
    private void settleSubPart(BlastAccum acc) {
        if (acc.subPart == null) return;
        float damage = BlastField.damage(acc.deltaE, params, partReferenceArea(acc.subPart));
        float impulse = BlastField.impulse(acc.sumFootprintSqrtI, params);
        Vec3 normal = averagedNormal(acc);
        Vec3 point = averagedPoint(acc);

        BFDamageContext ctx = BFDamageContext.builder()
                .source(source)
                .baseDamage(damage)                 // 可为 0：D=0 时仍要投递冲量
                .penetration(acc.maxAPen)
                .hitNormal(normal)
                .hitVelocity(normal.scale(-1))      // 入射角 0；冲量方向 = -n̄（推离爆心）
                .hitPoint(point)
                .build();
        ctx.extensions().set(MMDamageExtensions.HIT_BOX, acc.hitBox);
        ctx.extensions().set(BFDamageExtensions.IMPULSE, impulse); // 必须显式写入，即使为 0
        // 板后崩落倍率：只影响产片判定用的相对穿深，实际穿深与传播都不变
        ctx.extensions().set(MMDamageExtensions.SPALL_PENETRATION_MULTIPLIER,
                params.spallPenetrationMultiplier());
        BFDamageApi.hurt(acc.subPart, ctx);
    }

    /**
     * 主线程合并本步击穿能量，首次命中时记录方块的几何距离。
     * 波前越过整格后，{@link #flushPassedBlocks(CraterSpace)} 才按参考面积换算伤害，
     * 乘入本发倍率、服务端方块换算系数和地形倍率，再与实时耐久比较。
     *
     * @param space  目标受爆坐标空间（世界或区块平台）
     * @param posKey 本步有击穿能量的打包方块坐标
     * @param deltaE 本步所有击穿该格的射线能量份额之和
     */
    private void settleBlock(CraterSpace space, long posKey, float deltaE) {
        // 每步先求和，再跨步累加，保持浮点加法顺序。
        PendingBlockBlast entry = space.activeBlocks.get(posKey);
        if (entry == null) {
            entry = new PendingBlockBlast(space.blastOrigin, posKey);
            space.activeBlocks.put(posKey, entry);
        }
        entry.cumulativeDeltaE += deltaE;
    }

    /**
     * 主线程将波前已完全越过（{@code frontRadius >= dFar}）或爆炸已结束时的受爆方块一次性结算：
     * <ul>
     *   <li>内圈深核（球壳完全吞没整块）：立即进入 {@code space.pendingDestroy} 随波前摧毁，并记入
     *       {@code evaluatedBlastRadii} / {@code destroyedBlockKeys} 供共享角点场与表面余温接力；</li>
     *   <li>表面薄壳（球壳切过该块）：记入物理等效半径 {@code dCenter * sqrt(ratio / CRATER_EDGE_RATIO)}
     *       并滞后 {@value #SHELL_NEIGHBOR_SETTLE_MARGIN}m 等待 26 邻块定型，随后统一交
     *       {@link VoxelFieldCarve#fromCorners} 共享角点连续雕刻，彻底消除跨材质/掩体阴影垂直台阶；</li>
     *   <li>外圈未达球壳半径的方块：直接跳过不留损伤。</li>
     * </ul>
     */
    private void flushPassedBlocks(CraterSpace space) {
        float waveRadius = frontRadius();
        if (!space.activeBlocks.isEmpty()) {
            float blockFactor = params.blockDamageFactor()
                    * MMServerConfig.explosionBlockDamageFactor()
                    * MMServerConfig.explosionTerrainDamageMultiplier();
            if (blockFactor <= 0f) {
                if (finished) space.activeBlocks.clear();
            } else {
                var it = space.activeBlocks.long2ObjectEntrySet().fastIterator();
                while (it.hasNext()) {
                    var mapEntry = it.next();
                    PendingBlockBlast blast = mapEntry.getValue();
                    if (!finished && waveRadius < blast.dFar) continue;
                    long posKey = mapEntry.getLongKey();
                    it.remove();

                    float damage = BlastField.damage(blast.cumulativeDeltaE, params, BLOCK_REFERENCE_AREA) * blockFactor;
                    if (damage <= 0f) continue;

                    BlockPos pos = BlockPos.of(posKey);
                    BlockState state = space.platformFrame != null
                            ? space.platformFrame.stateAt(level, pos)
                            : level.getBlockState(pos);
                    if (state == null || state.isAir()) continue;

                    float threshold = DamageUtil.getMaxBlockDurability(level, state, pos);
                    if (!(threshold > 0f)) continue;

                    float ratio = damage / threshold;
                    if (ratio < PARTIAL_CARVE_THRESHOLD_RATIO) continue;

                    float shellRadius = (float) (blast.dCenter * Math.sqrt(ratio / CRATER_EDGE_RATIO));
                    if (shellRadius >= blast.dFar + BLAST_SHELL_FULL_SWALLOW_MARGIN) {
                        space.evaluatedBlastRadii.put(posKey, shellRadius);
                        space.destroyedBlockKeys.add(posKey);
                        space.pendingDestroy.add(pos);
                    } else if (shellRadius > blast.dNear - BLAST_SHELL_FULL_SWALLOW_MARGIN) {
                        if (carvedShellBlocksTotal < MAX_SHELL_CARVE_BLOCKS_PER_EXPLOSION) {
                            space.evaluatedBlastRadii.put(posKey, shellRadius);
                            space.deferredShellCarves.put(pos, new PendingShellCarve(shellRadius, blast.dFar));
                            carvedShellBlocksTotal++;
                        } else if (ratio > 1.0f) {
                            space.evaluatedBlastRadii.put(posKey, shellRadius);
                            space.destroyedBlockKeys.add(posKey);
                            space.pendingDestroy.add(pos);
                        }
                    }
                }
            }
        }

        if (!space.deferredShellCarves.isEmpty()) {
            Iterator<Map.Entry<BlockPos, PendingShellCarve>> shellIt = space.deferredShellCarves.entrySet().iterator();
            while (shellIt.hasNext()) {
                Map.Entry<BlockPos, PendingShellCarve> entry = shellIt.next();
                if (!finished && waveRadius < entry.getValue().dFar + SHELL_NEIGHBOR_SETTLE_MARGIN) continue;
                shellIt.remove();
                space.readyShellCarves.put(entry.getKey(), entry.getValue().shellRadius);
            }
        }
    }

    /** 实体伤害交 BF/原版链条；击退沿推离爆心方向，按 {@link KnockbackUtil} 折算质量与每 tick 速度。 */
    private void settleEntity(Entity entity, BlastAccum acc) {
        if (entity.isRemoved()) return;
        float damage = BlastField.damage(acc.deltaE, params, entityReferenceArea(entity));
        float impulse = BlastField.impulse(acc.sumFootprintSqrtI, params);
        Vec3 normal = averagedNormal(acc);
        Vec3 point = averagedPoint(acc);

        BFDamageContext ctx = BFDamageContext.builder()
                .source(source)
                .baseDamage(damage)
                .penetration(0f)
                .hitNormal(normal)
                .hitVelocity(normal.scale(-1))
                .hitPoint(point)
                .build();
        ctx.extensions().set(BFDamageExtensions.IMPULSE, impulse);
        BFDamageApi.hurt(entity, ctx);

        if (impulse > 0f) {
            // 冲量沿"推离爆心"方向（-n̄）施加；Δv = J / m 与 m/s → 方块/tick 的折算、
            // 以及生物的击退抗性折减都收在 KnockbackUtil 里
            KnockbackUtil.applyImpulse(entity, impulse, normal.scale(-1));
        }
    }

    /**
     * 一般实体的参考迎流面积（m²）：优先取当前 {@code getBoundingBox()} 的迎流截面
     * {@code max(xsize, zsize) × ysize}，使在座乘员按坐姿实际投影面积承受爆压，
     * 站立实体与原 {@code bbWidth × bbHeight} 口径一致。非有限或非正值退回 {@code bbWidth × bbHeight}
     * 再兜底 1 m² 标定面，保证钳制永远有界。
     */
    private static float entityReferenceArea(Entity entity) {
        AABB bb = entity.getBoundingBox();
        double w = Math.max(bb.getXsize(), bb.getZsize());
        double h = bb.getYsize();
        double area = w * h;
        if (Double.isFinite(area) && area > 0.0) {
            return (float) area;
        }
        float fallback = (float) (entity.getBbWidth() * entity.getBbHeight());
        return Float.isFinite(fallback) && fallback > 0f ? fallback : BLOCK_REFERENCE_AREA;
    }

    /**
     * 零件的参考迎流面积（m²）：取其装车包围盒的最大截面。
     *
     * <p>命中框没有自有面积，且一个零件上可有多个命中框；用零件包围盒的<b>最大</b>截面作为上界，
     * 保证"钳制不会削减远场伤害"（远场 {@code ΔE/Φ₀} 恒不超过该零件的真实迎流面积），
     * 而在近场它把伤害压到零件尺度。取最大面而非投影面是刻意的：投影面依赖爆点方位，
     * 会让同一零件的上限随爆点方位跳变。</p>
     */
    private static float partReferenceArea(SubPart subPart) {
        AABB bb = subPart.getPhysicsBoundingBox();
        if (bb == null) return BLOCK_REFERENCE_AREA;
        double dx = bb.getXsize(), dy = bb.getYsize(), dz = bb.getZsize();
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) return BLOCK_REFERENCE_AREA;
        double area = Math.max(Math.max(dx * dy, dx * dz), dy * dz);
        return Double.isFinite(area) && area > 0 ? (float) area : BLOCK_REFERENCE_AREA;
    }

    /** 能量加权法线均值（朝爆心）；无命中时为 (0,1,0) 兜底。 */
    private static Vec3 averagedNormal(BlastAccum acc) {        if (acc.weightSum <= 0f) return new Vec3(0, 1, 0);
        Vec3 v = new Vec3(acc.wNx, acc.wNy, acc.wNz);
        return v.lengthSqr() < 1e-9 ? new Vec3(0, 1, 0) : v.normalize();
    }

    /** 能量加权命中点均值。 */
    private static Vec3 averagedPoint(BlastAccum acc) {
        if (acc.weightSum <= 0f) return Vec3.ZERO;
        return new Vec3(acc.wPx / acc.weightSum, acc.wPy / acc.weightSum, acc.wPz / acc.weightSum);
    }

    // ==================== 执行期 ====================

    /**
     * 主线程先按共享角点有符号场（{@link VoxelFieldCarve}）批量雕刻已定型的薄壳表皮并向深核后方实心壁接力焦黑/红热，
     * 再统一摧毁本 tick 标记的深核方块（含普通世界与被命中的区块平台）。
     */
    void execute() {
        executeSpace(worldCrater);
        if (platformCraters != null) {
            for (CraterSpace space : platformCraters.values()) {
                executeSpace(space);
            }
            if (finished) {
                platformCraters.clear();
            }
        }
    }

    /** 主线程在单个坐标空间（普通世界或指定区块平台）提交薄壳雕刻与深核整块移除。 */
    private void executeSpace(CraterSpace space) {
        if (space.pendingDestroy.isEmpty() && space.readyShellCarves.isEmpty()) {
            if (finished) space.clearCarveScratch();
            return;
        }

        if (!space.deferredShellCarves.isEmpty() || !space.readyShellCarves.isEmpty()) {
            for (BlockPos pos : space.pendingDestroy) {
                space.deferredShellCarves.remove(pos);
                space.readyShellCarves.remove(pos);
            }
        }
        if (!space.readyShellCarves.isEmpty() && level instanceof ServerLevel serverLevel) {
            // 只有构造角点场才需要事先确认空腔。纯整块破坏直接进入逐格复核。
            space.pendingDestroy.removeIf(pos -> {
                BlockState state = space.platformFrame != null
                        ? space.platformFrame.stateAt(level, pos)
                        : level.getBlockState(pos);
                return state == null || state.isAir();
            });
            executeShellFieldCarve(serverLevel, space, space.pendingDestroy);
        }

        boolean drop = params.dropItems();
        for (BlockPos pos : space.pendingDestroy) {
            // 雕刻或前一格的邻居更新可能已改变该格，掉落与移除必须使用此刻的状态。
            BlockState state = space.platformFrame != null
                    ? space.platformFrame.stateAt(level, pos)
                    : level.getBlockState(pos);
            if (state == null || state.isAir()) continue;
            if (drop) {
                BlockEntity blockEntity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
                Block.dropResources(state, level, pos, blockEntity, null, ItemStack.EMPTY);
            }
            // removeBlock 保留方块中的流体。此处避免调用 Level#destroyBlock。
            // 后者会逐方块发 levelEvent(2001)（N 次网络广播 + N 个客户端音效实例与方块粒子），
            // 大批量破坏时开销显著，且起爆音效与粒子已覆盖听感与观感。
            level.removeBlock(pos, false);
            if (space.platformFrame != null && level instanceof ServerLevel serverLevel) {
                MovingPlatforms.invalidate(serverLevel, pos);
            }
        }

        space.pendingDestroy.clear();
        space.readyShellCarves.clear();
        if (finished) {
            space.clearCarveScratch();
        }
    }

    private void executeShellFieldCarve(ServerLevel serverLevel, CraterSpace space, List<BlockPos> confirmedDestroy) {
        VoxelCarveProfile warmBase = buildBlastCarveProfile();
        VoxelCarveProfile coldBase = VoxelCarveProfile.rough(BLAST_SHELL_ROUGHNESS, (int) seed);

        // 孤立单块微擦伤（无深核空腔也无相邻表皮块可共享角点）走单块球切，避免四邻完好实心块将唯一角点全部拉负
        if (space.readyShellCarves.size() == 1 && confirmedDestroy.isEmpty() && space.destroyedBlockKeys.isEmpty()) {
            Map.Entry<BlockPos, Float> single = space.readyShellCarves.entrySet().iterator().next();
            BlockPos pos = single.getKey();
            BlockState state = space.platformFrame != null
                    ? space.platformFrame.stateAt(serverLevel, pos)
                    : serverLevel.getBlockState(pos);
            if (state != null && !state.isAir()) {
                VoxelCarveProfile profile = (isColdSurfaceBlock(state) ? coldBase : warmBase)
                        .withSurface(resolveExplosionSurfaceStyle(state));
                TerrainVoxelDamage.carveSphereInBlock(serverLevel, pos, space.blastOrigin, single.getValue(), profile);
            }
            return;
        }

        EnumMap<VoxelSurfaceStyle, List<BlockPos>> warmBuckets = new EnumMap<>(VoxelSurfaceStyle.class);
        EnumMap<VoxelSurfaceStyle, List<BlockPos>> coldBuckets = new EnumMap<>(VoxelSurfaceStyle.class);
        for (BlockPos pos : space.readyShellCarves.keySet()) {
            BlockState state = space.platformFrame != null
                    ? space.platformFrame.stateAt(serverLevel, pos)
                    : serverLevel.getBlockState(pos);
            if (state == null || state.isAir()) continue;
            VoxelSurfaceStyle style = resolveExplosionSurfaceStyle(state);
            EnumMap<VoxelSurfaceStyle, List<BlockPos>> map = isColdSurfaceBlock(state) ? coldBuckets : warmBuckets;
            map.computeIfAbsent(style, k -> new ArrayList<>()).add(pos);
        }
        if (warmBuckets.isEmpty() && coldBuckets.isEmpty()) return;

        VoxelFieldCarve.Builder sharedBuilder = VoxelFieldCarve.fromCorners(buildBlastFieldSampler(serverLevel, space))
                .assumeEmpty(confirmedDestroy)
                .origin(space.blastOrigin);

        for (Map.Entry<VoxelSurfaceStyle, List<BlockPos>> entry : warmBuckets.entrySet()) {
            VoxelFieldCarve field = sharedBuilder.targets(entry.getValue()).build();
            TerrainVoxelDamage.carveField(serverLevel, field, warmBase.withSurface(entry.getKey()));
        }
        for (Map.Entry<VoxelSurfaceStyle, List<BlockPos>> entry : coldBuckets.entrySet()) {
            VoxelFieldCarve field = sharedBuilder.targets(entry.getValue()).build();
            TerrainVoxelDamage.carveField(serverLevel, field, coldBase.withSurface(entry.getKey()));
        }
    }

    /**
     * 构造 O(1) 物理共享角点采样器：
     * <ul>
     *   <li>对网格角点 {@code (gx, gy, gz)} 相邻的 8 格中所有已定型受损格求连续径向余量 {@code shellRadius - dCorner}；</li>
     *   <li>未受损的存活实心格（含外圈完好地面、黑曜石、载具阴影遮挡块）投出 {@value #UNTOUCHED_SOLID_CORNER_VOTE}，
     *       令表皮在掩体与完好地形边界自然斜切收口，消除 90° 硬台阶；</li>
     *   <li>世界原有空气格不参与投票，避免薄墙背面被墙后空气反向误切。</li>
     * </ul>
     */
    private VoxelFieldCarve.Sampler buildBlastFieldSampler(ServerLevel serverLevel, CraterSpace space) {
        Vec3 blastOrigin = space.blastOrigin;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        return (gx, gy, gz) -> {
            double dx = gx - blastOrigin.x;
            double dy = gy - blastOrigin.y;
            double dz = gz - blastOrigin.z;
            float dCorner = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);

            float sum = 0f;
            float weight = 0f;
            for (int iz = 0; iz <= 1; iz++) {
                int bz = gz - iz;
                for (int iy = 0; iy <= 1; iy++) {
                    int by = gy - iy;
                    for (int ix = 0; ix <= 1; ix++) {
                        int bx = gx - ix;
                        long key = BlockPos.asLong(bx, by, bz);
                        float r = space.evaluatedBlastRadii.get(key);
                        if (!Float.isNaN(r)) {
                            float margin = r - dCorner;
                            float vote = space.destroyedBlockKeys.contains(key)
                                    ? Math.clamp(margin, 0.35f, 1.50f)
                                    : Math.clamp(margin, -0.85f, 1.25f);
                            sum += vote;
                            weight += 1.0f;
                        } else {
                            cursor.set(bx, by, bz);
                            BlockState neighbor = space.platformFrame != null
                                    ? space.platformFrame.stateAt(serverLevel, cursor)
                                    : serverLevel.getBlockState(cursor);
                            if (neighbor != null && !neighbor.isAir()) {
                                sum += UNTOUCHED_SOLID_CORNER_VOTE;
                                weight += 1.0f;
                            }
                        }
                    }
                }
            }
            return weight > 0f ? (sum / weight) : -0.5f;
        };
    }

    /**
     * 构造本发爆炸薄壳的微体素雕刻轮廓：
     * 以 {@link VoxelCarveProfile#blast}（{@code scorch = 0.85, heat = 0.45}）为基准，
     * 按近场半径 {@code nearRadius} 在 {@code [1.5m, 4.5m]} 内将爆心余热平滑抬升至 {@code 0.85}。
     */
    private VoxelCarveProfile buildBlastCarveProfile() {
        float radiusNorm = Math.clamp((params.nearRadius() - 1.5f) / 3.0f, 0f, 1f);
        float heat = 0.55f + 0.30f * radiusNorm;
        return VoxelCarveProfile.blast(BLAST_SHELL_ROUGHNESS, (int) seed).withHeat(heat);
    }

    /** 判断方块是否属于冰雪/树叶等不该产生焦黑与红热发光的冷材质表面。 */
    public static boolean isColdSurfaceBlock(BlockState state) {
        return state.is(BlockTags.ICE) || state.is(BlockTags.SNOW) || state.is(BlockTags.LEAVES);
    }

    /**
     * 按方块物理材质解析爆炸坑壁切面风格：
     * <ul>
     *   <li>木材、泥土、沙砾、草皮、羊毛 → {@link VoxelSurfaceStyle#CHIPPED}（片状崩裂/撕裂）；</li>
     *   <li>金属、铜、下界合金、铁砧、锁链 → {@link VoxelSurfaceStyle#STANDARD}（韧性撕扯/熔蚀）；</li>
     *   <li>其余石材、砖块、混凝土等硬脆建材 → {@link VoxelSurfaceStyle#BLOCKY}（块状剥落）。</li>
     * </ul>
     */
    public static VoxelSurfaceStyle resolveExplosionSurfaceStyle(BlockState state) {
        if (state.is(BlockTags.BEACON_BASE_BLOCKS) || state.is(BlockTags.ANVIL)) {
            return VoxelSurfaceStyle.STANDARD;
        }
        SoundType sound = state.getSoundType();
        if (sound == SoundType.METAL
                || sound == SoundType.COPPER
                || sound == SoundType.NETHERITE_BLOCK
                || sound == SoundType.ANVIL
                || sound == SoundType.CHAIN) {
            return VoxelSurfaceStyle.STANDARD;
        }
        if (state.is(BlockTags.LOGS) || state.is(BlockTags.PLANKS) || state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND) || state.is(BlockTags.WOOL) || state.is(BlockTags.LEAVES)
                || sound == SoundType.WOOD
                || sound == SoundType.BAMBOO_WOOD
                || sound == SoundType.CHERRY_WOOD
                || sound == SoundType.NETHER_WOOD
                || sound == SoundType.WOOL
                || sound == SoundType.GRAVEL
                || sound == SoundType.GRASS
                || sound == SoundType.SAND
                || sound == SoundType.MUD
                || sound == SoundType.SOUL_SAND
                || sound == SoundType.SOUL_SOIL) {
            return VoxelSurfaceStyle.CHIPPED;
        }
        return VoxelSurfaceStyle.BLOCKY;
    }

    /** 单个坐标空间（普通世界或指定区块平台）的跨 tick 弹坑结算与微体素薄壳雕刻状态。 */
    private static final class CraterSpace {
        final Vec3 blastOrigin;
        @Nullable
        PlatformFrame platformFrame;
        final Long2FloatLinkedOpenHashMap blockEnergy = new Long2FloatLinkedOpenHashMap();
        final Long2ObjectLinkedOpenHashMap<PendingBlockBlast> activeBlocks = new Long2ObjectLinkedOpenHashMap<>();
        final List<BlockPos> pendingDestroy = new ArrayList<>();
        final Map<BlockPos, PendingShellCarve> deferredShellCarves = new LinkedHashMap<>();
        final Map<BlockPos, Float> readyShellCarves = new LinkedHashMap<>();
        final Long2FloatOpenHashMap evaluatedBlastRadii = new Long2FloatOpenHashMap();
        final LongOpenHashSet destroyedBlockKeys = new LongOpenHashSet();

        CraterSpace(Vec3 blastOrigin, @Nullable PlatformFrame platformFrame) {
            this.blastOrigin = blastOrigin;
            this.platformFrame = platformFrame;
            this.evaluatedBlastRadii.defaultReturnValue(Float.NaN);
        }

        void clearCarveScratch() {
            deferredShellCarves.clear();
            evaluatedBlastRadii.clear();
            destroyedBlockKeys.clear();
        }
    }

    private record PendingShellCarve(float shellRadius, double dFar) {
    }

    // ==================== 内部结构 ====================

    /**
     * 本 tick 对<b>一个去重键</b>的累积。
     *
     * <p>两个求和范围不同，这是设计口径的直接体现，不可混用：
     * {@link #deltaE} 只累加<b>被击穿</b>的射线（实体键按"到达"计），是伤害分子的<b>原始能量和</b>
     * ——近场钳制不在这里做，而在 {@link #settle} 阶段按目标参考面积收口（见
     * {@link BlastField#damage(float, ExplosionParams, float)}）；
     * {@link #sumFootprintSqrtI} 与权重累加<b>全部命中</b>的射线。</p>
     */
    private static final class BlastAccum {
        /** 击穿射线的能量之和 —— 伤害的分子（实体键按"到达"计） */
        float deltaE;
        /** 全部命中射线的冲量项 A_r·√I_r 之和 */
        float sumFootprintSqrtI;
        /** 能量加权法线累加 */
        float wNx, wNy, wNz;
        /** 能量加权命中点累加 */
        double wPx, wPy, wPz;
        /** 权重分母 */
        double weightSum;
        /** 本键上最大的 A_pen —— 聚合 hurt 的代表穿深 */
        float maxAPen;
        /** 零件侧：本键对应的命中框 */
        HitBox hitBox;
        /** 零件侧：本键对应的零件 */
        SubPart subPart;
        /** 移动平台侧：本键对应的平台快照 */
        PlatformFrame platformFrame;
        /** 本键命中的射线数，用于诊断 */
        int hitCount;
    }

    /** 移动平台单格去重键，避免同一条爆炸射线跨步重复消耗同一平台方块。 */
    private record PlatformBlockKey(String platformId, BlockPos localPos) {}

    /** 单个受爆方块在波前扫过期间的跨 tick 累积状态及与爆心的几何距离边界。 */
    private static final class PendingBlockBlast {
        float cumulativeDeltaE;
        final double dNear;
        final double dCenter;
        final double dFar;

        /**
         * 主线程在此格首次累积时计算到爆心的距离，等待波前越过后才创建不可变坐标。
         *
         * @param origin 爆心世界坐标，单位为方块
         * @param posKey 方块打包坐标
         */
        PendingBlockBlast(Vec3 origin, long posKey) {
            double minX = BlockPos.getX(posKey);
            double minY = BlockPos.getY(posKey);
            double minZ = BlockPos.getZ(posKey);
            double maxX = minX + 1.0;
            double maxY = minY + 1.0;
            double maxZ = minZ + 1.0;

            double nearX = Math.clamp(origin.x, minX, maxX) - origin.x;
            double nearY = Math.clamp(origin.y, minY, maxY) - origin.y;
            double nearZ = Math.clamp(origin.z, minZ, maxZ) - origin.z;
            this.dNear = Math.sqrt(nearX * nearX + nearY * nearY + nearZ * nearZ);

            double cx = minX + 0.5 - origin.x;
            double cy = minY + 0.5 - origin.y;
            double cz = minZ + 0.5 - origin.z;
            this.dCenter = Math.sqrt(cx * cx + cy * cy + cz * cz);

            double farX = Math.max(Math.abs(minX - origin.x), Math.abs(maxX - origin.x));
            double farY = Math.max(Math.abs(minY - origin.y), Math.abs(maxY - origin.y));
            double farZ = Math.max(Math.abs(minZ - origin.z), Math.abs(maxZ - origin.z));
            this.dFar = Math.sqrt(farX * farX + farY * farY + farZ * farZ);
        }
    }

    /** 合并序列中的一条原始命中（推进期只登记）。 */
    private static final class Hit {
        static final int KIND_BLOCK = 0;
        static final int KIND_RIGID = 1;
        static final int KIND_ENTITY = 2;
        static final int KIND_PLATFORM = 3;

        int kind;
        double fraction;

        // 方块 / 移动平台局部方块
        BlockPos.MutableBlockPos pos;
        BlockState state;
        PlatformFrame platformFrame;

        // 刚体
        SubPart subPart;
        HitBox hitBox;
        PenetrationKey key;

        // 一般实体
        Entity entity;

        // 命中点与朝爆心法线
        float nx, ny, nz;
        double px, py, pz;

        /**
         * 主线程在单个线段的命中数超过缓冲容量时扩展一个槽。
         *
         * @return 自带独立可变坐标的方块命中槽
         */
        static Hit block() {
            Hit h = new Hit();
            h.kind = KIND_BLOCK;
            h.pos = new BlockPos.MutableBlockPos();
            return h;
        }

        static Hit rigid(double fraction, SubPart subPart, HitBox hitBox, PenetrationKey key,
                         float nx, float ny, float nz, double px, double py, double pz) {
            Hit h = new Hit();
            h.kind = KIND_RIGID;
            h.fraction = fraction;
            h.subPart = subPart;
            h.hitBox = hitBox;
            h.key = key;
            h.nx = nx;
            h.ny = ny;
            h.nz = nz;
            h.px = px;
            h.py = py;
            h.pz = pz;
            return h;
        }

        static Hit platform(double fraction, PlatformHit platformHit,
                            float nx, float ny, float nz, double px, double py, double pz) {
            Hit h = new Hit();
            h.kind = KIND_PLATFORM;
            h.fraction = fraction;
            h.pos = platformHit.getLocalPos().mutable();
            h.state = platformHit.getState();
            h.platformFrame = platformHit.getFrame();
            h.nx = nx;
            h.ny = ny;
            h.nz = nz;
            h.px = px;
            h.py = py;
            h.pz = pz;
            return h;
        }

        static Hit storagePlatform(double fraction, PlatformFrame frame, BlockPos storagePos, BlockState state,
                                   float nx, float ny, float nz, double px, double py, double pz) {
            Hit h = new Hit();
            h.kind = KIND_PLATFORM;
            h.fraction = fraction;
            h.pos = storagePos.mutable();
            h.state = state;
            h.platformFrame = frame;
            h.nx = nx;
            h.ny = ny;
            h.nz = nz;
            h.px = px;
            h.py = py;
            h.pz = pz;
            return h;
        }

        static Hit entity(double fraction, Entity entity,
                          float nx, float ny, float nz, double px, double py, double pz) {
            Hit h = new Hit();
            h.kind = KIND_ENTITY;
            h.fraction = fraction;
            h.entity = entity;
            h.nx = nx;
            h.ny = ny;
            h.nz = nz;
            h.px = px;
            h.py = py;
            h.pz = pz;
            return h;
        }
    }
}
