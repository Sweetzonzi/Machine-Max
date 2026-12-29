package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractViewpointSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TargetLock;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.PositionTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetType;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetTypes;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.network.payload.TargetLockClearPayload;
import io.github.sweetzonzi.machine_max.network.payload.TargetLockPayload;
import io.github.sweetzonzi.machine_max.network.payload.WeaponTrackingPayload;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;

/**
 * 目标锁定与注册表、宿主观测隔离及网络载荷契约
 * （合并自 TargetTypesGameTest、TargetLockGameTest、TargetLockHostGameTest 与 TargetLockPayloadGameTest）。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TargetLockGameTest {

    private static final String BATCH = "mmTargetLock";
    private static final String TEMPLATE = "part_foundation";

    private TargetLockGameTest() {
    }

    /** 1. 目标类型注册表、身份分派编解码（含未知编号拒绝）与锁定/清锁载荷前缀一致。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void targetRegistryAndLockPayloadCodec(GameTestHelper helper) {
        for (TargetType<?, ?> type : List.of(TargetTypes.ENTITY, TargetTypes.VEHICLE, TargetTypes.HIT_BOX, TargetTypes.POSITION)) {
            helper.assertTrue(TargetTypes.get(type.id()) == type, "目标类型必须按资源 ID 注册：" + type.id());
        }

        var entityId = new TargetTypes.EntityIdentity(731);
        var vehicleId = new TargetTypes.VehicleIdentity(UUID.fromString("90a0a22b-1263-47e0-ae6a-75f275ec65d9"));
        var hitBoxId = new TargetTypes.HitBoxIdentity(19, "turret_front");
        var fixed = new PositionTarget(new Vec3(123456.125, -12.5, .03125));
        helper.assertTrue(fixed.equals(TargetIdentity.of(fixed).resolve(helper.getLevel())), "坐标身份应在本世界直接解析");
        for (TargetIdentity identity : List.of(entityId, vehicleId, hitBoxId, fixed)) {
            ByteBuf raw = Unpooled.buffer();
            try {
                var buffer = new RegistryFriendlyByteBuf(raw, helper.getLevel().registryAccess());
                TargetIdentity.STREAM_CODEC.encode(buffer, identity);
                helper.assertTrue(identity.equals(TargetIdentity.STREAM_CODEC.decode(buffer)) && !buffer.isReadable(),
                        "目标身份应按注册表编号往返且无残留字节：" + identity);
            } finally {
                raw.release();
            }
        }

        ByteBuf unknownRaw = Unpooled.buffer();
        try {
            var buffer = new RegistryFriendlyByteBuf(unknownRaw, helper.getLevel().registryAccess());
            buffer.writeVarInt(1_000_000);
            boolean rejected = false;
            try {
                TargetIdentity.STREAM_CODEC.decode(buffer);
            } catch (DecoderException expected) {
                rejected = true;
            }
            helper.assertTrue(rejected, "未知目标类型编号必须在解码阶段被拒绝");
        } finally {
            unknownRaw.release();
        }

        var request = new TargetLockPayload(16_384, 197, hitBoxId);
        var clear = new TargetLockClearPayload(request.subPartId(), request.subsystemIndex());
        var acquire = new TargetLockPayload(request.subPartId(), request.subsystemIndex(), hitBoxId, true);
        var tracking = new WeaponTrackingPayload(request.subPartId(), request.subsystemIndex());
        var payloadBuf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            TargetLockPayload.STREAM_CODEC.encode(payloadBuf, request);
            TargetLockClearPayload.STREAM_CODEC.encode(payloadBuf, clear);
            helper.assertTrue(payloadBuf.readVarInt() == request.subPartId()
                            && payloadBuf.readVarInt() == request.subsystemIndex()
                            && hitBoxId.equals(TargetIdentity.STREAM_CODEC.decode(payloadBuf))
                            && !payloadBuf.readBoolean()
                            && payloadBuf.readVarInt() == clear.subPartId()
                            && payloadBuf.readVarInt() == clear.subsystemIndex()
                            && !payloadBuf.isReadable(),
                    "锁定与清锁请求共享两段可变长地址前缀，锁定请求额外携带身份与空锁条件");
            TargetLockPayload.STREAM_CODEC.encode(payloadBuf, acquire);
            WeaponTrackingPayload.STREAM_CODEC.encode(payloadBuf, tracking);
            payloadBuf.readerIndex(0);
            helper.assertTrue(request.equals(TargetLockPayload.STREAM_CODEC.decode(payloadBuf))
                            && clear.equals(TargetLockClearPayload.STREAM_CODEC.decode(payloadBuf))
                            && acquire.equals(TargetLockPayload.STREAM_CODEC.decode(payloadBuf))
                            && tracking.equals(WeaponTrackingPayload.STREAM_CODEC.decode(payloadBuf))
                            && !payloadBuf.isReadable(),
                    "手选、清锁、自动获取和武器跟踪请求应能相邻编解码且各自消费完整内容");
        } finally {
            payloadBuf.release();
        }
        helper.succeed();
    }

    /** 2. 可锁定碰撞箱随子系统摧毁退出候选，且不影响载具本身的锁定。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void lockableHitBoxStopsWhenSubsystemDestroyed(GameTestHelper helper) {
        VehicleCore vehicle = createVehicle(helper);
        try {
            helper.assertTrue(vehicle.isLockable(), "新建的载具本身可作为锁定目标");
            helper.assertTrue(vehicle.point(1).equals(vehicle.getPosition()),
                    "插值系数为 1 时载具真值点即当前形心");
            var sample = new TargetSample();
            sample.beginBatch(1);
            vehicle.captureTargetSample(1);
            helper.assertTrue(vehicle.samplePhysics(sample)
                            && vehicle.getPosition().equals(new Vec3(sample.x, sample.y, sample.z)),
                    "整车就绪样本应与形心一致");

            Probe probe = probe(vehicle, true);
            helper.assertTrue(probe.hitBox().isLockable(), "声明了 lockable 且子系统存活时可锁");
            helper.assertTrue(probe.hitBox().sample(1, sample)
                            && probe.hitBox().point(1).distanceToSqr(new Vec3(sample.x, sample.y, sample.z)) < 1e-8,
                    "命中框采样点应与主线程锚点一致");
            helper.assertTrue(!probe.hitBox().label().getString().isEmpty(), "命中框标签非空");
            helper.assertTrue(Double.isFinite(probe.hitBox().point(1).x)
                    && Double.isFinite(probe.hitBox().point(1).y)
                    && Double.isFinite(probe.hitBox().point(1).z), "命中框真值点有限");

            probe.subsystem().onDestroyed();
            helper.assertTrue(!probe.hitBox().isLockable(), "子系统被摧毁后同一命中框退出候选");
            helper.assertTrue(vehicle.isLockable(), "子系统摧毁不影响载具本身的锁定");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /** 3. 独立锁定宿主的观测隔离、己方排除、服务端独立复核与控制权移交清锁。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void independentHostPublishesContactsAndTracksWorldPoint(GameTestHelper helper) {
        RegularPart part = createSeatlessPart(helper);
        Mob cow = EntityType.COW.create(helper.getLevel());
        try {
            if (cow == null) throw new AssertionError("测试目标创建失败");
            Player player = helper.makeMockPlayer(GameType.SURVIVAL);
            Vec3 position = Vec3.atCenterOf(helper.absolutePos(new BlockPos(4, 20, 4)));
            player.moveTo(position.x, position.y, position.z, 0, 0);
            Vec3 eye = player.getEyePosition();
            cow.moveTo(eye.x + 6, eye.y, eye.z, 0, 0);
            helper.assertTrue(helper.getLevel().addFreshEntity(cow), "测试目标应进入世界");
            Target target = EntityTarget.of(cow);
            TargetIdentity identity = TargetIdentity.of(target);
            Vec3 direction = target.point(1).subtract(eye);

            ProbeHost host = install(part.rootSubPart, "probe_lock", player);
            ProbeHost other = install(part.rootSubPart, "probe_other", player);
            TargetLock lock = host.targetLock();
            lock.lockTarget(new PositionTarget(eye.add(0, 0, 1)));
            helper.assertTrue(lock.target() == null && host.publications == 0, "坐标身份不能绕过传感器成为主锁");
            lock.updateContacts(eye, direction);
            helper.assertTrue(lock.hasCurrentContacts() && lock.getContacts().contains(target)
                            && lock.getLockCandidates().contains(target) && lock.isIdentified(target)
                            && lock.getNextCandidate() == target && !lock.isOutOfLockRange(target),
                    "虚拟来源应能发现、识别和预览准星上的有效候选");
            other.targeting = new ViewpointTargeting(40f, 1f, 2f, 1f, 1f);
            // 排序相机离牛仅一格，传感器仍在玩家眼睛处。
            other.lock.updateContacts(target.point(1).subtract(direction.normalize()), direction);
            TargetLock.Preview preview = other.lock.getNextPreview();
            double sigma = TargetAcquisition.visualSigma(target.visualExtent(direction.reverse()), 1.0);
            helper.assertTrue(preview != null && preview.target() == target
                            && Math.abs(preview.distance() - direction.length()) < 1e-6
                            && Math.abs(preview.searchRange() - 40 * sigma) < 1e-6
                            && Math.abs(preview.lockRange() - 2 * sigma) < 1e-6
                            && Math.abs(preview.shortfall() - (direction.length() - 2 * sigma)) < 1e-6,
                    "预览距离应取观察源到目标的距离，发现和锁定距离都应包含投影修正");
            helper.assertTrue(other.lock.getNextCandidate() == target && other.lock.isOutOfLockRange(target)
                            && !other.lock.isIdentified(target) && !other.lock.getLockCandidates().contains(target)
                            && lock.isIdentified(target) && !lock.isOutOfLockRange(target),
                    "同一目标在两个宿主上的识别和锁定距离判定应独立，超距预览不能跳过首选");
            other.targeting = new ViewpointTargeting(40f, 1f, null, 1f, 1f);
            helper.assertTrue(!other.lock.hasCurrentContacts() && other.lock.getNextPreview() == null,
                    "观察能力改变后不能消费先前的预览");
            other.lock.updateContacts(eye, direction);
            helper.assertTrue(other.lock.getContacts().contains(target) && other.lock.getNextPreview() == null,
                    "仅发现的观察源不能产生距离提示");
            other.companion = cow;
            other.targeting = host.targeting;
            other.lock.updateContacts(eye, direction);
            other.lock.lockTarget(identity);
            helper.assertTrue(!other.lock.getContacts().contains(target) && other.lock.target() == null,
                    "宿主声明的己方目标在本地发现和服务端复核中都应排除");

            lock.invalidateContacts();
            helper.assertTrue(!lock.hasCurrentContacts() && lock.getContacts().isEmpty()
                            && lock.getLockCandidates().isEmpty() && !lock.isIdentified(target)
                            && lock.getNextCandidate() == null && lock.getNextPreview() == null,
                    "撤销观测后不能读取失效候选或识别结果");
            lock.lockTarget(identity);
            helper.assertTrue(lock.target() == target && lock.getOwner() == null
                            && identity.equals(host.published) && host.publications == 1,
                    "即使本地观测已清空，服务端也应独立获取目标并发布一次身份");
            double hold = lock.getHoldRange();
            Vec3 initial = lock.point(1);
            helper.assertTrue(target.point(1).equals(initial), "获取成功即可采样目标的世界点");
            cow.setPos(cow.getX(), cow.getY(), cow.getZ() + 2);
            host.onTick();
            helper.assertTrue(!target.point(1).equals(initial) && target.point(1).equals(lock.point(1))
                            && target.point(0.5f).equals(lock.point(0.5f))
                            && hold > 0 && lock.getHoldRange() == hold && host.publications == 1,
                    "无视点输入时也按采样时刻跟踪世界点，保持半径不变且不重发身份");
            host.operator = null;
            host.onTick();
            helper.assertTrue(lock.target() == null && lock.point(1) == null && lock.getHoldRange() == 0
                            && host.published == null && host.publications == 2,
                    "交出控制权应清空目标、世界点和保持半径，并通知宿主");
            lock.clear();
            helper.assertTrue(host.publications == 2, "重复清锁不重复发布空身份");
        } finally {
            if (cow != null) cow.discard();
            part.discardUnattached();
        }
        helper.succeed();
    }

    /** 4. 锁定与清锁处理器严格校对子零件地址、子系统序号、操作者权限与注销状态。 */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void lockAndClearRespectAddressAndOperator(GameTestHelper helper) {
        var first = sender(helper);
        var second = sender(helper);
        var cow = helper.spawn(EntityType.COW, new BlockPos(8, 20, 4));
        var part = createSeatlessPart(helper);
        var subPart = part.rootSubPart;
        try {
            ObjectManager.addDestroyableObject(subPart);
            var a = install(subPart, "lock_a", first.player());
            var b = install(subPart, "lock_b", second.player());
            var other = new BasicSubsystem(subPart, "other", probeAttr());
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

    private record Selection(RegularPartType type, String variant) {
    }

    private record Probe(HitBox hitBox, AbstractSubsystem subsystem) {
    }

    private static VehicleCore createVehicle(GameTestHelper helper) {
        Selection selected = PartDefinitions.regular(false).values().stream()
                .flatMap(type -> type.variants.entrySet().stream()
                        .filter(entry -> entry.getValue().subParts.values().stream()
                                .anyMatch(sub -> !sub.getSubsystems().isEmpty()))
                        .map(entry -> new Selection(type, entry.getKey())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("内容包里没有带子系统的普通部件"));
        Level level = helper.getLevel();
        RegularPart part = PartFactory.createRegular(selected.type(), selected.variant(), level);
        return new VehicleCore(level, part);
    }

    private static Probe probe(VehicleCore vehicle, boolean lockable) {
        for (RegularPart part : vehicle.partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                if (subPart.ownSubsystems().isEmpty()) continue;
                AbstractSubsystem subsystem = subPart.ownSubsystems().iterator().next();
                HitBoxAttr attr = new HitBoxAttr("mm_gametest_lock", "box", subsystem.getName(), "",
                        MaterialAttr.DEFAULT_ID, 1f, "true", lockable, null);
                return new Probe(new HitBox(subPart, attr, "mm_gametest_lock", null), subsystem);
            }
        }
        throw new IllegalStateException("选中的部件没有带子系统的子部件");
    }

    private static RegularPart createSeatlessPart(GameTestHelper helper) {
        for (var type : PartDefinitions.regular(false).values()) {
            for (var variant : type.variants.entrySet()) {
                if (variant.getValue().subParts.values().stream().flatMap(sub -> sub.getSubsystems().values().stream())
                        .noneMatch(SeatSubsystemAttr.class::isInstance)) {
                    return PartFactory.createRegular(type, variant.getKey(), helper.getLevel());
                }
            }
        }
        throw new IllegalStateException("测试需要一个无座椅的普通部件");
    }

    private static BasicSubsystemDynamicAttr probeAttr() {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "gametest_lock_host");
        var definition = BasicSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, new JsonObject()).getOrThrow();
        if (MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.putIfAbsent(id, definition) != null) {
            throw new IllegalStateException("测试型号名冲突 " + id);
        }
        try {
            return new BasicSubsystemDynamicAttr(id);
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(id, definition);
        }
    }

    private static ProbeHost install(SubPart part, String name, Player operator) {
        ProbeHost host = new ProbeHost(part, name, operator);
        part.installSubsystem(name, host);
        return host;
    }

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

    private static final class ProbeHost extends BasicSubsystem implements ITargetLockHost {
        private final TargetLock lock = new TargetLock(this);
        private ViewpointTargeting targeting = new ViewpointTargeting(40f, 15f, 25f, 1f, 1f);
        @Nullable private Player operator;
        @Nullable private Entity companion;
        @Nullable private TargetIdentity published;
        private int publications;

        private ProbeHost(SubPart part, String name, Player operator) {
            super(part, name, probeAttr());
            this.operator = operator;
        }

        @Override public void onTick() { super.onTick(); lock.tick(); }
        @Override public TargetLock targetLock() { return lock; }
        @Override public boolean canHoldTargetLock() { return operator != null && isActive() && !getSubPart().isRemoved; }
        @Override public boolean isControlledBy(Player player) { return operator == player && canHoldTargetLock(); }
        @Override public @Nullable Entity targetSensorObserver() { return operator; }
        @Override public boolean isOwnTarget(Target target) {
            return target instanceof EntityTarget entity && (entity.entity() == operator || entity.entity() == companion);
        }
        @Override public ViewpointTargeting currentTargeting() { return targeting; }
        @Override public @Nullable AbstractViewpointSubsystem currentEntityViewpoint() { return null; }
        @Override public @Nullable Vec3 targetLockAnchor() { return operator == null ? null : operator.getEyePosition(); }
        @Override public boolean isTargetLockOwnerValid(@Nullable AbstractViewpointSubsystem owner) {
            return owner == null && targeting.canLock();
        }
        @Override public void onTargetLockChanged(@Nullable TargetIdentity identity) {
            published = identity;
            publications++;
        }
    }
}
