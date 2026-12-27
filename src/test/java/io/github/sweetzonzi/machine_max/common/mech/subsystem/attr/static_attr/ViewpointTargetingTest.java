package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ViewpointTargeting} 的独立能力开关与跨字段上限约束（{@code identify/lock <= search}）。
 */
class ViewpointTargetingTest {

    private static DataResult<ViewpointTargeting> parse(String json) {
        return ViewpointTargeting.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    @Test
    void capabilitiesAreIndependent() {
        ViewpointTargeting searchOnly = parse("{\"search_range\":500}").getOrThrow();
        assertFalse(searchOnly.canIdentify());
        assertFalse(searchOnly.canLock());

        ViewpointTargeting lockFarther = parse(
                "{\"search_range\":500,\"identify_range\":300,\"lock_range\":450}").getOrThrow();
        assertTrue(lockFarther.canIdentify());
        assertTrue(lockFarther.canLock());
    }

    @Test
    void rejectsIdentifyOrLockBeyondSearchRange() {
        var badIdentify = parse("{\"search_range\":100,\"identify_range\":101}");
        assertTrue(badIdentify.error().isPresent() && badIdentify.error().get().message().contains("identify_range"));
        var badLock = parse("{\"search_range\":100,\"lock_range\":101}");
        assertTrue(badLock.error().isPresent() && badLock.error().get().message().contains("lock_range"));
        assertThrows(IllegalArgumentException.class, () -> new ViewpointTargeting(100f, 101f, null, 0f, 1f));
    }
}
