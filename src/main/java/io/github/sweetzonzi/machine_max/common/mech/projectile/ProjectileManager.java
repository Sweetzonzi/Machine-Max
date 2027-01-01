package io.github.sweetzonzi.machine_max.common.mech.projectile;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.physics.PhysicsHost;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.physics.platform.MovingPlatforms;
import cn.solarmoon.spark_core.physics.platform.PlatformSurface;
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection;
import cn.solarmoon.spark_core.physics.terrain.SectionSnapshot;
import cn.solarmoon.spark_core.physics.terrain.voxel.PhysicsTerrainVoxels;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import io.github.sweetzonzi.ballistics_framework.api.trajectory.DensityFunction;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.renderer.ClientProjectileRenderer;
import io.github.sweetzonzi.machine_max.common.entity.MMProjectileEntity;
import io.github.sweetzonzi.machine_max.common.mech.explosion.CookoffComposition;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.EffectContext;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.EffectExecutor;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.ExplosionWorldEffect;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.WorldEffect;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.GuidanceContext;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TerrainPreload;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TrajectoryStep;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesSpawnPayload.SpawnEntry;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileTablePayload;
import net.minecraft.world.phys.AABB;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.jme3.bullet.collision.PhysicsSweepTestResult;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolveResult;
import io.github.sweetzonzi.ballistics_framework.api.BFHurtTarget;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.common.registry.MMEntities;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesGuidedStatePayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesHitPayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileSurfacePayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesSpawnPayload;
import lombok.Getter;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import javax.annotation.Nullable;

/**
 * 投射物管理器（每 Level 一个实例）。
 * <p>
 * 统一管理该维度所有投射物的位置/速度/寿命数据，
 * 以 SoA（Structure of Arrays）方式存储，追求 CPU 缓存命中率。
 * <p>
 * <b>生命周期方法由 {@link ObjectManager} 统一调用：</b>
 * <ul>
 *   <li>{@link #preTick()}   — PhysicsInputEvent（主线程）</li>
 *   <li>{@link #postTick()}  — LevelTickEvent.Post（主线程）</li>
 *   <li>{@link #prePhysicsTick(PhysicsLevel)} — PhysicsLevelTickEvent.Pre（物理线程）</li>
 *   <li>{@link #postPhysicsTick()} — PhysicsLevelTickEvent.Post（物理线程）</li>
 * </ul>
 * <p>
 * <b>线程分工（单写者 + volatile count 模式）：</b>
 * <ul>
 *   <li>物理线程写入 SoA pos/vel，swapRemove 清理</li>
 *   <li>主线程写入 SoA lifetime，回写到 SynchedEntityData</li>
 * </ul>
 * <p>
 * 初始容量 256，按需 ×2 动态扩容，移除时使用 swap-with-last 策略（O(1)）。
 */
public class ProjectileManager {

    /**
     * 所属维度
     */
    @Getter
    private final Level level;

    /**
     * 空气密度函数，用于阻力计算和弹道预测。
     * <p>
     * 使用归一化指数衰减模型：ρ(y) = exp(-(y - 62) / 8500)。
     * 海平面(Y=62)密度 = 1.0，与现有 dragFactor 配平值兼容。
     * 与 {@link TrajectoryStep#step} 共用这一条曲线，模拟、客户端外推与地形预载因此不会分家。
     */
    private final DensityFunction densityFunction;

    /** 客户端每游戏 tick 的外推时长（秒），与位姿插值区间对应。 */
    public static final float CLIENT_TICK_SECONDS = 0.05f;

    // ========== SoA 数组：投射物运动状态 ==========
    public float[] posX, posY, posZ;    // 世界坐标 (JME)
    public float[] velX, velY, velZ;    // 速度 (m/s)
    public int[] lifetime;              // 剩余存活 tick（主线程权威）
    public int[] typeIndex;             // 投射物类型索引
    public int[] objId;                 // 对应的 DestroyableObject ID
    public boolean[] alive;             // 活跃标志
    public boolean[] skipExtrapolate;    // 命中帧暂停客户端外推（跳弹/穿透后保持位置在命中点）
    /**
     * 死条目渲染保留标记（仅客户端主线程使用，由 {@link #clientExtrapolate()} 的清理扫描置位）。
     * <p>
     * 首次扫描保留死条目，该 tick 的 Post 把命中点发布为插值右端，下一次扫描才摘除。
     * {@link ClientProjectileRenderer} 因此能用一整个呈现 tick 重放最后一段飞行。
     * <p>
     * 保留时长不能由 {@link #lifetime} 推导：{@link #tickAndPreTick()} 与
     * {@link #clientExtrapolate()} 都先跳过非活跃条目，死条目的寿命因此恒定不变。
     * 出膛当 tick 就被销毁的条目，其寿命等于
     * {@link BallisticProjectileType#getMaxLifetimeTicks()}，用"寿命已小于上限"作清理判据时
     * 该判据永远不成立，条目会一直留在数组里，被渲染器反复画成一条静止的曳光线。
     * <p>
     * 语义：{@code false} = 本次扫描仍保留，{@code true} = 下次扫描摘除。
     */
    public boolean[] deadRetained;
    /** 稳定距离（mm），正值为加权余额，负值为已发展的实距取负，弹种配置为零时禁用。 */
    public float[] remainingStableDistance;
    /**
     * 制导目标点世界坐标（仅服务端有意义）。
     * <p>
     * {@link Float#NaN} 表示"无目标"——用 NaN 作哨兵，避免再引入一个布尔数组。
     * 指令弹由发射器推送。自主弹在物理线程积分前按当前行更新，失锁后保留最后有效点。
     * 客户端不读。
     */
    public float[] targetX, targetY, targetZ;
    /**
     * 推进计时（秒，从发射瞬间起算的已飞行时间）。
     * <p>
     * 用于判定 {@code external.thrust} 的燃烧窗口 {@code [ignition_delay, ignition_delay + duration)}。
     * <b>不能复用 {@link #lifetime}</b>：它是按游戏 tick（0.05s）递减的整数倒计时，分辨率不足以刻画
     * 秒级燃烧窗口；本字段两端都按物理步长（0.01s）累加，时基天然对齐。
     */
    public float[] burnTime;
    public volatile int count;          // 当前活跃总数（volatile 保证跨线程可见性）
    private int capacity = 256;         // 当前数组容量

    // ========== 判定分趟用的单步临时数据（仅服务端 updateProjectiles 使用） ==========

    /**
     * 本物理步积分前的位置（世界坐标，JME）。
     * <p>
     * 命中判定拆成三趟后，射线起点（线段前段）要在判定趟里取回，而位置在推进趟就已
     * 写进 {@link #posX} 等数组，因此这里保留一步的旧值。每步重写，不参与对外语义。
     */
    private float[] prevPosX, prevPosY, prevPosZ;

    /**
     * 本物理步是否推进过位置。
     * <p>
     * 命中待决并在本步消费到"穿透"结果的条目只改速度、不推进位置，
     * 判定趟据此跳过它们——否则会以零长度线段发起射线检测。
     */
    private boolean[] stepAdvanced;

    /** 触发体位姿同步时复用的坐标缓冲，避免热路径分配 */
    private final Vector3f triggerPos = new Vector3f();

    // ========== 凸体扫掠（hit_detection = sweep）复用的查询资源 ==========

    /**
     * 扫掠球形状缓存：弹种 → 以自身口径为半径的球。
     * <p>
     * 形状是不可变几何，按弹种缓存一次即可，与触发体半径同源（口径 / 2000 m）。
     * 仅在物理线程访问。
     */
    private final Map<BallisticProjectileType, SphereCollisionShape> sweepShapes = new HashMap<>();

    /** 扫掠结果列表（复用，避免每发每步分配） */
    private final List<PhysicsSweepTestResult> sweepResults = new ArrayList<>();

    /** 扫掠起止变换（复用） */
    private final Transform sweepFrom = new Transform();
    private final Transform sweepTo = new Transform();

    // ========== Entity 兼容层数组 ==========
    /**
     * Entity 因区块卸载丢失，待重建标志。
     * 与 SoA 数组索引同步，{@link #swapRemove(int)} 时联动交换。
     */
    public boolean[] needsEntityRecreate;

    /**
     * 关联的 {@link MMProjectileEntity} 引用（下标对应 SoA 索引，可为 null）。
     * 服务端：由 {@link #createProjectileEntity(int)} 设置。
     * 客户端：由 {@link MMProjectileEntity#tryBindProjectile()} 建立关联后保留。
     */
    public MMProjectileEntity[] entities;

    /**
     * Entity 重建检查间隔（tick）。每 N tick 遍历一次 needsEntityRecreate。
     */
    private static final int RECREATE_CHECK_INTERVAL = 10;

    /**
     * 凸体扫掠允许的穿透容差（物理单位，本项目 1 单位 = 1 m）。
     * <p>
     * 允许起步相位存在不超过该深度的相互侵入，避免形状 margin 造成的即刻假接触。
     * 该值远小于触发体半径（155mm 弹为 0.0775 m），不会把真正错过的目标算成命中。
     */
    private static final float ALLOWED_CCD_PENETRATION = 0.05f;

    /**
     * 凸体扫掠的最小起止距离（物理单位）。
     * <p>
     * 底层的 Bullet 扫掠要求起止位置至少相距该距离；本物理步位移不足时回退质心射线
     * （宽相位与窄相位都退化，扫掠无意义）。
     */
    private static final float MIN_SWEEP_DISTANCE = 0.4f;

    /**
     * 重建检查计数器
     */
    private int recreateCheckCounter = 0;

    /**
     * 投射物 Object ID 集合，用于 O(1) containsProjectile 查询。
     * 与 SoA 数组同步更新，替代线性扫描。
     */
    private final Set<Integer> projectileObjIds = ConcurrentHashMap.newKeySet();

    /**
     * 穿透记录：投射物 objId → 已穿透的穿透密钥集合。
     * 仅在物理线程（{@link #updateProjectiles}）读写，无并发问题。
     * 同一次飞行中，同一 (owner, zoneId) 不会被重复判定。
     */
    private final Map<Integer, Set<PenetrationKey>> penetratedKeys = new HashMap<>();

    /**
     * 暂存的穿透密钥：物理线程记录（命中时立即写入），
     * 后续帧消费命中结果时取出并合并到 {@link #penetratedKeys}。
     * 仅用于命中实体目标的异步路径（命中帧无法确认结果）。
     */
    private final Map<Integer, PenetrationKey> pendingPenKeys = new HashMap<>();

    /**
     * 该维度所有已加载的投射物类型，typeIndex 映射到此数组
     */
    private volatile BallisticProjectileType[] typeCache;

    /**
     * 待主线程清理的代理实体队列。
     * <p>
     * <b>生产者：</b>物理线程（{@link #swapRemove(int)} — 物理线程命中/清理时不可调用
     * {@link MMProjectileEntity#markOrphaned()}，会通过 {@code entity.remove()} 修改
     * {@code ChunkMap.entityMap}，与主线程 {@code ChunkMap.tick()} 遍历冲突）。<br>
     * <b>消费者：</b>主线程（{@link #postTick()} 开头清空，在 {@code ChunkMap.tick()} 之后执行）。<br>
     * 使用 {@link ConcurrentLinkedQueue} 保证无锁安全。
     */
    private final ConcurrentLinkedQueue<MMProjectileEntity> orphanedEntities = new ConcurrentLinkedQueue<>();

    /**
     * 待主线程创建 Entity 并广播的投射物快照队列。
     * <p>
     * <b>生产者：</b>物理线程（{@link #addProjectileInternal(BallisticProjectile, Vector3f, Vector3f)}）
     * — 写入 SoA 后，立即捕获炮口位置和初速的快照入队。<br>
     * <b>消费者：</b>主线程（{@link #flushProjectileEntities()} 清空）。<br>
     * 使用 {@link ConcurrentLinkedQueue} 保证无锁安全。
     * <p>
     * 存快照而非 {@link BallisticProjectile} 引用——物理线程在入队后会继续修改
     * 投射物的 position/velocity，主线程 flush 时若读引用将得到已被积分的值，
     * 导致客户端接收到错误的生成位置（非炮口）。快照在构造瞬间凝固数据。
     */
    private final ConcurrentLinkedQueue<SpawnEntry> pendingProjectiles = new ConcurrentLinkedQueue<>();

    /**
     * 待主线程批量广播的命中同步事件队列。
     * <p>
     * <b>生产者：</b>物理线程（{@link #updateProjectiles} 中所有
     * {@code broadcastHitSync/broadcastTerrainHit} 调用）。<br>
     * <b>消费者：</b>主线程（{@link #flushPendingHitSyncs()}，
     * 在 {@link #flushProjectileEntities()} 发包之后调用）。<br>
     * 使用 {@link ConcurrentLinkedQueue} 保证无锁安全。
     * <p>
     * 不加区分地缓冲所有物理线程命中事件，统一到主线程批量发送。
     * 代价是命中特效延迟最多 1 tick（50ms），换取严格保序（创建包→命中包）和带宽节约。
     */
    private final ConcurrentLinkedQueue<PendingHitSync> pendingHitSyncs = new ConcurrentLinkedQueue<>();
    /** 物理线程只写，主线程按玩家距离分批发送。水花与固体出入口不驱动弹道同步。 */
    private final ConcurrentLinkedQueue<ProjectileSurfaceHit> pendingSurfaces = new ConcurrentLinkedQueue<>();
    private final Consumer<ProjectileSurfaceHit> surfaceSink = pendingSurfaces::add;
    /** 物理线程复用的移动平台起点包围盒查询缓冲，用于跨子步穿透厚平台。 */
    private final List<PlatformSurface> platformStartBuffer = new ArrayList<>(2);

    /**
     * 待主线程执行的战斗部起爆请求队列。
     * <p>
     * <b>生产者：</b>物理线程（两条命中路径在动能判定完成后入队——
     * {@link #updateProjectiles} 的地形/零件路径、{@link BallisticProjectile#onEntityHit}
     * 提交的主线程伤害任务尾部）。<br>
     * <b>消费者：</b>主线程（{@link #flushPendingDetonations()}，在 {@link #postTick()}
     * 的命中包之后调用）。<br>
     * 使用 {@link ConcurrentLinkedQueue} 保证无锁安全。
     * <p>
     * 起爆必须在主线程执行：{@code ExplosionManager.detonate} 内含发包与非线程安全的活跃表。
     * 有战斗部时命中一律视作无穿透，因此该请求与投射物销毁天然同步发生，
     * 顺序上头一条命中只会入队一次。
     */
    private final ConcurrentLinkedQueue<PendingDetonation> pendingDetonations = new ConcurrentLinkedQueue<>();

    /**
     * 待主线程合成的"飞行中被击毁"战斗部诱爆请求队列。
     * <p>
     * <b>生产者：</b>主线程自身的伤害结算（{@link BallisticProjectile#settleAccumulatedDamage()}
     * 在耐久归零后入队）。<br>
     * <b>消费者：</b>主线程（{@link #flushPendingDetonations()}）。<br>
     * 与 {@link #pendingDetonations} 分开：命中触发的<b>正常</b>引信执行各战斗部自身的世界效果，
     * 而受伤摧毁只把各战斗部的 {@link ExplosionWorldEffect#cookoff()} 合成为一份普通爆炸参数，
     * 不执行正常效果。
     */
    private final ConcurrentLinkedQueue<PendingCookoff> pendingCookoffs = new ConcurrentLinkedQueue<>();

    /**
     * 复用 Vector3f 避免热路径中重复分配
     */
    private final Vector3f rayFrom = new Vector3f();
    private final Vector3f rayTo = new Vector3f();
    private final Vector3f hitPointJme = new Vector3f();
    private final Vector3f hitNormalJme = new Vector3f();
    /** 制导解算的输出缓冲（复用，避免热路径分配），仅物理线程使用 */
    private final Vector3f guidanceAccel = new Vector3f();
    private final TargetSample targetSample = new TargetSample();

    /**
     * 主线程提交射击时记录已发布批次，防止出膛时用较早的样本回写。
     * @return 本世界最近的采样批次，未采集为零
     */
    public long targetBatch() {
        return targetSample.batch();
    }

