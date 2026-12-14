package io.github.sweetzonzi.machine_max.client.render.post;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScreenSpaceLightBufferTest {
    @Test
    void occlusionBudgetOrderUsesPriorityThenProjectedSizeAndKeepsPayloadsTogether() {
        ScreenSpaceLightBuffer buffer = buffer(4);
        submit(buffer, 20, 1, 1);
        submit(buffer, 10, 1, 2);
        submit(buffer, 10, 3, 3);
        submit(buffer, 15, 2, 4);
        buffer.endFrame();

        int[] priorities = {10, 10, 15, 20};
        float[] radii = {3, 1, 2, 1};
        int[] identities = {3, 2, 4, 1};
        for (int slot = 0; slot < 4; slot++) {
            ScreenSpaceLightBuffer reference = buffer(1);
            submit(reference, priorities[slot], radii[slot], identities[slot]);
            reference.endFrame();
            assertSlotEquals(reference, buffer, slot);
        }
    }

    @Test
    void equalKeysPreserveArrivalOrderAfterCapacityReplacement() {
        ScreenSpaceLightBuffer buffer = buffer(3);
        submit(buffer, 20, 1, 1);
        submit(buffer, 10, 2, 2);
        submit(buffer, 10, 2, 3);
        submit(buffer, 5, 1, 4); // 置换最弱来源，最终排序应为 4、2、3。
        buffer.endFrame();
        assertEquals(3, buffer.count());
        assertEquals(4, buffer.colorIntensity()[3]);
        assertEquals(2, buffer.colorIntensity()[7]);
        assertEquals(3, buffer.colorIntensity()[11]);
    }

    @Test
    void replacementIntoAnEarlierSlotDoesNotOvertakeEqualKeys() {
        ScreenSpaceLightBuffer buffer = buffer(3);
        submit(buffer, 20, 1, 1);
        submit(buffer, 10, 2, 2);
        submit(buffer, 10, 2, 3);
        submit(buffer, 10, 2, 4);
        buffer.endFrame();
        assertEquals(2, buffer.colorIntensity()[3]);
        assertEquals(3, buffer.colorIntensity()[7]);
        assertEquals(4, buffer.colorIntensity()[11]);
    }

    @Test
    void programJsonDeclaresExactlyTheUploadedArrays() throws Exception {
        JsonObject program = JsonParser.parseString(Files.readString(Path.of(
                "src/main/resources/assets/machine_max/shaders/program/screen_space_light.json"))).getAsJsonObject();
        Map<String, Integer> declared = new HashMap<>();
        for (var element : program.getAsJsonArray("uniforms")) {
            JsonObject uniform = element.getAsJsonObject();
            declared.put(uniform.get("name").getAsString(), uniform.get("count").getAsInt());
        }
        // 容量从 JSON 自身反推（LightView 每槽 8 个分量）：这里核对的是名字与每槽分量的对应关系，
        // "JSON 容量与 Java CAPACITY 是否一致"由加载期的 verifyArrayCounts 直接拒绝整条链。
        int capacity = declared.get("LightView") / 8;
        float[][] arrays = new ScreenSpaceLightBuffer(capacity).gpuArrays();
        assertEquals(ScreenSpaceLightBuffer.ARRAY_UNIFORMS.length, arrays.length, "名字表与上传数组必须一一对应");
        for (int i = 0; i < arrays.length; i++) {
            String name = ScreenSpaceLightBuffer.ARRAY_UNIFORMS[i];
            assertEquals(arrays[i].length, declared.get(name), "程序 JSON 的数组长度必须等于上传数组的长度: " + name);
        }
    }

    /**
     * 验证点光与锥光均以端点保存，并由光源表恢复现有 GPU 槽位编码。
     */
    @Test
    void spotPacksAxisConeAndShapeIntoTheSlot() {
        ScreenSpaceLightBuffer buffer = buffer(1);
        buffer.beginSource(new ScreenSpaceLightSource() {
            public ResourceLocation id() { return ResourceLocation.parse("machine_max:test_spot"); }
            public int priority() { return 10; }
            public void collect(LightFrameContext frame, ScreenSpaceLightBuffer out) { }
        });
        ScreenSpaceLight spot = new ScreenSpaceLight();
        Vector3f coneStart = new Vector3f(0f, 0f, -20f);
        Vector3f coneEnd = new Vector3f(0f, 0f, 40f);
        spot.setSpot(coneStart, coneEnd, 30f, new Vector3f(1f, 1f, 1f), 90f, .92f, .80f,
                ScreenSpaceLight.OcclusionMode.NONE, .25f);
        coneStart.zero();
        coneEnd.zero();
        assertEquals(-20f, spot.startView().z, 1e-6f, "setter 复制轴线起点");
        assertEquals(40f, spot.endView().z, 1e-6f, "setter 复制轴线终点");
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.ACCEPTED, buffer.submit(spot),
                "锥光有 GPU 编码，不得按不支持拒绝");
        buffer.endFrame();
        assertEquals(1, buffer.count());

        float[] view = buffer.view();
        assertEquals(0f, view[4], 1e-6f, "照射方向 x");
        assertEquals(0f, view[5], 1e-6f, "照射方向 y");
        assertEquals(1f, view[6], 1e-6f, "不同长度轴线端点转换为单位照射方向");
        assertEquals(1f, view[7], 1e-6f, "形状位 1 表示锥光");
        assertEquals(-20f, view[2], 1e-6f, "锥光 GPU 中心取起点");
        assertEquals(30f, view[3], 1e-6f, "锥光影响半径仍独立保存");
        float[] aux = buffer.aux();
        assertEquals(.80f, aux[4], 1e-6f, "外半角余弦");
        assertEquals(.92f, aux[5], 1e-6f, "内半角余弦");

        ScreenSpaceLightBuffer point = buffer(1);
        submitAt(point, new Vector3f(0f, 0f, -20f));
        point.endFrame();
        assertEquals(0f, point.view()[7], 1e-6f, "球光的形状位是 0");
        assertEquals(-1f, point.aux()[4], 1e-6f, "球光不读外半角，写缺省值");
        assertEquals(1f, point.aux()[5], 1e-6f, "球光不读内半角，写缺省值");

        ScreenSpaceLight pointGeometry = new ScreenSpaceLight();
        Vector3f pointPosition = new Vector3f(2f, 3f, -4f);
        pointGeometry.setPoint(pointPosition, 2f, new Vector3f(1f), 1f,
                ScreenSpaceLight.OcclusionMode.NONE, 0f);
        pointPosition.zero();
        assertEquals(new Vector3f(2f, 3f, -4f), pointGeometry.startView(), "点光起点复制位置");
        assertEquals(pointGeometry.startView(), pointGeometry.endView(), "点光端点重合");
    }

    /**
     * 验证常规提交路径的单槽布局及胶囊包围球，包含点状成像参数的复位。
     */
    @Test
    void linePacksMidpointHalfSegmentAndConservativeInfluenceBound() {
        ScreenSpaceLightBuffer buffer = buffer(1);
        buffer.beginSource(ImpactLightSource.INSTANCE);
        ScreenSpaceLight line = new ScreenSpaceLight();
        // 复用写过光晕与星芒的载体，前一盏灯的参数不能泄漏到线光。
        line.setPoint(new Vector3f(), 2f, new Vector3f(1), 12f, ScreenSpaceLight.OcclusionMode.NONE, 0f);
        line.setGlow(12f, 1f);
        line.setGlare(1f);
        Vector3f lineStart = new Vector3f(-2f, 1f, -20f);
        Vector3f lineEnd = new Vector3f(4f, 3f, -20f);
        line.setLine(lineStart, lineEnd, 5f, new Vector3f(1f, .5f, .25f), 80f,
                ScreenSpaceLight.OcclusionMode.NONE, 0f);
        lineStart.zero();
        lineEnd.zero();
        assertEquals(-2f, line.startView().x, 1e-6f, "setter 复制线段起点");
        assertEquals(4f, line.endView().x, 1e-6f, "setter 复制线段终点");
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.ACCEPTED, buffer.submit(line));
        buffer.endFrame();

        assertEquals(1, buffer.count(), "一条线光占一个槽位");
        assertEquals(1f, buffer.view()[0], 1e-6f, "线段中点 x");
        assertEquals(2f, buffer.view()[1], 1e-6f, "线段中点 y");
        assertEquals(-20f, buffer.view()[2], 1e-6f, "线段中点 z");
        assertEquals(3f, buffer.view()[4], 1e-6f, "半线段向量 x");
        assertEquals(1f, buffer.view()[5], 1e-6f, "半线段向量 y");
        assertEquals(0f, buffer.view()[6], 1e-6f, "半线段向量 z");
        assertEquals(2f, buffer.view()[7], 1e-6f, "形状位 2 表示线光");
        float boundRadius = 5f + (float) Math.sqrt(10f);
        assertEquals(boundRadius * boundRadius, buffer.aux()[0], 1e-4f,
                "胶囊影响体以中点和半线段长度保守包围");
        assertEquals(0f, buffer.screen()[2], "线光不产生点状星芒");
        assertEquals(0f, buffer.aux()[2], "线光不产生点状光晕");
    }

    /**
     * 验证无贡献和非法线光不占槽，重合端点保留为可求值的零长度线段。
     */
    @Test
    void lineValidatesSurfaceOnlyParametersAndAcceptsCoincidentEndpoints() {
        ScreenSpaceLightBuffer buffer = buffer(1);
        buffer.beginSource(ImpactLightSource.INSTANCE);
        ScreenSpaceLight light = new ScreenSpaceLight();
        Vector3f start = new Vector3f(0f, 0f, -20f);
        Vector3f end = new Vector3f(3f, 0f, -20f);
        Vector3f white = new Vector3f(1f);
        var mode = ScreenSpaceLight.OcclusionMode.NONE;
        light.setLine(start, end, 0f, white, 1f, mode, 0f);
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.CULLED, buffer.submit(light));
        light.setLine(start, end, 1f, white, 1f, mode, 0f);
        light.setGlow(1f, 1f);
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.INVALID, buffer.submit(light));
        light.setLine(start, end, 1f, white, 1f, mode, 0f);
        light.setGlare(1f);
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.INVALID, buffer.submit(light));
        light.setLine(start, new Vector3f(Float.NaN, 0, 0), 1f, white, 1f, mode, 0f);
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.INVALID, buffer.submit(light));
        assertEquals(0, buffer.count());

        // 相同端点只让半段向量归零，影响半径依然有效。
        light.setLine(start, start, 2f, white, 1f, mode, 0f);
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.ACCEPTED, buffer.submit(light));
        assertArrayEquals(new float[]{0f, 0f, -20f, 2f, 0f, 0f, 0f, 2f}, buffer.view());
        assertEquals(4f, buffer.aux()[0]);
    }

    /**
     * 验证锥光端点重合时作为退化轴拒绝提交。
     */
    @Test
    void spotRejectsCoincidentEndpoints() {
        ScreenSpaceLightBuffer buffer = buffer(1);
        buffer.beginSource(ImpactLightSource.INSTANCE);
        ScreenSpaceLight light = new ScreenSpaceLight();
        Vector3f origin = new Vector3f(0f, 0f, -20f);
        light.setSpot(origin, new Vector3f(origin), 10f, new Vector3f(1f), 1f, .9f, .8f,
                ScreenSpaceLight.OcclusionMode.NONE, 0f);

        assertEquals(ScreenSpaceLightBuffer.SubmitResult.INVALID, buffer.submit(light));
        assertEquals(0, buffer.count());
    }

    /**
     * 验证两个独立采样后的端点被完整保留，即使线段中点位于视锥外。
     */
    @Test
    void lineUsesBothSampledEndpointsEvenWhenMidpointIsOffscreen() {
        ScreenSpaceLightBuffer buffer = buffer(1);
        buffer.beginSource(ImpactLightSource.INSTANCE);
        ScreenSpaceLight light = new ScreenSpaceLight();
        Vector3f start = new Vector3f(-1, 0, -10).lerp(new Vector3f(3, 0, -10), .25f);
        Vector3f end = new Vector3f(40, 2, -10).lerp(new Vector3f(56, 10, -10), .25f);
        light.setLine(start, end, 1f, new Vector3f(1f), 1f, ScreenSpaceLight.OcclusionMode.NONE, 0f);
        // 来源复用向量时，不得改写本次提交的端点。
        start.zero();
        end.zero();
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.ACCEPTED, buffer.submit(light));
        buffer.endFrame();
        assertArrayEquals(new float[]{22f, 2f, -10f, 1f, 22f, 2f, 0f, 2f}, buffer.view());
    }

    @Test
    void starBurstArmAndBrightnessAreDerivedOnTheCpu() {
        ScreenSpaceLightBuffer front = buffer(1);
        submitAt(front, new Vector3f(0f, 0f, -20f));
        front.endFrame();
        assertEquals(1, front.count());
        assertEquals(1920 * .5f, front.screen()[0], 1e-3, "光心投影 x 与片元公式同源");
        assertEquals(1080 * .5f, front.screen()[1], 1e-3, "光心投影 y 同样自下而上");
        assertTrue(front.screen()[2] > 0.5f, "臂长按表观照度与倍率派生");
        assertTrue(front.screen()[3] > 0f, "臂根亮度按倍率派生");

        ScreenSpaceLightBuffer behind = buffer(1);
        submitAt(behind, new Vector3f(0f, 0f, 0.02f));
        behind.endFrame();
        assertEquals(0f, behind.screen()[3], "光心在相机前向近裁面之前时没有星芒");
    }

    /** 提交一盏在指定视空间位置、倍率为 1 的球光：光晕与星芒都按标定值。 */
    private static void submitAt(ScreenSpaceLightBuffer buffer, Vector3f position) {
        buffer.beginSource(new ScreenSpaceLightSource() {
            public ResourceLocation id() { return ResourceLocation.parse("machine_max:test_glare"); }
            public int priority() { return 10; }
            public void collect(LightFrameContext frame, ScreenSpaceLightBuffer out) { }
        });
        ScreenSpaceLight light = new ScreenSpaceLight();
        light.setPoint(position, 1f, new Vector3f(1f, .9f, .8f), 90f,
                ScreenSpaceLight.OcclusionMode.NONE, .25f);
        light.setGlow(90f, 1f);
        light.setGlare(1f);
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.ACCEPTED, buffer.submit(light));
    }

    @Test
    void shadowBudgetUsesNominalRangeAndBrightnessAndIgnoresFading() {
        assertEquals(8, LightShadowBudget.samples(4f, 4f));
        assertEquals(8, LightShadowBudget.samples(5.1f, 3f));
        assertEquals(9, LightShadowBudget.samples(5.5f, 1f));
        assertEquals(11, LightShadowBudget.samples(4f, 8f));
        assertEquals(19, LightShadowBudget.samples(10f, 1f));
        assertEquals(32, LightShadowBudget.samples(16f, 60f));
        assertEquals(32, LightShadowBudget.samples(1f, 400f));
        ScreenSpaceLightBuffer out = buffer(1);
        submit(out, 1, 4f, 2); // 当前强度 2，标称强度 20
        assertEquals(18f, out.gpuArrays()[5][0]);
    }

    @Test
    void shadowSamplesIncreaseGraduallyAcrossRangeAndIntensity() {
        int byRange = 8, byIntensity = 8;
        for (int i = 1; i <= 640; i++) {
            int nextRange = LightShadowBudget.samples(i / 10f, 1f);
            int nextIntensity = LightShadowBudget.samples(1f, i / 10f);
            assertTrue(nextRange >= byRange && nextRange <= byRange + 1);
            assertTrue(nextIntensity >= byIntensity && nextIntensity <= byIntensity + 1);
            byRange = nextRange;
            byIntensity = nextIntensity;
        }
        assertEquals(32, byRange);
        assertEquals(32, byIntensity);
    }

    private static ScreenSpaceLightBuffer buffer(int capacity) {
        LightFrameContext frame = new LightFrameContext();
        frame.update(null, Vec3.ZERO, new Matrix4f(), new Matrix4f(), 1920, 1080, 900, 128, 0);
        ScreenSpaceLightBuffer buffer = new ScreenSpaceLightBuffer(capacity);
        buffer.beginFrame(frame, 1);
        return buffer;
    }

    private static void submit(ScreenSpaceLightBuffer buffer, int priority, float radius, int identity) {
        buffer.beginSource(new ScreenSpaceLightSource() {
            public ResourceLocation id() { return ResourceLocation.parse("machine_max:test_" + identity); }
            public int priority() { return priority; }
            public void collect(LightFrameContext frame, ScreenSpaceLightBuffer out) { }
        });
        ScreenSpaceLight light = new ScreenSpaceLight();
        light.setPoint(new Vector3f(0, 0, -20), radius,
                new Vector3f(identity * .1f, .2f, .3f), identity,
                identity % 2 == 0 ? ScreenSpaceLight.OcclusionMode.NONE : ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH,
                identity * .05f);
        light.setNearRadius(.1f + identity * .1f);
        light.setGlow(identity * 10, identity * .2f);
        light.setGlare(identity * .3f);
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.ACCEPTED, buffer.submit(light));
    }

    private static void assertSlotEquals(ScreenSpaceLightBuffer reference, ScreenSpaceLightBuffer actual, int slot) {
        float[][] expected = reference.gpuArrays();
        float[][] received = actual.gpuArrays();
        int[] widths = {8, 4, 4, 6, 2, 1};
        for (int field = 0; field < widths.length; field++) for (int k = 0; k < widths[field]; k++) {
            assertEquals(expected[field][k], received[field][slot * widths[field] + k], "上传字段必须与排序后的光源保持配对");
        }
    }
}
