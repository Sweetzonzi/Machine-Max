package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProjectileBlockArmorGameTest {
    /**
     * 服务端主线程核对完整地层的标定点，以及基岩、空气两个边界。
     *
     * @param helper 已加载方块标签的游戏测试场景
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void projectileResistanceUsesCoverAnchors(GameTestHelper helper) {
        helper.assertTrue(armor(helper, Blocks.AIR) == 0f, "空气不消耗穿深");
        helper.assertTrue(armor(helper, Blocks.DIRT) == 24f, "完整泥土应消耗 24");
        helper.assertTrue(armor(helper, Blocks.STONE) == 40f, "完整石头应消耗 40");
        helper.assertTrue(armor(helper, Blocks.IRON_BLOCK) == 90f, "完整铁块应消耗 90");
        helper.assertTrue(armor(helper, Blocks.BEDROCK) == Float.MAX_VALUE, "基岩应使用有限的挡停哨兵");
        helper.succeed();
    }

    /**
     * 服务端主线程检查常规材料的防护层次，覆盖通用标签、声音及无专用标签的强度推导。
     *
     * @param helper 已加载方块标签的游戏测试场景
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void materialAndGeometryAreIndependent(GameTestHelper helper) {
        helper.assertTrue(ArmorUtil.isProjectileMetal(Blocks.IRON_BARS.defaultBlockState())
                        && ArmorUtil.isProjectileMetal(Blocks.COPPER_BLOCK.defaultBlockState())
                        && !ArmorUtil.isProjectileMetal(Blocks.STONE.defaultBlockState()),
                "投射物的金属判据应涵盖金属薄材和铜块");
        helper.assertTrue(armor(helper, Blocks.IRON_BARS) == armor(helper, Blocks.IRON_BLOCK),
                "铁栏杆的材料抗穿值按实心铁计算，空隙与路径长度交给切片遍历");
        helper.assertTrue(armor(helper, Blocks.GLASS_PANE) == armor(helper, Blocks.GLASS),
                "玻璃板和整块玻璃的单位长度抗穿值应相等");
        helper.assertTrue(armor(helper, Blocks.GLASS) < armor(helper, Blocks.OAK_PLANKS)
                        && armor(helper, Blocks.OAK_PLANKS) < armor(helper, Blocks.OAK_LOG)
                        && armor(helper, Blocks.OAK_LOG) < armor(helper, Blocks.SAND),
                "玻璃、木板、原木和沙堤应逐级增强");
        helper.assertTrue(armor(helper, Blocks.SAND) < armor(helper, Blocks.DIRT)
                        && armor(helper, Blocks.DIRT) < armor(helper, Blocks.GRAVEL),
                "沙、土与砂砾应保留不同的防护强度");
        helper.assertTrue(armor(helper, Blocks.COBBLESTONE) > armor(helper, Blocks.STONE)
                        && armor(helper, Blocks.WHITE_CONCRETE) > armor(helper, Blocks.COBBLESTONE),
                "强度推导和混凝土标签应能区分常用建材");
        helper.assertTrue(armor(helper, Blocks.OBSIDIAN) > armor(helper, Blocks.IRON_BLOCK)
                        && armor(helper, Blocks.ANVIL) <= armor(helper, Blocks.IRON_BLOCK),
                "铁砧的高抗爆性不能使它获得黑曜石的防护水平");
        helper.succeed();
    }

    /**
     * 服务端主线程读取默认状态的单位材料抗穿值。
     *
     * @param helper 当前游戏测试场景
     * @param block 被测方块
     * @return 每格实心材料的抗穿值，单位 mm RHA
     */
    private static float armor(GameTestHelper helper, Block block) {
        return ArmorUtil.getProjectileBlockArmor(helper.getLevel(), block.defaultBlockState(),
                helper.absolutePos(BlockPos.ZERO));
    }
}
