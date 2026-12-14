package io.github.sweetzonzi.machine_max.client.render.post;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkyLightBalanceTest {
    private static final int DARK = 0xff191919;
    private static final int FULL = 0xfffcfcfc;

    @Test
    void neutralAndAbsentSkyDoNotTintSurfaces() {
        assertEquals(SkyLightBalance.NEUTRAL, SkyLightBalance.fromPixels(0xfffbfbfb, DARK, FULL));
        assertEquals(SkyLightBalance.NEUTRAL, SkyLightBalance.fromPixels(DARK, DARK, FULL));
        assertEquals(SkyLightBalance.NEUTRAL, SkyLightBalance.fromPixels(FULL, DARK, DARK));
    }

    @Test
    void midnightReferenceCancelsSkyTintInEncodedSpace() {
        SkyLightBalance balance = SkyLightBalance.fromPixels(0xff7d5050, DARK, FULL);
        assertEquals(80 * balance.red(), 125 * balance.blue(), 1e-4f);
        assertEquals(balance.red(), balance.green());
        assertEquals(83.249f, 80 * balance.red(), 1e-4f);
    }

    @Test
    void weakOrSaturatedReferenceHasLimitedInfluence() {
        SkyLightBalance faint = SkyLightBalance.fromPixels(0xff201919, DARK, FULL);
        assertTrue(faint.blue() > .99f && faint.blue() < 1f);
        SkyLightBalance green = SkyLightBalance.fromPixels(0xff00ff00, DARK, FULL);
        assertEquals(2f, green.red());
        assertEquals(2f, green.blue());
    }
}
