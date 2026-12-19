package io.github.sweetzonzi.machine_max.common.gametest;

import com.mojang.authlib.GameProfile;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetTypes;
import io.github.sweetzonzi.machine_max.network.payload.TargetLockClearPayload;
import io.github.sweetzonzi.machine_max.network.payload.TargetLockPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EntityType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.lang.reflect.Proxy;
import java.util.UUID;

/** 使用服务端目标注册表和真实子零件对象表，验证锁定与清锁的网络契约。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TargetLockPayloadGameTest {
    private TargetLockPayloadGameTest() {
    }

    /**
     * 服务端主线程验证两个请求按相同次序编码两段可变长地址，只有锁定请求在末尾携带目标身份。
     *
     * @param helper 提供实际同步注册表的游戏测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmTargetLockPayload")
    public static void lockAndClearShareTheAddressPrefix(GameTestHelper helper) {
        var identity = new TargetTypes.HitBoxIdentity(59, "sight");
        var request = new TargetLockPayload(16_384, 197, identity);
        var clear = new TargetLockClearPayload(request.subPartId(), request.subsystemIndex());
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            TargetLockPayload.STREAM_CODEC.encode(buffer, request);
            TargetLockClearPayload.STREAM_CODEC.encode(buffer, clear);
            helper.assertTrue(buffer.readVarInt() == request.subPartId()
                            && buffer.readVarInt() == request.subsystemIndex()
                            && identity.equals(TargetIdentity.STREAM_CODEC.decode(buffer)),
                    "锁定请求必须依次携带宿主子零件 ID、子系统序号和目标身份");
            helper.assertTrue(buffer.readVarInt() == clear.subPartId()
                            && buffer.readVarInt() == clear.subsystemIndex() && !buffer.isReadable(),
                    "清锁请求只携带相同格式的宿主地址");
            buffer.readerIndex(0);
            helper.assertTrue(request.equals(TargetLockPayload.STREAM_CODEC.decode(buffer))
                            && clear.equals(TargetLockClearPayload.STREAM_CODEC.decode(buffer)) && !buffer.isReadable(),
                    "两个请求应能相邻编解码且各自恰好消费一个请求的内容");
        } finally {
            buffer.release();
        }
        helper.succeed();
    }

    /**
     * 服务端主线程在同一个子零件上安装两个独立宿主，分别授权给两名操作者。
     * 越权或地址失效的请求不能作用于目标宿主或被转交给发包者实际控制的宿主。
     *
     * @param helper 提供服务端世界和目标实体的游戏测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmTargetLockPayload")
    public static void lockAndClearRespectAddressAndOperator(GameTestHelper helper) {
        var first = sender(helper);
        var second = sender(helper);
        var cow = helper.spawn(EntityType.COW, new BlockPos(8, 20, 4));
        var part = TargetLockHostGameTest.createPart(helper);
        var subPart = part.rootSubPart;
        try {
            ObjectManager.addDestroyableObject(subPart);
            var a = TargetLockHostGameTest.install(subPart, "lock_a", first.player());
            var b = TargetLockHostGameTest.install(subPart, "lock_b", second.player());
            var other = new BasicSubsystem(subPart, "other", TargetLockHostGameTest.probeAttr());
            subPart.installSubsystem(other.getName(), other);
            var target = EntityTarget.of(cow);
            var identity = TargetIdentity.of(target);
            int id = subPart.getId();
            int indexA = subPart.subsystemIndex(a);
            int indexB = subPart.subsystemIndex(b);
            int[] invalid = {-1, subPart.ownSubsystems().size(), subPart.subsystemIndex(other)};
            for (int index : invalid) {
                TargetLockPayload.handle(new TargetLockPayload(id, index, identity), first);
            }
            TargetLockPayload.handle(new TargetLockPayload(id, indexB, identity), first);
            helper.assertTrue(a.targetLock().target() == null && b.targetLock().target() == null,
                    "越界、非宿主或无操作权的锁定请求不得让任何宿主锁定");

            TargetLockPayload.handle(new TargetLockPayload(id, indexA, identity), first);
            helper.assertTrue(a.targetLock().target() == target && b.targetLock().target() == null,
                    "同一子零件上仅请求指向的宿主可以获取锁");
            TargetLockPayload.handle(new TargetLockPayload(id, indexB, identity), second);
            for (int index : invalid) {
                TargetLockClearPayload.handle(new TargetLockClearPayload(id, index), second);
            }
            var clearA = new TargetLockClearPayload(id, indexA);
            TargetLockClearPayload.handle(clearA, second);
            helper.assertTrue(a.targetLock().target() == target && b.targetLock().target() == target,
                    "地址无效或无操作权的清锁请求不能改变任何有效锁");
            TargetLockClearPayload.handle(clearA, first);
            helper.assertTrue(a.targetLock().target() == null && b.targetLock().target() == target,
                    "合法清锁无需等待锁定请求间隔，另一宿主的同一目标应保持锁定");

            ObjectManager.removeDestroyableObject(subPart);
            TargetLockClearPayload.handle(new TargetLockClearPayload(id, indexB), second);
            helper.assertTrue(b.targetLock().target() == target, "子零件注销后不得将请求送往失效地址");
        } finally {
            ObjectManager.removeDestroyableObject(subPart);
            part.discardUnattached();
            cow.discard();
        }
        helper.succeed();
    }

    /**
     * 在服务端主线程创建不加入玩家列表的发包者，网络上下文仅提供玩家身份。
     *
     * @param helper 提供玩家所属世界及观察起点的游戏测试环境
     * @return 对应独立服务端玩家的收包上下文
     */
    private static IPayloadContext sender(GameTestHelper helper) {
        var level = helper.getLevel();
        var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "lock-test"), false);
        var player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
        var pos = helper.absolutePos(new BlockPos(4, 20, 4));
        player.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0f, 0f);
        return (IPayloadContext) Proxy.newProxyInstance(IPayloadContext.class.getClassLoader(),
                new Class<?>[]{IPayloadContext.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("player")) return player;
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
