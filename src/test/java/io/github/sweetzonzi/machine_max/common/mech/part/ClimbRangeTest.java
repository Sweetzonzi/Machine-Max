package io.github.sweetzonzi.machine_max.common.mech.part;

import cn.solarmoon.spark_core.physics.terrain.climb.ClimbRange;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClimbRangeTest {
    private static Set<BlockPos> column(float bottom, double top) {
        Set<BlockPos> blocks = new HashSet<>();
        new ClimbRange(bottom, 1.25f).collect(12, -12, pos ->
                pos.getY() < top ? Math.min(top, pos.getY() + 1) : Double.NaN, blocks);
        return blocks;
    }

    @Test
    void fastSmallWheelKeepsTheThirdHalfStep() {
        // 07 半砖第 1163 步。按整格下取整曾把 1.188 m 算成 1.6 m。
        assertEquals(Set.of(new BlockPos(12, 0, -12), new BlockPos(12, 1, -12)),
                column(0.387545f - 0.07525f, 1.5));
    }

    @Test
    void fullStepRejoinsAsSoonAsTheBottomRisesIntoRange() {
        // 07 整格第 1343、1344 步。首步仍超限，不能放行下层，下一步整列可爬。
        assertTrue(column(0.808700f - 0.07525f, 2).isEmpty());
        assertEquals(2, column(0.878845f - 0.07525f, 2).size());
        assertTrue(column(0.749f, 2).isEmpty());
        assertEquals(2, column(0.75f, 2).size());
    }

    @Test
    void searchMarginFindsFloorWithoutChangingTheHeightLimit() {
        for (float bottom : new float[]{-0.00004f, 0, 0.00004f}) {
            assertEquals(Set.of(new BlockPos(12, -1, -12), new BlockPos(12, 0, -12)),
                    column(bottom, 1));
            assertTrue(column(bottom, 1.5).isEmpty());
        }
        assertEquals(2, column(-1.75f, -0.5).size());
    }

    @Test
    void gapStopsTheColumnAndDisabledClimbingAddsNothing() {
        Set<BlockPos> blocks = new HashSet<>();
        new ClimbRange(0, -1).collect(0, 0, pos -> 0, blocks);
        assertTrue(blocks.isEmpty());
        new ClimbRange(0, 2).collect(0, 0,
                pos -> pos.getY() == 0 ? Double.NaN : pos.getY() + 1, blocks);
        assertEquals(Set.of(new BlockPos(0, -1, 0)), blocks);
    }
}
