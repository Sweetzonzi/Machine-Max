package io.github.sweetzonzi.machine_max.common.entity;

import com.jme3.math.FastMath;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class SeatedPassengerBoundsTest {
    private static final double EPS = 1.0e-5;
    private static final Vec3 PLAYER_ATTACHMENT = new Vec3(0.0, 0.6, 0.0);

    @Test
    void defaultPlayerBoxCoversFullSeatedBodyIncludingHead() {
        Transform seat = new Transform(new Vector3f(10f, 20f, 30f), Quaternion.IDENTITY);
        AABB box = SeatedPassengerBounds.computeWorldBox(seat, 0.6f, 1.8f, PLAYER_ATTACHMENT, new Vec3(1, 1, 1));
        assertNotNull(box);
        assertEquals(9.7, box.minX, EPS);
        assertEquals(20.0, box.minY, EPS);
        assertEquals(29.7, box.minZ, EPS);
        assertEquals(10.3, box.maxX, EPS);
        assertEquals(21.2, box.maxY, EPS);
        assertEquals(30.3, box.maxZ, EPS);
    }

    @Test
    void keepsFullHeightForTallSmallNegativeOffsetAndAttributeScaledEntities() {
        Transform seat = new Transform(new Vector3f(0f, 0f, 0f), Quaternion.IDENTITY);

        // 铁傀儡（1.4 × 2.7，无骑乘下偏）：完全保留 2.7m 高度，不压缩
        AABB golem = SeatedPassengerBounds.computeWorldBox(seat, 1.4f, 2.7f, Vec3.ZERO, new Vec3(1, 1, 1));
        assertNotNull(golem);
        assertEquals(1.4, golem.getXsize(), EPS);
        assertEquals(2.7, golem.getYsize(), EPS);
        assertEquals(1.4, golem.getZsize(), EPS);
        assertEquals(0.0, golem.minY, EPS);
        assertEquals(2.7, golem.maxY, EPS);

        // 小生物（0.8 × 0.5，无骑乘下偏）：保持原高不放大
        AABB small = SeatedPassengerBounds.computeWorldBox(seat, 0.8f, 0.5f, Vec3.ZERO, new Vec3(1, 1, 1));
        assertNotNull(small);
        assertEquals(0.8, small.getXsize(), EPS);
        assertEquals(0.5, small.getYsize(), EPS);
        assertEquals(0.8, small.getZsize(), EPS);
        assertEquals(0.0, small.minY, EPS);
        assertEquals(0.5, small.maxY, EPS);

        // 负骑乘下偏（如悦灵 Allay 0.35 × 0.6，vy = -0.04）：不裁切高度，底面跟随渲染上移 0.04
        AABB allay = SeatedPassengerBounds.computeWorldBox(seat, 0.35f, 0.6f, new Vec3(0, -0.04, 0), new Vec3(1, 1, 1));
        assertNotNull(allay);
        assertEquals(0.35, allay.getXsize(), EPS);
        assertEquals(0.6, allay.getYsize(), EPS);
        assertEquals(0.04, allay.minY, EPS);
        assertEquals(0.64, allay.maxY, EPS);

        // 原版 Attributes.SCALE = 2.0 玩家（1.2 × 3.6，vy = 1.2）：高度为 2.4，不截断
        AABB giantPlayer = SeatedPassengerBounds.computeWorldBox(seat, 1.2f, 3.6f, new Vec3(0, 1.2, 0), new Vec3(1, 1, 1));
        assertNotNull(giantPlayer);
        assertEquals(1.2, giantPlayer.getXsize(), EPS);
        assertEquals(2.4, giantPlayer.getYsize(), EPS);
        assertEquals(0.0, giantPlayer.minY, EPS);
        assertEquals(2.4, giantPlayer.maxY, EPS);
    }

    @Test
    void appliesPassengerScaleAroundRenderPivotAndFallsBackOnInvalidScale() {
        Transform seat = new Transform(new Vector3f(1f, 2f, 3f), Quaternion.IDENTITY);

        // 玩家 pivot = seat.y - 0.6 + 0.5 = 1.9；yLocal=[0.1, 1.3] * 0.5 -> [0.05, 0.65] -> world [1.95, 2.55]
        AABB scaledPlayer = SeatedPassengerBounds.computeWorldBox(seat, 0.6f, 1.8f, PLAYER_ATTACHMENT, new Vec3(0.5, 0.5, 0.5));
        assertNotNull(scaledPlayer);
        assertEquals(0.3, scaledPlayer.getXsize(), EPS);
        assertEquals(0.6, scaledPlayer.getYsize(), EPS);
        assertEquals(0.3, scaledPlayer.getZsize(), EPS);
        assertEquals(1.95, scaledPlayer.minY, EPS);
        assertEquals(2.55, scaledPlayer.maxY, EPS);

        // 铁傀儡 pivot = seat.y + 0.5；yLocal=[-0.5, 2.2] * 0.5 -> [-0.25, 1.10] -> world [0.25, 1.60]
        Transform origin = new Transform(Vector3f.ZERO, Quaternion.IDENTITY);
        AABB scaledGolem = SeatedPassengerBounds.computeWorldBox(origin, 1.4f, 2.7f, Vec3.ZERO, new Vec3(1, 0.5, 1));
        assertNotNull(scaledGolem);
        assertEquals(1.4, scaledGolem.getXsize(), EPS);
        assertEquals(1.35, scaledGolem.getYsize(), EPS);
        assertEquals(0.25, scaledGolem.minY, EPS);
        assertEquals(1.60, scaledGolem.maxY, EPS);

        AABB fallback = SeatedPassengerBounds.computeWorldBox(seat, 0.6f, 1.8f, PLAYER_ATTACHMENT, new Vec3(0.0, Double.NaN, -1.0));
        assertNotNull(fallback);
        assertEquals(0.6, fallback.getXsize(), EPS);
        assertEquals(1.2, fallback.getYsize(), EPS);
        assertEquals(0.6, fallback.getZsize(), EPS);
    }

    @Test
    void computesWorldEnclosingAabbForRotatedSeatsAroundRenderPivot() {
        // 绕 X 轴旋转 +90°：局部 +Y -> 世界 +Z；玩家 pivot = (2, 2.9, 4)，localCenterY = 0.7，hy = 0.6
        Quaternion rotX90 = new Quaternion().fromAngleNormalAxis(FastMath.HALF_PI, Vector3f.UNIT_X);
        Transform seat90 = new Transform(new Vector3f(2f, 3f, 4f), rotX90);
        AABB box90 = SeatedPassengerBounds.computeWorldBox(seat90, 0.6f, 1.8f, PLAYER_ATTACHMENT, new Vec3(1, 1, 1));
        assertNotNull(box90);
        Vec3 center90 = box90.getCenter();
        assertEquals(2.0, center90.x, EPS);
        assertEquals(2.9, center90.y, EPS);
        assertEquals(4.7, center90.z, EPS);
        assertEquals(0.6, box90.getXsize(), EPS);
        assertEquals(0.6, box90.getYsize(), EPS);
        assertEquals(1.2, box90.getZsize(), EPS);

        // 绕 Z 轴旋转 45°：验证旋转矩阵绝对值求和半尺寸（hx=0.3, hy=0.6, hz=0.3）
        Quaternion rotZ45 = new Quaternion().fromAngleNormalAxis(FastMath.QUARTER_PI, Vector3f.UNIT_Z);
        Transform seat45 = new Transform(new Vector3f(0f, 0f, 0f), rotZ45);
        AABB box45 = SeatedPassengerBounds.computeWorldBox(seat45, 0.6f, 1.8f, PLAYER_ATTACHMENT, new Vec3(1, 1, 1));
        assertNotNull(box45);
        double expectedHalfXY = Math.cos(Math.PI / 4.0) * (0.3 + 0.6);
        assertEquals(expectedHalfXY * 2.0, box45.getXsize(), EPS);
        assertEquals(expectedHalfXY * 2.0, box45.getYsize(), EPS);
        assertEquals(0.6, box45.getZsize(), EPS);
    }

    @Test
    void returnsNullForInvalidInputs() {
        Transform valid = new Transform(new Vector3f(0f, 0f, 0f), Quaternion.IDENTITY);
        assertNull(SeatedPassengerBounds.computeWorldBox(null, 0.6f, 1.8f, PLAYER_ATTACHMENT, new Vec3(1, 1, 1)));
        assertNull(SeatedPassengerBounds.computeWorldBox(
                new Transform(new Vector3f(Float.NaN, 0f, 0f), Quaternion.IDENTITY), 0.6f, 1.8f, PLAYER_ATTACHMENT, null));
        assertNull(SeatedPassengerBounds.computeWorldBox(
                new Transform(new Vector3f(0f, Float.POSITIVE_INFINITY, 0f), Quaternion.IDENTITY), 0.6f, 1.8f, PLAYER_ATTACHMENT, null));
        assertNull(SeatedPassengerBounds.computeWorldBox(
                new Transform(new Vector3f(0f, 0f, 0f), new Quaternion(0f, 0f, 0f, 0f)), 0.6f, 1.8f, PLAYER_ATTACHMENT, null));
        assertNull(SeatedPassengerBounds.computeWorldBox(valid, 0.6f, 1.8f, new Vec3(Double.NaN, 0, 0), null));
        assertNull(SeatedPassengerBounds.computeWorldBox(valid, 0f, 1.8f, PLAYER_ATTACHMENT, null));
        assertNull(SeatedPassengerBounds.computeWorldBox(valid, 0.6f, -1f, PLAYER_ATTACHMENT, null));
        assertNull(SeatedPassengerBounds.computeOcclusionTargetPoint(null, 1.8f, PLAYER_ATTACHMENT, null));
        assertNull(SeatedPassengerBounds.computeOcclusionTargetPoint(
                new Transform(new Vector3f(0f, 0f, 0f), new Quaternion(Float.NaN, 0f, 0f, 1f)), 1.8f, PLAYER_ATTACHMENT, null));
        assertNull(SeatedPassengerBounds.computeOcclusionTargetPoint(valid, 1.8f, new Vec3(0, Double.POSITIVE_INFINITY, 0), null));
        assertNull(SeatedPassengerBounds.computeOcclusionTargetPoint(valid, 0f, PLAYER_ATTACHMENT, null));
    }

    @Test
    void occlusionTargetPointFollowsSeatTranslationRotationPivotAndScale() {
        // 玩家：y0=0.6, targetY=0.6+1.2*0.85=1.62（对齐原版眼高）, localY=(1.62-0.5)*sy=1.12*sy
        Transform rest = new Transform(new Vector3f(5f, 10f, -3f), Quaternion.IDENTITY);
        Vec3 pt = SeatedPassengerBounds.computeOcclusionTargetPoint(rest, 1.8f, PLAYER_ATTACHMENT, new Vec3(1, 1, 1));
        assertNotNull(pt);
        assertEquals(5.0, pt.x, EPS);
        assertEquals(11.02, pt.y, EPS);
        assertEquals(-3.0, pt.z, EPS);

        Transform lifted = new Transform(new Vector3f(5f, 11.2f, -3f), Quaternion.IDENTITY);
        Vec3 ptLifted = SeatedPassengerBounds.computeOcclusionTargetPoint(lifted, 1.8f, PLAYER_ATTACHMENT, new Vec3(1, 0.5, 1));
        assertNotNull(ptLifted);
        assertEquals(5.0, ptLifted.x, EPS);
        assertEquals(11.1 + 1.12 * 0.5, ptLifted.y, EPS);
        assertEquals(-3.0, ptLifted.z, EPS);

        Quaternion rotX90 = new Quaternion().fromAngleNormalAxis(FastMath.HALF_PI, Vector3f.UNIT_X);
        Transform tilted = new Transform(new Vector3f(1f, 2f, 3f), rotX90);
        Vec3 ptTilted = SeatedPassengerBounds.computeOcclusionTargetPoint(tilted, 1.8f, PLAYER_ATTACHMENT, new Vec3(1, 1, 1));
        assertNotNull(ptTilted);
        assertEquals(1.0, ptTilted.x, EPS);
        assertEquals(1.9, ptTilted.y, EPS);
        assertEquals(3.0 + 1.12, ptTilted.z, EPS);

        // 铁傀儡：y0=0, targetY=2.7*0.85=2.295
        Vec3 golemPt = SeatedPassengerBounds.computeOcclusionTargetPoint(
                new Transform(Vector3f.ZERO, Quaternion.IDENTITY), 2.7f, Vec3.ZERO, new Vec3(1, 1, 1));
        assertNotNull(golemPt);
        assertEquals(0.0, golemPt.x, EPS);
        assertEquals(2.295, golemPt.y, EPS);
        assertEquals(0.0, golemPt.z, EPS);
    }
}
