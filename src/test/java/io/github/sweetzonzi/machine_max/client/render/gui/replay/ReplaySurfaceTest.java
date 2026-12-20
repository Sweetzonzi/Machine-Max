package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.animation.model.origin.OUVUnion;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 只使用真实 Spark 模型数据，测试快照生成时的骨骼筛选，无需启动图形设备。 */
class ReplaySurfaceTest {
    /**
     * 单测线程创建只含指定立方体的根骨骼。
     *
     * @param name 骨骼名
     * @param cubes 各个立方体的 UV 定义
     * @return 供回放采集的静态骨骼
     */
    private static OBone bone(String name, OUVUnion... cubes) {
        var geometry = java.util.Arrays.stream(cubes)
                .map(uv -> new OCube(Vec3.ZERO, new Vec3(1, 1, 1), Vec3.ZERO, Vec3.ZERO, 0, uv, false, 16, 16))
                .toList();
        return new OBone(name, null, Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(), geometry, null);
    }

    /** 2S38 的车体、十六个轮体、炮塔和八块侧裙都能进入同一辆车的外观快照。 */
    @Test
    void detailedVehicleKeepsGunAndBothSkirts() {
        // 按刚体合计可见立方体数，每个刚体取单根骨骼作为最大需求。
        var sizes = IntArrayList.of(792, 77, 97, 65, 65, 65, 65, 65, 65,
                77, 97, 65, 65, 65, 65, 65, 65, 215, 29, 16, 53, 35, 26, 25, 53, 35, 28, 34);
        assertEquals(2469, sizes.intStream().sum());
        for (int modules : List.of(0, 64, ReplayTarget.MAX_CUBES - 2469)) {
            int limit = ReplayTarget.shellLimit(sizes, modules);
            assertTrue(limit >= 792);
        }
    }

    /** 大骨骼共享剩余配额，车轮、炮管和侧裙的位置顺序不影响结果。 */
    @Test
    void overflowSharesBudgetAcrossBonesAndReservesModules() {
        int first = ReplayTarget.shellLimit(IntArrayList.of(5500, 3000, 29, 53, 35), 5000);
        int last = ReplayTarget.shellLimit(IntArrayList.of(29, 53, 35, 3000, 5500), ReplayTarget.MAX_MODULE_CUBES);
        assertEquals(first, last);
        assertEquals((ReplayTarget.MAX_CUBES - ReplayTarget.MAX_MODULE_CUBES - 29 - 53 - 35) / 2, first);
        assertTrue(first >= 53);
    }

    /** 同根骨骼只能留一块时，排在细节后面的长炮管优先。原始模型的立方体次序保持不变。 */
    @Test
    void overflowKeepsLargeVisibleGeometryWithoutMutatingModel() {
        var uv = new OUVUnion(Vec2.ZERO, null);
        var detail = new OCube(Vec3.ZERO, new Vec3(1, 1, 1), Vec3.ZERO, Vec3.ZERO, 0, uv, false, 16, 16);
        var barrel = new OCube(Vec3.ZERO, new Vec3(1, 1, 48), Vec3.ZERO, Vec3.ZERO, 0, uv, false, 16, 16);
        var bone = new OBone("gun", null, Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(), List.of(detail, barrel), null);
        var surface = ReplayTarget.Surface.bake(bone, new Matrix4f(), false, null, 1);
        assertNotNull(surface);
        assertEquals(1, surface.cubeCount);
        float length = 0;
        for (int i = 2; i < surface.vertices.length; i += 3) length = Math.max(length, Math.abs(surface.vertices[i]));
        assertEquals(48f, length);
        assertSame(detail, bone.getCubes().getFirst());
    }

    /** 轮体正常保留，独立轮碰撞箱即使有贴图也必须排除。 */
    @Test
    void wheelVisualDoesNotIncludeItsUnboundHitBox() {
        var model = new Matrix4f();
        var visible = new OUVUnion(Vec2.ZERO, null);
        var empty = new OUVUnion(null, Map.of());
        var wheel = ReplayTarget.Surface.bake(bone("MM_left_road_1", visible), model, false, null, 1);
        assertNotNull(wheel);
        assertNull(wheel.module);
        assertEquals(6 * 4 * 3, wheel.vertices.length);
        for (var uv : List.of(visible, empty)) {
            var collider = bone("MM_Hit_left_road_1", uv);
            assertNull(ReplayTarget.Surface.bake(collider, model, true, null, 1));
        }
    }

    /** 无 UV 的子系统碰撞箱仅在有显色轨道的内构层出现。 */
    @Test
    void onlyBoundModulesCanForceMissingFaces() {
        var engine = bone("MM_Engine", new OUVUnion(null, Map.of()));
        var damage = new ReplayDamage("engine");
        var model = new Matrix4f();
        assertNull(ReplayTarget.Surface.bake(engine, model, true, null, 1));
        assertNull(ReplayTarget.Surface.bake(engine, model, false, null, 1));
        var surface = ReplayTarget.Surface.bake(engine, model, true, damage, 1);
        assertNotNull(surface);
        assertSame(damage, surface.module);
        assertEquals(6 * 4 * 3, surface.vertices.length);
    }

    /** 首个空块不占用可见预算，单个含 UV 的面不产生占位顶点。 */
    @Test
    void missingFacesDoNotChangeBoundsOrConsumeBudget() {
        var face = new OUVUnion.FaceUV(Vec2.ZERO, new Vec2(2, 3));
        var plate = bone("plate", new OUVUnion(null, Map.of()), new OUVUnion(null, Map.of(Direction.UP, face)));
        var surface = ReplayTarget.Surface.bake(plate, new Matrix4f(), false, null, 1);
        assertNotNull(surface);
        assertEquals(1, surface.cubeCount);
        assertEquals(4 * 3, surface.vertices.length);
    }
}
