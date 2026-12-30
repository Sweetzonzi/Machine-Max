package io.github.sweetzonzi.machine_max.common.mech.part.damage;

import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.mech.ExternalPenetration;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPartHitDamage;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPartImpulse;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.event.connector.ConnectorImpactEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import io.github.sweetzonzi.machine_max.common.score_reward.ConnectorDetachReward;
import io.github.sweetzonzi.machine_max.common.score_reward.HitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PartDestroyReward;
import io.github.sweetzonzi.machine_max.common.score_reward.PlayerReward;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardManager;
import io.github.sweetzonzi.machine_max.common.score_reward.RewardScoring;
import io.github.sweetzonzi.machine_max.common.score_reward.TrackHitReward;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleAssemblySyncPayload;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload.Feedback;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import lombok.Getter;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/**
 * 收集一个子零件的命中，按批结算耐久、结构冲击、物理冲量和命中表现。
 * 主线程与物理线程都可提交命中，只有服务端主线程消费队列。弹道上下文和事件始终以宿主为目标。
 */
public final class SubPartDamageHandler {
    /** 同一子件结算批内按投射物、命中箱和未量化交点识别一次外部接触。 */
    private record ExternalContact(Entity projectile, int box, Vec3 point) {}

    private final SubPart owner;
    /** 主线程和物理线程直接提交入口事件，服务端主线程按入队次序结算。 */
    @Getter
    private final ConcurrentLinkedQueue<SubPartDamageEvent.Pre> accumulatedHits = new ConcurrentLinkedQueue<>();

    /**
     * 主线程为子零件绑定伤害处理器，装配体及履带归属在实际命中时读取。
     *
     * @param owner 受击的子零件
     */
    public SubPartDamageHandler(SubPart owner) {
        this.owner = owner;
    }

    /**
     * 主线程或物理线程在命中时锁定质心系交点。MM 弹丸只采用碰撞步提供的几何。
     * @param ctx 入口事件确认的伤害上下文
     * @return 可留痕的直接接触，缺少判定、命中箱或可靠几何时为空
     */
    @Nullable
    private HitDecal.Contact freezeContact(BFDamageContext ctx) {
        var box = ctx.extensions().get(MMDamageExtensions.HIT_BOX);
        if (box == null || box.subPart != owner || ctx.penetrationResult() == null) return null;
        if (ctx.handler() instanceof BallisticProjectile shot) {
            return shot.getId() > 0 ? ctx.extensions().get(MMDamageExtensions.DECAL_CONTACT) : null;
        }
        var source = ctx.source();
        var direct = source.getDirectEntity();
        if (ctx.hitPoint() == Vec3.ZERO || source.is(DamageTypeTags.IS_EXPLOSION) || source.is(DamageTypeTags.IS_FIRE)
                || source.is(DamageTypes.FLY_INTO_WALL) || source.is(MMDamageTypes.PART_COLLISION)
                || ctx.extensions().contains(MMDamageExtensions.COLLISION_IMPACT)
                || ctx.extensions().contains(MMDamageExtensions.SPALL_PENETRATION_MULTIPLIER)
                || !(direct instanceof Projectile || direct instanceof LivingEntity
                || direct != null && source.is(DamageTypeTags.IS_PROJECTILE))) return null;
        var rotation = owner.getPresentationRotation();
        return HitDecal.Contact.freeze(
                new Vec3(rotation.transformInverse(ctx.hitPoint().subtract(owner.getPresentationPosition()).toVector3f())),
                new Vec3(rotation.transformInverse(ctx.hitVelocity().toVector3f())),
                new Vec3(rotation.transformInverse(ctx.hitNormal().toVector3f())));
    }

