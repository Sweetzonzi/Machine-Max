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
import io.github.sweetzonzi.voxel_carve.api.VoxelMath;
import io.github.sweetzonzi.voxel_carve.api.async.VoxelCarveCollector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.LinkedHashMap;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TerrainRutsGameTest {
    private static final int TIMEOUT = 400;
    private enum TrackRun { ROLL, REVERSE, LOCKED, DRIFT }

    /**
     * 服务端主线程布置横穿石砖带的 MT-LB 试车台。轮缘初速抵消整车平动，两侧必须各自压出周期横纹。
     *
     * @param helper 当前试车台的游戏测试上下文
     */
    @GameTest(template = "vehicle_platform", batch = "mmTerrainRuts", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void rollingTracksStampBothSidesAcrossStone(GameTestHelper helper) {
        driveTracks(helper, TrackRun.ROLL);
    }

    /**
     * 服务端主线程把已承载整车的石面铺成沙地。区段保持加载，倒行时两侧应在砖带另一端压印。
     *
     * @param helper 当前试车台的游戏测试上下文
     */
    @GameTest(template = "vehicle_platform", batch = "mmTerrainRuts", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void reversingTracksStampReplacedGround(GameTestHelper helper) {
        driveTracks(helper, TrackRun.REVERSE);
    }

    /**
     * 服务端主线程验证两侧履带抱死时，承载区间都能在沙地上搓出连续的两层深沟。
     *
     * @param helper 当前试车台的游戏测试上下文
     */
    @GameTest(template = "vehicle_platform", batch = "mmTerrainRuts", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void lockedTracksSmearSoftGround(GameTestHelper helper) {
        driveTracks(helper, TrackRun.LOCKED);
    }

    /**
     * 服务端主线程验证整车横移时，两侧承载带首尾之间扫过的沙面均有连续切口。
     *
     * @param helper 当前试车台的游戏测试上下文
     */
    @GameTest(template = "vehicle_platform", batch = "mmTerrainRuts", timeoutTicks = TIMEOUT, skyAccess = true)
    public static void driftingTracksSweepLoadedSpan(GameTestHelper helper) {
        driveTracks(helper, TrackRun.DRIFT);
    }

    /**
     * 服务端主线程布置试车台。物理线程按给定行程与轮速驱动台架，避免空座驻车制动和端墙碰撞。
     * 各工况的支撑冲量、滑速和地表痕迹都来自真实接触求解。
     *
     * @param helper 当前试车台的游戏测试上下文
     * @param run 正行、倒行、纵向抱死或横移
     */
    private static void driveTracks(GameTestHelper helper, TrackRun run) {
        var level = helper.getLevel();
        boolean reverse = run == TrackRun.REVERSE, drift = run == TrackRun.DRIFT;
        boolean locked = run == TrackRun.LOCKED || drift;
        int road = drift ? 13 : reverse ? 8 : 6;
        var ground = reverse ? Blocks.STONE : locked ? Blocks.SAND : Blocks.DIRT;
        for (int x = 0; x < 15; x++) for (int z = 0; z < 15; z++) {
            helper.setBlock(x, 0, z, Blocks.STONE);
            helper.setBlock(x, 1, z, z == road ? Blocks.STONE_BRICKS : ground);
        }
        var data = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("mtlb:mtlb"));
        // 台面横跨区段时，尽量让负重轮在起步阶段越过边界，检查远坐标的落点精度。
        int seam = 16 - (helper.absolutePos(BlockPos.ZERO).getX() & 15);
        int driftX = seam >= 2 && seam <= 5 ? seam + 1 : 4;
        Vec3 anchor = Vec3.atLowerCornerOf(helper.absolutePos(drift ? new BlockPos(driftX, 2, 6)
                : new BlockPos(8, 2, reverse ? 4 : 10)));
        var placement = new VehiclePlacementService(level, data);
        var vehicle = placement.instantiateAndAdd(PartRestoreMode.FULL_STATE, anchor.add(0, .5, 0), new Quaternion(), true);
        if (vehicle == null) { helper.fail("MT-LB placement failed"); return; }
        helper.runAtTickTime(TIMEOUT, () -> { if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle); });
        helper.assertTrue(vehicle.trackLinks.size() == 2, "Expected both tracks");
        var parts = vehicle.partMap.values().stream().flatMap(p -> p.subParts.values().stream()).toList();
        // GameTest 随机坐标可达千万米。用模板局部位姿和双精度平移保留实际轮距。
        var poses = new HashMap<Integer, Transform>();
        placement.forEachPlacedSubPart(Vec3.ZERO, new Quaternion(), (pose, id) -> poses.put(id, pose));
        var members = data.parts.values().iterator().next().subParts;
        var rig = new LinkedHashMap<SubPart, Transform>();
        for (var part : parts) rig.put(part, poses.get(members.get(part.name).id));
        double bottom = parts.stream().filter(p -> p.trackLink != null)
                .mapToDouble(p -> rig.get(p).getTranslation().y - p.getMaxWheelRadius()).min().orElseThrow();
        // 模板保存了悬架的瞬时挠度。让两侧六对负重轮共面，主动轮和诱导轮保持离地。
        rig.forEach((part, pose) -> {
            if (part.name.contains("_road_wheel_")) pose.getTranslation().y = (float) bottom + part.getMaxWheelRadius();
        });
        var bench = new TrackBench(rig, anchor.add(0, -bottom - .002, 0), run);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && !vehicle.isWaitingForTerrain(), "Waiting for MT-LB and terrain"))
                .thenExecute(() -> parts.getFirst().getPhysicsLevel().submitImmediateTask(PPhase.PRE, bench::step))
                .thenWaitUntil(() -> helper.assertTrue(vehicle.trackLinks.stream().allMatch(link ->
                        link.members().stream().anyMatch(SubPart::isWheelSupported)), "Waiting for loaded tracks"))
                .thenExecute(() -> {
                    if (!reverse) return;
                    for (int x = 0; x < 15; x++) for (int z = 0; z < 15; z++) {
                        if (z != road) helper.setBlock(x, 1, z, Blocks.SAND);
                    }
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(changed(helper, 0, 15) == 0, "Vertical landing stamped a track");
                    bench.moving = true;
                })
                .thenWaitUntil(() -> {
                    if (drift) {
                        helper.assertTrue(bench.finished, "Waiting for lateral travel");
                        bench.checkDrift(helper);
                        return;
                    }
                    boolean left = hasTrack(helper, 4, 8, locked, reverse);
                    boolean right = hasTrack(helper, 8, 12, locked, reverse);
                    helper.assertTrue(left && right, "Missing " + (locked ? "smear" : "plate pattern")
                            + " left=" + left + " right=" + right + " changed=" + changed(helper, 0, 15));
                })
                .thenExecute(() -> {
                    for (int x = 0; x < 15; x++) {
                        var stone = helper.absolutePos(new BlockPos(x, 1, road));
                        helper.assertTrue(!TerrainVoxelDamage.hasDamage(level, stone), "Track carved paving");
                    }
                    ObjectManager.removeVehicle(vehicle);
                })
                .thenSucceed();
    }

    /** 固定整车姿态的直线试车台。主线程只发布起步信号，刚体和行程由物理线程独占。 */
    private static final class TrackBench {
        private static final double TRAVEL = 5.5;
        private final LinkedHashMap<SubPart, Transform> rig;
        private final Vec3 anchor;
        private final TrackRun run;
        private volatile boolean moving;
        private volatile boolean finished;
        private double travel;

        /**
         * 主线程从 MT-LB 模板构建台架。
         *
         * @param rig 各子零件在台架上的局部位姿
         * @param anchor 轮面压入试验面 2 mm 时的台架原点
         * @param run 行驶方向和轮轴状态
         */
        TrackBench(LinkedHashMap<SubPart, Transform> rig, Vec3 anchor, TrackRun run) {
            this.rig = rig;
            this.anchor = anchor;
            this.run = run;
        }

        /**
         * 物理线程在求解前设定滚动、抱死或横移工况，行驶 5.5 m 后停住。碰撞检测和地压解算由 Bullet 执行。
         *
         * @return Spark 任务的空结果
         */
        kotlin.Unit step() {
            var first = rig.firstEntry().getKey();
            if (first.isRemoved) return null;
            var physics = first.getPhysicsLevel();
            boolean drift = run == TrackRun.DRIFT;
            finished = Math.abs(travel) >= TRAVEL;
            float speed = moving && !finished ? (drift ? 20 : run == TrackRun.REVERSE ? 10 : -10) : 0;
            float vz = drift ? 0 : speed;
            for (var entry : rig.entrySet()) {
                var part = entry.getKey();
                if (part.isRemoved) return null;
                var pose = entry.getValue();
                var offset = pose.getTranslation();
                part.body.activate();
                part.body.setPhysicsLocationDp(new Vec3d(anchor.x + offset.x + (drift ? travel : 0),
                        anchor.y + offset.y, anchor.z + offset.z + (drift ? 0 : travel)));
                part.body.setPhysicsRotation(pose.getRotation());
                part.body.setLinearVelocity(new Vector3f(drift ? speed : 0, -.1f, vz));
                float angular = run == TrackRun.LOCKED || part.trackLink == null ? 0 : vz / part.getMaxWheelRadius();
                part.body.setAngularVelocity(new Vector3f(angular, 0, 0));
            }
            travel += speed / physics.getTps();
            physics.submitDelayedTask(PPhase.PRE, 1, this::step);
            return null;
        }

        /**
         * 服务端主线程从模板轮位推导两侧履带各自的扫掠范围。避开起步和收尾各半米，
         * 在前后轮心之间逐列检查沙地下第二层，单独的轮迹或间隔盖印均不能覆盖该区域。
         *
         * @param helper 当前试车台的游戏测试上下文
         */
        void checkDrift(GameTestHelper helper) {
            var level = helper.getLevel();
            int y = helper.absolutePos(new BlockPos(0, 1, 0)).getY();
            for (int side : new int[]{-1, 1}) {
                double x = 0, minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
                int count = 0;
                for (var entry : rig.entrySet()) {
                    var offset = entry.getValue().getTranslation();
                    if (!entry.getKey().name.contains("_road_wheel_") || offset.x * side <= 0) continue;
                    x += offset.x;
                    count++;
                    minZ = Math.min(minZ, offset.z);
                    maxZ = Math.max(maxZ, offset.z);
                }
                helper.assertTrue(count > 1 && maxZ - minZ > 1, "Expected separated road wheels on both sides");
                int x0 = (int) Math.ceil((anchor.x + x / count + .5) * 16);
                int x1 = (int) Math.floor((anchor.x + x / count + TRAVEL - .5) * 16);
                int z0 = (int) Math.ceil((anchor.z + minZ + .25) * 16);
                int z1 = (int) Math.floor((anchor.z + maxZ - .25) * 16);
                for (int bx = x0 >> 4; bx <= (x1 - 1) >> 4; bx++) for (int bz = z0 >> 4; bz <= (z1 - 1) >> 4; bz++) {
                    var pos = new BlockPos(bx, y, bz);
                    var section = VoxelCarveCollector.copySectionHoleMasks(level, SectionPos.of(pos));
                    var holes = section == null ? null : section.get(VoxelMath.sectionLocalIndex(
                            bx & 15, pos.getY() & 15, bz & 15));
                    for (int i = Math.max(x0, bx * 16); i < Math.min(x1, bx * 16 + 16); i++) {
                        for (int j = Math.max(z0, bz * 16); j < Math.min(z1, bz * 16 + 16); j++) {
                            if (!VoxelMath.isBitSet(holes, VoxelMath.voxelIndex(i & 15, 14, j & 15)))
                                helper.assertTrue(false, "Uncut track interior at " + i / 16. + ", " + j / 16.);
                        }
                    }
                }
            }
        }
    }

    /**
     * 主线程在越过石砖带后的软地逐列读回体素。每个连续一米的窗口可跨方块边界，
     * 常速压纹须出现至少四道独立切口，抱死须在第二层出现至少半米连续切口。
     *
     * @param helper 当前试车台的游戏测试上下文
     * @param start 检查区域的起始相对 X，含该列
     * @param end 检查区域的终止相对 X，不含该列
     * @param locked 是否检查抱死切口
     * @param reverse 倒行时查石砖带的正 Z 侧
     * @return 任一有效纵列达到要求时为 true
     */
    private static boolean hasTrack(GameTestHelper helper, int start, int end, boolean locked, boolean reverse) {
        for (int bx = start; bx < end; bx++) {
            int[] columns = new int[16];
            for (int bz = reverse ? 9 : 1; bz <= (reverse ? 13 : 5); bz++) {
                BlockPos pos = helper.absolutePos(new BlockPos(bx, 1, bz));
                if (!TerrainVoxelDamage.hasDamage(helper.getLevel(), pos)) {
                    java.util.Arrays.fill(columns, 0);
                    continue;
                }
                var section = VoxelCarveCollector.copySectionHoleMasks(helper.getLevel(), SectionPos.of(pos));
                long[] holes = section == null ? null : section.get(VoxelMath.sectionLocalIndex(
                        pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
                for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                    boolean cut = VoxelMath.isBitSet(holes, VoxelMath.voxelIndex(x, locked ? 14 : 15, z));
                    int bits = columns[x] = ((columns[x] << 1) | (cut ? 1 : 0)) & 0xffff;
                    if (locked ? (bits & 255) == 255 : Integer.bitCount(bits & ~(bits << 1)) >= 4) return true;
                }
            }
        }
        return false;
    }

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
     * 服务端主线程启动测试。整只钢货箱在沙地上拖行，检查纵向连续性及两条角痕之间的刮面。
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
                .thenWaitUntil(() -> helper.assertTrue(hasCargoFace(helper), "Cargo left isolated traces instead of a face"))
                .thenExecute(() -> ObjectManager.removeVehicle(vehicle))
                .thenSucceed();
    }

    /**
     * 服务端主线程检查货箱中部 0.75 m 宽的区域。逐行读回顶层，要求连续 2 m 的矩形内没有断缝。
     * @param helper 测试沙台上下文
     * @return 至少 32 行连续覆盖中间 12 列时为真
     */
    private static boolean hasCargoFace(GameTestHelper helper) {
        int length = 0;
        for (int bz = 0; bz < 15; bz++) {
            var pos = helper.absolutePos(new BlockPos(7, 1, bz));
            if (!TerrainVoxelDamage.hasDamage(helper.getLevel(), pos)) {
                length = 0;
                continue;
            }
            var section = VoxelCarveCollector.copySectionHoleMasks(helper.getLevel(), SectionPos.of(pos));
            var holes = section == null ? null : section.get(VoxelMath.sectionLocalIndex(
                    pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
            for (int z = 0; z < 16; z++) {
                boolean full = true;
                for (int x = 2; x < 14; x++) full &= VoxelMath.isBitSet(holes, VoxelMath.voxelIndex(x, 15, z));
                length = full ? length + 1 : 0;
                if (length >= 32) return true;
            }
        }
        return false;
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
