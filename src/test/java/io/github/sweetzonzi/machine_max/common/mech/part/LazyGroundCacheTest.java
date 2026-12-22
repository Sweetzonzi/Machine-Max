package io.github.sweetzonzi.machine_max.common.mech.part;

import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToDoubleFunction;

import static cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField.SurfaceType.HARD;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证非辅助地面零件（{@code ground && !climb_assist}）的单步列缓存去重、
 * 2 槽按需高度场缓存以及与方案 A 倾斜底面的联动判据。
 */
@EnabledOnOs(OS.WINDOWS)
class LazyGroundCacheTest {

    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    private static void fillFlatField(LocalHeightField field, int cx, int cz, float height) {
        field.setOrigin(cx - LazyGroundCache.FIELD_RADIUS, cz - LazyGroundCache.FIELD_RADIUS);
        int size = LazyGroundCache.FIELD_RADIUS * 2 + 1;
        for (int gx = 0; gx < size; gx++) {
            for (int gz = 0; gz < size; gz++) {
                field.setColumn(gx, gz, HARD, height);
            }
        }
        field.smooth();
    }

    @Test
    void deduplicatesSameColumnWithinStepAndSkipsRebuildForNonClimbableWall() {
        var cache = new LazyGroundCache();
        var plane = TerrainGeometry.BottomPlane.flat(0.0f);
        AtomicInteger planeCalls = new AtomicInteger();
        AtomicInteger columnLookups = new AtomicInteger();
        AtomicInteger rebuildCalls = new AtomicInteger();

        // x=3 为地板 (y=-1) + 1 格可爬台阶 (y=0, 顶高 1.0)，x=5 为地板 (y=-1) + 2 格高墙 (y=0,1, 顶高 2.0)。
        ToDoubleFunction<BlockPos> terrain = pos -> {
            columnLookups.incrementAndGet();
            if (pos.getX() == 3) {
                if (pos.getY() == -1) return 0.0;
                return pos.getY() == 0 ? 1.0 : Double.NaN;
            }
            if (pos.getX() == 5) {
                if (pos.getY() == -1) return 0.0;
                return (pos.getY() == 0 || pos.getY() == 1) ? pos.getY() + 1.0 : Double.NaN;
            }
            return Double.NaN;
        };

        // 先撞 2 格高墙多次（模拟 pre + processed + 多流形点）：只扫一次列，且不分配/重建高度场。
        for (int i = 0; i < 4; i++) {
            assertNull(cache.resolveForBlock(10, new BlockPos(5, 1, 0), 1.05f,
                    () -> {
                        planeCalls.incrementAndGet();
                        return plane;
                    },
                    () -> terrain,
                    (f, cx, cz, by) -> {
                        rebuildCalls.incrementAndGet();
                        fillFlatField(f, cx, cz, 2f);
                    }));
        }
        assertEquals(1, planeCalls.get(), "同一步只应计算一次参考底面");
        assertEquals(0, rebuildCalls.get(), "不可爬高墙不应触发高度场重建");
        assertEquals(0, cache.allocatedFieldCount(), "未命中可爬块前不应分配高度场");
        int wallLookups = columnLookups.get();
        assertEquals(3, wallLookups, "高墙列只应检查一次（y=-1/0/1 中直到超限即停）");

        // 同一步再查可爬台阶 3 次：列只扫一次、高度场只建一次且复用。
        LocalHeightField first = null;
        for (int i = 0; i < 3; i++) {
            LocalHeightField resolved = cache.resolveForBlock(10, new BlockPos(3, 0, 0), 1.05f,
                    () -> {
                        planeCalls.incrementAndGet();
                        return plane;
                    },
                    () -> terrain,
                    (f, cx, cz, by) -> {
                        rebuildCalls.incrementAndGet();
                        fillFlatField(f, cx, cz, 1f);
                    });
            assertNotNull(resolved);
            if (first == null) first = resolved;
            else assertSame(first, resolved);
        }
        assertEquals(1, planeCalls.get());
        assertEquals(1, rebuildCalls.get());
        assertEquals(1, cache.allocatedFieldCount());
        assertTrue(first.coversBlock(3, 0, LazyGroundCache.FIELD_MARGIN));
    }

    @Test
    void twoSlotsCoverBothEndsOfLongChassisWithoutThrashing() {
        var cache = new LazyGroundCache();
        var plane = TerrainGeometry.BottomPlane.flat(0.0f);
        AtomicInteger rebuilds = new AtomicInteger();
        ToDoubleFunction<BlockPos> flatGround = pos ->
                (pos.getY() == -1 || pos.getY() == 0) ? pos.getY() + 1.0 : Double.NaN;

        // 模拟 12 m 长底盘前端 (x=12) 与后端 (x=0) 在同一物理步内反复交替触地。
        LocalHeightField rear = null;
        LocalHeightField front = null;
        for (int i = 0; i < 4; i++) {
            LocalHeightField r = cache.resolveForBlock(20, new BlockPos(0, 0, 0), 1.05f,
                    () -> plane, () -> flatGround,
                    (f, cx, cz, by) -> {
                        rebuilds.incrementAndGet();
                        fillFlatField(f, cx, cz, 1f);
                    });
            LocalHeightField f = cache.resolveForBlock(20, new BlockPos(12, 0, 0), 1.05f,
                    () -> plane, () -> flatGround,
                    (field, cx, cz, by) -> {
                        rebuilds.incrementAndGet();
                        fillFlatField(field, cx, cz, 1f);
                    });
            assertNotNull(r);
            assertNotNull(f);
            assertNotSame(r, f);
            if (rear == null) rear = r;
            else assertSame(rear, r);
            if (front == null) front = f;
            else assertSame(front, f);
        }
        assertEquals(2, cache.allocatedFieldCount());
        assertEquals(2, rebuilds.get(), "前后两端各占一槽，不应交替踢掉重建");
        assertTrue(rear.coversBlock(0, 0, 1));
        assertTrue(front.coversBlock(12, 0, 1));
    }

