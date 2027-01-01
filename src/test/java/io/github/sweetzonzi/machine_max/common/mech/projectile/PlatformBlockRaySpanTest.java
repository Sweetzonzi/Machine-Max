package io.github.sweetzonzi.machine_max.common.mech.projectile;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 校验移动平台投射物穿透用的局部方块碰撞盒求交与进出面法线。
 */
class PlatformBlockRaySpanTest {

    private static final List<AABB> FULL_BLOCK = List.of(new AABB(0, 0, 0, 1, 1, 1));
    private static final List<AABB> LOWER_SLAB = List.of(new AABB(0, 0, 0, 1, 0.5, 1));

    @Test
    void fullBlockAxisAlignedSpanAndNormals() {
        Vec3 start = new Vec3(-1.0, 0.5, 0.5);
        Vec3 delta = new Vec3(4.0, 0.0, 0.0);
        var span = ProjectilePath.rayBlockSpan(start, delta, BlockPos.ZERO, FULL_BLOCK);
        assertNotNull(span);
        assertEquals(0.25, span.tEnter(), 1e-9);
        assertEquals(0.50, span.tExit(), 1e-9);
        assertEquals(new Vec3(-1.0, 0.0, 0.0), span.enterNormal());
        assertEquals(new Vec3(1.0, 0.0, 0.0), span.exitNormal());
    }

    @Test
    void lowerSlabMissesUpperHalfAndClipsLowerHalf() {
        Vec3 upperStart = new Vec3(-1.0, 0.75, 0.5);
        Vec3 delta = new Vec3(3.0, 0.0, 0.0);
        assertNull(ProjectilePath.rayBlockSpan(upperStart, delta, BlockPos.ZERO, LOWER_SLAB));

        Vec3 lowerStart = new Vec3(-1.0, 0.25, 0.5);
        var span = ProjectilePath.rayBlockSpan(lowerStart, delta, BlockPos.ZERO, LOWER_SLAB);
        assertNotNull(span);
        assertEquals(1.0 / 3.0, span.tEnter(), 1e-9);
        assertEquals(2.0 / 3.0, span.tExit(), 1e-9);
    }

    @Test
    void startingInsideBlockProducesZeroEntryAndExactExit() {
        Vec3 start = new Vec3(2.25, 3.5, 4.5);
        Vec3 delta = new Vec3(2.0, 0.0, 0.0);
        var span = ProjectilePath.rayBlockSpan(start, delta, new BlockPos(2, 3, 4), FULL_BLOCK);
        assertNotNull(span);
        assertEquals(0.0, span.tEnter(), 1e-9);
        assertEquals(0.375, span.tExit(), 1e-9);
        assertEquals(0.0, span.enterNormal().distanceTo(new Vec3(-1.0, 0.0, 0.0)), 1e-9);
        assertEquals(0.0, span.exitNormal().distanceTo(new Vec3(1.0, 0.0, 0.0)), 1e-9);
    }

    @Test
    void stairMultiBoxSkipsOpenCornerAndUnionsSolidBoxes() {
        List<AABB> stair = List.of(
                new AABB(0, 0, 0, 1, 0.5, 1),
                new AABB(0.5, 0.5, 0, 1, 1, 1)
        );
        // 仅穿过空缺左上角（x in [0, 0.5), y in [0.5, 1)）
        Vec3 missStart = new Vec3(0.25, 0.75, -1.0);
        Vec3 zDelta = new Vec3(0.0, 0.0, 3.0);
        assertNull(ProjectilePath.rayBlockSpan(missStart, zDelta, BlockPos.ZERO, stair));

        // 从左向右斜穿两段实体
        Vec3 hitStart = new Vec3(-1.0, 0.75, 0.5);
        Vec3 xDelta = new Vec3(3.0, 0.0, 0.0);
        var span = ProjectilePath.rayBlockSpan(hitStart, xDelta, BlockPos.ZERO, stair);
        assertNotNull(span);
        assertEquals(0.5, span.tEnter(), 1e-9);
        assertEquals(2.0 / 3.0, span.tExit(), 1e-9);
    }
}
