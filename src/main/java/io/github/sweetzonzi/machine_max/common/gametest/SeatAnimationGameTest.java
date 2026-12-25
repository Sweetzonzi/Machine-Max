package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.IPhysicalEntity;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatPassengerPose;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.util.mechanic.KnockbackUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.MassUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 座椅动画定位器与乘员规范骨骼总线的服务端集成验证。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SeatAnimationGameTest {
    private static final ResourceLocation AE86_SEAT = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ae86_seat");
    private static final ResourceLocation AE86_BACK_SEAT = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ae86_back_seat");

    private SeatAnimationGameTest() {
    }

    private static RegularPart createPart(GameTestHelper helper, ResourceLocation id) {
        RegularPartType type = (RegularPartType) PartDefinitions.get(false, id);
        helper.assertTrue(type != null && !type.variants.isEmpty(), id + " definition should exist");
        String variantName = type.variants.keySet().iterator().next();
        return PartFactory.createRegular(type, variantName, helper.getLevel());
    }

    private static RegularPart createAe86Seat(GameTestHelper helper) {
        return createPart(helper, AE86_SEAT);
    }

    @GameTest(template = "part_foundation", batch = "mmSeatAnim", timeoutTicks = 120)
    public static void ae86SeatPopulatesPassengerPoseOnServer(GameTestHelper helper) {
        RegularPart part = createAe86Seat(helper);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + 0.5f, pos.getY(), pos.getZ() + 0.5f)));
        var vehicle = new VehicleCore(helper.getLevel(), part);
        SeatSubsystem seat = vehicle.getAllSeats().getFirst();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);

        helper.assertTrue(ObjectManager.addVehicle(vehicle), "AE86 seat vehicle should register");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "Wait for vehicle actor"))
                .thenExecute(() -> {
                    seat.setPassenger(player);
                    helper.assertTrue(seat.isOccupied(), "Player should occupy AE86 seat");
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        part.getAnimController().getRequireFullPose()
                                && seat.getPassengerPose().hasTracks()
                                && seat.getPassengerPose().bone("LeftLeg") != null
                                && seat.getPassengerPose().bone("RightArm") != null
                                && Math.abs(seat.getPassengerPose().bone("LeftArm").getRotation().x - Math.toRadians(58.0)) < 1e-2
                                && Math.abs(seat.getPassengerPose().bone("LeftLeg").getRotation().y - Math.toRadians(10.0)) < 1e-2
                                && seat.getPassengerPose().bone("RightLowerLeg") != null
                                && Math.abs(seat.getPassengerPose().bone("RightLowerLeg").getRotation().x + Math.toRadians(42.0)) < 1e-2
                                && seat.getPassengerPose().hasVanillaTracks()
                                && seat.getPassengerPose().vanillaBone("left_arm") != null
                                && seat.getPassengerPose().vanillaBone("right_leg") != null,
                        "Server should populate AE86 car drive pose (both YSM and vanilla tracks) via default_seat fallback"))
                .thenExecute(seat::removePassenger)
                .thenWaitUntil(() -> helper.assertTrue(
                        !seat.isOccupied()
                                && !seat.getPassengerPose().hasTracks()
                                && !part.getAnimController().getRequireFullPose(),
                        "Dismounting should clear passenger pose and release requireFullPose"))
                .thenExecute(() -> helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "Remove test vehicle"))
                .thenSucceed();
    }

    @GameTest(template = "part_foundation", batch = "mmSeatAnim", timeoutTicks = 120)
    public static void animatedSeatLocatorMovesPassengerPosition(GameTestHelper helper) {
        RegularPart part = createAe86Seat(helper);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + 0.5f, pos.getY(), pos.getZ() + 0.5f)));
        var vehicle = new VehicleCore(helper.getLevel(), part);
        SeatSubsystem seat = vehicle.getAllSeats().getFirst();
        float restLocalY = seat.getSubPart().getLocatorLocalTransform(seat.attr.locator).getTranslation().y;

        OAnimation liftClip = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {
                  "loop": true,
                  "animation_length": 1.0,
                  "bones": {
                    "CollisionShape": { "position": [0, 16, 0] }
                  }
                }
                """)).getOrThrow();

        helper.assertTrue(ObjectManager.addVehicle(vehicle), "Vehicle should register");
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        AnimInstance[] holder = new AnimInstance[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "Wait for vehicle actor"))
                .thenExecute(() -> {
                    seat.setPassenger(player);
                    holder[0] = new AnimInstance(part, liftClip);
                    holder[0].setInTransitionTime(0f);
                    holder[0].enter();
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        seat.isAnimatedSeatActive()
                                && seat.getSeatPointLocalTransform().getTranslation().y > restLocalY + 0.5f,
                        "Animated seat parent bone should raise seat point local Y"))
                .thenExecute(() -> {
                    if (holder[0] != null) holder[0].exit();
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "Remove test vehicle");
                })
                .thenSucceed();
    }

    @GameTest(template = "part_foundation", batch = "mmSeatAnim", timeoutTicks = 120)
    public static void multiSeatSuffixIsolation(GameTestHelper helper) {
        RegularPart part = createAe86Seat(helper);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + 0.5f, pos.getY(), pos.getZ() + 0.5f)));
        var subPart = part.subParts.values().iterator().next();
        SeatSubsystem base = (SeatSubsystem) subPart.findOwnSubsystem("subsystem.machine_max.seat");
        SeatSubsystemAttr attr2 = new SeatSubsystemAttr(
                base.attr.getModelName(),
                base.attr.getLocator(),
                base.attr.getControlGroupPreset(),
                Map.of(),
                Map.of(),
                List.of(),
                List.of(),
                List.of(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                "",
                "_2",
                true
        );
        SeatSubsystem seat2 = new SeatSubsystem(subPart, "subsystem.machine_max.seat_2", attr2);
        subPart.installSubsystem("subsystem.machine_max.seat_2", seat2);
        var vehicle = new VehicleCore(helper.getLevel(), part);

        OAnimation dualClip = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {
                  "loop": true,
                  "animation_length": 1.0,
                  "bones": {
                    "AllBody": { "position": [0, 8, 0] },
                    "AllBody_2": { "position": [0, -16, 0] }
                  }
                }
                """)).getOrThrow();

        var player1 = helper.makeMockPlayer(GameType.SURVIVAL);
        var player2 = helper.makeMockPlayer(GameType.SURVIVAL);
        player1.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        player2.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        AnimInstance[] holder = new AnimInstance[1];
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "Vehicle should register");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "Wait for vehicle actor"))
                .thenExecute(() -> {
                    base.setPassenger(player1);
                    seat2.setPassenger(player2);
                    holder[0] = new AnimInstance(part, dualClip);
                    holder[0].setInTransitionTime(0f);
                    holder[0].enter();
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        base.getPassengerPose().hasAllBodyPosition()
                                && seat2.getPassengerPose().hasAllBodyPosition()
                                && Math.abs(base.getPassengerPose().allBodyPositionSeatMeters().y - 0.5) < 1e-3
                                && Math.abs(seat2.getPassengerPose().allBodyPositionSeatMeters().y + 1.0) < 1e-3,
                        "Both seats should read their own AllBody from dualClip"))
                .thenExecute(() -> {
                    if (holder[0] != null) holder[0].exit();
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "Remove test vehicle");
                })
                .thenSucceed();
    }

    @GameTest(template = "part_foundation", batch = "mmSeatAnim", timeoutTicks = 120)
    public static void ae86BackSeatGetsSitDefaultAndPartAnimationOverridesIt(GameTestHelper helper) {
        RegularPart part = createPart(helper, AE86_BACK_SEAT);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + 0.5f, pos.getY(), pos.getZ() + 0.5f)));
        var vehicle = new VehicleCore(helper.getLevel(), part);
        SeatSubsystem seat = vehicle.getAllSeats().getFirst();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);

        OAnimation overrideClip = OAnimation.getCODEC().parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {
                  "loop": true,
                  "animation_length": 1.0,
                  "bones": {
                    "AllBody": { "position": [0, 8, 0] },
                    "LeftArm": { "rotation": [-60, 0, 0] }
                  }
                }
                """)).getOrThrow();

        AnimInstance[] holder = new AnimInstance[1];
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "AE86 back seat vehicle should register");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "Wait for vehicle actor"))
                .thenExecute(() -> seat.setPassenger(player))
                .thenWaitUntil(() -> helper.assertTrue(
                        seat.getPassengerPose().hasTracks()
                                && seat.getPassengerPose().bone("LeftArm") != null
                                && Math.abs(seat.getPassengerPose().bone("LeftArm").getRotation().x - Math.toRadians(22.0)) < 1e-2,
                        "AE86 back seat should get relaxed sit pose (LeftArm X ~22 deg) from default_passenger_seat"))
                .thenExecute(() -> {
                    holder[0] = new AnimInstance(part, overrideClip);
                    holder[0].setInTransitionTime(0f);
                    holder[0].enter();
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        seat.getPassengerPose().hasAllBodyPosition()
                                && Math.abs(seat.getPassengerPose().allBodyPositionSeatMeters().y - 0.5) < 1e-3
                                && seat.getPassengerPose().bone("LeftArm") != null
                                && Math.abs(seat.getPassengerPose().bone("LeftArm").getRotation().x - Math.toRadians(60.0)) < 1e-2,
                        "Part animation tracks should override default_passenger_animation"))
                .thenExecute(() -> {
                    if (holder[0] != null) holder[0].exit();
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "Remove test vehicle");
                })
                .thenSucceed();
    }

    private static final class TestPhysicalZombie extends Zombie implements IPhysicalEntity {
        double customMass = 250.0;
        double customSeatExtraMass = 0.0;
        boolean interceptImpulse = true;
        double lastImpulse = 0.0;
        Vec3 lastImpulseDir = Vec3.ZERO;

        private TestPhysicalZombie(Level level) {
            super(EntityType.ZOMBIE, level);
            Objects.requireNonNull(getAttribute(Attributes.KNOCKBACK_RESISTANCE)).setBaseValue(0.0);
        }

        @Override
        public double getPhysicalMass() {
            return customMass;
        }

        @Override
        public double getSeatExtraMass() {
            return customSeatExtraMass;
        }

        @Override
        public boolean handlePhysicalImpulse(double impulse, Vec3 direction) {
            lastImpulse = impulse;
            lastImpulseDir = direction;
            return interceptImpulse;
        }
    }

    @GameTest(template = "part_foundation", batch = "mmSeatAnim", timeoutTicks = 120)
    public static void physicalEntityOverridesMassSeatExtraMassAndImpulse(GameTestHelper helper) {
        RegularPart part = createAe86Seat(helper);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + 0.5f, pos.getY(), pos.getZ() + 0.5f)));
        var vehicle = new VehicleCore(helper.getLevel(), part);
        SeatSubsystem seat = vehicle.getAllSeats().getFirst();
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);

        TestPhysicalZombie custom = new TestPhysicalZombie(helper.getLevel());
        custom.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        helper.getLevel().addFreshEntity(custom);

        helper.assertTrue(Math.abs(MassUtil.getEntityMass(custom) - 250.0) < 1e-6,
                "Custom IPhysicalEntity mass should be 250.0 kg");
        helper.assertTrue(MassUtil.getSeatExtraMass(custom) == 0.0,
                "Custom IPhysicalEntity seat extra mass should stay 0.0 kg");

        custom.setDeltaMovement(Vec3.ZERO);
        custom.interceptImpulse = true;
        KnockbackUtil.applyImpulse(custom, 100.0, new Vec3(3.0, 4.0, 0.0));
        helper.assertTrue(Math.abs(custom.lastImpulse - 100.0) < 1e-6
                        && custom.lastImpulseDir.distanceTo(new Vec3(0.6, 0.8, 0.0)) < 1e-6
                        && custom.getDeltaMovement().lengthSqr() == 0.0,
                "Intercepted impulse should pass unit direction and leave deltaMovement unchanged");

        custom.interceptImpulse = false;
        custom.setDeltaMovement(Vec3.ZERO);
        KnockbackUtil.applyImpulse(custom, 500.0, new Vec3(1.0, 0.0, 0.0));
        helper.assertTrue(Math.abs(custom.getDeltaMovement().x - 0.1) < 1e-6
                        && Math.abs(custom.getDeltaMovement().y) < 1e-6
                        && Math.abs(custom.getDeltaMovement().z) < 1e-6,
                "Non-intercepted impulse should divide by custom mass (500 / 250 / 20 = 0.1)");

        helper.assertTrue(ObjectManager.addVehicle(vehicle), "AE86 seat vehicle should register");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "Wait for vehicle actor"))
                .thenExecute(() -> {
                    seat.setPassenger(custom);
                    helper.assertTrue(seat.getExtraMass() == 0f,
                            "Seat extra mass should be 0 for coupled IPhysicalEntity passenger");
                    seat.removePassenger();

                    seat.setPassenger(player);
                    helper.assertTrue(seat.getExtraMass() > 50f,
                            "Seat extra mass should match default player mass (> 50 kg)");
                    seat.removePassenger();

                    var actor = vehicle.getActorEntity();
                    helper.assertTrue(actor != null, "Vehicle actor should exist");
                    helper.assertTrue(vehicle.getTotalMass() > 0f
                                    && Math.abs(MassUtil.getEntityMass(actor) - vehicle.getTotalMass()) < 1e-6
                                    && MassUtil.getSeatExtraMass(actor) == 0.0,
                            "MMVehicleEntity should expose VehicleCore total mass and 0 seat extra mass");
                    Vec3 beforeVel = actor.getDeltaMovement();
                    KnockbackUtil.applyImpulse(actor, 5000.0, new Vec3(1.0, 0.0, 0.0));
                    helper.assertTrue(actor.getDeltaMovement().distanceTo(beforeVel) < 1e-6,
                            "MMVehicleEntity should intercept KnockbackUtil impulse");

                    custom.discard();
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "Remove test vehicle");
                })
                .thenSucceed();
    }
}
