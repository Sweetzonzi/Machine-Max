package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RewardBannerLayoutTest {
    @Test
    void rightAlignedBadgesGrowLeftAndWrapWithoutEnteringScoreBlock() {
        for (double width : new double[]{600, 800, 1350, 1920}) {
            for (int digits : new int[]{1, 4, 7, 19}) {
                var layout = RewardBannerLayout.of(width, 720, digits, digits > 7 ? 15 : 35);
                int count = 14;
                for (int index = 0; index < count; index++) {
                    var point = layout.badgePosition(index, count);
                    assertTrue(point.x() <= -layout.scoreWidth() - 12);
                    assertTrue(-point.x() + RewardBannerLayout.BADGE_SIZE <= layout.width() - 20 + .001);
                    assertTrue(point.y() + RewardBannerLayout.BADGE_SIZE <= layout.headerHeight(count));
                }
            }
        }
    }

    @Test
    void compactModeUsesFixedShorterRowsAndReservesSameSpaceForSameDigitCount() {
        assertEquals(16, RewardBannerLayout.of(1350, 310, 4, 35).rowHeight());
        assertEquals(21, RewardBannerLayout.of(1350, 311, 4, 35).rowHeight());
        var layout = RewardBannerLayout.of(1350, 720, 4, 35);
        assertEquals(layout.badgePosition(0, 1).x(), layout.badgePosition(1, 2).x());
        assertEquals(layout.badgePosition(0, 1).x() - 42, layout.badgePosition(0, 2).x());
    }
}
