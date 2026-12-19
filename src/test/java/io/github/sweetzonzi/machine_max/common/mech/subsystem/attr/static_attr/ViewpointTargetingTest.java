package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 视点目标获取配置的解码矩阵：缺省能力、独立开关、数值边界与字段级错误定位。
 */
class ViewpointTargetingTest {

    private static DataResult<ViewpointTargeting> parse(String json) {
        return ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    private static DataResult<ViewpointTargeting> parseNumber(String field, Number value) {
        JsonObject object = new JsonObject();
        object.addProperty(field, value);
        return ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, object);
    }

    private static ViewpointTargeting accepted(DataResult<ViewpointTargeting> result) {
        return result.result().orElseThrow(() ->
                new AssertionError(result.error().map(DataResult.Error::message).orElse("decode failed")));
    }

    private static String rejected(DataResult<ViewpointTargeting> result, String expectedField) {
        assertTrue(result.result().isEmpty(), "非法配置不应解出对象: " + expectedField);
        String message = result.error().orElseThrow().message();
        assertNotNull(message);
        assertTrue(message.contains(expectedField),
                () -> "错误信息应定位字段 " + expectedField + "，实际为: " + message);
        return message;
    }

    @Test
    void missingTargetingBlockMakesPureObservationForBothCodecs() {
        CameraSubsystemStaticAttr camera = CameraSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();
        SightSubsystemStaticAttr sight = SightSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();

        assertNull(camera.getTargeting());
        assertNull(sight.getTargeting());
        JsonObject encodedCamera = CameraSubsystemStaticAttr.CODEC.codec()
                .encodeStart(JsonOps.INSTANCE, camera).getOrThrow().getAsJsonObject();
        JsonObject encodedSight = SightSubsystemStaticAttr.CODEC.codec()
                .encodeStart(JsonOps.INSTANCE, sight).getOrThrow().getAsJsonObject();
        assertFalse(encodedCamera.has("targeting"));
        assertFalse(encodedSight.has("targeting"));
    }

    @Test
    void searchOnlyConfigCanSearchButNeitherIdentifyNorLock() {
        ViewpointTargeting targeting = accepted(parse("{\"search_range\":500}"));

        assertEquals(500.0f, targeting.searchRange());
        assertNull(targeting.identifyRange());
        assertNull(targeting.lockRange());
        assertEquals(0.0f, targeting.nightVision());
        assertFalse(targeting.canIdentify());
        assertFalse(targeting.canLock());
    }

    @Test
    void identifyAndLockAreIndependentOfEachOther() {
        ViewpointTargeting identifyOnly = accepted(parse(
                "{\"search_range\":500,\"identify_range\":400}"));
        assertTrue(identifyOnly.canIdentify());
        assertFalse(identifyOnly.canLock());
        assertEquals(400.0f, identifyOnly.identifyRange());

        ViewpointTargeting lockOnly = accepted(parse(
                "{\"search_range\":500,\"lock_range\":450}"));
        assertFalse(lockOnly.canIdentify());
        assertTrue(lockOnly.canLock());
        assertEquals(450.0f, lockOnly.lockRange());

        ViewpointTargeting identifyFarther = accepted(parse(
                "{\"search_range\":500,\"identify_range\":450,\"lock_range\":300}"));
        assertEquals(450.0f, identifyFarther.identifyRange());
        assertEquals(300.0f, identifyFarther.lockRange());

        ViewpointTargeting lockFarther = accepted(parse(
                "{\"search_range\":500,\"identify_range\":300,\"lock_range\":450}"));
        assertEquals(300.0f, lockFarther.identifyRange());
        assertEquals(450.0f, lockFarther.lockRange());
    }

    @Test
    void rangesMayEqualSearchAndEachOtherAndNightVisionUsesClosedUnitRange() {
        ViewpointTargeting equal = accepted(parse(
                "{\"search_range\":500,\"identify_range\":500,\"lock_range\":500,\"night_vision\":1}"));
        assertEquals(500.0f, equal.searchRange());
        assertEquals(500.0f, equal.identifyRange());
        assertEquals(500.0f, equal.lockRange());
        assertEquals(1.0f, equal.nightVision());

        ViewpointTargeting zeroNightVision = accepted(parse(
                "{\"search_range\":10,\"night_vision\":0}"));
        assertEquals(0.0f, zeroNightVision.nightVision());
    }