    /**
     * 主线程在 Spark 唤醒物理线程前发布本批编号。
     * @param batch 当前目标快照批次
     */
    public void beginTargetBatch(long batch) {
        targetSample.beginBatch(batch);
    }

    /**
     * {@link TrajectoryStep#step} 的输出缓冲（复用，避免热路径分配）。
     * <p>
     * 一个实例只绑定一个 {@link Level}：服务端维度只跑趟一（物理线程），客户端维度只跑
     * {@link #clientExtrapolate()}（主线程），两者不会同时使用同一个缓冲；即使同时发生，
     * 每次调用都完整覆盖 6 个槽位、不读旧值，也无从互相污染。
     */
    private final float[] stepOut = new float[TrajectoryStep.OUT_LENGTH];

    /**
     * 物理线程每步末发布的投射物状态快照，主线程的地形预载只读它。
     * <p>
     * 整表原子替换：主线程永远看到某一步末的完整一致状态，不会读到“位置是这一步、速度是下一步”，
     * 也不需要知道 {@code count} 或 SoA 数组的存在。
     */
    private volatile SnapshotTable snapshots = SnapshotTable.EMPTY;

    /** 上一轮已经预载过的物理步计数；物理线程没推进时整轮跳过（{@code requestStep} 早退的那一拍） */
    private long lastPreloadTick = -1L;

    /** 预载指标：上报周期（游戏 tick）与统计期内的计数 */
    private static final int PRELOAD_METRICS_PERIOD_TICKS = 1200;
    private static final int PRELOAD_LATENCY_SAMPLES = 256;

    private final int[] buildLatencySteps = new int[PRELOAD_LATENCY_SAMPLES];
    private int buildLatencyCount;
    private int preloadRounds;
    private int preloadSkipped;
    private int preloadStarved;
    private int preloadMetricsCountdown = PRELOAD_METRICS_PERIOD_TICKS;

    /** 地形预载（仅服务端使用，主线程） */
    private final TerrainPreload terrainPreload;

    /**
     * 一个投射物在某个物理步末的不可变状态。
     *
     * @param type      弹种，同一条快照里带上是为避免主线程再去读 {@code typeCache}
     * @param px        位置 X
     * @param py        位置 Y
     * @param pz        位置 Z
     * @param vx        速度 X（m/s）
     * @param vy        速度 Y
     * @param vz        速度 Z
     * @param burnTime  已燃烧时长（s）
     */
    private record Snapshot(BallisticProjectileType type,
                            float px, float py, float pz,
                            float vx, float vy, float vz,
                            float burnTime) {
    }

    /**
     * 一次物理步末的整体快照。
     *
     * @param tickCount 发布时的物理步计数，用于识别“物理线程没有推进”
     * @param entries   条目，顺序与 SoA 无关
     */
    private record SnapshotTable(long tickCount, Snapshot[] entries) {
        static final SnapshotTable EMPTY = new SnapshotTable(-1L, new Snapshot[0]);
    }

    /**
     * 主线程或物理线程首次访问维度时创建投射物管理器。
     * 为该维度分配独立的状态数组，地形预载与实弹使用同一条大气密度曲线。
     *
     * @param level 投射物所在的客户端或服务端世界
     */
    public ProjectileManager(Level level) {
        this.level = level;
        this.densityFunction = TrajectoryStep.NORMALIZED_DENSITY;
        this.terrainPreload = new TerrainPreload(level, densityFunction);
        posX = new float[capacity];
        posY = new float[capacity];
        posZ = new float[capacity];
        velX = new float[capacity];
        velY = new float[capacity];
        velZ = new float[capacity];
        lifetime = new int[capacity];
        typeIndex = new int[capacity];
        objId = new int[capacity];
        alive = new boolean[capacity];
        skipExtrapolate = new boolean[capacity];
        deadRetained = new boolean[capacity];
        remainingStableDistance = new float[capacity];
        targetX = new float[capacity];
        targetY = new float[capacity];
        targetZ = new float[capacity];
        burnTime = new float[capacity];
        needsEntityRecreate = new boolean[capacity];
        entities = new MMProjectileEntity[capacity];
        prevPosX = new float[capacity];
        prevPosY = new float[capacity];
        prevPosZ = new float[capacity];
        stepAdvanced = new boolean[capacity];
        typeCache = new BallisticProjectileType[0];
    }

    /**
     * 主线程或物理线程在指定世界坐标查询归一化空气密度。
     * 与质点积分、火控预测共用同一密度函数。
     *
     * @param x 世界坐标 X，单位为格
     * @param y 世界坐标 Y，单位为格
     * @param z 世界坐标 Z，单位为格
     * @return 海平面 Y=62 处为 1 的归一化空气密度
     */
    public float getDensityAt(float x, float y, float z) {
        return densityFunction.getDensity(x, y, z);
    }

    /**
     * 注册一个投射物到 SoA 数组。
     * 在 {@link BallisticProjectile} 构造时由服务端调用。
     *
     * @param p 投射物实例
     */
    public void addProjectile(BallisticProjectile p) {
        addProjectileInternal(p, p.getPosition(), p.getVelocity());
    }

    /**
     * 内部：将投射物的位置/速度/类型写入 SoA。
     * <p>
     * <b>调用线程：</b>物理线程（{@link BallisticProjectile} 构造链）。
     * 发布顺序是硬约束：先写完 SoA 数组，再登记 {@link #projectileObjIds}，再进
     * {@link ObjectManager#levelDestroyableObjects}，最后 volatile 写 {@code count}。
     * 主线程的对象遍历按 {@link #containsProjectile(int)} 区分投射物与非投射物，因此对象表与
     * 这份索引必须同批可见——先入对象表会让一次恰好落在本方法执行期间的主线程 tick 把新弹
     * 当成普通可摧毁对象去 {@code preTick}/{@code postTick}（那两条路径读的是 SoA 侧才写过的缓存寿命）。
     * <p>
     * 物理线程将条目写入 {@link #pendingProjectiles}，
     * 主线程在 {@link #flushProjectileEntities()} 创建代理实体并发包。
     *
     * @param proj 待登记的投射物
     * @param pos 初始世界位置，单位为格
     * @param vel 初始世界速度，单位为格/秒
     */
    private void addProjectileInternal(BallisticProjectile proj, Vector3f pos, Vector3f vel) {
        ensureCapacity(count + 1);
        // ★ 先读取 count 作为索引，所有数组写入完成后再通过 volatile write 发布
        int i = count;
        int id = ((DestroyableObject) proj).getId();
        posX[i] = pos.x;
        posY[i] = pos.y;
        posZ[i] = pos.z;
        velX[i] = vel.x;
        velY[i] = vel.y;
        velZ[i] = vel.z;
        lifetime[i] = proj.getMaxLifetime();
        typeIndex[i] = getOrAddType(proj.getProjectileType());
        objId[i] = id;
        alive[i] = true;
        skipExtrapolate[i] = false;
        deadRetained[i] = false;
        remainingStableDistance[i] = proj.getProjectileType().getStableDistance();
        // 制导目标初值：NaN = 无目标（装订由 LauncherSubsystem 在 fireSingle 后写入）
        targetX[i] = Float.NaN;
        targetY[i] = Float.NaN;
        targetZ[i] = Float.NaN;
        burnTime[i] = 0f;
        // 索引先于对象表发布：主线程只要在对象表里看见本弹，必定已经能按 ID 认出它是投射物
        projectileObjIds.add(id);
        if (proj instanceof DestroyableObject projectile)
            ObjectManager.addDestroyableObject(projectile);
        // volatile write 必须在所有 SoA 数组写入与登记之后，确保主线程读取 count 时数据已完整
        count = i + 1;

        // 生产端先提交不可变出生数据，本弹才可参与后续弹道步进。
        if (!level.isClientSide()) {
            pendingProjectiles.add(new SpawnEntry(id, ProjectileTablePayload.id(proj.getProjectileType().getRegistryKey()),
                    pos.x, pos.y, pos.z, vel.x, vel.y, vel.z, remainingStableDistance[i]));
        }
    }

    /**
     * 获取或注册一个投射物类型到类型缓存，返回索引。
     * 相同的 ProjectileType 实例复用同一索引。
     */
    private int getOrAddType(BallisticProjectileType type) {
        for (int i = 0; i < typeCache.length; i++) {
            if (typeCache[i] == type) return i;
        }
        BallisticProjectileType[] newCache = Arrays.copyOf(typeCache, typeCache.length + 1);
        newCache[typeCache.length] = type;
        typeCache = newCache;
        return typeCache.length - 1;
    }

    /**
     * 标记指定投射物在 SoA 中已死亡（质点/刚体通用）。
     * <p>
     * 只置 {@code alive=false} 并从 O(1) 查询集合中摘除，数组整理（swap-remove）交给
     * 所属线程的清理扫描完成：服务端是 {@link #updateProjectiles} 顶部的死条目扫描，
     * 客户端是 {@link #clientExtrapolate} 开头的扫描。
     * <p>
     * 这样可以从任意线程安全调用（例如投射物自身的 {@code destroy()}），
     * 无需在两个线程上分别实现数组整理。
     *
     * @param objIdToRemove 目标对象 ID
     */
    public void removeProjectile(int objIdToRemove) {
        for (int i = 0; i < count; i++) {
            if (objId[i] == objIdToRemove) {
                alive[i] = false;
                projectileObjIds.remove(objIdToRemove);
                return;
            }
        }
    }

    // ========== Entity 兼容层方法 ==========

    /**
     * 为 SoA 中索引为 idx 的投射物创建配套的 {@link MMProjectileEntity}。
     * 通过 {@link ObjectManager#levelDestroyableObjects} 实时获取 BallisticProjectile 对象引用。
     * 仅在服务端主线程调用（内部调用了 {@code level.addFreshEntity}，需要主线程上下文）。
     *
     * @param idx SoA 数组索引
     */
    public void createProjectileEntity(int idx) {
        var objMap = ObjectManager.levelDestroyableObjects.get(level);
        if (objMap == null) return;
        DestroyableObject obj = objMap.get(objId[idx]);
        if (!(obj instanceof BallisticProjectile projectile)) return;

        // 清理旧 Entity（若存在）
        if (entities[idx] != null) {
            entities[idx].markOrphaned();
            entities[idx] = null;
        }

        MMProjectileEntity entity = new MMProjectileEntity(MMEntities.PROJECTILE_ENTITY.get(), level);
        entity.bindToProjectile(projectile);
        // 归属同步到代理实体：原版 Projectile#getOwner 与其它模组的 instanceof 判定因此也看得到射手
        entity.setOwner(projectile.getOwner());
        // 反向回填供伤害上下文取 directEntity：投影重建后要指到新实例，因此每次创建都重写
        projectile.setProxyEntity(entity);
        entity.setPos(posX[idx], posY[idx], posZ[idx]);
        entities[idx] = entity;
        level.addFreshEntity(entity);
    }

    /**
     * 按 objId 查找 SoA 数组中的索引（O(n) 线性扫描）。
     * 仅在 Entity 端调用（非热路径）。
     *
     * @param targetObjId 目标 DestroyableObject ID
     * @return SoA 索引，-1 表示未找到
     */
    public int findIndexByObjId(int targetObjId) {
        for (int i = 0; i < count; i++) {
            if (objId[i] == targetObjId) return i;
        }
        return -1;
    }

    /**
     * 遍历所有 {@code needsEntityRecreate=true} 的条目，检查区块是否已加载。
     * 若已加载则重建 {@link MMProjectileEntity}。每 {@link #RECREATE_CHECK_INTERVAL} tick 执行一次。
     * <p>
     * 在主线程 Pre 阶段由 {@link #preTick()} 调用。
     */
    public void tryRecreateEntities() {
        if (++recreateCheckCounter % RECREATE_CHECK_INTERVAL != 0) return;
        if (!(level instanceof ServerLevel serverLevel)) return;
        for (int i = 0; i < count; i++) {
            if (!needsEntityRecreate[i] || !alive[i]) continue;
            if (!serverLevel.isPositionEntityTicking(
                    BlockPos.containing(posX[i], posY[i], posZ[i]))) continue;
            createProjectileEntity(i);
            needsEntityRecreate[i] = false;
        }
    }

    /**
     * O(1) 检查指定的 DestroyableObject ID 是否由此管理器管理。
     * 使用 ConcurrentHashSet 替代线性扫描 SoA 数组。
     */
    public boolean containsProjectile(int targetObjId) {
        return projectileObjIds.contains(targetObjId);
    }

    // ==================== 穿透去重公共 API ====================

    /**
     * 查询指定投射物是否已处理过给定穿透密钥。
     * <p>
     * 非地形目标（零件、实体）的通用去重入口，与地形去重共用同一张表。
     * 同一密钥既可能来自"上一次命中已穿透"，也可能来自"发射时预先排除的发射者"。
     * <p>
     * 查这一处的时机有两个：收集命中条目时先做一次廉价过滤，派发前再查一次。
     * 后者是必需的——同一物理步内的条目全部先收集后派发，收集期写入的密钥在
     * 当次派发中还不存在，只有派发期按 {@code hitFraction} 顺序复查才能保证
     * 同一穿透区（同一子部件的同一 {@code HitBoxAttr.id}）在一发内只结算一次。
     *
     * @param projectileId 投射物的 DestroyableObject ID
     * @param key          穿透密钥（{@link PenetrationKey}）
     * @return true 表示该目标应被忽略
     */
    public boolean hasPenetrated(int projectileId, PenetrationKey key) {
        Set<PenetrationKey> set = penetratedKeys.get(projectileId);
        return set != null && set.contains(key);
    }

    /**
     * 记录指定投射物已处理过给定穿透密钥（非地形目标的通用入口）。
     * <p>
     * 两种用法：
     * <ul>
     *   <li>命中穿透后写回，避免同一目标在后续物理步被重复结算</li>
     *   <li>发射时预先登记发射者自身的密钥，使投射物从出膛起就忽略发射者</li>
     * </ul>
     *
     * @param projectileId 投射物的 DestroyableObject ID
     * @param key          穿透密钥（{@link PenetrationKey}）
     */
    public void markPenetrated(int projectileId, PenetrationKey key) {
        penetratedKeys.computeIfAbsent(projectileId, k -> new HashSet<>()).add(key);
    }

    /**
     * 查询指定投射物是否已穿透了给定方块位置。
     * <p>
     * 用于穿透去重：在调用 {@link BallisticProjectile#onTerrainHit} 之前检查，
     * 若已穿透则跳过。仅用于地形穿透。
     *
     * @param projectileId 投射物的 DestroyableObject ID
     * @param pos          目标方块位置
     * @return true 表示该方块已被穿透
     */
    public boolean hasPenetrated(int projectileId, BlockPos pos) {
        Set<PenetrationKey> set = penetratedKeys.get(projectileId);
        if (set == null) return false;
        String zoneId = pos.toShortString();
        for (PenetrationKey key : set) {
            if (zoneId.equals(key.getZoneId())) return true;
        }
        return false;
    }

    /**
     * 记录指定投射物已穿透了给定方块。
     * <p>
     * 在 {@link BallisticProjectile#onTerrainHit} 返回 {@link BallisticProjectile.AfterHitResult.PassThrough}
     * 后由调用方写入。仅用于地形穿透。
     *
     * @param projectileId 投射物的 DestroyableObject ID
     * @param pos          目标方块位置
     * @param terrainOwner 地形的 PhysicsHost（PhysicsChunkSection）
     */
    public void markPenetrated(int projectileId, BlockPos pos, PhysicsHost terrainOwner) {
        PenetrationKey key = new PenetrationKey(terrainOwner, pos.toShortString());
        penetratedKeys.computeIfAbsent(projectileId, k -> new HashSet<>()).add(key);
    }

    /**
     * 按 SoA 索引获取投射物类型。
     * 供客户端渲染器 {@link ClientProjectileRenderer} 使用。
     *
     * @param index SoA 数组索引
     * @return 投射物类型
     */
    public BallisticProjectileType getProjectileTypeByIndex(int index) {
        return typeCache[typeIndex[index]];
    }