    /**
     * 主线程或物理线程登记命中。入口事件即为队列元素，零伤害、履带吸收及被否决的命中也参与结构冲击判定。
     * 获准的命中使用扣减履带耐久前的装甲状态判定产片。
     *
     * @param source 伤害来源
     * @param amount 入口事件收到的伤害量，单位为耐久点
     * @return 客户端直接接受，已移出的宿主、缺少上下文或被入口事件否决时返回 false
     */
    public boolean hurt(DamageSource source, float amount) {
        if (owner.isRemoved) return false;
        if (owner.level.isClientSide()) return true;
        BFDamageContext ctx = BFDamageApi.getContextFor(owner);
        if (ctx == null) ctx = owner.createContextFromVanilla(source, amount);
        if (ctx == null) return false;

        SubPartDamageEvent.Pre event = NeoForge.EVENT_BUS.post(new SubPartDamageEvent.Pre(owner, ctx, amount));
        ctx = event.getCtx();
        amount = event.getDamageAmount();
        TrackLink track = owner.trackLink;
        boolean trackAbsorbed = !event.isCanceled() && SubPartArmor.hasLiveTrack(track);
        event.setTrackAbsorbed(trackAbsorbed);
        if (!event.isCanceled() && !trackAbsorbed) event.setDecalContact(freezeContact(ctx));
        if (!event.isCanceled() && !trackAbsorbed && amount > 0f) {
            owner.hurtTime = owner.hurtDuration;
        }
        accumulatedHits.add(event);
        if (event.isCanceled()) return false;

        ArmorSpall.judge(owner, ctx);
        if (trackAbsorbed) {
            track.damage(track.sectorOf(owner), amount, owner.getId(), RewardManager.damagePlayer(ctx));
        }
        return true;
    }

    /**
     * 主线程或物理线程为协议外伤害补齐穿深和入射方向。
     * 缺少命中几何时将法线置零（而非沿用构造器默认的 {@code (0, 1, 0)}），
     * 使入射角与跳弹判定按垂直入射处理，同时保留入射速度方向用于刚体冲量。
     *
     * @param source 原版伤害来源
     * @param amount 本次命中的原始伤害量，单位为生命值
     * @return 用于入口事件的命中上下文，缺少方向信息时命中速度为零
     */
    public BFDamageContext createContextFromVanilla(DamageSource source, float amount) {
        // 原版伤害没有命中几何；补出方向供刚体冲量使用，并将法线置零，
        // 避免水平入射速度与 BFDamageContextBuilder 默认法线 (0, 1, 0) 算出 90° 掠射而误跳弹。
        return BFDamageContext.builder()
                .source(source)
                .baseDamage(amount)
                .hitVelocity(vanillaHitVelocity(source))
                .hitNormal(Vec3.ZERO)
                .penetration(ExternalPenetration.fromSource(source, amount))
                .build();
    }

    /**
     * 主线程或物理线程按来源种类获取入射方向。弹丸按每秒位移换算，近战采用攻击者视线。
     *
     * @param source 原版伤害来源
     * @return 世界坐标入射向量，无法确定方向时为零向量
     */
    private Vec3 vanillaHitVelocity(DamageSource source) {
        if (source.is(DamageTypes.EXPLOSION) || source.is(DamageTypes.PLAYER_EXPLOSION)) {
            return radialHitVelocity(source.getSourcePosition());
        }
        Entity direct = source.getDirectEntity();
        if (direct instanceof Projectile projectile) {
            Vec3 motion = projectile.getDeltaMovement();
            return motion.lengthSqr() > 1.0e-12 ? motion.scale(20.0) : Vec3.ZERO;
        }
        if (direct instanceof LivingEntity attacker) {
            return attacker.getViewVector(1.0f);
        }
        return radialHitVelocity(source.getSourcePosition());
    }

    /**
     * 主线程或物理线程计算伤害源指向刚体的径向向量。
     *
     * @param origin 伤害源世界坐标，单位为米，可缺省
     * @return 世界坐标位移，原点缺失或两点重合时为零向量
     */
    private Vec3 radialHitVelocity(@Nullable Vec3 origin) {
        if (origin == null) return Vec3.ZERO;
        Vector3f location = owner.body.getPhysicsLocation(null);
        Vec3 direction = new Vec3(location.x - origin.x, location.y - origin.y, location.z - origin.z);
        return direction.lengthSqr() > 1.0e-12 ? direction : Vec3.ZERO;
    }

