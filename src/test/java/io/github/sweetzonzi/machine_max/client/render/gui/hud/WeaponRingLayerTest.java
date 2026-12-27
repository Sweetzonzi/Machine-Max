package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 无图形上下文的逐帧投影契约。掩码从低到高依次对应主手、副手、左肩和右肩。 */
class WeaponRingLayerTest {
    private final WeaponRingLayer layer = new WeaponRingLayer();

    /** 右侧横线仅在与环重叠的区间留白，远离中轴的环不遮挡左侧横线。 */
    @Test
    void barsYieldLocallyToVisibleRings() {
        layer.add(1, false, new float[]{12, 0}, 200, 120);
        layer.add(1, true, new float[]{-8, 4}, 200, 120);
        assertFalse(layer.coversBar(107.75f, 60));
        assertTrue(layer.coversBar(108.25f, 60));
        assertFalse(layer.coversBar(92, 60));
    }

    /** 多槽的短刻需要更大间距。空帧和中心重合的环都放行完整横线。 */
    @Test
    void barClearanceTracksSlotTicksAndResetsEveryFrame() {
        layer.add(1, true, new float[]{-12, 0}, 201, 121);
        assertFalse(layer.coversBar(93, 60.5f));
        layer.add(2, false, new float[]{-12, 0}, 201, 121);
        assertTrue(layer.coversBar(93, 60.5f));
        layer.clear();
        assertFalse(layer.coversBar(93, 60.5f));
        layer.add(3, true, new float[]{0, 0}, 201, 121);
        assertFalse(layer.coversBar(94.5f, 60.5f));
        assertFalse(layer.coversBar(106.5f, 60.5f));
    }

    /** 单槽副手的两根管各自投影，亮度独立，无刻。 */
    @Test
    void oneSlotWithTwoTubesNeedsNoTicks() {
        layer.add(2, true, new float[]{-8, 0}, 200, 120);
        layer.add(2, false, new float[]{8, 0}, 200, 120);
        assertEquals(2, layer.rings.size());
        assertEquals(2, layer.rings.getFirst().aimedSlots());
        assertEquals(0, layer.rings.getLast().aimedSlots());
        for (var ring : layer.rings) {
            assertEquals(0, layer.ticks(ring, false));
            assertEquals(0, layer.ticks(ring, true));
        }
    }

    /** 同一根管挂在主手、右肩，只有一份投影也要画出两个刻向。 */
    @Test
    void oneTubeCanOwnTwoSlots() {
        layer.add(9, true, new float[]{0, 0}, 201, 121);
        var ring = layer.rings.getFirst();
        assertEquals(100.5f, ring.x());
        assertEquals(60.5f, ring.y());
        assertEquals(9, layer.ticks(ring, false));
        assertEquals(9, layer.ticks(ring, true));
    }

    /** 多管同心时，重复的普通环不能获得提亮，任一管对准仅点亮它所属的短刻。 */
    @Test
    void coincidentTubesKeepOneContourAndSeparateHighlights() {
        for (int i = 0; i < 6; i++) layer.add(1 << (i % 4), false, new float[]{2, -4}, 200, 120);
        assertEquals(1, layer.rings.size());
        assertEquals(0, layer.rings.getFirst().aimedSlots());
        layer.add(2, true, new float[]{2, -4}, 200, 120);
        layer.add(1, false, new float[]{2, -4}, 200, 120);
        assertEquals(1, layer.rings.size());
        var ring = layer.rings.getFirst();
        assertEquals(15, layer.ticks(ring, false));
        assertEquals(2, layer.ticks(ring, true));
    }

    /** 不可见的有效槽保留其身份。换组后的帧从空集合开始。 */
    @Test
    void clippingDoesNotChangeTheSlotCountButNewFramesDo() {
        layer.add(4, true, null, 200, 120);
        layer.add(1, true, new float[]{-98, 0}, 200, 120);
        assertTrue(layer.rings.isEmpty());
        layer.add(8, false, new float[]{0, 0}, 200, 120);
        assertEquals(8, layer.ticks(layer.rings.getFirst(), false));
        layer.clear();
        layer.add(8, false, new float[]{0, 0}, 200, 120);
        assertEquals(1, layer.rings.size());
        assertEquals(0, layer.ticks(layer.rings.getFirst(), false));
    }

    /** 两管从同心开始分离时，亚像素差也按实际投影保留，不能吸附到另一根管。 */
    @Test
    void evenIntersectingRingsKeepTheirOwnSubpixelCenters() {
        layer.add(1, true, new float[]{.125f, 0}, 200, 120);
        layer.add(2, false, new float[]{.25f, 0}, 200, 120);
        assertEquals(2, layer.rings.size());
        assertEquals(100.125f, layer.rings.getFirst().x());
        assertEquals(100.25f, layer.rings.getLast().x());
        assertEquals(1, layer.ticks(layer.rings.getFirst(), true));
        assertEquals(0, layer.ticks(layer.rings.getLast(), true));
    }
}
