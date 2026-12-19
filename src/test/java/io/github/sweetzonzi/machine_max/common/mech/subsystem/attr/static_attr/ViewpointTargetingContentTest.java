package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 静态读取实际内容包的摄像头与炮镜型号，核对可选 targeting 块与公共编解码结果一致。
 *
 * <p>遍历全部内容包的 subsystems 目录而不写死型号清单；新增或改档只要仍是合法静态配置，
 * 本测试就按同一口径读取，不固定包内设备数量或标定数值。</p>
 */
class ViewpointTargetingContentTest {

    @Test
    void everyFirstPartyCameraAndSightStaticConfigDecodesItsDeclaredTargeting() throws IOException {
        int viewpointFiles = 0;
        for (Path file : ContentFiles.jsonTreeInEveryNamespace("subsystems")) {
            JsonObject json = ContentFiles.json(file);
            JsonElement typeElement = json.get("type");
            if (typeElement == null) continue;
            String type = typeElement.getAsString();
            if (!type.equals("machine_max:camera") && !type.equals("machine_max:sight")) continue;
            viewpointFiles++;

            ViewpointTargeting declared = null;
            JsonElement targetingJson = json.get("targeting");
            if (targetingJson != null) {
                declared = ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, targetingJson)
                        .getOrThrow(error -> new AssertionError(
                                ContentFiles.describe(file) + ": " + error));
            }
            ViewpointTargeting decoded;
            if (type.equals("machine_max:camera")) {
                decoded = CameraSubsystemStaticAttr.CODEC.codec()
                        .parse(JsonOps.INSTANCE, json)
                        .getOrThrow(error -> new AssertionError(
                                ContentFiles.describe(file) + ": " + error))
                        .getTargeting();
            } else {
                decoded = SightSubsystemStaticAttr.CODEC.codec()
                        .parse(JsonOps.INSTANCE, json)
                        .getOrThrow(error -> new AssertionError(
                                ContentFiles.describe(file) + ": " + error))
                        .getTargeting();
            }
            if (targetingJson == null) {
                assertNull(decoded, ContentFiles.describe(file));
            } else {
                assertEquals(declared, decoded, ContentFiles.describe(file));
            }
        }
        assertTrue(viewpointFiles > 0, "内容包没有可读取的摄像头或炮镜型号，夹具失效");
    }

    @Test
    void bothViewpointCodecsRejectOutOfOrderTargetingFromContentJson() {
        JsonObject targeting = new JsonObject();
        targeting.addProperty("search_range", 10);
        targeting.addProperty("identify_range", 20);
        JsonObject invalid = new JsonObject();
        invalid.add("targeting", targeting);
        DataResult<CameraSubsystemStaticAttr> camera = CameraSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, invalid);
        DataResult<SightSubsystemStaticAttr> sight = SightSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, invalid);
        assertTrue(camera.error().isPresent());
        assertTrue(sight.error().isPresent());
        assertTrue(camera.error().get().message().contains("identify_range"));
        assertTrue(sight.error().get().message().contains("identify_range"));
    }

    @Test
    void everySeatStaticConfigDecodesItsOwnOptionalTargeting() throws IOException {
        int seats = 0;
        for (Path file : ContentFiles.jsonTreeInEveryNamespace("subsystems")) {
            JsonObject json = ContentFiles.json(file);
            JsonElement typeElement = json.get("type");
            if (typeElement == null || !typeElement.getAsString().equals("machine_max:seat")) continue;
            seats++;
            JsonElement targetingJson = json.get("targeting");
            ViewpointTargeting declared = targetingJson == null ? null
                    : ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, targetingJson)
                    .getOrThrow(error -> new AssertionError(ContentFiles.describe(file) + ": " + error));
            SeatSubsystemStaticAttr decoded = SeatSubsystemStaticAttr.CODEC.codec()
                    .parse(JsonOps.INSTANCE, json)
                    .getOrThrow(error -> new AssertionError(ContentFiles.describe(file) + ": " + error));
            assertEquals(declared, decoded.getTargeting(), ContentFiles.describe(file));
        }
        assertTrue(seats > 0, "内容包没有可读取的座位型号，夹具失效");
    }
}
