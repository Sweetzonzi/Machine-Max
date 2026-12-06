package io.github.sweetzonzi.machine_max.common.mech.explosion;

import cn.solarmoon.spark_core.event.PhysicsLevelInitEvent;
import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.query.QueryIndexMode;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.network.payload.explosion.ExplosionDetonatePayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每 Level 单例的调度器。<b>双端各一份</b>。
 *
 * <p>服务端只做三件事：接收请求、订阅快照就绪事件、按顺序驱动活跃实例；
 * 客户端不建实例、不结算，只维护表现条目，并通过 {@link #setLightSink} 注入的实现登记屏幕空间火光。</p>
 *
 * <p>推进必须挂在快照刷新之后，即订阅 {@link PhysicsSnapshotReadyEvent}——
 * "事件即一步"，不需要待排队步数计数器，也不需要新鲜度标志。</p>
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class ExplosionManager {

    private static final Map<Level, ExplosionManager> INSTANCES = new ConcurrentHashMap<>();

    /**
     * 客户端火光登记的注入点。
     *
     * <p>本类属于共通代码，专用服务器同样会加载它，因此这里只持有 {@link ExplosionLightSink}：
     * 直接引用客户端火光状态会让类校验在专用服务器上加载 {@code net.minecraft.client} 下的类而失败。
     * 默认空实现，由客户端入口 {@code MachineMaxClient} 覆盖。</p>
     */
    private static ExplosionLightSink lightSink = (level, origin, params) -> {
    };

    private final Level level;

    /** 服务端：活跃实例表（只读视图对外暴露） */
    private final List<ExplosionInstance> active = new ArrayList<>();

    /** 双端：表现条目表 */
    private final List<BlastFrontVisual> visuals = new ArrayList<>();

    private ExplosionManager(Level level) {
        this.level = level;
    }

    /**
     * 取某 Level 的实例，不存在则创建。实例的存放方式沿用项目既有的"按维度注册"模式。
     */
    public static ExplosionManager get(Level level) {
        return INSTANCES.computeIfAbsent(level, ExplosionManager::new);
    }

    /**
     * 注入客户端火光登记实现。只在客户端调用，专用服务器保持默认空实现。
     *
     * @param sink 客户端实现
     */
    public static void setLightSink(ExplosionLightSink sink) {
        lightSink = Objects.requireNonNull(sink, "lightSink");
    }

    /**
     * 三种调用方共用的唯一入口。主线程调用。
     *
     * <p>内部：按参数集的伤害类型构造 {@code DamageSource} → 广播起爆包 → 纳入活跃表
     * （新实例的年龄从 0 起算）。起爆包只含"起爆点 + 种子 + 参数集"，不带实例标识。</p>
     *
     * <p>仅服务端生效：客户端通过起爆包建立表现条目。</p>
     *
     * @param origin 起爆点（双精度世界坐标，单位为方块）
     * @param params 参数集；伤害类型取自 {@link ExplosionParams#damageType()}，
     *               调用方不传 {@code DamageSource}
     * @param seed   起爆种子，双端必须一致
     */
    public void detonate(Vec3 origin, ExplosionParams params, long seed) {
        detonate(origin, params, seed, null, null);
    }

    /**
     * 主线程：带穿透键豁免的起爆重载。
     *
     * <p>用于起爆点<b>落在自身几何内部</b>的场合（典型是弹药库存子系统的殉爆：爆点取的是被击毁
     * 子系统命中箱的局部形心）。射线自该点出发后第一次命中的就是包含爆点的那个命中箱，命中距离仍在
     * 近场平台内（{@code d < near_radius}），故 {@code I ≈ 1}，近场满值穿深要么把射线直接拦死、
     * 要么按 η 吃掉大部分能量，表现为爆炸被自身外壳挡在内部。把该命中箱的
     * {@link PenetrationKey} 交给本重载即可豁免。</p>
     *
     * <p>豁免语义是"视同已穿透"：命中该键不结算、不折减能量、不登记累积，射线照常继续传播。
     * 只豁免显式给出的键，因此同一零件的装甲命中箱仍会正常参与穿透与伤害结算。</p>
     *
     * <p>豁免集合只作用于服务端实例，不进入 {@link ExplosionDetonatePayload}：客户端只据
     * "起爆点 + 种子 + 参数集"建立表现条目，不重建实例，因此协议无需变更。</p>
     *
     * @param origin      起爆点（双精度世界坐标，单位为方块）
     * @param params      参数集
     * @param seed        起爆种子，双端必须一致
     * @param ignoredKeys 起爆即视为已穿透的穿透键；{@code null} 或空集等同于 {@link #detonate(Vec3, ExplosionParams, long)}
     */
    public void detonate(Vec3 origin, ExplosionParams params, long seed,
                         @Nullable Set<PenetrationKey> ignoredKeys) {
        detonate(origin, params, seed, ignoredKeys, null);
    }

    /**
     * 主线程：带归属的起爆入口，{@code attacker} 成为本次爆炸伤害的 causing entity。
     *
     * <p>归属只影响服务端的 {@link DamageSource}——实体受伤的记功、仇恨、死亡消息与
     * {@code SubPartDamageEvent} 里的上下文都经它携带；{@link ExplosionDetonatePayload}
     * 仍只含"起爆点 + 种子 + 参数集"，客户端表现与归属无关。</p>
     *
     * <p>三种调用方各传各的：投射物战斗部传射手（经 {@code EffectContext#ownerEntity}），
     * 弹药殉爆传<b>导致殉爆的那一击</b>的 causing entity（见
     * {@code AbstractSubsystem#getLastDamageAttacker()}），指令与测试起爆传 {@code null}。</p>
     *
     * @param origin      起爆点（双精度世界坐标，单位为方块）
     * @param params      参数集
     * @param seed        起爆种子，双端必须一致
     * @param ignoredKeys 起爆即视为已穿透的穿透键
     * @param attacker    本次爆炸的归属者（causing entity）；{@code null} 表示无归属
     */
    public void detonate(Vec3 origin, ExplosionParams params, long seed,
                         @Nullable Set<PenetrationKey> ignoredKeys, @Nullable Entity attacker) {
        if (level.isClientSide()) return;
        // 殉爆环路保护：限制每维度同时活跃的实例数
        if (active.size() >= MMServerConfig.explosionMaxActiveInstances()) {
            MachineMax.LOGGER.warn("爆炸实例数已达上限 {}，忽略本次起爆 @ {}",
                    MMServerConfig.explosionMaxActiveInstances(), origin);
            return;
        }
        // direct entity 保持为 null：爆炸没有"直接载体"，归属全部落在 causing entity 上，
        // 与原版 TNT 以外的爆炸口径一致（DamageSource#getEntity 读的正是 causing entity）
        DamageSource source = level.damageSources().source(params.damageType(), null, attacker);
        // 只为客户端表现包降为 float，服务端结算保留原始世界坐标。
        Vector3f visualOrigin = new Vector3f((float) origin.x, (float) origin.y, (float) origin.z);
        PacketDistributor.sendToPlayersInDimension((ServerLevel) level,
                new ExplosionDetonatePayload(level.dimension(), visualOrigin, seed, params));
        active.add(new ExplosionInstance(level, origin, params, source, seed, ignoredKeys));
    }

    /** 客户端：登记一个表现条目（由起爆包处理器调用）。 */
    public void addVisual(BlastFrontVisual visual) {
        visuals.add(visual);
    }

    /**
     * 客户端：登记一次爆炸火光（由起爆包处理器调用）。
     *
     * <p>共通侧只做转发：本维度的实例把"起爆点 + 火光参数"交给注入的
     * {@link ExplosionLightSink}。默认实现为空，因此专用服务器与未注入实现的客户端上是空操作。</p>
     *
     * @param origin 起爆点
     * @param params 该次爆炸的参数集，火光参数取 {@link ExplosionParams#light()}
     */
    public void spawnLight(Vector3f origin, ExplosionParams params) {
        lightSink.onDetonate(level, origin, params);
    }

    /** 活跃实例的只读视图，供调试与测试；调用方不应持有其中的实例。 */
    public List<ExplosionInstance> activeInstances() {
        return Collections.unmodifiableList(active);
    }

    /**
     * 表现条目的只读视图，供客户端渲染读取（无活跃爆炸时为空表，渲染侧据此不提交后处理 pass）。
     */
    public List<BlastFrontVisual> visuals() {
        return Collections.unmodifiableList(visuals);
    }

    /**
     * 服务端快照初始化时启用普通实体代理索引，使爆炸能同时对两类候选判空。
     *
     * @param event 物理世界初始化事件；客户端没有爆炸结算，不维护该组索引
     */
    @SubscribeEvent
    public static void configureSnapshotIndex(PhysicsLevelInitEvent event) {
        if (event.getLevel().getMcLevel() instanceof ServerLevel) {
            event.getLevel().getWorld().getWorldSnapshot().setQueryIndexMode(CollisionGroups.PAWN, QueryIndexMode.ARRAY);
        }
    }

    /**
     * 快照就绪事件的订阅点。只处理本 Level 的事件。
     *
     * <p>三个方法按固定顺序调用，不可合并：顺序本身承担确定性、
     * "每去重键每 tick 至多一次"、摧毁与世界修改解耦三项保证。</p>
     */
    @SubscribeEvent
    public static void onSnapshotReady(PhysicsSnapshotReadyEvent event) {
        ExplosionManager manager = INSTANCES.get(event.getPhysicsLevel().getMcLevel());
        if (manager != null) {
            manager.tick();
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof Level level) {
            ExplosionManager manager = INSTANCES.remove(level);
            if (manager != null) {
                manager.active.clear();
                manager.visuals.clear();
            }
        }
    }

    /**
     * 每次快照就绪推进一步。
     *
     * <p>活跃表的重入处理：先取一份快照再遍历，因此 settle/execute 内触发殉爆新增的实例
     * 不在本 tick 内处理，留到下一次事件。</p>
     */
    private void tick() {
        if (!active.isEmpty()) {
            List<ExplosionInstance> snapshot = new ArrayList<>(active);
            for (ExplosionInstance instance : snapshot) {
                instance.advance();  // 推进期：地形 DDA，及经批量判空的快照射线
                instance.settle();   // 结算期与施加：逐去重键一次 hurt
                instance.execute();  // 执行期：统一摧毁本 tick 标记的方块
                if (instance.isFinished()) {
                    active.remove(instance);
                }
            }
        }
        if (!visuals.isEmpty()) {
            Iterator<BlastFrontVisual> it = visuals.iterator();
            while (it.hasNext()) {
                BlastFrontVisual visual = it.next();
                visual.tick();
                if (visual.isFinished()) {
                    it.remove();
                }
            }
        }
    }
}