    /**
     * 服务端主线程逐笔结算命中，再统一写入耐久、通告装配体并发送表现。
     * 结构冲击使用连接点自己的许可。冲量在子系统处理前登记，由维度在本轮结算结束后发布。
     * 子系统可调整传给宿主的伤害量，命中回调和耐久回调的时序由子系统自身维护。
     *
     * @param applyImpact 宿主的结构冲击钩子，对每笔入队事件调用一次
     * @return 本批首次耗尽宿主耐久的命中上下文，未耗尽时返回 null，由宿主确认摧毁状态
     */
    @Nullable
    public BFDamageContext settle(Consumer<SubPartDamageEvent.Pre> applyImpact) {
        float startingDurability = Math.max(0f, owner.getDurability());
        float drained = 0f;
        BFDamageContext fatalHit = null;
        List<SubPartHitDamage> hits = new ArrayList<>();
        List<SubPartHitEffectPayload.Entry> effects = new ArrayList<>();
        List<ServerPlayer> shooters = new ArrayList<>();
        List<SubPartDamageEvent.Pre> sources = new ArrayList<>();
        // 外部投射物可对同一交点投递多笔伤害。只合并表现，耐久与战果逐笔结算。
        Map<ExternalContact, Integer> projectileEffects = new HashMap<>();
        SubPartDamageEvent.Pre event;
        while ((event = accumulatedHits.poll()) != null) {
            BFDamageContext ctx = event.getCtx();
            applyImpact.accept(event);
            queuePhysicsImpulse(event);
            HitBox hitBox = SubPartArmor.findHitBox(owner, ctx);
            if (event.isCanceled()) continue;
            if (event.isTrackAbsorbed()) {
                if (hitBox != null) collectHitEffect(ctx, hitBox, event, false, effects, shooters, sources, projectileEffects);
                // 正伤害由履带结算并上报；零伤害没有入履带队列，在这里保留一次履带命中反馈。
                if (event.getDamageAmount() <= 0f) {
                    var player = RewardManager.damagePlayer(ctx);
                    if (player != null) RewardManager.report(player, new TrackHitReward(0));
                }
                continue;
            }
            var subsystem = hitBox == null ? null : hitBox.getSubsystem();
            float entryDamage = subsystem == null ? event.getDamageAmount() : subsystem.settleHit(event);
            // 钩子可以阻断向车体传伤，但本次实际接触和模块损坏需要保留。
            if (hitBox != null) {
                boolean damaged = !event.isCanceled() && entryDamage > 0f
                        && event.getDamageAmount() > 0f && startingDurability > drained;
                collectHitEffect(ctx, hitBox, event, damaged, effects, shooters, sources, projectileEffects);
            }
            if (event.isCanceled()) continue; // 子系统阻断传伤时保留接触表现，跳过车体伤害与耐久扣减
            if (entryDamage <= 0f) {
                reportSettledHit(event, 0f);
                continue;
            }
            // Post 报告子系统耐久钩子执行前的伤害量，宿主耐久按钩子执行后的伤害量扣减。
            NeoForge.EVENT_BUS.post(new SubPartDamageEvent.Post(owner, ctx, entryDamage));

            float effective = Math.max(0f, event.getDamageAmount());
            // 战果只计实际扣减的耐久，装配体另按规则折算溢出伤害。
            float leftBefore = Math.max(0f, startingDurability - drained);
            reportSettledHit(event, Math.min(effective, leftBefore));
            if (effective <= 0f) continue;
            float vehicleDamage = owner.part.assemblyDamage(effective, leftBefore, owner.isDestroyed());
            drained += effective;
            if (leftBefore > 0f && drained >= startingDurability) fatalHit = ctx;
            if (vehicleDamage > 0f) {
                hits.add(new SubPartHitDamage(effective, vehicleDamage, ctx, owner.part));
            }
        }
        appendDecals(effects, sources);
        if (drained > 0f) {
            owner.setDurability(Math.clamp(owner.getDurability() - drained, 0, owner.getMaxDurability()));
            owner.part.onDurabilityChanged();
            // 部件已进入倒计时时，追加伤害加速部件级倒计时；推进不得低于全局配置的下限
            if (owner.part.isDestroyed()) {
                int extraAdvance = Math.round(drained * MMServerConfig.getSubPartDestroyAdvanceTicksPerDamage());
                owner.part.advanceDestroyTimer(extraAdvance);
            }
        }
        // 通告晚于耐久写入：装配体可以据此读取零件的最新状态
        if (!hits.isEmpty() && owner.part.assembly != null) {
            owner.part.assembly.onPartDamage(owner.part, List.copyOf(hits));
        }
        // 向订阅者分发本子件的全部命中。射手反馈合入同一批次。
        if (!effects.isEmpty() && owner.level instanceof ServerLevel serverLevel) {
            SubPartHitEffectPayload.broadcast(serverLevel, owner, effects, shooters);
        }
        return fatalHit;
    }