    @Test
    void targetingRoundTripsThroughJsonAndBothViewpointCodecs() {
        String targetingJson = """
                {
                  "search_range": 800.0,
                  "identify_range": 640.0,
                  "lock_range": 480.0,
                  "night_vision": 0.45
                }
                """;
        ViewpointTargeting direct = accepted(parse(targetingJson));
        JsonObject encoded = ViewpointTargeting.CODEC.encodeStart(JsonOps.INSTANCE, direct)
                .getOrThrow().getAsJsonObject();
        assertEquals(direct, accepted(ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, encoded)));

        for (String type : new String[]{"machine_max:camera", "machine_max:sight"}) {
            String json = "{\"type\":\"" + type + "\",\"targeting\":"
                    + targetingJson.replace('\n', ' ') + "}";
            JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
            if (type.equals("machine_max:camera")) {
                CameraSubsystemStaticAttr camera = CameraSubsystemStaticAttr.CODEC.codec()
                        .parse(JsonOps.INSTANCE, parsed).getOrThrow();
                assertEquals(direct, camera.getTargeting());
                JsonObject roundTrip = CameraSubsystemStaticAttr.CODEC.codec()
                        .encodeStart(JsonOps.INSTANCE, camera).getOrThrow().getAsJsonObject();
                assertEquals(direct, accepted(ViewpointTargeting.CODEC.parse(
                        JsonOps.INSTANCE, roundTrip.getAsJsonObject("targeting"))));
            } else {
                SightSubsystemStaticAttr sight = SightSubsystemStaticAttr.CODEC.codec()
                        .parse(JsonOps.INSTANCE, parsed).getOrThrow();
                assertEquals(direct, sight.getTargeting());
                JsonObject roundTrip = SightSubsystemStaticAttr.CODEC.codec()
                        .encodeStart(JsonOps.INSTANCE, sight).getOrThrow().getAsJsonObject();
                assertEquals(direct, accepted(ViewpointTargeting.CODEC.parse(
                        JsonOps.INSTANCE, roundTrip.getAsJsonObject("targeting"))));
            }
        }
    }

    @Test
    void missingSearchRangeIsRejectedEvenWhenOtherFieldsArePresent() {
        rejected(parse("{}"), "search_range");
        rejected(parse("{\"identify_range\":100}"), "search_range");
        rejected(parse("{\"lock_range\":100}"), "search_range");
        rejected(parse("{\"night_vision\":0.5}"), "search_range");
    }

    @Test
    void searchRangeMustBeFiniteAndPositive() {
        for (Number invalid : new Number[]{0, -1, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY}) {
            rejected(parseNumber("search_range", invalid), "search_range");
        }
    }

    @Test
    void identifyRangeMustBeFinitePositiveAndNoFartherThanSearch() {
        for (Number invalid : new Number[]{0, -1, 101, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY}) {
            JsonObject object = new JsonObject();
            object.addProperty("search_range", 100);
            object.addProperty("identify_range", invalid);
            rejected(ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, object), "identify_range");
        }
    }

    @Test
    void lockRangeMustBeFinitePositiveAndNoFartherThanSearch() {
        for (Number invalid : new Number[]{0, -1, 101, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY}) {
            JsonObject object = new JsonObject();
            object.addProperty("search_range", 100);
            object.addProperty("lock_range", invalid);
            rejected(ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, object), "lock_range");
        }
    }

    @Test
    void invalidIdentifyDoesNotNeedAnInvalidLockToBeLocated() {
        rejected(parse("{\"search_range\":100,\"identify_range\":200,\"lock_range\":50}"),
                "identify_range");
        rejected(parse("{\"search_range\":100,\"identify_range\":50,\"lock_range\":200}"),
                "lock_range");
        accepted(parse("{\"search_range\":100,\"identify_range\":50}"));
        accepted(parse("{\"search_range\":100,\"lock_range\":50}"));
    }

    @Test
    void nightVisionMustBeFiniteWithinUnitInterval() {
        for (Number invalid : new Number[]{-0.01, 1.01, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY}) {
            JsonObject object = new JsonObject();
            object.addProperty("search_range", 100);
            object.addProperty("night_vision", invalid);
            rejected(ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, object), "night_vision");
        }
    }

    @Test
    void viewpointCodecsSurfaceInvalidTargetingFields() {
        DataResult<CameraSubsystemStaticAttr> camera = CameraSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                        "{\"targeting\":{\"search_range\":100,\"lock_range\":120}}"));
        DataResult<SightSubsystemStaticAttr> sight = SightSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                        "{\"targeting\":{\"search_range\":0}}"));
        assertTrue(camera.error().isPresent());
        assertTrue(camera.error().get().message().contains("lock_range"));
        assertTrue(sight.error().isPresent());
        assertTrue(sight.error().get().message().contains("search_range"));
    }

    @Test
    void directConstructionEnforcesTheSameRules() {
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(0f, null, null, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(Float.NaN, null, null, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(100f, 101f, null, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(100f, null, 101f, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(100f, null, null, -0.1f));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(100f, null, null, 1.1f));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(100f, Float.POSITIVE_INFINITY, null, 0f));
        assertNotNull(new ViewpointTargeting(100f, 80f, 60f, 0.5f));
    }

    @Test
    void referenceSilhouetteAreaDefaultsToTwoAndDecodesExplicitValues() {
        ViewpointTargeting omitted = accepted(parse("{\"search_range\":500}"));
        assertEquals(2.0f, omitted.referenceSilhouetteArea());
        assertEquals(2.0f, new ViewpointTargeting(500f, null, null, 0f).referenceSilhouetteArea());

        ViewpointTargeting explicit = accepted(parse(
                "{\"search_range\":500,\"identify_range\":400,\"lock_range\":300,"
                        + "\"night_vision\":0.25,\"reference_silhouette_area\":1.5}"));
        assertEquals(1.5f, explicit.referenceSilhouetteArea());
        assertEquals(500.0f, explicit.searchRange());
        JsonObject encoded = ViewpointTargeting.CODEC.encodeStart(JsonOps.INSTANCE, explicit)
                .getOrThrow().getAsJsonObject();
        assertEquals(1.5f, encoded.get("reference_silhouette_area").getAsFloat());
        assertEquals(explicit, accepted(ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, encoded)));
    }

    @Test
    void referenceSilhouetteAreaMustBeFiniteAndPositive() {
        for (Number invalid : new Number[]{0, -1, -0.01f, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY}) {
            JsonObject object = new JsonObject();
            object.addProperty("search_range", 100);
            object.addProperty("reference_silhouette_area", invalid);
            rejected(ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, object), "reference_silhouette_area");
        }
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(100f, null, null, 0f, 0f));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(100f, null, null, 0f, -2f));
        assertThrows(IllegalArgumentException.class,
                () -> new ViewpointTargeting(100f, null, null, 0f, Float.NaN));
        assertNotNull(new ViewpointTargeting(100f, null, null, 0f, 0.25f));
    }

    @Test
    void seatCodecAcceptsOptionalOwnTargetingAndRejectsInvalidBlocks() {
        SeatSubsystemStaticAttr pure = SeatSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).getOrThrow();
        assertNull(pure.getTargeting());
        JsonObject pureEncoded = SeatSubsystemStaticAttr.CODEC.codec()
                .encodeStart(JsonOps.INSTANCE, pure).getOrThrow().getAsJsonObject();
        assertFalse(pureEncoded.has("targeting"));

        SeatSubsystemStaticAttr capable = SeatSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                        "{\"targeting\":{\"search_range\":256,\"identify_range\":192,"
                                + "\"lock_range\":128,\"night_vision\":0.25,"
                                + "\"reference_silhouette_area\":20}}")).getOrThrow();
        assertEquals(new ViewpointTargeting(256f, 192f, 128f, 0.25f, 20f), capable.getTargeting());

        DataResult<SeatSubsystemStaticAttr> invalid = SeatSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                        "{\"targeting\":{\"search_range\":100,\"lock_range\":120}}"));
        assertTrue(invalid.error().isPresent());
        assertTrue(invalid.error().get().message().contains("lock_range"));
    }
}
