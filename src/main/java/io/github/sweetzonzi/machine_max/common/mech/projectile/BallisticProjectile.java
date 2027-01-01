package io.github.sweetzonzi.machine_max.common.mech.projectile;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.api.ParticleEffects;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.terrain.voxel.PhysicsTerrainVoxels;
import cn.solarmoon.spark_core.particle.common.IParticleAnchor;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.physics.platform.PlatformFrame;
import cn.solarmoon.spark_core.physics.platform.PlatformSection;
import cn.solarmoon.spark_core.physics.platform.PlatformSurface;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyQuaternion;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.ballistics_framework.api.ArmorLevel;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageHandler;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolveResult;
import io.github.sweetzonzi.ballistics_framework.api.BFHurtTarget;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.entity.MMProjectileEntity;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ExternalPenetration;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.ExplosionWorldEffect;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.effect.WorldEffect;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType.VulnerabilityProperties;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TrajectoryStep;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveProfile;
import io.github.sweetzonzi.voxel_carve.api.VoxelRaySlice;
import io.github.sweetzonzi.voxel_carve.api.VoxelSurfaceStyle;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionInstance;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.DamageUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.KnockbackUtil;
import io.github.sweetzonzi.machine_max.util.NonFiniteDiagnostics;
import lombok.Getter;
import lombok.Setter;
import net.minecraft.core.BlockPos;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 弹道投射物（JSON {@code "type": "ballistic"}）。
 * <p>
 * 适用于小口径穿甲弹、APFSDS 长杆弹、榴弹等按弹道飞行的实体弹丸。
 * 没有 JME 物理刚体，不受 Bullet 管理，运动由 {@link ProjectileManager} 的 SoA 批量积分驱动。
 * <p>
 * 继承 {@link DestroyableObject} 以复用其生命周期管理（自动注册/注销于
 * {@link ObjectManager#levelDestroyableObjects}），但覆写了所有摧毁倒计时相关方法
 * （投射物命中即消失，无需倒计时）。
 * <p>
 * 本类同时承担"伤害发起方"与"伤害目标"两个角色：
 * <ul>
 *   <li>发起方——实现 {@link BFDamageHandler}，把穿甲判定后的命中行为
 *       （击穿/跳弹/停止）封装为 {@link AfterHitResult}，由 {@link ProjectileManager}
 *       消费后执行 SoA 操作；</li>
 *   <li>目标——作为 {@link BFHurtTarget}，护甲等效厚度与结构血量由内容包的
 *       {@code vulnerability} 块定义：命中走精确 RHA 比较，打穿后按耐久累加伤害，
 *       耐久归零即损毁；未配置该块的弹种不可被击毁。</li>
 * </ul>
 * <p>
 * 作为 {@link IParticleAnchor}，本类还是飞行段尾迹粒子的位姿提供者：客户端为
 * {@code visual.trail_particles} 的每个条目起一个发射器并绑定到本弹，引擎每 tick 轮询本类的
 * {@link #getLocatorTransform} 取实时位姿；弹丸消失时由 {@link #destroy()} 停掉这些发射器。
 * <p>
 * 碰撞检测在 {@link ProjectileManager#updateProjectiles} 中通过 JME rayTest 完成。
 * <p>
 * 速度-伤害模型采用幂函数（德马尔式）：
 * <pre>
 * effective = base × (currentSpeed / baseVelocity)^coefficient
 * </pre>
 * 系数为 0 时退化为常数值（与速度无关）。
 */
public class BallisticProjectile extends DestroyableObject
        implements BFDamageHandler, IAnimatable<BallisticProjectile>, IParticleAnchor {

    // ==================== 命中结果 ====================

    /**
     * 一次命中的最终结果。
     * <p>
     * 由 {@link BFDamageHandler} 回调写入，{@link ProjectileManager} 消费。
     *
     * @param destroyed   投射物是否应销毁
     * @param newVelocity 若未销毁，命中后的新速度矢量（JME）
     */
    public record AfterHitResult(boolean destroyed, Vector3f newVelocity) {
        /** 销毁 */
        public static final AfterHitResult DESTROYED = new AfterHitResult(true, Vector3f.ZERO);

        /** 穿过后以指定保留率继续飞行 */
        public static AfterHitResult passThrough(float speedRetention, Vector3f currentVelocity) {
            if (!Float.isFinite(speedRetention) || speedRetention <= 0f) return DESTROYED;
            return continuing(new Vector3f(currentVelocity).multLocal(speedRetention));
        }

        /** 跳弹：按法线反射后乘以速率保留率 */
        public static AfterHitResult ricochet(float retention, Vector3f velocity, Vector3f normal) {
            Vector3f reflected = new Vector3f(velocity);
            float dot = reflected.dot(normal);
            Vector3f correction = new Vector3f(normal).multLocal(2 * dot);
            reflected.subtractLocal(correction);
            reflected.multLocal(retention);
            return continuing(reflected);
        }

        private static AfterHitResult continuing(Vector3f velocity) {
            return NonFiniteDiagnostics.finite(velocity) ? new AfterHitResult(false, velocity) : DESTROYED;
        }
    }

    // ==================== 状态 ====================

    private final BallisticProjectileType projectileType;

    // 物理线程跟踪，主线程也可在销毁时释放实例。最近有效点由本弹的 SoA 三列随行保存。
    @Nullable private volatile Target trackedTarget;
    @Nullable private Vec3 initialTarget;
    private long committedBatch;
    // 本弹是否曾向固定点接近，留给引信判定使用。接近记录不影响导引头取点。
    private boolean approachedPoint;

    /**
     * 物理线程在出膛时接收主线程已确认的本发分配。固定点无活动引用。
     * @param target 本弹独立跟踪的实例，固定点或空瞄时为空
     * @param point 本发初始世界点，空瞄时为空
     * @param batch 扣弹时已经发布的批次号
     */
    public void bindIdealSeeker(@Nullable Target target, @Nullable Vec3 point, long batch) {
        trackedTarget = point == null ? null : target;
        initialTarget = point;
        committedBatch = batch;
        approachedPoint = false;
    }

    /**
     * 物理线程在本弹积分前更新当前行。失锁时释放实例并沿用最后有效点。
     * 飞过固定点后继续提供同一坐标，允许制导律指挥回转。
     * @param manager 本世界投射物管理器
     * @param i 本次遍历的行号，不跨步保存
     * @param sample 本批共用的临时输出
     */
    void updateIdealSeeker(ProjectileManager manager, int i, TargetSample sample) {
        if (initialTarget != null) {
            manager.targetX[i] = (float) initialTarget.x;
            manager.targetY[i] = (float) initialTarget.y;
            manager.targetZ[i] = (float) initialTarget.z;
            initialTarget = null;
        }
        var active = trackedTarget;
        if (active != null) {
            if (sample.batch() == committedBatch) return;
            if (active.samplePhysics(sample)) {
                manager.targetX[i] = (float) sample.x;
                manager.targetY[i] = (float) sample.y;
                manager.targetZ[i] = (float) sample.z;
                return;
            }
            trackedTarget = null;
        }
        if (approachedPoint || Float.isNaN(manager.targetX[i])) return;
        double dx = manager.targetX[i] - manager.posX[i];
        double dy = manager.targetY[i] - manager.posY[i];
        double dz = manager.targetZ[i] - manager.posZ[i];
        approachedPoint = dx * manager.velX[i] + dy * manager.velY[i] + dz * manager.velZ[i] > 0;
    }

    private boolean armorSpall;

    /**
     * 物理线程在装甲背面生成破片时标记来源。内部射线没有对应的外壳入口，只参与弹道与伤害结算。
     */
    public void markArmorSpall() {
        armorSpall = true;
    }

    /**
     * 归属者（射手 / 操作者）：本弹命中与起爆的伤害归因都取自它，{@code null} = 无归属。
     * <p>
     * 只由服务端在发射时写入（{@code LauncherSubsystem#fireSingle} 从持有开火权的
     * {@code FireCommand} 取射手）；客户端经 spawn 包重建的投射物恒为 {@code null}——
     * 归属只参与服务端的伤害与记功，不参与两端一致的弹道表现。
     * <p>
     * 持有的是<b>实体引用</b>而不是 UUID：命中结算在物理线程、起爆冲刷在主线程，两处都不适合
     * 做 {@code level.getEntity(uuid)}（实体表不是线程安全的）；弹丸寿命只有数秒，引用的失效
     * 窗口远小于查表引入的线程风险。射手在弹丸飞行期间死亡或离线时，归属仍保留为那个实体——
     * 与原版箭矢口径一致。
     */
    @Getter
    @Nullable
    private final Entity owner;

    /**
     * 本弹在原版实体层的投影，由 {@link ProjectileManager#createProjectileEntity(int)} 创建后回填。
     * <p>
     * 只用于两件事：给伤害上下文提供 {@code directEntity}（原版箭矢的"直接载体"位置），
     * 以及把 {@link #owner} 同步给投影实体。投影可能尚未创建（主线程延迟生成）或已因区块卸载
     * 被回收，因此 {@link #getProxyEntity()} 每次读取都判活。
     */
    @Setter
    @Nullable
    private volatile MMProjectileEntity proxyEntity;

    /**
     * 是否已命中。
     * <p>
     * 写入方可能是物理线程（消费命中结果）或主线程（耐久归零），
     * 读取方在两端都有，因此用 volatile 保证可见性。
     */
    private volatile boolean hasHit = false;

    /** 是否正等待主线程返回命中结果（物理线程暂停其积分） */
    @Getter
    @Setter
    private volatile boolean hitPending = false;

    /** 待处理的命中结果（由 BFDamageHandler 回调写入，Manager 在物理线程消费） */
    @Getter
    @Setter
    @Nullable private AfterHitResult pendingHitResult;
    /** 主线程完成全部层与战斗部处理后发布，物理线程只消费最终结果。 */
    private volatile boolean asyncHitComplete;
    /** 物理线程持有，跨步保留实心区间末端。 */
    @Nullable private ProjectileSurfaceTrace surfaceTrace;
    // 常穿深弹的剩余额度独立于速度。物理线程和异步伤害回调在暂停边界交接。
    private volatile float staticPenetration;
    /** 未登记的单发计算使用本地值。登记后按对象 ID 验证槽位，交换压缩时重新定位。 */
    private float detachedStability;
    private int stabilitySlot = -1;
    /** 伤害回调随命中结果交给物理线程的视厚度，mm。 */
    private float pendingThickness;
    /** 离散装甲已结算、射线尚未走完的距离，mm。 */
    private float coveredDistance;

    // ========== IAnimatable 实现 ==========
    // 模型/动画控制器使用懒加载，确保构造完成后再初始化
    private AnimController animController;
    private ModelController modelController;
    private final Map<String, Object> variables = HashMap.newHashMap(1);

    /**
     * 缓存寿命副本，由 {@link ProjectileManager#tickAndPreTick()} 在调用 preTick() 前设置。
     * 避免 getLifetime() 在 preTick() → checkDestroyed() 链条中进行 O(n) 线性扫描。
     */
    int cachedLifetime = 0;

    /**
     * 运动学触发体——本弹在物理世界中的可探测体积。
     * <p>
     * 仅服务端、且仅对配置了 {@code vulnerability} 的弹种创建；销毁时摘除。
     */
    @Nullable
    private volatile ProjectileHitBox hitBox;

    /**
     * 尾迹发射器实例：本弹飞行期间绑定在自己身上的粒子发射器。
     * <p>
     * {@code null} = 本次飞行还没起过（{@link #preTick()} 见它为空才尝试一次）；空列表 =
     * 该弹种没配尾迹。只在客户端写入，服务端恒为 {@code null}——粒子是纯客户端表现，
     * 不进任何网络包。
     */
    @Nullable
    private List<UUID> trailEmitters;

    /**
     * 尾迹发射器轮询本锚点时用的定位器名。
     * <p>
     * 本弹只有一个跟随点（弹体原点），名字不影响取到的位姿，只用于引擎侧的日志与同弹多特效的区分。
     */
    private static final String TRAIL_LOCATOR = "trail";

    /**
     * 创建一个弹道投射物。
     * <p>
     * 服务端：注册到 {@link ObjectManager} 和 {@link ProjectileManager} 的 SoA 数组。
     * 客户端：仅创建实例等待服务端同步。
     *
     * @param level    维度
     * @param type     投射物类型定义
     * @param position 初始世界坐标（JME）
     * @param velocity 初始速度矢量（JME，单位 m/s）
     * @param owner    归属者（射手 / 操作者）；无归属时传 {@code null}
     */
    public BallisticProjectile(Level level, BallisticProjectileType type, Vector3f position, Vector3f velocity,
                               @Nullable Entity owner) {
        super(level);
        this.projectileType = type;
        this.staticPenetration = type.getBasePenetration();
        this.detachedStability = type.getStableDistance();
        this.owner = owner;
        setPosition(position);
        setLinearVelocity(velocity);
        Quaternion attitude = ProjectileManager.velocityAttitude(velocity.x, velocity.y, velocity.z);
        transform = new Transform(position, attitude);
        oldTransform = transform.clone();
        // 结构血量的容量来自内容包，而 DATA_DURABILITY_ID 自带 20 的默认值，
        // 与配置无关，因此必须在此显式写入一次初值
        setDurability(getMaxDurability());
        // 寿命缓存与 SoA 的初值在同一刻给出：本对象在主线程可见的第一时间可能还没被
        // ProjectileManager 的寿命递减遍历写过一次，此时读出 0 等于"已过期"，
        // 任何按寿命判定存活的路径都会把它当成该清理的对象
        cachedLifetime = getMaxLifetime();
    }

    /**
     * 本弹的实体投影；已因区块卸载或退场被回收时返回 {@code null}。
     */
    @Nullable
    public MMProjectileEntity getProxyEntity() {
        MMProjectileEntity entity = proxyEntity;
        return entity != null && !entity.isRemoved() ? entity : null;
    }

    /**
     * 投射物不参与呈现位姿的抖动缓冲。
     * <p>
     * 它的 {@code oldTransform}/{@code transform} 由 {@link ProjectileManager#postTick()} 每 tick
     * <b>整对重写</b>（位置取本地 SoA、旋转取速度姿态）：投射物在客户端是本地模拟的，不走「服务端
     * 20 Hz 发包 + 客户端插值」那条路，缓冲对它只有一个副作用——{@code oldTransform} 被写成延迟样本、
     * {@code transform} 被写成最新值，两者之间凭空多出两个 tick 的位移，弹道会因此抖一下。
     * <p>
     * 高速弹体也吃不消这份延迟：200 m/s 下两个 tick 是 20 m，曳光会明显落在命中点后面。
     */
    @Override
    protected boolean usesPresentationDelay() {
        return false;
    }

    /**
     * 将投射物注册到世界（两端的统一入口）。
     * <p>
     * {@link DestroyableObject#addToLevel()} → 注册到 {@link ObjectManager#levelDestroyableObjects}
     * → 注册到 {@link ProjectileManager} SoA 数组。
     * <p>
     * <b>服务端：</b>Entity 创建与网络广播已移至
     * {@link ProjectileManager#flushProjectileEntities()}（主线程 preTick），
     * 改由批量包 {@code ProjectilesSpawnPayload} 发送。<br>
     * <b>客户端：</b>直接播放开火音效。
     * <p>
     * <b>调用线程：</b>物理线程（由 {@link BallisticProjectileType#create} → addToLevel 链调用）。
     */
    @Override
    public void addToLevel() {
        super.addToLevel();
        ProjectileManager pm = ObjectManager.getOrCreateProjectileManager(level);
        pm.addProjectile(this);

        // 触发体只在服务端参与判定，客户端建出来的刚体位姿无人刷新、判定无人查询
        if (!level.isClientSide() && isInterceptable()) {
            ProjectileHitBox box = new ProjectileHitBox(this);
            this.hitBox = box;
            // 预登记触发体自身的密钥，让攻击弹从出膛起就忽略自己的触发体
            // （与 LauncherSubsystem 预登记发射器零件同一手法）。属主是 ProjectileHitBox、
            // 区域标识取默认实现的 null，因此密钥恒为 PenetrationKey(box, null)
            pm.markPenetrated(getId(), new PenetrationKey(box, null));
        }
    }

    /**
     * 本弹种是否可被拦截——即是否持有运动学触发体。
     * <p>
     * 判据只有一条：内容包是否配置了 {@code vulnerability}。触发体创建、HUD 与验证
     * 都走这个入口，避免"是否持有触发体"与"是否配了 vulnerability"两处判据漂移。
     *
     * @return true 表示本弹可被其他投射物或外部攻击命中
     */
    public boolean isInterceptable() {
        return projectileType.getVulnerability() != null;
    }

    /** @return 运动学触发体；未配置 {@code vulnerability} 的弹种与客户端为 null */
    @Nullable
    public ProjectileHitBox getHitBox() {
        return hitBox;
    }

    public BallisticProjectileType getProjectileType() {
        return projectileType;
    }

    public Vector3f getVelocity() {
        return getLinearVelocity();
    }

    public boolean isAlive() {
        return !isRemoved && !hasHit;
    }

    /**
     * 返回剩余存活 tick 数。
     * <p>
     * 寿命的权威来源是 {@link ProjectileManager} 的 SoA 数组，
     * {@link ProjectileManager#tickAndPreTick()} 在每 tick 将 SoA 中的寿命
     * 写入 {@link #cachedLifetime}，避免在此处进行 O(n) 线性扫描。
     */
    public int getLifetime() {
        return cachedLifetime;
    }

    public int getMaxLifetime() {
        return projectileType.getMaxLifetimeTicks();
    }

    public void markHit() {
        this.hasHit = true;
    }

    /**
     * 覆写：先停掉尾迹发射器的发射、摘除运动学触发体，再从 {@link ProjectileManager} 的 SoA 中标记摘除，
     * 最后走基类销毁。
     * <p>
     * 命中销毁、寿命到期、超时清理三条路径最终都会经过这里，
     * 因此 SoA 不会残留死条目，物理世界也不会残留可被射线命中的幽灵触发体。
     * <p>
     * 尾迹在这里停的理由是<b>发射器每 tick 向本弹轮询位姿</b>：弹丸出列后位姿不再刷新，留着发射器
     * 只会让烟停在最后一点上继续冒，同时让它一直持有本弹引用。用的是软停
     * （{@link ParticleEffects#stopEmitting}）：只结束"继续喷"，已经铺在空中的烟留在原地按各自寿命散开，
     * 实例本身也在粒子排空后由引擎回收，{@code active_time} 只作兜底。硬销毁
     * （{@link ParticleEffects#destroyEmitter}）会让整条烟带在命中瞬间一起消失，不用于这里。
     */
    @Override
    public void destroy() {
        trackedTarget = null;
        List<UUID> emitters = trailEmitters;
        if (emitters != null) {
            trailEmitters = null;
            for (UUID instance : emitters) {
                ParticleEffects.stopEmitting(level, instance);
            }
        }
        ProjectileHitBox box = hitBox;
        if (box != null) {
            box.remove();
            hitBox = null;
        }
        ProjectileManager pm = ObjectManager.levelProjectileManagers.get(level);
        if (pm != null) pm.removeProjectile(getId());
        super.destroy();
    }

    // ========== 覆写 DestroyableObject 生命周期 ==========

    @Override
    public void preTick() {
        if (isRemoved) return;
        tickCount++;
        if (hurtTime > 0) hurtTime--;
        if (level.isClientSide()) {
            // 尾迹只在这里起一次：此后发射器的回收由 destroy() 的软停（粒子排空即回收）与内容包的 active_time 兜底
            if (trailEmitters == null) startTrail();
        } else {
            settleAccumulatedDamage();   // 伤害队列唯一的消费点：先结算伤害，再判定摧毁
            if (checkDestroyed()) {
                setDestroyed();
            }
        }
    }

    // ==================== 尾迹粒子（IParticleAnchor） ====================

    /**
     * 起本弹的尾迹：{@code visual.trail_particles} 的每个条目一个发射器，绑定在本弹身上。
     * <p>
     * 只有客户端调用（{@link #preTick()} 的客户端分支），且每次飞行只走一次。发射器建好后由引擎
     * 每 tick 轮询 {@link #getLocatorTransform} 取位姿，因此这里不参与逐 tick 的位置更新；
     * {@code active_time} 到点后引擎自己回收，本类也不必再管。
     * <p>
     * 解析不到定义的条目返回 {@code null}，此处跳过并继续建其余条目——一个拼错的 id 不该让同一
     * 弹种上的其它尾迹一起消失（内容侧的可达性由 {@code checkContent} 拦）。
     *
     * <p><b>调用线程：</b>主线程（客户端 tick）。<b>仅在客户端调用。</b>
     */
    private void startTrail() {
        List<ResourceLocation> ids = projectileType.getVisual().trailParticles();
        if (ids.isEmpty()) {
            trailEmitters = List.of();
            return;
        }
        List<UUID> started = new ArrayList<>(ids.size());
        for (ResourceLocation id : ids) {
            UUID instance = ParticleEffects.burstPersistent(level, id, this, TRAIL_LOCATOR);
            if (instance != null) {
                started.add(instance);
            }
        }
        trailEmitters = started;
    }

    /**
     * 交出本弹当前的位姿，供绑定的尾迹发射器每 tick 跟随。
     * <p>
     * 直接返回 {@code transform} 字段：它由 {@link ProjectileManager#postTickAndSync()} 每 tick
     * <b>整体替换</b>（不是就地改写），缩放恒为 1，旋转是速度姿态（局部 {@code -Z} 为弹头指向），
     * 正是内容里的 {@code direction} 表达式所需的坐标系。引擎拿到后立即转成矩阵、不持有引用，
     * 因此这里不做复制。
     *
     * <p><b>调用线程：</b>主线程（粒子系统 tick）。<b>仅在客户端调用。</b>
     *
     * @param instanceId  发射器实例 UUID（同一发弹可同时挂多个尾迹）
     * @param locatorName 定位器名（本弹只有一个跟随点，不参与取值）
     * @return 本弹位姿，恒非 {@code null}
     */
    @Override
    public Transform getLocatorTransform(@NotNull UUID instanceId, @NotNull String locatorName) {
        return transform;
    }

    /**
     * 交出本弹当前速度（格/秒），供尾迹发射器按需继承运动。
     * <p>
     * 只在粒子定义打开 {@code emitter_local_space.velocity} 时参与计算：那时每颗粒子带上母体的速度，
     * 烟跟着弹体一起飞；缺省三项全 {@code false}，烟留在它出生的位置。
     *
     * <p><b>调用线程：</b>主线程（粒子系统 tick）。<b>仅在客户端调用。</b>
     *
     * @param instanceId  发射器实例 UUID
     * @param locatorName 定位器名（不参与取值）
     * @return 世界空间速度矢量（格/秒）
     */
    @Override
    public Vec3 getAnchorVelocity(@NotNull UUID instanceId, @NotNull String locatorName) {
        Vector3f velocity = getLinearVelocity();
        return new Vec3(velocity.x, velocity.y, velocity.z);
    }

    /**
     * 覆写：跳过逐 tick syncToClient。
     * <p>
     * 投射物网络同步采用关键事件模式（创建/命中/超时），
     * 不每 tick 同步。仅检查摧毁后立即清理。
     */
    @Override
    public void postTick() {
        if (isDestroyed() && getDestroyTime() <= 0) {
            this.destroy();
        }
    }

    @Override
    public void prePhysicsTick() {
        if (isRemoved) return;
        physicsTickCount++;
    }

    @Override
    public void postPhysicsTick() {
    }

    /**
     * 覆写：基于 hasHit / SoA 寿命 / 结构血量判断摧毁。
     * 寿命权威来源为 {@link ProjectileManager} SoA 数组，结构血量来自基类 {@code durability}。
     */
    @Override
    protected boolean checkDestroyed() {
        return !isDestroyed() && (hasHit || getLifetime() <= 0 || getDurability() <= 0);
    }

    /**
     * 覆写：跳过摧毁倒计时，立即标记为已摧毁。
     * 投射物不需要像 SubPart 那样有销毁动画/倒计时。
     */
    @Override
    protected void setDestroyed() {
        getSyncedData().set(DATA_DESTROYED_ID, true);
        getSyncedData().set(DESTROY_TIME_ID, 0);
    }

    /** 覆写为空操作：投射物不需要摧毁倒计时推进 */
    @Override
    protected void tickDestroyTimer(int tick) {
    }

    /**
     * 结算伤害队列（主线程，由 {@link #preTick()} 调用）。
     * <p>
     * 伤害由任意线程经 {@link #accumulateDamage} 入队，此处是唯一消费点。
     * 结构血量归零时在最后一次命中的命中点提交一次诱爆合成请求
     * （{@code ProjectileManager#enqueueWarheadCookoff}）：飞行中被击毁只把各战斗部的
     * 殉爆贡献合成为一份普通爆炸，不执行正常引信的世界效果。
     * 随后的 {@link #checkDestroyed()} 会因耐久归零而标记销毁。
     */
    @Override
    protected void settleAccumulatedDamage() {
        float total = 0f;
        BFDamageContext last = null;
        while (!accumulatedDamage.isEmpty()) {
            var pair = accumulatedDamage.poll();
            total += pair.getFirst();
            last = pair.getSecond();
        }
        if (total <= 0f) return;
        setDurability(getDurability() - total);
        if (getDurability() > 0f) return;

        // 结构耗尽：这是"受伤摧毁"而非正常引信，发射药已用于发射，只合成各战斗部的诱爆贡献。
        // 归属继承"打爆这发弹的那一击"：飞行中的弹药被别人打掉时，殉爆算在那个攻击者头上
        Vec3 hitPoint = last != null ? last.hitPoint()
                : new Vec3(getPosition().x, getPosition().y, getPosition().z);
        ObjectManager.getOrCreateProjectileManager(level).enqueueWarheadCookoff(
                this, hitPoint, last == null ? null : last.source().getEntity());
        markHit();
    }

    /**
     * 伤害入队。
     * <p>
     * 未配置 {@code vulnerability} 的弹种按不可被击毁处理，直接丢弃伤害；
     * 其余交给基类累加器，由主线程 {@link #settleAccumulatedDamage()} 结算。
     */
    @Override
    public void accumulateDamage(float damage, BFDamageContext ctx) {
        if (projectileType.getVulnerability() == null) return;
        super.accumulateDamage(damage, ctx);
    }

    @Override
    public float getMaxDurability() {
        VulnerabilityProperties v = projectileType.getVulnerability();
        return v == null ? 1f : v.durability();
    }

    /**
     * 弹道投射物无物理刚体，调用此方法将抛出异常。
     */
    @Override
    public @NotNull PhysicsLevel getPhysicsLevel() {
        throw new UnsupportedOperationException("BallisticProjectile has no physics body");
    }

    @Override
    protected void defineSyncedData(SynchedEntityData.Builder builder) {
    }

    // ========== IAnimatable 实现 ==========

    @Override
    public BallisticProjectile getAnimatable() {
        return this;
    }

    @Override
    public Level getAnimLevel() {
        return level;
    }

    private ModelIndex defaultModelIndex;

    /**
     * 模型索引：优先取弹种配置的 {@code visual.model}，缺省时按弹种注册键查找同名模型。
     * <p>
     * 结果缓存：{@link ModelController} 构造时就会读本方法，而它只在客户端渲染路径上被调用。
     * 两条路径取到同一个 {@link ModelIndex} 时，模型数据也来自同一份
     * {@code OModel}（由内容包的 {@code models/projectile/} 加载）。
     */
    @Override
    public @NotNull ModelIndex getDefaultModelIndex() {
        if (defaultModelIndex == null) {
            ResourceLocation model = projectileType.getModel().orElse(null);
            if (model == null) {
                ResourceLocation key = projectileType.getRegistryKey();
                model = key != null ? key
                        : ResourceLocation.fromNamespaceAndPath("machine_max", "ballistic_default");
            }
            defaultModelIndex = new ModelIndex("projectile", model);
        }
        return defaultModelIndex;
    }

    @Override
    public @NotNull AnimController getAnimController() {
        if (animController == null) {
            animController = new AnimController(this);
        }
        return animController;
    }

    @Override
    public @NotNull ModelController getModelController() {
        if (modelController == null) {
            // ModelController 构造时即读 getDefaultModelIndex()；贴图只在弹种显式配置时覆盖，
            // 缺省由 ModelInstance 按模型名推导（textures/projectile/<模型名>.png）
            modelController = new ModelController(this);
            projectileType.getTexture().ifPresent(modelController::setTextureLocation);
        }
        return modelController;
    }

    @Override
    public @NotNull Map<String, Object> getVariables() {
        return variables;
    }

    // ========== BFHurtTarget 实现 ==========
    //
    // 护甲与结构血量的语义由内容包的 vulnerability 块定义：
    //   vulnerability 缺省 → 本弹种不可被击毁（hurt 恒 false、护甲按 0.5mm 处理、耐久容量 1）
    //   vulnerability 存在 → 命中走精确 RHA 比较，打穿则按耐久累加伤害

    /**
     * 命中等效厚度（mm RHA）。未配置 {@code vulnerability} 的弹种按
     * {@link ArmorLevel#UNARMORED_1} 的中位值处理。
     */
    @Override
    public float getRHA(BFDamageContext ctx) {
        VulnerabilityProperties v = projectileType.getVulnerability();
        return v == null ? ArmorLevel.UNARMORED_1.medianRha() : v.rha();
    }

    /** 护甲等级与精确 RHA 保持一致，供 HUD 与等级语义使用 */
    @Override
    public ArmorLevel getArmorLevel(BFDamageContext ctx) {
        return ArmorLevel.fromRha(getRHA(ctx));
    }

    /**
     * 精确穿深比较。
     * <p>
     * 默认的离散等级比较会把 11mm 穿深判为击穿 19mm 装甲；
     * 精确比较与 {@code SubPart} 的口径一致。
     */
    @Override
    public boolean isArmorPenetrated(BFDamageContext ctx) {
        return modifyPenetration(ctx) > getRHA(ctx);
    }

    /**
     * 接受协议伤害。
     * <p>
     * 只负责把伤害送进基类累加器，不做耐久运算——命中管线先判穿甲，
     * 未击穿时 {@code calculateFinalDamage} 返回 0，在 {@code amount <= 0f} 处早退，
     * 因此"未击穿不扣耐久"由管线自身保证。
     * <p>
     * <b>调用线程：</b>任意线程（物理线程或主线程的伤害任务），
     * 耐久写入统一发生在主线程 {@link #settleAccumulatedDamage()}。
     */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (getLevel().isClientSide()) return false;
        if (getProjectileType().getVulnerability() == null || amount <= 0f) return false;
        // 命中几何从上下文栈取回；取不到时入队 null，起爆点由 settleAccumulatedDamage 用当前位置兜底
        accumulateDamage(amount, BFDamageApi.getContextFor(this));
        return true;
    }

    /**
     * 主线程或物理线程为打到本投射物上的外部伤害构造上下文，按标签和伤害估算入射穿深。
     *
     * @param source 命中本投射物的伤害来源
     * @param amount 本次命中的基础伤害，单位为生命值
     * @return 供防护判定使用的上下文，弹种未配置受击属性时返回 null
     */
    @Override
    @Nullable
    public BFDamageContext createContextFromVanilla(DamageSource source, float amount) {
        if (getProjectileType().getVulnerability() == null) return null;
        return BFDamageContext.builder()
                .source(source)
                .baseDamage(amount)
                .penetration(ExternalPenetration.fromSource(source, amount))
                .build();
    }

    // ========== 稳定性状态（SoA 数组支持） ==========

    /**
     * 物理线程或客户端主线程检查槽位归属。未加入世界的独立投射物直接使用构造时的稳定距离。
     *
     * @param pm 当前世界管理器
     * @return 有效下标，未登记时为 -1
     */
    private int stabilityIndex(@Nullable ProjectileManager pm) {
        if (pm == null) return -1;
        int slot = stabilitySlot;
        if (slot >= 0 && slot < pm.count && pm.objId[slot] == getId()) return slot;
        return stabilitySlot = pm.findIndexByObjId(getId());
    }

    /**
     * 物理线程、命中回调或客户端读取有符号稳定距离。
     *
     * @return 剩余稳定距离，mm，负值的绝对值为失稳发展路程
     */
    public float getRemainingStableDistance() {
        ProjectileManager pm = ObjectManager.levelProjectileManagers.get(level);
        int idx = stabilityIndex(pm);
        return idx >= 0 ? pm.remainingStableDistance[idx] : detachedStability;
    }

    /**
     * 物理线程或客户端主线程写入本弹的几何状态。
     *
     * @param v 有符号稳定距离，mm
     */
    public void setRemainingStableDistance(float v) {
        float d = getStableDistance();
        float value = Float.isFinite(v) ? Math.clamp(v, -d, d) : d;
        ProjectileManager pm = ObjectManager.levelProjectileManagers.get(level);
        int idx = stabilityIndex(pm);
        if (idx >= 0) pm.remainingStableDistance[idx] = value;
        else detachedStability = value;
    }

    /**
     * 客户端渲染与命中线程读取失稳程度。
     *
     * @return 0 到 1 的进度
     */
    public float instabilityProgress() {
        return (float) ProjectileStability.progress(getStableDistance(), getRemainingStableDistance());
    }

    /**
     * 物理线程在命中快照中记录离散装甲和后续射线的重合长度。
     *
     * @return 尚待抵消的实距，mm
     */
    public float getCoveredDistance() {
        return coveredDistance;
    }

    /**
     * 客户端主线程恢复校正点对应的重合长度。
     *
     * @param mm 已结算的前方路程，mm
     */
    public void setCoveredDistance(float mm) {
        coveredDistance = Float.isFinite(mm) ? Math.max(0, mm) : 0;
    }

    // ==================== 命中结果桥接（回调 ↔ Manager） ====================

    /**
     * 物理线程在异步回调发布结果后统一提交穿过的实体厚度。
     *
     * @return 本次命中结果，尚未完成时为 null
     */
    public @Nullable AfterHitResult consumePendingHitResult() {
        if (isHitPending() && !asyncHitComplete) return null;
        AfterHitResult r = getPendingHitResult();
        setPendingHitResult(null);
        if (r != null && !r.destroyed() && pendingThickness > 0) {
            setRemainingStableDistance((float) ProjectileStability.advance(getStableDistance(),
                    getRemainingStableDistance(), pendingThickness, 1));
            if (getRemainingStableDistance() <= 0) coveredDistance += pendingThickness;
        }
        pendingThickness = 0;
        return r;
    }

    // ==================== BFDamageHandler 回调实现 ====================

    private static final float RICOCHET_SPEED_RETENTION = 0.8f;

    /**
     * 同步或异步伤害回调记录本层穿透。扩展提供物理厚度时按入射角折算视厚度。
     *
     * @param target 命中目标
     * @param ctx 本层命中上下文
     */
    @Override
    public void onPenetrated(BFHurtTarget target, BFDamageContext ctx) {
        if (getStableDistance() > 0) {
            float thickness = ctx.extensions().get(MMDamageExtensions.HIT_PHYSICAL_THICKNESS);
            double speed = ctx.hitVelocity().length();
            if (isHitPending()) {
                // 实体护甲和本体共享同一条包围盒弦，两个回调只登记一次几何厚度。
                pendingThickness = thickness;
            } else if (thickness > 0 && speed > 1e-6) {
                double cosine = Math.abs(ctx.hitVelocity().dot(ctx.hitNormal())) / speed;
                pendingThickness += (float) (thickness / Math.max(cosine, 0.01));
            }
        }
        finishPenetration(ctx);
    }

    @Override
    public void onBlocked(BFHurtTarget target, BFDamageContext ctx) {
        setPendingHitResult(AfterHitResult.DESTROYED);
    }

    @Override
    public void onRicochet(BFHurtTarget target, BFDamageContext ctx) {
        Vec3 normalMc = ctx.hitNormal();
        Vector3f normal = new Vector3f((float) normalMc.x, (float) normalMc.y, (float) normalMc.z);
        setPendingHitResult(AfterHitResult.ricochet(RICOCHET_SPEED_RETENTION,
                PhysicsHelperKt.toBVector3f(ctx.hitVelocity()), normal));
    }

    // BF 在主穿透或阻挡回调后才派发碾压与破片。出射结果只由主回调写入。

    /**
     * 碾压判定：穿深或口径远超装甲厚度时弹体保持完整。
     * <p>
     * 相比默认实现仅检查穿深维度，此处增加口径维度：
     * 大口径弹丸（口径 &gt; 2× 装甲RHA）打薄板时同样视为碾压。
     *
     * @param target 伤害目标
     * @param ctx    命中上下文
     * @param result 穿甲结果
     * @return true 表示碾压——弹体完整穿透，不触发破片
     */
    @Override
    public boolean isOvermatch(BFHurtTarget target, BFDamageContext ctx, PenetrationResult result) {
        if (result != PenetrationResult.PENETRATED) return false;
        float rha = target.getRHA(ctx);
        float modifiedPen = target.modifyPenetration(ctx);
        return ArmorUtil.isOvermatched(getCaliber(), modifiedPen, rha);
    }

    /**
     * 普通实体命中回调：根据原版属性估算等效 RHA 以决定穿透或销毁。
     * <p>
     * 非协议实体的等效 RHA 由原版属性给出。
     * <ul>
     *   <li>{@link LivingEntity}: {@code 1 HP + 1 护甲 + 2 韧性}（mm）</li>
     *   <li>{@link AbstractMinecart}: 固定 20mm</li>
     *   <li>{@link Boat}: 固定 5mm</li>
     *   <li>其他: 固定 2mm</li>
     * </ul>
     * 主线程按命中前冻结的穿深余额恢复弹道。
     *
     * @param entity 受击实体
     * @param ctx 命中上下文
     * @param baseDamage 基础伤害
     * @param success 实体接受伤害的结果，不影响阻力
     */
    @Override
    public void onNormalEntityHit(Entity entity, BFDamageContext ctx,
                             float baseDamage, boolean success) {
        if (getStableDistance() > 0) pendingThickness = ctx.extensions().get(MMDamageExtensions.HIT_PHYSICAL_THICKNESS);
        finishPenetration(ctx);
    }

    // ==================== 伤害前回调：在 hurt() 前写入冲量 ====================
    // 利用 BF pipeline 的 before* 回调（resolvePenetration 后、hurt 前触发），
    // 在此时计算冲量并写入扩展容器，确保 SubPart.hurt() 的延迟任务在读取时值已就绪。

    /** 在命中线程记录承伤前的穿深修正及防护。 */
    @Override
    public void beforePenetrated(BFHurtTarget target, BFDamageContext ctx) {
        preparePenetration(ctx, target.modifyPenetration(ctx), target.getRHA(ctx));
    }

    @Override
    public void beforeBlocked(BFHurtTarget target, BFDamageContext ctx) {
        ctx.extensions().set(MMDamageExtensions.RESIDUAL_PENETRATION, 0f);
        ctx.extensions().set(BFDamageExtensions.IMPULSE,
                SimulationScale.current().momentum(getMass(), (float) ctx.hitVelocity().length()));
        recordImpactEnergy(ctx, 0.0);
    }

    @Override
    public void beforeRicochet(BFHurtTarget target, BFDamageContext ctx) {
        // 跳弹冲量：弹体以 0.8 倍速率反射，转移约 20% 动量
        ctx.extensions().set(BFDamageExtensions.IMPULSE,
                SimulationScale.current().momentum(getMass(), (float) ctx.hitVelocity().length()) * 0.2f);
        recordImpactEnergy(ctx, ctx.hitVelocity().length() * RICOCHET_SPEED_RETENTION);
    }

    /**
     * 在伤害入队前记录本次弹道接触的动能损失，后续命中不会覆盖此份上下文。
     *
     * @param ctx 本次命中的上下文，含入射速度（m/s）
     * @param exitSpeed 弹体离开本接触层的估算速率（m/s，挡停为 0）
     */
    private void recordImpactEnergy(BFDamageContext ctx, double exitSpeed) {
        double loss = SimulationScale.current().kineticEnergy(getMass(),
                Math.max(0.0, ctx.hitVelocity().lengthSqr() - exitSpeed * exitSpeed));
        ctx.extensions().set(MMDamageExtensions.IMPACT_ENERGY_LOSS, loss);
    }

    /**
     * 主线程在普通实体承伤前冻结出射余额，与协议目标采用同一结算。
     *
     * @param entity 受击实体
     * @param ctx 命中上下文
     * @param baseDamage 基础伤害
     */
    @Override
    public void beforeNormalEntityHit(Entity entity, BFDamageContext ctx, float baseDamage) {
        preparePenetration(ctx, ctx.penetration(), computeEntityEffectiveRha(entity));
    }

    // ==================== 地形/实体/零件命中解析 ====================

    /**
     * 单段微体素地形穿行结算结果（物理线程）。
     *
     * @param hitTerrain      本段是否碰到了任何剩余实心微体素（false 表示全程空气或无损穿过已有孔洞）
     * @param stopped         投射物是否在本段内停住（穿深耗尽、不可破坏方块或携带战斗部起爆）
     * @param newVelocity     穿行后的新速度（m/s）；{@code stopped == true} 时为 {@link Vector3f#ZERO}
     * @param firstEntryPoint 首次接触实心微体素的世界坐标（用于广播穿透特效）
     * @param firstEntryNormal 首次接触面的法线
     * @param firstBlockPos   首次接触的方块坐标
     * @param stopPoint       停止点世界坐标（用于战斗部起爆与命中广播）
     * @param stopBlockPos    停止点所在方块坐标
     */
    public record TerrainTraversalResult(
            boolean hitTerrain,
            boolean stopped,
            Vector3f newVelocity,
            @Nullable Vec3 firstEntryPoint,
            @Nullable Vec3 firstEntryNormal,
            @Nullable BlockPos firstBlockPos,
            @Nullable Vec3 stopPoint,
            @Nullable BlockPos stopBlockPos
    ) {
        public static final TerrainTraversalResult NO_HIT = new TerrainTraversalResult(
                false, false, Vector3f.ZERO, null, null, null, null, null);
    }

    // ==================== 微体素地形破坏标定常量（集中收口，便于后续调优） ====================

    /** 触发微体素雕刻的最小轴向钻入深度（m）：半个微体素，防低穿深弹丸打硬方块强行蹭掉 1 格 */
    private static final double TERRAIN_MIN_DRILL_DEPTH = 0.03125;
    /** 触发微体素雕刻的最小破坏比 R_d = (damage * blockDamageFactor) / blockDurability，低于此值视为啃不动 */
    private static final float TERRAIN_MIN_CARVE_DAMAGE_RATIO = 0.015f;
    /** R_d = 1.0 时的基准挖掘入口半径（m）：锚定在纯动能穿孔尺度 */
    private static final float TERRAIN_DAMAGE_RADIUS_AT_UNIT = 0.18f;
    /** R_d <= 1.0 段的半径幂指数（~0.5 对应截面积近似正比于破坏力/耐久） */
    private static final double TERRAIN_DAMAGE_RADIUS_EXPONENT = 0.55;
    /** R_d > 1.0 段的对数扩孔斜率（m） */
    private static final float TERRAIN_DAMAGE_RADIUS_LOG_SCALE = 0.09f;
    /** 挖掘半径相对真实弹体半径的上限斜率与最小基座（m），防止细长穿甲杆被高伤害吹成爆炸级大坑 */
    private static final float TERRAIN_CALIBER_MAX_RADIUS_MULT = 4.5f;
    private static final float TERRAIN_CALIBER_MAX_RADIUS_BASE = 0.020f;
    /** 最小/最大挖掘半径钳制（m） */
    private static final float TERRAIN_MIN_CARVE_RADIUS = 0.015f;
    private static final float TERRAIN_MAX_ENTRY_RADIUS = 0.28f;
    private static final float TERRAIN_MAX_EXIT_RADIUS = 0.38f;
    /** 穿通方块时的背面崩落扩口倍率 */
    private static final float TERRAIN_SPALL_EXIT_MULTIPLIER = 1.38f;
    /** 地形弹孔边缘毛刺强度 */
    private static final float TERRAIN_CARVE_ROUGHNESS = 0.35f;

    /** 单次遍历中记录的逐方块轴向穿行段，供按方块材质耐久分别计算挖掘孔径。 */
    private static final class TraversedBlockSpan {
        final BlockPos pos;
        final BlockState state;
        final double entryDist;
        final float entrySpeed;
        double exitDist;
        boolean stoppedInside;

        TraversedBlockSpan(BlockPos pos, BlockState state, double entryDist, double exitDist, float entrySpeed) {
            this.pos = pos;
            this.state = state;
            this.entryDist = entryDist;
            this.exitDist = exitDist;
            this.entrySpeed = entrySpeed;
        }
    }

    /**
     * 物理线程：沿线段 {@code segStart → segEnd} 执行 16³ 微体素切片穿透判定与双轴破坏挖掘。
     * <p>
     * 双轴正交分工：
     * <ul>
     *   <li><b>轴向深度（穿深轴）</b>：逐片扣除 {@code ΔP = ΔL · Σ f_i · A_i}，
     *       决定能否穿通或停在精确钻入深度 {@code stopDist}；已有孔洞无损跳过，大口径按截面体素占比折减阻力；</li>
     *   <li><b>径向孔径与啃噬门控（伤害轴）</b>：按每个碰到的方块分别计算破坏比
     *       {@code R_d = damage(v) × block_damage_factor / blockDurability}——啃不动（{@code R_d} 过低
     *       或钻深不足半微体素）不留洞；中等 {@code R_d} 按口径与 {@code R_d} 平滑扩孔；高 {@code R_d}
     *       挖出足以触发 Spark-Core 全局崩塌的大孔并自然撕裂邻块边缘。</li>
     * </ul>
     */
    public TerrainTraversalResult traverseTerrainSegment(
            Level level,
            PhysicsTerrainVoxels terrainVoxels,
            Vec3 segStart,
            Vec3 segEnd,
            Vector3f incomingVelocity,
            int carveSeed
    ) {
        var result = traverseTerrainSegment(level, terrainVoxels, segStart, segEnd, incomingVelocity, carveSeed, null, getMass());
        return result.hitTerrain() ? result : freeFlight(segStart, segEnd, incomingVelocity, getMass());
    }

    /**
     * 物理线程结算两次刚体命中之间的飞行段。空中飞行也需要检查流体。
     *
     * @param physics 当前物理世界
     * @param start 段起点，格
     * @param end 最大可达段终点，格
     * @param velocity 入射速度，米每秒
     * @param mass 含剩余推进剂的质量，千克
     * @param seed 雕刻种子
     * @param terrain 宽相是否需要细查实心切片
     * @param sink 本世界表面事件队列
     * @return 实际穿行结果
     */
    public TerrainTraversalResult traceFlightSegment(PhysicsLevel physics, Vec3 start, Vec3 end,
            Vector3f velocity, float mass, int seed, boolean terrain, Consumer<ProjectileSurfaceHit> sink) {
        if (surfaceTrace == null) surfaceTrace = new ProjectileSurfaceTrace(this);
        float speed = velocity.length();
        surfaceTrace.begin(physics, start, end, mass, speed, sink);
        var result = terrain ? traverseTerrainSegment(getLevel(), physics.getTerrainVoxels(), start, end,
                velocity, seed, surfaceTrace, mass) : TerrainTraversalResult.NO_HIT;
        if (!result.hitTerrain()) result = freeFlight(start, end, velocity, mass);
        surfaceTrace.finish(end, result.stopped(), result != TerrainTraversalResult.NO_HIT && !result.stopped()
                ? result.newVelocity().length() : speed);
        return result;
    }

    /**
     * 物理线程推进未接触实心体素的射线。
     *
     * @param start 段首世界坐标，m
     * @param end 段末世界坐标，m
     * @param velocity 基础积分后的速度，m/s
     * @param mass 本步质量，kg
     * @return 有额外减速时携带新速度的无碰撞结果
     */
    private TerrainTraversalResult freeFlight(Vec3 start, Vec3 end, Vector3f velocity, float mass) {
        if (getStableDistance() <= 0 || getRemainingStableDistance() > 0) return TerrainTraversalResult.NO_HIT;
        float ratio = advanceAir((float) start.x, (float) start.y, (float) start.z, start.distanceTo(end), mass);
        if (ratio == 1) return TerrainTraversalResult.NO_HIT;
        return new TerrainTraversalResult(false, false, velocity.mult(ratio), null, null, null, null, null);
    }

    /**
     * 物理线程与客户端外推按实际位移更新失稳程度，基础空气阻力由飞行积分处理。
     *
     * @param x 段首 X，m
     * @param y 段首 Y，m
     * @param z 段首 Z，m
     * @param distance 本段实际路程，m
     * @param mass 本步质量，kg
     * @return 本段附加空气阻力的速度保留比例
     */
    float advanceAir(float x, float y, float z, double distance, float mass) {
        double mm = distance * 1000;
        double overlap = Math.min(coveredDistance, mm);
        coveredDistance -= (float) overlap;
        mm -= overlap;
        float d = getStableDistance(), state = getRemainingStableDistance();
        if (!(d > 0 && state <= 0 && mm > 0)) return 1;
        setRemainingStableDistance((float) ProjectileStability.advance(d, state, mm, 0));
        return (float) TrajectoryStep.extraDragRetention(getProjectileType().getBallisticConfig(), mass,
                TrajectoryStep.NORMALIZED_DENSITY.getDensity(x, y, z), getProjectileType().getUnstableDragMultiplier(),
                ProjectileStability.airExposure(d, state, mm));
    }

    /** 物理线程单次遍历，同时结算穿深、累积雕刻跨度和可选的表面接触。 */
    private TerrainTraversalResult traverseTerrainSegment(Level level, PhysicsTerrainVoxels terrainVoxels,
            Vec3 segStart, Vec3 segEnd, Vector3f incomingVelocity, int carveSeed,
            @Nullable ProjectileSurfaceTrace surfaces, float mass) {
        float initialSpeed = incomingVelocity.length();
        if (!Float.isFinite(initialSpeed) || initialSpeed <= 1e-4f) {
            return TerrainTraversalResult.NO_HIT;
        }
        Vec3 delta = segEnd.subtract(segStart);
        double segLength = delta.length();
        if (!Double.isFinite(segLength) || segLength <= 1e-7) {
            return TerrainTraversalResult.NO_HIT;
        }
        Vec3 dir = delta.scale(1.0 / segLength);

        float penCoeff = getPenetrationVelocityCoefficient();
        float incomingPen = penetrationAtSpeed(initialSpeed);
        boolean warheadBearing = hasWarheads();
        float probeRadius = getTerrainProbeRadius();
        boolean canCarve = !level.isClientSide()
                && MMServerConfig.projectileDestroyBlocks()
                && getProjectileType().getBlockDamageFactor() > 0f;

        float density = TrajectoryStep.NORMALIZED_DENSITY.getDensity((float) segStart.x, (float) segStart.y, (float) segStart.z);
        ProjectilePath path = new ProjectilePath(getProjectileType(), mass, density, initialSpeed, incomingPen,
                getRemainingStableDistance(), coveredDistance);
        boolean[] hitAny = {false};
        boolean[] stopped = {false};
        double[] stopDist = {Double.NaN};
        Vec3[] firstEntryPoint = {null};
        Vec3[] firstEntryNormal = {null};
        BlockPos[] firstBlockPos = {null};
        BlockPos[] stopBlockPos = {null};
        BlockState[] warheadSurface = {null};
        List<TraversedBlockSpan> blockSpans = canCarve && !warheadBearing ? new ArrayList<>(4) : null;

        terrainVoxels.walkSolidSlices(segStart, segEnd, probeRadius, slice -> {
            path.airTo(slice.startDistance());
            if (!hitAny[0]) {
                hitAny[0] = true;
                firstEntryPoint[0] = slice.entryPoint();
                firstEntryNormal[0] = ProjectileSurfaceTrace.normal(firstEntryPoint[0],
                        slice.blockPos(0), slice.blockState(0), dir, true);
                firstBlockPos[0] = slice.blockPos(0).immutable();
            }

            // 携带战斗部：在首个实心微体素表面停弹并起爆（已有弹孔已在切片阶段自动跳过）
            if (warheadBearing) {
                warheadSurface[0] = slice.blockState(0);
                if (surfaces != null) surfaces.solid(slice, initialSpeed, incomingPen, Double.POSITIVE_INFINITY);
                stopped[0] = true;
                stopDist[0] = slice.startDistance();
                stopBlockPos[0] = slice.blockPos(0).immutable();
                return false;
            }

            float sliceEntrySpeed = path.speed();
            double cost = 0, weight = 0;
            for (int idx = 0; idx < slice.entryCount(); idx++) {
                BlockPos bp = slice.blockPos(idx);
                float armor = ArmorUtil.getProjectileBlockArmor(level, slice.blockState(idx), bp);
                if (!Float.isFinite(armor) || armor == Float.MAX_VALUE || path.remaining <= 0) {
                    if (surfaces != null) surfaces.solid(slice, incomingPen > 0 ? sliceEntrySpeed : initialSpeed,
                            path.remaining, Double.POSITIVE_INFINITY);
                    stopped[0] = true;
                    stopDist[0] = slice.startDistance();
                    stopBlockPos[0] = bp.immutable();
                    return false;
                }
                int count = slice.solidVoxelCount(idx);
                cost += (double) armor * count;
                if (path.state > 0) weight += ArmorUtil.projectileStabilityWeight(armor) * count;
            }
            cost /= slice.footprintVoxelCount();
            weight /= slice.footprintVoxelCount();
            double before = path.remaining;
            double stopAt = path.solidTo(slice.endDistance(), cost, weight);
            if (surfaces != null) {
                double length = stopAt - slice.startDistance();
                double rate = length > 0 ? (before - path.remaining) / length : Double.POSITIVE_INFINITY;
                surfaces.solid(slice, sliceEntrySpeed, before, rate);
            }
            if (path.remaining > 0) {
                recordBlockSpans(blockSpans, slice, slice.startDistance(), slice.endDistance(), sliceEntrySpeed, false);
                return true;
            }
            recordBlockSpans(blockSpans, slice, slice.startDistance(), stopAt, sliceEntrySpeed, true);
            stopped[0] = true;
            stopDist[0] = stopAt;
            stopBlockPos[0] = slice.blockPos(0).immutable();
            return false;
        });

        if (!hitAny[0]) {
            return TerrainTraversalResult.NO_HIT;
        }

        if (!stopped[0]) path.airTo(segLength);
        setRemainingStableDistance((float) path.state);
        coveredDistance = (float) path.covered;
        if (penCoeff == 0) staticPenetration = stopped[0] ? 0 : (float) path.remaining;
        Vec3 stopPoint = stopped[0] ? segStart.add(dir.scale(stopDist[0])) : null;

        // 服务端按每个命中的方块材质耐久与有效破坏力分别雕刻（双轴解耦：穿深定深度、伤害×破坏倍率定孔径）
        if (canCarve) {
            if (warheadBearing) {
                // 战斗部撞击点留一处带焦黑与余热的小撞击坑，主弹坑与边缘削切由起爆后的 ExplosionInstance 形成
                VoxelCarveProfile profile = buildTerrainCarveProfile(initialSpeed, true, carveSeed, warheadSurface[0]);
                float impactR = Math.clamp(getProjectileType().getRadius() * 1.5f, 0.05f, 0.20f);
                terrainVoxels.carveSphere(stopPoint, impactR, profile);
            } else if (blockSpans != null) {
                float blockDamageFactor = getProjectileType().getBlockDamageFactor();
                for (TraversedBlockSpan span : blockSpans) {
                    double drilledDepth = span.exitDist - span.entryDist;
                    // 轴向门控：钻入深度不足半个微体素（如低穿深弹丸打超硬方块）时不强行啃格
                    if (drilledDepth < TERRAIN_MIN_DRILL_DEPTH) continue;

                    float blockDurability = DamageUtil.getMaxBlockDurability(
                            EmptyBlockGetter.INSTANCE, span.state, BlockPos.ZERO);
                    if (blockDurability <= 0f) continue;

                    float effectiveBlockDamage = damageAtSpeed(span.entrySpeed) * blockDamageFactor;
                    float damageRatio = effectiveBlockDamage / blockDurability;
                    // 径向门控：破坏比低于下限时视为啃不动该材质（如 5.56mm 打铁块/黑曜石）
                    if (!Float.isFinite(damageRatio) || damageRatio < TERRAIN_MIN_CARVE_DAMAGE_RATIO) continue;

                    float entryR = computeTerrainCarveEntryRadius(damageRatio);
                    float exitR = span.stoppedInside
                            ? entryR
                            : Math.min(TERRAIN_MAX_EXIT_RADIUS, entryR * TERRAIN_SPALL_EXIT_MULTIPLIER);
                    VoxelCarveProfile profile = buildTerrainCarveProfile(span.entrySpeed, false, carveSeed, span.state);

                    // 圆台端面带半个微体素容差。步末还未确认出口，留出交界层供下一段判定，
                    // 避免本弹先挖掉下一格，导致墙内多报出入口并漏扣穿深。
                    boolean openEnd = !stopped[0] && span.exitDist >= segLength - 1e-6;
                    double carveTo = openEnd ? span.exitDist - 1.0 / 16 : span.exitDist;
                    if (carveTo <= span.entryDist + 1e-6) continue;
                    Vec3 carveStart = segStart.add(dir.scale(span.entryDist));
                    Vec3 carveEnd = segStart.add(dir.scale(carveTo));
                    terrainVoxels.carveCone(carveStart, carveEnd, entryR, exitR, profile);
                }
            }
        }

        if (stopped[0]) {
            return new TerrainTraversalResult(
                    true, true, Vector3f.ZERO,
                    firstEntryPoint[0], firstEntryNormal[0], firstBlockPos[0],
                    stopPoint, stopBlockPos[0]);
        }

        float newSpeed = path.speed();
        if (!Float.isFinite(newSpeed) || newSpeed <= 1e-3f) {
            return new TerrainTraversalResult(
                    true, true, Vector3f.ZERO,
                    firstEntryPoint[0], firstEntryNormal[0], firstBlockPos[0],
                    segEnd, firstBlockPos[0]);
        }
        float retention = newSpeed / initialSpeed;
        Vector3f newVel = new Vector3f(incomingVelocity).multLocal(retention);
        return new TerrainTraversalResult(
                true, false, newVel,
                firstEntryPoint[0], firstEntryNormal[0], firstBlockPos[0],
                null, null);
    }

    /**
     * 物理线程：沿世界线段 {@code segStart → segEnd} 遍历移动平台局部方块，结算穿甲穿透、战斗部起爆
     * 与区块平台（Sable/VS）微体素雕刻。
     *
     * <p>区块平台（{@link PlatformSection}）走 {@link PhysicsTerrainVoxels#walkPlatformSolidSlices}
     * 16³ 微体素切片与物理线程预测雕刻（Create 装置保持只读整块遍历）；均按扣除平台表面速度后的
     * 相对速度与 {@link ProjectilePath} 扣减穿深与稳定度。</p>
     *
     * @param physicsLevel     当前物理维度
     * @param surface          命中的移动平台接触面
     * @param segStart         命中入口世界坐标（格）
     * @param segEnd           本物理子步终点世界坐标（格）
     * @param fallbackNormal   无法从局部碰撞盒解析面法线时的兜底世界法线
     * @param incomingVelocity 入射世界速度（m/s）
     * @param mass             本步投射物质量（kg）
     * @param carveSeed        微体素毛刺随机种子
     * @param surfaceSink      表面命中表现接收器，可为 null
     * @return 平台遍历结果；未命中任何实心方块或穿孔通过时返回 {@link TerrainTraversalResult#NO_HIT}
     */
    public TerrainTraversalResult tracePlatformSegment(
            PhysicsLevel physicsLevel,
            PlatformSurface surface,
            Vec3 segStart,
            Vec3 segEnd,
            Vec3 fallbackNormal,
            Vector3f incomingVelocity,
            float mass,
            int carveSeed,
            @Nullable Consumer<ProjectileSurfaceHit> surfaceSink
    ) {
        Vec3 delta = segEnd.subtract(segStart);
        double segLength = delta.length();
        PlatformFrame frame = surface.getFrame();
        Vec3 platformVel = frame.velocityAt(segStart);
        Vec3 worldVel = new Vec3(incomingVelocity.x, incomingVelocity.y, incomingVelocity.z);
        Vec3 relVel = worldVel.subtract(platformVel);
        float initialSpeed = (float) relVel.length();
        boolean warheadBearing = hasWarheads();
        Level level = physicsLevel.getMcLevel();
        boolean canCarve = surface instanceof PlatformSection
                && !level.isClientSide()
                && MMServerConfig.projectileDestroyBlocks()
                && getProjectileType().getBlockDamageFactor() > 0f;

        // 步末恰好擦到平台表面时线段几乎为零长：查接触方块，带战斗部立即起爆，否则留给下子步穿过。
        if (!(segLength > 1e-6) || !Double.isFinite(segLength)) {
            if (warheadBearing) {
                BlockState state = surface.stateAt(surface.contactBlock(segStart, fallbackNormal));
                if (state != null && !state.isAir()) {
                    emitPlatformSurface(surfaceSink, segStart, fallbackNormal,
                            relVel.lengthSqr() > 1e-8 ? relVel.normalize() : new Vec3(0, -1, 0),
                            state, ProjectileSurfaceHit.Kind.BLOCK_ENTRY, mass, initialSpeed, 1.0);
                    if (canCarve && surface instanceof PlatformSection section) {
                        VoxelCarveProfile profile = buildTerrainCarveProfile(initialSpeed, true, carveSeed, state);
                        float impactR = Math.clamp(getProjectileType().getRadius() * 1.5f, 0.05f, 0.20f);
                        physicsLevel.getTerrainVoxels().carvePlatformSphere(section, frame.toLocal(segStart), impactR, profile);
                    }
                    return new TerrainTraversalResult(true, true, Vector3f.ZERO,
                            segStart, fallbackNormal, null, segStart, null);
                }
            }
            return TerrainTraversalResult.NO_HIT;
        }

        Vec3 worldDir = delta.scale(1.0 / segLength);
        Vec3 localStart = frame.toLocal(segStart);
        Vec3 localEnd = frame.toLocal(segEnd);
        Vec3 localDelta = localEnd.subtract(localStart);

        if (!Float.isFinite(initialSpeed) || initialSpeed <= 1e-3f) {
            BlockState state = surface.stateAt(surface.contactBlock(segStart, fallbackNormal));
            if (state == null || state.isAir()) return TerrainTraversalResult.NO_HIT;
            return new TerrainTraversalResult(true, true, Vector3f.ZERO,
                    segStart, fallbackNormal, null, segStart, null);
        }

        if (surface instanceof PlatformSection section) {
            return traceChunkPlatformSegment(physicsLevel.getTerrainVoxels(), section, frame,
                    segStart, segEnd, segLength, worldDir, localStart, localEnd, localDelta,
                    platformVel, relVel, initialSpeed, mass, carveSeed, warheadBearing, canCarve, surfaceSink);
        }

        float penCoeff = getPenetrationVelocityCoefficient();
        float incomingPen = penetrationAtSpeed(initialSpeed);
        float density = TrajectoryStep.NORMALIZED_DENSITY.getDensity(
                (float) segStart.x, (float) segStart.y, (float) segStart.z);
        ProjectilePath path = new ProjectilePath(getProjectileType(), mass, density, initialSpeed, incomingPen,
                getRemainingStableDistance(), coveredDistance);

        boolean[] hitAny = {false};
        boolean[] stopped = {false};
        double[] stopDist = {Double.NaN};
        double[] lastExitDist = {-1.0};
        Vec3[] firstEntryPoint = {null};
        Vec3[] firstEntryNormal = {null};
        Vec3[] lastExitNormal = {null};
        BlockState[] lastExitState = {null};
        float[] lastExitSpeed = {initialSpeed};
        double[] lastExitLoss = {0.0};

        BlockGetter.traverseBlocks(localStart, localEnd, null, (ctx, pos) -> {
            BlockState state = surface.stateAt(pos);
            if (state == null || state.isAir()) return null;
            List<AABB> boxes = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs();
            ProjectilePath.BlockRaySpan span = ProjectilePath.rayBlockSpan(localStart, localDelta, pos, boxes);
            if (span == null) return null;

            double entryDist = span.tEnter() * segLength;
            double exitDist = span.tExit() * segLength;
            Vec3 entryPoint = segStart.add(worldDir.scale(entryDist));
            Vec3 entryNormal = frame.toWorldDirection(span.enterNormal()).normalize();
            if (!hitAny[0]) {
                hitAny[0] = true;
                firstEntryPoint[0] = entryPoint;
                firstEntryNormal[0] = entryNormal;
            }

            if (warheadBearing) {
                emitPlatformSurface(surfaceSink, entryPoint, entryNormal, worldDir, state,
                        ProjectileSurfaceHit.Kind.BLOCK_ENTRY, mass, initialSpeed, 1.0);
                stopped[0] = true;
                stopDist[0] = entryDist;
                return Boolean.TRUE;
            }

            if (lastExitDist[0] >= 0.0 && entryDist > lastExitDist[0] + 1e-4) {
                Vec3 prevExitPoint = segStart.add(worldDir.scale(lastExitDist[0]));
                emitPlatformSurface(surfaceSink, prevExitPoint, lastExitNormal[0], worldDir, lastExitState[0],
                        ProjectileSurfaceHit.Kind.BLOCK_EXIT, mass, lastExitSpeed[0], lastExitLoss[0]);
            }

            path.airTo(entryDist);
            float entrySpeed = path.speed();
            float armor = ArmorUtil.getProjectileBlockArmor(EmptyBlockGetter.INSTANCE, state, BlockPos.ZERO);
            if (!Float.isFinite(armor) || armor == Float.MAX_VALUE || path.remaining <= 0) {
                if (lastExitDist[0] < 0.0 || entryDist > lastExitDist[0] + 1e-4) {
                    emitPlatformSurface(surfaceSink, entryPoint, entryNormal, worldDir, state,
                            ProjectileSurfaceHit.Kind.BLOCK_ENTRY, mass, entrySpeed, 1.0);
                }
                stopped[0] = true;
                stopDist[0] = entryDist;
                return Boolean.TRUE;
            }

            double beforePen = path.remaining;
            double stopAt = path.solidTo(exitDist, armor, ArmorUtil.projectileStabilityWeight(armor));
            double spanLen = stopAt - entryDist;
            double rate = spanLen > 0 ? (beforePen - path.remaining) / spanLen : Double.POSITIVE_INFINITY;
            double fraction = beforePen > 0 ? Math.min(1.0, 0.25 * rate / beforePen) : 1.0;
            double loss = penCoeff > 0 ? 1.0 - Math.pow(1.0 - fraction, 2.0 / penCoeff) : fraction;

            if (lastExitDist[0] < 0.0 || entryDist > lastExitDist[0] + 1e-4) {
                emitPlatformSurface(surfaceSink, entryPoint, entryNormal, worldDir, state,
                        ProjectileSurfaceHit.Kind.BLOCK_ENTRY, mass, entrySpeed, loss);
            }

            if (path.remaining <= 0) {
                stopped[0] = true;
                stopDist[0] = stopAt;
                return Boolean.TRUE;
            }

            lastExitDist[0] = exitDist;
            lastExitNormal[0] = frame.toWorldDirection(span.exitNormal()).normalize();
            lastExitState[0] = state;
            lastExitSpeed[0] = path.speed();
            lastExitLoss[0] = loss;
            return null;
        }, ctx -> Boolean.FALSE);

        if (!hitAny[0]) return TerrainTraversalResult.NO_HIT;

        if (!stopped[0]) {
            if (lastExitDist[0] >= 0.0 && lastExitDist[0] < segLength - 1e-4) {
                Vec3 exitPoint = segStart.add(worldDir.scale(lastExitDist[0]));
                emitPlatformSurface(surfaceSink, exitPoint, lastExitNormal[0], worldDir, lastExitState[0],
                        ProjectileSurfaceHit.Kind.BLOCK_EXIT, mass, lastExitSpeed[0], lastExitLoss[0]);
            }
            path.airTo(segLength);
        }

        setRemainingStableDistance((float) path.state);
        coveredDistance = (float) path.covered;
        if (penCoeff == 0) staticPenetration = stopped[0] ? 0 : (float) path.remaining;

        if (stopped[0]) {
            Vec3 stopPoint = segStart.add(worldDir.scale(stopDist[0]));
            return new TerrainTraversalResult(true, true, Vector3f.ZERO,
                    firstEntryPoint[0], firstEntryNormal[0], null, stopPoint, null);
        }

        float newSpeed = path.speed();
        if (!Float.isFinite(newSpeed) || newSpeed <= 1e-3f) {
            return new TerrainTraversalResult(true, true, Vector3f.ZERO,
                    firstEntryPoint[0], firstEntryNormal[0], null, segEnd, null);
        }
        double retention = newSpeed / initialSpeed;
        Vec3 newWorldVel = platformVel.add(relVel.scale(retention));
        return new TerrainTraversalResult(true, false,
                new Vector3f((float) newWorldVel.x, (float) newWorldVel.y, (float) newWorldVel.z),
                firstEntryPoint[0], firstEntryNormal[0], null, null, null);
    }

    /**
     * 物理线程：区块平台（{@link PlatformSection}）16³ 微体素穿甲与预测雕刻。
     * 局部坐标与世界坐标等距（刚体无缩放），切片穿深、双轴孔径门控及端口保留策略与普通地形保持一致。
     */
    private TerrainTraversalResult traceChunkPlatformSegment(
            PhysicsTerrainVoxels terrainVoxels,
            PlatformSection section,
            PlatformFrame frame,
            Vec3 segStart,
            Vec3 segEnd,
            double segLength,
            Vec3 worldDir,
            Vec3 localStart,
            Vec3 localEnd,
            Vec3 localDelta,
            Vec3 platformVel,
            Vec3 relVel,
            float initialSpeed,
            float mass,
            int carveSeed,
            boolean warheadBearing,
            boolean canCarve,
            @Nullable Consumer<ProjectileSurfaceHit> surfaceSink
    ) {
        Vec3 localDir = localDelta.scale(1.0 / segLength);
        float penCoeff = getPenetrationVelocityCoefficient();
        float incomingPen = penetrationAtSpeed(initialSpeed);
        float probeRadius = getTerrainProbeRadius();
        float density = TrajectoryStep.NORMALIZED_DENSITY.getDensity(
                (float) segStart.x, (float) segStart.y, (float) segStart.z);
        ProjectilePath path = new ProjectilePath(getProjectileType(), mass, density, initialSpeed, incomingPen,
                getRemainingStableDistance(), coveredDistance);

        boolean[] hitAny = {false};
        boolean[] stopped = {false};
        double[] stopDist = {Double.NaN};
        double[] lastExitDist = {-1.0};
        Vec3[] firstEntryPoint = {null};
        Vec3[] firstEntryNormal = {null};
        Vec3[] lastExitNormal = {null};
        BlockState[] lastExitState = {null};
        BlockState[] warheadSurface = {null};
        float[] lastExitSpeed = {initialSpeed};
        double[] lastExitLoss = {0.0};
        List<TraversedBlockSpan> blockSpans = canCarve && !warheadBearing ? new ArrayList<>(4) : null;

        terrainVoxels.walkPlatformSolidSlices(section, localStart, localEnd, probeRadius, slice -> {
            double entryDist = slice.startDistance();
            double exitDist = slice.endDistance();
            BlockPos primaryPos = slice.blockPos(0);
            BlockState primaryState = slice.blockState(0);
            Vec3 entryPoint = frame.toWorld(slice.entryPoint());
            Vec3 entryNormal = frame.toWorldDirection(
                    ProjectileSurfaceTrace.normal(slice.entryPoint(), primaryPos, primaryState, localDir, true)).normalize();

            if (!hitAny[0]) {
                hitAny[0] = true;
                firstEntryPoint[0] = entryPoint;
                firstEntryNormal[0] = entryNormal;
            }

            if (warheadBearing) {
                warheadSurface[0] = primaryState;
                emitPlatformSurface(surfaceSink, entryPoint, entryNormal, worldDir, primaryState,
                        ProjectileSurfaceHit.Kind.BLOCK_ENTRY, mass, initialSpeed, 1.0);
                stopped[0] = true;
                stopDist[0] = entryDist;
                return false;
            }

            if (lastExitDist[0] >= 0.0 && entryDist > lastExitDist[0] + 1e-4) {
                Vec3 prevExitPoint = segStart.add(worldDir.scale(lastExitDist[0]));
                emitPlatformSurface(surfaceSink, prevExitPoint, lastExitNormal[0], worldDir, lastExitState[0],
                        ProjectileSurfaceHit.Kind.BLOCK_EXIT, mass, lastExitSpeed[0], lastExitLoss[0]);
            }

            path.airTo(entryDist);
            float sliceEntrySpeed = path.speed();
            double cost = 0.0;
            double weight = 0.0;
            for (int idx = 0; idx < slice.entryCount(); idx++) {
                float armor = ArmorUtil.getProjectileBlockArmor(EmptyBlockGetter.INSTANCE, slice.blockState(idx), BlockPos.ZERO);
                if (!Float.isFinite(armor) || armor == Float.MAX_VALUE || path.remaining <= 0) {
                    if (lastExitDist[0] < 0.0 || entryDist > lastExitDist[0] + 1e-4) {
                        emitPlatformSurface(surfaceSink, entryPoint, entryNormal, worldDir, primaryState,
                                ProjectileSurfaceHit.Kind.BLOCK_ENTRY, mass,
                                incomingPen > 0 ? sliceEntrySpeed : initialSpeed, 1.0);
                    }
                    stopped[0] = true;
                    stopDist[0] = entryDist;
                    return false;
                }
                int count = slice.solidVoxelCount(idx);
                cost += (double) armor * count;
                if (path.state > 0) weight += ArmorUtil.projectileStabilityWeight(armor) * count;
            }
            cost /= slice.footprintVoxelCount();
            weight /= slice.footprintVoxelCount();
            double beforePen = path.remaining;
            double stopAt = path.solidTo(exitDist, cost, weight);
            double spanLen = stopAt - entryDist;
            double rate = spanLen > 0 ? (beforePen - path.remaining) / spanLen : Double.POSITIVE_INFINITY;
            double fraction = beforePen > 0 ? Math.min(1.0, 0.25 * rate / beforePen) : 1.0;
            double loss = penCoeff > 0 ? 1.0 - Math.pow(1.0 - fraction, 2.0 / penCoeff) : fraction;

            if (lastExitDist[0] < 0.0 || entryDist > lastExitDist[0] + 1e-4) {
                emitPlatformSurface(surfaceSink, entryPoint, entryNormal, worldDir, primaryState,
                        ProjectileSurfaceHit.Kind.BLOCK_ENTRY, mass, sliceEntrySpeed, loss);
            }

            if (path.remaining > 0) {
                recordBlockSpans(blockSpans, slice, entryDist, exitDist, sliceEntrySpeed, false);
                lastExitDist[0] = exitDist;
                lastExitNormal[0] = frame.toWorldDirection(
                        ProjectileSurfaceTrace.normal(localStart.add(localDir.scale(exitDist)),
                                primaryPos, primaryState, localDir, false)).normalize();
                lastExitState[0] = primaryState;
                lastExitSpeed[0] = path.speed();
                lastExitLoss[0] = loss;
                return true;
            }

            recordBlockSpans(blockSpans, slice, entryDist, stopAt, sliceEntrySpeed, true);
            stopped[0] = true;
            stopDist[0] = stopAt;
            return false;
        });

        if (!hitAny[0]) return TerrainTraversalResult.NO_HIT;

        if (!stopped[0]) {
            if (lastExitDist[0] >= 0.0 && lastExitDist[0] < segLength - 1e-4) {
                Vec3 exitPoint = segStart.add(worldDir.scale(lastExitDist[0]));
                emitPlatformSurface(surfaceSink, exitPoint, lastExitNormal[0], worldDir, lastExitState[0],
                        ProjectileSurfaceHit.Kind.BLOCK_EXIT, mass, lastExitSpeed[0], lastExitLoss[0]);
            }
            path.airTo(segLength);
        }

        setRemainingStableDistance((float) path.state);
        coveredDistance = (float) path.covered;
        if (penCoeff == 0) staticPenetration = stopped[0] ? 0 : (float) path.remaining;

        if (canCarve) {
            if (warheadBearing) {
                VoxelCarveProfile profile = buildTerrainCarveProfile(initialSpeed, true, carveSeed, warheadSurface[0]);
                float impactR = Math.clamp(getProjectileType().getRadius() * 1.5f, 0.05f, 0.20f);
                Vec3 localStop = localStart.add(localDir.scale(stopDist[0]));
                terrainVoxels.carvePlatformSphere(section, localStop, impactR, profile);
            } else if (blockSpans != null) {
                float blockDamageFactor = getProjectileType().getBlockDamageFactor();
                for (TraversedBlockSpan span : blockSpans) {
                    double drilledDepth = span.exitDist - span.entryDist;
                    if (drilledDepth < TERRAIN_MIN_DRILL_DEPTH) continue;

                    float blockDurability = DamageUtil.getMaxBlockDurability(
                            EmptyBlockGetter.INSTANCE, span.state, BlockPos.ZERO);
                    if (blockDurability <= 0f) continue;

                    float effectiveBlockDamage = damageAtSpeed(span.entrySpeed) * blockDamageFactor;
                    float damageRatio = effectiveBlockDamage / blockDurability;
                    if (!Float.isFinite(damageRatio) || damageRatio < TERRAIN_MIN_CARVE_DAMAGE_RATIO) continue;

                    float entryR = computeTerrainCarveEntryRadius(damageRatio);
                    float exitR = span.stoppedInside
                            ? entryR
                            : Math.min(TERRAIN_MAX_EXIT_RADIUS, entryR * TERRAIN_SPALL_EXIT_MULTIPLIER);
                    VoxelCarveProfile profile = buildTerrainCarveProfile(span.entrySpeed, false, carveSeed, span.state);

                    boolean openEnd = !stopped[0] && span.exitDist >= segLength - 1e-6;
                    double carveTo = openEnd ? span.exitDist - 1.0 / 16 : span.exitDist;
                    if (carveTo <= span.entryDist + 1e-6) continue;
                    Vec3 carveStart = localStart.add(localDir.scale(span.entryDist));
                    Vec3 carveEnd = localStart.add(localDir.scale(carveTo));
                    terrainVoxels.carvePlatformCone(section, carveStart, carveEnd, entryR, exitR, profile);
                }
            }
        }

        if (stopped[0]) {
            Vec3 stopPoint = segStart.add(worldDir.scale(stopDist[0]));
            return new TerrainTraversalResult(true, true, Vector3f.ZERO,
                    firstEntryPoint[0], firstEntryNormal[0], null, stopPoint, null);
        }

        float newSpeed = path.speed();
        if (!Float.isFinite(newSpeed) || newSpeed <= 1e-3f) {
            return new TerrainTraversalResult(true, true, Vector3f.ZERO,
                    firstEntryPoint[0], firstEntryNormal[0], null, segEnd, null);
        }
        double retention = newSpeed / initialSpeed;
        Vec3 newWorldVel = platformVel.add(relVel.scale(retention));
        return new TerrainTraversalResult(true, false,
                new Vector3f((float) newWorldVel.x, (float) newWorldVel.y, (float) newWorldVel.z),
                firstEntryPoint[0], firstEntryNormal[0], null, null, null);
    }

    /** 物理线程为移动平台接触发布表面表现数据，口径与原版地形表面追踪一致。 */
    private void emitPlatformSurface(
            @Nullable Consumer<ProjectileSurfaceHit> surfaceSink,
            Vec3 point, Vec3 normal, Vec3 direction, BlockState material,
            ProjectileSurfaceHit.Kind kind, float mass, float speed, double lossFraction
    ) {
        if (surfaceSink == null || material == null || material.isAir()) return;
        double energy = SimulationScale.current().kineticEnergy(mass, (double) speed * speed);
        double strength = ProjectileSurfaceHit.intensity(energy, lossFraction, false, hasWarheads());
        if (strength <= 0.0) return;
        int tier = ProjectileSurfaceHit.tier(strength);
        surfaceSink.accept(new ProjectileSurfaceHit(point, normal, direction, material, kind,
                tier, ProjectileSurfaceHit.scale(strength, tier), getId()));
    }

    private static void recordBlockSpans(
            @Nullable List<TraversedBlockSpan> spans,
            VoxelRaySlice slice,
            double startDist,
            double endDist,
            float entrySpeed,
            boolean stoppedInside
    ) {
        if (spans == null || endDist <= startDist) return;
        int entries = slice.entryCount();
        for (int idx = 0; idx < entries; idx++) {
            BlockPos bp = slice.blockPos(idx);
            TraversedBlockSpan existing = null;
            for (int j = spans.size() - 1; j >= 0; j--) {
                if (spans.get(j).pos.equals(bp)) {
                    existing = spans.get(j);
                    break;
                }
            }
            if (existing != null) {
                if (endDist > existing.exitDist) existing.exitDist = endDist;
                if (stoppedInside) existing.stoppedInside = true;
            } else {
                TraversedBlockSpan span = new TraversedBlockSpan(
                        bp.immutable(), slice.blockState(idx), startDist, endDist, entrySpeed);
                span.stoppedInside = stoppedInside;
                spans.add(span);
            }
        }
    }

    /** 探测半径（米）：小口径（<30mm）用中心细线可钻小孔，中大口径按弹体半径感知孔壁阻力。 */
    private float getTerrainProbeRadius() {
        float caliberMm = getCaliber();
        if (caliberMm < 30f) return 0f;
        return Math.clamp(getProjectileType().getRadius() * 1.4f, 0.04f, 0.25f);
    }

    /**
     * 按弹种类型、口径、瞬时穿行速度与战斗部属性构造微体素雕刻视觉轮廓（焦黑 {@code scorch} + 红热 {@code heat}）。
     * <ul>
     *   <li><b>战斗部/高爆/破甲/燃烧弹</b>：强焦黑（{@code 0.60~0.90}）与高余热（{@code 0.55~0.95}），
     *       爆炸类随最大近场半径平滑增强，破甲/燃烧/反坦克导弹弹种附加高温射流余热；</li>
     *   <li><b>高速大口径动能/穿甲弹</b>：轻武器（{@code <= 14mm}，如 7.62mm/12.7mm）与低速弹保持冷动能原材质断口；
     *       20mm 及以上机炮与高初速穿甲弹（30mm AP、50~100mm APCBC、120/125mm APFSDS）按速度与口径
     *       平滑映射摩擦焦痕（{@code 0.15~0.40}）与红热发光（{@code 0.45~0.85}）。</li>
     * </ul>
     */
    private VoxelCarveProfile buildTerrainCarveProfile(
            float impactSpeed, boolean warheadBearing, int carveSeed, @Nullable BlockState hitState
    ) {
        boolean coldSurface = hitState != null && ExplosionInstance.isColdSurfaceBlock(hitState);
        boolean isShapedOrIncendiary = hasProjectileTagPath("heat", "heatfs", "atgm", "incendiary", "thermobaric");
        boolean isExplosive = warheadBearing
                || MMDamageTypes.BLAST.equals(projectileType.getDamageType())
                || hasProjectileTagPath("he", "hesh");
        float caliberMm = getCaliber();
        VoxelSurfaceStyle surface = resolveProjectileSurfaceStyle(hitState, caliberMm, isExplosive, isShapedOrIncendiary);

        if (isExplosive || isShapedOrIncendiary) {
            float maxNearRadius = 0f;
            for (WorldEffect effect : projectileType.getWarheads()) {
                if (effect instanceof ExplosionWorldEffect exp) {
                    maxNearRadius = Math.max(maxNearRadius, exp.params().nearRadius());
                }
            }
            float radiusNorm = Math.clamp((maxNearRadius - 1.0f) / 3.0f, 0f, 1f);
            float scorch = coldSurface ? 0f : (isExplosive ? (0.75f + 0.15f * radiusNorm) : 0.60f);
            float heat = coldSurface ? 0f : (isExplosive
                    ? Math.min(0.95f, 0.55f + 0.20f * radiusNorm + (isShapedOrIncendiary ? 0.15f : 0f))
                    : 0.85f);
            return new VoxelCarveProfile(TERRAIN_CARVE_ROUGHNESS, carveSeed, scorch, heat, surface,
                    VoxelCarveProfile.ImpactEffects.NONE);
        }

        // 动能穿甲路径：轻武器（<= 14mm）与低速弹（<= 450 m/s）保持冷动能断口
        float caliberGate = Math.clamp((caliberMm - 14f) / 10f, 0f, 1f);
        float referenceSpeed = SimulationScale.current().referenceSpeed(impactSpeed);
        float speedGate = Math.clamp((referenceSpeed - 450f) / 200f, 0f, 1f);
        float gate = caliberGate * speedGate;
        if (gate <= 0f) {
            return VoxelCarveProfile.rough(TERRAIN_CARVE_ROUGHNESS, carveSeed).withSurface(surface)
                    .withImpactEffects(VoxelCarveProfile.ImpactEffects.NONE);
        }

        float speedFactor = Math.clamp((referenceSpeed - 600f) / 1000f, 0f, 1f);
        float caliberFactor = Math.clamp((caliberMm - 20f) / 80f, 0f, 1f);
        float intensity = 0.70f * speedFactor + 0.30f * caliberFactor;
        if (hasProjectileTagPath("apfsds")) {
            // 脱壳穿甲杆弹芯直径偏细但比动能极高，补偿摩擦热强度
            intensity += 0.20f;
        }
        intensity = Math.clamp(intensity, 0f, 1f);

        float scorch = coldSurface ? 0f : Math.clamp(gate * (0.15f + 0.25f * intensity), 0f, 1f);
        float heat = coldSurface ? 0f : Math.clamp(gate * (0.45f + 0.40f * intensity), 0f, 1f);
        return new VoxelCarveProfile(TERRAIN_CARVE_ROUGHNESS, carveSeed, scorch, heat, surface,
                VoxelCarveProfile.ImpactEffects.NONE);
    }

    /**
     * 按弹径、弹种与命中方块材质解析穿孔切面风格：
     * 轻武器小口径（&lt;20mm）与金属目标保持紧致 {@link VoxelSurfaceStyle#STANDARD}，
     * 中大口径爆炸弹打砖石取 {@link VoxelSurfaceStyle#BLOCKY}，中大口径穿甲弹打砖石/木土取 {@link VoxelSurfaceStyle#CHIPPED}。
     */
    private static VoxelSurfaceStyle resolveProjectileSurfaceStyle(
            @Nullable BlockState hitState, float caliberMm, boolean isExplosive, boolean isShapedOrIncendiary
    ) {
        if (hitState == null) return VoxelSurfaceStyle.STANDARD;
        if (caliberMm < 20f && !isExplosive && !isShapedOrIncendiary) {
            return VoxelSurfaceStyle.STANDARD;
        }
        VoxelSurfaceStyle materialStyle = ExplosionInstance.resolveExplosionSurfaceStyle(hitState);
        if (materialStyle == VoxelSurfaceStyle.STANDARD) {
            return VoxelSurfaceStyle.STANDARD;
        }
        if (materialStyle == VoxelSurfaceStyle.BLOCKY && !isExplosive) {
            return VoxelSurfaceStyle.CHIPPED;
        }
        return materialStyle;
    }

    /** 检查弹种标签路径是否以给定弹药分类名结尾（如 {@code ammo/apfsds}、{@code ammo/heat}）。 */
    private boolean hasProjectileTagPath(String... names) {
        List<ResourceLocation> tags = projectileType.getTags();
        if (tags == null || tags.isEmpty()) return false;
        for (ResourceLocation tag : tags) {
            String path = tag.getPath();
            for (String name : names) {
                if (path.equals(name) || path.endsWith("/" + name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 根据单块破坏比 {@code R_d = damage(v) × block_damage_factor / blockDurability} 与弹体口径计算入口挖掘半径（米）。
     * <ul>
     *   <li>{@code R_d <= 1.0}：按 {@code R_d^0.55} 平滑增长（截面积近似正比于破坏力/耐久）；</li>
     *   <li>{@code R_d > 1.0}：按对数继续扩孔，触发中心方块崩塌并自然撕裂邻块边缘；</li>
     *   <li>下限不低于弹体口径，上限受口径倍率与全局上限双重约束。</li>
     * </ul>
     */
    private float computeTerrainCarveEntryRadius(float damageRatio) {
        float caliberRadius = getProjectileType().getRadius();
        float damageRadius;
        if (damageRatio <= 1.0f) {
            damageRadius = (float) (TERRAIN_DAMAGE_RADIUS_AT_UNIT * Math.pow(damageRatio, TERRAIN_DAMAGE_RADIUS_EXPONENT));
        } else {
            damageRadius = TERRAIN_DAMAGE_RADIUS_AT_UNIT
                    + TERRAIN_DAMAGE_RADIUS_LOG_SCALE * (float) Math.log1p(damageRatio - 1.0);
        }
        float maxByCaliber = Math.min(TERRAIN_MAX_ENTRY_RADIUS,
                caliberRadius * TERRAIN_CALIBER_MAX_RADIUS_MULT + TERRAIN_CALIBER_MAX_RADIUS_BASE);
        float minByCaliber = Math.max(TERRAIN_MIN_CARVE_RADIUS, caliberRadius * 1.15f);
        float upper = Math.max(minByCaliber, maxByCaliber);
        return Math.clamp(Math.max(minByCaliber, damageRadius), TERRAIN_MIN_CARVE_RADIUS, upper);
    }

    /**
     * 对一格完整材料做独立的穿透判定与可选方块破坏，调用方负责按方块去重。
     * 物理步中的实际路径、残孔和表面事件由 {@link #traceFlightSegment} 处理。
     *
     * @param level               维度
     * @param blockPos            命中方块坐标
     * @param blockState          方块状态（调用方预先获取）
     * @param hitVelocity         本次命中前的 SoA 速度（m/s）
     * @return AfterHitResult — passThrough(速率保留率) / DESTROYED
     */
    public AfterHitResult onTerrainHit(
        Level level, BlockPos blockPos, BlockState blockState, Vector3f hitVelocity
    ) {
        // 获取方块等效护甲（mm RHA）
        float blockArmor = ArmorUtil.getProjectileBlockArmor(level, blockState, blockPos);
        if (!Float.isFinite(blockArmor) || blockArmor == Float.MAX_VALUE) {
            if (getPenetrationVelocityCoefficient() == 0) staticPenetration = 0;
            return AfterHitResult.DESTROYED;
        }
        float currentSpeed = hitVelocity.length();
        float currentPenetration = penetrationAtSpeed(currentSpeed);

        ProjectilePath path = new ProjectilePath(getProjectileType(), getMass(), 0, currentSpeed,
                currentPenetration, getRemainingStableDistance(), coveredDistance);
        path.solidTo(1, blockArmor, path.state > 0 ? ArmorUtil.projectileStabilityWeight(blockArmor) : 0);
        setRemainingStableDistance((float) path.state);
        coveredDistance = (float) path.covered;
        double left = path.remaining;
        float penCoeff = getPenetrationVelocityCoefficient();
        if (penCoeff == 0) staticPenetration = (float) left;
        if (left > 0) {
            float newSpeed = Penetration.exitSpeed(currentSpeed, currentPenetration, left, penCoeff);
            if (!Float.isFinite(newSpeed) || newSpeed <= 0f) return AfterHitResult.DESTROYED;
            float velocityRetention = newSpeed / Math.max(currentSpeed, 0.001f);

            // 方块破坏判定（服务端）
            if (!level.isClientSide() && MMServerConfig.projectileDestroyBlocks()
                    && getProjectileType().getBlockDamageFactor() > 0) {
                float damage = damageAtSpeed(currentSpeed);
                float blockDurability = DamageUtil.getMaxBlockDurability(
                        EmptyBlockGetter.INSTANCE, blockState, BlockPos.ZERO);
                if (blockDurability > 0 && getProjectileType().getBlockDamageFactor() * damage > blockDurability) {
                    SparkLevel.submitDeduplicatedTask(level, blockPos.toShortString(), PPhase.PRE,
                            () -> level.destroyBlock(blockPos, false));
                }
            }
            // 有战斗部 → 视作无穿透，命中即停止（起爆由 ProjectileManager 入队）
            if (hasWarheads()) return AfterHitResult.DESTROYED;

            return AfterHitResult.passThrough(velocityRetention, hitVelocity);
        }

        // 无法穿透 → 销毁
        return AfterHitResult.DESTROYED;
    }

    /**
     * 物理线程处理零件或 BFHurtTarget（非 Entity）命中。同步执行 BFDamageApi 管线。
     * <p>
     * 调用方负责在调用前过滤掉 {@code MMVehicleEntity} 和 {@code MMProjectileEntity}
     * （它们是实体身份代理，不应重复触发物理命中）。
     *
     * @param target              命中目标（SubPart 或其他 BFHurtTarget）
     * @param hitVel              本次命中前的 SoA 速度（m/s）
     * @param hitPoint            命中点世界坐标
     * @param hitNormal           命中面法线
     * @param hitBox              命中的碰撞箱（SubPart 命中时有值，否则 null）
     * @return AfterHitResult — passThrough / DESTROYED / ricochet
     */
    public AfterHitResult onPartHit(
        BFHurtTarget target, Vec3 hitVel, Vec3 hitPoint, Vec3 hitNormal,
        @Nullable HitBox hitBox
    ) {
        BFDamageExtensions exts = getProjectileType().getBaseExtensions();

        if (hitBox != null) exts.set(MMDamageExtensions.HIT_BOX, hitBox);
        if (target instanceof SubPart part) {
            exts.set(MMDamageExtensions.HIT_PHYSICAL_THICKNESS, part.armorThicknessMm(hitBox));
            if (!armorSpall && hitBox != null && hitBox.subPart == part && part.part instanceof RegularPart
                    && !part.level.isClientSide()) {
                var center = new Vec3d();
                part.body.getPhysicsLocationDp(center);
                var rotation = part.body.getPhysicsRotation(null);
                var offset = hitPoint.subtract(center.x, center.y, center.z);
                var point = MyQuaternion.rotateInverse(rotation, PhysicsHelperKt.toBVector3f(offset), null);
                var direction = MyQuaternion.rotateInverse(rotation, PhysicsHelperKt.toBVector3f(hitVel.normalize()), null);
                var normal = MyQuaternion.rotateInverse(rotation, PhysicsHelperKt.toBVector3f(hitNormal), null);
                var contact = HitDecal.Contact.freeze(new Vec3(point.x, point.y, point.z),
                        new Vec3(direction.x, direction.y, direction.z), new Vec3(normal.x, normal.y, normal.z));
                if (contact != null) exts.set(MMDamageExtensions.DECAL_CONTACT, contact);
            }
        } else if (hitBox != null) {
            exts.set(MMDamageExtensions.HIT_PHYSICAL_THICKNESS, hitBox.getAttr().getThickness());
        }

        BFDamageContext ctx = buildHurtContext(getLevel(), damageAtSpeed((float) hitVel.length()),
                hitVel, hitPoint, hitNormal, exts);
        dealDamage(target, ctx);
        // 有战斗部 → 视作无穿透，动能判定完成后停止（起爆由 ProjectileManager 入队）
        return hasWarheads() ? AfterHitResult.DESTROYED : consumePendingHitResult();
    }

    /**
     * 处理实体命中。委托 BFDamageApi 管线，异步完成后由 BFDamageHandler 回调写入结果。
     * <p>
     * 先通过 {@link BFDamageApi#resolveHitTarget} 决议实际目标：
     * <ul>
     *   <li>决议到非实体 BFHurtTarget（如 SubPart）→ 同步管线，立即返回结果</li>
     *   <li>决议到 Entity 或非协议实体 → 异步管线，暂停投射物，提交主线程执行伤害</li>
     *   <li>决议失败 → 假阳性，返回 null（继续飞行）</li>
     * </ul>
     * <p>
     * 调用方应在下一帧通过 {@link #consumePendingHitResult()} 消费异步结果。
     *
     * @param level               维度
     * @param entity              命中实体
     * @param hitVel              本次命中前的 SoA 速度（m/s），异步结算也使用此值
     * @param hitPoint            命中点世界坐标
     * @param hitNormal           命中面法线
     * @return AfterHitResult — 同步路径返回即时结果；异步路径返回 null，结果由回调链写入 pendingHitResult
     */
    @Nullable
    public AfterHitResult onEntityHit(
        Level level, Entity entity, Vec3 hitVel, Vec3 hitPoint, Vec3 hitNormal
    ) {
        float currentDamage = damageAtSpeed((float) hitVel.length());

        // 协议实体先决议实际命中目标
        if (BFDamageApi.isProtocolAware(entity)) {
            BFHitResolveResult resolved = BFDamageApi.resolveHitTarget(
                    entity, hitPoint, hitVel.scale(1.0 / 20.0));
            if (resolved == null) return null; // 假阳性，继续飞行

            BFHurtTarget rt = resolved.actualTarget();

            // 决议到非实体 BFHurtTarget → 同步管线，立即返回
            if (!(rt instanceof Entity)) {
                BFDamageExtensions exts = getProjectileType().getBaseExtensions();
                BFDamageContext ctx = buildHurtContext(level, currentDamage,
                        hitVel, resolved.correctedHitPoint(), resolved.correctedHitNormal(), exts);
                dealDamage(rt, ctx);
                // 有战斗部 → 视作无穿透，动能判定完成后停止（起爆由 ProjectileManager 入队）
                if (hasWarheads()) return AfterHitResult.DESTROYED;
                return consumePendingHitResult();
            }
        }

        // 异步管线：捕获当前弹道参数，提交主线程构造上下文并执行伤害
        float entityLos = getStableDistance() > 0 ? entityPathMm(entity, hitPoint, hitVel) : 0;
        asyncHitComplete = false;
        setHitPending(true);
        SparkLevel.submitImmediateTask(level, PPhase.POST,
                () -> {
                    if (entity instanceof LivingEntity livingEntity)
                        livingEntity.invulnerableTime = 0;

                    BFDamageExtensions exts = getProjectileType().getBaseExtensions();
                    exts.set(MMDamageExtensions.HIT_PHYSICAL_THICKNESS, entityLos);
                    BFDamageContext ctx = buildHurtContext(level, currentDamage,
                            hitVel, hitPoint, hitNormal, exts);
                    dealDamage(entity, ctx);

                    // 有战斗部 → 视作无穿透：先把起爆请求追加在本次动能伤害之后，再强制销毁
                    if (hasWarheads()) {
                        setPendingHitResult(AfterHitResult.DESTROYED);
                        ObjectManager.getOrCreateProjectileManager(level)
                                .enqueueWarheadDetonation(this, hitPoint);
                    }
                    if (getPendingHitResult() == null) {
                        setPendingHitResult(AfterHitResult.passThrough(1f, PhysicsHelperKt.toBVector3f(hitVel)));
                    }
                    asyncHitComplete = true;
                });
        return null;
    }

    // ==================== 弹道参数快捷委托（全部委托至 ProjectileType） ====================

    /** @return 本弹种的战斗部效果列表（空列表 = 纯动能弹） */
    public List<WorldEffect> getWarheads() {
        return getProjectileType().getWarheads();
    }

    /**
     * 本弹种是否携带战斗部效果。
     * <p>
     * 有战斗部时命中结果一律视作<b>无穿透</b>：先照常完成动能击穿 / 伤害判定，
     * 随后在命中点执行全部战斗部效果，最后销毁投射物（起爆由
     * {@link ProjectileManager} 入队、主线程冲刷）。
     *
     * @return true 表示至少有一个战斗部效果
     */
    public boolean hasWarheads() {
        return !getWarheads().isEmpty();
    }

    public float getMass()            { return getProjectileType().getMass(); }
    public float getGravityFactor()   { return getProjectileType().getGravityFactor(); }
    public float getDragFactor()      { return getProjectileType().getDragFactor(); }
    public float getBaseVelocity()    { return getProjectileType().getBaseVelocity(); }
    public float getBasePenetration() { return getProjectileType().getBasePenetration(); }
    public float getBaseDamage()      { return getProjectileType().getBaseDamage(); }
    public float getBaseAccuracyMil() { return getProjectileType().getBaseAccuracyMil(); }
    public float getPenetrationVelocityCoefficient() {
        return getProjectileType().getPenetrationVelocityCoefficient();
    }
    public float getDamageVelocityCoefficient() {
        return getProjectileType().getDamageVelocityCoefficient();
    }
    public float getRadius()          { return getProjectileType().getRadius(); }

    /** 口径（mm），供跳弹/碾压判定等使用 */
    public float getCaliber()         { return getProjectileType().getCaliber(); }

    /** 稳定距离（mm），0 = 无限稳定 */
    public float getStableDistance()   { return getProjectileType().getStableDistance(); }
    /** 失稳后穿深保留因子（0~1） */
    public float getUnstablePenFactor(){ return getProjectileType().getUnstablePenFactor(); }

    /** 当前是否已失稳（稳定距离耗尽） */
    public boolean isCurrentlyUnstable() {
        return getStableDistance() > 0 && getRemainingStableDistance() <= 0;
    }

    /**
     * @return 当前速率（速度矢量的模长，单位 m/s）
     */
    public float getSpeed() {
        return getVelocity().length();
    }

    /**
     * 获取归一化的运动方向。
     * 当速度接近零时回退到 {@link #getFrontVector()} 作为方向。
     *
     * @return 归一化方向矢量
     */
    public Vector3f getDirection() {
        Vector3f vel = getVelocity();
        if (vel.lengthSquared() < 1e-12f) return getFrontVector();
        return vel.normalize();
    }

    // ========== 速度-伤害模型 ==========

    /**
     * 计算当前速度下的有效穿深（mm RHA）。
     * <p>
     * 物理线程与主线程按当前速度求基础穿深，乘以路径对应的失稳效率。
     * <p>
     * 当 {@code penetrationVelocityCoefficient} 为 0 时读取弹体的独立余额。
     *
     * @return 有效穿深（mm RHA）
     */
    public float calculateCurrentPenetration() {
        return penetrationAtSpeed(getSpeed()) * penetrationEfficiency();
    }

    /**
     * 主线程或物理线程按本次命中速度读取未计目标修正的穿深。
     *
     * @param speed 速率，米每秒
     * @return 可用穿深，mm RHA
     */
    private float penetrationAtSpeed(float speed) {
        float k = getPenetrationVelocityCoefficient();
        return Penetration.atSpeed(speed, getBaseVelocity(), k == 0 ? staticPenetration : getBasePenetration(), k);
    }

    /**
     * 计算当前速度下的有效伤害值。
     * <p>
     * 公式：{@code effective = baseDamage × (speed / baseVelocity)^coefficient}
     * <p>
     * 当 {@code damageVelocityCoefficient} 为 0 时退化到基准值。
     *
     * @return 有效伤害值
     */
    public float calculateCurrentDamage() {
        return damageAtSpeed(getSpeed());
    }

    private float damageAtSpeed(float speed) {
        float coeff = getDamageVelocityCoefficient();
        if (Math.abs(coeff) < 1e-6f) return getBaseDamage();
        float baseV = Math.max(getBaseVelocity(), 1e-6f);
        return getBaseDamage() * (float) Math.pow(speed / baseV, coeff);
    }

    // ========== 伤害发起 ==========

    /**
     * 向目标发起协议伤害，并将自身注入为 {@link BFDamageHandler}。
     * <p>
     * 上下文由调用方在调用前构造（含 HIT_BOX、物理厚度、稳定性判定等），
     * 此方法仅执行 BF 管线 + 击退 + 玩家命中冲击包。
     * <p>
     * 穿甲管线完成后，BallisticsFramework 自动回调 {@link #onPenetrated} / {@link #onBlocked} /
     * {@link #onRicochet} 等，将命中结果写入 {@link #setPendingHitResult(AfterHitResult)}。
     *
     * @param target 伤害目标（BFHurtTarget / Entity 等）
     * @param ctx    已构造的命中上下文（含稳定性折减、HIT_BOX、物理厚度等）
     * @return 实际造成的伤害量
     */
    public float dealDamage(Object target, BFDamageContext ctx) {
        // 执行伤害管线（before* 回调已在 hurt 前写入 IMPULSE）
        float dmg = BFDamageHandler.super.dealDamage(target, ctx);

        // 对实体直接施加击退（SubPart 由延迟任务读取 IMPULSE 自处理）
        if (target instanceof Entity entity) {
            float impulse = ctx.extensions().get(BFDamageExtensions.IMPULSE);
            if (impulse > 1e-6f) {
                // 沿弹丸入射方向推离；质量折算、m/s → 方块/tick 换算与击退抗性都在 KnockbackUtil 内
                KnockbackUtil.applyImpulse(entity, impulse, ctx.hitVelocity());
            }
        }

        return dmg;
    }

    // ========== 私有辅助 ==========

    /**
     * 构造带 handler 的 {@link BFDamageContext}，内含稳定性判定与原始穿深保留。
     * <p>
     * 命中线程按接触速度冻结基础余额，穿深判定采用本层入口的效率。
     * <p>
     * 伤害源按原版箭矢的两层口径构造：{@code directEntity} 是本弹的实体投影（可能尚未创建），
     * {@code causingEntity} 是 {@link #owner}。归属在这里落地——实体受伤的记功与仇恨、
     * 零件侧 {@code SubPartDamageEvent} 携带的上下文、以及被这一发打爆的弹药架的殉爆归属，
     * 全都经这条 {@link DamageSource} 传递。
     *
     * @param level     维度（用于按弹种伤害类型构造 DamageSource）
     * @param damage    伤害量（已按速度衰减的当前值）
     * @param hitVel    命中速度矢量（MC Vec3，m/s）
     * @param hitPoint  命中点世界坐标
     * @param hitNormal 命中面法线
     * @param exts      扩展容器
     * @return 已注入当前投射物为 handler 的上下文
     */
    public BFDamageContext buildHurtContext(Level level, float damage,
                                             Vec3 hitVel, Vec3 hitPoint, Vec3 hitNormal,
                                             BFDamageExtensions exts) {
        float originalPen = penetrationAtSpeed((float) hitVel.length());
        float effectivePen = originalPen * penetrationEfficiency();
        exts.set(MMDamageExtensions.ORIGINAL_PENETRATION, originalPen);
        exts.set(MMDamageExtensions.RESIDUAL_PENETRATION, originalPen);

        return BFDamageContext.builder()
                .source(level.damageSources().source(getProjectileType().getDamageType(), getProxyEntity(), owner))
                .baseDamage(damage)
                .penetration(effectivePen)
                .hitVelocity(hitVel)
                .hitPoint(hitPoint)
                .hitNormal(hitNormal)
                .extensions(exts)
                .build()
                .withHandler(this);
    }

    /**
     * 物理线程或主线程在承伤前冻结本层余额，避免承伤改变目标装甲和修正项。
     * 目标修正作用于本层，按命中效率将防护换算为基础余额消耗。
     *
     * @param ctx 当前接触上下文
     * @param modified 目标修正后的穿深，mm RHA
     * @param armor 目标等效防护，mm RHA
     */
    private void preparePenetration(BFDamageContext ctx, float modified, float armor) {
        float incoming = ctx.extensions().get(MMDamageExtensions.ORIGINAL_PENETRATION);
        // BF 的穿戴护甲与本体可共享扩展表。每层从上层余额支出，整次冲量按首次入射速度计算。
        float available = ctx.extensions().get(MMDamageExtensions.RESIDUAL_PENETRATION);
        float left = Penetration.afterContact(available, incoming, ctx.penetration(), modified, armor);
        ctx.extensions().set(MMDamageExtensions.RESIDUAL_PENETRATION, left);
        float speed = (float) ctx.hitVelocity().length();
        float exit = Penetration.exitSpeed(speed, incoming, left, getPenetrationVelocityCoefficient());
        ctx.extensions().set(BFDamageExtensions.IMPULSE, SimulationScale.current().momentum(getMass(), speed - exit));
        recordImpactEnergy(ctx, exit);
    }

    /**
     * 物理线程或主线程在主穿透回调提交一次续飞结果。碾压、破片只承担目标反馈。
     *
     * @param ctx 承伤前已记录入射与出射穿深的上下文
     */
    private void finishPenetration(BFDamageContext ctx) {
        float incoming = ctx.extensions().get(MMDamageExtensions.ORIGINAL_PENETRATION);
        float left = ctx.extensions().get(MMDamageExtensions.RESIDUAL_PENETRATION);
        float speed = (float) ctx.hitVelocity().length();
        float exponent = getPenetrationVelocityCoefficient();
        if (exponent == 0) staticPenetration = left;
        float exit = Penetration.exitSpeed(speed, incoming, left, exponent);
        setPendingHitResult(exit > 0 ? AfterHitResult.passThrough(exit / speed,
                PhysicsHelperKt.toBVector3f(ctx.hitVelocity())) : AfterHitResult.DESTROYED);
    }

    /**
     * 命中线程读取本次接触的效率。
     *
     * @return 充分失稳保留比例到 1 之间的效率
     */
    private float penetrationEfficiency() {
        return (float) ProjectileStability.efficiency(getStableDistance(), getRemainingStableDistance(), getUnstablePenFactor());
    }

    /**
     * 物理线程在异步结算前冻结射线穿过实体包围盒的实际弦长。扫掠仅擦过边缘时取零。
     *
     * @param entity 受击实体
     * @param point 弹道上的命中点，m
     * @param velocity 入射速度，m/s
     * @return 沿速度方向的厚度，mm
     */
    private static float entityPathMm(Entity entity, Vec3 point, Vec3 velocity) {
        var box = entity.getBoundingBox();
        double reach = box.getCenter().distanceTo(point) + box.getXsize() + box.getYsize() + box.getZsize();
        Vec3 offset = velocity.normalize().scale(reach);
        Vec3 a = point.subtract(offset), b = point.add(offset);
        Vec3 entry = box.clip(a, b).orElse(null);
        Vec3 exit = box.clip(b, a).orElse(null);
        return entry == null || exit == null ? 0 : (float) (entry.distanceTo(exit) * 1000);
    }

    /**
     * 根据原版属性估算实体等效 RHA（mm），供普通实体（非协议感知）冲量计算使用。
     * <p>
     * {@link LivingEntity}: {@code 1 HP + 1 护甲 + 2 韧性}（mm）；
     * {@link AbstractMinecart}: 20mm；{@link Boat}: 5mm；其他: 2mm。
     */
    private static float computeEntityEffectiveRha(Entity entity) {
        return switch (entity) {
            case LivingEntity living -> living.getMaxHealth()
                    + living.getArmorValue() * 1.0f
                    + (float) living.getAttributeValue(Attributes.ARMOR_TOUGHNESS) * 2.0f;
            case AbstractMinecart ignored1 -> 20f;
            case Boat ignored -> 5f;
            case null, default -> 2f;
        };
    }
}
