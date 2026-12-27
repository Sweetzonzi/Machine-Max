package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionHandler;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import io.github.sweetzonzi.machine_max.util.terrain.StepHeightField;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionHandler.GroundResponse.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证复合底盘碰到方块立面时高度场接触与固定抬升垫的分派优先级。
 * <p>测试通过 Bullet 实际接触验证平滑面下方和上方的两种几何情形。</p>
 */
@EnabledOnOs(OS.WINDOWS)
class ChassisHeightFieldTest {
    @BeforeAll
    static void loadNative() {
        NativeLibraryLoader.load();
    }

    @ParameterizedTest
    @ValueSource(floats = {0.5f, 1f})
    void bothModesUseTheSameSlopeBelowTheSurface(float step) {
        for (boolean assist : new boolean[]{false, true}) checkContact(step, assist, true);
    }

    @ParameterizedTest
    @ValueSource(floats = {0.5f, 1f})
    void onlyAssistLiftsAgainstTheWallAboveTheSmoothedSurface(float step) {
        for (boolean assist : new boolean[]{false, true}) checkContact(step, assist, false);
    }

    /**
     * 测试线程构建底盘与台阶的真实接触，验证立面处理路径和求解器接触几何。
     *
     * @param step 台阶顶高（米），取半格或整格
     * @param assist 是否启用攀爬辅助
     * @param below 底盘接触点是否位于平滑面下方
     */
    private static void checkContact(float step, boolean assist, boolean below) {
        var field = StepHeightField.atX3(step);
        float y = field.getHeight(3.01f, 3.5f);
        assertTrue(y > 0f && y < step);
        var chassis = new CompoundCollisionShape(2);
        chassis.addChildShape(new BoxCollisionShape(0.8f, 0.1f, 0.5f), new Vector3f(-0.2f, 0.3f, 0));
        chassis.addChildShape(new BoxCollisionShape(0.25f, 0.025f, 0.3f), new Vector3f(0.76f, 0, 0));
        var body = new PhysicsRigidBody(chassis, 20f);
        body.setPhysicsLocation(new Vector3f(2f, y + (below ? -0.035f : 0.09f), 3.5f));
        var slab = new PhysicsRigidBody(new BoxCollisionShape(2f, step / 2, 3f), 0);
        slab.setPhysicsLocation(new Vector3f(5f, step / 2, 3.5f));
        var space = new PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT);
        try {
            int count = space.pairTest(body, slab, e -> {
                boolean partIsA = e.getObjectA() == body;
                var raw = e.getNormalWorldOnB(null);
                if (!partIsA) raw.negateLocal();
                assertTrue(raw.x < -0.99f && e.getDistance1() < 0f, "原始接触应在台阶立面");
                var point = partIsA ? e.getPositionWorldOnA(null) : e.getPositionWorldOnB(null);
                var sample = field.solveContact(point, 0f, point);
                assertEquals(below, sample.penetration() > 0f);
                var response = CollisionHandler.applyGroundContact(e.nativeId(), partIsA, raw, sample, assist, false,
                        point, 0f, body, space.getSolverInfo().contactErp() * 100f);
                var normal = e.getNormalWorldOnB(null);
                if (!partIsA) normal.negateLocal();
                if (below) {
                    assertEquals(HEIGHT_FIELD, response);
                    assertTrue(normal.x < -0.01f && normal.y > 0f, "须保留坡度");
                    assertEquals(sample.normal(), normal);
                    assertEquals(sample.contact(), e.getPositionWorldOnA(null));
                    assertEquals(sample.contact(), e.getPositionWorldOnB(null));
                    assertEquals(-Math.min(sample.penetration(), 0.049f), e.getDistance1(), 1e-6f);
                } else if (assist) {
                    assertEquals(PAD, response);
                    assertEquals(1f, normal.y, 1e-6f);
                    assertEquals(-0.049f, e.getDistance1(), 1e-6f);
                } else {
                    assertEquals(IGNORE, response);
                    assertTrue(e.getDistance1() > 0);
                }
            });
            assertTrue(count > 0);
        } finally {
            space.destroy();
        }
    }
}
