package io.github.sweetzonzi.machine_max.client.render.renderer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProjectileTracerGrowthTest {
    @Test
    void firstPosePairGrowsOnlyAsFarAsTheDisplayedProjectileHasMoved() {
        // 同 tick 命中没有累加飞行时长；右端是命中点，当前帧只走了这段的四分之一。
        assertEquals(0f, ClientProjectileRenderer.visibleLength(4f, 0f, 800f, 0f, 0f, 0f, 0f, 0f));
        assertEquals(0.5f, ClientProjectileRenderer.visibleLength(4f, 0f, 800f, 0f, 0f, 0.3f, 0.4f, 0f), 1e-6f);
    }

    @Test
    void slowProjectilesCanGrowAcrossTicksWithoutExceedingTheConfiguredLength() {
        assertEquals(1.5f, ClientProjectileRenderer.visibleLength(4f, 0.1f, 10f, 0f, 0f, 0.5f, 0f, 0f), 1e-6f);
        assertEquals(4f, ClientProjectileRenderer.visibleLength(4f, 0.375f, 10f, 0f, 0f, 0.5f, 0f, 0f));
    }
}
