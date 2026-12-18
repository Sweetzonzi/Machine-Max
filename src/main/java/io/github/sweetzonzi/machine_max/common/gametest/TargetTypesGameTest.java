package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetType;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetTypes;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

/**
 * 目标类型同步注册表与身份流编解码契约：内建类型按资源 ID 可查，身份值经注册表编号分派后原样往返，
 * 未知类型编号在解码期被拒绝。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TargetTypesGameTest {
    private static final String BATCH = "mmTargetTypes";
    private static final String TEMPLATE = "part_foundation";

    private TargetTypesGameTest() {
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void builtInsRegisterAndDispatchThroughIdentityStreamCodec(GameTestHelper helper) {
        assertRegistered(helper, TargetTypes.ENTITY);
        assertRegistered(helper, TargetTypes.VEHICLE);
        assertRegistered(helper, TargetTypes.HIT_BOX);

        assertIdentityRoundTrip(helper, new TargetTypes.EntityIdentity(731));
        assertIdentityRoundTrip(helper, new TargetTypes.VehicleIdentity(
                UUID.fromString("90a0a22b-1263-47e0-ae6a-75f275ec65d9")));
        assertIdentityRoundTrip(helper, new TargetTypes.HitBoxIdentity(19, "turret_front"));

        ByteBuf raw = Unpooled.buffer();
        try {
            RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(raw, helper.getLevel().registryAccess());
            buffer.writeVarInt(1_000_000);
            boolean rejected = false;
            try {
                TargetIdentity.STREAM_CODEC.decode(buffer);
            } catch (DecoderException expected) {
                rejected = true;
            }
            helper.assertTrue(rejected, "未知目标类型编号必须在解码阶段被拒绝");
        } finally {
            raw.release();
        }
        helper.succeed();
    }

    private static void assertRegistered(GameTestHelper helper, TargetType<?, ?> type) {
        helper.assertTrue(TargetTypes.get(type.id()) == type, "目标类型必须按资源 ID 注册到同步注册表");
    }

    private static void assertIdentityRoundTrip(GameTestHelper helper, TargetIdentity identity) {
        ByteBuf raw = Unpooled.buffer();
        try {
            RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(raw, helper.getLevel().registryAccess());
            TargetIdentity.STREAM_CODEC.encode(buffer, identity);
            TargetIdentity decoded = TargetIdentity.STREAM_CODEC.decode(buffer);
            helper.assertTrue(identity.equals(decoded), "目标身份必须按类型编号分派并原样往返");
            helper.assertTrue(!buffer.isReadable(), "目标身份往返不应留下未消费字节");
        } finally {
            raw.release();
        }
    }
}
