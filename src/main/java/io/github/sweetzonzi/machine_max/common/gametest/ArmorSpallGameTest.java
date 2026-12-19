package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 板后产片的整条落地链：{@code SubPart#hurt} 判定 → 冻结局部几何 → 物理线程 {@code PPhase.PRE} 创建。
 *
 * <p>被测契约：一次已接受的命中在入口事件之后按材质 {@code armor.spall} 判定，片数由
 * {@code full_fragments_per_10_mm × t / 10} 与相对穿深给出，破片以
 * {@code base_velocity × min(1, P_eff / P_full_speed)} 出射，从命中点生成并带着产生它的命中区的豁免，
 * 作为真实投射物登记到维度对象表。三条"不产片"的排除同样固定：入口事件取消、没有接触几何
 * （上下文不带命中箱）、崩落倍率为 0。</p>
 *
 * <p>破片由物理线程创建，主线程在哪个 tick 看到它取决于两个线程的相对相位，因此所有涉及"这一束
 * 有没有出来"的检查都改在物理线程采样：命中之后紧接着提交一个同相位的 {@code PRE} 任务，它排在
 * 产片任务之后执行，执行时整束已经登记。采样结果交给主线程的断言，等待本身走
 * {@code thenWaitUntil}（条件不成立时每 tick 重试），不用固定延迟去赌相位。</p>
 *
 * <p>探针材质在用例内注册（{@link HitBoxAttr} 构造时就把材质解析进缓存，注册只在构造那一刻生效），
 * 宿主零件按注册名排序后取第一个可用的子零件，使不同启动校验到同一份几何。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ArmorSpallGameTest {
    private static final String BATCH = "mmSpall";

    /** 探针材质 id：只在用例内注册，不与内容包重名。 */
    private static final ResourceLocation MATERIAL = ResourceLocation.parse("machine_max_test:spall_plate");
    /** 内置破片弹种。 */
    private static final ResourceLocation PROJECTILE = ResourceLocation.parse("machine_max:steel_spall");
    /** 探针命中箱的物理厚度（mm）。 */
    private static final float THICKNESS_MM = 20f;
    /** 满额入射有效穿深（mm RHA）：相对穿深 40/20 = 2.0，达到满额比值。 */
    private static final float FULL_PENETRATION_MM = 40f;
    /** 满额片数：4 片/10mm × 20mm / 10mm。 */
    private static final int EXPECTED_COUNT = 8;
    /** 探针命中点相对宿主刚体质心的高度（m）：让破片生在空处，飞行路径上没有其他几何。 */
    private static final float PROBE_HEIGHT_M = 4f;

    private ArmorSpallGameTest() {
    }

    /** 宿主零件与产片子零件。 */
    private record Fixture(RegularPart part, SubPart subPart) {
    }

    /** 一例的固定装置：零件、宿主子零件、装配体、探针命中箱。 */
    private record Probe(RegularPart part, SubPart host, ProbeAssembly assembly, HitBox box) {
    }

    /**
     * 挑一个没有履带的子零件当宿主：履带存活时装甲层会换成履带材质与厚度，探针材质读不到。
     *
     * @param level 测试维度
     * @return 宿主零件与其子零件
     */
    private static Fixture fixture(Level level) {
        for (RegularPartType type : sortedTypes()) {
            for (String variant : type.variants.keySet().stream().sorted().toList()) {
                RegularPart part = PartFactory.createRegular(type, variant, level);
                SubPart host = part.subParts.values().stream()
                        .filter(child -> child.trackLink == null && !child.hitBoxes.isEmpty())
                        .min(Comparator.comparing(SubPart::getName))
                        .orElse(null);
                if (host != null) return new Fixture(part, host);
                part.discardUnattached();
            }
        }
        throw new IllegalStateException("需要至少一个带命中箱、不带履带的子零件作为产片宿主");
    }

    /** 普通部件定义按注册名排序：定义表是哈希映射，不排序会让用例选到不同部件。 */
    private static List<RegularPartType> sortedTypes() {
        return PartDefinitions.regular(false).entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .toList();
    }

    /**
     * 注册探针材质：只配产片相关字段，抗穿系数 1.0 且关掉入射角效应，
     * 使等效装甲正好等于探针命中箱的物理厚度。
     */
    private static MaterialAttr probeMaterial() {
        return MaterialAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"armor":{"rha":1.0,"angle_effect":false,
                "spall":{"projectile":"machine_max:steel_spall","full_fragments_per_10_mm":4}}}
                """)).getOrThrow();
    }

    /**
     * 把宿主零件送进物理世界，并造一块用探针材质的命中箱。
     *
     * <p>各例用不同的世界坐标，避免彼此的破片互相干扰。零件放在小坐标处：结构方块本身可能落在
     * ±1e7，那里 float 射线只有米级精度，会把用例变成精度测试而不是产片测试。</p>
     *
     * <p>探针命中箱的 {@code id} 取宿主真实命中箱的 id，使产片构造的起步豁免键与命中管线为这块零件
     * 构造的键同形；命中点放在宿主上方 {@value #PROBE_HEIGHT_M} 米，破片生在空处，飞行路径上没有
     * 本件的其他命中箱、也没有邻近用例的零件，片数与初速才是确定值。</p>
     *
     * @param helper 用例上下文
     * @param x      该例零件的世界 X 坐标
     * @return 固定装置
     */
    private static Probe prepare(GameTestHelper helper, float x) {
        return prepare(helper, x, THICKNESS_MM);
    }

    /**
     * 同上，但显式给出命中箱厚度：用来让两块板在同一 {@code P_eff} 下得到不同的相对穿深。
     *
     * @param helper      用例上下文
     * @param x           该例零件的世界 X 坐标
     * @param thicknessMm 探针命中箱的物理厚度（mm）
     * @return 固定装置
     */
    private static Probe prepare(GameTestHelper helper, float x, float thicknessMm) {
        Level level = helper.getLevel();
        Fixture fixture = fixture(level);
        ProbeAssembly assembly = new ProbeAssembly(level);
        assembly.addPart(fixture.part());
        fixture.part().setTransform(new Transform().setTranslation(new Vector3f(x, 120f, 8f)));
        fixture.part().addToLevel();
        String zoneId = fixture.subPart().hitBoxes.values().stream()
                .map(hitBox -> hitBox.getAttr().getId())
                .min(Comparator.naturalOrder())
                .orElseThrow();
        MMDynamicRes.MATERIALS.put(MATERIAL, probeMaterial());
        HitBoxAttr attr;
        try {
            attr = new HitBoxAttr(zoneId, "box", "", "", MATERIAL,
                    thicknessMm, "true", false, null);
        } finally {
            MMDynamicRes.MATERIALS.remove(MATERIAL);
        }
        HitBox box = new HitBox(fixture.subPart(), attr, "mm_gametest_spall",
                new Vector3f(0f, PROBE_HEIGHT_M, 0f));
        return new Probe(fixture.part(), fixture.subPart(), assembly, box);
    }

    /** 沿 +Z 打一发。{@code box} 为 {@code null} 时不带命中箱扩展，模拟没有接触几何的兜底伤害。 */
    private static void hit(Level level, SubPart host, @Nullable HitBox box, float penetration, float multiplier) {
        BFDamageContext ctx = BFDamageContext.builder()
                .source(level.damageSources().generic())
                .baseDamage(1f)
                .penetration(penetration)
                .hitVelocity(new Vec3(0, 0, 1))
                .hitNormal(new Vec3(0, 0, -1))
                .hitPoint(box == null ? Vec3.ZERO : box.point(1.0))
                .build();
        if (box != null) ctx.extensions().set(MMDamageExtensions.HIT_BOX, box);
        ctx.extensions().set(MMDamageExtensions.SPALL_PENETRATION_MULTIPLIER, multiplier);
        BFDamageApi.hurt(host, ctx);
    }

    /**
     * 在物理线程采样：必须紧跟在命中之后提交，同一 {@code PRE} 相位里排在产片任务之后，
     * 因此采样体执行时整束破片已经登记完毕。
     *
     * <p>不这样采样的话，主线程只能在某个 tick 上"碰运气"看到破片：破片寿命只有
     * {@code 0.6 s}（12 tick），而两端相位差没有上界，固定延迟要么太短漏掉、要么太长等到寿命结束。</p>
     *
     * @param host    宿主子零件（提交到它的物理队列）
     * @param sampler 采样体，在物理线程执行
     */
    private static void sampleOnPhysicsThread(SubPart host, Runnable sampler) {
        host.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            sampler.run();
            return null;
        });
    }

    /**
     * 等物理线程采样落地。
     *
     * <p>条件不成立时 {@code thenWaitUntil} 每 tick 重试，直到测试自身的超时，因此这里不赌相位。</p>
     *
     * @param helper 用例上下文
     * @param sample 采样结果落点
     */
    private static void awaitSample(GameTestHelper helper, AtomicReference<?> sample) {
        helper.assertTrue(sample.get() != null, "等待物理线程采样，超时");
    }

    /** 当前维度里由产片生成、仍在对象表中的破片。 */
    private static List<BallisticProjectile> fragments(Level level) {
        Map<Integer, DestroyableObject> objects = ObjectManager.levelDestroyableObjects.get(level);
        if (objects == null) return List.of();
        List<BallisticProjectile> found = new ArrayList<>();
        for (DestroyableObject object : objects.values()) {
            if (object instanceof BallisticProjectile projectile
                    && PROJECTILE.equals(projectile.getProjectileType().getRegistryKey())) {
                found.add(projectile);
            }
        }
        return found;
    }

    /** 本维度里当前破片的对象 id 集合，作为"这一例新产了几片"的基线。 */
    private static Set<Integer> fragmentIds(Level level) {
        Set<Integer> ids = new HashSet<>();
        for (BallisticProjectile fragment : fragments(level)) ids.add(fragment.getId());
        return ids;
    }

    /** 基线之后新出现的破片。批次内各例共用一个维度，只看新 id 才不会被上一例的残留干扰。 */
    private static List<BallisticProjectile> newFragments(Level level, Set<Integer> baseline) {
        List<BallisticProjectile> fresh = new ArrayList<>();
        for (BallisticProjectile fragment : fragments(level)) {
            if (!baseline.contains(fragment.getId())) fresh.add(fragment);
        }
        return fresh;
    }

    /** 收掉这一例的零件与装配体。 */
    private static void cleanup(Probe probe) {
        probe.part().destroy();
        probe.assembly().removePart(probe.part());
    }

    /**
     * 命中一次，并在同一物理相位采样：整束以半速出射，并且各自带着产生它的那个命中区的豁免。
     *
     * <p>豁免按命中箱 id 核对：产片用上下文命中箱的 {@code id} 构造 {@code PenetrationKey}，
     * 键的两半与命中管线由碰撞结果构造的一致，这一发才不会再结算产生它的那块板。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH + "Accepted", timeoutTicks = 200)
    public static void acceptedHitLaunchesFragmentsFromTheHitPoint(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 8f);
        Set<Integer> before = fragmentIds(level);
        AtomicReference<List<BallisticProjectile>> burst = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> {
                    hit(level, probe.host(), probe.box(), FULL_PENETRATION_MM, 1f);
                    sampleOnPhysicsThread(probe.host(),
                            () -> burst.set(List.copyOf(newFragments(level, before))));
                })
                .thenWaitUntil(() -> awaitSample(helper, burst))
                .thenExecute(() -> {
                    var type = (BallisticProjectileType) MMDynamicRes.SERVER_PROJECTILE_TYPES.get(PROJECTILE);
                    float expectedSpeed = type.getBaseVelocity() * 0.5f;
                    var manager = ObjectManager.getOrCreateProjectileManager(level);
                    var originKey = new PenetrationKey(probe.host(), probe.box().getAttr().getId());
                    List<BallisticProjectile> created = burst.get();
                    helper.assertTrue(created.size() >= EXPECTED_COUNT,
                            "满额命中应创建 " + EXPECTED_COUNT + " 片，实际 " + created.size() + " 片");
                    int atBurstSpeed = 0;
                    int exempted = 0;
                    int expiredAtBirth = 0;
                    for (BallisticProjectile fragment : created) {
                        if (Math.abs(fragment.getVelocity().length() - expectedSpeed) <= expectedSpeed * 0.2f) {
                            atBurstSpeed++;
                        }
                        if (manager.hasPenetrated(fragment.getId(), originKey)) exempted++;
                        // 出生即带寿命：剩余寿命为 0 表示"已过期"，主线程任何按寿命判活的路径都会当场清掉它
                        if (fragment.getLifetime() <= 0) expiredAtBirth++;
                    }
                    helper.assertTrue(expiredAtBirth == 0,
                            "刚生成的破片应带剩余寿命，实际有 " + expiredAtBirth + " 片的寿命已为 0");
                    helper.assertTrue(atBurstSpeed >= EXPECTED_COUNT,
                            "半穿深应给半速 " + expectedSpeed + " m/s，至少 " + EXPECTED_COUNT
                                    + " 片如此，实际 " + atBurstSpeed + " 片");
                    helper.assertTrue(exempted >= EXPECTED_COUNT,
                            "每片都应豁免产生它的命中区，至少 " + EXPECTED_COUNT + " 片如此，实际 "
                                    + exempted + " 片");
                })
                .thenExecute(() -> cleanup(probe))
                .thenSucceed();
    }

    /** 入口事件取消的命中不产片：那是 {@code hurt} 返回 {@code false} 的分支。 */
    @GameTest(template = "part_foundation", batch = BATCH + "Cancelled", timeoutTicks = 200)
    public static void cancelledHitLaunchesNothing(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 12f);
        Set<Integer> before = fragmentIds(level);
        PreCanceller canceller = new PreCanceller(probe.host());
        AtomicReference<Integer> observed = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> NeoForge.EVENT_BUS.register(canceller))
                .thenExecute(() -> {
                    hit(level, probe.host(), probe.box(), FULL_PENETRATION_MM, 1f);
                    sampleOnPhysicsThread(probe.host(),
                            () -> observed.set(newFragments(level, before).size()));
                })
                .thenWaitUntil(() -> awaitSample(helper, observed))
                .thenExecute(() -> NeoForge.EVENT_BUS.unregister(canceller))
                .thenExecute(() -> helper.assertTrue(observed.get() == 0,
                        "入口取消的命中不产片，实际 " + observed.get() + " 片"))
                .thenExecute(() -> cleanup(probe))
                .thenSucceed();
    }

    /** 没有接触几何的兜底伤害不产片：上下文不带命中箱时不退到"最强碰撞箱"。 */
    @GameTest(template = "part_foundation", batch = BATCH + "NoGeometry", timeoutTicks = 200)
    public static void fallbackContextWithoutHitBoxLaunchesNothing(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 16f);
        Set<Integer> before = fragmentIds(level);
        AtomicReference<Integer> observed = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> {
                    hit(level, probe.host(), null, FULL_PENETRATION_MM, 1f);
                    sampleOnPhysicsThread(probe.host(),
                            () -> observed.set(newFragments(level, before).size()));
                })
                .thenWaitUntil(() -> awaitSample(helper, observed))
                .thenExecute(() -> helper.assertTrue(observed.get() == 0,
                        "没有命中几何的兜底伤害不产片，实际 " + observed.get() + " 片"))
                .thenExecute(() -> cleanup(probe))
                .thenSucceed();
    }

    /** 崩落倍率为 0 时不产片。 */
    @GameTest(template = "part_foundation", batch = BATCH + "ZeroMultiplier", timeoutTicks = 200)
    public static void zeroMultiplierLaunchesNothing(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 20f);
        Set<Integer> before = fragmentIds(level);
        AtomicReference<Integer> observed = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> {
                    hit(level, probe.host(), probe.box(), FULL_PENETRATION_MM, 0f);
                    sampleOnPhysicsThread(probe.host(),
                            () -> observed.set(newFragments(level, before).size()));
                })
                .thenWaitUntil(() -> awaitSample(helper, observed))
                .thenExecute(() -> helper.assertTrue(observed.get() == 0,
                        "崩落倍率 0 不产片，实际 " + observed.get() + " 片"))
                .thenExecute(() -> cleanup(probe))
                .thenSucceed();
    }

    /**
     * 地形 / 方块碰撞的产片口径：这一类命中送进来的穿深是 {@code 0}，起产线本身就把它挡在外面。
     */
    @GameTest(template = "part_foundation", batch = BATCH + "Collision", timeoutTicks = 200)
    public static void collisionImpactWithZeroPenetrationLaunchesNothing(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 22f);
        Set<Integer> before = fragmentIds(level);
        AtomicReference<Integer> observed = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> {
                    BFDamageContext ctx = BFDamageContext.builder()
                            .source(level.damageSources().generic())
                            .baseDamage(1f)
                            .penetration(0f)
                            .hitVelocity(new Vec3(0, 0, 1))
                            .hitNormal(new Vec3(0, 0, -1))
                            .hitPoint(probe.box().point(1.0))
                            .build();
                    ctx.extensions().set(MMDamageExtensions.HIT_BOX, probe.box());
                    ctx.extensions().set(MMDamageExtensions.COLLISION_IMPACT, true);
                    BFDamageApi.hurt(probe.host(), ctx);
                    sampleOnPhysicsThread(probe.host(),
                            () -> observed.set(newFragments(level, before).size()));
                })
                .thenWaitUntil(() -> awaitSample(helper, observed))
                .thenExecute(() -> helper.assertTrue(observed.get() == 0,
                        "碰撞类命中穿深为 0，不产片，实际 " + observed.get() + " 片"))
                .thenExecute(() -> cleanup(probe))
                .thenSucceed();
    }

    /**
     * 短寿命约束存活数量：一束破片在弹种寿命（{@code steel_spall} 的 0.6 s）之后必须全部退场。
     *
     * <p>只盯这一束自己的 id：破片打穿内层还能再产片（次级束），那些是新对象、有自己的寿命，
     * 断"维度里一片都没有"会把次级束算进来。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH + "Lifetime", timeoutTicks = 200)
    public static void burstExpiresWithFragmentLifetime(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 26f);
        Set<Integer> before = fragmentIds(level);
        AtomicReference<List<Integer>> burst = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> {
                    hit(level, probe.host(), probe.box(), FULL_PENETRATION_MM, 1f);
                    sampleOnPhysicsThread(probe.host(),
                            () -> burst.set(newFragments(level, before).stream()
                                    .map(BallisticProjectile::getId).toList()));
                })
                .thenWaitUntil(() -> awaitSample(helper, burst))
                .thenExecute(() -> helper.assertTrue(burst.get().size() >= EXPECTED_COUNT,
                        "窗口内应创建至少 " + EXPECTED_COUNT + " 片，实际 " + burst.get().size() + " 片"))
                // 20 tick = 1 s，长于 steel_spall 的 0.6 s 寿命
                .thenIdle(20)
                .thenExecute(() -> {
                    Set<Integer> alive = fragmentIds(level);
                    long survivors = burst.get().stream().filter(alive::contains).count();
                    helper.assertTrue(survivors == 0,
                            "这一束应随寿命退场，仍剩 " + survivors + " 片（共 " + burst.get().size() + " 片）");
                })
                .thenExecute(() -> cleanup(probe))
                .thenSucceed();
    }

    /**
     * 初速只看入射穿深，不看相对穿深：两块板在同一 {@code P_eff = 40 mm RHA} 下，
     * 10 mm 板（{@code r = 4}，满额 4 片）与 40 mm 板（{@code r = 1.0}，期望约 2.09 片）
     * 片数不同，但整束初速都取 {@code base_velocity} 的一半。
     */
    @GameTest(template = "part_foundation", batch = BATCH + "Speed", timeoutTicks = 200)
    public static void speedIgnoresRatioAtEqualPenetration(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe thin = prepare(helper, 40f, 10f);
        Probe thick = prepare(helper, 44f, 40f);
        Set<Integer> before = fragmentIds(level);
        var type = (BallisticProjectileType) MMDynamicRes.SERVER_PROJECTILE_TYPES.get(PROJECTILE);
        float expectedSpeed = type.getBaseVelocity() * 0.5f;
        AtomicReference<List<BallisticProjectile>> thinBurst = new AtomicReference<>();
        AtomicReference<List<BallisticProjectile>> thickBurst = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(thin.host().body.isInWorld(), "等待薄板刚体入世"))
                .thenExecute(() -> {
                    hit(level, thin.host(), thin.box(), FULL_PENETRATION_MM, 1f);
                    sampleOnPhysicsThread(thin.host(),
                            () -> thinBurst.set(List.copyOf(newFragments(level, before))));
                })
                .thenWaitUntil(() -> awaitSample(helper, thinBurst))
                .thenExecute(() -> {
                    List<BallisticProjectile> burst = thinBurst.get();
                    helper.assertTrue(burst.size() == 4, "10 mm 板 r = 4 应恰好 4 片，实际 " + burst.size());
                    for (BallisticProjectile fragment : burst) {
                        helper.assertTrue(
                                Math.abs(fragment.getVelocity().length() - expectedSpeed) <= expectedSpeed * 0.2f,
                                "整束应给半速 " + expectedSpeed + " m/s，实际 " + fragment.getVelocity().length());
                        // 把这一束并入基线，后面的断言只看 40 mm 板那一束
                        before.add(fragment.getId());
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(thick.host().body.isInWorld(), "等待厚板刚体入世"))
                .thenExecute(() -> {
                    hit(level, thick.host(), thick.box(), FULL_PENETRATION_MM, 1f);
                    sampleOnPhysicsThread(thick.host(),
                            () -> thickBurst.set(List.copyOf(newFragments(level, before))));
                })
                .thenWaitUntil(() -> awaitSample(helper, thickBurst))
                .thenExecute(() -> {
                    List<BallisticProjectile> burst = thickBurst.get();
                    helper.assertTrue(!burst.isEmpty(), "40 mm 板 r = 1.0 应产片");
                    helper.assertTrue(burst.size() <= 3,
                            "40 mm 板 r = 1.0 期望约 2.09 片，实际 " + burst.size());
                    for (BallisticProjectile fragment : burst) {
                        helper.assertTrue(
                                Math.abs(fragment.getVelocity().length() - expectedSpeed) <= expectedSpeed * 0.2f,
                                "同样的入射穿深应给同样的初速 " + expectedSpeed + " m/s，实际 "
                                        + fragment.getVelocity().length());
                    }
                })
                .thenExecute(() -> {
                    cleanup(thin);
                    cleanup(thick);
                })
                .thenSucceed();
    }

    /**
     * 崩落倍率把相对穿深按倍数判定：同一发 {@code P_eff = 10 mm RHA}，
     * 在 20 mm 装甲上 {@code k = 1} 时 {@code r = 0.5} 不产片，{@code k = 2} 时 {@code r = 1.0} 出 1—2 片。
     */
    @GameTest(template = "part_foundation", batch = BATCH + "Multiplier", timeoutTicks = 200)
    public static void multiplierScalesJudgedPenetration(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 24f);
        Set<Integer> before = fragmentIds(level);
        AtomicReference<Integer> lowMultiplier = new AtomicReference<>();
        AtomicReference<List<BallisticProjectile>> latched = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> {
                    hit(level, probe.host(), probe.box(), 10f, 1f);
                    sampleOnPhysicsThread(probe.host(),
                            () -> lowMultiplier.set(newFragments(level, before).size()));
                })
                .thenWaitUntil(() -> awaitSample(helper, lowMultiplier))
                .thenExecute(() -> helper.assertTrue(lowMultiplier.get() == 0,
                        "r = 0.5 在起产线下不产片，实际 " + lowMultiplier.get() + " 片"))
                .thenExecute(() -> {
                    hit(level, probe.host(), probe.box(), 10f, 2f);
                    sampleOnPhysicsThread(probe.host(),
                            () -> latched.set(List.copyOf(newFragments(level, before))));
                })
                .thenWaitUntil(() -> awaitSample(helper, latched))
                .thenExecute(() -> {
                    List<BallisticProjectile> burst = latched.get();
                    helper.assertTrue(!burst.isEmpty(), "同样穿深在 k = 2 时应产片（r = 1.0，期望约 1.04 片）");
                    helper.assertTrue(burst.size() <= 2,
                            "r = 1.0 期望约 1.04 片，实际 " + burst.size() + " 片");
                })
                .thenExecute(() -> cleanup(probe))
                .thenSucceed();
    }

    /**
     * 同一层的两次独立命中各自出束、互不覆盖：一束一个 {@code PRE} 任务，不做队列去重。
     */
    @GameTest(template = "part_foundation", batch = BATCH + "TwoHits", timeoutTicks = 200)
    public static void twoIndependentHitsEachCreateTheirOwnBurst(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 28f);
        Set<Integer> before = fragmentIds(level);
        AtomicReference<List<BallisticProjectile>> latched = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> {
                    // 同一 tick 内打两次：两个请求在同一物理步的 PRE 阶段各自创建一束
                    hit(level, probe.host(), probe.box(), FULL_PENETRATION_MM, 1f);
                    hit(level, probe.host(), probe.box(), FULL_PENETRATION_MM, 1f);
                    sampleOnPhysicsThread(probe.host(),
                            () -> latched.set(List.copyOf(newFragments(level, before))));
                })
                .thenWaitUntil(() -> awaitSample(helper, latched))
                .thenExecute(() -> helper.assertTrue(latched.get().size() >= EXPECTED_COUNT * 2,
                        "两次命中各一束，应至少 " + (EXPECTED_COUNT * 2) + " 片，当前 "
                                + latched.get().size() + " 片"))
                .thenExecute(() -> cleanup(probe))
                .thenSucceed();
    }

    /**
     * 执行前零件已移除时丢弃请求：判定阶段冻结的请求不跟随已消失的装甲层，也不改投其他部件。
     */
    @GameTest(template = "part_foundation", batch = BATCH + "RemovedHost", timeoutTicks = 200)
    public static void removedHostDropsTheRequest(GameTestHelper helper) {
        Level level = helper.getLevel();
        Probe probe = prepare(helper, 32f);
        Set<Integer> before = fragmentIds(level);
        AtomicReference<Integer> observed = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(probe.host().body.isInWorld(), "等待宿主刚体入世"))
                .thenExecute(() -> {
                    hit(level, probe.host(), probe.box(), FULL_PENETRATION_MM, 1f);
                    // 请求还在物理队列里，零件先没了
                    probe.part().destroy();
                    sampleOnPhysicsThread(probe.host(),
                            () -> observed.set(newFragments(level, before).size()));
                })
                .thenWaitUntil(() -> awaitSample(helper, observed))
                .thenExecute(() -> helper.assertTrue(observed.get() == 0,
                        "宿主已移除时不生成破片，实际 " + observed.get() + " 片"))
                .thenExecute(() -> probe.assembly().removePart(probe.part()))
                .thenSucceed();
    }

    /** 在入口事件上把指定子零件的命中取消掉。 */
    private static final class PreCanceller {
        private final SubPart host;

        PreCanceller(SubPart host) {
            this.host = host;
        }

        @SubscribeEvent
        public void onPre(SubPartDamageEvent.Pre event) {
            if (event.getSubPart() == host) event.setCanceled(true);
        }
    }

    /** 只承载一个零件的探针装配体：产片链路不需要拓扑，只需要零件与世界。 */
    private static final class ProbeAssembly implements IPartAssembly {
        private final UUID id = UUID.randomUUID();
        private final Level level;
        private final Map<UUID, AbstractPart<?>> parts = new HashMap<>();
        private final SubsystemController controller;

        ProbeAssembly(Level level) {
            this.level = level;
            this.controller = new SubsystemController(level);
        }

        @Override public UUID getAssemblyId() { return id; }
        @Override public Map<UUID, AbstractPart<?>> getPartMap() { return parts; }
        private final AssemblySync.PoseBaseline poses = new AssemblySync.PoseBaseline();
        @Override public AssemblySync.PoseBaseline getSyncPoses() { return poses; }
        @Override public Level getLevel() { return level; }
        @Override public boolean isInLevel() { return false; }
        @Override public String getAssemblyName() { return "spall_probe"; }
        @Override public void setAssemblyName(String name) { }
        @Override public float getTotalMass() { return 0; }
        @Override public boolean acceptsPartType(AbstractPartType type) { return true; }
        @Override public void addPart(AbstractPart<?> part) { parts.put(part.uuid, part); part.assembly = this; }
        @Override public void removePart(AbstractPart<?> part) { parts.remove(part.uuid); part.assembly = null; }
        @Override public AbstractPart<?> findPart(UUID id) { return parts.get(id); }
        @Override public void connect(AbstractConnector a, AbstractConnector b, AbstractPart<?> newPart) {
            throw new UnsupportedOperationException();
        }
        @Override public void disconnect(AbstractConnector connector) { throw new UnsupportedOperationException(); }
        @Override public SubsystemController getSubsystemController() { return controller; }
        @Override public void onPartDamage(AbstractPart<?> part, float damage) { }
        @Override public void activatePhysics() { }
    }
}