    @Test
    void refreshesHeightFieldWhenBaseYShiftsOrCacheAges() {
        var cache = new LazyGroundCache();
        AtomicInteger rebuilds = new AtomicInteger();
        ToDoubleFunction<BlockPos> ground = pos ->
                (pos.getY() == -1 || pos.getY() == 0) ? pos.getY() + 1.0 : Double.NaN;

        // 首次重建（step=1, baseY=0.0）
        assertNotNull(cache.resolveForBlock(1, new BlockPos(0, 0, 0), 1.25f,
                () -> TerrainGeometry.BottomPlane.flat(0.0f), () -> ground,
                (f, cx, cz, by) -> {
                    rebuilds.incrementAndGet();
                    fillFlatField(f, cx, cz, 1f);
                }));
        assertEquals(1, rebuilds.get());

        // 同位置、baseY 变化 <= 0.75 且步龄 < 100：复用不重建
        assertNotNull(cache.resolveForBlock(50, new BlockPos(0, 0, 0), 1.25f,
                () -> TerrainGeometry.BottomPlane.flat(0.5f), () -> ground,
                (f, cx, cz, by) -> {
                    rebuilds.incrementAndGet();
                    fillFlatField(f, cx, cz, 1f);
                }));
        assertEquals(1, rebuilds.get());

        // baseY 竖直偏移 > 0.75 m：触发刷新（空槽优先分配）
        assertNotNull(cache.resolveForBlock(51, new BlockPos(0, 0, 0), 1.25f,
                () -> TerrainGeometry.BottomPlane.flat(0.9f), () -> ground,
                (f, cx, cz, by) -> {
                    rebuilds.incrementAndGet();
                    fillFlatField(f, cx, cz, 1f);
                }));
        assertEquals(2, rebuilds.get());

        // 步龄达到 100 步：触发刷新
        assertNotNull(cache.resolveForBlock(151, new BlockPos(0, 0, 0), 1.25f,
                () -> TerrainGeometry.BottomPlane.flat(0.9f), () -> ground,
                (f, cx, cz, by) -> {
                    rebuilds.incrementAndGet();
                    fillFlatField(f, cx, cz, 1f);
                }));
        assertEquals(3, rebuilds.get());
    }

    @Test
    void tiltedShortStairsAreClimbableWhileFlatTwoBlockWallIsBlocked() {
        var chassis = new CompoundCollisionShape(1);
        chassis.addChildShape(new BoxCollisionShape(2.5f, 0.5f, 0.9f), Vector3f.ZERO);
        var geometry = new TerrainGeometry(chassis, Map.of());
        var cache = new LazyGroundCache();
        float stepHeight = 1.05f;

        // 1) 平地直撞 2 格高墙（x=5 处 y=0,1 实心，顶高 2.0），车底在 y=0.0
        ToDoubleFunction<BlockPos> wall2 = pos ->
                pos.getX() == 5 && (pos.getY() == 0 || pos.getY() == 1) ? pos.getY() + 1.0 : Double.NaN;
        var flatPlane = geometry.bottomPlane(new Vector3f(2.0f, 0.5f, 0.5f), Quaternion.IDENTITY, id -> true);
        assertNull(cache.resolveForBlock(1, new BlockPos(5, 1, 0), stepHeight,
                () -> flatPlane, () -> wall2,
                (f, cx, cz, by) -> fillFlatField(f, cx, cz, 2f)),
                "平地直撞 2 格垂直高墙必须硬挡，不能进入高度场");

        // 2) 短平台连续阶梯抬头（sinθ = 0.25，前悬在 x=5 处触及 +2 台阶顶高 2.0）
        float pitch = (float) Math.asin(0.25);
        Quaternion tiltedRot = new Quaternion(0, 0, (float) Math.sin(pitch / 2), (float) Math.cos(pitch / 2));
        var tiltedPlane = geometry.bottomPlane(new Vector3f(2.0f, 1.1f, 0.5f), tiltedRot, id -> true);
        LocalHeightField stairField = cache.resolveForBlock(2, new BlockPos(5, 1, 0), stepHeight,
                () -> tiltedPlane, () -> wall2,
                (f, cx, cz, by) -> fillFlatField(f, cx, cz, 2f));
        assertNotNull(stairField, "抬头爬短平台连续阶梯时，前悬处 +2 台阶应进入可爬高度场");

        // 3) 翻车倒扣时即使遇到普通 1 格台阶也立即停用放行
        Quaternion flipped = new Quaternion(0, 0, 1, 0);
        var flippedPlane = geometry.bottomPlane(new Vector3f(2.0f, 1.1f, 0.5f), flipped, id -> true);
        assertNull(cache.resolveForBlock(3, new BlockPos(5, 0, 0), stepHeight,
                () -> flippedPlane, () -> pos -> pos.getY() == 0 ? 1.0 : Double.NaN,
                (f, cx, cz, by) -> fillFlatField(f, cx, cz, 1f)),
                "翻车倒扣必须停用地面放行，退回原始碰撞");
    }
}
