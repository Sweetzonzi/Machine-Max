package io.github.sweetzonzi.machine_max.util.terrain;

import com.jme3.math.Vector3f;
import org.junit.jupiter.api.Test;

import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField;

import static cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField.SurfaceType.*;
import static org.junit.jupiter.api.Assertions.*;

class LocalHeightFieldTest {
    /**
     * 在同一实例交替采样台阶、平地和空列。两种材质的平滑结果应只取决于本轮采样。
     */
    @Test
    void rebuildsAcrossSurfacesWithoutCarryingOverHeights() {
        var field = new LocalHeightField(3);
        for (var type : new LocalHeightField.SurfaceType[]{HARD, SOFT}) {
            sample(field, type, -2f, -1f);
            float edge = field.getHeight(3.5f, 3.5f);
            assertTrue(edge > -2f && edge < -1f);
            assertEquals(-2f, field.getHeight(2.5f, 3.5f));

            sample(field, type, 8.5f, 8.5f);
            assertEquals(8.5f, field.getHeight(3.5f, 3.5f));
            assertEquals(0f, Vector3f.UNIT_Y.distance(field.getNormal(3.5f, 3.5f)));

            sample(field, NONE, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
            assertEquals(Float.NEGATIVE_INFINITY, field.getHeight(3.5f, 3.5f));
        }
    }

    @Test
    void outOfBoundsQueriesReturnNegativeInfinityInsteadOfExtrapolating() {
        var field = new LocalHeightField(1);
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                field.setColumn(x, z, HARD, 2f * x + 1f);
            }
        }
        assertEquals(1f, field.getHeight(0.5, 0.5), 1.0e-6f);
        assertEquals(5f, field.getHeight(2.5, 2.5), 1.0e-6f);
        assertEquals(Float.NEGATIVE_INFINITY, field.getHeight(-2.0, 1.5));
        assertEquals(Float.NEGATIVE_INFINITY, field.getHeight(6.0, 1.5));
    }

    /**
     * 测试线程填充半径为三格的高度场并执行平滑。
     *
     * @param field 本次测试复用的高度场
     * @param type 全部采样列的表面材质
     * @param left 左侧三列的高度，单位为米，空列为负无穷
     * @param right 右侧四列的高度，单位为米，空列为负无穷
     */
    private static void sample(LocalHeightField field, LocalHeightField.SurfaceType type, float left, float right) {
        for (int x = 0; x < 7; x++) {
            for (int z = 0; z < 7; z++) {
                field.setColumn(x, z, type, x < 3 ? left : right);
            }
        }
        field.smooth();
    }
}