    /**
     * 在主线程提交已结算的命中。普通弹丸与破片用同一条路径，只按归因和实际命中结果判定。
     *
     * @param event 已入队的命中事件，穿甲结果来自其伤害上下文
     * @param appliedDamage 本次命中实际扣去的子零件耐久
     */
    private void reportSettledHit(SubPartDamageEvent.Pre event, float appliedDamage) {
        var ctx = event.getCtx();
        var player = RewardManager.damagePlayer(ctx);
        if (player == null) return;
        var result = ctx.penetrationResult();
        var outcome = result == null ? HitReward.Outcome.HIT : switch (result) {
            case PENETRATED -> HitReward.Outcome.PENETRATED;
            case BLOCKED -> HitReward.Outcome.BLOCKED;
            case RICOCHET -> HitReward.Outcome.RICOCHET;
        };
        int target = player.level() == owner.level ? owner.getId() : PlayerReward.NO_TARGET;
        int score = outcome == HitReward.Outcome.RICOCHET ? 0 : RewardScoring.hit(appliedDamage);
        RewardManager.report(player, new HitReward(score, outcome, target));
    }

    /**
     * 主线程上报最后一个子零件因受击实际摧毁后确认的部件战果。
     *
     * @param ctx 使当前子零件耐久首次归零的命中
     */
    public void reportPartDestroyed(BFDamageContext ctx) {
        var player = RewardManager.damagePlayer(ctx);
        if (player == null) return;
        int target = player.level() == owner.level ? owner.part.rootSubPart.getId() : PlayerReward.NO_TARGET;
        RewardManager.report(player, new PartDestroyReward(RewardScoring.partDestroy(), target));
    }

    /**
     * 服务端主线程为一笔获准的命中确定收件人。对射手保留实际结算结果，
     * 含零扣血与履带吸收。普通攻击需要真实命中箱和交点，缺少几何的耐久结算不触发回放。
     *
     * @param ctx 入口监听后的弹道上下文
     * @param hitBox 实际命中箱
     * @param event 本次结算的事件
     * @param damaged 本次命中实际扣减了宿主耐久
     * @param effects 本批世界特效和个人反馈
     * @param shooters 与条目逐一对应的可选射手
     * @param sources 各条目选用的命中事件
     * @param projectileEffects 本批外部接触对应的表现条目下标
     */
    private void collectHitEffect(BFDamageContext ctx, HitBox hitBox, SubPartDamageEvent.Pre event, boolean damaged,
                                  List<SubPartHitEffectPayload.Entry> effects, List<ServerPlayer> shooters, List<SubPartDamageEvent.Pre> sources,
                                  Map<ExternalContact, Integer> projectileEffects) {
        int projectileId = ctx.handler() instanceof BallisticProjectile shot ? shot.getId() : 0;
        boolean blast = projectileId == 0 && (ctx.extensions().contains(MMDamageExtensions.SPALL_PENETRATION_MULTIPLIER)
                || ctx.source().is(DamageTypeTags.IS_EXPLOSION));
        ServerPlayer player = RewardManager.damagePlayer(ctx);
        Feedback feedback = Feedback.NONE;
        // BF 构造器把未填写的点设为 Vec3.ZERO 单例。按引用识别缺省值，允许射线实际落在世界原点。
        if (player != null && player.level() == owner.level && !player.isRemoved()
                && ctx.extensions().get(MMDamageExtensions.HIT_BOX) == hitBox && hitBox.subPart == owner
                && ctx.hitPoint() != Vec3.ZERO && Double.isFinite(ctx.hitPoint().lengthSqr())
                && !ctx.source().is(DamageTypes.FLY_INTO_WALL) && !ctx.source().is(MMDamageTypes.PART_COLLISION)
                && owner.part.assembly instanceof VehicleCore vehicle && MMServerConfig.HIT_REPLAY.get() > 0) {
            VehicleRoiManager.hit(player, vehicle);
            feedback = MMServerConfig.HIT_REPLAY.get() == 1 ? Feedback.EXTERIOR
                    : event.isSubsystemDisabled() ? Feedback.DISABLED
                    : (hitBox.getSubsystem() != null ? event.isSubsystemDamaged() : damaged)
                    ? Feedback.DAMAGED : Feedback.CONTACT;
        }
        int box = java.util.Collections.binarySearch(owner.attr.hitBoxKeys, hitBox.getHitBoxKey());
        if (box < 0) return;
        boolean penetrated = ctx.penetrationResult() == null ? owner.isArmorPenetrated(ctx)
                : ctx.penetrationResult() == PenetrationResult.PENETRATED;
        var effect = new SubPartHitEffectPayload.Entry(box, ctx.hitPoint().subtract(owner.getPresentationPosition()),
                penetrated ? ctx.hitVelocity() : ctx.hitNormal(),
                penetrated, event.isTrackAbsorbed(), projectileId, ImpactFlash.strength(ctx),
                feedback, blast, ctx.penetrationResult() == PenetrationResult.RICOCHET, null);
        if (!effect.isFinite()) return;
        ServerPlayer shooter = feedback == Feedback.NONE ? null : player;
        var direct = ctx.source().getDirectEntity();
        if (projectileId == 0 && !blast && (direct instanceof Projectile
                || direct != null && ctx.source().is(DamageTypeTags.IS_PROJECTILE))) {
            var key = new ExternalContact(direct, box, ctx.hitPoint());
            Integer previous = projectileEffects.get(key);
            if (previous != null && shooters.get(previous) == shooter) {
                var combined = effects.get(previous).combineContact(effect);
                if (combined != null) {
                    if (combined.result() != effects.get(previous).result()
                            || sources.get(previous).getDecalContact() == null && combined.result() == effect.result()) {
                        sources.set(previous, event);
                    }
                    effects.set(previous, combined);
                    return;
                }
            }
            projectileEffects.put(key, effects.size());
        }
        effects.add(effect);
        shooters.add(shooter);
        sources.add(event);
    }

