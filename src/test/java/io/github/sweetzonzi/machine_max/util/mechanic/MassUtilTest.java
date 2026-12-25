package io.github.sweetzonzi.machine_max.util.mechanic;

import io.github.sweetzonzi.machine_max.common.entity.IPhysicalEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class MassUtilTest {
    @Test
    void estimateMassFromBoundsMatchesVolumeFormulaAndClampsInvalidInputs() {
        AABB playerBox = new AABB(0.0, 0.0, 0.0, 0.6, 1.8, 0.6);
        assertEquals(92.6 * 0.6 * 1.8 * 0.6, MassUtil.estimateMassFromBounds(playerBox), 1e-6);

        assertEquals(MassUtil.MIN_ENTITY_MASS, MassUtil.estimateMassFromBounds((AABB) null), 1e-9);
        assertEquals(MassUtil.MIN_ENTITY_MASS, MassUtil.estimateMassFromBounds(new AABB(0.0, 0.0, 0.0, 0.0, 1.0, 1.0)), 1e-9);
        assertEquals(MassUtil.MIN_ENTITY_MASS, MassUtil.estimateMassFromBounds(new AABB(0.0, 0.0, 0.0, 0.01, 0.01, 0.01)), 1e-9);
        assertEquals(MassUtil.MIN_ENTITY_MASS, MassUtil.estimateMassFromBounds(new AABB(0.0, 0.0, 0.0, Double.NaN, 1.0, 1.0)), 1e-9);
        assertEquals(MassUtil.MIN_ENTITY_MASS, MassUtil.estimateMassFromBounds(new AABB(0.0, 0.0, 0.0, Double.POSITIVE_INFINITY, 1.0, 1.0)), 1e-9);
    }

    @Test
    void resolvePhysicalMassUsesValidOverrideOrFallsBackSafely() {
        assertEquals(250.0, MassUtil.resolvePhysicalMass(250.0, 60.0), 1e-9);
        assertEquals(MassUtil.MIN_ENTITY_MASS, MassUtil.resolvePhysicalMass(1e-6, 60.0), 1e-9);
        assertEquals(60.0, MassUtil.resolvePhysicalMass(0.0, 60.0), 1e-9);
        assertEquals(60.0, MassUtil.resolvePhysicalMass(-5.0, 60.0), 1e-9);
        assertEquals(60.0, MassUtil.resolvePhysicalMass(Double.NaN, 60.0), 1e-9);
        assertEquals(60.0, MassUtil.resolvePhysicalMass(Double.POSITIVE_INFINITY, 60.0), 1e-9);
        assertEquals(MassUtil.MIN_ENTITY_MASS, MassUtil.resolvePhysicalMass(Double.NaN, Double.NaN), 1e-9);
    }

    @Test
    void resolveSeatExtraMassPreservesZeroAndRejectsNegativeOrNonFinite() {
        assertEquals(0.0, MassUtil.resolveSeatExtraMass(0.0, 60.0), 1e-9);
        assertEquals(42.5, MassUtil.resolveSeatExtraMass(42.5, 60.0), 1e-9);
        assertEquals(60.0, MassUtil.resolveSeatExtraMass(-1.0, 60.0), 1e-9);
        assertEquals(60.0, MassUtil.resolveSeatExtraMass(Double.NaN, 60.0), 1e-9);
        assertEquals(60.0, MassUtil.resolveSeatExtraMass(Double.NEGATIVE_INFINITY, 60.0), 1e-9);
        assertEquals(0.0, MassUtil.resolveSeatExtraMass(Double.NaN, -3.0), 1e-9);
    }

    @Test
    void defaultPhysicalEntityContractDelegatesSeatExtraMassAndDoesNotInterceptImpulse() {
        IPhysicalEntity entity = new IPhysicalEntity() {
            @Override
            public double getPhysicalMass() {
                return 85.0;
            }
        };
        assertEquals(85.0, entity.getPhysicalMass(), 1e-9);
        assertEquals(85.0, entity.getSeatExtraMass(), 1e-9);
        assertFalse(entity.handlePhysicalImpulse(100.0, new Vec3(1.0, 0.0, 0.0)));
    }
}
