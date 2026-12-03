package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.machine_max.client.render.gui.screen.StorageScreenLayout.PITCH;
import static io.github.sweetzonzi.machine_max.client.render.gui.screen.StorageScreenLayout.SLOT_SIZE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageScreenLayoutTest {
    @Test
    void smallGridKeepsBackpackCloseAndBandsAlignedWithoutTracks() {
        var small = StorageScreenLayout.fit(440, 250, 2, 3);
        var large = StorageScreenLayout.fit(440, 250, 13, 19);
        assertEquals(2, small.rows());
        assertEquals(3, small.columns());
        assertEquals(0, small.horizontal().width());
        assertEquals(0, small.vertical().height());
        assertTrue(small.preview().width() > 0);
        assertEquals(small.preview().width(), small.preview().height());
        assertEquals(small.cargo().width(), small.cargoHeader().width());
        assertEquals(small.player().width(), small.playerHeader().width());
        assertEquals(small.preview().width(), small.previewHeader().width());
        assertEquals(small.cargoHeader().y(), small.previewHeader().y());
        assertTrue(small.player().x() + small.player().width() < small.preview().x());
        assertEquals(small.player().width(), large.player().width());
        int gap = small.playerHeader().y() - small.cargo().y() - small.cargo().height();
        assertTrue(gap > 0 && gap < SLOT_SIZE);
        assertTrue(small.player().y() + small.player().height() <= 250);
        assertTrue(PITCH > SLOT_SIZE);
    }

    @Test
    void narrowWindowKeepsStorageAndBackpackSeparateAndShowsBothTracks() {
        var layout = StorageScreenLayout.fit(216, 176, 13, 19);
        assertEquals(0, layout.preview().width());
        assertTrue(layout.rows() > 0 && layout.rows() < 13);
        assertTrue(layout.columns() > 0 && layout.columns() < 19);
        assertEquals(8 * PITCH + SLOT_SIZE, layout.player().width());
        assertTrue(layout.player().y() + layout.player().height() <= 176);
        var vertical = layout.vertical();
        var horizontal = layout.horizontal();
        assertTrue(vertical.x() >= layout.cargo().x() + layout.cargo().width());
        assertTrue(vertical.y() + vertical.height() <= horizontal.y());
        assertTrue(horizontal.y() >= layout.cargo().y() + layout.cargo().height());
        assertTrue(horizontal.y() + horizontal.height() <= layout.playerHeader().y());
        assertTrue(horizontal.contains(horizontal.x(), horizontal.y()));
        assertFalse(horizontal.contains(horizontal.x() + horizontal.width(), horizontal.y()));
        assertFalse(vertical.contains(vertical.x(), vertical.y() + vertical.height()));
    }

    @Test
    void addingOneTrackCanForceTheOtherAxisToScroll() {
        var exactFit = StorageScreenLayout.fit(214, 200, 3, 10);
        assertEquals(3, exactFit.rows());
        assertEquals(10, exactFit.columns());
        assertEquals(0, exactFit.vertical().height());
        assertEquals(0, exactFit.horizontal().width());
        // 无滚动条时恰好放得下十列；加纵向轨道会让第十列移出视区。
        var extraRows = StorageScreenLayout.fit(214, 200, 8, 10);
        assertEquals(9, extraRows.columns());
        assertTrue(extraRows.vertical().height() > 0);
        assertTrue(extraRows.horizontal().width() > 0);
        // 无滚动条时恰好放得下三行；加横向轨道会让第三行移出视区。
        var extraColumns = StorageScreenLayout.fit(214, 200, 3, 11);
        assertEquals(2, extraColumns.rows());
        assertTrue(extraColumns.vertical().height() > 0);
        assertTrue(extraColumns.horizontal().width() > 0);
    }

    @Test
    void defaultSmallWindowKeepsAMultiRowStorageViewAndTheModel() {
        var layout = StorageScreenLayout.fit(427, 240, 6, 9);
        assertEquals(9, layout.columns());
        assertTrue(layout.rows() >= 5);
        assertTrue(layout.preview().width() > 0);
        assertTrue(layout.player().y() + layout.player().height() <= 240);
        assertTrue(layout.title().x() + layout.title().width() <= 427);
    }

    @Test
    void previewUsesRightThirdOfWindowRegardlessOfStorageWidth() {
        var small = StorageScreenLayout.fit(640, 360, 2, 3);
        var large = StorageScreenLayout.fit(640, 360, 13, 19);
        var preview = small.preview();
        assertEquals(small.title().width() / 3, preview.width());
        assertEquals(small.title().x() + small.title().width(), preview.x() + preview.width());
        assertEquals(preview.x(), large.preview().x());
        assertEquals(preview.width(), large.preview().width());
        assertTrue(large.cargo().x() + large.cargo().width() < preview.x());
        assertTrue(large.vertical().x() + large.vertical().width() < preview.x());
    }

    @Test
    void ultrawideWindowLimitsPreviewHeightWithoutNarrowingRightColumn() {
        var layout = StorageScreenLayout.fit(960, 240, 6, 9);
        assertEquals(layout.title().width() / 3, layout.preview().width());
        assertTrue(layout.preview().height() < layout.preview().width());
        assertTrue(layout.preview().y() + layout.preview().height() <= 240);
    }
}
