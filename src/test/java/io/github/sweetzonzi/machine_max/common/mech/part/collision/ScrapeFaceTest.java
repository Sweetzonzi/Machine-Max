package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScrapeFaceTest {
    /**
     * 横滑距离大于带宽时，接地带中部必须随前后缘一并扫过。行进方向过零时相同的轮位生成同一轮廓。
     */
    @Test
    void slidingBeltKeepsItsInteriorWhenFrontSwaps() {
        var first = ScrapeFace.belt(-.5, 3, -.5, -3, 0, 1, .5f);
        var next = ScrapeFace.belt(1.5, -3, 1.5, 3, 0, -1, .5f);
        assertEquals(first, ScrapeFace.belt(-.5, -3, -.5, 3, 0, -1, .5f));
        assertTrue(first.translated(next));
        assertEquals(.5f, first.width(Vector3f.UNIT_Z));
        var swept = first.sweep(next);
        for (int z = -3; z < 3; z++) {
            var middle = new BlockPos(0, 0, z);
            assertFalse(first.covers(middle));
            assertFalse(next.covers(middle));
            assertTrue(swept.covers(middle));
            assertFalse(swept.covers(new BlockPos(2, 0, z)));
        }
    }

    /**
     * 单轮接地时按带轴方向保留有限的接触长度，不能延伸到未承载的相邻轮位。
     */
    @Test
    void singleRollerOnlyCutsItsLocalPatch() {
        var pad = ScrapeFace.belt(.5, .5, .5, .5, 1, 0, .625f);
        assertEquals(.625f, pad.width(Vector3f.UNIT_X));
        assertEquals(RutTrail.FOOTPRINT, pad.width(Vector3f.UNIT_Z), 1. / 256);
        assertTrue(pad.covers(BlockPos.ZERO));
        assertFalse(pad.covers(BlockPos.ZERO.east()));
        assertFalse(pad.covers(BlockPos.ZERO.west()));
    }

    /**
     * 测试线程构造沿坐标轴放置的落地矩形。
     * @param x 西边界，世界坐标 m
     * @param z 北边界，世界坐标 m
     * @param w X 向跨度，单位 m
     * @param h Z 向跨度，单位 m
     * @return 按物理网格精度量化的接触面
     */
    private static ScrapeFace box(double x, double z, double w, double h) {
        return ScrapeFace.of(List.of(new Vec2(x, z), new Vec2(x + w, z),
                        new Vec2(x + w, z + h), new Vec2(x, z + h))
                .stream().map(v -> v.mul(ContactPatchMesh.UNITS_PER_METER)).toList());
    }

    /**
     * 两条支脚在负坐标平行扫过多格。轨迹必须各自连续，夹在中间和仅共边的格子保持完整。
     */
    @Test
    void parallelFeetLeaveAnOpenChannel() {
        var left = box(-2, -3, 1, .5).sweep(box(-2, .5, 1, .5));
        var right = box(0, -3, 1, .5).sweep(box(0, .5, 1, .5));
        for (int z = -3; z <= 0; z++) {
            assertTrue(left.covers(new BlockPos(-2, 0, z)));
            assertTrue(right.covers(new BlockPos(0, 0, z)));
            assertFalse(left.covers(new BlockPos(-1, 0, z)));
            assertFalse(right.covers(new BlockPos(-1, 0, z)));
        }
        assertFalse(right.covers(new BlockPos(0, 0, 1)));
    }

    /**
     * 世界边界附近仍按微体素精度保留角点。斜扫的包围盒空角和仅触顶点的格子不占用切削预算。
     */
    @Test
    void diagonalSweepClipsEmptyCornersAtWorldScale() {
        int x = -29_999_900, z = 29_999_900;
        var a = box(x, z, 1, 1);
        var b = box(x + 3, z + 3, 1, 1);
        var diagonal = a.sweep(b);
        assertTrue(a.translated(b));
        assertTrue(diagonal.covers(new BlockPos(x + 1, -1, z + 2)));
        assertFalse(diagonal.covers(new BlockPos(x, -1, z + 2)));
        assertFalse(diagonal.covers(new BlockPos(x, -1, z + 3)));
        var partial = box(x + 1. / 256, z, .5, 1);
        assertEquals(new Vec3(x + 1. / 256, -1. / 16, z), partial.vertices(-1).getFirst());
    }

    /**
     * 长方底面绕中心转动时要保留两端角点，不能按同向平移折叠。耗功按运动方向的横向宽度分摊。
     */
    @Test
    void rotationChangesFootprintAndWorkDensity() {
        var a = box(-1, -.5, 2, 1);
        var b = box(-.5, -1, 1, 2);
        assertFalse(a.translated(b));
        var sweep = a.sweep(b).vertices(0);
        assertTrue(sweep.containsAll(a.vertices(0)));
        assertTrue(sweep.containsAll(b.vertices(0)));
        float narrow = a.width(Vector3f.UNIT_X), wide = b.width(Vector3f.UNIT_X);
        assertEquals(1f, narrow);
        assertEquals(2f, wide);
        assertEquals(a.width(Vector3f.UNIT_Z), wide);
        assertEquals(1, new RutTrail(wide, false).advance(0, 180, 3, narrow));
        assertEquals(0, new RutTrail(narrow, false).advance(0, 180, 3, wide));
    }
}
