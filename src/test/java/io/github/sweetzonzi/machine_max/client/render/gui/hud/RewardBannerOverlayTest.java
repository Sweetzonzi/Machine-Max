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
        banner.add(new HitReward(10, HitReward.Outcome.PENETRATED, 1), presentation("penetrated"), 1, 10, 1);
        banner.add(new SubsystemHitReward(20, 1, 0), presentation("subsystem_hit"), 2, 40, 2);
        banner.add(new TrackHitReward(30), presentation("track_hit"), 1, 30, 3);
        banner.add(new SubsystemHitReward(10, 1, 1), presentation("subsystem_hit"), 1, 10, 4);
        banner.add(new TrackBreakReward(100, 2), presentation("track_break"), 1, 100, 5);
        assertEquals(4, banner.visibleRows().size());
        assertEquals(190L, banner.score);
        var rows = banner.visibleRows();
        assertEquals(List.of("penetrated", "subsystem_hit", "track_hit", "track_break"),
                rows.stream().map(row -> row.presentation().style()).toList());
        var subsystem = rows.stream().filter(row -> row.presentation().style().equals("subsystem_hit")).findFirst().orElseThrow();
        assertEquals(3L, subsystem.count());
        assertEquals(50L, subsystem.score());
        assertEquals(4, banner.badgeOrder().size());
        for (var badge : banner.badgeOrder()) {
            assertNotNull(getClass().getResource("/assets/apricityui/apricity" + badge.icon()));
        }
    }

    @Test
    void splitsBadgesByOutcomeButCombinesHitDetailAndKeepsEveryPoint() {
        var banner = new RewardBannerOverlay.BannerEntries();
        banner.add(new HitReward(10, HitReward.Outcome.PENETRATED, 1), presentation("penetrated"), 36, 720, 1);
        banner.add(new HitReward(0, HitReward.Outcome.BLOCKED, 1), presentation("blocked"), 5, 0, 2);

        assertEquals(List.of(5L, 36L), banner.badgeOrder().stream().map(banner.badges::get).toList());
        assertEquals("penetrated", banner.strongestBadge().style());
        assertEquals(1, banner.visibleRows().size());
        assertEquals(41L, banner.visibleRows().getFirst().count());
        assertEquals(720L, banner.visibleRows().getFirst().score());

        for (int id = 0; id < 8; id++) banner.add(new EntityKillReward(100, id), presentation("kill"), 1, 100, 3 + id);
        assertEquals(6, banner.visibleRows().size());
        assertEquals(List.of(8L, 5L, 36L), banner.badgeOrder().stream().map(banner.badges::get).toList());
        assertEquals(1520L, banner.score);
        for (var badge : banner.badgeOrder()) {
            assertTrue(badge.icon().startsWith("/"));
            assertNotNull(getClass().getResource("/assets/apricityui/apricity" + badge.icon()));
        }
        banner.clear();
        assertTrue(banner.badgeOrder().isEmpty());
        assertEquals(0L, banner.score);
    }

    @Test
    void independentlyExpiresEventsWithoutSubtractingScoreOrRoutineCount() {
        var banner = new RewardBannerOverlay.BannerEntries();
        banner.add(new TrackHitReward(30), presentation("track_hit"), 2, 60, 100);
        for (int i = 0; i < 6; i++) banner.add(new EntityKillReward(100, i), presentation("kill"), 1, 100, 200 + i * 100);
        assertEquals(6, banner.visibleRows().size());
        assertFalse(banner.expireRows(5439));
        assertTrue(banner.expireRows(5440));
        assertEquals(2, banner.visibleRows().getFirst().count());
        assertEquals(660, banner.score);
        assertEquals(6L, banner.badges.get(banner.strongestBadge()));
        banner.expireRows(6000);
        assertEquals(1, banner.visibleRows().size());
    }

    @Test
    void timelineRollsFromCurrentValueAndRevivesDuringFade() {
        var motion = new RewardBannerMotion();
        motion.receive(100, 100);
        assertEquals(0, motion.displayedScore(100));
        assertEquals(0, motion.visibility(100));
        assertEquals(1, motion.visibility(260));
        long mid = motion.displayedScore(220);
        assertTrue(mid > 0 && mid < 100);
        motion.receive(220, 200);
        assertEquals(mid, motion.displayedScore(220));
        assertEquals(200, motion.displayedScore(460));
        motion.receive(3000, 200);
        assertEquals(0, motion.scorePulse(3000));
        assertEquals(.5, motion.visibility(6320), .0001);
        motion.receive(6320, 300);
        assertEquals(.5, motion.visibility(6320), .0001);
        assertEquals(200, motion.displayedScore(6320));
        assertEquals(1, motion.visibility(6480));
        assertTrue(motion.active(9759));
        assertFalse(motion.active(9760));
        motion.clear();
        assertEquals(0, motion.displayedScore(10000));
    }

    @Test
    void scoreRollRemainsMonotonicNearSaturation() {
        var motion = new RewardBannerMotion();
        motion.receive(100, Long.MAX_VALUE - 100);
        long previous = motion.displayedScore(299);
        motion.receive(299, Long.MAX_VALUE);
        for (long time = 299; time <= 560; time++) {
            long score = motion.displayedScore(time);
            assertTrue(score >= previous);
            previous = score;
        }
        assertEquals(Long.MAX_VALUE, previous);
    }

    private static RewardBannerOverlay.Presentation presentation(String style) {
        return new RewardBannerOverlay.Presentation(style, "", Component.empty(), "");
    }
}
