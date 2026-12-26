package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import io.github.sweetzonzi.machine_max.common.score_reward.EntityHitReward;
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
    /** 生物命中按行汇总，独立于部件命中和逐人击杀。 */
    @Test
    void entityHitsShareOneRowAndTheirOwnBadge() {
        var banner = new RewardBannerOverlay.BannerEntries();
        banner.add(new HitReward(10, HitReward.Outcome.HIT, 1), presentation("hit"), 1, 10, 1);
        banner.add(new EntityHitReward(12, 1, null),
                new RewardBannerOverlay.Presentation("entity_hit", "A", Component.empty(), ""), 2, 32, 2);
        banner.add(new EntityHitReward(18, 2, null),
                new RewardBannerOverlay.Presentation("entity_hit", "B", Component.empty(), ""), 1, 18, 2);
        banner.add(new EntityKillReward(100, 2), presentation("kill"), 1, 100, 3);

        var rows = banner.visibleRows();
        assertEquals(List.of("hit", "entity_hit", "kill"), rows.stream().map(row -> row.presentation().style()).toList());
        assertEquals(3, rows.get(1).count());
        assertEquals("", rows.get(1).presentation().target());
        assertEquals(50, rows.get(1).score());
        assertEquals(160, banner.score);
        assertEquals("kill", banner.strongestBadge().style());
        var badge = banner.badgeOrder().get(1);
        assertEquals("entity_hit", badge.style());
        assertNotEquals(banner.badgeOrder().getLast().icon(), badge.icon());
        assertNotNull(getClass().getResource("/assets/apricityui/apricity" + badge.icon()));
    }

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
    void keyEventsTakePriorityWithoutDeletingAStillLiveRoutineRow() {
        var banner = new RewardBannerOverlay.BannerEntries();
        for (int i = 0; i < 6; i++) banner.add(new EntityKillReward(100, i), presentation("kill"), 1, 100, 200 + i * 100);
        banner.add(new TrackHitReward(30), presentation("track_hit"), 2, 60, 2510);
        assertEquals(6, banner.visibleRows().size());
        assertTrue(banner.visibleRows().stream().allMatch(row -> row.presentation().style().equals("kill")));
        assertEquals(5950, banner.lastRowGoneAt());
        assertFalse(banner.expireRows(5439));
        assertTrue(banner.expireRows(5440));
        assertEquals(2, banner.visibleRows().getFirst().count());
        assertTrue(banner.expireRows(5940));
        assertEquals(1, banner.visibleRows().size());
        assertEquals("track_hit", banner.visibleRows().getFirst().presentation().style());
        assertTrue(banner.expireRows(5950));
        assertTrue(banner.visibleRows().isEmpty());
        assertEquals(660, banner.score);
        assertEquals(6L, banner.badges.get(banner.strongestBadge()));
    }

    @Test
    void refreshesOnlyTheMatchingRoutineRowAndStartsFreshAfterItDisappears() {
        var banner = new RewardBannerOverlay.BannerEntries();
        var track = new TrackHitReward(30);
        banner.add(track, presentation("track_hit"), 2, 60, 100);
        banner.add(new HitReward(10, HitReward.Outcome.PENETRATED, 1), presentation("penetrated"), 1, 10, 200);
        assertFalse(banner.expireRows(3400));
        banner.add(track, presentation("track_hit"), 1, 30, 3400);
        assertEquals(3, banner.visibleRows().getFirst().count());
        assertEquals(6600, banner.visibleRows().getFirst().fadeAt());
        assertFalse(banner.expireRows(3639));
        assertTrue(banner.expireRows(3640));
        assertEquals(1, banner.visibleRows().size());
        assertEquals(6840, banner.lastRowGoneAt());
        assertTrue(banner.expireRows(6840));
        banner.add(track, presentation("track_hit"), 1, 30, 6840);
        assertEquals(1, banner.visibleRows().getFirst().count());
        assertEquals(30, banner.visibleRows().getFirst().score());
        assertEquals(130, banner.score);
        assertEquals(4L, banner.badges.get(banner.badgeOrder().getLast()));
    }

    @Test
    void bannerStaysOpaqueUntilTheLastRowCompletesItsFade() {
        var banner = new RewardBannerOverlay.BannerEntries();
        var motion = new RewardBannerMotion();
        banner.add(new EntityKillReward(100, 1), presentation("kill"), 1, 100, 100);
        motion.receive(100, banner.score, banner.lastRowGoneAt());
        banner.add(new TrackHitReward(30), presentation("track_hit"), 1, 30, 500);
        motion.receive(500, banner.score, banner.lastRowGoneAt());

        assertTrue(banner.expireRows(3940));
        assertEquals("kill", banner.visibleRows().getFirst().presentation().style());
        assertFalse(banner.expireRows(5339));
        assertEquals(1, motion.visibility(5339));
        assertTrue(banner.expireRows(5340));
        assertTrue(banner.visibleRows().isEmpty());
        assertEquals(1, motion.visibility(5340));
        assertEquals(.5, motion.visibility(5460), .0001);
        assertTrue(motion.active(5579));
        assertFalse(motion.active(5580));
    }

    @Test
    void timelineRollsFromCurrentValueAndRevivesDuringFade() {
        var motion = new RewardBannerMotion();
        motion.receive(100, 100, 3540);
        assertEquals(0, motion.displayedScore(100));
        assertEquals(0, motion.visibility(100));
        assertEquals(1, motion.visibility(260));
        long mid = motion.displayedScore(220);
        assertTrue(mid > 0 && mid < 100);
        motion.receive(220, 200, 3660);
        assertEquals(mid, motion.displayedScore(220));
        assertEquals(200, motion.displayedScore(460));
        motion.receive(3000, 200, 6440);
        assertEquals(0, motion.scorePulse(3000));
        assertEquals(.5, motion.visibility(6560), .0001);
        motion.receive(6560, 300, 10000);
        assertEquals(.5, motion.visibility(6560), .0001);
        assertEquals(200, motion.displayedScore(6560));
        assertEquals(1, motion.visibility(6720));
        assertTrue(motion.active(10239));
        assertFalse(motion.active(10240));
        motion.clear();
        assertEquals(0, motion.displayedScore(10240));
    }

    @Test
    void scoreRollRemainsMonotonicNearSaturation() {
        var motion = new RewardBannerMotion();
        motion.receive(100, Long.MAX_VALUE - 100, 3540);
        long previous = motion.displayedScore(299);
        motion.receive(299, Long.MAX_VALUE, 3739);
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