    /**
     * 按 DestroyableObject ID 获取投射物对象。
     * <p>
     * 从 {@link ObjectManager#levelDestroyableObjects} 中查找并返回。
     * 该方法是一个方便的封装，调用方无需直接操作 Map。
     * 返回 {@link DestroyableObject} 而非 {@link BallisticProjectile}，
     * 因为部分调用方（如客户端渲染器）需要调用 {@link DestroyableObject#getWorldPositionMatrix}。
     * 调用方若需 {@link BallisticProjectile} 接口，可自行判断 {@code instanceof}。
     *
     * @param objId 目标投射物的 DestroyableObject ID
     * @return 投射物的 DestroyableObject 实例，若不存在则返回 null
     */
    @Nullable
    public DestroyableObject getProjectile(int objId) {
        Map<Integer, DestroyableObject> objMap = ObjectManager.levelDestroyableObjects.get(level);
        if (objMap == null) return null;
        return objMap.get(objId);
    }

    /**
     * 主线程一次遍历完成投射物的寿命递减和 preTick 回调。
     */
    private void tickAndPreTick() {
        Map<Integer, DestroyableObject> objMap = ObjectManager.levelDestroyableObjects.get(level);
        for (int i = 0; i < count; i++) {
            if (!alive[i]) continue;

            // 寿命递减
            lifetime[i]--;
            if (lifetime[i] <= 0) {
                alive[i] = false;
                projectileObjIds.remove(objId[i]);
                // 清理关联的 Entity
                if (entities[i] != null) {
                    entities[i].markOrphaned();
                    entities[i] = null;
                }
                needsEntityRecreate[i] = false;
                DestroyableObject obj = (objMap != null) ? objMap.get(objId[i]) : null;
                if (obj != null) {
                    // 走 destroy() 统一出列：触发体的摘除只依赖 destroy() 一处。
                    // removeDestroyableObject 与 removeProjectile 重复执行无副作用，因此这里幂等
                    obj.destroy();
                }
                continue;
            }

            // preTick：先写入缓存寿命，避免 preTick → checkDestroyed → getLifetime 的 O(n) 线性扫描
            DestroyableObject obj = (objMap != null) ? objMap.get(objId[i]) : null;
            if (obj != null) {
                if (obj instanceof BallisticProjectile pp) {
                    pp.cachedLifetime = lifetime[i];
                }
                obj.preTick();
            }
        }
    }

    /**
     * 单趟遍历：推进存活投射物的生命周期，发布 SoA 位置和速度姿态供帧间插值。
     * <p>客户端死条目只在保留 tick 发布位姿，不调用对象的生命周期回调。
     * <p>
     * 两端主线程在 Level Tick Post 阶段执行。
     */
    private void postTickAndSync() {
        Map<Integer, DestroyableObject> objMap = ObjectManager.levelDestroyableObjects.get(level);
        if (objMap == null) return;

        boolean client = level.isClientSide();
        for (int i = 0; i < count; i++) {
            boolean flying = alive[i];
            if (!flying && !(client && deadRetained[i])) continue;
            DestroyableObject obj = objMap.get(objId[i]);
            if (obj == null) continue;

            if (flying) obj.postTick();

            obj.setPosition(new Vector3f(posX[i], posY[i], posZ[i]));
            obj.oldTransform = obj.getTransform();
            // 旋转分量 = 速度姿态：oldTransform/transform 这一对由 getWorldPositionMatrix
            // 做平移 lerp + 旋转 slerp，投射物（含模型）因此沿速度矢量帧间平滑转向
            obj.transform = new Transform(obj.getPosition(),
                    velocityAttitude(velX[i], velY[i], velZ[i]));
            obj.setLinearVelocity(new Vector3f(velX[i], velY[i], velZ[i]));
        }
    }

