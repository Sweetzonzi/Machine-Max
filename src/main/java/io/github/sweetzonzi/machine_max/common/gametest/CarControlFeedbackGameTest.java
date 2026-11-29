package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Quaternion;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CarControlFeedbackGameTest {
    private static final int TIMEOUT = 600;

    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void ae86PublishesCabinFeedback(GameTestHelper helper) {
        checkCabinFeedback(helper, "ae86");
    }

    @GameTest(template = "part_foundation", batch = "mmCarControlFeedback", timeoutTicks = TIMEOUT)
    public static void ae86atPublishesCabinFeedback(GameTestHelper helper) {
        checkCabinFeedback(helper, "ae86at");
    }

    private static void checkCabinFeedback(GameTestHelper helper, String name) {
        var template = MMDynamicRes.TEMPLATES.get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, name));
        if (template == null) { helper.fail("Missing template: " + name); return; }
        var anchor = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(4, 2, 4)));
        var vehicle = new VehiclePlacementService(helper.getLevel(), template)
                .instantiateAndAdd(PartRestoreMode.FULL_STATE, anchor, new Quaternion(), true);
        if (vehicle == null) { helper.fail("Could not place " + name); return; }
        helper.runAtTickTime(TIMEOUT, () -> { if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle, false); });
        var controller = vehicle.getSubsystemController().getAllSubsystems().stream()
                .filter(CarControllerSubsystem.class::isInstance).map(CarControllerSubsystem.class::cast)
                .findFirst().orElseThrow();
        // The front passenger seat can use the same preset, but only the driver seat is wired to this controller.
        var driver = vehicle.getAllSeats().stream()
                .filter(seat -> seat.resolveTargets("crew_driver_move").getOrDefault("crew_driver_move", List.of())
                        .contains(controller))
                .findFirst().orElseThrow();
        var part = controller.getSubPart().part;
        var molang = new MechMolangContext(part);

        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && driver.getSubPart().getEntity() != null, "Wait for active vehicle and driver seat"))
                .thenExecute(() -> {
                    var player = helper.makeMockPlayer(GameType.SURVIVAL);
                    player.setPos(anchor.x, anchor.y, anchor.z);
                    driver.setPassenger(player);
                    helper.assertTrue(player.getVehicle() == driver.getSubPart().getEntity(), "Driver must be seated");
                    driver.setMoveInputSignal(new byte[]{0, 0, 100, 0, -60, 0}, new byte[6]);
                })
                .thenWaitUntil(() -> {
                    double globalThrottle = molang.globalGet("throttle");
                    double localThrottle = molang.localGet("throttle");
                    helper.assertTrue(Math.abs(globalThrottle - 1.0) < 0.02 && Math.abs(localThrottle - 1.0) < 0.02,
                            "Expected full throttle; got global=" + globalThrottle + ", local=" + localThrottle
                                    + ", controller=" + controller.actualThrottle
                                    + ", buses=" + vehicle.getSubsystemController().getSignalStorage().get("throttle")
                                    + "/" + part.getSignalStorage().get("throttle")
                                    + ", loaded=" + vehicle.inLoadedChunk + ", active=" + controller.isActive());
                    helper.assertTrue(Math.abs(molang.globalGet("steering") + 0.6) < 0.02
                                    && Math.abs(molang.localGet("steering") + 0.6) < 0.02,
                            "Signed steering must reach the local and global MoLang queries");
                })
                .thenExecute(driver::removePassenger)
                .thenWaitUntil(() -> helper.assertTrue(molang.globalGet("throttle") == 0.0 && molang.localGet("throttle") == 0.0
                                && molang.globalGet("steering") == 0.0 && molang.localGet("steering") == 0.0,
                        "Leaving the driver's seat must return both feedback channels to zero"))
                .thenExecute(() -> ObjectManager.removeVehicle(vehicle, false))
                .thenSucceed();
    }
}
