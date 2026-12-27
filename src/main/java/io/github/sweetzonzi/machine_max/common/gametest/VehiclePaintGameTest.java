package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.authlib.GameProfile;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu.Edit;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu.Result;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.registry.MMItems;
import io.github.sweetzonzi.machine_max.network.payload.assembly.PartPaintPayload;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 用两个登记在玩家表里的服务端连接验证涂装会话、多人冲突与维度广播。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VehiclePaintGameTest {
    /** 通过嵌入式连接登记的模拟玩家，记录服务器发给该玩家的单件涂装通知。 */
    private static final class Painter extends Connection implements AutoCloseable {
        final ServerPlayer player;
        final EmbeddedChannel channel;
        final List<PartPaintPayload> updates = new ArrayList<>();

        /**
         * 服务端主线程让模拟玩家在可触及范围内手持喷罐。
         * @param level 测试维度
         * @param name 独立的玩家名
         * @param part 已激活的目标部件
         */
        Painter(ServerLevel level, String name, RegularPart part) {
            super(PacketFlow.SERVERBOUND);
            var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), name), false);
            player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
            channel = new EmbeddedChannel(this);
            NetworkRegistry.configureMockConnection(this);
            level.getServer().getPlayerList().placeNewPlayer(this, player, cookie);
            player.setPos(part.rootSubPart.getPhysicsBoundingBox().getCenter());
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(MMItems.getSPRAY_CAN_ITEM().get()));
        }

        /**
         * 服务端主线程收集该玩家收到的涂装通知。
         * @param packet 出站数据包
         * @param callback 发送回调，模拟连接无需回调
         * @param flush 真实网络是否立即刷新
         */
        @Override public void send(Packet<?> packet, PacketSendListener callback, boolean flush) {
            if (packet instanceof ClientboundCustomPayloadPacket custom
                    && custom.payload() instanceof PartPaintPayload paint) updates.add(paint);
        }

        /**
         * 服务端主线程注销玩家并释放连接。
         */
        @Override public void close() {
            player.serverLevel().getServer().getPlayerList().remove(player);
            channel.finishAndReleaseAll();
        }
    }

    /**
     * 服务端主线程选取任一可换色变体，创建两个同型号实例。两个玩家同时编辑同一辆车，
     * 后提交的批次只要含有一个过期基准就不能写入另一件。
     * @param helper 提供测试维度、物理步进与断言
     */
    @GameTest(template = "part_foundation", batch = "mmVehiclePaint", timeoutTicks = 150)
    public static void concurrentPaintIsAtomic(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = PartDefinitions.regular(false).values().stream()
                .filter(t -> t.variants.values().stream().anyMatch(v -> v.textures.size() > 1))
                .findFirst().orElseThrow();
        var variant = type.variants.entrySet().stream().filter(e -> e.getValue().textures.size() > 1)
                .findFirst().orElseThrow().getKey();
        var first = PartFactory.createRegular(type, variant, level);
        var second = PartFactory.createRegular(type, variant, level);
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        first.setTransform(new Transform().setTranslation(new Vector3f(pos.getX(), pos.getY(), pos.getZ())));
        second.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + 3, pos.getY(), pos.getZ())));
        var vehicle = new VehicleCore(level, first);
        vehicle.addPart(second);
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "测试载具应能登记");
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(ObjectManager.canInteractWithVehicle(vehicle)
                && first.rootSubPart.getPhysicsBoundingBox() != null, "等待载具激活和物理包围盒就绪")).thenExecute(() -> {
            try (var a = new Painter(level, "paint-a", first); var b = new Painter(level, "paint-b", first)) {
                helper.assertTrue(VehiclePaintMenu.open(a.player, InteractionHand.MAIN_HAND, first.rootSubPart)
                        && VehiclePaintMenu.open(b.player, InteractionHand.MAIN_HAND, first.rootSubPart), "两人均可开屏");
                var left = (VehiclePaintMenu) a.player.containerMenu;
                var right = (VehiclePaintMenu) b.player.containerMenu;
                String base = first.textureName;
                String next = first.variant.textures.keySet().stream().filter(k -> !k.equals(base)).findFirst().orElseThrow();
                var one = new Edit(first.uuid, base, next);
                var two = new Edit(second.uuid, base, next);
                helper.assertTrue(left.submit(b.player, List.of(one)) == Result.CLOSED, "禁止借用他人会话");
                helper.assertTrue(left.submit(a.player, List.of(one, one)) == Result.INVALID, "拒绝重复实例");
                helper.assertTrue(left.submit(a.player, List.of(one, new Edit(UUID.randomUUID(), base, next)))
                        == Result.INVALID, "拒绝车外实例");
                helper.assertTrue(left.submit(a.player, List.of(one, new Edit(second.uuid, base, "test:invalid.png")))
                        == Result.INVALID, "拒绝贴图路径");
                helper.assertTrue(first.textureName.equals(base) && second.textureName.equals(base)
                        && a.updates.isEmpty() && b.updates.isEmpty(), "拒绝整批时实车与观察者均无变化");
                helper.assertTrue(left.submit(a.player, List.of(two)) == Result.APPLIED, "允许只改第二件");
                // 让过期项排在第二位，检查服务端拒绝这批修改时第一件是否保持原色。
                helper.assertTrue(right.submit(b.player, List.of(one, two)) == Result.CONFLICT, "拒绝过期批次");
                helper.assertTrue(first.textureName.equals(base) && second.textureName.equals(next), "同型件应能独立换色");
                var notices = List.of(new PartPaintPayload(second.rootSubPart.getId(), next));
                helper.assertTrue(a.updates.equals(notices) && b.updates.equals(notices), "两个玩家都应只收到成功修改的部件");
                var saved = level.getData(MMAttachments.getLEVEL_VEHICLES()).stream()
                        .filter(v -> v.uuid.equals(vehicle.uuid)).findFirst().orElseThrow();
                helper.assertTrue(saved.parts.get(second.uuid.toString()).textureName.equals(next)
                        && saved.parts.get(first.uuid.toString()).textureName.equals(base), "首次存盘应包含已提交的配色");
                a.player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                helper.assertTrue(left.submit(a.player, List.of(one)) == Result.CLOSED, "丢失喷罐后不能提交");
                vehicle.addPart(PartFactory.createRegular(type, variant, level));
                helper.assertTrue(right.submit(b.player, List.of(one)) == Result.CLOSED
                        && first.textureName.equals(base), "结构变化后会话失效");
            } finally {
                ObjectManager.removeVehicle(vehicle);
            }
        }).thenSucceed();
    }
}