    /**
     * 构造"局部前向（-Z）对齐速度方向"的姿态四元数。
     * <p>
     * 投射物没有刚体，也没有参与解算的姿态；{@code transform} 的旋转分量在这里被用作
     * <b>渲染姿态</b>。{@link DestroyableObject#getWorldPositionMatrix(Number)} 会在
     * {@code oldTransform → transform} 之间做平移 lerp + 旋转 slerp，把速度方向写进旋转后，
     * 曳光和投射物模型渲染器可直接读取经帧间插值的飞行方向。
     * <p>
     * 局部前向取 {@code -Z}，与 {@link DestroyableObject#getFrontVector()} 一致，带模型的内容包
     * 按 -Z 建模即可沿速度指向。绕前向轴的滚转不做稳定：速度接近竖直时参考上方向切换为 +Z，
     * 该切换只改变滚转、不改变前向（slerp 绕前向轴旋转时前向保持不变）。
     * <p>
     * <b>线程：</b>纯函数、无共享状态，主线程与物理线程均可调用；不分配 Vector3f。
     *
     * @param vx 速度 X（m/s）
     * @param vy 速度 Y（m/s）
     * @param vz 速度 Z（m/s）
     * @return 对齐速度方向的姿态；速度过小时返回 {@link Quaternion#IDENTITY}
     */
    public static Quaternion velocityAttitude(float vx, float vy, float vz) {
        float speedSq = vx * vx + vy * vy + vz * vz;
        if (speedSq < 1e-8f) return Quaternion.IDENTITY;
        float invSpeed = 1f / (float) Math.sqrt(speedSq);
        float fx = vx * invSpeed, fy = vy * invSpeed, fz = vz * invSpeed;

        // 参考上方向：速度接近竖直时改用 +Z，避免与前向共线导致叉积退化
        float ux = 0f, uy = 1f, uz = 0f;
        if (Math.abs(fy) > 0.999f) {
            uy = 0f;
            uz = 1f;
        }

        // right = 前向 × 参考上方向，归一化
        float rx = fy * uz - fz * uy;
        float ry = fz * ux - fx * uz;
        float rz = fx * uy - fy * ux;
        float invRight = 1f / (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        rx *= invRight;
        ry *= invRight;
        rz *= invRight;

        // up = right × 前向
        float upx = ry * fz - rz * fy;
        float upy = rz * fx - rx * fz;
        float upz = rx * fy - ry * fx;

        // fromRotationMatrix 的九个分量按列排布：局部 X/Y/Z 的世界像
        return new Quaternion().fromRotationMatrix(
                rx, upx, -fx,
                ry, upy, -fy,
                rz, upz, -fz);
    }

    /**
     * 单趟遍历：prePhysicsTick（缓存本层 Map 引用）
     */
    private void forEachPrePhysicsTick() {
        Map<Integer, DestroyableObject> objMap = ObjectManager.levelDestroyableObjects.get(level);
        if (objMap == null) return;

        for (int i = 0; i < count; i++) {
            if (!alive[i]) continue;
            DestroyableObject obj = objMap.get(objId[i]);
            if (obj != null) obj.prePhysicsTick();
        }
    }

    /**
     * 单趟遍历：postPhysicsTick（缓存本层 Map 引用）
     */
    private void forEachPostPhysicsTick() {
        Map<Integer, DestroyableObject> objMap = ObjectManager.levelDestroyableObjects.get(level);
        if (objMap == null) return;

        for (int i = 0; i < count; i++) {
            if (!alive[i]) continue;
            DestroyableObject obj = objMap.get(objId[i]);
            if (obj != null) obj.postPhysicsTick();
        }
    }

    // ================================================================
    //  统一生命周期（由 ObjectManager 调用）
    // ================================================================

    /**
     * 冲刷待创建 Entity 的投射物并批量广播生成包（主线程）。
     * <p>
     * 清空 {@link #pendingProjectiles} 队列（每个条目是创建时的快照，而非 BallisticProjectile 引用）。
     * <ol>
     *   <li>通过 {@link #findIndexByObjId(int)} 找到 SoA 索引，区块已加载则创建 {@link MMProjectileEntity}</li>
     *   <li>将快照转换为 {@link ProjectilesSpawnPayload.SpawnEntry} 列表，批量广播</li>
     * </ol>
     * 用快照而非引用——物理线程入队后会继续修改投射物 position/velocity，
     * 主线程 flush 时若读引用将得到已被积分的值（非炮口位置）。
     * <p>
     * <b>调用线程：</b>仅主线程（在 {@link #postTick()} 开头调用）。
     */
    public void flushProjectileEntities() {
        if (pendingProjectiles.isEmpty()) return;

        // ① 清空队列，收集本批所有快照（含已销毁的投射物——客户端需要生成视觉效果）
        List<SpawnEntry> spawns = new ArrayList<>();
        SpawnEntry s;
        while ((s = pendingProjectiles.poll()) != null) {
            spawns.add(s);
        }
        if (spawns.isEmpty()) return;

        // ② 逐个创建 Entity（仅存活 + 区块已加载的投射物）
        for (SpawnEntry spawn : spawns) {
            int idx = findIndexByObjId(spawn.objId());
            if (idx < 0) continue;

            if (level instanceof ServerLevel server && server.isPositionEntityTicking(
                    BlockPos.containing(spawn.posX(), spawn.posY(), spawn.posZ()))) {
                createProjectileEntity(idx);
                needsEntityRecreate[idx] = false;
            }
        }

        if (level instanceof ServerLevel serverLevel) ProjectilesSpawnPayload.broadcast(serverLevel, spawns);
    }

    /**
     * 清空 {@link #pendingHitSyncs} 队列，批量发送命中同步包。
     * <p>
     * 将物理线程缓冲的所有 {@link PendingHitSync} 转换为
     * {@link ProjectilesHitPayload.HitEntry} 列表，通过
     * {@link ProjectilesHitPayload#broadcast} 一次发包。
     * <p>
     * <b>调用线程：</b>仅主线程。在 {@link #postTick()} 中收集弹道校正，
     * 广播前调用 {@link #flushProjectileEntities()}，保证创建包先于命中包到达客户端。
     * <p>
     * 客户端收到后会逐条更新 SoA 状态并播放粒子特效。
     */
    private void flushPendingHitSyncs() {
        // 先截取命中，再排空创建。排空期间发生的命中留在队列中，不能越过本弹创建包。
        List<ProjectileSurfaceHit> surfaces = null;
        if (!pendingSurfaces.isEmpty()) {
            surfaces = new ArrayList<>();
            ProjectileSurfaceHit hit;
            while ((hit = pendingSurfaces.poll()) != null) surfaces.add(hit);
        }
        if (pendingHitSyncs.isEmpty() && surfaces == null) {
            flushProjectileEntities();
            return;
        }
        List<ProjectilesHitPayload.HitEntry> entries = new ArrayList<>();
        PendingHitSync h;
        while ((h = pendingHitSyncs.poll()) != null) {
            Long hitBlockPosLong = h.hitBlockPos() != null ? h.hitBlockPos().asLong() : null;
            entries.add(new ProjectilesHitPayload.HitEntry(
                    h.objId(),
                    h.hitPoint().x, h.hitPoint().y, h.hitPoint().z,
                    h.hitNormal().x, h.hitNormal().y, h.hitNormal().z,
                    h.destroyed(),
                    h.newVelocity() != null ? h.newVelocity().x : 0,
                    h.newVelocity() != null ? h.newVelocity().y : 0,
                    h.newVelocity() != null ? h.newVelocity().z : 0,
                    hitBlockPosLong, h.stability(), h.covered(), h.travel()));
        }
        flushProjectileEntities();
        if (surfaces != null && level instanceof ServerLevel server) ProjectileSurfacePayload.broadcast(server, surfaces);
        if (entries.isEmpty()) return;

        if (level instanceof ServerLevel serverLevel) {
            ProjectilesHitPayload.broadcast(serverLevel, entries);
        }
    }

    /**
     * 入队一次战斗部起爆请求（物理线程）。
     * <p>
     * 在命中路径的<b>动能判定完成之后</b>调用，请求载荷含命中点、该弹种的
     * {@code warheads} 列表与这一发的归属；起爆种子由主线程冲刷时生成。
     * 无战斗部的投射物调用本方法不做任何事，因此调用方无需先判断。
     *
     * @param projectile 命中的投射物（读取其战斗部列表与归属）
     * @param hitPoint   实测命中点（世界坐标，MC Vec3）
     */
    public void enqueueWarheadDetonation(BallisticProjectile projectile, Vec3 hitPoint) {
        List<WorldEffect> warheads = projectile.getWarheads();
        if (warheads.isEmpty()) return;
        pendingDetonations.add(new PendingDetonation(hitPoint, warheads, projectile.getOwner(), projectile));
    }

    /**
     * 入队一次"飞行中被击毁"的战斗部诱爆合成请求。
     * <p>
     * 与 {@link #enqueueWarheadDetonation} 的区别是<b>不执行正常世界效果</b>：飞行中弹药被敌方
     * 伤害摧毁时，发射药已经用于发射，只有各战斗部的 {@code cookoff} 贡献参与合成；
     * 合成结果是一份普通爆炸参数，由主线程冲刷时交给 {@link ExplosionManager#detonate}。
     * 正常引信命中仍走 {@link #enqueueWarheadDetonation}。
     * <p>
     * <b>调用线程：</b>主线程（{@link BallisticProjectile#settleAccumulatedDamage()}）。
     *
     * @param projectile 被摧毁的投射物（读取其战斗部列表）
     * @param origin     被摧毁时最后一次命中的命中点（世界坐标，MC Vec3）
     * @param attacker   打爆本弹的那一击的归属者，{@code null} = 无归属
     */
    public void enqueueWarheadCookoff(BallisticProjectile projectile, Vec3 origin, @Nullable Entity attacker) {
        List<WorldEffect> warheads = projectile.getWarheads();
        if (warheads.isEmpty()) return;
        pendingCookoffs.add(new PendingCookoff(origin, warheads, attacker));
    }

    /**
     * 清空 {@link #pendingDetonations} 队列，在主线程逐条执行战斗部效果。
     * <p>
     * 每条请求构造一个展平的 {@link EffectContext}（首期只填 {@code level / origin}，
     * owner 归属字段一律为 null），交由 {@link EffectExecutor} 按
     * {@code warheads} 列表顺序执行。
     * <p>
     * 随后清空 {@link #pendingCookoffs}：逐条把各战斗部的 {@code cookoff} 累积成一个
     * {@link CookoffComposition}，非空时在请求位置起爆一份普通爆炸参数。零贡献与空合成
     * 不构造爆炸。
     * <p>
     * <b>调用线程：</b>仅主线程（在 {@link #postTick()} 中
     * {@link #flushPendingHitSyncs()} 之后调用）。
     */
    private void flushPendingDetonations() {
        flushNormalDetonations();
        flushCookoffDetonations();
    }

    /** 命中触发的正常引信：逐个执行战斗部自身的世界效果。 */
    private void flushNormalDetonations() {
        if (pendingDetonations.isEmpty()) return;
        // 客户端不参与起爆：服务端才是权威，客户端只收起爆包建表现
        if (level.isClientSide()) {
            pendingDetonations.clear();
            return;
        }

        PendingDetonation d;
        while ((d = pendingDetonations.poll()) != null) {
            // 归属三件套一次填满：来源投射物（sourceObject）、它的实体投影（directEntity）与射手
            // （ownerEntity）。归属在服务端命中时就已经记在弹丸上，这里只做搬运，不重新判定。
            // 投射物命中没有"起点落在自身几何内"的情形，豁免键因此恒为空集
            EffectContext context = new EffectContext(
                    level, d.hitPoint(), Vec3.ZERO,
                    d.source().getProxyEntity(), d.owner(), d.source(),
                    null, null, null, Set.of());
            EffectExecutor.executeAll(d.warheads(), context);
        }
    }

    /** 飞行中被击毁：只合成各战斗部被诱爆贡献，一次起爆，不执行正常效果。 */
    private void flushCookoffDetonations() {
        if (pendingCookoffs.isEmpty()) return;
        if (level.isClientSide()) {
            pendingCookoffs.clear();
            return;
        }

        PendingCookoff c;
        while ((c = pendingCookoffs.poll()) != null) {
            CookoffComposition composition = new CookoffComposition();
            composition.addWarheads(c.warheads(), 1);
            // 纯穿深贡献或全零贡献不构造爆炸
            if (composition.isEmpty()) continue;

            Vec3 origin = c.origin();
            ExplosionManager.get(level).detonate(
                    origin,
                    composition.toExplosionParams(),
                    level.random.nextLong(),
                    null,
                    c.attacker());
        }
    }

    /**
     * 按 SoA 索引获取投射物类型的注册键。
     * <p>
     * 工具方法，供批量发包等外部调用方回退读取使用。
     *
     * @param idx SoA 数组索引
     * @return 投射物类型的 {@link ResourceLocation} 注册键，索引无效时返回 null
     */
    @Nullable
    public ResourceLocation getTypeKeyByIndex(int idx) {
        if (idx < 0 || idx >= count || typeIndex[idx] < 0 || typeIndex[idx] >= typeCache.length) return null;
        BallisticProjectileType type = typeCache[typeIndex[idx]];
        return type != null ? type.getRegistryKey() : null;
    }

    /**
     * 主线程 Pre 阶段。
     * 递减所有投射物寿命 + 调用各投射物的 {@code preTick()} +
     * 尝试重建因区块卸载丢失的 {@link MMProjectileEntity}。
     * 客户端额外执行投射物外推（5 子步 semi-implicit Euler）。
     * <p>
     * 优化：合并寿命递减和 preTick 为一趟遍历，减少 SoA 数组重复访问。
     */
    public void preTick() {
        tickAndPreTick();
        tryRecreateEntities();
        if (level.isClientSide()) {
            // 客户端：主线程自主外推，消除物理线程与渲染线程的 SoA 并发读写竞争
            clientExtrapolate();
        } else {
            preloadProjectileTerrain();
        }
    }

    /**
     * 主线程：按物理线程发布的快照走一遍弹道视界，把可能撞到的地形预约上来。
     * <p>
     * {@link ObjectManager#onPreTick} 在 Spark 的 {@code PhysicsInputEvent} 内调用本方法。
     * 同一刻的 {@code processTasks(ALL)} 取出预载请求，随后 {@code requestStep} 消费。
     * 这段调度延迟计入 {@code L}。
     * <p>
     * 只读快照表，不碰 SoA 数组：{@code swapRemove}、扩容与半写状态都与预载无关。
     * <p>
     * <b>调用线程：</b>主线程（{@link #preTick()} 的服务端分支）。
     */
    private void preloadProjectileTerrain() {
        terrainPreload.pollBuildLatency(this::recordBuildLatency);

        SnapshotTable table = snapshots;
        if (table.tickCount() == lastPreloadTick) {
            // 快照的物理步计数没变 = 这一拍没有任何物理步完成，弹丸状态与上一轮逐位相同，
            // 重走只会得到同一条视界；同时这一拍的 requestStep 也会整轮早退
            preloadSkipped++;
        } else {
            lastPreloadTick = table.tickCount();
            int tps = SparkLevel.getPhysicsLevel(level).getTps();
            preloadRounds++;
            for (Snapshot s : table.entries()) {
                reserveFor(s.type(), tps, s.px(), s.py(), s.pz(),
                        s.vx(), s.vy(), s.vz(), s.burnTime());
                if (!isTerrainReadyAt(s)) preloadStarved++;
            }
        }

        if (--preloadMetricsCountdown <= 0) {
            preloadMetricsCountdown = PRELOAD_METRICS_PERIOD_TICKS;
            reportPreloadMetrics();
        }
    }

    /**
     * 弹丸所在区块的地形是否就绪。
     * <p>
     * 判据是 {@code SparkLevel#isChunkTerrainReady}（{@code isActive && physicsBody.isInWorld()}），
     * 与预约共用同一组包装函数和方块 Y 窗口，检查弹丸所在区块对应高度层的地形构建状态。
     * <p>
     * 由于不含碰撞方块的 section 恒判就绪，飞在空域的弹丸恒算就绪；这个计数只抓“区块根本没
     * 被建起来”这一种情形，不能当“快进未就绪区块”的证据。
     * <p>
     * <b>调用线程：</b>主线程。
     *
     * @param s 物理步末发布的投射物状态
     * @return 弹丸所处高度窗口的区块地形已就绪时为 true
     */
    private boolean isTerrainReadyAt(Snapshot s) {
        ChunkPos cp = new ChunkPos(BlockPos.containing(s.px(), s.py(), s.pz()));
        // 传整数方块 Y：包装层用 (int) 向零截断做 section 换算，传小数会让负数偏一格
        int layer = (int) Math.floor(s.py());
        return SparkLevel.isChunkTerrainReady(level, cp, layer - 1, layer + 1);
    }

    /**
     * 收一个构建延迟样本（物理步）。
     * <p>
     * <b>调用线程：</b>主线程（{@code TerrainPreload#pollBuildLatency} 的回调）。
     */
    private void recordBuildLatency(long steps) {
        if (buildLatencyCount >= buildLatencySteps.length) return;
        buildLatencySteps[buildLatencyCount++] = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, steps));
    }

    /**
     * 上报一轮预载指标。
     * <p>
     * 时基有三种，必须各自标出：视界几何以米计、预载步长以秒计、{@code hold} 与构建延迟以
     * <b>物理步</b>计。物理步的时长取决于物理步频，每个游戏 tick 可以包含多个物理步。
     * <p>
     * {@code reactivations} 不在这条线里：它要 Spark 侧对“被 terrain 持有的区块上、
     * 落在 terrain 窗口内的 section”做停用-启用计数，本仓库给不出来。
     * <p>
     * <b>调用线程：</b>主线程。
     */
    private void reportPreloadMetrics() {
        TerrainPreload.Stats stats = terrainPreload.stats();
        MachineMax.LOGGER.info(
                "projectile preload: rounds={} seeds={} seedChunks={} replans={} chunks={} "
                        + "noIndex={} airborne={} outOfWorld={} buildLatency(p50/p95)={}/{} physicsSteps "
                        + "starved={} skipped={}",
                preloadRounds, stats.seeds, stats.seedChunks, stats.replans, stats.chunks,
                stats.noIndex, stats.airborne, stats.outOfWorld,
                buildLatencyPercentile(0.50), buildLatencyPercentile(0.95),
                preloadStarved, preloadSkipped);

        stats.reset();
        preloadRounds = 0;
        preloadSkipped = 0;
        preloadStarved = 0;
        buildLatencyCount = 0;
    }

    /** 构建延迟的样本分位（物理步），无样本时为 0 */
    private int buildLatencyPercentile(double q) {
        if (buildLatencyCount == 0) return 0;
        int[] sorted = Arrays.copyOf(buildLatencySteps, buildLatencyCount);
        Arrays.sort(sorted);
        int index = (int) Math.round(q * (sorted.length - 1));
        return sorted[index];
    }

    /**
     * 主线程：开火瞬间的首段地形预约。
     * <p>
     * 走的是与每 tick 重算完全相同的一轮视界——{@code Δ = 1/20 s} 时首段深度 {@code W₀} 与
     * {@code W} 相等，差别只在时刻：这一段赶在同一个 tick 的即时队列消费之前登记，
     * 而投射物自己的第一次 {@code preTick} 要等到下一个游戏 tick。
     * 少了它，开火后第一个游戏 tick 的飞行段永远进不了预约。
     * <p>
     * 位姿由发射器给出（刚体实时变换 + 火控修正 + 炮管状态）。真正的开火在**同一个游戏
     * tick** 的第一次物理步里执行、读同一份实时变换，所以位置与初速没有时差；会旧的是瞄准
     * 方向——{@code FireCommand} 每物理步重写一次，预约可能读到上一批的最后一次。首段只需
     * 覆盖第一个 tick 的飞行距离 {@code v/20}（2.5~82.5 m），`4.5°/tick` 的炮塔转速在这个
     * 距离上折成横向约 `v/20 · tan(Δθ)`（APFSDS 上 6.5 m），足以把首段远端指偏一格；下一轮
     * 重算立刻用真实位姿重走，代价是那一格少约一个 tick 的提前量。
     *
     * @param type 即将出膛的弹种
     * @param px   枪口 X
     * @param py   枪口 Y
     * @param pz   枪口 Z
     * @param vx   出膛速度 X（m/s，含平台速度）
     * @param vy   出膛速度 Y
     * @param vz   出膛速度 Z
     *             <p>
     *             <b>调用线程：</b>主线程（{@code LauncherSubsystem#onTick} 的服务端分支，
     *             经 {@link ObjectManager#onPreTick} 在 {@code PhysicsInputEvent} 内调用）。
     */
    public void seedTerrainPreload(BallisticProjectileType type,
                                   float px, float py, float pz,
                                   float vx, float vy, float vz) {
        if (level.isClientSide()) return;
        int tps = SparkLevel.getPhysicsLevel(level).getTps();
        float lead = TerrainPreload.LEAD_SECONDS + TerrainPreload.REPLAN_SECONDS;
        terrainPreload.seed(type.getBallisticConfig(), type.getThrustProfile(),
                type.getPreloadSweepRadius(lead), tps, px, py, pz, vx, vy, vz, 0f);
    }

    /** 一轮重算：参数只在这里组装一次 */
    private void reserveFor(BallisticProjectileType type, int tps,
                            float px, float py, float pz,
                            float vx, float vy, float vz, float burnTime) {
        float lead = TerrainPreload.LEAD_SECONDS + TerrainPreload.REPLAN_SECONDS;
        terrainPreload.reserve(type.getBallisticConfig(), type.getThrustProfile(),
                type.getPreloadSweepRadius(lead), tps,
                px, py, pz, vx, vy, vz, burnTime);
    }

    /**
     * 主线程 Post 阶段。
     * <ol>
     *   <li>清理物理线程延迟的代理实体（{@link #orphanedEntities}），
     *       确保在 {@code ChunkMap.tick()} 之后执行，不会并发修改 {@code entityMap}</li>
     *   <li>冲刷本帧物理线程新增的投射物 Entity 创建与发包</li>
     *   <li>冲刷本帧物理线程缓冲的命中同步包</li>
     *   <li>冲刷本帧物理线程缓冲的战斗部起爆请求（主线程执行世界效果）</li>
     *   <li>广播服务端权威位姿快照（制导弹，其余弹种不广播）</li>
     *   <li>调用各投射物的 {@code postTick()}，回写 SoA 到 SynchedEntityData</li>
     * </ol>
     * <p>
     * 优化：合并 postTick 和 syncToSyncedData 为一趟遍历。
     */
    public void postTick() {
        // ★ 物理线程延迟的代理实体清理（必须在 ChunkMap.tick() 之后执行）
        cleanOrphanedEntities();
        flushPendingHitSyncs();      // 截取命中后先发创建包，再发命中包
        flushPendingDetonations();   // ③ 最后执行战斗部效果（主线程）
        flushAuthoritativeState();   // ④ 权威位姿快照（制导弹）
        postTickAndSync();
    }

    /**
     * 清理物理线程 {@link #swapRemove(int)} 延迟的代理实体。
     * <p>
     * <b>调用线程：</b>仅主线程（由 {@link #postTick()} 调用，在 {@code LevelTickEvent.Post} 阶段，
     * 即 {@code ChunkMap.tick()} 之后）。
     * <p>
     * 物理线程不可直接调用 {@link MMProjectileEntity#markOrphaned()}，
     * 否则会通过 {@code entity.remove()} 修改 {@code ChunkMap.entityMap}，
     * 与主线程 {@code ChunkMap.tick()} 中正在遍历的 {@code entityMap.values()} 迭代器冲突。
     */
    private void cleanOrphanedEntities() {
        MMProjectileEntity entity;
        while ((entity = orphanedEntities.poll()) != null) {
            if (!entity.isRemoved()) {
                entity.markOrphaned();
            }
        }
    }

    /**
     * 物理线程 Pre 阶段。
     * 调用各投射物的 {@code prePhysicsTick()}，服务端执行投射物批量积分+碰撞检测。
     * <p>
     * 客户端的外推在主线程 {@link #preTick()} 中执行。
     * <p>
     * 快照发布放在 {@code finally}：本步里的任何异常都不能让快照停在上一步，否则主线程的
     * {@code tickCount} 门会把地形预载永久卡在 {@code skipped} 上。异常时发布的是被截断的
     * 一步状态，对预载（只是近似航迹）无害，比静默停摆好。
     */
    public void prePhysicsTick(PhysicsLevel physicsLevel) {
        boolean server = !level.isClientSide();
        try {
            forEachPrePhysicsTick();
            if (server) {
                updateProjectiles(physicsLevel);
            }
        } finally {
            if (server) {
                publishSnapshots(physicsLevel);
            }
        }
    }

    /**
     * 物理线程 Post 阶段。
     * 调用各投射物的 {@code postPhysicsTick()}。
     */
    public void postPhysicsTick() {
        forEachPostPhysicsTick();
    }

    // ================================================================
    //  内部方法
    // ================================================================

    /**
     * 客户端自主外推所有投射物（Semi-implicit Euler 5 子步积分，无碰撞检测）。
     * <p>
     * 服务端仅广播关键事件（创建/命中/超时），客户端依赖自主外推来维持帧间
     * 位置连续性，供 {@code ClientProjectileRenderer} 读取。
     * <p>
     * 5 子步推进，每子步 dt = 0.01s（匹配服务端 100Hz 物理步进），
     * 消除大步长 Euler 积分在非线性阻力下的精度损失。
     * <p>
     * 制导弹同样参与外推——客户端不施加制导，只按纯弹道推进；其位姿与寿命随后被
     * 服务端权威快照覆盖（见 {@link #flushAuthoritativeState()}）。
     * <p>
     * 开头的清理扫描是客户端摘除死条目的唯一入口（服务端在
     * {@link #updateProjectiles} 顶部无条件清扫）：死条目先由
     * {@link #deadRetained} 保留一次扫描供 Post 发布最后一段位姿，下一次扫描连对象一起释放。
     * <p>
     * <b>调用线程：</b>主线程（由 {@link #preTick()} 调用）。
     */
    private void clientExtrapolate() {
        BallisticProjectileType[] types = this.typeCache;
        Map<Integer, DestroyableObject> objMap = ObjectManager.levelDestroyableObjects.get(level);
        for (int i = count - 1; i >= 0; i--) {
            if (alive[i]) continue;

            // 给 Post 发布的终止样对留出一个呈现 tick。
            if (!deadRetained[i]) {
                deadRetained[i] = true;
                continue;
            }

            // 客户端对象不会自行出列：命中包只调 markHit()，不调 destroy()，
            // 对象一直留在 ObjectManager.levelDestroyableObjects 里。这里随条目一并释放，
            // 否则每发命中销毁的投射物都在客户端漏一个对象（寿命到期路径已由 destroy() 出列，
            // 此处取不到对象，幂等）
            DestroyableObject obj = (objMap != null) ? objMap.get(objId[i]) : null;
            if (obj != null && !obj.isRemoved) {
                obj.destroy();
            }
            projectileObjIds.remove(objId[i]);
            swapRemove(i);
        }
        if (count == 0) return;

        // 5 子步 = 服务端 100Hz / 主线程 20tps，每子步 0.01s
        final int SUBSTEPS = 5;
        final float dt = CLIENT_TICK_SECONDS / SUBSTEPS;

        for (int sub = 0; sub < SUBSTEPS; sub++) {
            for (int i = 0; i < count; i++) {
                if (!alive[i]) continue;

                BallisticProjectileType type = types[typeIndex[i]];

                // 寿命的递减与到期销毁只在 tickAndPreTick() 里发生（两端同速：每 tick 减 1）。
                // 本循环只做运动积分：若在 5 个子步里各减一次，客户端的存活时间会只有服务端的 1/6，
                // 曳光提前消失，且此后服务端发来的命中包匹配不到条目，特效与镜头抖动全部丢失

                // 命中帧暂停外推：保持 SoA 位置在命中点，使渲染器绘制出跳弹/穿透折角
                if (skipExtrapolate[i]) {
                    skipExtrapolate[i] = false;  // 仅暂停一帧，下帧恢复正常外推
                    continue;
                }

                // ——— 推进：与服务端趟一共用同一步进定义（客户端不给制导指令），
                //     同一燃烧窗口，保证两端外推轨迹一致 ———
                TrajectoryStep.step(
                        posX[i], posY[i], posZ[i],
                        velX[i], velY[i], velZ[i],
                        burnTime[i],
                        type.getBallisticConfig(), type.getThrustProfile(), densityFunction,
                        0f, 0f, 0f,
                        dt, stepOut);
                burnTime[i] += dt;
                if (type.getStableDistance() > 0 && remainingStableDistance[i] <= 0
                        && getProjectile(objId[i]) instanceof BallisticProjectile projectile) {
                    double dx = stepOut[TrajectoryStep.OUT_PX] - posX[i];
                    double dy = stepOut[TrajectoryStep.OUT_PY] - posY[i];
                    double dz = stepOut[TrajectoryStep.OUT_PZ] - posZ[i];
                    float mass = type.getThrustProfile().massAt(burnTime[i], type.getMass());
                    float retention = projectile.advanceAir(posX[i], posY[i], posZ[i],
                            Math.sqrt(dx * dx + dy * dy + dz * dz), mass);
                    stepOut[TrajectoryStep.OUT_VX] *= retention;
                    stepOut[TrajectoryStep.OUT_VY] *= retention;
                    stepOut[TrajectoryStep.OUT_VZ] *= retention;
                }
                posX[i] = stepOut[TrajectoryStep.OUT_PX];
                posY[i] = stepOut[TrajectoryStep.OUT_PY];
                posZ[i] = stepOut[TrajectoryStep.OUT_PZ];
                velX[i] = stepOut[TrajectoryStep.OUT_VX];
                velY[i] = stepOut[TrajectoryStep.OUT_VY];
                velZ[i] = stepOut[TrajectoryStep.OUT_VZ];
            }
        }
    }

    /**
     * 服务端物理线程批量更新所有活跃投射物。客户端由 {@link #clientExtrapolate()} 外推。
     * <p>
     * 每个物理步分三趟执行：
     * <ol>
     *   <li><b>趟一（推进）</b>——清理死条目、暂停恢复、半隐式 Euler 积分
     *       （重力 + 阻力 + 推力 + 制导）并写回 SoA</li>
     *   <li><b>趟二（同步）</b>——把持有运动学触发体的条目按 SoA 位姿刷新物理体积。
     *       必须在任何命中查询之前全部完成，否则攻击弹会按目标上一物理步的位置求交</li>
     *   <li><b>趟三（判定）</b>——逐条发起命中查询（射线或凸体扫掠）、收集条目、
     *       按 hitFraction 排序后统一处理命中</li>
     * </ol>
     * 趟三的命中处理为分层策略：
     * <ul>
     *   <li>地形按实心切片的穿深消耗判停，由余额反算续飞速度</li>
     *   <li>零件 / 投射物触发体 / 非实体 BFHurtTarget：经
     *       {@code BFDamageApi.resolveHitTarget} 解析出实际目标后同步调用 dealDamage，
     *       由 BallisticsFramework 管线完成穿透判定并回调写入
     *       {@link BallisticProjectile.AfterHitResult}，Manager 立即消费</li>
     *   <li>Entity BFHurtTarget：通过 {@code BFDamageApi.resolveHitTarget} 决议目标，
     *       暂停投射物，提交主线程执行 hurt，下一物理帧消费结果</li>
     *   <li>非协议感知 Entity → 汇入统一异步管线，onNormalEntityHit 回调决定去留</li>
     * </ul>
     * <p>
     * 优化项：
     * <ul>
     *   <li>缓存 typeCache 引用，一次提取 ProjectileType 避免三次数组访问</li>
     *   <li>复用 Vector3f 实例避免热路径中重复分配</li>
     *   <li>缓存 ObjectManager.levelDestroyableObjects 本层 Map 引用</li>
     * </ul>
     *
     * @param physicsLevel 当前维度的物理世界
     */
    public void updateProjectiles(PhysicsLevel physicsLevel) {
        for (int i = count - 1; i >= 0; i--) {
            if (!alive[i]) {
                projectileObjIds.remove(objId[i]);
                swapRemove(i);
            }
        }
        if (count == 0) {
            // 没有存活条目也要发布：否则主线程会一直读到上一批的快照，为已死条目继续预约
            return;
        }

        var world = physicsLevel.getWorld();
        float dt = 1.0f / physicsLevel.getTps();
        BallisticProjectileType[] types = this.typeCache;
        Map<Integer, DestroyableObject> objMap = ObjectManager.levelDestroyableObjects.get(level);
        Vector3f rayFrom = this.rayFrom;
        Vector3f rayTo = this.rayTo;
        Vector3f hitPointJme = this.hitPointJme;
        Vector3f hitNormalJme = this.hitNormalJme;

        // 复位本步推进标记。整段清零而非逐条设置：swapRemove 会把末尾元素搬到当前下标，
        // 若沿用上一步的标记，被搬入的条目会在判定趟被误当成"本步已推进"。
        // 清整个数组而非前 count 个：本物理步新增的条目（发射器在 prePhysicsTick 中开火）
        // 落在 count 之外，同样不能带入旧标记
        Arrays.fill(stepAdvanced, false);

        // ============================================================
        //  趟一：推进（暂停恢复 → 制导/推力/阻力/重力积分 → 写回 SoA）
        // ============================================================
        for (int i = 0; i < count; i++) {
            if (!alive[i]) continue;

            DestroyableObject destroyable = (objMap != null) ? objMap.get(objId[i]) : null;

            // 暂停恢复：消费主线程写入的命中结果。必须排在积分之前——
            // 消费后才知道本步是销毁、改速，还是照常积分
            if (destroyable instanceof BallisticProjectile proj && proj.isHitPending()) {
                BallisticProjectile.AfterHitResult result = proj.consumePendingHitResult();
                if (result == null) continue;

                proj.setHitPending(false);
                if (result.destroyed()) {
                    proj.markHit();
                    alive[i] = false;
                    projectileObjIds.remove(objId[i]);
                    broadcastHitSync(i,
                            new Vec3(posX[i], posY[i], posZ[i]),
                            new Vec3(0, 1, 0), null, result);
                    destroyable.destroy();
                    swapRemove(i);
                } else {
                    velX[i] = result.newVelocity().x;
                    velY[i] = result.newVelocity().y;
                    velZ[i] = result.newVelocity().z;
                    PenetrationKey penKey = pendingPenKeys.remove(objId[i]);
                    if (penKey != null) {
                        penetratedKeys.computeIfAbsent(objId[i], k -> new HashSet<>()).add(penKey);
                    }
                    broadcastHitSync(i,
                            new Vec3(posX[i], posY[i], posZ[i]),
                            new Vec3(0, 1, 0), null, result);
                }
                continue;
            }

            // 记录积分前位置：位置在本步推进后，判定趟要靠它取回射线线段的起点
            prevPosX[i] = posX[i];
            prevPosY[i] = posY[i];
            prevPosZ[i] = posZ[i];
            stepAdvanced[i] = true;

            // 从类型缓存读取弹道参数
            BallisticProjectileType type = types[typeIndex[i]];
            float mass = type.getMass();
            float radius = type.getRadius();

            // ——— 制导项：在 Euler 积分前追加一个指令加速度，不改变既有积分结构 ———
            // 目标无效（NaN）→ 本步不给指令，交回纯弹道
            float guideAccX = 0f, guideAccY = 0f, guideAccZ = 0f;
            boolean ideal = type.getSeeker() == BallisticProjectileType.Seeker.IDEAL;
            if (ideal && destroyable instanceof BallisticProjectile guidedRound) {
                guidedRound.updateIdealSeeker(this, i, targetSample);
            }
            if (type.hasGuidance() && !Float.isNaN(targetX[i])) {
                float rho = densityFunction.getDensity(posX[i], posY[i], posZ[i]);
                GuidanceContext guidanceCtx = new GuidanceContext(
                        posX[i], posY[i], posZ[i],
                        velX[i], velY[i], velZ[i],
                        targetX[i], targetY[i], targetZ[i],
                        mass, radius, rho, ideal);
                if (type.getGuidance().computeAcceleration(guidanceCtx, guidanceAccel)) {
                    guideAccX = guidanceAccel.x;
                    guideAccY = guidanceAccel.y;
                    guideAccZ = guidanceAccel.z;
                }
            }

            // ——— 推进：阻力 + 重力 + 推力 + 指令加速度，与客户端外推、地形预载共用同一步进 ———
            TrajectoryStep.step(
                    posX[i], posY[i], posZ[i],
                    velX[i], velY[i], velZ[i],
                    burnTime[i],
                    type.getBallisticConfig(), type.getThrustProfile(), densityFunction,
                    guideAccX, guideAccY, guideAccZ,
                    dt, stepOut);
            burnTime[i] += dt;
            posX[i] = stepOut[TrajectoryStep.OUT_PX];
            posY[i] = stepOut[TrajectoryStep.OUT_PY];
            posZ[i] = stepOut[TrajectoryStep.OUT_PZ];
            velX[i] = stepOut[TrajectoryStep.OUT_VX];
            velY[i] = stepOut[TrajectoryStep.OUT_VY];
            velZ[i] = stepOut[TrajectoryStep.OUT_VZ];
        }

        // ============================================================
        //  趟二：同步运动学触发体位姿
        //  必须在本步的任何射线检测之前全部写完，否则攻击弹会按目标上一物理步的
        //  位置求交——100 Hz 下 10 ms，两侧各 1000 m/s 的迎头拦截对应约 20 m 偏差
        // ============================================================
        for (int i = 0; i < count; i++) {
            if (!alive[i] || !stepAdvanced[i]) continue;
            if (!(objMap != null && objMap.get(objId[i]) instanceof BallisticProjectile proj)) continue;
            ProjectileHitBox hitBox = proj.getHitBox();
            if (hitBox == null) continue;
            hitBox.syncPosition(triggerPos.set(posX[i], posY[i], posZ[i]));
        }

        // ============================================================
        //  趟三：命中判定与分派
        // ============================================================
        for (int i = 0; i < count; i++) {
            if (!alive[i] || !stepAdvanced[i]) continue;

            DestroyableObject destroyable = (objMap != null) ? objMap.get(objId[i]) : null;

            rayFrom.set(prevPosX[i], prevPosY[i], prevPosZ[i]);
            rayTo.set(posX[i], posY[i], posZ[i]);

            // 射线方向分量，用于精确计算命中点（而非取方块中心）
            float dx = rayTo.x - rayFrom.x;
            float dy = rayTo.y - rayFrom.y;
            float dz = rayTo.z - rayFrom.z;

            // ===== 阶段1：收集所有非地形命中条目到统一列表，并检测本步是否触及地形 =====
            List<HitEntry> allHits = new ArrayList<>();
            boolean touchedTerrain = false;

            BallisticProjectileType type = types[typeIndex[i]];
            float stepLength = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (type.usesSweep() && stepLength >= MIN_SWEEP_DISTANCE) {
                // 凸体扫掠：命中阈值 = 攻击弹半径 + 目标半径。
                // 本物理步位移不足最小扫掠距离时回退质心射线
                sweepFrom.setTranslation(rayFrom);
                sweepTo.setTranslation(rayTo);
                for (PhysicsSweepTestResult result : world.sweepTest(
                        sweepShapeFor(type), sweepFrom, sweepTo, sweepResults, ALLOWED_CCD_PENETRATION)) {
                    result.getHitNormalLocal(hitNormalJme);
                    if (collectHitEntry(i, allHits, result.getCollisionObject(),
                            result.getHitFraction(), result.triangleIndex(),
                            rayFrom, rayTo, dx, dy, dz)) {
                        touchedTerrain = true;
                    }
                }
            } else {
                for (PhysicsRayTestResult result : world.rayTest(rayFrom, rayTo)) {
                    result.getHitNormalLocal(hitNormalJme);
                    if (collectHitEntry(i, allHits, result.getCollisionObject(),
                            result.getHitFraction(), result.triangleIndex(),
                            rayFrom, rayTo, dx, dy, dz)) {
                        touchedTerrain = true;
                    }
                }
            }

            // 若 rayFrom 埋在地形方块内部（如跨步穿墙续行），Bullet rayTest 可能漏报地形，
            // 查起点快照兜底触发微体素切片遍历；移动平台同理按起点包围盒补检已挂载接触面。
            if (!touchedTerrain) {
                BlockPos fromBP = BlockPos.containing(prevPosX[i], prevPosY[i], prevPosZ[i]);
                if (physicsLevel.getTerrainManager().getBlockSnapshotAt(fromBP) != null) {
                    touchedTerrain = true;
                }
            }
            if (MovingPlatforms.isAvailable()) {
                Vec3 startWorld = new Vec3(prevPosX[i], prevPosY[i], prevPosZ[i]);
                AABB startBox = new AABB(startWorld.x - 0.05, startWorld.y - 0.05, startWorld.z - 0.05,
                        startWorld.x + 0.05, startWorld.y + 0.05, startWorld.z + 0.05);
                List<PlatformSurface> nearbyPlatforms = MovingPlatforms.surfacesIn(physicsLevel, startBox, platformStartBuffer);
                for (int pIdx = 0; pIdx < nearbyPlatforms.size(); pIdx++) {
                    PlatformSurface surface = nearbyPlatforms.get(pIdx);
                    BlockPos local = BlockPos.containing(surface.getFrame().toLocal(startWorld));
                    BlockState insideState = surface.stateAt(local);
                    if (insideState == null || insideState.isAir()) continue;
                    String platformId = surface.getFrame().getId();
                    boolean listed = false;
                    for (int hIdx = 0; hIdx < allHits.size(); hIdx++) {
                        if (allHits.get(hIdx).owner() instanceof PlatformSurface existing
                                && existing.getFrame().getId().equals(platformId)) {
                            listed = true;
                            break;
                        }
                    }
                    if (!listed) {
                        Vec3 fallbackNormal = stepLength > 1e-6f
                                ? new Vec3(-dx / stepLength, -dy / stepLength, -dz / stepLength)
                                : new Vec3(0, 1, 0);
                        allHits.add(new HitEntry(0f, -1, surface, null, null, startWorld, fallbackNormal, null));
                    }
                }
            }

            // ===== 阶段2：非地形命中按 hitFraction 升序排序 =====
            allHits.sort(Comparator.comparingDouble(HitEntry::hitFraction));

            // ===== 阶段3：将地形微体素切片段与非地形刚体命中按距离交错处理 =====
            boolean shouldRemove = false;
            double terrainCursorFrac = 0.0;
            Vector3f refVel = new Vector3f(velX[i], velY[i], velZ[i]); // 参考速度，用于统一检测跳弹方向变化
            Set<String> traversedPlatforms = null;
            for (HitEntry entry : allHits) {
                if (shouldRemove) break;
                // 上轮命中若导致方向改变（跳弹），跳出循环，下个物理帧用新方向重做 rayTest
                if (velocityDirectionChanged(refVel, velX[i], velY[i], velZ[i])) break;

                // 先处理本非地形命中之前的地形段 [terrainCursorFrac, entry.hitFraction()]
                if (entry.hitFraction() > terrainCursorFrac + 1e-6) {
                    if (processTerrainSegment(i, destroyable, physicsLevel, touchedTerrain,
                            rayFrom, dx, dy, dz, terrainCursorFrac, entry.hitFraction())) {
                        shouldRemove = true;
                        break;
                    }
                    terrainCursorFrac = entry.hitFraction();
                }

                if (entry.owner() == null) {
                    // null owner：直接停止（无属主信息）
                    if (destroyable instanceof BallisticProjectile proj) {
                        enqueueWarheadDetonation(proj, entry.hitPoint());
                    }
                    broadcastTerrainHit(i, entry.hitPoint(), null);
                    alive[i] = false;
                    projectileObjIds.remove(objId[i]);
                    shouldRemove = true;
                } else {
                    // ---- 非地形命中（零件 / 投射物触发体 / 实体） ----
                    if (!(destroyable instanceof BallisticProjectile projectile)) {
                        alive[i] = false;
                        projectileObjIds.remove(objId[i]);
                        shouldRemove = true;
                        break;
                    }

                    PenetrationKey pk = entry.penKey();
                    // 本发已与同一穿透区交互过：整条处理一并跳过
                    if (pk != null && hasPenetrated(objId[i], pk)) {
                        continue;
                    }

                    Vec3 hitVelocity = new Vec3(velX[i], velY[i], velZ[i]);
                    int triangleIndex = entry.triangleIndex();
                    Vec3 hp = entry.hitPoint();
                    Vec3 hn = entry.hitNormal();
                    Object owner = entry.owner();

                    if (owner instanceof PlatformSurface surface) {
                        String platformId = surface.getFrame().getId();
                        if (traversedPlatforms == null) traversedPlatforms = new HashSet<>(2);
                        if (!traversedPlatforms.add(platformId)) continue;
                        if (processPlatformSegment(i, projectile, physicsLevel, surface, hp,
                                new Vec3(rayTo.x, rayTo.y, rayTo.z), hn)) {
                            shouldRemove = true;
                            break;
                        }
                        continue;
                    }

                    // 泛化解析：触发体→投射物、SubPart→零件、协议实体→其自身。
                    // 只对协议感知的属主发起——resolveHitTarget 对"两者都不是"的属主返回 null，
                    // 而那个 null 的语义是"假阳性，继续飞行"，与"不是协议目标、应走原版实体管线"是两回事
                    BFHitResolveResult resolved = BFDamageApi.isProtocolAware(owner)
                            ? BFDamageApi.resolveHitTarget(owner, hp,
                                    hitVelocity.scale(1.0 / 20.0))
                            : null;

                    if (resolved != null) {
                        BFHurtTarget target = resolved.actualTarget();
                        if (target instanceof SubPart subPart) {
                            HitBox hitBox = subPart.getHitBox(triangleIndex);
                            if (hitBox != null && hitBox.isActive()) {
                                shouldRemove = applyAfterHitResult(i, projectile,
                                        projectile.onPartHit(subPart, hitVelocity, hp, hn, hitBox),
                                        hp, hn, pk);
                            }
                        } else if (target instanceof Entity entity) {
                            if (entity.isRemoved() || (entity instanceof LivingEntity living && living.isDeadOrDying()))
                                continue;
                            shouldRemove = handleEntityHit(i, projectile, entity, hitVelocity, hp, hn, pk);
                        } else {
                            shouldRemove = applyAfterHitResult(i, projectile,
                                    projectile.onPartHit(target, hitVelocity, hp, hn, null),
                                    hp, hn, pk);
                        }
                    } else if (owner instanceof Entity entity) {
                        // 非协议实体（生物、矿车、船等）与"协议感知但解析失败"的假阳性都交回实体管线——
                        // onEntityHit 内部会再判一次 isProtocolAware，自行决定同步/异步与原版回退。
                        // 这一路承担着"非协议实体回退原版伤害"的职责，不能被解析分支吞掉
                        if (entity.isRemoved() || (entity instanceof LivingEntity living && living.isDeadOrDying()))
                            continue;
                        shouldRemove = handleEntityHit(i, projectile, entity, hitVelocity, hp, hn, pk);
                    }
                    // 无属主或无法分派：跳过
                }
            }

            // 尾段地形：所有非地形命中都穿透后，继续结算剩余地形段 [terrainCursorFrac, 1.0]
            if (!shouldRemove && terrainCursorFrac < 1.0 - 1e-6
                    && !velocityDirectionChanged(refVel, velX[i], velY[i], velZ[i])) {
                if (processTerrainSegment(i, destroyable, physicsLevel, touchedTerrain,
                        rayFrom, dx, dy, dz, terrainCursorFrac, 1.0)) {
                    shouldRemove = true;
                }
            }

            if (shouldRemove) {
                // 异步管线中等待主线程回调的投射物不要提前清理——下一 tick 的暂停恢复会处理
                if (destroyable instanceof BallisticProjectile proj && proj.isHitPending()) {
                    continue;
                }
                DestroyableObject finalDestroyable = (objMap != null) ? objMap.get(objId[i]) : null;
                if (finalDestroyable != null) {
                    finalDestroyable.setPosition(new Vector3f(posX[i], posY[i], posZ[i]));
                    finalDestroyable.oldTransform = finalDestroyable.getTransform();
                    finalDestroyable.transform = new Transform(finalDestroyable.getPosition(),
                            velocityAttitude(velX[i], velY[i], velZ[i]));
                    finalDestroyable.destroy();
                }
                swapRemove(i);
                // 末尾弹丸换入下标 i 后须原地复检，否则会跳过本物理步命中判定并穿墙
                i--;
            }
        }
    }

    /**
     * 物理线程：把本步末的 SoA 状态发布成不可变快照。
     * <p>
     * 整表原子替换，读者要么看到上一步的快照、要么看到这一步的，不会看到拼接态。代价是每步
     * 一次数组加 N 个小记录——相对物理步本身的开销可以忽略，换来的是预载侧不需要任何锁。
     * <p>
     * 不复用下标：快照里带上弹种引用，主线程因此也不用读会增长的 {@code typeCache}。
     *
     * @param physicsLevel 当前物理世界，用于取物理步计数
     */
    private void publishSnapshots(PhysicsLevel physicsLevel) {
        int n = count;
        Snapshot[] entries = new Snapshot[n];
        BallisticProjectileType[] types = this.typeCache;
        for (int i = 0; i < n; i++) {
            entries[i] = new Snapshot(types[typeIndex[i]],
                    posX[i], posY[i], posZ[i],
                    velX[i], velY[i], velZ[i],
                    burnTime[i]);
        }
        snapshots = new SnapshotTable(physicsLevel.getTickCount(), entries);
    }

    /**
     * 物理线程：通过 Spark-Core 16³ 微体素切片穿行子段 {@code [fromFrac, toFrac]}。
     *
     * @return {@code true} 表示投射物在本段地形内停止/销毁，调用方应中止后续命中结算
     */
    private boolean processTerrainSegment(
            int i,
            @Nullable DestroyableObject destroyable,
            PhysicsLevel physicsLevel, boolean touchedTerrain,
            Vector3f rayFrom,
            float dx, float dy, float dz,
            double fromFrac, double toFrac
    ) {
        Vec3 segStart = new Vec3(
                rayFrom.x + dx * fromFrac,
                rayFrom.y + dy * fromFrac,
                rayFrom.z + dz * fromFrac);
        Vec3 segEnd = new Vec3(
                rayFrom.x + dx * toFrac,
                rayFrom.y + dy * toFrac,
                rayFrom.z + dz * toFrac);
        if (!(destroyable instanceof BallisticProjectile proj)) {
            if (!touchedTerrain) return false;
            PhysicsTerrainVoxels terrainVoxels = physicsLevel.getTerrainVoxels();
            Vec3[] firstHit = {null};
            BlockPos[] firstBlock = {null};
            terrainVoxels.walkSolidSlices(segStart, segEnd, 0f, slice -> {
                firstHit[0] = slice.entryPoint();
                firstBlock[0] = slice.blockPos(0).immutable();
                return false;
            });
            if (firstHit[0] != null) {
                posX[i] = (float) firstHit[0].x;
                posY[i] = (float) firstHit[0].y;
                posZ[i] = (float) firstHit[0].z;
                broadcastTerrainHit(i, firstHit[0], firstBlock[0]);
                alive[i] = false;
                projectileObjIds.remove(objId[i]);
                return true;
            }
            return false;
        }

        Vector3f hitVelocity = new Vector3f(velX[i], velY[i], velZ[i]);
        int seed = objId[i] ^ (physicsLevel.getTickCount() * 0x9E3779B9);
        var type = proj.getProjectileType();
        float mass = type.getThrustProfile().massAt(burnTime[i], type.getMass());
        BallisticProjectile.TerrainTraversalResult result = proj.traceFlightSegment(
                physicsLevel, segStart, segEnd, hitVelocity, mass, seed, touchedTerrain, surfaceSink);
        if (!result.hitTerrain()) {
            if (result != BallisticProjectile.TerrainTraversalResult.NO_HIT) {
                velX[i] = result.newVelocity().x;
                velY[i] = result.newVelocity().y;
                velZ[i] = result.newVelocity().z;
            }
            return false;
        }

        if (result.stopped()) {
            Vec3 stopPt = result.stopPoint() != null ? result.stopPoint() : segEnd;
            posX[i] = (float) stopPt.x;
            posY[i] = (float) stopPt.y;
            posZ[i] = (float) stopPt.z;
            enqueueWarheadDetonation(proj, stopPt);
            broadcastTerrainHit(i, stopPt, result.stopBlockPos());
            alive[i] = false;
            projectileObjIds.remove(objId[i]);
            return true;
        }

        velX[i] = result.newVelocity().x;
        velY[i] = result.newVelocity().y;
        velZ[i] = result.newVelocity().z;
        // 入口保留给命中反馈，速度和稳定性属于已结算的段末，客户端从同一位置外推。
        pendingHitSyncs.add(new PendingHitSync(objId[i], result.firstEntryPoint(), result.firstEntryNormal(),
                false, result.newVelocity(), result.firstBlockPos(), remainingStableDistance[i],
                proj.getCoveredDistance(), (float) result.firstEntryPoint().distanceTo(segEnd)));
        return false;
    }

    /**
     * 物理线程：结算投射物穿过移动平台局部方块段的穿甲、微体素雕刻（区块平台）、速度衰减、战斗部起爆与平台动量传递。
     *
     * @param i            投射物 SoA 索引
     * @param proj         投射物实例
     * @param physicsLevel 当前物理维度
     * @param surface      命中的移动平台接触面
     * @param segStart     平台入口世界坐标（格）
     * @param segEnd       本物理子步终点世界坐标（格）
     * @param hitNormal    入口兜底世界法线
     * @return {@code true} 表示投射物在平台内停止/销毁
     */
    private boolean processPlatformSegment(
            int i,
            BallisticProjectile proj,
            PhysicsLevel physicsLevel,
            PlatformSurface surface,
            Vec3 segStart,
            Vec3 segEnd,
            Vec3 hitNormal
    ) {
        Vector3f incomingVelocity = new Vector3f(velX[i], velY[i], velZ[i]);
        int seed = objId[i] ^ (physicsLevel.getTickCount() * 0x9E3779B9);
        var type = proj.getProjectileType();
        float mass = type.getThrustProfile().massAt(burnTime[i], type.getMass());
        Vec3 platformVel = surface.getFrame().velocityAt(segStart);
        Vec3 relIncoming = new Vec3(incomingVelocity.x, incomingVelocity.y, incomingVelocity.z).subtract(platformVel);

        BallisticProjectile.TerrainTraversalResult result = proj.tracePlatformSegment(
                physicsLevel, surface, segStart, segEnd, hitNormal, incomingVelocity, mass, seed, surfaceSink);
        if (!result.hitTerrain()) {
            return false;
        }

        if (level instanceof ServerLevel serverLevel) {
            Vec3 deltaRel;
            if (result.stopped()) {
                deltaRel = relIncoming;
            } else {
                Vec3 relExit = new Vec3(result.newVelocity().x, result.newVelocity().y, result.newVelocity().z)
                        .subtract(platformVel);
                deltaRel = relIncoming.subtract(relExit);
            }
            double deltaSpeed = deltaRel.length();
            if (deltaSpeed > 1e-4 && Double.isFinite(deltaSpeed)) {
                float momentum = SimulationScale.current().momentum(mass, (float) deltaSpeed);
                if (momentum > 0f && Float.isFinite(momentum)) {
                    MovingPlatforms.submitImpulseAt(serverLevel, surface.getFrame(), segStart,
                            deltaRel.scale(momentum / deltaSpeed));
                }
            }
        }

        if (result.stopped()) {
            Vec3 stopPt = result.stopPoint() != null ? result.stopPoint() : segStart;
            posX[i] = (float) stopPt.x;
            posY[i] = (float) stopPt.y;
            posZ[i] = (float) stopPt.z;
            enqueueWarheadDetonation(proj, stopPt);
            broadcastTerrainHit(i, stopPt, null);
            alive[i] = false;
            projectileObjIds.remove(objId[i]);
            return true;
        }

        velX[i] = result.newVelocity().x;
        velY[i] = result.newVelocity().y;
        velZ[i] = result.newVelocity().z;
        remainingStableDistance[i] = proj.getRemainingStableDistance();
        pendingHitSyncs.add(new PendingHitSync(objId[i], result.firstEntryPoint(), result.firstEntryNormal(),
                false, result.newVelocity(), null, remainingStableDistance[i],
                proj.getCoveredDistance(), 0f));
        return false;
    }

    /**
     * 把一个命中查询结果归一化为 {@link HitEntry} 并加入收集列表。
     * 命中地形时返回 {@code true}，交给阶段 3 按微体素切片统一处理。
     */
    private boolean collectHitEntry(int i, List<HitEntry> allHits, PhysicsCollisionObject collObj,
                                    float hitFrac, int triangleIndex,
                                    Vector3f rayFrom, Vector3f rayTo, float dx, float dy, float dz) {
        // 命中查询不按碰撞掩码过滤，可见范围由这里的白名单决定。
        // PROJECTILE 是投射物的运动学触发体——可被拦截弹种在物理世界中的体积
        int group = collObj.getCollisionGroup();
        if (group != CollisionGroups.PHYSICS_BODY
                && group != CollisionGroups.TERRAIN
                && group != CollisionGroups.PAWN
                && group != CollisionGroups.PROJECTILE)
            return false;
        if (!(collObj instanceof PhysicsRigidBody body)) return false;

        Object owner = PhysicsBodyExtensionKt.getOwner(body);

        if (owner instanceof PhysicsChunkSection) {
            return true;
        }

        hitPointJme.set(
                rayFrom.x + (rayTo.x - rayFrom.x) * hitFrac,
                rayFrom.y + (rayTo.y - rayFrom.y) * hitFrac,
                rayFrom.z + (rayTo.z - rayFrom.z) * hitFrac);
        Vec3 hitPointMc = new Vec3(hitPointJme.x, hitPointJme.y, hitPointJme.z);
        Vec3 hitNormalMc = new Vec3(hitNormalJme.x, hitNormalJme.y, hitNormalJme.z);

        if (owner == null) {
            // null owner：无属主命中，作为停止条目参与排序
            allHits.add(new HitEntry(hitFrac, triangleIndex, null,
                    null, null, hitPointMc, hitNormalMc, null));
        } else if (owner instanceof MMVehicleEntity || owner instanceof MMProjectileEntity) {
            // 渲染代理，跳过
        } else if (owner instanceof PlatformSurface) {
            // 移动平台跨子步/跨节穿透按平台 ID 与局部方块遍历结算，不绑定单个子形状穿透键
            allHits.add(new HitEntry(hitFrac, triangleIndex, owner,
                    null, null, hitPointMc, hitNormalMc, null));
        } else {
            // 非地形命中（实体/零件/投射物触发体）：收集阶段做穿透去重
            PenetrationKey pk = PenetrationKey.fromCollision(collObj, triangleIndex);
            if (pk != null) {
                Set<PenetrationKey> penetrated = penetratedKeys.get(objId[i]);
                if (penetrated != null && penetrated.contains(pk)) {
                    return false; // 已穿透，跳过此非地形命中
                }
            }
            allHits.add(new HitEntry(hitFrac, triangleIndex, owner,
                    null, null, hitPointMc, hitNormalMc, pk));
        }
        return false;
    }

    /**
     * 按弹种取扫掠球形状（以自身口径为半径），首次访问时创建并缓存。
     * <p>
     * 形状是不可变几何，与触发体半径同源，因此每个弹种只需要一个实例。
     * <p>
     * <b>调用线程：</b>物理线程。
     *
     * @param type 弹种
     * @return 该弹种的扫掠球形状
     */
    private SphereCollisionShape sweepShapeFor(BallisticProjectileType type) {
        return sweepShapes.computeIfAbsent(type, t -> new SphereCollisionShape(t.getRadius()));
    }

    /**
     * 检测速度方向是否发生显著变化（统一跳弹判定）。
     * <p>
     * 比较参考速度与当前 SoA 速度的方向余弦，阈值 0.99（约 8°）。
     * 穿透保持同方向 → cos ≈ 1.0 → 不触发；跳弹反射 → cos 显著下降 → 触发。
     * <p>
     * 循环每次迭代开始时调用，替代分散在各命中路径中的单独检测。
     *
     * @param refVel 参考速度（上轮迭代结束时的 SoA 速度快照）
     * @param vx     当前 SoA 速度 X 分量
     * @param vy     当前 SoA 速度 Y 分量
     * @param vz     当前 SoA 速度 Z 分量
     * @return true 表示方向变化显著，应停止遍历本帧后续命中条目
     */
    private static boolean velocityDirectionChanged(Vector3f refVel, float vx, float vy, float vz) {
        float refLen = refVel.length();
        float newLen = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (refLen < 1e-6f || newLen < 1e-6f) return false;
        float cosAngle = (refVel.x * vx + refVel.y * vy + refVel.z * vz) / (refLen * newLen);
        return cosAngle < 0.99f;
    }

    /**
     * 应用已消费的 AfterHitResult（通过 onPartHit 返回值获得），
     * 执行 SoA 操作并广播命中同步包。
     * <p>
     * 与 {@link #applyHitResult} 的区别在于不调用 {@code consumePendingHitResult()}，
     * 因为 onPartHit 已在内部消费。
     *
     * @param i      SoA 索引
     * @param proj   投射物实例
     * @param result 已消费的命中结果（来自 onPartHit 返回值）
     * @param penKey 穿透密钥（可为 null）
     * @return true 表示投射物应销毁
     */
    private boolean applyAfterHitResult(int i, BallisticProjectile proj, @Nullable BallisticProjectile.AfterHitResult result,
                                         Vec3 hitPoint, Vec3 hitNormal, PenetrationKey penKey) {
        if (result == null) return false;
        broadcastHitSync(i, hitPoint, hitNormal, null, result);
        if (result.destroyed()) {
            proj.markHit();
            alive[i] = false;
            projectileObjIds.remove(objId[i]);
            // 有战斗部 → 动能判定已完成，在命中点入队起爆请求
            enqueueWarheadDetonation(proj, hitPoint);
            return true;
        }
        velX[i] = result.newVelocity().x;
        velY[i] = result.newVelocity().y;
        velZ[i] = result.newVelocity().z;
        if (penKey != null) {
            penetratedKeys.computeIfAbsent(objId[i], k -> new HashSet<>()).add(penKey);
        }
        return false;
    }

    /**
     * 通过 consumePendingHitResult() 消费后应用命中结果。
     *
     * @see #applyAfterHitResult
     */
    private boolean applyHitResult(int i, BallisticProjectile proj, Vec3 hitPoint, Vec3 hitNormal, boolean isArmorHit, PenetrationKey penKey) {
        return applyAfterHitResult(i, proj, proj.consumePendingHitResult(), hitPoint, hitNormal, penKey);
    }

    /**
     * 处理实体命中。委托 {@link BallisticProjectile#onEntityHit} 统一管线。
     * <p>
     * 同步路径（决议到非实体 BFHurtTarget）：onEntityHit 返回即时结果，直接 apply。
     * 异步路径（Entity / 非协议实体）：onEntityHit 返回 null，Manager 保存穿透密钥以待后续帧消费。
     *
     * @return true 表示投射物已停止或被标记为暂停（hitPending）
     */
    private boolean handleEntityHit(int i, BallisticProjectile projectile, Entity entity,
                                    Vec3 hitVelocity, Vec3 hitPoint, Vec3 hitNormal,
                                    PenetrationKey penKey) {
        BallisticProjectile.AfterHitResult result = projectile.onEntityHit(level, entity,
                hitVelocity, hitPoint, hitNormal);

        if (result == null) {
            if (!projectile.isHitPending()) return false;
            // 异步结算从实际接触点恢复，避免越过本物理步中尚未遍历的掩体。
            posX[i] = (float) hitPoint.x;
            posY[i] = (float) hitPoint.y;
            posZ[i] = (float) hitPoint.z;
            if (penKey != null) pendingPenKeys.put(objId[i], penKey);
            return true;
        }

        // 同步路径（决议到非实体 BFHurtTarget）：直接应用结果
        return applyAfterHitResult(i, projectile, result, hitPoint, hitNormal, penKey);
    }

    /**
     * 入队命中同步数据（物理线程），等待主线程批量广播。
     * <p>
     * 命中事件写入 {@link #pendingHitSyncs} 队列，主线程在 {@link #flushPendingHitSyncs()} 批量发包。
     * <p>
     * <b>调用线程：</b>物理线程（{@link #updateProjectiles} 内部广播方法）。
     * <p>
     * <b>参数语义：</b>
     * <ul>
     *   <li>地形命中：{@code hitBlockPos} 非 null，客户端收到后查方块播原生粒子/音效</li>
     *   <li>SubPart / Entity 命中：{@code hitBlockPos} 为 null，特效由各自自理包负责，命中包仅做弹道状态同步</li>
     * </ul>
     *
     * @param objId       投射物 DestroyableObject ID
     * @param hitPoint    命中点世界坐标
     * @param hitNormal   命中面法线
     * @param destroyed   投射物是否已销毁
     * @param newVelocity 穿透后剩余速度（destroyed=true 时可为 null）
     * @param hitBlockPos 地形命中时为被命中方块位置，客户端据此查方块播特效；非地形命中为 null
     */
    public void enqueueHitSync(int objId, Vec3 hitPoint, Vec3 hitNormal,
                               boolean destroyed, @Nullable Vector3f newVelocity, @Nullable BlockPos hitBlockPos) {
        BallisticProjectile projectile = !destroyed && getProjectile(objId) instanceof BallisticProjectile p ? p : null;
        pendingHitSyncs.add(new PendingHitSync(objId, hitPoint, hitNormal, destroyed, newVelocity, hitBlockPos,
                projectile == null ? 0 : projectile.getRemainingStableDistance(),
                projectile == null ? 0 : projectile.getCoveredDistance(), 0));
    }

    /**
     * 物理线程按 AfterHitResult 将命中同步写入待发送队列。
     * <p>
     * SubPart/Entity 命中路径专用——参数 {@code hitBlockPos} 始终为 null，
     * 因为此类命中的特效由 SubPart/Entity 自理包负责，命中包仅做弹道状态同步。
     *
     * @param i 投射物在状态数组中的有效下标
     * @param hitPoint 命中点世界坐标，单位为格
     * @param hitNormal 命中面法线
     * @param hitBlockPos 非地形接触时为 null
     * @param result 命中后的弹丸状态，null 按销毁处理
     */
    private void broadcastHitSync(int i, Vec3 hitPoint, Vec3 hitNormal, @Nullable BlockPos hitBlockPos, @Nullable BallisticProjectile.AfterHitResult result) {
        boolean destroyed = result == null || result.destroyed();
        Vector3f newVel = destroyed ? new Vector3f() : result.newVelocity();
        enqueueHitSync(objId[i], hitPoint, hitNormal, destroyed, newVel, hitBlockPos);
    }

    /**
     * 物理线程将地形命中同步写入待发送队列。
     *
     * @param i 投射物在状态数组中的有效下标
     * @param hitPoint 命中点世界坐标，单位为格
     * @param hitBlockPos 被命中的方块位置，客户端据此查方块播特效；null 用于无方块信息场景（如 null owner）
     */
    private void broadcastTerrainHit(int i, Vec3 hitPoint, @Nullable BlockPos hitBlockPos) {
        enqueueHitSync(objId[i], hitPoint, new Vec3(0, 1, 0), true, null, hitBlockPos);
    }

    /**
     * 同步某个质点投射物的状态（客户端从网络包接收后调用）。
     *
     * @param targetObjId 目标对象 ID
     * @param pos         位置
     * @param vel         速度
     * @param life        剩余寿命
     * @param stability   有符号稳定距离，mm
     * @param covered     已结算的前方装甲路程，mm
     */
    public void syncProjectileState(int targetObjId, Vector3f pos, Vector3f vel, int life, float stability, float covered) {
        for (int i = 0; i < count; i++) {
            if (targetObjId == objId[i]) {
                posX[i] = pos.x;
                posY[i] = pos.y;
                posZ[i] = pos.z;
                velX[i] = vel.x;
                velY[i] = vel.y;
                velZ[i] = vel.z;
                lifetime[i] = life;
                if (getProjectile(targetObjId) instanceof BallisticProjectile projectile) {
                    projectile.setRemainingStableDistance(stability);
                    projectile.setCoveredDistance(covered);
                }
                return;
            }
        }
    }

    /**
     * 写入某个投射物的制导目标点（物理线程）。
     * <p>
     * 目标由发射方的武器控制器通过 {@code LauncherSubsystem} 每物理步推送；
     * {@code NaN} 表示无目标（制导弹本步交回纯弹道）。
     *
     * @param targetObjId 目标对象 ID
     * @param x           目标点世界坐标 X（无目标传 {@link Float#NaN}）
     * @param y           目标点世界坐标 Y
     * @param z           目标点世界坐标 Z
     * @return 仅找到可接收发射器更新的指令弹时为真
     */
    public boolean setGuidanceTarget(int targetObjId, float x, float y, float z) {
        for (int i = 0; i < count; i++) {
            if (objId[i] == targetObjId) {
                if (typeCache[typeIndex[i]].getSeeker() != BallisticProjectileType.Seeker.COMMAND) return false;
                targetX[i] = x;
                targetY[i] = y;
                targetZ[i] = z;
                return true;
            }
        }
        return false;
    }

    /**
     * 冲刷"服务端权威"投射物的位姿快照（主线程）。
     * <p>
     * 广播对象是客户端无法自行复现运动的制导弹
     * （{@link BallisticProjectileType#hasGuidance()}）：客户端复现制导必然静默漂移
     * （PN 依赖视线角速度历史，导引头还有视场/丢锁状态）。
     * <p>
     * 打包为 {@link ProjectilesGuidedStatePayload} 广播，客户端据此覆盖本地 SoA，
     * 服务端与客户端之间不施加任何本地逻辑。
     * <p>
     * 其余弹种不进入本集合，客户端行为不受影响。
     * <p>
     * <b>调用线程：</b>仅主线程（{@link #postTick()}，在战斗部起爆之后、
     * {@link #postTickAndSync()} 之前）。
     */
    private void flushAuthoritativeState() {
        if (level.isClientSide()) return;
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (count == 0) return;

        BallisticProjectileType[] types = this.typeCache;
        List<ProjectilesGuidedStatePayload.StateEntry> entries = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (!alive[i]) continue;
            BallisticProjectileType type = types[typeIndex[i]];
            if (!type.hasGuidance()) continue;
            entries.add(new ProjectilesGuidedStatePayload.StateEntry(
                    objId[i],
                    posX[i], posY[i], posZ[i],
                    velX[i], velY[i], velZ[i],
                    lifetime[i], remainingStableDistance[i],
                    getProjectile(objId[i]) instanceof BallisticProjectile p ? p.getCoveredDistance() : 0));
        }
        if (entries.isEmpty()) return;

        ProjectilesGuidedStatePayload.broadcast(serverLevel, entries);
    }

    /**
     * 射线与轴对齐包围盒求交（slab法），返回命中参数t和面法线。
     * <p>
     * 对每个轴分别计算进入/离开参数t0/t1，取最大进入t和最小离开t。
     * 若进入t ≤ 离开t则命中，命中面为进入t最大的轴对应的面。
     *
     * @param origin 射线起点（世界坐标）
     * @param rdx    射线方向X分量（非归一化）
     * @param rdy    射线方向Y分量
     * @param rdz    射线方向Z分量
     * @param minX   包围盒最小X
     * @param minY   包围盒最小Y
     * @param minZ   包围盒最小Z
     * @param maxX   包围盒最大X
     * @param maxY   包围盒最大Y
     * @param maxZ   包围盒最大Z
     * @return float[]{t, nx, ny, nz}，t为命中参数，法线指向射线来源侧；未命中返回null
     */
    @Nullable
    private static float[] rayAabbIntersect(Vector3f origin, float rdx, float rdy, float rdz,
                                            float minX, float minY, float minZ,
                                            float maxX, float maxY, float maxZ) {
        float tEnter = 0f;
        float tExit = 1f;
        int normalAxis = -1;
        float normalSign = 0;

        // X轴
        if (rdx != 0) {
            float invD = 1.0f / rdx;
            float t0 = (minX - origin.x) * invD;
            float t1 = (maxX - origin.x) * invD;
            if (t0 > t1) { float tmp = t0; t0 = t1; t1 = tmp; }
            if (t0 > tEnter) { tEnter = t0; normalAxis = 0; normalSign = (rdx > 0) ? -1 : 1; }
            if (t1 < tExit) tExit = t1;
        } else if (origin.x < minX || origin.x > maxX) {
            return null; // 射线平行于X轴且原点在slab外
        }

        // Y轴
        if (rdy != 0) {
            float invD = 1.0f / rdy;
            float t0 = (minY - origin.y) * invD;
            float t1 = (maxY - origin.y) * invD;
            if (t0 > t1) { float tmp = t0; t0 = t1; t1 = tmp; }
            if (t0 > tEnter) { tEnter = t0; normalAxis = 1; normalSign = (rdy > 0) ? -1 : 1; }
            if (t1 < tExit) tExit = t1;
        } else if (origin.y < minY || origin.y > maxY) {
            return null;
        }

        // Z轴
        if (rdz != 0) {
            float invD = 1.0f / rdz;
            float t0 = (minZ - origin.z) * invD;
            float t1 = (maxZ - origin.z) * invD;
            if (t0 > t1) { float tmp = t0; t0 = t1; t1 = tmp; }
            if (t0 > tEnter) { tEnter = t0; normalAxis = 2; normalSign = (rdz > 0) ? -1 : 1; }
            if (t1 < tExit) tExit = t1;
        } else if (origin.z < minZ || origin.z > maxZ) {
            return null;
        }

        if (tEnter > tExit) return null; // 未命中

        float nx = 0, ny = 0, nz = 0;
        switch (normalAxis) {
            case 0: nx = normalSign; break;
            case 1: ny = normalSign; break;
            case 2: nz = normalSign; break;
        }
        return new float[]{tEnter, nx, ny, nz};
    }

    /**
     * DDA体素遍历产生的单一方块命中条目，携带沿射线的hitFraction和面法线。
     *
     * @param hitFraction 沿全射线(rayFrom→rayTo)的参数t值 [0, 1]，由射线-方块包围盒精确求交得出
     * @param blockPos    命中的方块世界坐标
     * @param hitNormal   该方块命中面的法线（JME），方向指向射线来源侧，
     *                    由射线-包围盒slab求交直接得出
     */
    private record BlockHitEntry(float hitFraction, BlockPos blockPos, Vector3f hitNormal) {}

    /**
     * 物理线程缓冲的命中同步数据，等待主线程批量广播。
     * <p>
     * 物理线程将记录写入 {@link #pendingHitSyncs}，由主线程 {@link #flushPendingHitSyncs()}
     * 统一转换为 {@link ProjectilesHitPayload.HitEntry} 并批量发送。
     *
     * @param objId       投射物 DestroyableObject ID
     * @param hitPoint    命中点世界坐标（MC Vec3，不可变值类型）
     * @param hitNormal   命中面法线（MC Vec3，不可变值类型）
     * @param destroyed   投射物是否已销毁
     * @param newVelocity 穿透后剩余速度（destroyed=true 时为 null）
     * @param hitBlockPos 地形命中时为对应方块位置，非地形命中为 null
     * @param stability   有符号稳定距离，mm
     * @param covered     已结算的前方装甲路程，mm
     * @param travel      地形入口至本段终点的射线路程，m
     */
    private record PendingHitSync(
            int objId,
            Vec3 hitPoint,
            Vec3 hitNormal,
            boolean destroyed,
            @Nullable Vector3f newVelocity,
            @Nullable BlockPos hitBlockPos, float stability, float covered, float travel
    ) {}

    /**
     * 物理线程捕获的战斗部起爆请求，等待主线程冲刷执行。
     * <p>
     * 固化"命中点 + 战斗部列表 + 归属"三项：归属是命中那一发弹丸的 owner（射手），
     * 随请求跨到主线程，成为起爆爆炸的 causing entity；起爆种子仍由主线程生成
     * （种子必须与起爆包一致，由 {@code ExplosionManager} 负责同步）。
     *
     * @param hitPoint     实测命中点（世界坐标，MC Vec3，不可变值类型）
     * @param warheads     该弹种的战斗部效果列表（内容包加载后只读，可安全跨线程共享）
     * @param owner        命中弹丸的归属者（射手 / 操作者），{@code null} = 无归属
     * @param source       触发本次起爆的投射物，填进 {@code EffectContext#sourceObject}，
     *                     并由它提供 {@code directEntity}
     */
    private record PendingDetonation(
            Vec3 hitPoint,
            List<WorldEffect> warheads,
            @Nullable Entity owner,
            BallisticProjectile source
    ) {}

    /**
     * 物理线程/主线程捕获的"飞行中被击毁"诱爆合成请求。
     * <p>
     * 只固化"摧毁位置 + 战斗部列表 + 归属"三项，主线程冲刷时按各战斗部的
     * {@link ExplosionWorldEffect#cookoff()} 合成并起爆；起爆种子在主线程生成。
     * <p>
     * 归属取<b>打爆这发弹的那一击</b>的 causing entity（{@code BFDamageContext#source}），
     * 不是被打爆的这发弹自己的 owner：飞行中的弹药被敌方打掉时，殉爆属于打它的人。
     *
     * @param origin   被摧毁时最后一次命中的命中点（世界坐标，MC Vec3，不可变值类型）
     * @param warheads 该弹种的战斗部效果列表（内容包加载后只读，可安全跨线程共享）
     * @param attacker 打爆本弹的那一击的归属者，{@code null} = 无归属
     */
    private record PendingCookoff(
            Vec3 origin,
            List<WorldEffect> warheads,
            @Nullable Entity attacker
    ) {}

    /**
     * 使用3D DDA（Amanatides-Woo）体素遍历 + 方块包围盒精确求交，获取射线在指定
     * PhysicsChunkSection内经过的所有有效方块的命中信息。
     * <p>
     * 解决JME Bullet rayTest对同一刚体仅返回最近命中点的问题：
     * PhysicsChunkSection内部是CompoundCollisionShape（多子形状，且经过贪心合并优化），
     * 但rayTest按碰撞体粒度报告，高速投射物在一帧内穿过section内多个方块时，
     * 只会检测到最近的那个。本方法通过纯数学的体素遍历解决此问题，
     * 并利用方块真实的VoxelShape包围盒做精确射线-AABB求交（而非用1×1×1立方体近似），
     * 支持半砖、楼梯、栅栏等非完整碰撞体积方块。
     * <p>
     * 算法步骤：
     * <ol>
     *   <li>用slab法裁剪射线到section的AABB范围（16×16×16），得到进入/离开参数tMin/tMax</li>
     *   <li>在裁剪后的区间内执行Amanatides-Woo 3D DDA遍历</li>
     *   <li>对每个有效方块，获取其VoxelShape的包围盒列表，逐一做射线-AABB slab求交</li>
     *   <li>仅当射线实际命中包围盒时才记录该方块，携带精确的命中t值和面法线</li>
     * </ol>
     * <p>
     * 性能：section最大尺寸16×16×16，单条射线最多遍历~48个网格步；
     * VoxelShape→AABB列表有静态缓存，且大部方块仅1个AABB，开销可忽略。
     *
     * @param rayFrom 射线起点（世界坐标，JME）
     * @param rayTo   射线终点（世界坐标，JME）
     * @param terrain 目标地形section
     * @return 射线在section内实际命中的有效方块列表（按命中顺序，含精确hitFraction和面法线）
     */
    private static List<BlockHitEntry> walkBlocksAlongRay(Vector3f rayFrom, Vector3f rayTo, PhysicsChunkSection terrain) {
        List<BlockHitEntry> blocks = new ArrayList<>();

        SectionPos sectionPos = terrain.getSectionPos();
        // section的世界坐标范围（方块坐标：min ~ min+15，浮点边界用于裁剪：min ~ min+16）
        int secMinX = sectionPos.x() * 16;
        int secMinY = sectionPos.y() * 16;
        int secMinZ = sectionPos.z() * 16;
        float secMaxX = secMinX + 16.0f;
        float secMaxY = secMinY + 16.0f;
        float secMaxZ = secMinZ + 16.0f;

        float dx = rayTo.x - rayFrom.x;
        float dy = rayTo.y - rayFrom.y;
        float dz = rayTo.z - rayFrom.z;

        // slab法裁剪射线到section AABB，计算进入/离开的t参数
        float tMin = 0f;
        float tMax = 1f;

        // X轴裁剪
        if (dx != 0) {
            float t1 = (secMinX - rayFrom.x) / dx;
            float t2 = (secMaxX - rayFrom.x) / dx;
            if (t1 > t2) { float tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
        } else if (rayFrom.x < secMinX || rayFrom.x >= secMaxX) {
            return blocks; // 射线平行于X轴且不在section范围内
        }

        // Y轴裁剪
        if (dy != 0) {
            float t1 = (secMinY - rayFrom.y) / dy;
            float t2 = (secMaxY - rayFrom.y) / dy;
            if (t1 > t2) { float tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
        } else if (rayFrom.y < secMinY || rayFrom.y >= secMaxY) {
            return blocks;
        }

        // Z轴裁剪
        if (dz != 0) {
            float t1 = (secMinZ - rayFrom.z) / dz;
            float t2 = (secMaxZ - rayFrom.z) / dz;
            if (t1 > t2) { float tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
        } else if (rayFrom.z < secMinZ || rayFrom.z >= secMaxZ) {
            return blocks;
        }

        if (tMin > tMax) return blocks; // 射线与section不相交

        // 裁剪后的射线起点和终点
        float startX = rayFrom.x + dx * tMin;
        float startY = rayFrom.y + dy * tMin;
        float startZ = rayFrom.z + dz * tMin;
        float endX = rayFrom.x + dx * tMax;
        float endY = rayFrom.y + dy * tMax;
        float endZ = rayFrom.z + dz * tMax;

        // DDA起始体素
        int curX = (int) Math.floor(startX);
        int curY = (int) Math.floor(startY);
        int curZ = (int) Math.floor(startZ);

        // DDA终点体素
        int endXi = (int) Math.floor(endX);
        int endYi = (int) Math.floor(endY);
        int endZi = (int) Math.floor(endZ);

        // 步进方向
        int stepX = (dx > 0) ? 1 : (dx < 0 ? -1 : 0);
        int stepY = (dy > 0) ? 1 : (dy < 0 ? -1 : 0);
        int stepZ = (dz > 0) ? 1 : (dz < 0 ? -1 : 0);

        // tDelta：跨一个体素所需的参数步长
        float tDeltaX = (dx != 0) ? Math.abs(1.0f / dx) : Float.MAX_VALUE;
        float tDeltaY = (dy != 0) ? Math.abs(1.0f / dy) : Float.MAX_VALUE;
        float tDeltaZ = (dz != 0) ? Math.abs(1.0f / dz) : Float.MAX_VALUE;

        // tMax：到达下一个体素边界的参数值（相对于裁剪起点startX）
        float tMaxX = (dx != 0) ? ((stepX > 0 ? (curX + 1) : curX) - startX) / dx : Float.MAX_VALUE;
        float tMaxY = (dy != 0) ? ((stepY > 0 ? (curY + 1) : curY) - startY) / dy : Float.MAX_VALUE;
        float tMaxZ = (dz != 0) ? ((stepZ > 0 ? (curZ + 1) : curZ) - startZ) / dz : Float.MAX_VALUE;

        // Amanatides-Woo 3D DDA主循环，利用方块包围盒做精确射线求交
        int maxSteps = 48; // 16+16+16 最坏情况
        for (int step = 0; step < maxSteps; step++) {
            BlockPos bp = new BlockPos(curX, curY, curZ);
            boolean isLast = (curX == endXi && curY == endYi && curZ == endZi);

            // 获取方块快照，检查有效性
            SectionSnapshot.BlockSnapshot snap = terrain.getBlockSnapshot(bp);
            if (snap != null && !terrain.isRemoved(bp)) {
                BlockState state = snap.getState();
                // 从Spark-Core缓存获取该方块的碰撞包围盒列表（构建时已预缓存）
                List<AABB> aabbs = terrain.getPhysicsLevel().getBlockShapeManager().getBlockAabbs(state);

                float closestT = Float.MAX_VALUE;
                Vector3f closestNormal = null;

                // 遍历方块的所有包围盒子形状，做精确射线求交
                for (AABB aabb : aabbs) {
                    float[] result = rayAabbIntersect(rayFrom, dx, dy, dz,
                            bp.getX() + (float) aabb.minX,
                            bp.getY() + (float) aabb.minY,
                            bp.getZ() + (float) aabb.minZ,
                            bp.getX() + (float) aabb.maxX,
                            bp.getY() + (float) aabb.maxY,
                            bp.getZ() + (float) aabb.maxZ);
                    if (result != null && result[0] < closestT) {
                        closestT = result[0];
                        closestNormal = new Vector3f(result[1], result[2], result[3]);
                    }
                }

                if (closestNormal != null) {
                    // 射线实际命中该方块的碰撞体积，使用精确的命中参数和法线
                    blocks.add(new BlockHitEntry(closestT, bp, closestNormal));
                }
                // 若射线未命中实际碰撞体积（如穿过楼梯的空隙），则跳过该方块
            }

            // 到达终点体素则停止
            if (isLast) break;

            // 选择tMax最小的轴步进，并记录步进前的minT作为下一体素的进入t
            float minT;
            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) {
                    minT = tMaxX;
                    curX += stepX;
                    tMaxX += tDeltaX;
                } else {
                    minT = tMaxZ;
                    curZ += stepZ;
                    tMaxZ += tDeltaZ;
                }
            } else {
                if (tMaxY < tMaxZ) {
                    minT = tMaxY;
                    curY += stepY;
                    tMaxY += tDeltaY;
                } else {
                    minT = tMaxZ;
                    curZ += stepZ;
                    tMaxZ += tDeltaZ;
                }
            }
        }

        return blocks;
    }

    /**
     * 统一命中条目。收集阶段由命中查询的非地形结果或 DDA 地形遍历展开产生，
     * 按 hitFraction 排序后统一逐条处理。
     * <p>
     * 字段是 {@link PhysicsRayTestResult} 与
     * {@code PhysicsSweepTestResult} 的归一化结果——两者逐项对应（碰撞对象、命中比例、
     * 命中法线、三角面索引），因此命中分派、穿透去重与 {@code subPart.getHitBox(...)}
     * 都不需要区分查询来源。两个结果类都只有私有构造器、由原生代码实例化，
     * 所以这里只保存字段，不保存结果对象本身。
     * <p>
     * 当射线起点在地形内部时，命中查询检测不到地形命中，此时由 DDA 遍历直接构造
     * HitEntry，三角面索引取 -1。
     *
     * @param hitFraction   沿全射线(rayFrom→rayTo)的参数t值 [0, 1]
     * @param triangleIndex 三角面 / 子形状索引（凸体未定义，约定 -1）
     * @param owner         碰撞体所有者（PhysicsChunkSection / SubPart / Entity / ProjectileHitBox）
     * @param blockPos      地形方块位置（仅地形命中非null）
     * @param terrain       地形section引用（仅地形命中非null）
     * @param hitPoint      命中点世界坐标（MC Vec3）
     * @param hitNormal     命中法线（MC Vec3）
     * @param penKey        穿透去重密钥（可为null）
     */
    private record HitEntry(
            float hitFraction,
            int triangleIndex,
            Object owner,
            @Nullable BlockPos blockPos,
            @Nullable PhysicsChunkSection terrain,
            Vec3 hitPoint,
            Vec3 hitNormal,
            @Nullable PenetrationKey penKey
    ) {}

    /**
     * O(1) swap-with-last 移除（联动交换 Entity 数组，清理穿透记录）。
     * <p>
     * <b>代理实体清理延迟到主线程：</b>物理线程不可调用 {@link MMProjectileEntity#markOrphaned()}，
     * 否则 {@code entity.remove()} 会修改 {@code ChunkMap.entityMap}，
     * 与主线程 {@code ChunkMap.tick()} 中的 {@code entityMap.values()} 遍历产生并发修改。
     * 服务端物理线程或客户端主线程将实体引用写入 {@link #orphanedEntities}，
     * 由 {@link #postTick()} 在主线程统一清理。
     *
     * @param index 待清理条目在状态数组中的有效下标
     */
    private void swapRemove(int index) {
        // ★ 物理线程安全：延迟 Entity 清理到主线程，避免修改 ChunkMap.entityMap
        if (entities[index] != null) {
            orphanedEntities.add(entities[index]);
            entities[index] = null;
        }
        // 清理穿透记录
        penetratedKeys.remove(objId[index]);
        pendingPenKeys.remove(objId[index]);
        int last = count - 1;
        if (index != last) {
            posX[index] = posX[last];
            posY[index] = posY[last];
            posZ[index] = posZ[last];
            velX[index] = velX[last];
            velY[index] = velY[last];
            velZ[index] = velZ[last];
            lifetime[index] = lifetime[last];
            typeIndex[index] = typeIndex[last];
            objId[index] = objId[last];
            alive[index] = alive[last];
            skipExtrapolate[index] = skipExtrapolate[last];
            deadRetained[index] = deadRetained[last];
            remainingStableDistance[index] = remainingStableDistance[last];
            targetX[index] = targetX[last];
            targetY[index] = targetY[last];
            targetZ[index] = targetZ[last];
            burnTime[index] = burnTime[last];
            needsEntityRecreate[index] = needsEntityRecreate[last];
            prevPosX[index] = prevPosX[last];
            prevPosY[index] = prevPosY[last];
            prevPosZ[index] = prevPosZ[last];
            stepAdvanced[index] = stepAdvanced[last];
            // ★ entities 数组交换：将 last 位置的引用搬到 index 位置
            //    注意：last 位置的 entity 可能已在上一次 swapRemove 中被标记为待清理
            //    但尚未被主线程处理，此时将其转移到 index 位置继续等待即可
            entities[index] = entities[last];
        }
        count--;
    }

    /**
     * ×2 动态扩容（联动扩容 Entity 数组）
     */
    private void ensureCapacity(int required) {
        if (required <= capacity) return;
        int newCap = Math.max(required, capacity * 2);
        posX = Arrays.copyOf(posX, newCap);
        posY = Arrays.copyOf(posY, newCap);
        posZ = Arrays.copyOf(posZ, newCap);
        velX = Arrays.copyOf(velX, newCap);
        velY = Arrays.copyOf(velY, newCap);
        velZ = Arrays.copyOf(velZ, newCap);
        lifetime = Arrays.copyOf(lifetime, newCap);
        typeIndex = Arrays.copyOf(typeIndex, newCap);
        objId = Arrays.copyOf(objId, newCap);
        alive = Arrays.copyOf(alive, newCap);
        skipExtrapolate = Arrays.copyOf(skipExtrapolate, newCap);
        deadRetained = Arrays.copyOf(deadRetained, newCap);
        remainingStableDistance = Arrays.copyOf(remainingStableDistance, newCap);
        targetX = Arrays.copyOf(targetX, newCap);
        targetY = Arrays.copyOf(targetY, newCap);
        targetZ = Arrays.copyOf(targetZ, newCap);
        burnTime = Arrays.copyOf(burnTime, newCap);
        needsEntityRecreate = Arrays.copyOf(needsEntityRecreate, newCap);
        entities = Arrays.copyOf(entities, newCap);
        prevPosX = Arrays.copyOf(prevPosX, newCap);
        prevPosY = Arrays.copyOf(prevPosY, newCap);
        prevPosZ = Arrays.copyOf(prevPosZ, newCap);
        stepAdvanced = Arrays.copyOf(stepAdvanced, newCap);
        capacity = newCap;
    }
}
