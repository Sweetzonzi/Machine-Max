package io.github.sweetzonzi.machine_max.client.render.renderable;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.Color;
import com.sighs.apricityui.parser.HTML;
import com.sighs.apricityui.style.Background;
import com.sighs.apricityui.style.Filter;
import io.github.sweetzonzi.machine_max.common.visual.AuiHudStyle;
import io.github.sweetzonzi.machine_max.common.visual.HudAnchor;
import io.github.sweetzonzi.machine_max.common.visual.HudElement;
import io.github.sweetzonzi.machine_max.common.visual.ScopeBehavior;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuiHudAccentAlphaTest {
    @Test
    void themeSuppliesRgbAndThePageControlsColorAndGradientAlpha() {
        String key = "test://machine-max-hud/accent-alpha.html";
        HTML.putTemple(key, """
                <html><head><style>
                    #sample {
                        color: var(--mm-accent, #ffffff);
                        background-color: rgba(var(--mm-accent-rgb, 255, 255, 255), 0.37);
                        --stripe: rgba(0, 0, 0, var(--stripe-alpha, .18));
                        background-image: repeating-linear-gradient(0deg, var(--stripe) 0px,
                            var(--stripe) 1px, transparent 1px, transparent 4px);
                    }
                </style></head><body><div id="sample"></div></body></html>
                """);
        var style = new AuiHudStyle(key, Map.of("--mm-accent", "#e0a060", "--stripe-alpha", "0"));
        var element = new HudElement(ResourceLocation.fromNamespaceAndPath("machine_max", "test_accent_alpha"),
                false, ScopeBehavior.SCREEN_FIXED, true, Vec3.ZERO, Vec3.ZERO,
                new Vec3(1, 1, 1), HudAnchor.BOTTOM_LEFT);
        Size.setViewportOverride(1920, 1080);
        AuiHudAnimatable hud = null;
        try {
            hud = new AuiHudAnimatable(element.style(), style, element);
            Document doc = Document.get(key).getFirst();
            Document.runWithContext(doc, () -> {
                doc.commitStyleRecalc();
                doc.commitRenderState();
                var sample = doc.querySelector("#sample");
                assertEquals(0xffe0a060, Color.parse(sample.getComputedStyle().color));
                assertEquals(0x5ee0a060, Color.parse(sample.getComputedStyle().backgroundColor));
                assertTrue(Filter.isDisabled(sample));
                var gradient = Background.of(sample).gradient;
                assertNotNull(gradient);
                assertTrue(gradient.repeating());
                assertTrue(gradient.stops().stream().allMatch(stop -> stop.color >>> 24 == 0));
            });
        } finally {
            if (hud != null) hud.dispose();
            Size.clearViewportOverride();
        }
    }
}
