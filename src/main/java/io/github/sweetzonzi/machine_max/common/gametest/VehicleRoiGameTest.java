package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.authlib.GameProfile;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.network.payload.SubsystemSyncPayload;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleInterest;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleRoiManager;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.*;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 两个观察者共用一个服务端载具。通过真实玩家连接核对结构、坐标、快照和增量的接收范围。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VehicleRoiGameTest {
    private VehicleRoiGameTest() {}

    private static final class Observer extends Connection implements AutoCloseable {
        final EmbeddedChannel channel;
        final ServerPlayer player;
        final UUID id;
        final List<SubPartHitEffectPayload> impacts = new ArrayList<>();
        int creates, starts, stops, positions, poses, wear;
        boolean fullBeforeStart;
        int watchedPart = -1;
        int watchedIndex;
        long ignitions;

        Observer(ServerLevel level, VehicleCore vehicle, String name, BlockPos pos) {
            super(PacketFlow.SERVERBOUND);
            id = vehicle.uuid;
            var cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), name), false);
            player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation());
            channel = new EmbeddedChannel(this);
            NetworkRegistry.configureMockConnection(this);
            level.getServer().getPlayerList().placeNewPlayer(this, player, cookie);
            player.setNoGravity(true);
            player.setPos(pos.getX(), pos.getY(), pos.getZ());
        }

        @Override
        public void send(Packet<?> packet, PacketSendListener callback, boolean flush) {
            if (!(packet instanceof ClientboundCustomPayloadPacket custom)) return;
            var payload = custom.payload();
            if (watchedPart >= 0 && payload instanceof SubsystemSyncPayload sync && id.equals(sync.assemblyId())) {
                for (var entry : sync.entries()) {
                    if (entry.subPartId() != watchedPart || entry.subsystemIndex() != watchedIndex) continue;
                    for (var value : entry.values()) {
                        if (value.value() instanceof Long count) ignitions = count;
                    }
                }
            }
            if (payload instanceof SubPartHitEffectPayload impact) impacts.add(impact);
            if (payload instanceof VehicleCreatePayload create && id.equals(create.vehicle().uuid)) creates++;
            if (payload instanceof VehiclePositionsPayload batch
                    && batch.positions().stream().anyMatch(p -> id.equals(p.vehicle()))) positions++;
            if (payload instanceof VehicleAssemblySyncPayload pose && id.equals(pose.common().assemblyId())) {
                if (starts == stops) fullBeforeStart = !pose.common().repeatPose()
                        && pose.common().entries().stream().anyMatch(e -> e.staleness() != null && e.progress() != null);
                for (var entry : pose.common().entries()) {
                    if (entry.staleness() != null && entry.staleness() == 1f) wear++;
                }
                poses++;
            }
            if (payload instanceof VehicleActivityPayload activity && id.equals(activity.vehicle())) {
                if (activity.active()) starts++;
                else {
                    stops++;
                    fullBeforeStart = false;
                }
            }
        }

        @Override
        public void close() {
            player.serverLevel().getServer().getPlayerList().remove(player);
            channel.finishAndReleaseAll();
        }
    }

    /**
     * 服务端主线程在观察者已跟踪的装配体上加装脉冲喷口。纯冲量的步末推力为零，计数仍须独立送达。
     *
     * @param helper 隔离场地与测试时钟
     */
    @GameTest(template = "part_foundation", batch = "mmThrusterRoi", timeoutTicks = 240)
    public static void mountedThrusterPublishesSuccessfulCounts(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(1, 14, 1));
        var parts = PartDefinitions.regular(false);
        var baseType = parts.get(ResourceLocation.parse("machine_max:container_16x16x8"));
        var base = PartFactory.createRegular(baseType, baseType.variants.keySet().iterator().next(), level);
        var sled = PartFactory.createRegular(parts.get(ResourceLocation.parse("machine_max:thruster_sled")),
                "thruster_pulse", level);
        var vehicle = new VehicleCore(level, base);
        vehicle.setPos(Vec3.atCenterOf(pos));
        var observer = new Observer(level, vehicle, "roi-thruster", pos.offset(10, 0, 0));
        ObjectManager.addVehicle(vehicle);
        Runnable cleanup = () -> {
            if (ObjectManager.isVehicleRegistered(vehicle)) {
                ObjectManager.removeVehicle(vehicle, false);
                observer.close();
            }
        };
        Runnable ignite = () -> {
            var jets = vehicle.getSubsystemController().getThrusters();
            jets.getFirst().onSignalEvent("jet", SignalPins.IGNITE, jets.getLast(), null, 0);
        };
        helper.runAtTickTime(230, cleanup);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(observer.starts > 0 && ObjectManager.canInteractWithVehicle(vehicle)
                        && !vehicle.isWaitingForTerrain() && !vehicle.isPhysicsFrozen(), "等待载具可安装且已被跟踪"))
                .thenExecute(() -> {
                    var top = base.rootSubPart.getConnector("connector.machine_max.top");
                    var bottom = sled.rootSubPart.getConnector("connector.machine_max.bottom");
                    top.adjustTransform(bottom, 0);
                    helper.assertTrue(vehicle.attachConnector(top, bottom, sled), "安装脉冲滑橇");
                    observer.watchedPart = sled.rootSubPart.getId();
                    observer.watchedIndex = sled.rootSubPart.subsystemIndex(vehicle.getSubsystemController().getThrusters().getFirst());
                })
                .thenIdle(6)
                .thenExecute(ignite)
                .thenWaitUntil(() -> helper.assertTrue(observer.ignitions == 1, "首次纯脉冲对应的同步计数"))
                .thenExecute(ignite)
                .thenWaitUntil(() -> helper.assertTrue(observer.ignitions == 2, "第二次纯脉冲对应的同步计数"))
                .thenExecute(cleanup).thenSucceed();
    }

    /**
     * 服务端主线程验证视觉申请、距离校验、撤回缓冲、近距接管、命中接管和完整基线。
     *
     * @param helper 隔离场地及测试时钟
     */
    @GameTest(template = "part_foundation", batch = "mmVehicleRoi", timeoutTicks = 240)
    public static void independentObservers(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        var part = PartFactory.createRegular(PartDefinitions.regular(false).get(ResourceLocation.parse("k17:k17_wheel")), "left", level);
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + .5f, pos.getY(), pos.getZ() + .5f)));
        var vehicle = new VehicleCore(level, part);
        var a = new Observer(level, vehicle, "roi-viewer", pos.offset(500, 0, 0));
        var b = new Observer(level, vehicle, "roi-far", pos.offset(VehicleInterest.RANGE + 500, 0, 0));
        ObjectManager.addVehicle(vehicle);
        var ids = List.of(vehicle.uuid);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle), "服务端载具必须活跃"))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(a.creates > 0 && b.creates > 0 && a.positions > 0 && b.positions > 0,
                            "两名观察者都应取得登记及坐标");
                    helper.assertTrue(a.poses == 0 && b.poses == 0, "远车在申请前不得投递完整位姿");
                    VehicleRoiManager.request(a.player, ids);
                    VehicleRoiManager.request(b.player, ids);
                })
                .thenIdle(4)
                .thenExecute(() -> {
                    helper.assertTrue(a.starts == 1 && a.fullBeforeStart && a.poses > 1, "先建立完整基线，再连续投递");
                    helper.assertTrue(b.starts == 0 && b.poses == 0, "超范围申请不能获得运行状态");
                    part.setStaleness(1);
                    helper.assertTrue(a.wear == 0 && b.wear == 0, "部件变化应等待装配体统一采样");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertTrue(a.wear == 1 && b.wear == 0, "部件增量应只发给订阅者一次");
                    VehicleRoiManager.request(a.player, List.of());
                    b.player.setPos(pos.getX() + 10, pos.getY(), pos.getZ());
                    VehicleRoiManager.request(b.player, List.of());
                })
                .thenIdle(3)
                .thenExecute(() -> helper.assertTrue(a.stops == 0 && b.starts == 1 && b.fullBeforeStart && b.wear == 1,
                        "近车无需申请，远车退出有滞回"))
                .thenIdle(VehicleInterest.HOLD_TICKS)
                .thenExecute(() -> {
                    helper.assertTrue(a.stops == 1 && b.stops == 0 && ObjectManager.isVehicleActive(vehicle),
                            "单人退出不能停掉另一人或服务端");
                    VehicleRoiManager.request(a.player, ids);
                })
                .thenIdle(3)
                .thenExecute(() -> helper.assertTrue(a.starts == 2 && a.fullBeforeStart && a.wear == 2, "重新进入必须补发完整快照"))
                .thenIdle(VehicleInterest.LEASE_TICKS + VehicleInterest.HOLD_TICKS)
                .thenExecute(() -> {
                    helper.assertTrue(a.stops == 2 && b.stops == 0, "无续期申请应自动过期");
                    // 远处射手一次投射物接触分两段结算，近处玩家同时进行一次近战攻击。
                    a.impacts.clear();
                    b.impacts.clear();
                    var host = part.rootSubPart;
                    var box = host.hitBoxes.values().iterator().next();
                    var point = host.getPresentationPosition().add(.2, 0, 0);
                    var arrow = EntityType.ARROW.create(level);
                    arrow.setOwner(a.player);
                    var shot = BFDamageContext.builder().source(level.damageSources().arrow(arrow, a.player))
                            .hitPoint(point).hitVelocity(new Vec3(-30, 0, 0)).hitNormal(new Vec3(1, 0, 0))
                            .baseDamage(0).penetration(0).build();
                    shot.extensions().set(MMDamageExtensions.HIT_BOX, box);
                    BFDamageApi.hurt(host, shot);
                    BFDamageApi.hurt(host, shot);
                    var melee = BFDamageContext.builder().source(level.damageSources().playerAttack(b.player))
                            .hitPoint(point).hitVelocity(new Vec3(-1, 0, 0)).hitNormal(new Vec3(1, 0, 0))
                            .baseDamage(0).penetration(0).build();
                    melee.extensions().set(MMDamageExtensions.HIT_BOX, box);
                    BFDamageApi.hurt(host, melee);
                    // 只有命中箱、没有交点的 BF 回退伤害不能触发个人回放。
                    var missing = BFDamageContext.builder().source(melee.source()).baseDamage(0).penetration(0).build();
                    missing.extensions().set(MMDamageExtensions.HIT_BOX, box);
                    BFDamageApi.hurt(host, missing);
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(a.starts == 3 && a.fullBeforeStart && b.starts == 1,
                                "零伤害普通命中应给远处射手单独恢复完整跟踪");
                        helper.assertTrue(a.impacts.size() == 1 && b.impacts.size() == 1, "同批接触对每人只发一包");
                        var far = a.impacts.getFirst();
                        var near = b.impacts.getFirst();
                        helper.assertTrue(far.replayOnly() && far.entries().size() == 1
                                        && far.entries().getFirst().feedback() == SubPartHitEffectPayload.Feedback.CONTACT
                                        && far.entries().getFirst().projectileId() == 0,
                                "远处射手只收到自己的合并接触，外部投射物不占 MM 弹丸编号");
                        helper.assertTrue(!near.replayOnly() && near.entries().size() == 3
                                        && near.entries().get(0).feedback() == SubPartHitEffectPayload.Feedback.NONE
                                        && near.entries().get(1).feedback() == SubPartHitEffectPayload.Feedback.CONTACT
                                        && near.entries().get(2).feedback() == SubPartHitEffectPayload.Feedback.NONE,
                                "近处玩家应收到世界表现，仅真实近战交点带个人标记");
                    } finally {
                        ObjectManager.removeVehicle(vehicle, false);
                        a.close();
                        b.close();
                    }
                }).thenSucceed();
    }
}
