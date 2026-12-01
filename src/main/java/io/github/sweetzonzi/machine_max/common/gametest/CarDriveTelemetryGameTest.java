package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Quaternion;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CarDriveTelemetryGameTest {
    private static final int TIMEOUT = 1200;

    /**
     * 服务端主线程：放置真实车辆并开录，验证逐轮表能写出与整车表步号匹配的正支撑冲量，
     * 且停录摘要列出两份文件。结束或超时时清理测试车辆。
     *
     * @param helper 用于定位场地、安排后续检查及报告断言的测试助手
     */
    // 整车比 5×5 的 part_foundation 还长，且不带 skyAccess 时屏障顶盖会压在车身上；
    // 统一放到加宽的 vehicle_platform 上，台面中心、抬高半格避免生成时埋进石砖。
    @GameTest(template = "vehicle_platform", batch = "mmCarDriveTelemetry", timeoutTicks = TIMEOUT,
            skyAccess = true)
    public static void recordsSolvedWheelLoads(GameTestHelper helper) {
        var template = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("machine_max:senna_gtr"));
        if (template == null) { helper.fail("Missing road car template"); return; }
        Vec3 anchor = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(7, 2, 7))).add(0, 0.5, 0);
        var vehicle = new VehiclePlacementService(helper.getLevel(), template)
                .instantiateAndAdd(PartRestoreMode.FULL_STATE, anchor, new Quaternion(), true);
        if (vehicle == null) { helper.fail("Could not place the road car"); return; }
        helper.runAtTickTime(TIMEOUT, () -> { if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle); });
        var car = vehicle.getSubsystemController().getAllSubsystems().stream()
                .filter(CarControllerSubsystem.class::isInstance).map(CarControllerSubsystem.class::cast)
                .findFirst().orElseThrow();
        helper.assertTrue(car.startTelemetry(), "The ground recorder must open");
        Path primary = car.getTelemetry().path();
        String filename = primary.getFileName().toString();
        Path wheels = primary.resolveSibling(filename.substring(0, filename.length() - 4) + "-wheels.csv");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(hasMatchedLoadedWheel(primary, wheels),
                        "The recorder must write a loaded wheel paired with a chassis step"))
                .thenExecute(() -> {
                    String summary = car.stopTelemetry();
                    ObjectManager.removeVehicle(vehicle);
                    helper.assertTrue(summary != null && summary.contains("-wheels.csv") && !summary.contains("write failed"),
                            "Stopping must report both CSV files");
                })
                .thenSucceed();
    }

    /**
     * 服务端主线程：读取已刷盘的样本，用步号而不是行号匹配整车和逐轮两份表。
     *
     * @param primary 整车 CSV 路径，开录时已写入表头
     * @param wheels 与整车表同会话的逐轮 CSV 路径，开录时已写入表头
     * @return 找到完整、步号匹配且带正法向冲量的逐轮行时为 true；尚未写出匹配行时为 false
     * @throws IllegalStateException 读取任一文件失败
     */
    private static boolean hasMatchedLoadedWheel(Path primary, Path wheels) {
        try {
            var primaryRows = Files.readAllLines(primary);
            var wheelRows = Files.readAllLines(wheels);
            var primaryColumns = Arrays.asList(primaryRows.getFirst().split(","));
            var wheelColumns = Arrays.asList(wheelRows.getFirst().split(","));
            var steps = new HashSet<String>();
            // 测试车的标识和数值不会触发 CSV 引号转义，这里可直接按逗号切列。
            for (String row : primaryRows.subList(1, primaryRows.size())) {
                String[] fields = row.split(",", -1);
                if (fields.length == primaryColumns.size()) steps.add(fields[primaryColumns.indexOf("step")]);
            }
            for (String row : wheelRows.subList(1, wheelRows.size())) {
                String[] fields = row.split(",", -1);
                if (fields.length == wheelColumns.size() && steps.contains(fields[wheelColumns.indexOf("step")])
                        && Double.parseDouble(fields[wheelColumns.indexOf("normal_impulse_ns")]) > 0
                        && Double.isFinite(Double.parseDouble(fields[wheelColumns.indexOf("curve_center_forward_mps")]))
                        && Double.isFinite(Double.parseDouble(fields[wheelColumns.indexOf("curve_rolling_forward_mps")]))
                        && Double.isFinite(Double.parseDouble(fields[wheelColumns.indexOf("brake_pre_abs")]))
                        && Double.isFinite(Double.parseDouble(fields[wheelColumns.indexOf("brake_post_abs")]))) return true;
            }
            return false;
        } catch (IOException failure) {
            throw new IllegalStateException("Could not read telemetry", failure);
        }
    }
}
