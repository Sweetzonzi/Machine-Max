package io.github.sweetzonzi.machine_max.client.render.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 物品展示发光光照、空槽位预览目标选择与半透明顶点包装的纯 Java 单元测试。
 */
class ItemDisplayPreviewTest {

    private record ColorSample(int r, int g, int b, int a) {}

    private record Candidate(String id, boolean interactable, boolean emptyDisplay) {}

    private static final class RecordingVertexConsumer implements VertexConsumer {
        final List<ColorSample> colors = new ArrayList<>();
        int vertices;
        int lastUv1U;
        int lastUv1V;
        int lastUv2U;
        int lastUv2V;

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            vertices++;
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            colors.add(new ColorSample(red, green, blue, alpha));
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            lastUv1U = u;
            lastUv1V = v;
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            lastUv2U = u;
            lastUv2V = v;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float normalX, float normalY, float normalZ) {
            return this;
        }
    }

    @Test
    void effectiveLightUsesFullBrightOnlyWhenGlowing() {
        int dimHost = LightTexture.pack(3, 5);
        assertEquals(dimHost, ItemDisplayPreview.effectiveLight(false, dimHost));
        assertEquals(LightTexture.FULL_BRIGHT, ItemDisplayPreview.effectiveLight(true, dimHost));
        assertEquals(LightTexture.FULL_BRIGHT, ItemDisplayPreview.effectiveLight(true, 0));
    }

    @Test
    void defaultPreviewIsVisibleAndTranslucent() {
        int alpha = ItemDisplayPreview.scaleAlpha(255, ItemDisplayPreview.PREVIEW_ALPHA);
        assertTrue(alpha > 0 && alpha < 255, "空展示位的预览应可见且半透明");
    }

    @ParameterizedTest
    @CsvSource({"0.65, 166, 83", "0.40, 102, 51"})
    void scaleAlphaScalesAndClamps(float scale, int opaque, int half) {
        assertEquals(opaque, ItemDisplayPreview.scaleAlpha(255, scale));
        assertEquals(half, ItemDisplayPreview.scaleAlpha(128, scale));
        assertEquals(0, ItemDisplayPreview.scaleAlpha(0, scale));
        assertEquals(0, ItemDisplayPreview.scaleAlpha(255, 0f));
        assertEquals(255, ItemDisplayPreview.scaleAlpha(255, 2f));
        assertEquals(0, ItemDisplayPreview.scaleAlpha(-10, scale));
    }

    @Test
    void translucentVertexConsumerScalesAlphaAcrossColorAndBulkPaths() {
        var recorder = new RecordingVertexConsumer();
        var consumer = new ItemDisplayPreview.TranslucentVertexConsumer(recorder, 0.5f);

        consumer.setColor(100, 150, 200, 200);
        consumer.setColor(0x80204060);
        consumer.setColor(1f, 0.5f, 0f, 1f);
        consumer.setWhiteAlpha(200);
        consumer.addVertex(1f, 2f, 3f, 0xFF112233, 0.25f, 0.75f, 0x000A0005, LightTexture.FULL_BRIGHT, 0f, 1f, 0f);

        assertEquals(List.of(
                new ColorSample(100, 150, 200, 100),
                new ColorSample(0x20, 0x40, 0x60, 64),
                new ColorSample(255, 127, 0, 128),
                new ColorSample(255, 255, 255, 100),
                new ColorSample(0x11, 0x22, 0x33, 128)
        ), recorder.colors);
        assertEquals(1, recorder.vertices);
        assertEquals(5, recorder.lastUv1U);
        assertEquals(10, recorder.lastUv1V);
        assertEquals(240, recorder.lastUv2U);
        assertEquals(240, recorder.lastUv2V);

        // 模拟 BakedModel 的标准四顶点 quad 提交，验证默认 putBulkData 也会缩放透明度。
        int[] quadData = new int[32];
        for (int i = 0; i < 4; i++) {
            quadData[i * 8 + 3] = 0xFFFFFFFF;
        }
        var quad = new BakedQuad(quadData, -1, Direction.NORTH, null, false);
        recorder.colors.clear();
        recorder.vertices = 0;
        consumer.putBulkData(new PoseStack().last(), quad, 1f, 0.5f, 0.25f, 1f, LightTexture.FULL_BRIGHT, 0);

        assertEquals(4, recorder.vertices);
        assertEquals(4, recorder.colors.size());
        for (var sample : recorder.colors) {
            assertEquals(255, sample.r());
            assertEquals(127, sample.g());
            assertEquals(63, sample.b());
            assertEquals(128, sample.a());
        }
    }

    @Test
    void selectFirstInteractableMatchesInteractBoxOrder() {
        var disabledDisplay = new Candidate("disabled", false, true);
        var emptyDisplay = new Candidate("empty", true, true);
        var secondEmpty = new Candidate("empty2", true, true);
        var occupiedDisplay = new Candidate("occupied", true, false);
        var seat = new Candidate("seat", true, false);

        assertNull(ItemDisplayPreview.selectFirstInteractable(
                List.<Candidate>of(), Candidate::interactable, Candidate::emptyDisplay));
        assertSame(emptyDisplay, ItemDisplayPreview.selectFirstInteractable(
                List.of(disabledDisplay, emptyDisplay, secondEmpty),
                Candidate::interactable, Candidate::emptyDisplay));
        assertNull(ItemDisplayPreview.selectFirstInteractable(
                List.of(disabledDisplay, occupiedDisplay, emptyDisplay),
                Candidate::interactable, Candidate::emptyDisplay));
        assertNull(ItemDisplayPreview.selectFirstInteractable(
                List.of(seat, emptyDisplay),
                Candidate::interactable, Candidate::emptyDisplay));
        assertNull(ItemDisplayPreview.selectFirstInteractable(
                List.of(disabledDisplay),
                Candidate::interactable, Candidate::emptyDisplay));
    }

    @Test
    void shouldWrapAsTranslucentFiltersSpecialBlendLayers() {
        assertTrue(ItemDisplayPreview.shouldWrapAsTranslucent("entity_solid"));
        assertTrue(ItemDisplayPreview.shouldWrapAsTranslucent("entity_cutout"));
        assertTrue(ItemDisplayPreview.shouldWrapAsTranslucent("entity_cutout_no_cull"));
        assertTrue(ItemDisplayPreview.shouldWrapAsTranslucent("entity_no_outline"));
        assertTrue(ItemDisplayPreview.shouldWrapAsTranslucent("custom_mod_gun_cutout"));

        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent(null));
        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent(""));
        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent("eyes"));
        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent("beacon_beam"));
        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent("entity_decal"));
        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent("entity_translucent"));
        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent("entity_translucent_emissive"));
        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent("glint"));
        assertFalse(ItemDisplayPreview.shouldWrapAsTranslucent("entity_glint_direct"));
    }

    @ParameterizedTest
    @CsvSource({"0.65, 166", "0.40, 102"})
    void translucentBufferRemapsRenderTypeAndWrapsConsumer(float scale, int expectedAlpha) {
        var remapped = new AtomicBoolean(false);
        var delegated = new AtomicBoolean(false);
        var recorder = new RecordingVertexConsumer();
        MultiBufferSource delegate = type -> {
            delegated.set(true);
            return recorder;
        };

        var proxy = ItemDisplayPreview.translucentBuffer(delegate, scale, type -> {
            remapped.set(true);
            return type;
        });
        VertexConsumer first = proxy.getBuffer(null);
        VertexConsumer second = proxy.getBuffer(null);
        assertSame(first, second);
        first.setColor(255, 255, 255, 255);

        assertTrue(remapped.get());
        assertTrue(delegated.get());
        assertEquals(List.of(new ColorSample(255, 255, 255, expectedAlpha)), recorder.colors);
    }
}
