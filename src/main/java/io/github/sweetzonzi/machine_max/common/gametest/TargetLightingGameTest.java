package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LightingSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.LightingSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightingSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetLighting;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 目标视觉照明在真实服务端关卡中的世界光采样与激活灯具开关、摧毁门禁。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TargetLightingGameTest {
    private static final String BATCH = "mmTargetLighting";
    private static final String TEMPLATE = "part_foundation";
    private static final AtomicInteger NEXT_ID = new AtomicInteger();

    private TargetLightingGameTest() {
    }

    private record Selection(RegularPartType type, String variant) {
    }

    private static Selection seatPart() {
        return PartDefinitions.regular(false).values().stream()
                .flatMap(type -> type.variants.entrySet().stream()
                        .filter(entry -> entry.getValue().subParts.values().stream()
                                .flatMap(sub -> sub.getSubsystems().values().stream())
                                .anyMatch(SeatSubsystemAttr.class::isInstance))
                        .map(entry -> new Selection(type, entry.getKey())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("内容包里没有带座椅子系统的普通部件"));
    }

    private static final class Lights {
        private final RegularPart part;
        private final VehicleCore vehicle;
        private final SubPart host;
        private final LightingSubsystem light;

        private Lights(RegularPart part, VehicleCore vehicle, SubPart host, LightingSubsystem light) {
            this.part = part;
            this.vehicle = vehicle;
            this.host = host;
            this.light = light;
        }

        private void cleanup() {
            if (ObjectManager.isVehicleRegistered(vehicle)) ObjectManager.removeVehicle(vehicle, false);
        }
    }

    private static Lights lights(GameTestHelper helper) {
        Selection selection = seatPart();
        BlockPos at = helper.absolutePos(new BlockPos(4, 20, 4));
        RegularPart part = PartFactory.createRegular(selection.type(), selection.variant(), helper.getLevel());
        part.setTransform(new Transform().setTranslation(new Vector3f(at.getX() + 0.5f, at.getY(), at.getZ() + 0.5f)));
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        // 未挂入物理世界的夹具没有 tick 更新形心；以同一姿态提交一次让载具真值点与实际部件位置一致。
        vehicle.setTransform(new Transform().setTranslation(new Vector3f(at.getX() + 0.5f, at.getY(), at.getZ() + 0.5f)));
        // 探针只验证自己的灯；型号原生灯具先关闭，避免不同座位宿主带来无关光源。
        for (var subsystem : part.getAllSubsystems()) {
            if (subsystem instanceof LightingSubsystem existing) existing.setActive(false);
        }
        SeatSubsystem seat = null;
        for (var subsystem : part.getAllSubsystems()) {
            if (subsystem instanceof SeatSubsystem found) {
                seat = found;
                break;
            }
        }
        if (seat == null) throw new AssertionError("夹具部件没有座位");
        SubPart host = seat.getSubPart();
        String locator = seat.attr.locator;
        int id = NEXT_ID.incrementAndGet();
        ResourceLocation definition = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID,
                "gametest_target_light_" + id);
        LightingSubsystemStaticAttr staticAttr = LightingSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                        "{\"light_type\":\"point\",\"range\":25.0,\"color\":[255,255,255],"
                                + "\"intensity\":120.0,\"near_radius\":0.5}")).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(definition, staticAttr);
        LightingSubsystemAttr attr;
        try {
            attr = new LightingSubsystemAttr(definition, locator, false);
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(definition, staticAttr);
        }
        LightingSubsystem light = new LightingSubsystem(host, "probe_target_light_" + id, attr);
        host.installSubsystem(light.getName(), light);
        if (!ObjectManager.registerVehicle(vehicle)) throw new AssertionError("照明夹具载具登记失败");
        return new Lights(part, vehicle, host, light);
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void activeLampLightsDarkTargetAndClosingOrDestroyingItRemovesContribution(GameTestHelper helper) {
        Lights fixture = lights(helper);
        ServerLevel level = helper.getLevel();
        long originalTime = level.getDayTime();
        fixture.light.setActive(false);
        level.setDayTime(18000L);
        helper.runAtTickTime(90, () -> level.setDayTime(originalTime));
        helper.startSequence()
                .thenIdle(2)
                .thenExecute(() -> {
                    Vec3 point = fixture.vehicle.point(1);
                    Vec3 viewer = point.add(5.0, 0.0, 0.0);
                    TargetLighting.Result off = TargetLighting.sample(level, fixture.vehicle, viewer, 0.0);
                    helper.assertTrue(fixture.light.snapshotLamp() == null, "关闭的灯不得进入公共快照");
                    helper.assertTrue(off.worldLightAverage() < 1.0,
                            "夜间开放天空应留下世界光暗度，实际 " + off.worldLightAverage());
                    helper.assertTrue(off.lightFactor() < 1.0, "无灯夜间获取距离应被照明系数收缩");

                    fixture.light.setActive(true);
                    helper.assertTrue(fixture.light.snapshotLamp() != null, "激活灯具应可取得公共快照");
                    TargetLighting.Result on = TargetLighting.sample(level, fixture.vehicle, viewer, 0.0);
                    helper.assertTrue(on.selfEmission() > 0.0, "目标自身激活灯具应贡献自发光");
                    helper.assertTrue(on.lampsAverage() > off.lampsAverage(), "激活车灯应提高采样点灯贡献");
                    helper.assertTrue(on.lightFactor() > off.lightFactor(), "点灯应扩大有效获取照明因子");

                    fixture.light.setActive(false);
                    TargetLighting.Result closed = TargetLighting.sample(level, fixture.vehicle, viewer, 0.0);
                    helper.assertTrue(fixture.light.snapshotLamp() == null, "再次关闭后快照门禁立即失效");
                    helper.assertTrue(Math.abs(closed.lightFactor() - off.lightFactor()) < 1.0e-12,
                            "关闭后不再有灯具贡献，不沿用客户端淡出尾光");

                    fixture.light.setActive(true);
                    fixture.light.setDurability(0f);
                    fixture.light.onTick();
                    helper.assertTrue(fixture.light.isDestroyed(), "耐久归零后灯子系统应进入已摧毁状态");
                    helper.assertTrue(fixture.light.snapshotLamp() == null, "已摧毁灯具不得进入公共快照");
                    TargetLighting.Result destroyed = TargetLighting.sample(level, fixture.vehicle, viewer, 0.0);
                    helper.assertTrue(Math.abs(destroyed.lightFactor() - off.lightFactor()) < 1.0e-12,
                            "摧毁后贡献应与从未点灯一致");
                    helper.assertTrue(Math.abs(destroyed.selfEmission() - off.selfEmission()) < 1.0e-12,
                            "摧毁后不得残留该灯的自发光贡献");
                })
                .thenExecute(() -> {
                    level.setDayTime(originalTime);
                    fixture.cleanup();
                    helper.succeed();
                });
    }
}
