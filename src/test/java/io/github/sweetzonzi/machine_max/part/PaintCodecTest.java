package io.github.sweetzonzi.machine_max.part;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehiclePaintPayload;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 涂装声明顺序、资源映射和编辑请求的编解码契约。 */
class PaintCodecTest {
    /**
     * 测试线程核对同键异图与各变体的初始色，并验证车体贴图映射在编解码往返后保持声明顺序。
     */
    @Test void preservesDeclaredOrderAndSeparatesKeysFromPaths() {
        var codec = VariantAttr.TEXTURES_CODEC;
        var hull = codec.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"paint.test.yellow":"example:hull/yellow.png","paint.test.black":"example:hull/black.png"}
                """)).getOrThrow();
        var door = codec.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"paint.test.black":"example:doors/black.png","paint.test.yellow":"example:doors/yellow.png"}
                """)).getOrThrow();
        assertEquals(hull.keySet(), door.keySet());
        assertNotEquals(hull.get("paint.test.yellow"), door.get("paint.test.yellow"));
        var decoded = codec.parse(JsonOps.INSTANCE, codec.encodeStart(JsonOps.INSTANCE, hull).getOrThrow()).getOrThrow();
        assertEquals(List.of("paint.test.yellow", "paint.test.black"), List.copyOf(decoded.keySet()));
        assertEquals("paint.test.black", door.keySet().iterator().next());
    }

    /**
     * 测试线程验证单贴图简写和多贴图键名、长度约束。
     */
    @Test void singleTextureShorthandAndBadKeys() {
        var codec = VariantAttr.TEXTURES_CODEC;
        var single = codec.parse(JsonOps.INSTANCE, JsonParser.parseString("\"example:fixed.png\"")).getOrThrow();
        assertEquals(List.of("default"), List.copyOf(single.keySet()));
        for (String key : List.of("default", "print.test.red", "paint.test.red.1", "paint.test.Red",
                "example:textures/part/a.png", "paint.test." + "a".repeat(128))) {
            var bad = JsonParser.parseString("{\"" + key + "\":\"example:red.png\",\"paint.test.blue\":\"example:blue.png\"}");
            assertTrue(codec.parse(JsonOps.INSTANCE, bad).isError(), key);
        }
    }

    /**
     * 测试线程核对会话与修改项往返，超长列表须在解码时拒绝。
     */
    @Test void editCodecBoundsAndSessionRoundTrip() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var edit = new VehiclePaintMenu.Edit(UUID.randomUUID(), "paint.test.green", "paint.test.sand");
            var request = new VehiclePaintPayload(2, UUID.randomUUID(), List.of(edit));
            VehiclePaintPayload.STREAM_CODEC.encode(buf, request);
            assertEquals(request, VehiclePaintPayload.STREAM_CODEC.decode(buf));
            buf.writeVarInt(2);
            buf.writeUUID(request.session());
            buf.writeVarInt(VehiclePaintMenu.MAX_EDITS + 1);
            assertThrows(DecoderException.class, () -> VehiclePaintPayload.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }
}
