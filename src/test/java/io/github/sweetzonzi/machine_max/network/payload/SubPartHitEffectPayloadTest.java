package io.github.sweetzonzi.machine_max.network.payload;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import net.minecraft.world.phys.Vec3;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitDecalStyle;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 命中表现包的线格式契约。
 *
 * <p>{@link SubPartHitEffectPayload#MAX_ENTRIES} 是解码端的硬边界：解码端超限直接判畸形包，
 * 客户端随即断开连接。因此服务端按上限分片，
 * 这里固定"上限本身可以通过、上限加一条必须失败"。</p>
 */
class SubPartHitEffectPayloadTest {

    private static SubPartHitEffectPayload.Entry entry(int hitBoxKey, boolean penetrated, float offset) {
        return new SubPartHitEffectPayload.Entry(hitBoxKey, new Vec3(offset, offset + 0.5f, offset - 0.5f), new Vec3(0f, 0f, -1f),
                penetrated, false, 0, 0f, SubPartHitEffectPayload.Feedback.NONE, false, false, null);
    }

    /** 构造 n 条互不相同的条目，模拟一次霰弹或一次殉爆在同一子部件上累积的命中点。 */
    private static List<SubPartHitEffectPayload.Entry> entries(int count) {
        List<SubPartHitEffectPayload.Entry> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(entry(i, (i & 1) == 0, i));
        }
        return list;
    }

    /**
     * 一轮编码解码后字段原样还原，击穿、履带吸收与投射物身份三者各自独立。
     *
     * <p>投射物 id 只在击穿那一条上出现，正是为了固定"标志位与后随字段成对"：漏写后随的
     * {@code writeVarInt} 会让后面的条目整体错位，而这种错位在单条条目上看不出来。</p>
     */
    @Test
    void roundTripsEveryEntryField() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SubPartHitEffectPayload payload = new SubPartHitEffectPayload(0x2A1,
                    List.of(new SubPartHitEffectPayload.Entry(5, new Vec3(1.25f, 1.75f, 0.75f), new Vec3(0f, 0f, -1f),
                true, false, 0x5EC7, 0f, SubPartHitEffectPayload.Feedback.NONE, false, false, null),
                            new SubPartHitEffectPayload.Entry(6, new Vec3(-3f, 0f, 7.5f), new Vec3(0f, 1f, 0f),
                false, true, 0, 0.375f, SubPartHitEffectPayload.Feedback.NONE, false, false, null),
                            // 击穿但没有投射物身份：没有可播的弹种命中音，客户端按材质取音
                            entry(9, true, 4f)));
            SubPartHitEffectPayload.STREAM_CODEC.encode(buffer, payload);
            assertEquals(payload, SubPartHitEffectPayload.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    /** 装满一整批的包仍能往返：上限是包含边界。 */
    @Test
    void roundTripsAFullBatchAtTheBound() {
        List<SubPartHitEffectPayload.Entry> full = entries(SubPartHitEffectPayload.MAX_ENTRIES);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            SubPartHitEffectPayload.STREAM_CODEC.encode(buffer, new SubPartHitEffectPayload(7, full));
            assertEquals(full, SubPartHitEffectPayload.STREAM_CODEC.decode(buffer).entries());
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    /** 解码端的条目上限是硬边界：超一条即判畸形包，不静默截断。 */
    @Test
    void decoderRejectsCountAboveTheBound() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buffer.writeVarInt(7);
            buffer.writeVarInt(SubPartHitEffectPayload.MAX_ENTRIES + 1);
            assertThrows(DecoderException.class,
                    () -> SubPartHitEffectPayload.STREAM_CODEC.decode(buffer));
        } finally {
            buffer.release();
        }
    }

    /** 无击穿、无音效的命中携带弹丸编号，反馈复用一个标志字节。 */
    @Test
    void personalFlagsDoNotGrowNormalEntries() {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var feedback : SubPartHitEffectPayload.Feedback.values()) {
                var contact = new SubPartHitEffectPayload.Entry(7, new Vec3(1, 2, 3), new Vec3(0, 1, 0),
                false, true, 500, 0, feedback, true, true, null);
                var direct = new SubPartHitEffectPayload(42, List.of(contact), true);
                SubPartHitEffectPayload.STREAM_CODEC.encode(buffer, direct);
                int length = buffer.readableBytes();
                assertEquals(direct, SubPartHitEffectPayload.STREAM_CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                var shared = new SubPartHitEffectPayload(42, List.of(contact.publicEffect()));
                SubPartHitEffectPayload.STREAM_CODEC.encode(buffer, shared);
                assertEquals(length - 1, buffer.readableBytes());
                assertEquals(shared, SubPartHitEffectPayload.STREAM_CODEC.decode(buffer));
                assertEquals(500, shared.entries().getFirst().projectileId());
                assertEquals(SubPartHitEffectPayload.Feedback.NONE, shared.entries().getFirst().feedback());
            }
        } finally {
            buffer.release();
        }
    }

    /** 同弹同点的两次扣血只呈现一次，保留击穿来向、最强反馈和光照。 */
    @Test
    void splitProjectileContactsCombineOnlyAtTheSamePoint() {
        var normal = new SubPartHitEffectPayload.Entry(1, new Vec3(0, .5f, -.5f), new Vec3(0, 1, 0),
                false, false, 0, .5f, SubPartHitEffectPayload.Feedback.DISABLED, false, true, null);
        var through = new SubPartHitEffectPayload.Entry(1, new Vec3(0, .5f, -.5f), new Vec3(8, -9, 0),
                true, false, 0, .2f, SubPartHitEffectPayload.Feedback.DAMAGED, false, false, null);
        var combined = normal.combineContact(through);
        assertNotNull(combined);
        assertEquals(through.combineContact(normal), combined);
        assertEquals(SubPartHitEffectPayload.Feedback.DISABLED, combined.feedback());
        assertEquals(8, combined.spray().x);
        assertEquals(-9, combined.spray().y);
        assertEquals(64 / 127f, combined.flashStrength());
        assertTrue(combined.penetrated());
        assertFalse(combined.ricochet());
        assertNull(normal.combineContact(entry(1, false, .1f)));
        assertNull(normal.combineContact(entry(2, false, 0)));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var payload = new SubPartHitEffectPayload(77, List.of(combined));
            SubPartHitEffectPayload.STREAM_CODEC.encode(buffer, payload);
            int bytes = buffer.readableBytes();
            assertEquals(payload, SubPartHitEffectPayload.STREAM_CODEC.decode(buffer));
            SubPartHitEffectPayload.STREAM_CODEC.encode(buffer, new SubPartHitEffectPayload(77, List.of(combined.publicEffect())));
            assertEquals(bytes, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    /** 同批有两位射手，近处一次收齐，远处只收自己的回放，其他人没有私有标记。 */
    @Test
    void mixedShootersOnlySeeTheirOwnResults() {
        Object a = new Object(), b = new Object(), observer = new Object();
        var first = new SubPartHitEffectPayload.Entry(3, new Vec3(0, 1, 2), new Vec3(0, 1, 0),
                false, false, 77, 0, SubPartHitEffectPayload.Feedback.CONTACT, false, true, null);
        var second = new SubPartHitEffectPayload.Entry(4, new Vec3(0, 1, 2), new Vec3(0, 1, 0),
                true, false, 0, 0, SubPartHitEffectPayload.Feedback.DISABLED, true, false, null);
        var entries = List.of(first, second, first);
        var owners = List.of(a, b, a);
        var shared = new SubPartHitEffectPayload(1, entries.stream().map(SubPartHitEffectPayload.Entry::publicEffect).toList());
        var near = shared.forRecipient(entries, owners, a, true);
        assertNotNull(near);
        assertFalse(near.replayOnly());
        assertEquals(List.of(first, second.publicEffect(), first), near.entries());
        var far = shared.forRecipient(entries, owners, b, false);
        assertNotNull(far);
        assertTrue(far.replayOnly());
        assertEquals(List.of(second), far.entries());
        assertSame(shared, shared.forRecipient(entries, owners, observer, true));
        assertNull(shared.forRecipient(entries, owners, observer, false));
    }

    /** 测试线程验证留痕和跳弹对观察者可见，常见短编号条目只写一次局部几何。 */
    @Test
    void compactLocalContactSurvivesPublicFilteringAndQuantization() {
        var point = new Vec3(.12345, -2.333, 5.5);
        var incoming = new Vec3(-3, .1, -5).normalize();
        var normal = new Vec3(1, -.2, .1).normalize();
        var local = HitDecal.Contact.freeze(point, incoming, normal);
        assertTrue(point.distanceTo(local.pointLocal()) < .001);
        assertTrue(incoming.distanceTo(local.direction()) < .0001);
        assertTrue(normal.distanceTo(local.outward()) < .0001);
        var shot = new SubPartHitEffectPayload.Entry(3, null, null, false, false, 201, .42f,
                SubPartHitEffectPayload.Feedback.DAMAGED, false, true, local);
        var shared = shot.publicEffect();
        assertTrue(shared.ricochet());
        assertEquals(shot.contact(), shared.contact());
        assertEquals(SubPartHitEffectPayload.Feedback.NONE, shared.feedback());
        assertNull(shot.combineContact(shot));
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var payload = new SubPartHitEffectPayload(2, List.of(shared));
            SubPartHitEffectPayload.STREAM_CODEC.encode(buf, payload);
            assertEquals(2 + 19, buf.readableBytes());
            var actual = SubPartHitEffectPayload.STREAM_CODEC.decode(buf);
            assertEquals(payload, actual);
            var e = actual.entries().getFirst();
            assertEquals(local.resolve(30, shot.result(), HitDecalStyle.DEFAULT), e.contact().resolve(30, e.result(), HitDecalStyle.DEFAULT));
            assertTrue(Math.abs(e.flashStrength() - .42) < 1d / 254);
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    /** 测试线程验证超出定点区间的命中不截断，穿透与跳弹互斥。 */
    /** 测试线程验证无弹径接触的编码长度与标志互斥关系。 */
    @Test
    void ordinaryContactOmitsProjectileId() {
        var local = HitDecal.Contact.freeze(Vec3.ZERO, new Vec3(1, 0, 0), new Vec3(-1, 0, 0));
        var hit = new SubPartHitEffectPayload.Entry(1, null, null, false, false, 0, 0,
                SubPartHitEffectPayload.Feedback.NONE, false, false, local);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var payload = new SubPartHitEffectPayload(2, List.of(hit));
            SubPartHitEffectPayload.STREAM_CODEC.encode(buf, payload);
            assertEquals(2 + 17, buf.readableBytes());
            assertEquals(payload, SubPartHitEffectPayload.STREAM_CODEC.decode(buf));
            assertEquals(.09f, local.resolve(HitDecal.UNKNOWN_CALIBER, hit.result(), HitDecalStyle.DEFAULT).width());
            assertFalse(new SubPartHitEffectPayload.Entry(1, null, null, false, true, 0, 0,
                    hit.feedback(), false, false, local).isFinite());
            assertFalse(new SubPartHitEffectPayload.Entry(1, null, null, false, false, 0, 0,
                    hit.feedback(), true, false, local).isFinite());
        } finally {
            buf.release();
        }
    }

    @Test
    void positionsOutsideShortRangeAndPolesStayFinite() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (double x : new double[]{-80.4, -32, -31.999, 0, 31.999, 32, 90}) {
                var p = new Vec3(x, 0, -1);
                var contact = HitDecal.Contact.freeze(p, new Vec3(0, 0, -1), new Vec3(0, 0, 1));
                contact.write(buf);
                var actual = HitDecal.Contact.read(buf);
                assertEquals(contact, actual);
                assertTrue(actual.pointLocal().distanceTo(p) < .001);
                assertEquals(-1d, actual.direction().z);
                assertEquals(1d, actual.outward().z);
                assertFalse(buf.isReadable());
            }
            buf.writeVarInt(1).writeVarInt(1).writeVarInt(0).writeByte(129);
            buf.writeByte(0);
            buf.writeZero(24);
            assertThrows(DecoderException.class, () -> SubPartHitEffectPayload.STREAM_CODEC.decode(buf));
        } finally {
            buf.release();
        }
    }
}
