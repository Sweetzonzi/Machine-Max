package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.attachment.CrewReloadAttachment;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoLoaderSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoPath;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoRef;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.IAmmoSupplier;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.RegenAmmoRackSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ReloadJob;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ReloadJobKey;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ReloadJobProgress;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.VehicleStructureChangeEvent;
import io.github.sweetzonzi.machine_max.common.registry.MMAttributes;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 弹药装填作业、预留账本、可回充弹链换新、人工直取与乘员装填倍率契约
 * （合并自 AmmoBeltReplaceGameTest、AmmoJobClaimGameTest、SeatLoaderCandidateGameTest、
 * AmmoRackLedgerGameTest 与 CrewReloadAttachmentGameTest 实体倍率用例）。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class AmmoReloadGameTest {
    private static final String BATCH = "mmAmmoReload";
    private static final double EPSILON = 1.0e-6;

    private AmmoReloadGameTest() {
    }

    /**
     * 1. 自动装弹机与弹药架预留账本完整周期：
     * 空架拒预留 → 退货入账/预留/幂等/兑现/撤销不变量 → 作业受理、独占机构、末尾基线样本、身份释放、
     * 预留撤销终止、交付进膛与空架不建作业。
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 300)
    public static void autoloaderClaimLedgerBaselineAndDelivery(GameTestHelper helper) {
        RegularPartType type = PartDefinitions.regular(false).get(ResourceLocation.parse("t90a:t90a_turret"));
        helper.assertTrue(type != null, "T90A 炮塔的部件定义必须已加载");
        RegularPart part = PartFactory.createRegular(type, "standard", helper.getLevel());
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        try {
            Map<String, AbstractSubsystem> byName = collectSubsystems(part);
            LauncherSubsystem launcher = require(helper, byName, "subsystem.machine_max.main_launcher", LauncherSubsystem.class);
            LauncherSubsystem otherLauncher = require(helper, byName, "subsystem.machine_max.coax_launcher", LauncherSubsystem.class);
            AmmoLoaderSubsystem autoloader = require(helper, byName, "subsystem.machine_max.main_loader", AmmoLoaderSubsystem.class);
            RegenAmmoRackSubsystem rack = require(helper, byName, "subsystem.machine_max.main_ap_rack", RegenAmmoRackSubsystem.class);

            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            AmmoPath route = requireRoute(helper, launcher, autoloader);
            helper.assertTrue(route.provider() == rack && launcher.isActive() && autoloader.isActive(),
                    "装弹机喂弹线应指向主 AP 弹药架且双方均激活");

            // A. 弹药架账本不变量（原 AmmoRackLedgerGameTest）
            AmmoBelt spec = rack.getDeliverySpec();
            int oneBelt = spec.length();
            int subPartId = part.rootSubPart.getId();
            ReloadJobKey ledgerKey = new ReloadJobKey(subPartId, 0, new AmmoRef(subPartId, 1), new AmmoRef(subPartId, 2));
            helper.assertTrue(rack.getAmmoCount() == 0 && rack.reserve(ledgerKey) == null && rack.getReservedTotal() == 0,
                    "空架不授出预留且不产生份额");
            helper.assertTrue(rack.returnBelt(spec.freshCopy(oneBelt)) && rack.getAmmoCount() == oneBelt,
                    "退货应整份计入库存");
            IAmmoSupplier.Grant grant = rack.reserve(ledgerKey);
            helper.assertTrue(grant != null && grant.reservedCount() == oneBelt
                            && rack.getAmmoCount() == oneBelt && rack.getReservedTotal() == oneBelt
                            && rack.getAvailableCount() == 0 && rack.holdsReservation(ledgerKey, oneBelt)
                            && rack.reserve(ledgerKey).reservedCount() == oneBelt,
                    "预留不扣实际库存、减少可分配量且同身份重复申请幂等");
            AmmoBelt delivered = rack.deliverReserved(ledgerKey);
            helper.assertTrue(delivered != null && delivered.remaining() == oneBelt
                            && rack.getAmmoCount() == 0 && rack.getReservedTotal() == 0
                            && rack.deliverReserved(ledgerKey) == null && !rack.holdsReservation(ledgerKey, oneBelt),
                    "兑现按份额扣一次库存、R 归零且同身份只兑现一次");
            helper.assertTrue(rack.returnBelt(spec.freshCopy(oneBelt)) && rack.reserve(ledgerKey) != null,
                    "下一轮应能在同一键上重新受理");
            rack.releaseReservation(ledgerKey);
            helper.assertTrue(rack.getReservedTotal() == 0 && rack.getAmmoCount() == oneBelt,
                    "撤销预留只减承诺不改库存");

            // B. 作业受理、独占机构、身份匹配释放与预留撤销终止
            int stock = rack.getAmmoCount();
            launcher.setCurrentRoute(route);
            launcher.onTick();
            ReloadJob job = launcher.getReloadJob();
            helper.assertTrue(job != null && job.round() > 0 && job.elapsedTicks() == 1
                            && launcher.getCurrentRoute() == route
                            && !autoloader.isClaimedByOther(launcher) && autoloader.isClaimedByOther(otherLauncher)
                            && autoloader.holdsCommitment(launcher)
                            && job.reservedCount() > 0 && rack.getReservedTotal() == job.reservedCount()
                            && rack.getAvailableCount() == stock - job.reservedCount() && rack.getAmmoCount() == stock
                            && job.transporter().equals(AmmoRef.ofTransporter(autoloader))
                            && job.provider().equals(AmmoRef.ofProvider(rack))
                            && AmmoBelt.compareSpec(job.spec(), spec) == 0
                            && rack.holdsReservation(job.key(), job.reservedCount()),
                    "有现货时应受理作业、占住独占机构并冻结来源预留");

            // C. tick 末尾下发进度基线且不逐 tick 重发
            launcher.onPostTick();
            ReloadJobProgress sample = launcher.getReloadProgressSample().orElse(null);
            helper.assertTrue(sample != null && sample.round() == job.round()
                            && sample.elapsed() == 1 && sample.total() == job.totalTicks() && sample.stage() == job.stage(),
                    "tick 末尾基线必须等于本 tick 结束时的进度");

            ReloadJobKey staleKey = new ReloadJobKey(job.key().subPartId(), job.key().launcherIndex(),
                    new AmmoRef(9999, 9999), job.key().provider());
            autoloader.releaseClaim(launcher, staleKey);
            helper.assertTrue(autoloader.isClaimedByOther(otherLauncher) && launcher.getReloadJob() == job,
                    "身份不匹配的释放不得摘掉占用");
            launcher.onTick();
            launcher.onPostTick();
            helper.assertTrue(job.elapsedTicks() == 2
                            && launcher.getReloadProgressSample().orElseThrow().elapsed() == 1,
                    "普通推进不得重发进度基线样本");

            rack.releaseReservation(job.key());
            launcher.onTick();
            helper.assertTrue(launcher.getReloadJob() == null && launcher.lastEndedRound() == job.round()
                            && !launcher.lastEndWasDelivered() && rack.getReservedTotal() == 0
                            && !autoloader.isClaimedByOther(otherLauncher),
                    "预留撤销时应按未交付收尾并释放独占机构");

            // D. 完整交付进膛并扣减实际库存，随后空架不再建作业
            launcher.onTick();
            ReloadJob deliveryJob = launcher.getReloadJob();
            helper.assertTrue(deliveryJob != null && !launcher.lastEndWasDelivered(), "新一轮应重新受理");
            for (int i = 0; i < 200 && launcher.getReloadJob() != null; i++) launcher.onTick();
            helper.assertTrue(launcher.getReloadJob() == null && launcher.lastEndedRound() == deliveryJob.round()
                            && launcher.lastEndWasDelivered() && launcher.getChamberedType() != null
                            && rack.getAmmoCount() == stock - deliveryJob.reservedCount()
                            && rack.getReservedTotal() == 0 && rack.getAvailableCount() == 0
                            && !autoloader.isClaimedByOther(otherLauncher),
                    "机械段走完应兑现进膛、扣一次库存并释放机构");

            launcher.onTick();
            helper.assertTrue(launcher.getReloadJob() == null && !autoloader.isClaimedByOther(otherLauncher),
                    "无库存时不得建作业或占机构");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /** 2. 打空的可回充弹链应立即退回并换新，而不是留在原位等待自身回充。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 200)
    public static void spentRechargeableBeltIsReplacedInsteadOfWaitingForItsRecharge(GameTestHelper helper) {
        RegularPartType type = PartDefinitions.regular(false).get(ResourceLocation.parse("k17:k17_turret"));
        helper.assertTrue(type != null, "K17 炮塔的部件定义必须已加载");
        RegularPart part = PartFactory.createRegular(type, "default", helper.getLevel());
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        try {
            Map<String, AbstractSubsystem> byName = collectSubsystems(part);
            LauncherSubsystem launcher = require(helper, byName, "subsystem.machine_max.main_launcher", LauncherSubsystem.class);
            AmmoLoaderSubsystem autoloader = require(helper, byName, "subsystem.machine_max.main_loader", AmmoLoaderSubsystem.class);
            RegenAmmoRackSubsystem rack = require(helper, byName, "subsystem.machine_max.main_rack", RegenAmmoRackSubsystem.class);

            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            AmmoPath route = requireRoute(helper, launcher, autoloader);
            helper.assertTrue(route.provider() == rack, "喂弹线必须是主弹药架");
            AmmoBelt spec = rack.getDeliverySpec();
            helper.assertTrue(spec.hasRecharge() && rack.returnBelt(spec.freshCopy(spec.length()))
                    && !launcher.hasRoundToFire(), "夹具应为带回充规格的空膛发射器");

            launcher.setCurrentRoute(route);
            launcher.onTick();
            for (int i = 0; i < 300 && launcher.getLoadedBelt() == null; i++) launcher.onTick();
            AmmoBelt first = launcher.getLoadedBelt();
            helper.assertTrue(first != null && first.hasRecharge() && first.remaining() == spec.length(),
                    "首次装填应交付整份可回充弹链");

            while (first.remaining() > 0) first.consumeNext();
            helper.assertTrue(!launcher.hasRoundToFire(), "打空后无待发弹");
            int room = rack.getCapacity() - rack.getAmmoCount();
            helper.assertTrue(room > 0 && rack.returnBelt(spec.freshCopy(Math.min(room, spec.length()))),
                    "补回一份现货");
            launcher.onTick();

            ReloadJob job = launcher.getReloadJob();
            helper.assertTrue(job != null && launcher.getLoadedBelt() == null,
                    "打空的可回充弹链应立即受理换新并退回空链");
            for (int i = 0; i < 300 && launcher.getReloadJob() != null; i++) launcher.onTick();
            AmmoBelt replaced = launcher.getLoadedBelt();
            helper.assertTrue(launcher.getReloadJob() == null && launcher.lastEndedRound() == job.round()
                            && launcher.lastEndWasDelivered() && replaced != null && replaced != first
                            && replaced.remaining() > 0,
                    "换新交付后应挂上带余量的新弹链");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /**
     * 3. 乘员人工装填倍率（属性 × 药水净等级钳位）、座位候选快照生命周期与人力直取完整流程。
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 400)
    public static void manualReloadPathAndCrewLoaderCandidate(GameTestHelper helper) {
        RegularPartType type = PartDefinitions.regular(false).get(ResourceLocation.parse("m1a2_sep:m1a2_turret"));
        helper.assertTrue(type != null, "M1A2 SEP 炮塔的部件定义必须已加载");
        RegularPart part = PartFactory.createRegular(type, "desert", helper.getLevel());
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        LivingEntity operator = null;
        try {
            Map<String, AbstractSubsystem> byName = collectSubsystems(part);
            LauncherSubsystem launcher = require(helper, byName, "subsystem.machine_max.main_launcher", LauncherSubsystem.class);
            RegenAmmoRackSubsystem rack = require(helper, byName, "subsystem.machine_max.main_ap_rack", RegenAmmoRackSubsystem.class);
            SeatSubsystem seat = require(helper, byName, "subsystem.machine_max.loader_seat", SeatSubsystem.class);
            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);

            // A. 空座无候选；乘员属性与药水净等级合成有效时间倍率并反映到座位候选快照
            helper.assertTrue(!seat.isOccupied() && seat.loaderCandidate() == null, "空座位不能产生装填候选");
            operator = new ArmorStand(EntityType.ARMOR_STAND, helper.getLevel());
            helper.getLevel().addFreshEntity(operator);
            CrewReloadAttachment crew = CrewReloadAttachment.of(operator);
            assertNear(helper, crew.effectiveMultiplier(), 1.0, "无加成时为标准人力");

            crewSpeed(operator).setBaseValue(2.0);
            seat.passenger = operator;
            seat.refreshSyncBaseline();
            SeatSubsystem.LoaderCandidate candidate = seat.loaderCandidate();
            helper.assertTrue(candidate != null && candidate.personId().equals(operator.getUUID()) && candidate.usable(),
                    "有存活乘员时候选身份与可用性正确");
            assertNear(helper, candidate.multiplier(), 0.5, "属性 2.0 对应时间倍率 0.5");

            crewSpeed(operator).setBaseValue(1.0);
            addEffect(helper, operator, MobEffects.DIG_SPEED, 0);
            assertNear(helper, crew.effectiveMultiplier(), 1.0 / 1.2, "急迫 I 每级 +20% 速度");
            addEffect(helper, operator, MobEffects.DIG_SPEED, 1);
            addEffect(helper, operator, MobEffects.DIG_SLOWDOWN, 1);
            assertNear(helper, crew.effectiveMultiplier(), 1.0, "急迫 II 与挖掘疲劳 II 净等级抵消");
            operator.removeEffect(MobEffects.DIG_SPEED);
            addEffect(helper, operator, MobEffects.DIG_SLOWDOWN, 2);
            assertNear(helper, crew.effectiveMultiplier(), 2.0, "挖掘疲劳 III 撞下限 0.5 速度");
            operator.removeEffect(MobEffects.DIG_SLOWDOWN);
            addEffect(helper, operator, MobEffects.DIG_SPEED, 4);
            assertNear(helper, crew.effectiveMultiplier(), 0.5, "急迫 V 撞上限 2.0 速度");
            crewSpeed(operator).setBaseValue(0.5);
            assertNear(helper, crew.effectiveMultiplier(), 1.0, "属性 0.5 × 药水 2.0 抵消");

            // 恢复标准人力后跑通人力直取路径
            operator.removeEffect(MobEffects.DIG_SPEED);
            crewSpeed(operator).setBaseValue(1.0);
            seat.refreshSyncBaseline();
            assertNear(helper, seat.loaderCandidate().multiplier(), 1.0, "恢复标准人力后候选倍率跟随刷新");

            helper.assertTrue(launcher.getHumanReloadTimeTicks() > 0, "主炮必须声明人工装填流程");
            AmmoBelt spec = rack.getDeliverySpec();
            helper.assertTrue(rack.returnBelt(spec.freshCopy(spec.length())), "弹药架应接收现货");
            int stock = rack.getAmmoCount();
            AmmoPath manual = launcher.getRoutes().stream()
                    .filter(c -> c.transporter().isHuman()).findFirst().orElse(null);
            helper.assertTrue(manual != null && manual.provider() == rack, "应发现从弹药架直取的人力路");
            launcher.setCurrentRoute(manual);
            launcher.onTick();
            ReloadJob job = launcher.getReloadJob();
            helper.assertTrue(job != null && job.stage() == ReloadJob.Stage.HUMAN && job.transporter().isNone()
                            && job.provider().equals(AmmoRef.ofProvider(rack))
                            && job.totalTicks() == launcher.getHumanReloadTimeTicks()
                            && job.reservedCount() > 0 && rack.getAmmoCount() == stock,
                    "人力直取应从人工段开始、按基准时长计时且开工只预留不扣库存");
            for (int i = 0; i < 300 && launcher.getReloadJob() != null; i++) launcher.onTick();
            helper.assertTrue(launcher.getReloadJob() == null && launcher.lastEndedRound() == job.round()
                            && launcher.lastEndWasDelivered() && launcher.getChamberedType() != null
                            && rack.getAmmoCount() == stock - job.reservedCount() && rack.getReservedTotal() == 0,
                    "人力直取完成后应进膛并扣减一次库存");

            // 乘员移除后候选不可用，离座后清空
            operator.discard();
            seat.refreshSyncBaseline();
            SeatSubsystem.LoaderCandidate removed = seat.loaderCandidate();
            helper.assertTrue(removed != null && !removed.usable(), "已移除乘员不得作为可用执行者");
            seat.passenger = null;
            helper.assertTrue(seat.loaderCandidate() == null, "清空乘员后候选为空");
            helper.succeed();
        } finally {
            if (operator != null && !operator.isRemoved()) operator.discard();
            vehicle.onRemoveFromLevel();
        }
    }

    private static AmmoPath requireRoute(GameTestHelper helper, LauncherSubsystem launcher,
                                         AmmoLoaderSubsystem transporter) {
        AmmoPath route = launcher.getRoutes().stream()
                .filter(candidate -> candidate.transporter() == transporter)
                .findFirst().orElse(null);
        helper.assertTrue(route != null, launcher.name + " 必须有一条以 " + transporter.name + " 为运输者的路");
        return route;
    }

    private static Map<String, AbstractSubsystem> collectSubsystems(RegularPart part) {
        Map<String, AbstractSubsystem> byName = new LinkedHashMap<>();
        part.subParts.values().forEach(sub -> sub.ownSubsystems().forEach(s -> byName.put(s.getName(), s)));
        return byName;
    }

    private static <T extends AbstractSubsystem> T require(GameTestHelper helper, Map<String, AbstractSubsystem> byName,
                                                           String name, Class<T> type) {
        AbstractSubsystem subsystem = byName.get(name);
        helper.assertTrue(subsystem != null && type.isInstance(subsystem), "缺少预期子系统：" + name);
        return type.cast(subsystem);
    }

    private static AttributeInstance crewSpeed(LivingEntity operator) {
        AttributeInstance attribute = operator.getAttribute(MMAttributes.CREW_RELOAD_SPEED);
        if (attribute == null) throw new IllegalStateException("乘员身上没有 crew_reload_speed 属性实例");
        return attribute;
    }

    private static void addEffect(GameTestHelper helper, LivingEntity operator, Holder<MobEffect> effect, int amplifier) {
        helper.assertTrue(operator.addEffect(new MobEffectInstance(effect, 600, amplifier)), "应能施加药水效果");
    }

    private static void assertNear(GameTestHelper helper, double actual, double expected, String message) {
        helper.assertTrue(Math.abs(actual - expected) < EPSILON, message + "：期望 " + expected + "，实际 " + actual);
    }
}
