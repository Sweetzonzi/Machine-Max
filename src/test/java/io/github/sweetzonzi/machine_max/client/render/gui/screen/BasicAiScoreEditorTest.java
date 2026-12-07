package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BasicAiScoreEditorTest {
    @Test
    void distinguishesPointAdjustmentsFromPercentageAdjustments() {
        assertEquals("+50", effect("""
                {"type":"constant","value":50}
                """));
        assertEquals("-20%", effect("""
                {"type":"distance","operation":"multiply","start_at":32,"full_at":8,"value":-0.2}
                """));
        assertEquals("-100%", effect("""
                {"type":"constant","operation":"multiply","value":-1}
                """));
    }

    @Test
    void summarizesTheConfiguredRangeIncludingTheLateralValue() {
        assertEquals("\u00b120%", effect("""
                {"type":"closing_speed","operation":"multiply","full_at":40,"approaching":0.2,"receding":-0.2}
                """));
        assertEquals("-15 ~ +30", effect("""
                {"type":"direction","approaching":10,"lateral":30,"receding":-15}
                """));
    }

    @Test
    void incompleteAndNonFiniteDraftsDoNotClaimAnEffect() {
        assertEquals("\u2013", effect("""
                {"type":"constant","value":"-"}
                """));
        assertEquals("\u2013", effect("""
                {"type":"constant","value":"NaN"}
                """));
    }

    private static String effect(String json) {
        return BasicAiScoreEditor.effectSummary(JsonParser.parseString(json).getAsJsonObject());
    }
}