    /**
     * 主线程按合并后的表现顺序写入子件队列，用同一份局部几何替代包内的世界向量。
     * @param effects 本批按接触顺序排列的表现
     * @param sources 与表现对应的命中事件，提供冻结几何和材料
     */
    private void appendDecals(List<SubPartHitEffectPayload.Entry> effects, List<SubPartDamageEvent.Pre> sources) {
        if (effects.isEmpty() || owner.isRemoved || ObjectManager.getDestroyableObject(owner.level, owner.getId()) != owner
                || !(owner.part instanceof RegularPart part) || part.subParts.get(owner.name) != owner
                || !(part.assembly instanceof VehicleCore vehicle) || vehicle.isRemoved
                || !ObjectManager.isVehicleRegistered(vehicle) || vehicle.partMap.get(part.uuid) != part) return;
        boolean flushed = false;
        for (int i = 0; i < effects.size(); i++) {
            var entry = effects.get(i);
            var event = sources.get(i);
            var contact = event.getDecalContact();
            if (contact == null || entry.trackAbsorbed() || entry.blast()) continue;
            var ctx = event.getCtx();
            var hitBox = ctx.extensions().get(MMDamageExtensions.HIT_BOX);
            if (hitBox == null || hitBox.subPart != owner || !entry.hitBoxKey(owner).equals(hitBox.getHitBoxKey())) continue;
            var style = hitBox.getAttr().hitDecal(entry.result());
            if (!style.enabled()) continue;
            if (!flushed) {
                VehicleAssemblySyncPayload.flushRepairs(vehicle, part);
                flushed = true;
            }
            float caliber = ctx.handler() instanceof BallisticProjectile shot ? shot.getCaliber() : HitDecal.UNKNOWN_CALIBER;
            owner.addHitDecal(contact.resolve(caliber, entry.result(), style));
            effects.set(i, new SubPartHitEffectPayload.Entry(entry.hitBoxIndex(), null, null, entry.penetrated(),
                    false, entry.projectileId(), entry.flashStrength(), entry.feedback(), false, entry.ricochet(), contact));
        }
    }

