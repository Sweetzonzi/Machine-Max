package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehiclePlacementService;
import io.github.sweetzonzi.machine_max.common.registry.MMTags;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TerrainRutsGameTest {
    private static final int TIMEOUT = 400;

    /**
     * 服务端主线程启动测试。真实车轮在半泥土、半石砖试车台上抱死。只给初速度，接触、求解和切削走游戏链路。
     *
     * @param helper 当前试车台的游戏测试上下文
     */
    @GameTest(template = "vehicle_platform", batch = "mmTerrainRuts", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void lockedWheelsCutOnlySoftGround(GameTestHelper helper) {
        var level = helper.getLevel();
        helper.assertTrue(Blocks.DIRT.defaultBlockState().is(MMTags.RUTTABLE)
                && Blocks.MUD.defaultBlockState().is(MMTags.RUTTABLE)
                && !Blocks.STONE_BRICKS.defaultBlockState().is(MMTags.RUTTABLE), "Expected soft ground tags");
        // 试车台可生成在千万格外。把车轴中心对齐到整数分界，左右轮距分界各约 0.9 m。
        int split = (helper.absolutePos(new BlockPos(8, 1, 9)).getX() & 15) == 15 ? 7 : 8;
        for (int x = split; x < 15; x++) for (int z = 0; z < 15; z++) helper.setBlock(x, 1, z, Blocks.DIRT);
        var template = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("machine_max:senna_gtr"));
        if (template == null) { helper.fail("Missing road car template"); return; }
        Vec3 anchor = Vec3.atLowerCornerOf(helper.absolutePos(new BlockPos(split, 2, 10))).add(0, .5, 0);
        var vehicle = new VehiclePlacementService(level, template)
                .instantiateAndAdd(PartRestoreMode.FULL_STATE, anchor, new Quaternion(), true);
        if (vehicle == null) { helper.fail("Vehicle placement failed"); return; }
        helper.runAtTickTime(TIMEOUT, () -> { if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle); });
        var parts = vehicle.partMap.values().stream().flatMap(p -> p.subParts.values().stream()).toList();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(parts.stream().filter(SubPart::isWheelSupported).count() >= 2,
                        "Waiting for solved wheel support"))
                .thenExecute(() -> {
                    helper.assertTrue(changed(helper, split, 15) == 0, "Vertical landing alone carved a rut");
                    parts.getFirst().getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                        for (var part : parts) {
                            if (part.isRemoved) continue;
                            part.body.activate();
                            part.body.setLinearVelocity(new Vector3f(0, 0, -11));
                            if (!part.attr.getWheelHalfWidths().isEmpty()) {
                                part.body.setAngularVelocity(Vector3f.ZERO);
                                part.body.setAngularFactor(Vector3f.ZERO);
                            }
                        }
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(hasTrail(helper, split, 15), "No continuous locked-wheel rut"))
                .thenExecute(() -> {
                    helper.assertTrue(changed(helper, 0, split) == 0, "A hard road received a rut");
                    ObjectManager.removeVehicle(vehicle);
                })
                .thenSucceed();
    }

    /**
     * 服务端主线程启动测试。固定轮心的水平位置，持续驱动轮面。沿垂直射线量取沟底，确认四层上限。
     *
     * @param helper 当前试车台的游戏测试上下文
     */
    @GameTest(template = "vehicle_platform", batch = "mmTerrainRuts", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void spinningTireDigsFourLayers(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 5; x <= 9; x++) for (int z = 5; z <= 9; z++) helper.setBlock(x, 1, z, Blocks.DIRT);
        // 高度场使用单精度坐标。固定轮心落在可精确表示的四格交点，避开 Section 边界。
        BlockPos origin = helper.absolutePos(new BlockPos(7, 1, 7));
        BlockPos center = origin.offset((origin.getX() & 15) == 0 ? 1 : 0, 0, (origin.getZ() & 15) == 0 ? 1 : 0);
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:senna_gtr_wheel"));
        var part = PartFactory.createRegular(type, "left_front", level);
        var wheel = part.rootSubPart;
        var at = Vec3.atLowerCornerOf(center).add(0, 1.8, 0);
        part.setTransform(new Transform().setTranslation(new Vector3f((float) at.x, (float) at.y, (float) at.z)));
        var vehicle = new VehicleCore(level, part);
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "Could not add tire");
        helper.runAtTickTime(TIMEOUT, () -> { if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle); });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && !vehicle.isWaitingForTerrain(), "Waiting for tire and terrain"))
                .thenExecute(() -> wheel.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                    wheel.body.setPhysicsLocationDp(new Vec3d(at.x, at.y, at.z));
                    wheel.body.setLinearFactor(Vector3f.UNIT_Y);
                    wheel.body.setLinearVelocity(Vector3f.ZERO);
                    wheel.body.setAngularFactor(Vector3f.ZERO);
                    wheel.body.activate();
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(wheel.isWheelSupported(), "Waiting for tire support"))
                .thenExecute(() -> {
                    helper.assertTrue(!TerrainVoxelDamage.hasDamage(level, center), "Resting tire dug a pit");
                    wheel.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                        wheel.body.activate();
                        wheel.body.setAngularVelocity(new Vector3f(60, 0, 0));
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(depth(helper, center) >= 4, "No four-layer pit"))
                .thenIdle(15)
                .thenExecute(() -> {
                    helper.assertTrue(depth(helper, center) == 4, "Stationary pit exceeded four layers");
                    helper.assertTrue(changed(helper, 5, 10) == 4, "Spin should stay within the four touching blocks");
                    ObjectManager.removeVehicle(vehicle);
                })
                .thenSucceed();
    }

    /**
     * 主线程从地表向下测距，采样点位于轮心旁第一列微体素中心。
     *
     * @param helper 游戏测试上下文
     * @param ground 射线所在方块
     * @return 从顶面到首个实心位置的层数，整列贯穿返回 16
     */
    private static int depth(GameTestHelper helper, BlockPos ground) {
        Vec3 face = Vec3.atLowerCornerOf(ground.above()).add(1.0 / 32, 0, 1.0 / 32);
        int[] layers = {16};
        TerrainVoxelDamage.walkSolidSlices(helper.getLevel(), face, face.add(0, -1, 0), 0, slice -> {
            layers[0] = (int) Math.round(slice.startDistance() * 16);
            return false;
        });
        return layers[0];
    }

    /**
     * 服务端主线程启动测试。整只钢货箱在沙地上拖行，验证非轮面支撑点。
     *
     * @param helper 当前试车台的游戏测试上下文
     */
    @GameTest(template = "vehicle_platform", batch = "mmTerrainRuts", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void slidingCargoScrapesSand(GameTestHelper helper) {
        var level = helper.getLevel();
        for (int x = 3; x < 12; x++) for (int z = 0; z < 15; z++) {
            helper.setBlock(x, 0, z, Blocks.STONE);
            helper.setBlock(x, 1, z, Blocks.SAND);
        }
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:container_16x32x32"));
        var part = PartFactory.createRegular(type, "default", level);
        var sub = part.rootSubPart;
        BlockPos p = helper.absolutePos(new BlockPos(7, 2, 10));
        Vec3 at = Vec3.atBottomCenterOf(p).add(0, 1.1, 0);
        part.setTransform(new Transform().setTranslation(new Vector3f((float) at.x, (float) at.y, (float) at.z)));
        var vehicle = new VehicleCore(level, part);
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "Could not add cargo");
        helper.runAtTickTime(TIMEOUT, () -> { if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle); });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && !vehicle.isWaitingForTerrain(), "Waiting for cargo and terrain"))
                .thenExecute(() -> sub.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                    sub.body.setPhysicsLocationDp(new Vec3d(at.x, at.y, at.z));
                    sub.body.setAngularFactor(Vector3f.ZERO);
                    sub.body.setAngularVelocity(Vector3f.ZERO);
                    sub.body.setLinearVelocity(new Vector3f(0, 0, -8));
                    sub.body.activate();
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(hasTrail(helper, 3, 12), "No continuous steel cargo scrape"))
                .thenExecute(() -> ObjectManager.removeVehicle(vehicle))
                .thenSucceed();
    }

    // 结构块位于台面下方，台面方块是测试坐标 y=1。连续三格能排除前后轮的两个孤立印点。
    /**
     * 主线程沿滑动方向检查连续性。
     *
     * @param helper 游戏测试上下文
     * @param start 检查区域的起始相对 X，含该列
     * @param end 检查区域的终止相对 X，不含该列
     * @return 同一列有连续三格受损时为 true
     */
    private static boolean hasTrail(GameTestHelper helper, int start, int end) {
        for (int x = start; x < end; x++) {
            int length = 0;
            for (int z = 0; z < 15; z++) {
                var pos = helper.absolutePos(new BlockPos(x, 1, z));
                length = TerrainVoxelDamage.hasDamage(helper.getLevel(), pos) ? length + 1 : 0;
                if (length >= 3) return true;
            }
        }
        return false;
    }

    /**
     * 主线程统计台面受损方块。
     *
     * @param helper 游戏测试上下文
     * @param start 检查区域的起始相对 X，含该列
     * @param end 检查区域的终止相对 X，不含该列
     * @return 检查范围内有损伤的方块数量
     */
    private static int changed(GameTestHelper helper, int start, int end) {
        int count = 0;
        for (int x = start; x < end; x++) for (int z = 0; z < 15; z++) {
            BlockPos pos = helper.absolutePos(new BlockPos(x, 1, z));
            if (TerrainVoxelDamage.hasDamage(helper.getLevel(), pos)) count++;
        }
        return count;
    }
}
