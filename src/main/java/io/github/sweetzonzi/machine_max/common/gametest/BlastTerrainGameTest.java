package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionLightParams;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionParams;
import io.github.sweetzonzi.machine_max.util.mechanic.DamageUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BlastTerrainGameTest {
    /**
     * 服务端主线程对照包围盒体积公式，覆盖空形状、整块、半砖、非凸形状和高于一格的碰撞箱。
     *
     * @param helper 提供真实世界的碰撞查询
     */
    @GameTest(template = "part_foundation", batch = "mmBlastTerrain")
    public static void durabilityMatchesCollisionBounds(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        for (var block : List.of(Blocks.AIR, Blocks.BEDROCK, Blocks.STONE, Blocks.STONE_SLAB, Blocks.STONE_STAIRS,
                Blocks.OAK_FENCE, Blocks.COBBLESTONE_WALL, Blocks.IRON_BARS, Blocks.STONE_BUTTON)) {
            for (var state : block.getStateDefinition().getPossibleStates()) {
                var shape = state.getCollisionShape(level, pos);
                float hardness = state.getDestroySpeed(level, pos);
                float expected = 0f;
                if (hardness >= 0f && !shape.isEmpty()) {
                    var box = shape.bounds();
                    expected = 100f * (0.01f + hardness)
                            * (float) (0.25f + 0.75f * box.getXsize() * box.getYsize() * box.getZsize());
                }
                float actual = DamageUtil.getMaxBlockDurability(level, state, pos);
                helper.assertTrue(actual == expected, "普通材质的耐久应按碰撞包围盒三轴尺寸缩放：" + state);
            }
        }
        helper.succeed();
    }

    /**
     * 服务端主线程在同一条推进线段内比较“实体在前”和“掩体在前”两种顺序。
     * 关闭地形破坏时，墙体必须继续挡住射线，墙前的实体则应受击。
     *
     * @param helper 提供物理快照和爆炸推进环境
     */
    @GameTest(template = "part_foundation", batch = "mmBlastTerrain", timeoutTicks = 80)
    public static void coverStillBlocksHitsWhenTerrainDamageIsOff(GameTestHelper helper) {
        var level = helper.getLevel();
        // part_foundation 的石砖地板在相对高度 1，测试射线和两侧实体均位于地板上方。
        for (int y = 2; y <= 3; y++) {
            for (int z = 1; z <= 3; z++) {
                helper.setBlock(new BlockPos(0, y, z), Blocks.OBSIDIAN);
                helper.setBlock(new BlockPos(3, y, z), Blocks.OBSIDIAN);
            }
        }
        var origin = Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 2, 2))).add(0, 0.3, 0);
        helper.assertTrue(level.getBlockState(BlockPos.containing(origin)).isAir(), "爆心必须位于墙前的空气中");
        var exposed = EntityType.COW.create(level);
        var shielded = EntityType.COW.create(level);
        helper.assertTrue(exposed != null && shielded != null, "应能创建两侧的测试实体");
        exposed.setPos(origin.add(-1, -0.7, 0));
        shielded.setPos(origin.add(2, -0.7, 0));
        for (var cow : List.of(exposed, shielded)) {
            cow.setNoAi(true);
            cow.setNoGravity(true);
            helper.assertTrue(level.addFreshEntity(cow), "测试实体应已加入物理世界");
        }
        float frontHealth = exposed.getHealth();
        float rearHealth = shielded.getHealth();
        var params = new ExplosionParams(1, 3, 0, 3, 4, 80, false, 1, 1, false, false,
                List.of(), 1, ExplosionParams.DEFAULT_DAMAGE_TYPE, ExplosionLightParams.DEFAULT);
        // 给服务端物理世界注册两个 PAWN 代理并发布快照的时间。
        helper.runAfterDelay(5, () -> ExplosionManager.get(level).detonate(origin, params, 20261229L));
        helper.runAfterDelay(10, () -> {
            try {
                helper.assertTrue(exposed.getHealth() < frontHealth, "墙前目标应在射线撞墙前受击");
                helper.assertTrue(shielded.getHealth() == rearHealth, "关闭破坏时不能穿过掩体伤害墙后目标");
                helper.assertTrue(level.getBlockState(helper.absolutePos(new BlockPos(3, 2, 2))).is(Blocks.OBSIDIAN),
                        "关闭破坏时保留掩体");
            } finally {
                exposed.discard();
                shielded.discard();
            }
            helper.succeed();
        });
    }

    /**
     * 服务端主线程验证整块执行保留含水方块的流体、支撑更新和逐格掉落。
     *
     * @param helper 提供测试世界与多刻断言
     */
    @GameTest(template = "part_foundation", batch = "mmBlastTerrain", timeoutTicks = 60)
    public static void removalPreservesWaterAndDrops(GameTestHelper helper) {
        var level = helper.getLevel();
        var target = new BlockPos(2, 2, 2);
        helper.setBlock(target, Blocks.OAK_PLANKS);
        helper.setBlock(target.above(), Blocks.TORCH);
        helper.setBlock(target.east(), Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true));
        var pos = helper.absolutePos(target);
        var origin = Vec3.atLowerCornerOf(pos.east());
        var params = new ExplosionParams(1000, 500, 0, 2, 2, 40, true, 1, 1, true, false,
                List.of(), 1, ExplosionParams.DEFAULT_DAMAGE_TYPE, ExplosionLightParams.DEFAULT);
        ExplosionManager.get(level).detonate(origin, params, 20261229L);
        helper.runAfterDelay(4, () -> {
            helper.assertTrue(!level.getBlockState(pos).is(Blocks.OAK_PLANKS), "木板应被炸掉");
            helper.assertTrue(level.getFluidState(pos.east()).is(Fluids.WATER)
                    && !level.getBlockState(pos.east()).is(Blocks.OAK_SLAB), "含水台阶应留下水源");
            helper.assertTrue(!level.getBlockState(pos.above()).is(Blocks.TORCH), "失去支撑的火把应脱落");
            var drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(2));
            for (var item : List.of(Items.OAK_PLANKS, Items.OAK_SLAB, Items.TORCH)) {
                int count = drops.stream().map(ItemEntity::getItem).filter(stack -> stack.is(item))
                        .mapToInt(stack -> stack.getCount()).sum();
                helper.assertTrue(count == 1, "每种物品应恰好掉落一个：" + item + "，实际 " + count);
            }
            helper.succeed();
        });
    }
}