    /**
     * 主线程按穿甲前伤害与命中箱的冲击修正发出连接点事件，结构冲击由该事件独立控制。
     *
     * @param entryEvent 当前命中的入口事件
     * @return 获准分配的冲击事件，冲击非正或连接点事件被否决时返回 null
     */
    @Nullable
    public ConnectorImpactEvent.Pre prepareImpact(SubPartDamageEvent.Pre entryEvent) {
        BFDamageContext ctx = entryEvent.getCtx();
        HitBox hitBox = SubPartArmor.findHitBox(owner, ctx);
        float impact = hitBox != null ? hitBox.modifyImpact(ctx.source(), ctx.baseDamage()) : 0f;
        if (impact <= 0f) return null;
        ConnectorImpactEvent.Pre event = NeoForge.EVENT_BUS.post(
                new ConnectorImpactEvent.Pre(owner, ctx, hitBox, impact));
        return event.isCanceled() ? null : event;
    }

    /**
     * 主线程按连接点到冲击点的距离平方反比计算完整分配表，分配期间不改变连接关系。
     *
     * @param impact 单次命中的总冲击量，取正值
     * @param impactPoint 冲击点的世界坐标，单位为米
     * @return 各连接点的冲击份额，无可参与的连接点时为空表
     */
    public Map<AbstractConnector, Float> distributeDamageImpactToConnectors(float impact, Vector3f impactPoint) {
        // 先按距离收集权重，归一化后就地改写为分配量，避免为 Post 事件再复制一份 Map
        Map<AbstractConnector, Float> distribution = new HashMap<>();
        float totalImpactWeight = 0;
        final float DISTANCE_EXPONENT = 2.0f; // 距离指数：1=反比，2=平方反比
        final float MIN_DISTANCE = 0.1f; // 最小距离，防止除零和过大的权重
        for (AbstractConnector connector : owner.orderedConnectors()) {
            if (!connector.hasPart() || connector.isInternal() || connector.attr.getImpactMultiplier() <= 0)
                continue; // 仅有连接且可破坏的连接点参与分配
            Vector3f connectorPos = MMMath.relPointWorldPos(connector.offsetFromMassCenter.getTranslation(), owner.body);
            float distance = Math.max(connectorPos.distance(impactPoint), MIN_DISTANCE);
            // 权重是距离的指数反比，距离越远权重越小
            float weight = 1.0f / (float) Math.pow(distance, DISTANCE_EXPONENT);
            distribution.put(connector, weight);
            totalImpactWeight += weight;
        }
        if (totalImpactWeight <= 0f) return Map.of();
        // 分配冲击伤害
        for (Map.Entry<AbstractConnector, Float> entry : distribution.entrySet()) {
            entry.setValue(impact * (entry.getValue() / totalImpactWeight));
        }
        return distribution;
    }

    /**
     * 主线程逐项施加冲击，按实际解扣结果上报战果并发送完整分配表。
     *
     * @param event 已获准的结构冲击事件
     * @param distribution 宿主按本次冲击计算的分配表，可为空
     */
    public void applyImpact(ConnectorImpactEvent.Pre event, Map<AbstractConnector, Float> distribution) {
        BFDamageContext ctx = event.getCtx();
        ServerPlayer recipient = RewardManager.damagePlayer(ctx);
        // 逐项即时应用：减免、倍率、完整性更新与断开判定都在连接点内完成
        for (Map.Entry<AbstractConnector, Float> entry : distribution.entrySet()) {
            AbstractConnector connector = entry.getKey();
            boolean wasConnected = connector.hasPart();
            connector.applyImpact(entry.getValue());
            // 完整性降到零也可能被解扣事件否决，只看当前配对是否已经解除。
            if (recipient != null && wasConnected && !connector.hasPart()) {
                reportConnectorDetach(recipient, connector);
            }
        }
        NeoForge.EVENT_BUS.post(new ConnectorImpactEvent.Post(owner, ctx, event.getHitBox(), event.getImpact(), distribution));
    }

    /**
     * 主线程上报命中造成的解扣；冲击可能分到邻件，地址取实际承受冲击的连接点。
     *
     * @param recipient 本次命中的责任玩家
     * @param connector 本次冲击解除配对的连接点
     */
    private void reportConnectorDetach(ServerPlayer recipient, AbstractConnector connector) {
        SubPart connectorOwner = connector.getSubPart();
        int index = recipient.level() == connectorOwner.level ? connectorOwner.connectorIndex(connector) : PlayerReward.NO_TARGET;
        int target = index >= 0 ? connectorOwner.getId() : PlayerReward.NO_TARGET;
        RewardManager.report(recipient, target >= 0
                ? new ConnectorDetachReward(RewardScoring.connectorDetach(), target, index)
                : new ConnectorDetachReward(RewardScoring.connectorDetach(), PlayerReward.NO_TARGET, PlayerReward.NO_TARGET));
    }

