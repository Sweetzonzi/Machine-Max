package io.github.sweetzonzi.machine_max.common.mech.projectile;

import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.trajectory.ThrustProfile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType.ExternalProperties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ExternalProperties} 的装药总量校验与 {@link ExternalProperties#toThrustProfile()} 映射契约。
 */
class ProjectileThrustCodecTest {

    private static final String MINIMAL = "\"mass\": 26.0, \"base_velocity\": 50";

    private static DataResult<ExternalProperties> parse(String thrustField) {
        String json = "{" + MINIMAL + ", " + thrustField + "}";
        return ExternalProperties.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
    }

    @Test
    void checkPropellantRejectsNegativeAndOverMassTotals() {
        assertTrue(parse("\"thrust\": [{ \"force\": 2600.0, \"start\": 0.0, \"duration\": 1.0, \"propellant_mass\": -1.0 }]")
                .error().isPresent());
        assertTrue(parse("\"thrust\": [{ \"force\": 2600.0, \"start\": 0.0, \"duration\": 1.0, \"propellant_mass\": 26.0 }]")
                .error().isPresent());
        assertTrue(parse("""
                "thrust": [
                  { "force": 2600.0, "start": 0.0, "duration": 1.0, "propellant_mass": 14.0 },
                  { "force": 2600.0, "start": 2.0, "duration": 1.0, "propellant_mass": 14.0 }
                ]""").error().isPresent());
        assertTrue(parse("\"thrust\": [{ \"force\": 2600.0, \"start\": 0.0, \"duration\": 1.0, \"propellant_mass\": 25.9 }]")
                .error().isEmpty());
    }

    @Test
    void toThrustProfileMapsSegmentsAndPropellantMass() {
        ExternalProperties props = parse("""
                "thrust": [
                  { "force": 2600.0, "start": 0.1, "duration": 2.5, "propellant_mass": 2.0 },
                  { "force": 1800.0, "start": 8.0, "duration": 1.2 }
                ]""").getOrThrow();
        ThrustProfile profile = props.toThrustProfile();
        assertEquals(2, profile.segments().size());
        assertEquals(2600f, profile.segments().get(0).forceN(), 0f);
        assertEquals(0.1f, profile.segments().get(0).delaySeconds(), 1e-6f);
        assertEquals(2.5f, profile.segments().get(0).durationSeconds(), 0f);
        assertEquals(2.0f, profile.segments().get(0).massKg(), 0f);
        assertEquals(0f, profile.segments().get(1).massKg(), 0f);
    }
}
