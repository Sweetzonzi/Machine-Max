package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.SeatSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetTypes.EntityIdentity;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashSet;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SeatTargetSoundTest {
    /** 测试主线程初始化座椅型号依赖的注册表。 */
    @BeforeAll
    static void registerBus() {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
    }

    /** 测试主线程核对普通座位的两条默认提示音可在内容包中直接解析。 */
    @Test
    void defaultsAreDistinctRegisteredEvents() throws IOException {
        var defaults = decode("{}").sounds;
        assertEquals(defaults, decode("{\"sounds\":{}}").sounds);
        assertNotEquals(defaults.targetLocked(), defaults.targetLost());
        var events = new HashSet<ResourceLocation>();
        for (var file : ContentFiles.jsonInEveryNamespace("sounds")) {
            if (!file.getFileName().toString().equals("sounds.json")) continue;
            String namespace = file.getParent().getParent().getFileName().toString();
            for (String key : ContentFiles.json(file).keySet()) {
                events.add(ResourceLocation.fromNamespaceAndPath(namespace, key));
            }
        }
        assertTrue(events.contains(defaults.targetLocked()), defaults.targetLocked()::toString);
        assertTrue(events.contains(defaults.targetLost()), defaults.targetLost()::toString);
    }

    /** 测试主线程验证单项覆盖、生命周期音效与资源 ID 字符串的往返编码。 */
    @Test
    void overridesAreIndependentAndKeepLifecycleSounds() {
        var model = decode("""
                {"sounds":{"on_activate":{"sound_id":"probe:start","range":8},"target_locked":"probe:lock"}}
                """);
        assertEquals(ResourceLocation.parse("probe:lock"), model.sounds.targetLocked());
        assertEquals(decode("{}").sounds.targetLost(), model.sounds.targetLost());
        assertEquals(ResourceLocation.parse("probe:start"), model.getSoundAttr().onActivated().getLocation());
        var encoded = SeatSubsystemStaticAttr.CODEC.codec().encodeStart(JsonOps.INSTANCE, model).getOrThrow();
        assertEquals("probe:lock", encoded.getAsJsonObject().getAsJsonObject("sounds").get("target_locked").getAsString());
        var roundTrip = decode(encoded.toString());
        assertEquals(model.sounds.targetLocked(), roundTrip.sounds.targetLocked());
        assertEquals(8f, roundTrip.getSoundAttr().onActivated().getRange(1f));
        var muted = decode("{\"sounds\":{\"target_lost\":\"minecraft:intentionally_empty\"}}");
        assertEquals(ResourceLocation.parse("minecraft:intentionally_empty"), muted.sounds.targetLost());
        assertEquals(decode("{}").sounds.targetLocked(), muted.sounds.targetLocked());
    }

    /** 测试主线程验证服务端确认的目标身份决定提示音，重复身份和持续空锁静音。 */
    @Test
    void confirmedIdentityChangesSelectOneCueWithoutResolvingEntities() {
        var sounds = decode("""
                {"sounds":{"target_locked":"probe:lock","target_lost":"probe:lost"}}
                """).sounds;
        Optional<TargetIdentity> none = Optional.empty();
        Optional<TargetIdentity> first = Optional.of(new EntityIdentity(12));
        Optional<TargetIdentity> second = Optional.of(new EntityIdentity(13));
        assertTrue(sounds.targetCue(none, none).isEmpty());
        assertEquals(ResourceLocation.parse("probe:lock"), sounds.targetCue(none, first).orElseThrow());
        assertTrue(sounds.targetCue(first, Optional.of(new EntityIdentity(12))).isEmpty());
        assertEquals(ResourceLocation.parse("probe:lock"), sounds.targetCue(first, second).orElseThrow());
        assertEquals(ResourceLocation.parse("probe:lost"), sounds.targetCue(second, none).orElseThrow());
    }

    /** 测试主线程验证目标提示音字段拒绝空间音效对象和非法资源位置。 */
    @Test
    void rejectsNestedSoundAndInvalidId() {
        var codec = SeatSubsystemStaticAttr.CODEC.codec();
        assertTrue(codec.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"sounds":{"target_locked":{"sound_id":"probe:lock"}}}
                """)).isError());
        assertTrue(codec.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"sounds":{"target_lost":"NOT AN ID"}}
                """)).isError());
    }

    /**
     * 测试主线程解码座位型号。
     *
     * @param json 座位静态配置
     * @return 解码成功的型号，失败时抛出编解码错误
     */
    private static SeatSubsystemStaticAttr decode(String json) {
        return SeatSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
    }
}
