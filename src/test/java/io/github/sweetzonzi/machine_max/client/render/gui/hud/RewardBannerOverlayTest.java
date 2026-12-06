package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import io.github.sweetzonzi.machine_max.common.score_reward.EntityKillReward;
import io.github.sweetzonzi.machine_max.common.score_reward.HitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.SubsystemHitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.TrackHitReward;
import io.github.sweetzonzi.machine_max.common.score_reward.TrackBreakReward;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RewardBannerOverlayTest {
    @Test
    void usesK17DefinitionTranslationWhenTemplateStillUsesOldNamespace() throws IOException {
        var translations = new HashMap<String, String>();
        try (var input = getClass().getResourceAsStream("/spark_modules/Machine-Max_K17/k17/lang/zh_cn.json")) {
            assertNotNull(input);
            Language.loadFromJson(input, translations::put);
        }
        var name = RewardBannerOverlay.partDisplayName("", "machine_max.k17_hull", "k17.k17_hull", translations::containsKey);
        assertEquals("K-17车体", translations.get(assertInstanceOf(TranslatableContents.class, name.getContents()).getKey()));
        assertEquals("My Hull", RewardBannerOverlay.partDisplayName("", "My Hull", "k17.k17_hull", translations::containsKey).getString());
        assertEquals("", RewardBannerOverlay.partDisplayName("", "unknown.key", "missing.type", translations::containsKey).getString());
        var subPart = RewardBannerOverlay.partDisplayName("sub_part.k17.left_atgm", "machine_max.k17_hull", "k17.k17_hull", translations::containsKey);
        assertEquals("sub_part.k17.left_atgm", assertInstanceOf(TranslatableContents.class, subPart.getContents()).getKey());
    }

    @Test
    void subsystemAndTrackHitsHaveSeparateRowsAndBadges() {
        var banner = new RewardBannerOverlay.BannerEntries();
        banner.add(new HitReward(10, HitReward.Outcome.PENETRATED, 1), presentation("penetrated"), 1, 10);
        banner.add(new SubsystemHitReward(20, 1, 0), presentation("subsystem_hit"), 2, 40);
        banner.add(new TrackHitReward(30), presentation("track_hit"), 1, 30);
        banner.add(new SubsystemHitReward(10, 1, 1), presentation("subsystem_hit"), 1, 10);
        banner.add(new TrackBreakReward(100, 2), presentation("track_break"), 1, 100);
        assertEquals(4, banner.visibleRows().size());
        assertEquals(190L, banner.score);
        var rows = banner.visibleRows();
        var subsystem = rows.stream().filter(row -> row.presentation().style().equals("subsystem_hit")).findFirst().orElseThrow();
        assertEquals(3L, subsystem.count());
        assertEquals(50L, subsystem.score());
        assertEquals(4, banner.badgesByImpact().size());
        for (var badge : banner.badgesByImpact()) {
            assertNotNull(getClass().getResource("/assets/apricityui/apricity" + badge.icon()));
        }
    }

    @Test
    void splitsBadgesByOutcomeButCombinesHitDetailAndKeepsEveryPoint() {
        var banner = new RewardBannerOverlay.BannerEntries();
        banner.add(new HitReward(10, HitReward.Outcome.PENETRATED, 1), presentation("penetrated"), 36, 720);
        banner.add(new HitReward(0, HitReward.Outcome.BLOCKED, 1), presentation("blocked"), 5, 0);

        assertEquals(List.of(36L, 5L), banner.badgesByImpact().stream().map(banner.badges::get).toList());
        assertEquals(1, banner.visibleRows().size());
        assertEquals(41L, banner.visibleRows().getFirst().count());
        assertEquals(720L, banner.visibleRows().getFirst().score());

        for (int id = 0; id < 8; id++) banner.add(new EntityKillReward(100, id), presentation("kill"), 1, 100);
        assertEquals(6, banner.visibleRows().size());
        assertEquals(List.of(8L, 36L, 5L), banner.badgesByImpact().stream().map(banner.badges::get).toList());
        assertEquals(1520L, banner.score);
        for (var badge : banner.badgesByImpact()) {
            assertTrue(badge.icon().startsWith("/"));
            assertNotNull(getClass().getResource("/assets/apricityui/apricity" + badge.icon()));
        }
        banner.clear();
        assertTrue(banner.badgesByImpact().isEmpty());
        assertEquals(0L, banner.score);
    }

    private static RewardBannerOverlay.Presentation presentation(String style) {
        return new RewardBannerOverlay.Presentation(style, "", Component.empty(), "");
    }
}
