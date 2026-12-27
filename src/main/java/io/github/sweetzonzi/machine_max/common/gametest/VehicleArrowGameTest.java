package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.FastMath;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IProjectileMixin;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.SpectralArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** 外部伤害、原版箭矢与 TaCZ 子弹对载具靶板的服务端集成测试。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VehicleArrowGameTest {
    // 地形就绪最多等待 100 tick，随后还需观察箭矢 60 tick。
    private static final int TIMEOUT = 200;

    /**
     * 主线程构造水平装甲板。各板使用相同的命中区 ID，靠子零件区分。
     *
     * @param helper 服务端游戏测试环境
     * @param anchor 靶板相对于测试结构的初始位置，单位为格
     * @return 已定位、未挂入载具的部件
     */
    private static RegularPart plateAt(GameTestHelper helper, BlockPos anchor) {
        var pos = helper.absolutePos(anchor);
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:target_plate"));
        var plate = PartFactory.createRegular(type, "plate_30", helper.getLevel());
        plate.setTransform(new Transform(new Vector3f(pos.getX(), pos.getY(), pos.getZ()),
                new Quaternion().fromAngles(FastMath.HALF_PI, 0, 0)));
        return plate;
    }

    /**
     * 主线程将一组靶板挂到同一辆车，共用一个原版实体。
     *
     * @param helper 服务端游戏测试环境
     * @param plates 至少一块水平靶板，首块为根部件
     * @return 已登记、等待物理挂入的独立载具
     */
    private static VehicleCore spawnVehicle(GameTestHelper helper, RegularPart... plates) {
        var vehicle = new VehicleCore(helper.getLevel(), plates[0]);
        for (int i = 1; i < plates.length; i++) vehicle.addPart(plates[i]);
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "靶板载具应成功登记");
        helper.runAtTickTime(TIMEOUT, () -> {
            if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle, false);
        });
        return vehicle;
    }

    /**
     * 主线程等待靶板全部入世，在物理线程固定板面，给快照留出更新时间。
     *
     * @param helper 服务端游戏测试环境
     * @param vehicles 本用例的靶板载具
     * @return 可继续安排射箭步骤的测试序列
     */
    private static GameTestSequence readyPlates(GameTestHelper helper, VehicleCore... vehicles) {
        var hosts = Arrays.stream(vehicles).flatMap(vehicle -> vehicle.partMap.values().stream())
                .map(plate -> plate.rootSubPart).toList();
        var positions = hosts.stream().map(SubPart::getPresentationPosition).toList();
        return helper.startSequence()
                .thenWaitUntil(() -> {
                    for (var vehicle : vehicles) {
                        helper.assertTrue(ObjectManager.canInteractWithVehicle(vehicle)
                                && vehicle.getActorEntity() != null && !vehicle.isWaitingForTerrain(), "等待靶板和地形就绪");
                    }
                })
                .thenExecute(() -> SparkLevel.submitImmediateTask(helper.getLevel(), PPhase.PRE, () -> {
                    // 地形就绪时载具会恢复受力，待它完成后再把板面固定到初始高度。
                    for (int i = 0; i < hosts.size(); i++) {
                        var pos = positions.get(i);
                        var body = hosts.get(i).body;
                        body.setPhysicsLocationDp(new Vec3d(pos.x, pos.y, pos.z));
                        body.clearForces();
                        body.setGravity(Vector3f.ZERO);
                        body.setLinearFactor(Vector3f.ZERO);
                        body.setAngularFactor(Vector3f.ZERO);
                        body.setLinearVelocity(Vector3f.ZERO);
                        body.setAngularVelocity(Vector3f.ZERO);
                    }
                }))
                .thenIdle(5);
    }

    /**
     * 主线程向同一靶板投递等量的来源射线与无几何伤害，验证真实伤害标签和显式零穿深。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void externalHitsUseDamageTagsUnlessPenetrationIsExplicit(GameTestHelper helper) {
        var anchor = new BlockPos(7, 4, 7);
        var plate = plateAt(helper, anchor);
        var vehicle = spawnVehicle(helper, plate);
        var attacker = helper.spawn(EntityType.COW, anchor.above(2));
        attacker.setNoAi(true);
        attacker.setNoGravity(true);
        readyPlates(helper, vehicle).thenExecute(() -> {
            try {
                var host = plate.rootSubPart;
                var actor = vehicle.getActorEntity();
                var sources = helper.getLevel().damageSources();
                attacker.setPos(host.getPresentationPosition().add(0, 2, 0));
                attacker.setXRot(90);
                var melee = sources.mobAttack(attacker);
                actor.hurt(melee, 60f);
                actor.hurt(sources.cactus(), 60f);
                actor.hurt(sources.generic(), 60f);
                var explicit = BFDamageContext.builder().source(sources.generic()).baseDamage(60f).penetration(0f).build();
                BFDamageApi.hurt(actor, explicit);

                var hits = host.getAccumulatedHits().stream().map(SubPartDamageEvent.Pre::getCtx).toList();
                helper.assertTrue(hits.size() == 4, "四笔独立命中各结算一次，实际 " + hits.size());
                helper.assertTrue(hits.getFirst().extensions().get(MMDamageExtensions.HIT_BOX) != null,
                        "近战应取得精确命中框");
                float[] expected = {23.653721f, 23.653721f, 47.666022f, 0f};
                for (int i = 0; i < expected.length; i++) {
                    var ctx = hits.get(i);
                    helper.assertTrue(ctx.baseDamage() == 60f && Math.abs(ctx.penetration() - expected[i]) < 1e-4f,
                            "第 " + (i + 1) + " 笔伤害与穿深实际为 " + ctx.baseDamage() + " / " + ctx.penetration());
                }
            } finally {
                attacker.discard();
                ObjectManager.removeVehicle(vehicle, false);
            }
        }).thenSucceed();
    }

    /**
     * 主线程让两块并排靶板同时暴露在爆心下方，每框以分得的 60 点伤害独立折算穿深。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void explosionEstimatesPenetrationAfterSharingDamage(GameTestHelper helper) {
        var left = plateAt(helper, new BlockPos(5, 4, 7));
        var right = plateAt(helper, new BlockPos(9, 4, 7));
        var vehicle = spawnVehicle(helper, left, right);
        readyPlates(helper, vehicle).thenExecute(() -> {
            try {
                var center = left.rootSubPart.getPresentationPosition()
                        .lerp(right.rootSubPart.getPresentationPosition(), 0.5).add(0, 4, 0);
                var type = helper.getLevel().damageSources().explosion(null, null).typeHolder();
                var source = new DamageSource(type, center);
                vehicle.getActorEntity().hurt(source, 120f);
                for (var plate : List.of(left, right)) {
                    var hits = plate.rootSubPart.getAccumulatedHits().stream()
                            .map(SubPartDamageEvent.Pre::getCtx).filter(ctx -> ctx.source() == source).toList();
                    helper.assertTrue(hits.size() == 1, "每块板应有一次爆炸命中，实际 " + hits.size());
                    var ctx = hits.getFirst();
                    helper.assertTrue(ctx.baseDamage() == 60f && Math.abs(ctx.penetration() - 23.653721f) < 1e-4f,
                            "每框伤害与穿深实际为 " + ctx.baseDamage() + " / " + ctx.penetration());
                }
            } finally {
                ObjectManager.removeVehicle(vehicle, false);
            }
        }).thenSucceed();
    }

    /**
     * 主线程用独立命名空间运行 TaCZ 专项，靶板就绪后才加载引用可选依赖的测试弹。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(templateNamespace = "machine_max_tacz", template = "vehicle_platform",
            batch = "mmTacz", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void taczDeliversOneVehicleHit(GameTestHelper helper) {
        var plate = plateAt(helper, new BlockPos(7, 4, 7));
        var vehicle = spawnVehicle(helper, plate);
        readyPlates(helper, vehicle).thenExecute(() -> {
            try {
                TaczVehicleShot.verify(helper, vehicle.getActorEntity(), plate.rootSubPart);
            } finally {
                ObjectManager.removeVehicle(vehicle, false);
            }
        }).thenSucceed();
    }

    /**
     * 主线程让两支箭同时落向水平靶板。每支箭应各有一次未击穿命中，保留首次反弹，
     * 重力使它们落回同一面时结束飞行，只有允许拾取的箭掉落物品。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void fallingArrowHitsArmorOnce(GameTestHelper helper) {
        var level = helper.getLevel();
        var anchor = new BlockPos(7, 4, 7);
        var vehicle = spawnVehicle(helper, plateAt(helper, anchor));
        var host = vehicle.findPart(vehicle.uuid).rootSubPart;
        var arrow = new Arrow(EntityType.ARROW, level);
        arrow.pickup = AbstractArrow.Pickup.ALLOWED;
        var spectral = new SpectralArrow(EntityType.SPECTRAL_ARROW, level);
        spectral.pickup = AbstractArrow.Pickup.CREATIVE_ONLY;
        var arrows = List.of(arrow, spectral);
        var hits = new ArrayList<SubPartDamageEvent.Pre>();
        Consumer<SubPartDamageEvent.Pre> listener = event -> {
            if (event.getSubPart() == host && event.getCtx().source().getDirectEntity() instanceof AbstractArrow) {
                hits.add(event);
            }
        };
        boolean[] bounced = new boolean[1];
        readyPlates(helper, vehicle)
                .thenExecute(() -> {
                    var center = host.getPresentationPosition();
                    arrow.setPos(center.add(-0.5, 1, 0));
                    spectral.setPos(center.add(0.5, 1, 0));
                    for (var shot : arrows) {
                        shot.setDeltaMovement(0, -2, 0);
                        helper.assertTrue(level.addFreshEntity(shot), "原版箭应成功生成");
                    }
                    NeoForge.EVENT_BUS.addListener(listener);
                })
                .thenExecuteAfter(2, () -> bounced[0] = arrows.stream()
                        .allMatch(shot -> shot.isAlive() && shot.getDeltaMovement().y > 0))
                .thenExecuteAfter(58, () -> {
                    try {
                        helper.assertTrue(bounced[0], "首次未击穿应保留原版反弹");
                        for (var shot : arrows) {
                            var contacts = hits.stream().filter(hit -> hit.getCtx().source().getDirectEntity() == shot).toList();
                            helper.assertTrue(contacts.size() == 1, shot + " 应命中靶板一次，实际 " + contacts.size() + " 次");
                            var hit = contacts.getFirst();
                            helper.assertTrue(hit.getCtx().penetrationResult() == PenetrationResult.BLOCKED
                                    && hit.getDamageAmount() == 0f, "落箭应被装甲挡住且无伤害");
                            helper.assertTrue(shot.isRemoved(), "箭不能在板面上持续反弹");
                        }
                        helper.assertItemEntityCountIs(Items.ARROW, anchor, 5, 1);
                        helper.assertItemEntityCountIs(Items.SPECTRAL_ARROW, anchor, 5, 0);
                    } finally {
                        NeoForge.EVENT_BUS.unregister(listener);
                        arrows.forEach(AbstractArrow::discard);
                        ObjectManager.removeVehicle(vehicle, false);
                    }
                }).thenSucceed();
    }

    /**
     * 主线程向下射箭，让下方载具 A 将箭弹向上方载具 B，再回落至 A。两车各自只结算一次。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void arrowReturningFromAnotherVehicleHitsEachOnce(GameTestHelper helper) {
        checkRebound(helper, false);
    }

    /**
     * 主线程验证同车两块板可独立挡箭，回到第一块时不得重复结算。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void arrowReturningFromSameVehicleHitsEachZoneOnce(GameTestHelper helper) {
        checkRebound(helper, true);
    }

    /**
     * 主线程让同一支箭先后接触下板、上板、下板，对照原版接触和部件结算次数。
     *
     * @param helper 服务端游戏测试环境
     * @param sameVehicle 两块板是否共用一个载具代理
     */
    private static void checkRebound(GameTestHelper helper, boolean sameVehicle) {
        var anchor = new BlockPos(7, 4, 7);
        var lower = plateAt(helper, anchor);
        var upper = plateAt(helper, anchor.above(2));
        var vehicles = sameVehicle ? List.of(spawnVehicle(helper, lower, upper))
                : List.of(spawnVehicle(helper, lower), spawnVehicle(helper, upper));
        var arrow = new Arrow(EntityType.ARROW, helper.getLevel());
        // 分别记录原版接触和部件结算，确保箭确实返回 A，而非在 B 处提前消失。
        var impacts = new ArrayList<Entity>();
        Consumer<ProjectileImpactEvent> impactListener = event -> {
            if (event.getProjectile() == arrow && event.getRayTraceResult() instanceof EntityHitResult hit) {
                impacts.add(hit.getEntity());
            }
        };
        var hits = new ArrayList<SubPart>();
        Consumer<SubPartDamageEvent.Pre> listener = event -> {
            if (event.getCtx().source().getDirectEntity() == arrow) hits.add(event.getSubPart());
        };
        readyPlates(helper, vehicles.toArray(VehicleCore[]::new))
                .thenExecute(() -> {
                    // 起点靠近上板，原版反弹后的上行距离足以碰到 B。
                    arrow.setPos(upper.rootSubPart.getPresentationPosition().add(0, -0.35, 0));
                    arrow.setDeltaMovement(0, -2.5, 0);
                    helper.assertTrue(helper.getLevel().addFreshEntity(arrow), "原版箭应成功生成");
                    NeoForge.EVENT_BUS.addListener(impactListener);
                    NeoForge.EVENT_BUS.addListener(listener);
                })
                .thenExecuteAfter(60, () -> {
                    try {
                        var a = vehicles.getFirst().getActorEntity();
                        var b = vehicles.getLast().getActorEntity();
                        helper.assertTrue(impacts.equals(List.of(a, b, a)),
                                "箭应从 A 弹向 B 后落回 A，实际 " + impacts);
                        helper.assertTrue(hits.equals(List.of(lower.rootSubPart, upper.rootSubPart)),
                                "A → B → A 应只结算 A、B 各一次，实际 " + hits);
                        helper.assertTrue(arrow.isRemoved(), "回落至 A 的箭应结束飞行");
                    } finally {
                        NeoForge.EVENT_BUS.unregister(impactListener);
                        NeoForge.EVENT_BUS.unregister(listener);
                        arrow.discard();
                        vehicles.forEach(vehicle -> ObjectManager.removeVehicle(vehicle, false));
                    }
                }).thenSucceed();
    }

    /**
     * 主线程用弩构造原版箭，穿透等级由游戏读取。
     *
     * @param helper 服务端游戏测试环境
     * @param rank 弩的穿透附魔等级，零表示无附魔，正数可超过原版生存上限
     * @return 尚未入世的箭
     */
    private static Arrow piercingArrow(GameTestHelper helper, int rank) {
        var level = helper.getLevel();
        var bow = new ItemStack(Items.CROSSBOW);
        if (rank > 0) bow.enchant(level.holderLookup(Registries.ENCHANTMENT).getOrThrow(Enchantments.PIERCING), rank);
        var arrow = new Arrow(level, 0, 0, 0, new ItemStack(Items.ARROW), bow);
        helper.assertTrue(arrow.getPierceLevel() == rank, "箭应继承弩的穿透等级");
        return arrow;
    }

    /**
     * 主线程用相同伤害的弩箭垂直射击水平靶板。每级增加基础穿深的 15%，
     * 60 点伤害折算后，穿透 I 低于 30 mm，穿透 II 起可击穿。穿透 V 覆盖高等级弩。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void piercingScalesPenetrationWithoutRaisingDamage(GameTestHelper helper) {
        var plate = plateAt(helper, new BlockPos(7, 4, 7));
        var vehicle = spawnVehicle(helper, plate);
        float[] expectedMm = {23.653721f, 27.201779f, 30.749837f, 34.297895f, 37.845953f, 41.394011f};
        var shots = new ArrayList<Arrow>();
        var hits = new ArrayList<BFDamageContext>();
        Consumer<SubPartDamageEvent.Pre> listener = event -> {
            if (event.getSubPart() == plate.rootSubPart) hits.add(event.getCtx());
        };
        readyPlates(helper, vehicle)
                .thenExecute(() -> {
                    var center = plate.rootSubPart.getPresentationPosition();
                    for (int rank = 0; rank < expectedMm.length; rank++) {
                        var arrow = piercingArrow(helper, rank);
                        // 原版入射伤害 = 基础伤害 30 × 速度 2 格/tick，关闭暴击随机量。
                        arrow.setBaseDamage(30);
                        arrow.setCritArrow(false);
                        arrow.setPos(center.add((rank - 2.5) * 0.2, 0.55, 0));
                        arrow.setDeltaMovement(0, -2, 0);
                        helper.assertTrue(helper.getLevel().addFreshEntity(arrow), "弩箭应成功生成");
                        shots.add(arrow);
                    }
                    NeoForge.EVENT_BUS.addListener(listener);
                })
                .thenExecuteAfter(3, () -> {
                    try {
                        for (int rank = 0; rank < expectedMm.length; rank++) {
                            var arrow = shots.get(rank);
                            var contacts = hits.stream().filter(ctx -> ctx.source().getDirectEntity() == arrow).toList();
                            helper.assertTrue(contacts.size() == 1, "穿透等级 " + rank + " 应命中一次，实际 " + contacts.size());
                            var ctx = contacts.getFirst();
                            helper.assertTrue(ctx.baseDamage() == 60f, "附魔不应增加原始伤害，实际 " + ctx.baseDamage());
                            helper.assertTrue(Math.abs(ctx.penetration() - expectedMm[rank]) < 1e-4f,
                                    "穿透等级 " + rank + " 应有 " + expectedMm[rank] + " mm 穿深，实际 " + ctx.penetration());
                            var result = rank < 2 ? PenetrationResult.BLOCKED : PenetrationResult.PENETRATED;
                            helper.assertTrue(ctx.penetrationResult() == result, "穿透等级 " + rank + " 应为 " + result);
                        }
                    } finally {
                        NeoForge.EVENT_BUS.unregister(listener);
                        shots.forEach(Arrow::discard);
                        ObjectManager.removeVehicle(vehicle, false);
                    }
                }).thenSucceed();
    }

    /**
     * 主线程模拟其他模组为穿透 IV 箭提供独立弹道参数。显式的 25 mm 穿深应被前板挡住，
     * 即使原始伤害足以打穿，或给显式穿深再加成后足以打穿。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void piercingPreservesExplicitPenetration(GameTestHelper helper) {
        var plate = plateAt(helper, new BlockPos(7, 4, 7));
        var vehicle = spawnVehicle(helper, plate);
        var arrow = piercingArrow(helper, 4);
        var hits = new ArrayList<BFDamageContext>();
        Consumer<SubPartDamageEvent.Pre> listener = event -> {
            if (event.getCtx().source().getDirectEntity() == arrow) hits.add(event.getCtx());
        };
        readyPlates(helper, vehicle).thenExecute(() -> {
            NeoForge.EVENT_BUS.addListener(listener);
            try {
                // 几何来自投射物，外部上下文只携带弹道数据，走载具的投射物分支。
                var channel = (IProjectileMixin) arrow;
                channel.machine_Max$setHitSubPart(plate.rootSubPart);
                channel.machine_Max$setHitBox(plate.rootSubPart.findStrongestHitBox());
                var shot = BFDamageContext.builder().source(helper.getLevel().damageSources().arrow(arrow, arrow))
                        .baseDamage(100f).penetration(25f).hitPoint(plate.rootSubPart.getPresentationPosition())
                        .hitVelocity(new Vec3(0, -40, 0)).hitNormal(new Vec3(0, 1, 0)).build();
                BFDamageApi.hurt(vehicle.getActorEntity(), shot);
                helper.assertTrue(hits.size() == 1, "应只结算一次外部弹道命中");
                var ctx = hits.getFirst();
                helper.assertTrue(ctx.baseDamage() == 100f && ctx.penetration() == 25f,
                        "外部伤害与穿深应原样保留，实际 " + ctx.baseDamage() + " / " + ctx.penetration());
                helper.assertTrue(ctx.penetrationResult() == PenetrationResult.BLOCKED, "外部穿深不足时应被挡住");
            } finally {
                NeoForge.EVENT_BUS.unregister(listener);
                arrow.discard();
                ObjectManager.removeVehicle(vehicle, false);
            }
        }).thenSucceed();
    }

    /**
     * 主线程验证穿透 I 碰到挡住箭的前车后会反弹，不能沿旧射线或回落时越过前车。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void piercingArrowCannotBypassBlockingPlate(GameTestHelper helper) {
        checkBlockedPiercingArrow(helper, false);
    }

    /**
     * 主线程验证未击穿时受击面可以受到钝伤，穿透箭仍须被挡住。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void bluntDamageDoesNotLetPiercingArrowThrough(GameTestHelper helper) {
        checkBlockedPiercingArrow(helper, true);
    }

    /**
     * 主线程向前后两车射出穿透箭。保持几何和箭速相同，仅切换前板材料。
     *
     * @param helper 服务端游戏测试环境
     * @param blunt 前板是否使用可产生钝伤的材料
     */
    private static void checkBlockedPiercingArrow(GameTestHelper helper, boolean blunt) {
        var anchor = new BlockPos(7, 6, 7);
        var front = plateAt(helper, anchor);
        var a = spawnVehicle(helper, front);
        var b = spawnVehicle(helper, plateAt(helper, anchor.below()));
        var arrow = piercingArrow(helper, 1);
        var hits = new ArrayList<SubPartDamageEvent.Pre>();
        Consumer<SubPartDamageEvent.Pre> listener = event -> {
            if (event.getCtx().source().getDirectEntity() == arrow) hits.add(event);
        };
        boolean[] bounced = new boolean[1];
        readyPlates(helper, a, b)
                .thenExecute(() -> {
                    if (blunt) {
                        front.rootSubPart.hitBoxes.replaceAll((name, original) -> {
                            var attr = new HitBoxAttr(original.attr.id, original.attr.shapeType, "", "",
                                    ResourceLocation.parse("machine_max:internal_machinery"), original.attr.thickness,
                                    "true", false, null);
                            return new HitBox(front.rootSubPart, attr, name, original.getLocalCenter());
                        });
                    }
                    arrow.setPos(front.rootSubPart.getPresentationPosition().add(0, 0.55, 0));
                    arrow.setDeltaMovement(0, -2.5, 0);
                    helper.assertTrue(helper.getLevel().addFreshEntity(arrow), "穿透箭应成功生成");
                    NeoForge.EVENT_BUS.addListener(listener);
                })
                .thenExecuteAfter(2, () -> bounced[0] = arrow.isAlive() && arrow.getDeltaMovement().y > 0)
                .thenExecuteAfter(28, () -> {
                    try {
                        helper.assertTrue(bounced[0], "穿透附魔不能让箭无视未击穿的装甲");
                        helper.assertTrue(hits.size() == 1 && hits.getFirst().getSubPart() == front.rootSubPart
                                        && hits.getFirst().getCtx().penetrationResult() == PenetrationResult.BLOCKED,
                                "只能结算前车的一次阻挡，实际 " + hits.size() + " 次");
                        helper.assertTrue((hits.getFirst().getDamageAmount() > 0) == blunt, "前板钝伤与预期不符");
                        helper.assertTrue(arrow.isRemoved(), "反弹后落回前车的箭应结束飞行");
                    } finally {
                        NeoForge.EVENT_BUS.unregister(listener);
                        arrow.discard();
                        ObjectManager.removeVehicle(a, false);
                        ObjectManager.removeVehicle(b, false);
                    }
                }).thenSucceed();
    }

    /**
     * 主线程用高伤害箭击穿同车两块板，每层都按本次原始伤害计算一次穿深加成。
     * 后方生物是第三个目标，只有穿透 II 的箭可以直接伤到它。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void piercingArrowSharesLimitWithEntities(GameTestHelper helper) {
        var anchor = new BlockPos(7, 6, 7);
        var front = plateAt(helper, anchor);
        var rear = plateAt(helper, anchor.below());
        var vehicle = spawnVehicle(helper, front, rear);
        var first = piercingArrow(helper, 1);
        var second = piercingArrow(helper, 2);
        var cow = helper.spawn(EntityType.COW, anchor.below(3));
        cow.setNoAi(true);
        cow.setNoGravity(true);
        var hits = new ArrayList<SubPartDamageEvent.Pre>();
        Consumer<SubPartDamageEvent.Pre> listener = event -> {
            var source = event.getCtx().source().getDirectEntity();
            if (source != first && source != second) return;
            // 只测箭本身的目标数。两块试验板关闭崩落，避免独立破片先杀死后方生物。
            event.getCtx().extensions().set(MMDamageExtensions.SPALL_PENETRATION_MULTIPLIER, 0f);
            hits.add(event);
        };
        var damageSources = new ArrayList<Entity>();
        Consumer<LivingDamageEvent.Post> cowDamage = event -> {
            if (event.getEntity() == cow && event.getNewDamage() > 0) {
                damageSources.add(event.getSource().getDirectEntity());
            }
        };
        Consumer<Arrow> shoot = arrow -> {
            // 75 点直伤的穿透 I 对每层有 31.61 mm 穿深，足以通过两块独立的 30 mm 靶板。
            arrow.setBaseDamage(25);
            arrow.setPos(front.rootSubPart.getPresentationPosition().add(0, 0.55, 0));
            arrow.setDeltaMovement(0, -3, 0);
            helper.assertTrue(helper.getLevel().addFreshEntity(arrow), "穿透箭应成功生成");
        };
        boolean[] protectedByLimit = new boolean[1];
        readyPlates(helper, vehicle)
                .thenExecute(() -> {
                    cow.setPos(front.rootSubPart.getPresentationPosition().add(0, -3, 0));
                    NeoForge.EVENT_BUS.addListener(listener);
                    NeoForge.EVENT_BUS.addListener(cowDamage);
                    shoot.accept(first);
                })
                .thenExecuteAfter(3, () -> {
                    protectedByLimit[0] = cow.getHealth() == cow.getMaxHealth();
                    shoot.accept(second);
                })
                .thenExecuteAfter(3, () -> {
                    try {
                        for (var arrow : List.of(first, second)) {
                            var contacts = hits.stream().filter(hit -> hit.getCtx().source().getDirectEntity() == arrow).toList();
                            var layers = contacts.stream().map(SubPartDamageEvent.Pre::getSubPart).toList();
                            helper.assertTrue(layers.equals(List.of(front.rootSubPart, rear.rootSubPart)),
                                    "穿透箭应依次击穿同车两层，实际 " + layers);
                            float expectedMm = arrow == first ? 31.612030f : 35.735339f;
                            for (var hit : contacts) {
                                var ctx = hit.getCtx();
                                helper.assertTrue(ctx.penetrationResult() == PenetrationResult.PENETRATED,
                                        "两层都应实际击穿");
                                helper.assertTrue(ctx.baseDamage() == 75f && Math.abs(ctx.penetration() - expectedMm) < 1e-4f,
                                        "两层穿深均应为 " + expectedMm + " mm，实际 " + ctx.penetration());
                            }
                        }
                        helper.assertTrue(protectedByLimit[0], "穿透 I 已命中两层，不能再伤害第三个目标");
                        helper.assertTrue(cow.getHealth() < cow.getMaxHealth(), "穿透 II 应能伤害第三个目标");
                        helper.assertTrue(damageSources.equals(List.of(second)), "后方生物应只被穿透 II 箭直接命中，实际 " + damageSources);
                    } finally {
                        NeoForge.EVENT_BUS.unregister(cowDamage);
                        NeoForge.EVENT_BUS.unregister(listener);
                        first.discard();
                        second.discard();
                        cow.discard();
                        ObjectManager.removeVehicle(vehicle, false);
                    }
                }).thenSucceed();
    }

    /**
     * 主线程先将箭射入石块，再让物理线程驱动靶板水平穿过箭尖。
     * 只移动载具时，静止的箭不应发起攻击，也不应被消耗。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "vehicle_platform", batch = "mmVehicleArrow", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void vehiclePassingOverEmbeddedArrowTakesNoHit(GameTestHelper helper) {
        var level = helper.getLevel();
        var anchor = new BlockPos(7, 4, 7);
        helper.setBlock(anchor.below(), Blocks.STONE);
        var surface = Vec3.atBottomCenterOf(helper.absolutePos(anchor));
        var vehicle = spawnVehicle(helper, plateAt(helper, anchor.west(4)));
        var arrow = new Arrow(EntityType.ARROW, level);
        var hits = new ArrayList<Integer>();
        Consumer<SubPartDamageEvent.Pre> listener = event -> {
            if (event.getCtx().source().getDirectEntity() == arrow) hits.add(arrow.tickCount);
        };
        boolean[] crossed = new boolean[1];
        readyPlates(helper, vehicle)
                .thenExecute(() -> {
                    arrow.setPos(surface.add(0, 1, 0));
                    arrow.setDeltaMovement(0, -2, 0);
                    helper.assertTrue(level.addFreshEntity(arrow), "原版箭应成功生成");
                })
                .thenExecuteAfter(5, () -> {
                    helper.assertTrue(arrow.saveWithoutId(new CompoundTag()).getBoolean("inGround"), "箭应先插入石块");
                    NeoForge.EVENT_BUS.addListener(listener);
                })
                .thenExecute(() -> SparkLevel.submitImmediateTask(level, PPhase.PRE, () -> {
                    var body = vehicle.findPart(vehicle.uuid).rootSubPart.body;
                    body.setPhysicsLocationDp(new Vec3d(surface.x - 4, surface.y + 0.075, surface.z));
                    body.setLinearFactor(Vector3f.UNIT_X);
                    body.setDamping(0, 0);
                    body.setLinearVelocity(new Vector3f(4, 0, 0));
                    body.activate();
                }))
                .thenExecuteFor(45, () -> {
                    // 从上下两面分别射向箭尖，确认箭尖确实进入了靶板命中箱。
                    if (crossed[0]) return;
                    var tip = arrow.position();
                    crossed[0] = RayQueryContext.begin(level, null, tip.add(0, 1, 0), tip, null)
                            .nearestSubPartHitForVehicle(vehicle, null) != null
                            && RayQueryContext.begin(level, null, tip.add(0, -1, 0), tip, null)
                            .nearestSubPartHitForVehicle(vehicle, null) != null;
                })
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(crossed[0], "靶板必须经过插地箭所在位置，车辆位置 " + vehicle.getPosition());
                        helper.assertTrue(hits.isEmpty(), "插地箭不应结算载具命中，实际命中 tick=" + hits);
                        helper.assertTrue(arrow.isAlive() && arrow.saveWithoutId(new CompoundTag()).getBoolean("inGround"),
                                "载具通过后箭应仍插在石块上");
                    } finally {
                        NeoForge.EVENT_BUS.unregister(listener);
                        arrow.discard();
                        ObjectManager.removeVehicle(vehicle, false);
                    }
                }).thenSucceed();
    }
}
