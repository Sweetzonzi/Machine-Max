package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.SeatedPassengerBounds;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.event.subpart.SubPartDamageEvent;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 乘员无状态坐姿碰撞箱、自愈兜底与车内伤害分流的服务端集成测试。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PassengerDamageRoutingGameTest {
    private static final String BATCH = "mmPassengerDamageRouting";
    private static final String TEMPLATE = "vehicle_platform";
    private static final int TIMEOUT = 180;

    private static final ResourceLocation AE86_SEAT = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ae86_seat");
    private static final ResourceLocation TARGET_PLATE = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "target_plate");
    private static final ResourceLocation OPEN_SEAT_DEF = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "default_seat");
    private static final ResourceLocation CLOSED_SEAT_DEF = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "default_3rd_seat");
    private static final ResourceLocation LOW_PEN_AP = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "7_62x51_m61_ap");
    private static final ResourceLocation HIGH_PEN_AP = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "125mm_3bm42_ap");
    private static final ResourceLocation SPALL = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "steel_spall");

    private PassengerDamageRoutingGameTest() {
    }

    private static RegularPart createPart(GameTestHelper helper, ResourceLocation id, String variantName) {
        RegularPartType type = (RegularPartType) PartDefinitions.get(false, id);
        helper.assertTrue(type != null, "Missing part definition: " + id);
        String chosen = variantName != null ? variantName : type.variants.keySet().iterator().next();
        return PartFactory.createRegular(type, chosen, helper.getLevel());
    }

    private static SeatSubsystem installSeat(RegularPart part, String name, ResourceLocation definition, String locator) {
        SubPart subPart = part.subParts.values().iterator().next();
        SeatSubsystemAttr attr = new SeatSubsystemAttr(
                definition,
                locator,
                SeatSubsystemAttr.NO_CONTROL_GROUP_PRESET,
                Map.of(),
                Map.of(),
                List.of(),
                List.of(),
                List.of(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty()
        );
        SeatSubsystem seat = new SeatSubsystem(subPart, name, attr);
        subPart.installSubsystem(name, seat);
        return seat;
    }

    private static void freezePart(Level level, AbstractPart<?> part) {
        SparkLevel.submitImmediateTask(level, PPhase.PRE, () -> {
            for (SubPart subPart : part.subParts.values()) {
                if (subPart.body != null) {
                    subPart.body.setLinearFactor(Vector3f.ZERO);
                    subPart.body.setAngularFactor(Vector3f.ZERO);
                    subPart.body.setLinearVelocity(Vector3f.ZERO);
                    subPart.body.setAngularVelocity(Vector3f.ZERO);
                }
            }
        });
    }

    private static Player spawnPlayer(GameTestHelper helper, Vec3 pos) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.moveTo(pos.x, pos.y, pos.z, 0f, 0f);
        helper.assertTrue(helper.getLevel().addFreshEntity(player), "Mock player should spawn into test level");
        return player;
    }

    private static void scheduleCleanup(GameTestHelper helper, VehicleCore vehicle, Player... players) {
        helper.runAtTickTime(TIMEOUT, () -> {
            for (Player p : players) {
                if (p != null && !p.isRemoved()) p.discard();
            }
            if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle, false);
        });
    }

    private static void cleanup(VehicleCore vehicle, Player... players) {
        for (Player p : players) {
            if (p != null && !p.isRemoved()) p.discard();
        }
        if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle, false);
    }

    private static BallisticProjectileType projectileType(GameTestHelper helper, ResourceLocation id) {
        var raw = MMDynamicRes.SERVER_PROJECTILE_TYPES.get(id);
        helper.assertTrue(raw instanceof BallisticProjectileType, "Missing ballistic projectile type: " + id);
        return (BallisticProjectileType) raw;
    }

    private static VehicleCore createSingleSeatVehicle(GameTestHelper helper, Vec3 pos, boolean closed) {
        return createVehicle(helper, pos, closed, null);
    }

    private static VehicleCore createVehicle(GameTestHelper helper, Vec3 pos, boolean closed,
                                             @Nullable RegularPart extraPart) {
        RegularPart seatPart = createPart(helper, AE86_SEAT, null);
        seatPart.setTransform(new Transform(new Vector3f((float) pos.x, (float) pos.y, (float) pos.z), Quaternion.IDENTITY));
        if (closed) {
            installSeat(seatPart, "subsystem.test.closed_seat", CLOSED_SEAT_DEF, "SeatPoint");
        }
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), seatPart);
        if (extraPart != null) {
            vehicle.addPart(extraPart);
        }
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "Test vehicle should register");
        return vehicle;
    }

    private static SeatSubsystem seatNamed(VehicleCore vehicle, String name) {
        return vehicle.getAllSeats().stream()
                .filter(s -> s.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static Vec3 centerOf(GameTestHelper helper) {
        BlockPos abs = helper.absolutePos(new BlockPos(7, 4, 7));
        return new Vec3(abs.getX() + 0.5, abs.getY(), abs.getZ() + 0.5);
    }

    /** 1. 无状态坐姿盒直接锚定座椅定位器、随动画抬升，并在正常与异常离座后自愈。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void seatedBoxAnchorsToSeatAndSelfHeals(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        VehicleCore vehicle = createSingleSeatVehicle(helper, pos, false);
        RegularPart seatPart = vehicle.partMap.values().iterator().next();
        SeatSubsystem seat = vehicle.getAllSeats().getFirst();
        Player player = spawnPlayer(helper, pos);
        scheduleCleanup(helper, vehicle, player);

        OAnimation liftClip = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {
                  "loop": true,
                  "animation_length": 1.0,
                  "bones": {
                    "CollisionShape": { "position": [0, 16, 0] }
                  }
                }
                """)).getOrThrow();

        float[] baseSeatY = new float[1];
        AnimInstance[] animHolder = new AnimInstance[1];
        LivingEntity[] golemHolder = new LivingEntity[1];
        helper.runAtTickTime(TIMEOUT, () -> {
            if (golemHolder[0] != null && !golemHolder[0].isRemoved()) golemHolder[0].discard();
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    seat.setPassenger(player);
                    baseSeatY[0] = seat.getSeatPointWorldTransform().getTranslation().y;
                })
                .thenWaitUntil(() -> {
                    AABB box = player.getBoundingBox();
                    float seatY = seat.getSeatPointWorldTransform().getTranslation().y;
                    helper.assertTrue(
                            Math.abs(box.minY - seatY) < 0.05
                                    && Math.abs(box.getYsize() - 1.2) < 0.03
                                    && Math.abs(player.getBbHeight() - 1.8f) < 0.01f
                                    && Math.abs(player.getEyeHeight() - 1.62f) < 0.01f,
                            "Seated box must anchor at seatPoint with full seated height 1.2 (1.8 - 0.6) without altering dimensions/eyeHeight; box="
                                    + box + ", seatY=" + seatY + ", bbH=" + player.getBbHeight() + ", eyeH=" + player.getEyeHeight());
                    animHolder[0] = new AnimInstance(seatPart, liftClip);
                    animHolder[0].setInTransitionTime(0f);
                    animHolder[0].enter();
                })
                .thenWaitUntil(() -> {
                    float liftedY = seat.getSeatPointWorldTransform().getTranslation().y;
                    AABB box = player.getBoundingBox();
                    helper.assertTrue(
                            liftedY > baseSeatY[0] + 0.5f && Math.abs(box.minY - liftedY) < 0.1,
                            "Animated seat lift must move seated AABB; baseY=" + baseSeatY[0]
                                    + ", liftedY=" + liftedY + ", boxMinY=" + box.minY);
                })
                .thenExecute(() -> {
                    if (animHolder[0] != null) animHolder[0].exit();
                    player.stopRiding();
                    helper.assertTrue(Math.abs(player.getBoundingBox().getYsize() - 1.8) < 0.02,
                            "Normal dismount must immediately restore 1.8 height; got " + player.getBoundingBox().getYsize());
                })
                .thenExecute(() -> seat.setPassenger(player))
                .thenWaitUntil(() -> helper.assertTrue(
                        Math.abs(player.getBoundingBox().getYsize() - 1.2) < 0.03,
                        "Re-mounted player must have full seated height 1.2"))
                .thenExecute(() -> {
                    // 模拟异常离座：直接清除原版骑乘指针而保留控制子系统引用，验证 baseTick 自愈
                    player.removeVehicle();
                    helper.assertTrue(player.getVehicle() == null, "Simulated abnormal dismount cleared vehicle");
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        Math.abs(player.getBoundingBox().getYsize() - 1.8) < 0.02,
                        "baseTick must self-heal abnormal dismount back to 1.8; got " + player.getBoundingBox().getYsize()))
                .thenExecute(() -> {
                    // 铁傀儡乘车不应被压缩高度，仍保持完整的 1.4 × 2.7
                    LivingEntity golem = EntityType.IRON_GOLEM.create(helper.getLevel());
                    helper.assertTrue(golem != null, "Iron golem should spawn");
                    golem.moveTo(pos.x, pos.y, pos.z, 0f, 0f);
                    helper.getLevel().addFreshEntity(golem);
                    golemHolder[0] = golem;
                    seat.setPassenger(golem);
                })
                .thenWaitUntil(() -> {
                    LivingEntity golem = golemHolder[0];
                    AABB box = golem.getBoundingBox();
                    helper.assertTrue(
                            golem.getVehicle() == vehicle.getActorEntity()
                                    && Math.abs(box.getYsize() - 2.7) < 0.05
                                    && Math.abs(box.getXsize() - 1.4) < 0.05,
                            "Seated iron golem must keep full 1.4 x 2.7 bounds without clamping; box=" + box);
                })
                .thenExecute(() -> {
                    if (golemHolder[0] != null && !golemHolder[0].isRemoved()) {
                        golemHolder[0].stopRiding();
                        golemHolder[0].discard();
                    }
                    cleanup(vehicle, player);
                })
                .thenSucceed();
    }

    /** 2. 低穿深 AP 打中密闭座前方的 20mm RHA 钢板：装甲命中（无击穿），乘员满血无损。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void nonPenetratingApBlockedByArmorLeavesPassengerUnhurt(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        RegularPart plate = createPart(helper, TARGET_PLATE, "plate_20");
        plate.setTransform(new Transform(new Vector3f((float) pos.x, (float) (pos.y + 0.5), (float) (pos.z - 2.0)), Quaternion.IDENTITY));
        VehicleCore vehicle = createVehicle(helper, pos, true, plate);
        RegularPart seatPart = vehicle.partMap.values().stream()
                .filter(part -> part != plate)
                .findFirst()
                .orElseThrow();
        SeatSubsystem seat = seatNamed(vehicle, "subsystem.test.closed_seat");
        SubPart plateSub = plate.subParts.values().iterator().next();
        Player player = spawnPlayer(helper, pos);

        AtomicInteger plateHits = new AtomicInteger();
        Object listener = new Object() {
            @SubscribeEvent
            public void onPreDamage(SubPartDamageEvent.Pre event) {
                if (event.getSubPart() == plateSub) {
                    plateHits.incrementAndGet();
                }
            }
        };
        NeoForge.EVENT_BUS.register(listener);
        helper.runAtTickTime(TIMEOUT, () -> {
            NeoForge.EVENT_BUS.unregister(listener);
            cleanup(vehicle, player);
        });

        float[] initialHp = new float[1];
        boolean[] fired = new boolean[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    freezePart(helper.getLevel(), plate);
                    seat.setPassenger(player);
                    initialHp[0] = player.getHealth();
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    Vec3 aim = player.getBoundingBox().getCenter();
                    Vector3f muzzle = new Vector3f((float) aim.x, (float) aim.y, (float) (aim.z - 5.0));
                    var type = projectileType(helper, LOW_PEN_AP);
                    Vector3f vel = new Vector3f(0f, 0f, type.getBaseVelocity());
                    type.create(helper.getLevel(), muzzle, vel, null);
                    fired[0] = true;
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        fired[0] && plateHits.get() > 0,
                        "Non-penetrating AP must strike armor plate; hits=" + plateHits.get()))
                .thenIdle(8)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(player.getHealth() - initialHp[0]) < 0.01f,
                            "Passenger behind unpenetrated armor must remain unhurt; hp=" + player.getHealth() + "/" + initialHp[0]);
                    NeoForge.EVENT_BUS.unregister(listener);
                    cleanup(vehicle, player);
                })
                .thenSucceed();
    }

    /** 3. 高穿深 AP 击穿密闭座前方 20mm RHA 钢板后直接杀伤乘员（不被 block_damage 吸收）。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void penetratingApDamagesSeatedPassenger(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        RegularPart plate = createPart(helper, TARGET_PLATE, "plate_20");
        plate.setTransform(new Transform(new Vector3f((float) pos.x, (float) (pos.y + 0.5), (float) (pos.z - 2.0)), Quaternion.IDENTITY));
        VehicleCore vehicle = createVehicle(helper, pos, true, plate);
        RegularPart seatPart = vehicle.partMap.values().stream()
                .filter(part -> part != plate)
                .findFirst()
                .orElseThrow();
        SeatSubsystem seat = seatNamed(vehicle, "subsystem.test.closed_seat");
        SubPart plateSub = plate.subParts.values().iterator().next();
        Player player = spawnPlayer(helper, pos);
        scheduleCleanup(helper, vehicle, player);

        float[] initialHp = new float[1];
        float[] initialPlate = new float[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    freezePart(helper.getLevel(), plate);
                    seat.setPassenger(player);
                    initialHp[0] = player.getHealth();
                    initialPlate[0] = plateSub.getDurability();
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    Vec3 aim = player.getBoundingBox().getCenter();
                    Vector3f muzzle = new Vector3f((float) aim.x, (float) aim.y, (float) (aim.z - 5.0));
                    var type = projectileType(helper, HIGH_PEN_AP);
                    Vector3f vel = new Vector3f(0f, 0f, type.getBaseVelocity());
                    type.create(helper.getLevel(), muzzle, vel, null);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        plateSub.getDurability() < initialPlate[0] && player.getHealth() < initialHp[0],
                        "Penetrating AP must damage both armor and seated passenger; plate="
                                + plateSub.getDurability() + "/" + initialPlate[0]
                                + ", hp=" + player.getHealth() + "/" + initialHp[0]))
                .thenExecute(() -> cleanup(vehicle, player))
                .thenSucceed();
    }

    /** 4. 破片（steel_spall）飞向密闭座乘员时直接伤人，不被 block_damage 吞没。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void armorSpallDamagesSeatedPassenger(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        VehicleCore vehicle = createSingleSeatVehicle(helper, pos, true);
        RegularPart seatPart = vehicle.partMap.values().iterator().next();
        SeatSubsystem seat = seatNamed(vehicle, "subsystem.test.closed_seat");
        SubPart seatSub = seat.getSubPart();
        Player player = spawnPlayer(helper, pos);
        scheduleCleanup(helper, vehicle, player);

        float[] initialHp = new float[1];
        float[] initialSeatDur = new float[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    seat.setPassenger(player);
                    initialHp[0] = player.getHealth();
                    initialSeatDur[0] = seatSub.getDurability();
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    Vec3 aim = player.getBoundingBox().getCenter();
                    var spallType = projectileType(helper, SPALL);
                    for (int i = 0; i < 6; i++) {
                        float dy = (i - 2.5f) * 0.05f;
                        Vector3f origin = new Vector3f((float) aim.x, (float) (aim.y + dy), (float) (aim.z - 1.5));
                        Vector3f vel = new Vector3f(0f, 0f, spallType.getBaseVelocity());
                        BallisticProjectile frag = spallType.create(helper.getLevel(), origin, vel, null);
                        helper.assertTrue(frag != null, "Spall fragment should spawn");
                    }
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        player.getHealth() < initialHp[0],
                        "Spall fragments must injure passenger in closed seat; hp="
                                + player.getHealth() + "/" + initialHp[0]
                                + ", seatDur=" + seatSub.getDurability() + "/" + initialSeatDur[0]))
                .thenExecute(() -> cleanup(vehicle, player))
                .thenSucceed();
    }

    /** 5. 密闭座不拦截已经过 BF 管线的协议伤害，且不重复扣座位耐久。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void closedSeatDoesNotBlockBfPipelineDamage(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        VehicleCore vehicle = createSingleSeatVehicle(helper, pos, true);
        RegularPart seatPart = vehicle.partMap.values().iterator().next();
        SeatSubsystem seat = seatNamed(vehicle, "subsystem.test.closed_seat");
        SubPart seatSub = seat.getSubPart();
        Player player = spawnPlayer(helper, pos);
        scheduleCleanup(helper, vehicle, player);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    seat.setPassenger(player);
                    float hpBefore = player.getHealth();
                    float durBefore = seatSub.getDurability();
                    Vec3 hitPos = player.getBoundingBox().getCenter();
                    BFDamageContext ctx = BFDamageContext.builder()
                            .source(helper.getLevel().damageSources().generic())
                            .baseDamage(6f)
                            .penetration(50f)
                            .hitPoint(hitPos)
                            .hitVelocity(new Vec3(0, 0, 1))
                            .hitNormal(new Vec3(0, 0, -1))
                            .build();
                    BFDamageApi.hurt(player, ctx);
                    helper.assertTrue(player.getHealth() < hpBefore,
                            "BF pipeline damage must reach passenger in closed seat; hp=" + player.getHealth() + "/" + hpBefore);
                    helper.assertTrue(Math.abs(seatSub.getDurability() - durBefore) < 0.01f,
                            "BF pipeline damage must not be redirected to seat sub-part; dur=" + seatSub.getDurability() + "/" + durBefore);
                    cleanup(vehicle, player);
                })
                .thenSucceed();
    }

    /** 6. 密闭座吸收车外原版箭、近战与药水伤害，转嫁给座位子零件。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void closedSeatAbsorbsVanillaProjectileMeleeAndPotion(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        VehicleCore vehicle = createSingleSeatVehicle(helper, pos, true);
        RegularPart seatPart = vehicle.partMap.values().iterator().next();
        SeatSubsystem seat = seatNamed(vehicle, "subsystem.test.closed_seat");
        SubPart seatSub = seat.getSubPart();
        Player passenger = spawnPlayer(helper, pos);
        Player attacker = spawnPlayer(helper, pos.add(0, 0, -3.0));
        Arrow arrow = EntityType.ARROW.create(helper.getLevel());
        helper.assertTrue(arrow != null, "Arrow entity should spawn");
        arrow.moveTo(pos.x, pos.y + 0.5, pos.z - 2.0, 0f, 0f);
        helper.getLevel().addFreshEntity(arrow);
        scheduleCleanup(helper, vehicle, passenger, attacker);

        float[] hpBefore = new float[1];
        float[] durBefore = new float[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    seat.setPassenger(passenger);
                    hpBefore[0] = passenger.getHealth();
                    durBefore[0] = seatSub.getDurability();

                    DamageSource arrowSrc = helper.getLevel().damageSources().arrow(arrow, attacker);
                    DamageSource meleeSrc = helper.getLevel().damageSources().playerAttack(attacker);
                    DamageSource potionSrc = helper.getLevel().damageSources().source(
                            net.minecraft.world.damagesource.DamageTypes.INDIRECT_MAGIC, arrow, attacker);

                    passenger.hurt(arrowSrc, 8f);
                    passenger.invulnerableTime = 0;
                    passenger.hurt(meleeSrc, 8f);
                    passenger.invulnerableTime = 0;
                    passenger.hurt(potionSrc, 8f);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        seatSub.getDurability() < durBefore[0],
                        "Absorbed damage must reduce seat sub-part durability; dur=" + seatSub.getDurability() + "/" + durBefore[0]))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(passenger.getHealth() - hpBefore[0]) < 0.01f,
                            "Closed seat must absorb vanilla arrow/melee/potion damage; hp=" + passenger.getHealth() + "/" + hpBefore[0]);
                    arrow.discard();
                    cleanup(vehicle, passenger, attacker);
                })
                .thenSucceed();
    }

    /** 7. 无遮挡敞篷座承受车外原版箭、近战与药水伤害。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void openSeatTakesVanillaProjectileMeleeAndPotion(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        VehicleCore vehicle = createSingleSeatVehicle(helper, pos, false);
        RegularPart seatPart = vehicle.partMap.values().iterator().next();
        SeatSubsystem seat = vehicle.getAllSeats().getFirst();
        Player passenger = spawnPlayer(helper, pos);
        Player attacker = spawnPlayer(helper, pos.add(0, 0, -3.0));
        Arrow arrow = EntityType.ARROW.create(helper.getLevel());
        helper.assertTrue(arrow != null, "Arrow entity should spawn");
        arrow.moveTo(pos.x, pos.y + 0.5, pos.z - 2.0, 0f, 0f);
        helper.getLevel().addFreshEntity(arrow);
        scheduleCleanup(helper, vehicle, passenger, attacker);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    seat.setPassenger(passenger);
                })
                .thenIdle(6)
                .thenExecute(() -> {
                    DamageSource arrowSrc = helper.getLevel().damageSources().arrow(arrow, attacker);
                    DamageSource meleeSrc = helper.getLevel().damageSources().playerAttack(attacker);
                    DamageSource potionSrc = helper.getLevel().damageSources().source(
                            net.minecraft.world.damagesource.DamageTypes.INDIRECT_MAGIC, arrow, attacker);

                    float hp0 = passenger.getHealth();
                    passenger.hurt(arrowSrc, 3f);
                    float hp1 = passenger.getHealth();
                    passenger.invulnerableTime = 0;
                    passenger.hurt(meleeSrc, 3f);
                    float hp2 = passenger.getHealth();
                    passenger.invulnerableTime = 0;
                    passenger.hurt(potionSrc, 3f);
                    float hp3 = passenger.getHealth();

                    helper.assertTrue(hp1 < hp0 && hp2 < hp1 && hp3 < hp2,
                            "Unoccluded open seat must take arrow/melee/potion damage; hp="
                                    + hp0 + " -> " + hp1 + " -> " + hp2 + " -> " + hp3);
                    arrow.discard();
                    cleanup(vehicle, passenger, attacker);
                })
                .thenSucceed();
    }

    /** 8. 原版爆炸：密闭座吸收并转嫁给座位零件；无遮挡敞篷座伤害乘员。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void vanillaExplosionShieldedInClosedSeatButHurtsOpenSeat(GameTestHelper helper) {
        Vec3 posClosed = centerOf(helper).add(-3.0, 0, 0);
        Vec3 posOpen = centerOf(helper).add(3.0, 0, 0);
        VehicleCore closedVehicle = createSingleSeatVehicle(helper, posClosed, true);
        VehicleCore openVehicle = createSingleSeatVehicle(helper, posOpen, false);
        SeatSubsystem closedSeat = seatNamed(closedVehicle, "subsystem.test.closed_seat");
        SeatSubsystem openSeat = openVehicle.getAllSeats().getFirst();
        SubPart closedSub = closedSeat.getSubPart();
        // GameTest 默认难度可能为 PEACEFUL：Player#hurt 会将 EXPLOSION 缩放到 0，Zombie 会在空闲 tick 被刷掉；使用非敌对 Villager 避免改写全局难度
        LivingEntity closedPassenger = EntityType.VILLAGER.create(helper.getLevel());
        LivingEntity openPassenger = EntityType.VILLAGER.create(helper.getLevel());
        helper.assertTrue(closedPassenger != null && openPassenger != null, "Villager passengers should spawn");
        closedPassenger.moveTo(posClosed.x, posClosed.y, posClosed.z, 0f, 0f);
        openPassenger.moveTo(posOpen.x, posOpen.y, posOpen.z, 0f, 0f);
        helper.getLevel().addFreshEntity(closedPassenger);
        helper.getLevel().addFreshEntity(openPassenger);
        helper.runAtTickTime(TIMEOUT, () -> {
            if (!closedPassenger.isRemoved()) closedPassenger.discard();
            if (!openPassenger.isRemoved()) openPassenger.discard();
            if (!closedVehicle.isRemoved) ObjectManager.removeVehicle(closedVehicle, false);
            if (!openVehicle.isRemoved) ObjectManager.removeVehicle(openVehicle, false);
        });

        float[] closedHpBefore = new float[1];
        float[] closedDurBefore = new float[1];
        float[] openHpBefore = new float[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(closedVehicle) && closedVehicle.getActorEntity() != null
                                && ObjectManager.isVehicleActive(openVehicle) && openVehicle.getActorEntity() != null,
                        "Wait for both vehicles"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), closedVehicle.partMap.values().iterator().next());
                    freezePart(helper.getLevel(), openVehicle.partMap.values().iterator().next());
                    closedSeat.setPassenger(closedPassenger);
                    openSeat.setPassenger(openPassenger);
                })
                .thenIdle(6)
                .thenExecute(() -> {
                    helper.assertTrue(
                            !closedPassenger.isRemoved() && closedPassenger.getVehicle() == closedVehicle.getActorEntity()
                                    && !openPassenger.isRemoved() && openPassenger.getVehicle() == openVehicle.getActorEntity(),
                            "Both villagers must remain mounted");
                    closedHpBefore[0] = closedPassenger.getHealth();
                    closedDurBefore[0] = closedSub.getDurability();
                    openHpBefore[0] = openPassenger.getHealth();

                    DamageSource closedExp = helper.getLevel().damageSources().explosion(null, null);
                    DamageSource expFromClosed = new DamageSource(
                            closedExp.typeHolder(), posClosed.add(0, 0.5, -2.5));
                    DamageSource expFromOpen = new DamageSource(
                            closedExp.typeHolder(), posOpen.add(0, 0.5, -2.5));

                    closedPassenger.hurt(expFromClosed, 10f);
                    openPassenger.hurt(expFromOpen, 10f);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        closedSub.getDurability() < closedDurBefore[0],
                        "Closed seat must absorb vanilla explosion onto seat sub-part; dur="
                                + closedSub.getDurability() + "/" + closedDurBefore[0]))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(closedPassenger.getHealth() - closedHpBefore[0]) < 0.01f,
                            "Closed seat must block vanilla explosion; hp=" + closedPassenger.getHealth() + "/" + closedHpBefore[0]);
                    helper.assertTrue(openPassenger.getHealth() < openHpBefore[0],
                            "Open seat must take unoccluded vanilla explosion; hp=" + openPassenger.getHealth() + "/" + openHpBefore[0]);

                    closedPassenger.discard();
                    openPassenger.discard();
                    cleanup(closedVehicle);
                    cleanup(openVehicle);
                })
                .thenSucceed();
    }

    /** 9. 同车两名乘员互伤不路由给载具。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void sameVehiclePassengersCanHurtEachOther(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        VehicleCore vehicle = createSingleSeatVehicle(helper, pos, true);
        RegularPart seatPart = vehicle.partMap.values().iterator().next();
        SeatSubsystem seat1 = seatNamed(vehicle, "subsystem.test.closed_seat");
        SeatSubsystem seat2 = installSeat(seatPart, "subsystem.test.second_seat", OPEN_SEAT_DEF, "SeatPoint");
        Player victim = spawnPlayer(helper, pos);
        Player attacker = spawnPlayer(helper, pos);
        scheduleCleanup(helper, vehicle, victim, attacker);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    seat1.setPassenger(victim);
                    seat2.setPassenger(attacker);
                    float hpBefore = victim.getHealth();
                    DamageSource melee = helper.getLevel().damageSources().playerAttack(attacker);
                    victim.hurt(melee, 5f);
                    helper.assertTrue(victim.getHealth() < hpBefore,
                            "Same-vehicle passenger attack must bypass vehicle shielding; hp="
                                    + victim.getHealth() + "/" + hpBefore);
                    cleanup(vehicle, victim, attacker);
                })
                .thenSucceed();
    }

    /** 10. 敞篷座：本车装甲板挡住射线时保护乘员；绑定在本座位上的 HitBox 被跳过不挡伤害。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT, skyAccess = true)
    public static void openSeatOcclusionShieldsBehindArmorAndIgnoresOwnSeatHitBox(GameTestHelper helper) {
        Vec3 pos = centerOf(helper);
        RegularPart shieldPlate = createPart(helper, TARGET_PLATE, "plate_20");
        shieldPlate.setTransform(new Transform(new Vector3f((float) pos.x, (float) (pos.y + 0.5), (float) (pos.z - 2.0)), Quaternion.IDENTITY));
        VehicleCore vehicle = createVehicle(helper, pos, false, shieldPlate);
        RegularPart seatPart = vehicle.partMap.values().stream()
                .filter(part -> part != shieldPlate)
                .findFirst()
                .orElseThrow();
        SeatSubsystem seat = vehicle.getAllSeats().getFirst();
        SubPart plateSub = shieldPlate.subParts.values().iterator().next();
        Player passenger = spawnPlayer(helper, pos);
        Player attacker = spawnPlayer(helper, pos.add(0, 0.5, -4.0));
        AtomicInteger plateHits = new AtomicInteger();
        Object listener = new Object() {
            @SubscribeEvent
            public void onPreDamage(SubPartDamageEvent.Pre event) {
                if (event.getSubPart() == plateSub) {
                    plateHits.incrementAndGet();
                }
            }
        };
        NeoForge.EVENT_BUS.register(listener);
        helper.runAtTickTime(TIMEOUT, () -> {
            NeoForge.EVENT_BUS.unregister(listener);
            cleanup(vehicle, passenger, attacker);
        });

        float[] hpBefore = new float[1];
        DamageSource[] shieldedSrc = new DamageSource[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        ObjectManager.isVehicleActive(vehicle) && vehicle.getActorEntity() != null,
                        "Wait for active vehicle"))
                .thenExecute(() -> {
                    freezePart(helper.getLevel(), seatPart);
                    freezePart(helper.getLevel(), shieldPlate);
                    seat.setPassenger(passenger);
                })
                .thenIdle(10)
                .thenExecute(() -> {
                    // 先验证前方同车装甲板（subsystem == null）挡住射线并承接该次攻击（8 < 20mm RHA，不触发穿甲产片）
                    hpBefore[0] = passenger.getHealth();
                    Vec3 origin = SeatedPassengerBounds.occlusionTargetPoint(passenger, seat).add(0, 0, -4.0);
                    DamageSource baseMelee = helper.getLevel().damageSources().playerAttack(attacker);
                    shieldedSrc[0] = new DamageSource(baseMelee.typeHolder(), attacker, attacker, origin);

                    passenger.hurt(shieldedSrc[0], 8f);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        plateHits.get() > 0,
                        "Shielding armor plate must receive redirected damage event; hits=" + plateHits.get()))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(passenger.getHealth() - hpBefore[0]) < 0.01f,
                            "Armor plate in front of open seat must shield passenger; hp=" + passenger.getHealth() + "/" + hpBefore[0]);

                    // 将同一块物理装甲框改绑为「本座位自身」HitBox（保持 Bullet 碰撞形状与三角形映射不变），
                    // 再从同一方向攻击，射线必须跳过它并伤害乘员。
                    HitBox originalBox = plateSub.hitBoxes.get("TargetPlate100HitBox");
                    helper.assertTrue(originalBox != null, "TargetPlate100HitBox must exist");
                    String plateSeatName = "subsystem.test.plate_own_seat";
                    SeatSubsystem plateSeat = installSeat(shieldPlate, plateSeatName, OPEN_SEAT_DEF, "100_plate_rack_target");
                    HitBoxAttr origAttr = originalBox.getAttr();
                    HitBoxAttr ownSeatAttr = new HitBoxAttr(
                            origAttr.id, origAttr.shapeType, plateSeatName, origAttr.module,
                            origAttr.material, origAttr.thickness, "true", false, null);
                    plateSub.hitBoxes.put("TargetPlate100HitBox",
                            new HitBox(plateSub, ownSeatAttr, "TargetPlate100HitBox", originalBox.getLocalCenter()));

                    passenger.invulnerableTime = 0;
                    boolean shielded = vehicle.getActorEntity().shieldPassenger(passenger, plateSeat, shieldedSrc[0], 8f);
                    helper.assertTrue(!shielded,
                            "Open seat raycast must skip HitBox bound to the seat itself");

                    NeoForge.EVENT_BUS.unregister(listener);
                    cleanup(vehicle, passenger, attacker);
                })
                .thenSucceed();
    }
}