    /**
     * 把一次命中的物理冲量收进 Level 级主线程列表。
     *
     * <p>显式提供 {@code BFDamageExtensions.IMPULSE}（包括显式 0）时按该值处理，不进入伤害启发式——
     * 弹道框架自己算过动量时，任何再推导都是重复施加。未提供时按 {@link HitImpulseModel} 的
     * 伤害/耐久比规律推导：弹丸、近战与爆炸共用同一条规律，各自只换斜率，爆炸另换速度渐近线。
     * 普通碰撞（{@link MMDamageTypes#PART_COLLISION}）不施加额外冲量，由物理引擎自身的接触响应负责。
     * 入口取消与履带吸收的命中不施加冲量。</p>
     *
     * <p>冲量方向取命中速度方向，作用点取命中点，两者一起表达线冲量与角冲量。没有命中速度就没有
     * 方向可言，因此无几何命中的来源（{@code /kill}、虚空、溺水等）不产生冲量。命令在物理线程的
     * {@code PPhase.PRE} 阶段统一应用，主线程不直接操作刚体。</p>
     *
     * <p><b>调用线程：</b>主线程（统一结算阶段）。</p>
     *
     * @param event 本次命中的入口事件
     */
    private void queuePhysicsImpulse(SubPartDamageEvent.Pre event) {
        BFDamageContext ctx = event.getCtx();
        if (event.isCanceled() || event.isTrackAbsorbed()) return;
        Vector3f direction = PhysicsHelperKt.toBVector3f(ctx.hitVelocity());
        if (direction.lengthSquared() <= 1e-6f) return;
        DamageSource source = ctx.source();
        float knockBack;
        if (ctx.extensions().contains(BFDamageExtensions.IMPULSE)) {
            // 弹道框架显式提供了冲量（N·s），直接取用（可能为 0 表示明确不击退）
            knockBack = ctx.extensions().get(BFDamageExtensions.IMPULSE);
        } else if (source.is(MMDamageTypes.PART_COLLISION)) {
            // 一般碰撞伤害不需要额外冲量，物理引擎负责处理
            return;
        } else {
            // 未提供 IMPULSE：由伤害启发式推导。取穿甲与减伤之前的原始伤害，
            // 否则装甲把伤害削到零时冲量跟着消失，未击穿的重击就不会再把车体打得晃动。
            // 三档共用同一条曲线，只有斜率不同：挥砍把体重带进这一击，同一点伤害代表的动量比弹丸高一个数量级；
            // 爆炸连速度渐近线都更高。近战与弹丸只能按来源类型区分——两者的伤害值本身是重叠的。
            float impulsePerRatio = MMServerConfig.impactImpulsePerDamageRatio();
            float maxSpeed = MMServerConfig.impactMaxSpeed();
            if (source.is(DamageTypeTags.IS_EXPLOSION)) {
                impulsePerRatio = MMServerConfig.blastImpulsePerDamageRatio();
                maxSpeed = MMServerConfig.blastMaxSpeed();
            } else if (source.getDirectEntity() instanceof LivingEntity) {
                impulsePerRatio = MMServerConfig.meleeImpulsePerDamageRatio();
            }
            knockBack = HitImpulseModel.impulse(
                    ctx.baseDamage(), owner.getMaxDurability(), owner.body.getMass(), impulsePerRatio, maxSpeed);
            if (source.getDirectEntity() != null && source.getWeaponItem() != null) {
                knockBack *= EnchantmentHelper.modifyKnockback((ServerLevel) owner.level, source.getWeaponItem(), source.getDirectEntity(), source, 1.0f);
            }
        }
        if (!Float.isFinite(knockBack) || knockBack <= 1e-6f) return;
        Vector3f impulse = direction.normalize().mult(knockBack);
        if (owner.part.assembly != null) owner.part.assembly.activatePhysics();
        ObjectManager.queueImpulse(owner.level, new SubPartImpulse(owner, impulse, PhysicsHelperKt.toBVector3f(ctx.hitPoint())));
    }
}
