package io.github.sweetzonzi.machine_max.probe;

import com.google.gson.JsonObject;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.GuidanceContext;
import io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance.PurePursuitGuidance;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.TrajectoryStep;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Locale;

/** 手工标定。读取本地内容包的外弹道，输出海平面、静止炮口、水平发射的数值表。 */
class ProjectileScaleProbe {
    @Test
    void ranges() throws IOException {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
        var previous = SimulationScale.current();
        try {
            System.out.println("ammo,K,range,launch,seconds,drop,retained_pct,speed");
            for (var file : ContentFiles.jsonTreeInEveryNamespace("projectiles")) {
                JsonObject content = ContentFiles.json(file);
                if (!content.has("external")) continue;
                var def = new JsonObject();
                def.add("external", content.get("external"));
                if (content.has("max_lifetime")) def.add("max_lifetime", content.get("max_lifetime"));
                // 只解码外弹道，命中数据和战斗部注册表不参与自由飞行。
                JsonObject terminal = new JsonObject();
                terminal.addProperty("base_damage", 0);
                terminal.addProperty("base_penetration", 0);
                def.add("terminal", terminal);
                var ammo = BallisticProjectileType.CODEC.codec().parse(JsonOps.INSTANCE, def).getOrThrow();
                var guidance = content.getAsJsonObject("guidance");
                var pursuit = guidance != null && "machine_max:pure_pursuit".equals(guidance.get("type").getAsString())
                        ? PurePursuitGuidance.CODEC.codec().parse(JsonOps.INSTANCE, guidance).getOrThrow() : null;
                for (int k : new int[]{1, 2, 3, 4}) {
                    SimulationScale.install(new SimulationScale(k));
                    for (int range : new int[]{32, 64, 128, 256, 384, 512}) {
                        sample(file.getFileName().toString(), ammo, pursuit, k, range);
                    }
                }
            }
        } finally {
            SimulationScale.install(previous);
        }
    }

    /** 以 100 Hz 推进，在目标纵向坐标处插值。制导弹跟踪同高静止目标。 */
    private static void sample(String name, BallisticProjectileType ammo, PurePursuitGuidance pursuit,
                               int k, int range) {
        float launch = ammo.muzzleSpeed(1, 0);
        float[] state = {0, 62, 0, launch, 0, 0};
        var command = new Vector3f();
        for (int i = 0; i < ammo.getMaxLifetimeTicks() * 5; i++) {
            float x = state[0], y = state[1], vx = state[3], vy = state[4];
            if (pursuit != null) {
                var context = new GuidanceContext(x, y, 0, vx, vy, 0, range, 62, 0,
                        ammo.getMass(), ammo.getRadius(), TrajectoryStep.NORMALIZED_DENSITY.getDensity(x, y, 0));
                if (!pursuit.computeAcceleration(context, command)) command.zero();
            }
            TrajectoryStep.step(x, y, 0, vx, vy, 0, i * .01f, ammo.getBallisticConfig(),
                    ammo.getThrustProfile(), TrajectoryStep.NORMALIZED_DENSITY, command.x, command.y, 0, .01f, state);
            if (!Float.isFinite(state[0])) throw new AssertionError(name);
            if (state[0] < range) continue;
            double f = (range - x) / (double) (state[0] - x);
            double speed = Math.hypot(vx + f * (state[3] - vx), vy + f * (state[4] - vy));
            System.out.printf(Locale.ROOT, "%s,%d,%d,%.3f,%.5f,%.5f,%.3f,%.3f%n",
                    name, k, range, launch, (i + f) * .01, 62 - y - f * (state[1] - y), 100 * speed / launch, speed);
            return;
        }
        System.out.printf(Locale.ROOT, "%s,%d,%d,%.3f,timeout,%.3f%n", name, k, range, launch, state[0]);
    }
}
