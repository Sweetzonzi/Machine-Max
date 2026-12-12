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

    @Test
    void spotPacksAxisConeAndShapeIntoTheSlot() {
        ScreenSpaceLightBuffer buffer = buffer(1);
        buffer.beginSource(new ScreenSpaceLightSource() {
            public ResourceLocation id() { return ResourceLocation.parse("machine_max:test_spot"); }
            public int priority() { return 10; }
            public void collect(LightFrameContext frame, ScreenSpaceLightBuffer out) { }
        });
        ScreenSpaceLight spot = new ScreenSpaceLight();
        spot.setSpot(new Vector3f(0f, 0f, -20f), 30f, new Vector3f(1f, 1f, 1f), 90f,
                new Vector3f(0f, 0f, 1f), .92f, .80f,
                ScreenSpaceLight.OcclusionMode.NONE, .25f);
        assertEquals(ScreenSpaceLightBuffer.SubmitResult.ACCEPTED, buffer.submit(spot),
                "锥光有 GPU 编码，不得按不支持拒绝");
        buffer.endFrame();
        assertEquals(1, buffer.count());

        float[] view = buffer.view();
        assertEquals(0f, view[4], 1e-6f, "照射方向 x");
        assertEquals(0f, view[5], 1e-6f, "照射方向 y");
        assertEquals(1f, view[6], 1e-6f, "照射方向 z");
        assertEquals(1f, view[7], 1e-6f, "形状位 1 表示锥光");
        float[] aux = buffer.aux();
        assertEquals(.80f, aux[4], 1e-6f, "外半角余弦");
        assertEquals(.92f, aux[5], 1e-6f, "内半角余弦");

        ScreenSpaceLightBuffer point = buffer(1);
        submitAt(point, new Vector3f(0f, 0f, -20f));
        point.endFrame();
        assertEquals(0f, point.view()[7], 1e-6f, "球光的形状位是 0");
        assertEquals(-1f, point.aux()[4], 1e-6f, "球光不读外半角，写缺省值");
        assertEquals(1f, point.aux()[5], 1e-6f, "球光不读内半角，写缺省值");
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
        float[][] expected = {reference.view(), reference.colorIntensity(), reference.screen(),
                reference.aux(), reference.occlusion()};
        float[][] received = {actual.view(), actual.colorIntensity(), actual.screen(),
                actual.aux(), actual.occlusion()};
        int[] widths = {8, 4, 4, 6, 2};
        for (int field = 0; field < widths.length; field++) for (int k = 0; k < widths[field]; k++) {
            assertEquals(expected[field][k], received[field][slot * widths[field] + k], "上传字段必须与排序后的光源保持配对");
        }
    }
}
