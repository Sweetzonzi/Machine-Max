package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.nav.NavGrid;
import io.github.sweetzonzi.machine_max.common.mech.nav.ChassisFootprintResolver;
import io.github.sweetzonzi.machine_max.common.mech.nav.WorldNavGridSampler;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * P3b 世界接入集成验证：
 * <ol>
 *   <li>目标丢失视线后的短时记忆压制射击（冻结最后已知坐标、不穿墙透视，死亡或到期后清空）；</li>
 *   <li>刚性连接刚体簇包络提取与 {@link WorldNavGridSampler} 体素可行驶判据（平地/半砖/墙/坑/矮顶）；</li>
 *   <li>{@link BasicAiSubsystem#beginNavigateTo} 在真实服务端世界里绕墙异步规划并输出驾驶信号。</li>
 * </ol>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class AutopilotNavGameTest {

    private static final String TEMPLATE = "part_foundation";
    private static final String BATCH = "mmAutopilotNav";
    private static final String TURRET_PART = "t90a:t90a_turret";
    private static final String TURRET_SUB_PART = "sub_part.machine_max.main";
    private static final String CONTROLLER_NAME = "subsystem.machine_max.main_controller";
    private static final String CONTROL_CHANNEL = "crew_gunner_control";
    private static final String AI_NAME = "subsystem.machine_max.nav_test_ai";

    private AutopilotNavGameTest() {
    }

    /** 1. 目标遮挡进入短时记忆：持续朝冻结的最后已知坐标开火压制，不透视跟踪，死亡与过期立即清零。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 160)
    public static void shortTermMemorySuppressesFrozenPointAndClears(GameTestHelper helper) {
        ResourceLocation modelId = registerProbe("machine_max_test:nav_memory_probe",
                "{\"type\":\"machine_max:basic_ai\","
                        + "\"observe\":{\"scan_range\":32,\"scan_interval_ticks\":2},"
                        + "\"decide\":{\"engage_range\":24}}");
        var turretType = PartDefinitions.regular(false).get(ResourceLocation.parse(TURRET_PART));
        helper.assertTrue(turretType != null, "缺少夹具部件 " + TURRET_PART);
        RegularPart part = PartFactory.createRegular(turretType, turretType.variants.keySet().iterator().next(), helper.getLevel());
        SubPart turret = part.subParts.get(TURRET_SUB_PART);
        BasicAiSubsystem ai = new BasicAiSubsystem(turret, AI_NAME,
                new BasicAiSubsystemAttr(modelId, Map.of(CONTROL_CHANNEL, List.of(CONTROLLER_NAME))));
        turret.installSubsystem(AI_NAME, ai);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        WeaponControllerSubsystem weapon = (WeaponControllerSubsystem) turret.findOwnSubsystem(CONTROLLER_NAME);

        Vec3 origin = new Vec3(turret.getPosition().x, turret.getPosition().y, turret.getPosition().z);
        Map<BlockPos, BlockState> saved = new HashMap<>();
        Mob husk = null;
        try {
            for (int dx = 1; dx <= 10; dx++) {
                setTempBlock(helper, saved, BlockPos.containing(origin.x + dx, origin.y, origin.z), Blocks.AIR.defaultBlockState());
            }
            husk = EntityType.HUSK.create(helper.getLevel());
            helper.assertTrue(husk != null, "测试目标应能创建");
            husk.setNoAi(true);
            husk.setNoGravity(true);
            husk.moveTo(origin.x + 8.0, origin.y, origin.z, 0, 0);
            helper.getLevel().addFreshEntity(husk);

            // 实瞄阶段：锁定目标并开火
            ai.onTick();
            Object live = weapon.getSignalChannel(CONTROL_CHANNEL, SignalPins.AIM_FIRE).get(ai);
            helper.assertTrue(live instanceof AimInputSignal aim && aim.firing && aim.target != null,
                    "目标可见时应正常锁定并开火");
            Vec3 frozenPoint = ((AimInputSignal) live).aimPoint;

            // 竖起一堵横墙挡住视线，并把目标横移 4 格（模拟目标躲到墙后移动）
            for (int dz = -1; dz <= 5; dz++) {
                setTempBlock(helper, saved, BlockPos.containing(origin.x + 4.0, origin.y, origin.z + dz), Blocks.STONE.defaultBlockState());
                setTempBlock(helper, saved, BlockPos.containing(origin.x + 4.0, origin.y + 1.0, origin.z + dz), Blocks.STONE.defaultBlockState());
                setTempBlock(helper, saved, BlockPos.containing(origin.x + 4.0, origin.y + 2.0, origin.z + dz), Blocks.STONE.defaultBlockState());
            }
            husk.moveTo(origin.x + 8.0, origin.y, origin.z + 4.0, 0, 0);

            ai.onTick();
            helper.assertTrue(ai.isSuppressingMemory(), "仅视线被挡后应转入短时记忆压制态");
            Object suppress = weapon.getSignalChannel(CONTROL_CHANNEL, SignalPins.AIM_FIRE).get(ai);
            helper.assertTrue(suppress instanceof AimInputSignal aim
                            && aim.firing
                            && aim.target == null
                            && aim.positionTarget != null && aim.positionTarget.position().equals(frozenPoint)
                            && aim.aimPoint.distanceTo(frozenPoint) < 1.0e-3,
                    "短时记忆期应朝冻结的最后已知坐标开火压制且不穿墙透视目标");

            // 走到记忆耗尽：应自动停火并撤销槽位
            for (int i = 0; i < BasicAiSubsystem.TARGET_MEMORY_TICKS; i++) {
                ai.onTick();
            }
            helper.assertFalse(ai.isSuppressingMemory(), "记忆时长耗尽后应退出压制态");
            helper.assertTrue(weapon.getSignalChannel(CONTROL_CHANNEL, SignalPins.AIM_FIRE).get(ai) == EmptySignal.INSTANCE,
                    "记忆耗尽且无替代目标时应撤掉瞄准输入");
            helper.succeed();
        } finally {
            restoreBlocks(helper, saved);
            if (husk != null) husk.discard();
            vehicle.onRemoveFromLevel();
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(modelId);
        }
    }

    /** 2. 刚性刚体簇包络提取与局部体素采样：平地/半砖放行，1 格墙/1 格坑/矮顶拦截。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void rigidClusterFootprintAndWorldGridSamplerClassifyTerrain(GameTestHelper helper) {
        var chassisType = PartDefinitions.regular(false)
                .get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ae86_chassis"));
        helper.assertTrue(chassisType != null, "缺少夹具零件 machine_max:ae86_chassis");
        RegularPart chassis = PartFactory.createRegular(chassisType,
                chassisType.variants.keySet().iterator().next(), helper.getLevel());
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), chassis);
        CarControllerSubsystem controller = chassis.subParts.values().stream()
                .flatMap(sub -> sub.ownSubsystems().stream())
                .filter(CarControllerSubsystem.class::isInstance)
                .map(CarControllerSubsystem.class::cast)
                .findFirst().orElseThrow();

        Map<BlockPos, BlockState> saved = new HashMap<>();
        try {
            ChassisFootprintResolver.ChassisProfile profile = ChassisFootprintResolver.resolve(controller);
            helper.assertTrue(profile.clusterSize() >= 1 && profile.clearanceHeight() >= 1.0
                            && profile.footprint().inscribedRadius() > 0.2,
                    "刚性刚体簇应产出合法的多圆包络与净空高度");

            BlockPos center = helper.absolutePos(new BlockPos(2, 2, 2));
            int floorY = center.getY() - 1;
            // 搭一块 11x11 的石质平地，再放半砖、1 格墙、1 格坑与低矮顶棚
            for (int dx = -4; dx <= 6; dx++) {
                for (int dz = -4; dz <= 6; dz++) {
                    setTempBlock(helper, saved, new BlockPos(center.getX() + dx, floorY, center.getZ() + dz),
                            Blocks.STONE.defaultBlockState());
                    for (int dy = 1; dy <= 4; dy++) {
                        setTempBlock(helper, saved, new BlockPos(center.getX() + dx, floorY + dy, center.getZ() + dz),
                                Blocks.AIR.defaultBlockState());
                    }
                }
            }
            BlockPos slabPos = new BlockPos(center.getX() + 2, floorY + 1, center.getZ());
            BlockPos wallPos = new BlockPos(center.getX() + 4, floorY + 1, center.getZ());
            BlockPos pitFloor = new BlockPos(center.getX(), floorY, center.getZ() + 3);
            BlockPos pitSub = new BlockPos(center.getX(), floorY - 1, center.getZ() + 3);
            BlockPos lowRoof = new BlockPos(center.getX() - 2, floorY + 2, center.getZ());

            setTempBlock(helper, saved, slabPos, Blocks.STONE_SLAB.defaultBlockState());
            setTempBlock(helper, saved, wallPos, Blocks.STONE.defaultBlockState());
            setTempBlock(helper, saved, pitFloor, Blocks.AIR.defaultBlockState());
            setTempBlock(helper, saved, pitSub, Blocks.STONE.defaultBlockState());
            setTempBlock(helper, saved, lowRoof, Blocks.STONE.defaultBlockState());

            WorldNavGridSampler.Sample sampled = WorldNavGridSampler.sample(
                    helper.getLevel(),
                    center.getX() + 0.5, center.getZ() + 0.5, floorY + 1.0,
                    center.getX() + 5.5, center.getZ() + 5.5, 2.0);
            helper.assertTrue(sampled.startGrounded(), "石质平地上应识别到有效起点地面");
            NavGrid grid = sampled.grid();

            helper.assertFalse(grid.isBlocked(grid.toCellX(center.getX() + 0.5), grid.toCellZ(center.getZ() + 0.5)),
                    "平地起点应可通行");
            helper.assertFalse(grid.isBlocked(grid.toCellX(slabPos.getX() + 0.5), grid.toCellZ(slabPos.getZ() + 0.5)),
                    "0.5 格半砖缓坡应可通行");
            helper.assertTrue(grid.isBlocked(grid.toCellX(wallPos.getX() + 0.5), grid.toCellZ(wallPos.getZ() + 0.5)),
                    "1 格高石墙必须标为障碍");
            helper.assertTrue(grid.isBlocked(grid.toCellX(pitFloor.getX() + 0.5), grid.toCellZ(pitFloor.getZ() + 0.5)),
                    "1 格深坑必须标为障碍");
            helper.assertTrue(grid.isBlocked(grid.toCellX(lowRoof.getX() + 0.5), grid.toCellZ(lowRoof.getZ() + 0.5)),
                    "低于车身高度的矮顶棚必须标为障碍");
            helper.succeed();
        } finally {
            restoreBlocks(helper, saved);
            vehicle.onRemoveFromLevel();
        }
    }

    /** 3. 混合 A* 点到点导航接入：真实世界里放一堵墙，beginNavigateTo 异步产出绕墙路线并输出驾驶信号。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 120)
    public static void gotoAsynchronouslyPlansAroundWallAndPublishesDrive(GameTestHelper helper) {
        ResourceLocation driveModel = registerProbe("machine_max_test:nav_goto_probe",
                "{\"type\":\"machine_max:basic_ai\","
                        + "\"observe\":{\"scan_range\":32,\"scan_interval_ticks\":10},"
                        + "\"drive\":{\"chase_speed\":6}}");
        var chassisType = PartDefinitions.regular(false)
                .get(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ae86_chassis"));
        helper.assertTrue(chassisType != null, "缺少夹具零件 machine_max:ae86_chassis");
        RegularPart chassis = PartFactory.createRegular(chassisType,
                chassisType.variants.keySet().iterator().next(), helper.getLevel());
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), chassis);
        CarControllerSubsystem controller = chassis.subParts.values().stream()
                .flatMap(sub -> sub.ownSubsystems().stream())
                .filter(CarControllerSubsystem.class::isInstance)
                .map(CarControllerSubsystem.class::cast)
                .findFirst().orElseThrow();
        BasicAiSubsystem ai = new BasicAiSubsystem(chassis.rootSubPart, "subsystem.machine_max.goto_probe",
                new BasicAiSubsystemAttr(driveModel, Map.of()));
        chassis.rootSubPart.installSubsystem("subsystem.machine_max.goto_probe", ai);
        chassis.rootSubPart.setLinearVelocity(Vector3f.ZERO);
        chassis.rootSubPart.setAngularVelocity(Vector3f.ZERO);

        Vector3f p = chassis.rootSubPart.getPosition();
        int baseX = (int) Math.floor(p.x);
        int baseY = (int) Math.floor(p.y) - 1;
        int baseZ = (int) Math.floor(p.z);

        Map<BlockPos, BlockState> saved = new HashMap<>();
        // 搭一块 24x20 平地并在 x = baseX + 7 处竖一堵石墙挡住直路
        for (int dx = -4; dx <= 20; dx++) {
            for (int dz = -10; dz <= 10; dz++) {
                setTempBlock(helper, saved, new BlockPos(baseX + dx, baseY, baseZ + dz), Blocks.STONE.defaultBlockState());
                for (int dy = 1; dy <= 4; dy++) {
                    setTempBlock(helper, saved, new BlockPos(baseX + dx, baseY + dy, baseZ + dz), Blocks.AIR.defaultBlockState());
                }
            }
        }
        for (int dz = -4; dz <= 4; dz++) {
            setTempBlock(helper, saved, new BlockPos(baseX + 7, baseY + 1, baseZ + dz), Blocks.STONE.defaultBlockState());
            setTempBlock(helper, saved, new BlockPos(baseX + 7, baseY + 2, baseZ + dz), Blocks.STONE.defaultBlockState());
        }

        boolean started = ai.beginNavigateTo(baseX + 14.5, baseZ + 0.5, null, 6.0);
        helper.assertTrue(started, "平地上的 goto 应成功提交后台规划");

        helper.startSequence()
                .thenWaitUntil(() -> {
                    ai.onTick();
                    Object signal = controller.getSignalChannel(CarControllerSubsystem.AUTOPILOT_MOVE, SignalPins.MOVE).get(ai);
                    boolean hasRoute = ai.autopilotRoute() != null && ai.autopilotRoute().length() > 14.0;
                    boolean hasMove = signal instanceof MoveInputSignal move && move.getMoveInput()[2] != 0;
                    helper.assertTrue(hasRoute && hasMove,
                            "等待后台混合 A* 产出绕墙路线并输出驾驶指令（route=" + ai.autopilotRoute()
                                    + ", status=" + ai.autopilotNavStatus() + "）");
                })
                .thenExecute(() -> {
                    ai.stopAutopilot();
                    restoreBlocks(helper, saved);
                    vehicle.onRemoveFromLevel();
                    MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(driveModel);
                })
                .thenSucceed();
    }

    private static void setTempBlock(GameTestHelper helper, Map<BlockPos, BlockState> saved,
                                     BlockPos pos, BlockState state) {
        saved.putIfAbsent(pos.immutable(), helper.getLevel().getBlockState(pos));
        helper.getLevel().setBlockAndUpdate(pos, state);
    }

    private static void restoreBlocks(GameTestHelper helper, Map<BlockPos, BlockState> saved) {
        for (Map.Entry<BlockPos, BlockState> entry : saved.entrySet()) {
            helper.getLevel().setBlockAndUpdate(entry.getKey(), entry.getValue());
        }
    }

    private static ResourceLocation registerProbe(String definition, String json) {
        ResourceLocation id = ResourceLocation.parse(definition);
        AbstractSubsystemStaticAttr staticAttr = AbstractSubsystemStaticAttr.CODEC.parse(
                JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(id, staticAttr);
        return id;
    }
}
