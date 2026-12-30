package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.authlib.GameProfile;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitDecalStyle;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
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
        VehicleAssemblySyncPayload lastSnapshot;
        int repairedBeforeImpacts;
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
                if (!pose.decals().isEmpty()) lastSnapshot = pose;
                pose.cleared().forEach((subId, count) -> {
                    if (impacts.stream().noneMatch(p -> p.subPartId() == subId)) repairedBeforeImpacts += count;
                });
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
     * 服务端主线程验证无射手时的分段合并、不同交点顺序和缺失法线的过滤。
     * @param helper 测试场地和结算时钟
     */
    @GameTest(template = "part_foundation", batch = "mmVehicleRoi", timeoutTicks = 100)
    public static void unownedProjectileContacts(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        var part = PartFactory.createRegular(PartDefinitions.regular(false).get(ResourceLocation.parse("k17:k17_wheel")), "left", level);
        part.setTransform(new Transform().setTranslation(new Vector3f(pos.getX() + .5f, pos.getY(), pos.getZ() + .5f)));
        var vehicle = new VehicleCore(level, part);
        var host = part.rootSubPart;
        ObjectManager.addVehicle(vehicle);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle), "测试车应已激活"))
                .thenExecute(() -> {
                    var arrow = EntityType.ARROW.create(level);
                    var box = host.hitBoxes.values().iterator().next();
                    for (double distance : new double[]{.25, .5, .25, .75}) {
                        var ctx = BFDamageContext.builder().source(level.damageSources().arrow(arrow, null))
                                .hitPoint(host.getPresentationPosition().add(distance, 0, 0))
                                .hitVelocity(new Vec3(-30, 0, 0))
                                .hitNormal(distance == .75 ? Vec3.ZERO : new Vec3(1, 0, 0))
                                .baseDamage(0).penetration(0).build();
                        ctx.extensions().set(MMDamageExtensions.HIT_BOX, box);
                        BFDamageApi.hurt(host, ctx);
                    }
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    try {
                        var hits = host.getHitDecals();
                        helper.assertTrue(hits.size() == 2
                                        && Math.abs(((HitDecal.Pose) hits.getFirst()).pointLocal().length() - .25) < .001
                                        && Math.abs(((HitDecal.Pose) hits.getLast()).pointLocal().length() - .5) < .001,
                                "无射手的箭应按首次接触顺序各留一条弹痕，缺失法线时跳过");
                    } finally {
                        ObjectManager.removeVehicle(vehicle, false);
                    }
                }).thenSucceed();
    }

    /**
     * 服务端主线程验证视觉申请、距离校验、撤回缓冲、近距与命中接管、弹痕分片、维修次序和挂入快照。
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
                    var mark = HitDecal.Contact.freeze(Vec3.ZERO, new Vec3(0, 0, 1), new Vec3(0, 0, -1));
                    part.rootSubPart.addHitDecal(mark.resolve(30, PenetrationResult.BLOCKED, HitDecalStyle.DEFAULT));
                    VehicleRoiManager.request(a.player, ids);
                    VehicleRoiManager.request(b.player, ids);
                })
                .thenIdle(4)
                .thenExecute(() -> {
                    helper.assertTrue(a.starts == 1 && a.fullBeforeStart && a.poses > 1, "先建立完整基线，再连续投递");
                    helper.assertTrue(b.starts == 0 && b.poses == 0, "超范围申请不能获得运行状态");
                    // 同一子件 65 次获准接触，无责任玩家。远处观察者已经订阅，另一位在订阅范围外。
                    var host = part.rootSubPart;
                    helper.assertTrue(a.lastSnapshot != null && a.lastSnapshot.decals().get(host.getId()).size() == 1,
                            "无人观察期间的弹痕应随首次挂入送达");
                    part.polish(host);
                    var box = host.hitBoxes.values().iterator().next();
                    var type = MMDynamicRes.SERVER_PROJECTILE_TYPES.values().stream()
                            .filter(BallisticProjectileType.class::isInstance).map(BallisticProjectileType.class::cast)
                            .min(java.util.Comparator.comparingDouble(BallisticProjectileType::getCaliber)).orElseThrow();
                    for (int i = 0; i < 65; i++) {
                        var projectile = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(-1, 0, 0), null);
                        var direction = new Vec3(-1, 0, 0);
                        var point = new Vec3(i / 256d, 0, 0);
                        var ctx = BFDamageContext.builder().source(level.damageSources().generic())
                                .hitPoint(host.getPresentationPosition().add(point)).hitVelocity(direction).hitNormal(direction.reverse())
                                .baseDamage(0).penetration(0).build().withHandler(projectile);
                        ctx.extensions().set(MMDamageExtensions.HIT_BOX, box);
                        ctx.extensions().set(MMDamageExtensions.DECAL_CONTACT, HitDecal.Contact.freeze(point, direction, direction.reverse()));
                        BFDamageApi.hurt(host, ctx);
                    }
                    part.setStaleness(1);
                    helper.assertTrue(a.wear == 0 && b.wear == 0, "部件变化应等待装配体统一采样");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertTrue(a.wear == 1 && b.wear == 0, "部件增量应只发给订阅者一次");
                    var host = part.rootSubPart;
                    helper.assertTrue(a.repairedBeforeImpacts == 1 && b.repairedBeforeImpacts == 0,
                            "只有订阅者收到维修，同拍的首片命中必须在维修之后送达");
                    var packets = a.impacts.stream().filter(p -> p.subPartId() == host.getId()).toList();
                    helper.assertTrue(packets.size() == 2 && packets.getFirst().entries().size() == 64
                                    && packets.getLast().entries().size() == 1 && packets.stream().noneMatch(SubPartHitEffectPayload::replayOnly),
                            "远处订阅者必须完整取得 64+1 条子件命中");
                    helper.assertTrue(b.impacts.stream().noneMatch(p -> p.subPartId() == host.getId()), "非订阅旁观者不能收到接触");
                    helper.assertTrue(packets.stream().flatMap(p -> p.entries().stream()).allMatch(e -> e.contact() != null),
                            "无射手反馈的接触也传局部弹痕几何");
                    var hits = host.getHitDecals();
                    helper.assertTrue(hits.size() == 64 && ((HitDecal.Pose) hits.getFirst()).pointLocal().x == 1 / 256d
                                    && ((HitDecal.Pose) hits.getLast()).pointLocal().x == 64 / 256d,
                            "容量只作用于子件队列，保留末尾 64 项");
                    VehicleRoiManager.request(a.player, List.of());
                    b.player.setPos(pos.getX() + 10, pos.getY(), pos.getZ());
                    VehicleRoiManager.request(b.player, List.of());
                })
                .thenIdle(3)
                .thenExecute(() -> helper.assertTrue(a.stops == 0 && b.starts == 1 && b.fullBeforeStart && b.wear == 1,
                        "近车无需申请，远车退出有滞回"))
                .thenExecute(() -> helper.assertTrue(b.lastSnapshot != null
                                && part.rootSubPart.getHitDecals().equals(b.lastSnapshot.decals().get(part.rootSubPart.getId())),
                        "晚加入的观察者应只从挂入快照取得有序的 64 条历史记录"))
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
                        var host = part.rootSubPart;
                        var hits = host.getHitDecals();
                        helper.assertTrue(hits.size() == HitDecal.LIMIT && ((HitDecal.Pose) hits.getFirst()).pointLocal().x == 3 / 256d
                                        && near.entries().get(2).contact() == null,
                                "同箭两段与一次近战共淘汰两条，缺失交点的伤害不能留痕");
                        for (int i = 0; i < 2; i++) {
                            var entry = near.entries().get(i);
                            helper.assertTrue(entry.projectileId() == 0 && entry.contact() != null, "普通攻击携带无编号的局部接触");
                            var style = host.hitBoxes.get(entry.hitBoxKey(host)).getAttr().hitDecal(entry.result());
                            helper.assertTrue(hits.get(hits.size() - 2 + i).equals(entry.contact().resolve(0, entry.result(), style)),
                                    "按材料与最小短边重建的位姿应与服务端一致");
                        }
                        helper.assertTrue(hits.equals(a.lastSnapshot.decals().get(host.getId())), "远处射手挂入快照应包含两条普通攻击弹痕");
                    } finally {
                        ObjectManager.removeVehicle(vehicle, false);
                        a.close();
                        b.close();
                    }
                }).thenSucceed();
    }
}
