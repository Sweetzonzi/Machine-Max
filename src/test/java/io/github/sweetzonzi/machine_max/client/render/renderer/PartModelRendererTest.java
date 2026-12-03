package io.github.sweetzonzi.machine_max.client.render.renderer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PartModelRendererTest {
    @Test
    void partialDestructionBlackensWithoutFading() {
        int color = PartModelRenderer.color(true, false, false, 0, 0.5f);
        assertEquals(0xFF404040, color);
        assertFalse(PartModelRenderer.translucent(color));
    }

    @Test
    void finalSecondSwitchesToBlendingAsOpacityFalls() {
        assertEquals(0xFFFFFFFF, PartModelRenderer.color(false, false, true, 21, 0.5f));
        assertEquals(0xFFFFFFFF, PartModelRenderer.color(false, false, true, 20, 0f));
        int halfway = PartModelRenderer.color(false, false, true, 10, 0f);
        assertEquals(0x80FFFFFF, halfway);
        assertTrue(PartModelRenderer.translucent(halfway));
        assertEquals(0x79FFFFFF, PartModelRenderer.color(false, false, true, 10, 0.5f));
        assertEquals(0x00404040, PartModelRenderer.color(true, false, true, 0, 0.5f));
    }

    @Test
    void inspectionOpacityIsScaledByTheSameCountdown() {
        assertEquals(0x40FFFFFF, PartModelRenderer.color(true, true, false, 0, 0f));
        assertEquals(0x20FFFFFF, PartModelRenderer.color(true, true, true, 10, 0f));
        assertEquals(0x00FFFFFF, PartModelRenderer.color(true, true, true, 0, 0f));
    }
}
