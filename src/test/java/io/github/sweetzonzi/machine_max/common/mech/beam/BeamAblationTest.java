package io.github.sweetzonzi.machine_max.common.mech.beam;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BeamAblationTest {

    @Test
    void beamPresetCycleAndBoundsAreValid() {
        assertEquals(BeamPreset.BURST, BeamPreset.PULSE.next());
        assertEquals(BeamPreset.CONTINUOUS, BeamPreset.BURST.next());
        assertEquals(BeamPreset.WAVE_PULSE, BeamPreset.CONTINUOUS.next());
        assertEquals(BeamPreset.PULSE, BeamPreset.WAVE_PULSE.next());

        assertEquals(BeamPreset.PULSE, BeamPreset.byOrdinal(-1));
        assertEquals(BeamPreset.PULSE, BeamPreset.byOrdinal(999));

        for (BeamPreset preset : BeamPreset.values()) {
            assertEquals(preset, BeamPreset.byOrdinal(preset.ordinal()));
            assertTrue(preset.width() > 0f);
            assertTrue(preset.height() > 0f);
            assertTrue(preset.durationTicks() > 0f);
            assertTrue(preset.range() > 0.0);
            assertTrue(preset.nearRange() >= 0f && preset.nearRange() < preset.range());
            assertTrue(preset.nearDamage() > 0f);
            assertTrue(preset.farDamage() >= 0f && preset.farDamage() <= preset.nearDamage());
            assertTrue(preset.nearPenetrationMm() > 0f);
            assertTrue(preset.farPenetrationMm() >= 0f && preset.farPenetrationMm() <= preset.nearPenetrationMm());
            assertTrue(preset.lightRadius() > 0f);
            assertTrue(preset.lightIntensity() > 0f);
            assertTrue(preset.ablationRadius() >= 0.05f && preset.ablationRadius() <= 0.45f);
            assertTrue(preset.ablationEnergy() > 0.0);
        }

        assertTrue(BeamPreset.PULSE.isPulse());
        assertTrue(BeamPreset.BURST.isBurst());
        assertTrue(BeamPreset.BURST.isSustainedVisual());
        assertEquals(50, BeamPreset.BURST.burstDurationTicks());
        assertTrue(BeamPreset.CONTINUOUS.isContinuous());
        assertTrue(BeamPreset.CONTINUOUS.isSustainedVisual());
        assertTrue(BeamPreset.WAVE_PULSE.isPulse());
        assertTrue(BeamPreset.WAVE_PULSE.isWavePulse());
        assertTrue(BeamPreset.WAVE_PULSE.rectangular());
    }

    @Test
    void sliceEnergyCostHandlesNormalSoftAndUnbreakableBlocks() {
        assertEquals(1.5 * 0.25 * 0.8, BeamAblation.sliceEnergyCost(1.5f, 0.25, 0.8f), 1e-6);
        assertEquals(0.5 * 1.0 * 1.0, BeamAblation.sliceEnergyCost(0.0f, 1.0, 1.0f), 1e-6);
        assertEquals(0.5 * 0.5 * 1.0, BeamAblation.sliceEnergyCost(0.1f, 0.5, 1.5f), 1e-6);
        assertEquals(0.0, BeamAblation.sliceEnergyCost(2.0f, 0.0, 1.0f), 1e-6);

        assertEquals(Double.POSITIVE_INFINITY, BeamAblation.sliceEnergyCost(-1.0f, 0.5, 1.0f));
        assertEquals(Double.POSITIVE_INFINITY, BeamAblation.sliceEnergyCost(Float.NaN, 0.5, 1.0f));
        assertEquals(Double.POSITIVE_INFINITY, BeamAblation.sliceEnergyCost(Float.POSITIVE_INFINITY, 0.5, 1.0f));
    }

    @Test
    void mergeSpanCombinesCloseSegmentsAndIgnoresDegenerateOnes() {
        List<BeamAblation.Segment> segments = new ArrayList<>();
        BeamAblation.mergeSpan(segments, 1.0, 1.0, BeamAblation.DEFAULT_MERGE_GAP);
        BeamAblation.mergeSpan(segments, 2.0, 1.5, BeamAblation.DEFAULT_MERGE_GAP);
        BeamAblation.mergeSpan(segments, Double.NaN, 3.0, BeamAblation.DEFAULT_MERGE_GAP);
        assertTrue(segments.isEmpty());

        BeamAblation.mergeSpan(segments, 1.0, 2.0, 0.15);
        BeamAblation.mergeSpan(segments, 2.1, 2.8, 0.15);
        BeamAblation.mergeSpan(segments, 4.0, 4.5, 0.15);
        assertEquals(2, segments.size());
        assertEquals(1.0, segments.get(0).start(), 1e-6);
        assertEquals(2.8, segments.get(0).end(), 1e-6);
        assertEquals(4.0, segments.get(1).start(), 1e-6);
        assertEquals(4.5, segments.get(1).end(), 1e-6);
    }
}
