package io.github.sweetzonzi.machine_max.mixin;

import cn.solarmoon.spark_core.api.SparkLevel;
import io.github.sweetzonzi.machine_max.common.registry.MMTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/** 保持接地采样的材质与世界一致。微体素压纹本身不改变方块状态。 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelRutMixin {
    /**
     * 服务端主线程处理完整方块之间的地表替换。Spark-Core 2.1.1 在两侧碰撞都占满一格时跳过快照刷新，
     * 会使承载点长期携带错误的预期材质。只标记已缓存区段，交给 Spark 在步进前按区段去重。
     *
     * @param pos 发生状态变化的方块
     * @param before 写入前的状态
     * @param after 写入后的状态
     * @param ci 注入回调
     */
    @Inject(method = "onBlockStateChange", at = @At("HEAD"))
    private void machineMax$refreshRutMaterial(BlockPos pos, BlockState before, BlockState after, CallbackInfo ci) {
        if (before == after || !(before.is(MMTags.RUTTABLE) || after.is(MMTags.RUTTABLE))) return;
        ServerLevel level = (ServerLevel) (Object) this;
        if (!level.getServer().isSameThread()
                || !before.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                || !after.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) return;
        var physics = SparkLevel.getPhysicsLevelOrNull(level);
        if (physics == null) return;
        var terrain = physics.getTerrainManager();
        if (terrain != null && terrain.getSectionForBlockPos(pos) != null) {
            terrain.markDirtySections(Set.of(SectionPos.of(pos)));
        }
    }
}
