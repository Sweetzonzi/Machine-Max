package io.github.sweetzonzi.machine_max.common.mech.ray;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 校验地形/移动平台射线封装的端点容差、非法输入保护与 {@link RayHitResolver} 合并排序。
 */
class PlatformRayHitTest {

    @Test
    void blockFromHitResultAppliesEndpointToleranceOnlyWhenRequested() {
        Vec3 from = new Vec3(0.0, 10.0, 0.0);
        Vec3 to = new Vec3(0.0, 0.0, 0.0);
        double lengthSqr = from.distanceToSqr(to);

        BlockHitResult atEnd = new BlockHitResult(to, Direction.UP, BlockPos.ZERO, false);
        assertNull(BlockRayHit.fromHitResult(atEnd, from, lengthSqr, true));
        BlockRayHit kept = BlockRayHit.fromHitResult(atEnd, from, lengthSqr, false);
        assertNotNull(kept);
        assertEquals(1.0, kept.fraction(), 1e-9);
        assertEquals(to, kept.point());

        Vec3 mid = new Vec3(0.0, 4.0, 0.0);
        BlockHitResult atMid = new BlockHitResult(mid, Direction.UP, new BlockPos(0, 4, 0), false);
        BlockRayHit midHit = BlockRayHit.fromHitResult(atMid, from, lengthSqr, true);
        assertNotNull(midHit);
        assertEquals(0.6, midHit.fraction(), 1e-9);
        assertEquals(new Vec3(0.0, 1.0, 0.0), midHit.normal());
    }

    @Test
    void platformRayRejectsNullZeroAndNonFiniteSegments() {
        assertNull(PlatformRayHit.clip(null, null, Vec3.ZERO));
        assertNull(PlatformRayHit.clip(null, Vec3.ZERO, null));
        assertNull(PlatformRayHit.clip(null, Vec3.ZERO, Vec3.ZERO));
        assertNull(PlatformRayHit.clip(null, Vec3.ZERO, new Vec3(Double.NaN, 0.0, 0.0)));
        assertNull(PlatformRayHit.clipTerrain(null, null, Vec3.ZERO, Vec3.ZERO));
        assertNull(PlatformRayHit.clipTerrain(null, null, Vec3.ZERO, new Vec3(Double.POSITIVE_INFINITY, 0.0, 0.0)));
        assertNull(PlatformRayHit.fromPlatformHit(null, Vec3.ZERO, 100.0, true));
    }

    @Test
    void resolverAcceptsGenericTerrainRayHit() {
        Vec3 from = new Vec3(0.0, 10.0, 0.0);
        Vec3 to = new Vec3(0.0, 0.0, 0.0);
        RayHit tiltedPlatform = new RayHit() {
            @Override
            public double fraction() {
                return 0.4;
            }

            @Override
            public Vec3 point() {
                return new Vec3(0.0, 6.0, 0.0);
            }

            @Override
            public Vec3 normal() {
                return new Vec3(0.0, 0.8, 0.6);
            }
        };

        List<RayHit> hits = RayHitResolver.resolve(null, from, to, tiltedPlatform);
        assertEquals(1, hits.size());
        assertSame(tiltedPlatform, hits.get(0));
    }
}
