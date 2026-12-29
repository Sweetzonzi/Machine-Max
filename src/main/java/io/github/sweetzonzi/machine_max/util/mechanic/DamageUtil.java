package io.github.sweetzonzi.machine_max.util.mechanic;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 此类中集中收纳了本模组与伤害有关的机理公式，方便管理与调用
 * @author 甜粽子
*/
public class DamageUtil {
    /**
     * 计算实体投射物对护盾的伤害
     * @param pDamage 投射物伤害
     * @param pMultiplier 护盾伤害倍率
     * @param pPenetrationIndex 护盾穿透系数
     * @return 对护盾造成的实际伤害
     */
    public static double BulletDamage2Shield(float pDamage, float pMultiplier, float pPenetrationIndex){
        return pDamage*pMultiplier*(1F-pPenetrationIndex);
    }
    /**
     * 计算实体投射物对生命值的伤害
     * @param pDamage 投射物伤害
     * @return 对生命值造成的实际伤害
     */
    public static double BulletDamage2Health(float pDamage){
        return pDamage;
    }

    /**
     * 在调用方的世界视图上计算方块耐久。碰撞形状可随坐标或邻居变化，每次只取当前形状一次。
     *
     * @param level 硬度及形状查询使用的世界视图
     * @param blockState 目标方块状态
     * @param blockPos 目标位置
     * @return 乘入包围盒体积因子的耐久值。不可破坏、无碰撞或数值无效时返回零
     */
    public static float getMaxBlockDurability(BlockGetter level, BlockState blockState, BlockPos blockPos) {
        float hardness = blockState.getDestroySpeed(level, blockPos);
        // 不可破坏（硬度<0）与非法硬度没有耐久上限；调用方据此不判碎
        if (!Float.isFinite(hardness) || hardness < 0f) return 0f;
        // 空碰撞形状不提供接触面，不能当作可破坏目标
        VoxelShape shape = blockState.getCollisionShape(level, blockPos);
        if (shape.isEmpty()) return 0f;
        float blockDurability;
        //软质吸能地面方块更不易被破坏，特殊处理沙土雪等软质地面方块的耐久度
        if (blockState.is(BlockTags.DIRT) || blockState.is(BlockTags.SNOW) || blockState.is(BlockTags.SAND)) {
            blockDurability = 200 * (0.01f + hardness);
        } else if (blockState.is(BlockTags.WOOL) || blockState.is(BlockTags.WOOL_CARPETS)) {//吸能材料超高耐久度
            blockDurability = 200 * (0.01f + hardness);
        } else if (blockState.is(BlockTags.LEAVES)) {//脆弱
            blockDurability = 10 * (0.01f + hardness);
        } else if (blockState.isStickyBlock()) {
            blockDurability = 1000f;
        } else {//一般方块
            blockDurability = 100 * (0.01f + hardness);
        }
        // 原版共享满立方体的体积因子恰为 1。其他形状按 bounds() 同样的轴边界和乘法顺序计算。
        if (shape != Shapes.block()) {
            double x = shape.max(Direction.Axis.X) - shape.min(Direction.Axis.X);
            double y = shape.max(Direction.Axis.Y) - shape.min(Direction.Axis.Y);
            double z = shape.max(Direction.Axis.Z) - shape.min(Direction.Axis.Z);
            blockDurability *= (float) (0.25f + 0.75f * x * y * z);
        }
        return Float.isFinite(blockDurability) && blockDurability > 0f ? blockDurability : 0f;
    }
}
